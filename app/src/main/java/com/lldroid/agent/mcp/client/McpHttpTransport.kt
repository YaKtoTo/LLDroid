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
import org.json.JSONException
import org.json.JSONObject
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
 *   попутно отдавая серверные notifications в [onNotification]);
 * - поддерживает `Mcp-Session-Id` и `MCP-Protocol-Version`;
 * - таймауты берутся из [McpServerConfig.timeoutMs];
 * - повтор с экспоненциальной задержкой для сетевых ошибок/таймаутов/HTTP 408,425,429,5xx;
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
        var attempt = 0
        while (true) {
            try {
                return postOnce(config, body, sessionId, protocolVersion, expectedId, onNotification)
            } catch (e: McpException) {
                if (!e.retryable || attempt >= config.maxRetries) throw e
                attempt++
                sleeper(backoffMs(attempt))
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("MCP request cancelled", e)
                }
                val timeout = isTimeout(e)
                val code = if (timeout) "TIMEOUT" else "TRANSPORT_ERROR"
                val retryable = !(e is SSLException)
                if (!retryable || attempt >= config.maxRetries) {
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
    suspend fun deleteSession(config: McpServerConfig, sessionId: String) {
        if (sessionId.isBlank()) return
        try {
            val request = try {
                buildRequest(
                    config = config,
                    method = "DELETE",
                    body = null,
                    sessionId = sessionId,
                    protocolVersion = null,
                )
            } catch (e: IllegalArgumentException) {
                throw McpException("INVALID_CONFIG", "Invalid MCP server URL or headers")
            }
            val timeout = config.timeoutMs.coerceIn(1L, 5_000L)
            val client = clientFor(config).newBuilder()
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
        val client = clientFor(config)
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
                val snippet = response.peekBody(MAX_ERROR_BODY_BYTES).string().trim().replace(Regex("\\s+"), " ")
                val suffix = if (snippet.isEmpty()) "" else ": ${snippet.take(MAX_ERROR_BODY_CHARS)}"
                throw McpException(
                    code = "HTTP_ERROR",
                    message = "MCP server returned HTTP $status$suffix",
                    retryable = isRetryableStatus(status),
                )
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("text/event-stream")) {
                val json = readSseResponse(response, expectedId, onNotification)
                McpPostOutcome(json = json, sessionId = responseSession)
            } else {
                val text = response.body?.string().orEmpty()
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

    private fun readSseResponse(
        response: Response,
        expectedId: Long?,
        onNotification: ((JSONObject) -> Unit)?,
    ): JSONObject? {
        val body = response.body
            ?: throw McpException("INVALID_RESPONSE", "SSE response has no body", retryable = true)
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
                if (expectedId != null) {
                    val objId = if (obj.has("id") && !obj.isNull("id")) obj.opt("id") else null
                    val matches = when (objId) {
                        is Number -> objId.toLong() == expectedId
                        is String -> objId == expectedId.toString()
                        else -> false
                    }
                    if (matches && (obj.has("result") || obj.has("error"))) {
                        found = obj
                    } else if (obj.has("method") && objId == null) {
                        onNotification?.invoke(obj)
                    }
                }
            }
        }
        while (found == null) {
            val line = source.readUtf8Line() ?: break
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

    private fun clientFor(config: McpServerConfig): OkHttpClient {
        val timeout = config.timeoutMs.coerceIn(1L, McpServerConfig.MAX_TIMEOUT_MS)
        return baseClient.newBuilder()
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
        private const val MAX_ERROR_BODY_BYTES = 1024L
        private const val MAX_ERROR_BODY_CHARS = 300

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
