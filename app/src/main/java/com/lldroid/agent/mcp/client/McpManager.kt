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
        val config: McpServerConfig,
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

    fun configs(): List<McpServerConfig> = runtime.values.map { it.config }

    /** Подключает все включённые серверы; ошибки отдельных серверов не прерывают остальные. */
    suspend fun connectAll(): McpUiState {
        for (item in runtime.values.toList()) {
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
        val item = requireRuntime(name)
        if (!item.config.enabled) {
            update(item) {
                it.status = McpServerStatus.DISABLED
                it.error = null
            }
            return snapshot()
        }
        connectMutex.withLock {
            update(item) {
                it.status = McpServerStatus.CONNECTING
                it.init = null
                it.tools = emptyList()
                it.error = null
            }
            try {
                val client = clients.getOrPut(name) { clientFactory(item.config) }
                val init = client.initialize()
                val tools = client.listTools(includeDisallowed = true)
                update(item) {
                    it.status = McpServerStatus.READY
                    it.init = init
                    it.tools = tools
                    it.error = null
                }
            } catch (e: CancellationException) {
                update(item) {
                    it.status = McpServerStatus.IDLE
                    it.init = null
                    it.tools = emptyList()
                    it.error = null
                }
                throw e
            } catch (e: Exception) {
                val failure = McpStructuredErrors.fromThrowable(e)
                update(item) {
                    it.status = McpServerStatus.ERROR
                    it.init = null
                    it.tools = emptyList()
                    it.error = failure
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
        try {
            client?.close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        update(item) {
            it.status = if (it.config.enabled) McpServerStatus.IDLE else McpServerStatus.DISABLED
            it.init = null
            it.tools = emptyList()
            it.error = null
        }
    }

    suspend fun closeAll() {
        connectMutex.withLock {
            stateGeneration.incrementAndGet()
            val items = runtime.values.toList()
            for (item in items) {
                val client = clients.remove(item.config.name)
                try {
                    client?.close()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                update(item) {
                    it.status = if (it.config.enabled) McpServerStatus.CLOSED else McpServerStatus.DISABLED
                    it.init = null
                    it.tools = emptyList()
                    it.error = null
                }
            }
        }
    }

    suspend fun callTool(server: String, tool: String, arguments: JSONObject = JSONObject()): McpCallResult {
        val item = runtime[server]?.takeIf { it.config.enabled }
            ?: throw McpException(
                code = if (runtime.containsKey(server)) "SERVER_DISABLED" else "UNKNOWN_SERVER",
                message = if (runtime.containsKey(server)) {
                    "MCP server '$server' is disabled"
                } else {
                    "Unknown MCP server '$server'"
                },
            )
        if (!item.config.isToolAllowed(tool)) {
            throw McpException(
                "TOOL_NOT_ALLOWED",
                "Tool '$tool' is not in the allow-list of MCP server '$server'",
            )
        }
        val startGeneration = stateGeneration.get()
        val active = clients[server] ?: connectMutex.withLock {
            if (stateGeneration.get() != startGeneration) {
                throw McpException(
                    "TRANSPORT_ERROR",
                    "MCP manager was closed while starting the call",
                    retryable = true,
                )
            }
            clients.getOrPut(server) { clientFactory(item.config) }
        }
        val resolved = active ?: throw McpException(
            "TRANSPORT_ERROR",
            "MCP client for server '$server' is unavailable",
        )
        if (!resolved.isInitialized || item.status != McpServerStatus.READY) {
            connectMutex.withLock {
                if (stateGeneration.get() != startGeneration) {
                    throw McpException(
                        "TRANSPORT_ERROR",
                        "MCP manager was closed while initializing the call",
                        retryable = true,
                    )
                }
                if (!resolved.isInitialized || item.status != McpServerStatus.READY) {
                    update(item) {
                        it.status = McpServerStatus.CONNECTING
                        it.init = null
                        it.tools = emptyList()
                        it.error = null
                    }
                    try {
                        val init = resolved.initialize()
                        val tools = resolved.listTools(includeDisallowed = true)
                        update(item) {
                            it.status = McpServerStatus.READY
                            it.init = init
                            it.tools = tools
                            it.error = null
                        }
                    } catch (e: CancellationException) {
                        update(item) {
                            it.status = McpServerStatus.IDLE
                            it.init = null
                            it.tools = emptyList()
                            it.error = null
                        }
                        throw e
                    } catch (e: Exception) {
                        val failure = McpStructuredErrors.fromThrowable(e)
                        update(item) {
                            it.status = McpServerStatus.ERROR
                            it.init = null
                            it.tools = emptyList()
                            it.error = failure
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
        return resolved.callTool(tool, arguments)
    }

    /** Обработка действия агента `mcp_call` со structured error в формате ToolProtocol. */
    suspend fun handleAgentCall(params: JSONObject): String =
        McpToolMapper.handleCall(params) { server, tool, args -> callTool(server, tool, args) }

    /** Инструменты для системного промпта: только разрешённые и только с READY-серверов. */
    fun agentTools(): List<McpAgentTool> {
        val list = mutableListOf<McpAgentTool>()
        for (item in runtime.values) {
            if (item.status != McpServerStatus.READY || !item.config.enabled) continue
            for (tool in item.tools) {
                if (item.config.isToolAllowed(tool.name)) list.add(McpToolMapper.mapTool(item.config.name, tool))
            }
        }
        return list
    }

    fun promptSection(): String = McpToolMapper.promptSection(agentTools())

    fun snapshot(): McpUiState = McpUiState(
        servers = runtime.values.map { item ->
            val ready = item.status == McpServerStatus.READY
            item.config.toUiItem(
                status = item.status,
                init = if (ready) item.init else null,
                tools = if (ready) item.tools else emptyList(),
                error = item.error,
            )
        },
    )

    private fun requireRuntime(name: String): Runtime =
        runtime[name] ?: throw McpException("UNKNOWN_SERVER", "Unknown MCP server '$name'")

    private fun update(item: Runtime, block: (Runtime) -> Unit) {
        synchronized(runtime) { block(item) }
    }
}
