package com.lldroid.agent.connector

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lldroid.agent.AppText
import com.lldroid.agent.BuildConfig
import com.lldroid.agent.LldroidAccessibilityService
import com.lldroid.agent.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class ConnectorState { OFF, CONNECTING, CONNECTED, ERROR }

/**
 * Foreground-сервис коннектора: исходящее WSS-соединение к хосту,
 * JSON-RPC 2.0, один активный клиент, локальная остановка.
 */
class ConnectorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile
    private var reconnectJob: Job? = null
    private var helloTimeoutJob: Job? = null
    private var eventJob: Job? = null
    private val backoff = ConnectorBackoff()
    @Volatile
    private var shuttingDown = false

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var session: ConnectorSession? = null

    @Volatile
    private var sessionSocket: WebSocket? = null

    private val rateLimiter = ConnectorRateLimiter()
    private val authLimiter = ConnectorAuthLimiter()
    private val responseCache = ConnectorResponseCache()

    private data class InFlightRequest(
        val token: String,
        val requestId: String?,
        val cacheKey: String?,
        val method: String,
        val job: Job,
    )

    private val inFlightLock = Any()
    private var inFlight: InFlightRequest? = null
    private val sessionLock = Any()
    private val socketGeneration = AtomicInteger(0)
    private val reconnectLock = Any()
    private val reconnectGate = ConnectorReconnectGate()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // Ping идёт каждые 20 с; 90 с без единого байта — соединение мертво.
        .readTimeout(90, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun createListener(generation: Int): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (generation != socketGeneration.get()) {
                webSocket.close(1000, "stale socket")
                return
            }
            Log.d("LLDroid", "connector: websocket open")
            state = ConnectorState.CONNECTING
            statusText = "Подключение…"
            updateNotification()
            helloTimeoutJob?.cancel()
            helloTimeoutJob = scope.launch {
                delay(10_000)
                if (session?.authorized != true) {
                    Log.w("LLDroid", "connector: hello timeout")
                    webSocket.close(4001, "hello timeout")
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (generation != socketGeneration.get()) return
            // OkHttp 4.12 не умеет maxWebSocketFrameSize: фрейм уже аллоцирован,
            // поэтому проверяем размер до JSON-парсинга и закрываем соединение.
            if (text.toByteArray(Charsets.UTF_8).size > ConnectorProtocol.MAX_INCOMING_FRAME_BYTES) {
                webSocket.close(1009, "frame too large")
                return
            }
            val message = try {
                JSONObject(text)
            } catch (_: Exception) {
                sendError(
                    webSocket,
                    null,
                    ConnectorException(ConnectorErrors.PARSE_ERROR, "Parse error"),
                )
                return
            }
            val method = message.optString("method", "")
            val id = message.opt("id")
            val params = message.optJSONObject("params") ?: JSONObject()
            if (authLimiter.isLocked()) {
                ConnectorSettings.clearPairingCode()
                sendError(
                    webSocket,
                    id,
                    ConnectorException(
                        ConnectorErrors.UNAUTHORIZED,
                        "Authentication is temporarily locked",
                        retryable = true,
                        details = JSONObject().put("retryAfterMs", authLimiter.remainingMs()),
                    ),
                )
                webSocket.close(4003, "unauthorized")
                return
            }
            if (method.isBlank()) {
                if (id != null) {
                    sendError(
                        webSocket,
                        id,
                        ConnectorException(ConnectorErrors.INVALID_REQUEST, "Invalid request"),
                    )
                }
                return
            }
            if (method == "connector.hello") {
                handleHello(webSocket, id, params)
                return
            }
            if (method == "connector.authenticated") {
                handleAuthenticated(webSocket, id, params)
                return
            }
            if (!rateLimiter.allow()) {
                sendError(
                    webSocket,
                    id,
                    ConnectorException(ConnectorErrors.RATE_LIMITED, "Too many requests", true),
                )
                return
            }
            val current = session
            if (current == null || !current.authorized) {
                sendError(
                    webSocket,
                    id,
                    ConnectorException(ConnectorErrors.UNAUTHORIZED, "Authentication required"),
                )
                return
            }
            if (ConnectorAuthPayload.isExpired(ConnectorSettings.tokenExpiresAt)) {
                sendError(
                    webSocket,
                    id,
                    ConnectorException(
                        ConnectorErrors.UNAUTHORIZED,
                        "Device token has expired; pair again",
                    ),
                )
                webSocket.close(4003, "unauthorized")
                return
            }
            if (method == "connector.cancel") {
                handleCancel(webSocket, id, params)
                return
            }
            dispatchRequest(webSocket, current, id, method, params)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.d("LLDroid", "connector: websocket closed ($code)")
            onDisconnected(webSocket, generation)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w("LLDroid", "connector: websocket failure: ${t.message}")
            onDisconnected(webSocket, generation)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ConnectorSettings.init(this)
        ConnectorAudit.init(this)
        ConnectorApprovals.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopConnector(local = true)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                shuttingDown = false
                ConnectorSettings.enabled = true
                startForegroundCompat(notification(AppText.t("Подключение…")))
                connect()
                return START_NOT_STICKY
            }
        }
        if (!ConnectorSettings.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(notification(AppText.t("Подключение…")))
        connect()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        shuttingDown = true
        reconnectJob?.cancel()
        helloTimeoutJob?.cancel()
        eventJob?.cancel()
        synchronized(inFlightLock) {
            inFlight?.job?.cancel()
            inFlight = null
        }
        ConnectorApprovals.cancelAll()
        responseCache.clear()
        ConnectorArtifacts.clear()
        ConnectorSnapshot.reset()
        try {
            webSocket?.close(1000, "service destroyed")
        } catch (_: Exception) {
        }
        webSocket = null
        session = null
        scope.cancel()
        state = ConnectorState.OFF
        statusText = "Выключен"
        super.onDestroy()
    }

    private fun connect() {
        if (shuttingDown || !ConnectorSettings.enabled) return
        synchronized(reconnectLock) {
            reconnectGate.invalidate()
            val pending = reconnectJob
            reconnectJob = null
            pending?.cancel()
        }
        val url = try {
            validatedUrl(ConnectorSettings.hostUrl)
        } catch (e: ConnectorException) {
            state = ConnectorState.ERROR
            statusText = e.message
            updateNotification()
            return
        }
        synchronized(sessionLock) {
            session = null
            sessionSocket = null
        }
        synchronized(inFlightLock) {
            inFlight?.job?.cancel()
            inFlight = null
        }
        ConnectorApprovals.cancelAll()
        eventJob?.cancel()
        helloTimeoutJob?.cancel()
        responseCache.clear()
        ConnectorArtifacts.clear()
        ConnectorSnapshot.reset()
        state = ConnectorState.CONNECTING
        statusText = "Подключение…"
        updateNotification()
        val previous = webSocket
        webSocket = null
        val generation = socketGeneration.incrementAndGet()
        previous?.cancel()
        webSocket = client.newWebSocket(
            Request.Builder().url(url).build(),
            createListener(generation),
        )
    }

    private fun rejectAuth(
        socket: WebSocket,
        id: Any?,
        params: JSONObject,
        method: String,
        message: String,
        errorCode: String = ConnectorErrors.UNAUTHORIZED,
    ) {
        if (authLimiter.fail()) {
            ConnectorSettings.clearPairingCode()
        }
        sendError(
            socket,
            id,
            ConnectorException(errorCode, message, retryable = true),
        )
        ConnectorAudit.log(method, id, params, false, errorCode, 0)
        socket.close(4003, "unauthorized")
    }

    private fun handleHello(socket: WebSocket, id: Any?, params: JSONObject) {
        synchronized(sessionLock) {
            if (params.optString("protocolVersion") != ConnectorProtocol.VERSION) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.hello",
                    "Unsupported protocol version; expected ${ConnectorProtocol.VERSION}",
                    ConnectorErrors.UNSUPPORTED,
                )
                return
            }
            val existing = session
            if (existing != null) {
                if (sessionSocket !== socket) {
                    sendError(
                        socket,
                        id,
                        ConnectorException(
                            ConnectorErrors.BUSY,
                            "Another client is connected",
                            true,
                        ),
                    )
                    scope.launch {
                        delay(150)
                        socket.close(4009, "busy")
                    }
                } else {
                    sendError(
                        socket,
                        id,
                        ConnectorException(
                            ConnectorErrors.BUSY,
                            "Handshake already in progress",
                            true,
                        ),
                    )
                }
                return
            }
            val candidate = ConnectorSession(this)
            val result = try {
                candidate.helloResult(params)
            } catch (e: ConnectorException) {
                rejectAuth(socket, id, params, "connector.hello", e.message, e.code)
                return
            }
            ConnectorApprovals.cancelAll()
            session = candidate
            sessionSocket = socket
            sendResult(socket, id, result)
            ConnectorAudit.log(
                "connector.hello",
                id,
                params,
                true,
                null,
                0,
            )
        }
    }

    private fun handleAuthenticated(socket: WebSocket, id: Any?, params: JSONObject) {
        synchronized(sessionLock) {
            val current = session
            if (current == null) {
                Log.w("LLDroid", "connector: authenticated without active handshake")
                sendError(
                    socket,
                    id,
                    ConnectorException(ConnectorErrors.UNAUTHORIZED, "Authentication required"),
                )
                return
            }
            if (sessionSocket !== socket) {
                Log.w("LLDroid", "connector: authenticated from a stale socket")
                sendError(
                    socket,
                    id,
                    ConnectorException(ConnectorErrors.UNAUTHORIZED, "Session mismatch"),
                )
                socket.close(4003, "unauthorized")
                return
            }
            if (id == null) {
                socket.close(4003, "auth ack required")
                return
            }
            val wasAuthorized = current.authorized
            val hadToken = ConnectorSettings.token.isNotBlank()
            try {
                ConnectorRequestValidation.rejectUnknown(
                    params,
                    setOf(
                        "deviceId", "deviceToken", "expiresAt", "scopes",
                        "nonce", "hostProof",
                    ),
                )
            } catch (e: ConnectorException) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    e.message,
                    e.code,
                )
                return
            }
            val nonceValue = params.opt("nonce")
            val hostProofValue = params.opt("hostProof")
            if (nonceValue !is String || nonceValue.isBlank() ||
                hostProofValue !is String || hostProofValue.isBlank()
            ) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "Host proof is required",
                )
                return
            }
            val nonce = nonceValue
            val hostProof = hostProofValue
            val deviceIdValue = params.opt("deviceId")
            val deviceId = (deviceIdValue as? String).orEmpty()
            if (deviceId.isBlank() || deviceId != ConnectorSettings.deviceId) {
                Log.w("LLDroid", "connector: authenticated for a different device")
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "Authentication failed",
                )
                return
            }
            val tokenValue = params.opt("deviceToken")
            if (tokenValue != null && tokenValue != JSONObject.NULL && tokenValue !is String) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "deviceToken must be a string",
                    ConnectorErrors.INVALID_PARAMS,
                )
                return
            }
            val token = (tokenValue as? String).orEmpty()
            if (token.isNotEmpty() && token.length !in 8..256) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "deviceToken length must be 8..256",
                    ConnectorErrors.INVALID_PARAMS,
                )
                return
            }
            val expiresValue = params.opt("expiresAt")
            val expiresAt = (expiresValue as? String).orEmpty()
            if (expiresAt.isBlank()) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "expiresAt is required",
                    ConnectorErrors.INVALID_PARAMS,
                )
                return
            }
            val scopesValue = params.opt("scopes")
            if (scopesValue !is JSONArray) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "scopes must be an array",
                    ConnectorErrors.INVALID_PARAMS,
                )
                return
            }
            val requestedScopes = ConnectorAuthPayload.parseScopes(scopesValue)
            val knownScopes = setOf("read", "input", "shell")
            val existingScopes = ConnectorSettings.tokenScopes
            // Без нового токена хост не может расширять скоупы: только
            // пересечение с уже выданными (метаданные renew).
            val scopes = if (token.isNotBlank()) {
                requestedScopes.filter { it in knownScopes }.toSet()
            } else {
                requestedScopes.filter { it in knownScopes && it in existingScopes }.toSet()
            }
            if (expiresAt.isBlank()) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "expiresAt is required",
                    ConnectorErrors.INVALID_PARAMS,
                )
                return
            }
            if (!current.verifyHostProof(
                    nonce, hostProof, deviceId, expiresAt, requestedScopes,
                )
            ) {
                Log.w("LLDroid", "connector: invalid host proof")
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "Authentication failed",
                )
                return
            }
            if (ConnectorAuthPayload.isExpired(expiresAt)) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "Device token has expired; pair again",
                )
                return
            }
            if (ConnectorAuthPayload.initialTokenRequired(wasAuthorized, hadToken, token)) {
                rejectAuth(
                    socket,
                    id,
                    params,
                    "connector.authenticated",
                    "Token is required",
                )
                return
            }
            try {
                if (token.isNotBlank()) {
                    current.runTokenUpdate {
                        ConnectorSettings.storeToken(token, expiresAt, scopes)
                        ConnectorSettings.clearPairingCode()
                    }
                } else {
                    ConnectorSettings.updateTokenMeta(expiresAt, scopes)
                }
            } catch (e: Exception) {
                Log.w("LLDroid", "connector: failed to store host token: ${e.message}")
                sendError(
                    socket,
                    id,
                    ConnectorException(ConnectorErrors.INTERNAL, "Failed to store the token"),
                )
                socket.close(1011, "token store failed")
                return
            }
            sendResult(socket, id, JSONObject().put("saved", true))
            current.clearPendingHandshake()
            current.markAuthorized()
            authLimiter.success()
            if (wasAuthorized) {
                current.onTokenUpdated()
                return
            }
            synchronized(inFlightLock) {
                inFlight?.job?.cancel()
                inFlight = null
            }
            ConnectorApprovals.cancelAll()
            responseCache.clear()
            ConnectorArtifacts.clear()
            ConnectorSnapshot.reset()
            helloTimeoutJob?.cancel()
            backoff.reset()
            state = ConnectorState.CONNECTED
            statusText = "Подключено"
            updateNotification()
            ConnectorAudit.log(
                "connector.authenticated",
                null,
                JSONObject().put("deviceId", ConnectorSettings.deviceId),
                true,
                null,
                0,
            )
            sendEvent("event.connection", JSONObject().put("status", "connected"))
            startEventPolling()
        }
    }

    private fun dispatchRequest(
        socket: WebSocket,
        session: ConnectorSession,
        id: Any?,
        method: String,
        params: JSONObject,
    ) {
        val cacheKey = id?.let { "$method:$it" }
        if (cacheKey != null) {
            responseCache.get(cacheKey)?.let {
                sendRaw(socket, it)
                return
            }
        }
        if (isGateBypassed(method)) {
            scope.launch { handleRequest(socket, session, id, method, params, null, null) }
            return
        }
        val gateToken = UUID.randomUUID().toString()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            handleRequest(socket, session, id, method, params, cacheKey, gateToken)
        }
        job.invokeOnCompletion {
            synchronized(inFlightLock) {
                if (inFlight?.token == gateToken) inFlight = null
            }
        }
        synchronized(inFlightLock) {
            val current = inFlight
            if (current != null) {
                sendError(
                    socket,
                    id,
                    ConnectorException(
                        ConnectorErrors.BUSY,
                        "Another command is in progress; cancel it or wait",
                        retryable = true,
                        details = JSONObject().put("inFlightMethod", current.method),
                    ),
                )
                job.cancel()
                return
            }
            inFlight = InFlightRequest(gateToken, id?.toString(), cacheKey, method, job)
        }
        job.start()
    }

    private fun isGateBypassed(method: String): Boolean = method in setOf(
        "connector.ping",
        "connector.getCapabilities",
        "connector.stop",
    )

    private fun handleCancel(socket: WebSocket, id: Any?, params: JSONObject) {
        val target = params.opt("requestId")?.toString().orEmpty()
        if (target.isBlank() || target == "null") {
            sendError(
                socket,
                id,
                ConnectorException(ConnectorErrors.INVALID_PARAMS, "requestId is required"),
            )
            return
        }
        val entry = synchronized(inFlightLock) {
            inFlight?.takeIf { it.requestId == target }
        }
        if (entry != null) {
            // BUSY-гейт снимется в invokeOnCompletion после фактического
            // завершения корутины (и убийства shell-процесса), а не здесь.
            ConnectorApprovals.cancelAll()
            entry.job.cancel(CancellationException("Cancelled by host"))
        }
        sendResult(
            socket,
            id,
            JSONObject().apply {
                put("cancelled", entry != null)
                put("requestId", target)
            },
        )
        ConnectorAudit.log("connector.cancel", id, params, true, null, 0)
    }

    private suspend fun handleRequest(
        socket: WebSocket,
        session: ConnectorSession,
        id: Any?,
        method: String,
        params: JSONObject,
        cacheKey: String?,
        gateToken: String?,
    ) {
        val started = System.currentTimeMillis()
        try {
            val result = withTimeout(ConnectorProtocol.REQUEST_TIMEOUT_MS.toLong()) {
                session.handle(method, params)
            }
            val text = ConnectorErrors.result(id, result).toString()
            if (text.toByteArray(Charsets.UTF_8).size > ConnectorProtocol.MAX_FRAME_BYTES) {
                throw ConnectorException(
                    ConnectorErrors.ARTIFACT_TOO_LARGE,
                    "Response exceeds max frame; use artifact.read",
                )
            }
            cacheAndSend(socket, cacheKey, gateToken, text)
            ConnectorAudit.log(
                method,
                id,
                params,
                true,
                null,
                System.currentTimeMillis() - started,
            )
            if (session.stopAfterResponse) {
                scope.launch {
                    delay(200)
                    stopConnector(local = false)
                }
            }
        } catch (e: TimeoutCancellationException) {
            failRequest(
                socket,
                id,
                cacheKey,
                gateToken,
                method,
                params,
                started,
                ConnectorException(ConnectorErrors.TIMEOUT, "Request timed out", retryable = true),
            )
        } catch (e: CancellationException) {
            failRequest(
                socket,
                id,
                cacheKey,
                gateToken,
                method,
                params,
                started,
                ConnectorException(ConnectorErrors.CANCELLED, "Request cancelled", retryable = true),
            )
        } catch (e: ConnectorException) {
            failRequest(socket, id, cacheKey, gateToken, method, params, started, e)
        } catch (e: Exception) {
            Log.w("LLDroid", "connector request $method failed: ${e.message}")
            failRequest(
                socket,
                id,
                cacheKey,
                gateToken,
                method,
                params,
                started,
                ConnectorException(ConnectorErrors.INTERNAL, "Internal error"),
            )
        } finally {
            if (gateToken != null) {
                synchronized(inFlightLock) {
                    if (inFlight?.token == gateToken) inFlight = null
                }
            }
        }
    }

    private fun failRequest(
        socket: WebSocket,
        id: Any?,
        cacheKey: String?,
        gateToken: String?,
        method: String,
        params: JSONObject,
        started: Long,
        error: ConnectorException,
    ) {
        val text = ConnectorErrors.toJson(id, error).toString()
        if (error.retryable) {
            // Retryable-ошибки (TIMEOUT/CANCELLED/...) не кэшируем, иначе
            // повтор с тем же id навсегда вернёт прошлый отказ.
            if (cacheKey != null) responseCache.remove(cacheKey)
            sendRaw(socket, text)
        } else {
            cacheAndSend(socket, cacheKey, gateToken, text)
        }
        ConnectorAudit.log(
            method,
            id,
            params,
            false,
            error.code,
            System.currentTimeMillis() - started,
        )
    }

    private fun cacheAndSend(
        socket: WebSocket,
        cacheKey: String?,
        gateToken: String?,
        text: String,
    ) {
        if (gateToken != null && cacheKey != null) {
            responseCache.put(cacheKey, text)
        }
        sendRaw(socket, text)
    }

    private fun sendResult(socket: WebSocket, id: Any?, result: JSONObject) {
        sendRaw(socket, ConnectorErrors.result(id, result).toString())
    }

    private fun sendError(socket: WebSocket, id: Any?, e: ConnectorException) {
        sendRaw(socket, ConnectorErrors.toJson(id, e).toString())
    }

    private fun sendRaw(socket: WebSocket, text: String) {
        try {
            socket.send(text)
        } catch (_: Exception) {
            // Соединение уже закрыто.
        }
    }

    private fun sendEvent(method: String, params: JSONObject) {
        val socket = webSocket ?: return
        if (session?.isCurrent() != true) return
        val text = ConnectorErrors.notification(method, params).toString()
        if (text.toByteArray(Charsets.UTF_8).size > ConnectorProtocol.MAX_FRAME_BYTES) return
        sendRaw(socket, text)
    }

    private fun onDisconnected(disconnected: WebSocket, generation: Int) {
        if (generation != socketGeneration.get() || disconnected !== webSocket) {
            Log.d("LLDroid", "connector: ignoring stale socket ${disconnected.hashCode()}")
            return
        }
        synchronized(reconnectLock) {
            reconnectJob?.cancel()
            reconnectJob = null
        }
        helloTimeoutJob?.cancel()
        eventJob?.cancel()
        synchronized(inFlightLock) {
            inFlight?.job?.cancel()
            inFlight = null
        }
        ConnectorApprovals.cancelAll()
        val wasAuthorized = session?.authorized == true
        session = null
        sessionSocket = null
        webSocket = null
        responseCache.clear()
        ConnectorArtifacts.clear()
        ConnectorSnapshot.reset()
        if (wasAuthorized) {
            // Событие disconnected отправить уже некуда: сокет закрыт.
            Log.d("LLDroid", "connector: session closed")
        }
        if (shuttingDown || !ConnectorSettings.enabled) {
            state = ConnectorState.OFF
            statusText = "Выключен"
            updateNotification()
            return
        }
        state = ConnectorState.CONNECTING
        statusText = "Переподключение…"
        updateNotification()
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        val generation = reconnectGate.nextGeneration()
        val delayMs = backoff.nextDelayMs()
        reconnectJob = scope.launch {
            delay(delayMs)
            var shouldConnect = false
            synchronized(reconnectLock) {
                if (reconnectGate.isCurrent(generation)) {
                    reconnectJob = null
                    shouldConnect = true
                }
            }
            if (shouldConnect && ConnectorSettings.enabled && !shuttingDown) connect()
        }
    }

    private fun startEventPolling() {
        eventJob?.cancel()
        eventJob = scope.launch {
            var lastPackage = ""
            var lastHash = ""
            var lastAccessibility = true
            var lastPermissions = permissionsSignature()
            while (isActive && session?.isCurrent() == true) {
                val permissions = permissionsSignature()
                if (permissions != lastPermissions) {
                    lastPermissions = permissions
                    sendEvent(
                        "event.permissionChanged",
                        JSONObject().put("permissions", permissionsArray()),
                    )
                }
                val service = LldroidAccessibilityService.instance
                val available = service != null
                if (available != lastAccessibility) {
                    lastAccessibility = available
                    sendEvent(
                        "event.accessibilityChanged",
                        JSONObject().put("available", available),
                    )
                }
                if (available) {
                    val pkg = currentPackage()
                    if (pkg != lastPackage) {
                        lastPackage = pkg
                        sendEvent(
                            "event.foregroundAppChanged",
                            JSONObject().apply {
                                put("package", pkg)
                                put("activity", JSONObject.NULL)
                            },
                        )
                    }
                    val hash = try {
                        ConnectorSnapshot.currentTreeHash()
                    } catch (_: Exception) {
                        null
                    }
                    if (hash != null && hash != lastHash) {
                        lastHash = hash
                        sendEvent(
                            "event.screenChanged",
                            JSONObject().apply {
                                put("foregroundPackage", pkg)
                                put("treeHash", hash)
                            },
                        )
                    }
                }
                delay(1500)
            }
            if (isActive && session?.authorized == true && session?.isCurrent() == false) {
                webSocket?.close(4003, "unauthorized")
            }
        }
    }

    private fun permissionsSignature(): String {
        val list = mutableListOf("accessibility.read")
        if (ConnectorSettings.allowInput) list += "accessibility.actions"
        if (ConnectorSettings.allowShell) list += "shell.exec"
        return list.joinToString(",")
    }

    private fun permissionsArray(): JSONArray = JSONArray().apply {
        put("accessibility.read")
        if (ConnectorSettings.allowInput) put("accessibility.actions")
        if (ConnectorSettings.allowShell) put("shell.exec")
    }

    private fun currentPackage(): String {
        val service = LldroidAccessibilityService.instance ?: return ""
        val root = service.rootInActiveWindow ?: return ""
        return try {
            root.packageName?.toString().orEmpty()
        } finally {
            root.recycle()
        }
    }

    private fun validatedUrl(raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                AppText.t("Адрес хоста не задан"),
            )
        }
        val lower = text.lowercase()
        val scheme = when {
            lower.startsWith("wss://") -> "wss"
            lower.startsWith("ws://") -> "ws"
            lower.startsWith("https://") -> "https"
            lower.startsWith("http://") -> "http"
            else -> throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                AppText.t("URL должен использовать wss:// (или ws:// для localhost/отладки)"),
            )
        }
        val httpUrl = when (scheme) {
            "wss" -> "https://" + text.substring(6)
            "ws" -> "http://" + text.substring(5)
            else -> text
        }
        val parsed = httpUrl.toHttpUrlOrNull()
            ?: throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                AppText.t("Некорректный адрес хоста"),
            )
        if (scheme == "ws" || scheme == "http") {
            val local = parsed.host in setOf("localhost", "127.0.0.1", "10.0.2.2", "::1")
            if (!BuildConfig.DEBUG && !local) {
                throw ConnectorException(
                    ConnectorErrors.FORBIDDEN,
                    AppText.t(
                        "Открытый ws:// разрешён только в debug-сборке или для localhost",
                    ),
                )
            }
        }
        return httpUrl
    }

    private fun stopConnector(local: Boolean) {
        if (local) {
            ConnectorSettings.enabled = false
        }
        val reason = if (local) "local" else "host"
        if (session?.authorized == true) {
            sendEvent("event.stopped", JSONObject().put("reason", reason))
        }
        shuttingDown = true
        reconnectJob?.cancel()
        helloTimeoutJob?.cancel()
        eventJob?.cancel()
        synchronized(inFlightLock) {
            inFlight?.job?.cancel()
            inFlight = null
        }
        ConnectorApprovals.cancelAll()
        responseCache.clear()
        ConnectorArtifacts.clear()
        ConnectorSnapshot.reset()
        val socket = webSocket
        webSocket = null
        session = null
        sessionSocket = null
        socket?.close(1000, "stopped")
        ConnectorAudit.log(
            "connector.stop",
            null,
            JSONObject().put("reason", reason),
            true,
            null,
            0,
        )
        state = ConnectorState.OFF
        statusText = "Выключен"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ConnectorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("LLDroid Connector")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, AppText.t("Остановить"), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification() {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, notification(AppText.t(statusText)))
        } catch (_: Exception) {
        }
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "LLDroid Connector",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = AppText.t("Удалённое управление устройством через LLDroid")
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.lldroid.agent.connector.START"
        const val ACTION_STOP = "com.lldroid.agent.connector.STOP"
        private const val CHANNEL_ID = "lldroid_connector"
        private const val NOTIFICATION_ID = 43

        var state by mutableStateOf(ConnectorState.OFF)
            private set
        var statusText by mutableStateOf("Выключен")
            private set

        fun start(context: Context) {
            ConnectorSettings.init(context)
            ConnectorSettings.enabled = true
            ContextCompat.startForegroundService(
                context,
                Intent(context, ConnectorService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            try {
                context.startService(
                    Intent(context, ConnectorService::class.java).setAction(ACTION_STOP),
                )
            } catch (_: Exception) {
                ConnectorSettings.enabled = false
                state = ConnectorState.OFF
                statusText = "Выключен"
            }
        }
    }
}
