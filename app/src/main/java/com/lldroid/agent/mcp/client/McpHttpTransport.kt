package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Результат POST-запроса к MCP-серверу: JSON-RPC ответ (или null) и Mcp-Session-Id. */
data class McpPostOutcome(
    val json: JSONObject?,
    val sessionId: String?,
)

/**
 * Streamable HTTP транспорт MCP (JSON-RPC 2.0 поверх POST + JSON/SSE ответа).
 *
 * - POST с `Accept: application/json, text/event-stream`;
 * - разбирает как обычный JSON-ответ, так и SSE-поток (ищет ответ с нужным id,
 *   попутно отдавая серверные notifications в [onNotification] и отвечая на
 *   серверные JSON-RPC запросы: `ping` -> `{}`, остальные -> METHOD_NOT_FOUND);
 * - поддерживает `Mcp-Session-Id` и `MCP-Protocol-Version`;
 * - таймауты берутся из [McpServerConfig.timeoutMs];
 * - повтор с экспоненциальной задержкой только для идемпотентных методов
 *   (initialize/tools/list/ping/notifications/initialized); `tools/call` не
 *   повторяется никогда;
 * - редиректы отключены, чтобы auth-заголовки не утекали на другой хост;
 * - размер тела ответа и длин SSE-строк ограничен;
 * - отмена корутины отменяет активный HTTP-вызов (OkHttp Call.cancel).
 *
 * Секреты (заголовки/токен) никогда не попадают в тексты исключений.
 */
class McpHttpTransport(
    private val baseClient: OkHttpClient = defaultHttpClient(),
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val backoffBaseMs: Long = 200L,
) {
    /**
     * Отправляет JSON-RPC сообщение. Для notification передайте [expectedId] = null.
     * Для request вернёт JSON-объект ответа с тем же id (или бросит [McpException]).
     */
    suspend fun post(
        config: McpServerConfig,
        body: JSONObject,
        sessionId: String? = null,
        protocolVersion: String? = null,
        expectedId: Long? = null,
        onNotification: ((JSONObject) -> Unit)? = null,
    ): McpPostOutcome {
        val retryAllowed = isRetryableMethod(body.strSafe("method", ""))
        var attempt = 0
        while (true) {
            try {
                return postOnce(config, body, sessionId, protocolVersion, expectedId, onNotification)
            } catch (e: McpException) {
                if (!retryAllowed || !e.retryable || attempt >= config.maxRetries) throw e
                attempt++
                sleeper(backoffMs(attempt))
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("MCP request cancelled", e)
                }
                val timeout = isTimeout(e)
                val code = if (timeout) "TIMEOUT" else "TRANSPORT_ERROR"
                val retryable = !(e is SSLException)
                if (!retryAllowed || !retryable || attempt >= config.maxRetries) {
                    throw McpException(
                        code = code,
                        message = "${e.javaClass.simpleName}: ${safeMessage(e.message)}",
                        retryable = retryable,
                        cause = e,
                    )
                }
                attempt++
                sleeper(backoffMs(attempt))
            }
        }
    }

    /** Best-effort завершение сессии (HTTP DELETE по Mcp-Session-Id). */
    suspend fun deleteSession(
        config: McpServerConfig,
        sessionId: String,
        protocolVersion: String? = null,
    ) {
        if (sessionId.isBlank()) return
        try {
            val request = try {
                buildRequest(
                    config = config,
                    method = "DELETE",
                    body = null,
                    sessionId = sessionId,
                    protocolVersion = protocolVersion,
                )
            } catch (e: IllegalArgumentException) {
                throw McpException("INVALID_CONFIG", "Invalid MCP server URL or headers")
            }
            val timeout = config.timeoutMs.coerceIn(1L, 5_000L)
            val client = clientFor(config, allowConnectionRetry = false).newBuilder()
                .callTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .build()
            execute(client, request) { response -> response.close() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Сеть/сервер мог уже закрыться — закрытие сессии не критично.
        }
    }

    private suspend fun postOnce(
        config: McpServerConfig,
        body: JSONObject,
        sessionId: String?,
        protocolVersion: String?,
        expectedId: Long?,
        onNotification: ((JSONObject) -> Unit)?,
    ): McpPostOutcome {
        val payload = body.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = try {
            buildRequest(
                config = config,
                method = "POST",
                body = payload,
                sessionId = sessionId,
                protocolVersion = protocolVersion,
            )
        } catch (e: IllegalArgumentException) {
            throw McpException("INVALID_CONFIG", "Invalid MCP server URL or headers")
        }
        val allowConnectionRetry = isRetryableMethod(body.strSafe("method", ""))
        val client = clientFor(config, allowConnectionRetry)
        return execute(client, request) { response ->
            val responseSession = response.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() } ?: sessionId
            val status = response.code
            if (status == 202 || status == 204) {
                if (expectedId != null) {
                    throw McpException(
                        "INVALID_RESPONSE",
                        "MCP server returned HTTP $status without a JSON-RPC response",
                        retryable = false,
                    )
                }
                return@execute McpPostOutcome(json = null, sessionId = responseSession)
            }
            if (!response.isSuccessful) {
                // Тело ответа сервера не включаем в исключение: там могут быть
                // фрагменты чужих данных, которые попадут в UI и контекст LLM.
                throw McpException(
                    code = "HTTP_ERROR",
                    message = "MCP server returned HTTP $status",
                    retryable = isRetryableStatus(status),
                )
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("text/event-stream")) {
                val json = readSseResponse(
                    config = config,
                    response = response,
                    sessionId = responseSession,
                    protocolVersion = protocolVersion,
                    expectedId = expectedId,
                    onNotification = onNotification,
                )
                McpPostOutcome(json = json, sessionId = responseSession)
            } else {
                val text = readLimitedBody(response, MAX_RESPONSE_BYTES)
                if (expectedId == null) {
                    McpPostOutcome(json = null, sessionId = responseSession)
                } else {
                    if (text.isBlank()) {
                        throw McpException(
                            "INVALID_RESPONSE",
                            "MCP server returned an empty response body",
                            retryable = true,
                        )
                    }
                    val json = try {
                        JSONObject(text)
                    } catch (e: JSONException) {
                        throw McpException(
                            "INVALID_RESPONSE",
                            "MCP server returned invalid JSON",
                            retryable = false,
                            cause = e,
                        )
                    }
                    McpPostOutcome(json = json, sessionId = responseSession)
                }
            }
        }
    }

    private fun readLimitedBody(response: Response, maxBytes: Int): String {
        val body = response.body ?: return ""
        val source = body.source()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read < 0) break
            if (out.size() + read > maxBytes) {
                throw McpException(
                    "INVALID_RESPONSE",
                    "MCP response exceeds $maxBytes bytes",
                    retryable = false,
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readSseResponse(
        config: McpServerConfig,
        response: Response,
        sessionId: String?,
        protocolVersion: String?,
        expectedId: Long?,
        onNotification: ((JSONObject) -> Unit)?,
    ): JSONObject? {
        val body = response.body
            ?: throw McpException("INVALID_RESPONSE", "SSE response has no body", retryable = true)
        if (expectedId == null) return null
        val source = body.source()
        var found: JSONObject? = null
        val parser = McpSseParser { event ->
            val data = event.data.trim()
            if (found == null && data.isNotEmpty()) {
                val obj = try {
                    JSONObject(data)
                } catch (e: JSONException) {
                    throw McpException(
                        "INVALID_RESPONSE",
                        "SSE event data is not valid JSON",
                        retryable = false,
                        cause = e,
                    )
                }
                val objId = if (obj.has("id") && !obj.isNull("id")) obj.opt("id") else null
                val method = obj.opt("method") as? String
                if (!method.isNullOrBlank()) {
                    if (objId != null) {
                        answerServerRequest(config, sessionId, protocolVersion, obj, method)
                    } else {
                        onNotification?.invoke(obj)
                    }
                } else if (expectedId != null) {
                    val matches = when (objId) {
                        is Number -> objId.toLong() == expectedId
                        is String -> objId == expectedId.toString()
                        else -> false
                    }
                    if (matches && (obj.has("result") || obj.has("error"))) {
                        found = obj
                    }
                }
            }
        }
        var totalBytes = 0
        val lineState = SseLineState()
        while (found == null) {
            val line = readSseLine(source, MAX_SSE_LINE_BYTES, lineState)
            if (line == null) {
                break
            }
            totalBytes += line.toByteArray(Charsets.UTF_8).size + 1
            if (totalBytes > MAX_RESPONSE_BYTES) {
                throw McpException(
                    "INVALID_RESPONSE",
                    "SSE response exceeds $MAX_RESPONSE_BYTES bytes",
                    retryable = false,
                )
            }
            parser.feedLine(line)
        }
        if (found == null) parser.end()
        if (expectedId == null) return null
        return found ?: throw McpException(
            "INVALID_RESPONSE",
            "SSE stream ended without a response for request $expectedId",
            retryable = true,
        )
    }

    private class SseLineState {
        var skipLf: Boolean = false
    }

    private fun readSseLine(source: BufferedSource, maxBytes: Int, state: SseLineState): String? {
        if (state.skipLf) {
            state.skipLf = false
            if (source.request(1) && (source.buffer[0].toInt() and 0xFF) == '\n'.code) {
                source.readByte()
            }
        }
        val out = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            if (!source.request(1)) {
                if (!sawAny) return null
                break
            }
            val byte = source.readByte().toInt() and 0xFF
            sawAny = true
            if (byte == '\r'.code) {
                state.skipLf = true
                break
            }
            if (byte == '\n'.code) break
            if (out.size() >= maxBytes) {
                throw McpException(
                    "INVALID_RESPONSE",
                    "SSE line exceeds $maxBytes bytes",
                    retryable = false,
                )
            }
            out.write(byte)
        }
        val bytes = out.toByteArray()
        val length = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
        return String(bytes, 0, length, Charsets.UTF_8)
    }

    private fun answerServerRequest(
        config: McpServerConfig,
        sessionId: String?,
        protocolVersion: String?,
        request: JSONObject,
        method: String,
    ) {
        val reply = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", request.opt("id"))
        if (method == "ping") {
            reply.put("result", JSONObject())
        } else {
            reply.put(
                "error",
                JSONObject()
                    .put("code", -32601)
                    .put("message", "Method not found: $method"),
            )
        }
        try {
            val payload = reply.toString().toRequestBody(JSON_MEDIA_TYPE)
            val httpRequest = buildRequest(
                config = config,
                method = "POST",
                body = payload,
                sessionId = sessionId,
                protocolVersion = protocolVersion,
            )
            val timeout = minOf(config.timeoutMs.coerceAtLeast(1L), 5_000L)
            val client = clientFor(config, allowConnectionRetry = false).newBuilder()
                .callTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(httpRequest).execute().use { }
        } catch (_: Exception) {
            // Ответ на серверный запрос — best effort; основной ответ всё ещё ждём.
        }
    }

    private fun buildRequest(
        config: McpServerConfig,
        method: String,
        body: RequestBody?,
        sessionId: String?,
        protocolVersion: String?,
    ): Request {
        val url = config.url.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid URL")
        if (url.scheme != "http" && url.scheme != "https") {
            throw IllegalArgumentException("Unsupported URL scheme")
        }
        val builder = Request.Builder().url(url)
        var hasContentType = false
        var hasAccept = false
        var hasAuthorization = false
        for ((key, value) in config.headers) {
            when (key.lowercase()) {
                "content-type" -> hasContentType = true
                "accept" -> hasAccept = true
                "authorization" -> hasAuthorization = true
            }
            builder.header(key, value)
        }
        if (!hasContentType) builder.header("Content-Type", "application/json; charset=utf-8")
        if (!hasAccept) builder.header("Accept", "application/json, text/event-stream")
        if (!hasAuthorization && !config.authToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer ${config.authToken}")
        }
        if (!sessionId.isNullOrBlank()) builder.header("Mcp-Session-Id", sessionId)
        if (!protocolVersion.isNullOrBlank()) builder.header("MCP-Protocol-Version", protocolVersion)
        builder.method(method, body)
        return builder.build()
    }

    private fun clientFor(config: McpServerConfig, allowConnectionRetry: Boolean): OkHttpClient {
        val timeout = config.timeoutMs.coerceIn(1L, McpServerConfig.MAX_TIMEOUT_MS)
        return baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(allowConnectionRetry)
            .callTimeout(timeout, TimeUnit.MILLISECONDS)
            .connectTimeout(minOf(timeout, 15_000L), TimeUnit.MILLISECONDS)
            .readTimeout(timeout, TimeUnit.MILLISECONDS)
            .writeTimeout(timeout, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun backoffMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 10)
        return (backoffBaseMs shl shift).coerceAtMost(MAX_BACKOFF_MS)
    }

    private fun safeMessage(message: String?): String =
        (message ?: "").replace(Regex("\\s+"), " ").take(300)

    private fun isTimeout(e: IOException): Boolean =
        e is SocketTimeoutException || e is InterruptedIOException ||
            e.message?.contains("timeout", ignoreCase = true) == true ||
            e.message?.contains("timed out", ignoreCase = true) == true

    private fun isRetryableStatus(status: Int): Boolean =
        status == 408 || status == 425 || status == 429 || status in 500..599

    private fun isRetryableMethod(method: String): Boolean = method in RETRYABLE_METHODS

    private suspend fun <T> execute(
        client: OkHttpClient,
        request: Request,
        block: (Response) -> T,
    ): T = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { block(it) }
                    if (cont.isActive) cont.resumeWith(Result.success(result))
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }
            }
        })
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_BACKOFF_MS = 5_000L
        internal const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        internal const val MAX_SSE_LINE_BYTES = 1 * 1024 * 1024
        private val RETRYABLE_METHODS = setOf(
            "initialize",
            "tools/list",
            "ping",
            "notifications/initialized",
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }
}
