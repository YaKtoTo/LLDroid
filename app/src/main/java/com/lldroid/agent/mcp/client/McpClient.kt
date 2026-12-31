package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * Клиент одного MCP-сервера (Streamable HTTP/SSE, JSON-RPC 2.0).
 *
 * Поддерживает: initialize + notifications/initialized, tools/list (с пагинацией
 * по nextCursor), tools/call. Allow-list из [McpServerConfig.allowedTools]
 * применяется и к списку инструментов, и к вызову.
 *
 * Экземпляр потокобезопасен для параллельных вызовов (initialize под Mutex,
 * id запросов атомарные). Отмена корутины отменяет HTTP-вызов.
 */
class McpClient(
    val config: McpServerConfig,
    private val transport: McpHttpTransport = McpHttpTransport(),
    private val onNotification: ((JSONObject) -> Unit)? = null,
) {
    private val nextId = AtomicLong(1L)
    private val initMutex = Mutex()

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var negotiatedVersion: String? = null

    @Volatile
    private var initResult: McpInitializeResult? = null

    @Volatile
    private var closed = false

    val isInitialized: Boolean get() = initResult != null
    val currentSessionId: String? get() = sessionId
    val currentProtocolVersion: String? get() = negotiatedVersion

    suspend fun initialize(): McpInitializeResult {
        val existing = initResult
        if (existing != null) return existing
        return initMutex.withLock {
            val again = initResult
            if (again != null) return@withLock again
            if (closed) throw McpException("TRANSPORT_ERROR", "MCP client is closed", retryable = false)
            val params = JSONObject()
                .put("protocolVersion", config.protocolVersion)
                .put("capabilities", JSONObject())
                .put(
                    "clientInfo",
                    JSONObject()
                        .put("name", "LLDroid")
                        .put("version", CLIENT_VERSION),
                )
            val id = nextId.getAndIncrement()
            val outcome = transport.post(
                config = config,
                body = McpJsonRpc.request(id, "initialize", params),
                sessionId = sessionId,
                protocolVersion = null,
                expectedId = id,
                onNotification = onNotification,
            )
            val effectiveSession = outcome.sessionId ?: sessionId
            val version: String
            val parsed: McpInitializeResult
            try {
                val result = McpJsonRpc.parseResult(id, outcome.json)
                version = result.strSafe("protocolVersion", "").trim()
                if (version.isEmpty() || version !in McpProtocol.SUPPORTED_VERSIONS) {
                    throw McpException(
                        "PROTOCOL_ERROR",
                        "Unsupported MCP protocol version: '${version.ifEmpty { "<missing>" }}'",
                        retryable = false,
                    )
                }
                parsed = McpInitializeResult(
                    protocolVersion = version,
                    capabilities = result.optJSONObject("capabilities") ?: JSONObject(),
                    serverInfo = result.optJSONObject("serverInfo") ?: JSONObject(),
                    instructions = result.strSafe("instructions", "").takeIf { it.isNotBlank() },
                    sessionId = outcome.sessionId,
                )
            } catch (e: CancellationException) {
                cleanupFailedInit(effectiveSession)
                throw e
            } catch (e: Exception) {
                cleanupFailedInit(effectiveSession)
                throw e
            }
            // notifications/initialized — без id, ответ обычно 202 Accepted.
            // Публикуем sessionId/negotiatedVersion только после успешной нотификации,
            // чтобы ошибка не оставила полуживую сессию на сервере.
            try {
                transport.post(
                    config = config,
                    body = McpJsonRpc.notification("notifications/initialized", null),
                    sessionId = effectiveSession,
                    protocolVersion = version,
                    expectedId = null,
                    onNotification = onNotification,
                )
            } catch (e: CancellationException) {
                cleanupFailedInit(effectiveSession, version)
                throw e
            } catch (e: Exception) {
                cleanupFailedInit(effectiveSession, version)
                throw e
            }
            if (closed) {
                cleanupFailedInit(effectiveSession, version)
                throw McpException("TRANSPORT_ERROR", "MCP client is closed", retryable = false)
            }
            sessionId = effectiveSession
            negotiatedVersion = version
            initResult = parsed
            parsed
        }
    }

    suspend fun ensureInitialized(): McpInitializeResult = initResult ?: initialize()

    /**
     * Запрашивает инструменты сервера (все страницы по nextCursor).
     * По умолчанию возвращает только разрешённые allow-list'ом инструменты.
     */
    suspend fun listTools(includeDisallowed: Boolean = false): List<McpTool> {
        ensureInitialized()
        val tools = mutableListOf<McpTool>()
        val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            if (++pages > MAX_LIST_PAGES) {
                throw McpException("PROTOCOL_ERROR", "tools/list pagination limit exceeded")
            }
            val params = if (cursor == null) JSONObject() else JSONObject().put("cursor", cursor)
            val result = request("tools/list", params)
            val array: JSONArray? = result.optJSONArray("tools")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val tool = McpTool.fromJson(obj)
                    if (tool.name.isBlank()) continue
                    if (includeDisallowed || config.isToolAllowed(tool.name)) tools.add(tool)
                }
            }
            val next = result.strSafe("nextCursor", "").trim()
            if (next.isEmpty()) break
            if (!seenCursors.add(next)) {
                throw McpException("PROTOCOL_ERROR", "tools/list returned a duplicate cursor")
            }
            cursor = next
        } while (cursor != null)
        return tools
    }

    suspend fun callTool(name: String, arguments: JSONObject = JSONObject()): McpCallResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            throw McpException("INVALID_PARAMS", "Tool name is required")
        }
        if (!config.isToolAllowed(trimmed)) {
            throw McpException(
                "TOOL_NOT_ALLOWED",
                "Tool '$trimmed' is not in the allow-list of MCP server '${config.name}'",
            )
        }
        ensureInitialized()
        val params = JSONObject()
            .put("name", trimmed)
            .put("arguments", arguments)
        val result = request("tools/call", params)
        val content = mutableListOf<McpContent>()
        val array = result.optJSONArray("content")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                content.add(McpContent.fromJson(item))
            }
        }
        return McpCallResult(
            content = content,
            isError = result.optBoolean("isError", false),
            structuredContent = result.optJSONObject("structuredContent"),
            raw = result,
        )
    }

    suspend fun close() {
        val current = initMutex.withLock {
            closed = true
            val existing = sessionId
            val version = negotiatedVersion
            sessionId = null
            negotiatedVersion = null
            initResult = null
            existing to version
        }
        val currentSession = current.first
        if (!currentSession.isNullOrBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                    transport.deleteSession(config, currentSession, current.second)
                }
            }
        }
    }

    private suspend fun cleanupFailedInit(
        session: String?,
        protocolVersion: String? = negotiatedVersion,
    ) {
        if (session.isNullOrBlank()) return
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                    transport.deleteSession(config, session, protocolVersion)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun request(method: String, params: JSONObject?): JSONObject {
        if (closed) throw McpException("TRANSPORT_ERROR", "MCP client is closed", retryable = false)
        val usedSession = sessionId
        return try {
            requestOnce(method, params)
        } catch (e: McpException) {
            val msg = e.message ?: ""
            val expired = usedSession != null && e.code == "HTTP_ERROR" &&
                (msg.contains("HTTP 404") || msg.contains("HTTP 400"))
            if (!expired) throw e
            initMutex.withLock {
                if (sessionId == usedSession) {
                    sessionId = null
                    negotiatedVersion = null
                    initResult = null
                }
            }
            // tools/call не повторяем (неидемпотентный инструмент), но мёртвую
            // сессию уже сбросили — следующий вызов переинициализируется.
            if (method == "tools/call") throw e
            initialize()
            requestOnce(method, params)
        }
    }

    private suspend fun requestOnce(method: String, params: JSONObject?): JSONObject {
        val id = nextId.getAndIncrement()
        val outcome = transport.post(
            config = config,
            body = McpJsonRpc.request(id, method, params),
            sessionId = sessionId,
            protocolVersion = negotiatedVersion ?: if (method == "initialize") null else config.protocolVersion,
            expectedId = id,
            onNotification = onNotification,
        )
        return McpJsonRpc.parseResult(id, outcome.json)
    }

    companion object {
        const val CLIENT_VERSION = "1.0.0"
        private const val MAX_LIST_PAGES = 100
    }
}
