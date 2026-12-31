package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Координатор нескольких MCP-серверов: подключение, кэш инструментов,
 * UI-снимок и обработка действия агента `mcp_call`.
 *
 * Не зависит от Android: принимает список [McpServerConfig] и фабрику клиентов.
 * Не хранит секреты в UI-модели; конкурентные вызовы разных серверов допустимы,
 * состояние подключаемых серверов меняется под Mutex.
 */
class McpManager(
    servers: List<McpServerConfig>,
    private val clientFactory: (McpServerConfig) -> McpClient = { McpClient(it) },
) {
    private class Runtime(
        var config: McpServerConfig,
        @Volatile var status: McpServerStatus,
        @Volatile var init: McpInitializeResult? = null,
        @Volatile var tools: List<McpTool> = emptyList(),
        @Volatile var error: McpStructuredFailure? = null,
    )

    private val runtime = LinkedHashMap<String, Runtime>()
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val connectMutex = Mutex()
    private val stateGeneration = AtomicLong(0L)

    init {
        for (config in servers) {
            runtime[config.name] = Runtime(
                config = config,
                status = if (config.enabled) McpServerStatus.IDLE else McpServerStatus.DISABLED,
            )
        }
    }

    fun configs(): List<McpServerConfig> = synchronized(runtime) { runtime.values.map { it.config } }

    /**
     * Применяет изменения конфигурации без пересоединения неизменённых серверов.
     * Возвращает клиентов, которых нужно закрыть, или null, если нужно полное пересоздание
     * (изменились параметры соединения существующего сервера).
     */
    fun reconfigure(servers: List<McpServerConfig>): List<McpClient>? {
        val next = servers.associateBy { it.name }
        synchronized(runtime) {
            for ((name, item) in runtime) {
                val cfg = next[name] ?: continue
                val cur = item.config
                if (cfg.url != cur.url ||
                    cfg.authToken != cur.authToken ||
                    cfg.headers != cur.headers ||
                    cfg.protocolVersion != cur.protocolVersion ||
                    cfg.timeoutMs != cur.timeoutMs ||
                    cfg.maxRetries != cur.maxRetries ||
                    cfg.allowedTools != cur.allowedTools
                ) {
                    return null
                }
            }
            val toClose = ArrayList<McpClient>()
            val removed = runtime.keys.filter { it !in next }
            for (name in removed) {
                runtime.remove(name)
                clients.remove(name)?.let { toClose += it }
            }
            for (cfg in servers) {
                val existing = runtime[cfg.name]
                if (existing == null) {
                    runtime[cfg.name] = Runtime(
                        config = cfg,
                        status = if (cfg.enabled) McpServerStatus.IDLE else McpServerStatus.DISABLED,
                    )
                } else {
                    val wasEnabled = existing.config.enabled
                    existing.config = cfg
                    if (!cfg.enabled) {
                        clients.remove(cfg.name)?.let { toClose += it }
                        existing.status = McpServerStatus.DISABLED
                        existing.init = null
                        existing.tools = emptyList()
                        existing.error = null
                    } else if (!wasEnabled) {
                        existing.status = McpServerStatus.IDLE
                        existing.init = null
                        existing.tools = emptyList()
                        existing.error = null
                    }
                }
            }
            // preserve deterministic order matching config list
            val ordered = LinkedHashMap<String, Runtime>()
            for (cfg in servers) runtime[cfg.name]?.let { ordered[cfg.name] = it }
            runtime.clear()
            runtime.putAll(ordered)
            return toClose
        }
    }

    /** Подключает все включённые серверы; ошибки отдельных серверов не прерывают остальные. */
    suspend fun connectAll(): McpUiState {
        val items = synchronized(runtime) { runtime.values.toList() }
        for (item in items) {
            if (!item.config.enabled) continue
            try {
                connect(item.config.name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Состояние ошибки уже записано в connect().
            }
        }
        return snapshot()
    }

    /** Подключает сервер и загружает полный список инструментов (для UI с флагом allowed). */
    suspend fun connect(name: String): McpUiState {
        connectMutex.withLock {
            val item = requireRuntime(name)
            val canonical = item.config.name
            if (!item.config.enabled) {
                update(item) {
                    it.status = McpServerStatus.DISABLED
                    it.error = null
                }
                return@withLock
            }
            update(item) {
                it.status = McpServerStatus.CONNECTING
                it.init = null
                it.tools = emptyList()
                it.error = null
            }
            try {
                val client = clients.getOrPut(canonical) { clientFactory(item.config) }
                val init = client.initialize()
                val tools = client.listTools(includeDisallowed = true)
                val stillPresent = synchronized(runtime) { runtime[canonical] === item && item.config.enabled }
                if (!stillPresent) {
                    clients.remove(canonical)?.let { orphan -> runCatching { orphan.close() } }
                    return@withLock
                }
                update(item) {
                    it.status = McpServerStatus.READY
                    it.init = init
                    it.tools = tools
                    it.error = null
                }
            } catch (e: CancellationException) {
                val stillPresent = synchronized(runtime) { runtime[canonical] === item && item.config.enabled }
                if (stillPresent) {
                    update(item) {
                        it.status = McpServerStatus.IDLE
                        it.init = null
                        it.tools = emptyList()
                        it.error = null
                    }
                } else {
                    clients.remove(canonical)?.let { orphan -> runCatching { orphan.close() } }
                }
                throw e
            } catch (e: Exception) {
                val stillPresent = synchronized(runtime) { runtime[canonical] === item && item.config.enabled }
                if (stillPresent) {
                    val failure = McpStructuredErrors.fromThrowable(e)
                    update(item) {
                        it.status = McpServerStatus.ERROR
                        it.init = null
                        it.tools = emptyList()
                        it.error = failure
                    }
                } else {
                    clients.remove(canonical)?.let { orphan -> runCatching { orphan.close() } }
                }
                throw e
            }
        }
        return snapshot()
    }

    suspend fun disconnect(name: String): McpUiState {
        val item = requireRuntime(name)
        connectMutex.withLock {
            stateGeneration.incrementAndGet()
            disconnectLocked(item)
        }
        return snapshot()
    }

    private suspend fun disconnectLocked(item: Runtime) {
        val client = clients.remove(item.config.name)
        update(item) {
            it.status = if (it.config.enabled) McpServerStatus.IDLE else McpServerStatus.DISABLED
            it.init = null
            it.tools = emptyList()
            it.error = null
        }
        try {
            client?.close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    suspend fun closeAll() {
        connectMutex.withLock {
            stateGeneration.incrementAndGet()
            val items = synchronized(runtime) { runtime.values.toList() }
            for (item in items) {
                val client = clients.remove(item.config.name)
                update(item) {
                    it.status = if (it.config.enabled) McpServerStatus.CLOSED else McpServerStatus.DISABLED
                    it.init = null
                    it.tools = emptyList()
                    it.error = null
                }
                try {
                    client?.close()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    suspend fun callTool(server: String, tool: String, arguments: JSONObject = JSONObject()): McpCallResult {
        val canonical = resolveName(server)
        val item = canonical?.let { key -> synchronized(runtime) { runtime[key] } }
        val activeItem = item?.takeIf { it.config.enabled }
            ?: throw McpException(
                code = if (item != null) "SERVER_DISABLED" else "UNKNOWN_SERVER",
                message = if (item != null) {
                    "MCP server '$server' is disabled"
                } else {
                    "Unknown MCP server '$server'"
                },
            )
        val runtimeKey = activeItem.config.name
        if (!activeItem.config.isToolAllowed(tool)) {
            throw McpException(
                "TOOL_NOT_ALLOWED",
                "Tool '$tool' is not in the allow-list of MCP server '$server'",
            )
        }
        fun requireStillActive() {
            val valid = synchronized(runtime) { runtime[runtimeKey] === activeItem && activeItem.config.enabled }
            if (!valid) {
                throw McpException("SERVER_DISABLED", "MCP server '$server' was disabled or removed")
            }
        }
        val startGeneration = stateGeneration.get()
        val active = clients[runtimeKey] ?: connectMutex.withLock {
            if (stateGeneration.get() != startGeneration) {
                throw McpException(
                    "TRANSPORT_ERROR",
                    "MCP manager was closed while starting the call",
                    retryable = true,
                )
            }
            requireStillActive()
            clients.getOrPut(runtimeKey) { clientFactory(activeItem.config) }
        }
        val resolved = active ?: throw McpException(
            "TRANSPORT_ERROR",
            "MCP client for server '$server' is unavailable",
        )
        if (!resolved.isInitialized || activeItem.status != McpServerStatus.READY) {
            connectMutex.withLock {
                if (stateGeneration.get() != startGeneration) {
                    throw McpException(
                        "TRANSPORT_ERROR",
                        "MCP manager was closed while initializing the call",
                        retryable = true,
                    )
                }
                requireStillActive()
                if (!resolved.isInitialized || activeItem.status != McpServerStatus.READY) {
                    update(activeItem) {
                        it.status = McpServerStatus.CONNECTING
                        it.init = null
                        it.tools = emptyList()
                        it.error = null
                    }
                    try {
                        val init = resolved.initialize()
                        val tools = resolved.listTools(includeDisallowed = true)
                        val stillActive = synchronized(runtime) {
                            runtime[runtimeKey] === activeItem && activeItem.config.enabled
                        }
                        if (!stillActive) {
                            clients.remove(runtimeKey)?.let { orphan -> runCatching { orphan.close() } }
                            throw McpException(
                                "SERVER_DISABLED",
                                "MCP server '$server' was disabled or removed",
                            )
                        }
                        update(activeItem) {
                            it.status = McpServerStatus.READY
                            it.init = init
                            it.tools = tools
                            it.error = null
                        }
                    } catch (e: CancellationException) {
                        val stillActive = synchronized(runtime) {
                            runtime[runtimeKey] === activeItem && activeItem.config.enabled
                        }
                        if (stillActive) {
                            update(activeItem) {
                                it.status = McpServerStatus.IDLE
                                it.init = null
                                it.tools = emptyList()
                                it.error = null
                            }
                        } else {
                            clients.remove(runtimeKey)?.let { orphan -> runCatching { orphan.close() } }
                        }
                        throw e
                    } catch (e: Exception) {
                        val stillActive = synchronized(runtime) {
                            runtime[runtimeKey] === activeItem && activeItem.config.enabled
                        }
                        if (stillActive) {
                            val failure = McpStructuredErrors.fromThrowable(e)
                            update(activeItem) {
                                it.status = McpServerStatus.ERROR
                                it.init = null
                                it.tools = emptyList()
                                it.error = failure
                            }
                        } else {
                            clients.remove(runtimeKey)?.let { orphan -> runCatching { orphan.close() } }
                        }
                        throw e
                    }
                }
            }
        }
        if (stateGeneration.get() != startGeneration) {
            throw McpException(
                "TRANSPORT_ERROR",
                "MCP manager was closed before the call was sent",
                retryable = true,
            )
        }
        requireStillActive()
        return resolved.callTool(tool, arguments)
    }

    /** Обработка действия агента `mcp_call` со structured error в формате ToolProtocol. */
    suspend fun handleAgentCall(params: JSONObject): String =
        McpToolMapper.handleCall(params) { server, tool, args -> callTool(server, tool, args) }

    /** Инструменты для системного промпта: только разрешённые и только с READY-серверов. */
    fun agentTools(): List<McpAgentTool> {
        val list = mutableListOf<McpAgentTool>()
        val items = synchronized(runtime) { runtime.values.toList() }
        for (item in items) {
            if (item.status != McpServerStatus.READY || !item.config.enabled) continue
            for (tool in item.tools) {
                if (item.config.isToolAllowed(tool.name)) list.add(McpToolMapper.mapTool(item.config.name, tool))
            }
        }
        return list
    }

    fun promptSection(): String = McpToolMapper.promptSection(agentTools())

    fun snapshot(): McpUiState = McpUiState(
        servers = synchronized(runtime) { runtime.values.toList() }.map { item ->
            val ready = item.status == McpServerStatus.READY
            item.config.toUiItem(
                status = item.status,
                init = if (ready) item.init else null,
                tools = if (ready) item.tools else emptyList(),
                error = item.error,
            )
        },
    )

    private fun resolveName(name: String): String? = synchronized(runtime) {
        if (runtime.containsKey(name)) {
            name
        } else {
            runtime.values.firstOrNull { it.config.name.equals(name, ignoreCase = true) }?.config?.name
        }
    }

    private fun requireRuntime(name: String): Runtime {
        val canonical = resolveName(name)
            ?: throw McpException("UNKNOWN_SERVER", "Unknown MCP server '$name'")
        return synchronized(runtime) { runtime[canonical] }
            ?: throw McpException("UNKNOWN_SERVER", "Unknown MCP server '$name'")
    }

    private fun update(item: Runtime, block: (Runtime) -> Unit) {
        synchronized(runtime) { block(item) }
    }
}
