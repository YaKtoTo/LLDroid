package com.lldroid.agent

import com.lldroid.agent.mcp.client.McpConfigCodec
import com.lldroid.agent.mcp.client.McpManager
import com.lldroid.agent.mcp.client.McpServerStatus
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runtime-обвязка MCP-клиента: конфиг серверов лежит в SharedPreferences
 * (`mcp_servers_json`), менеджер пересоздаётся при изменении конфига.
 */
object McpRuntime {
    @Volatile private var managerRef: McpManager? = null
    @Volatile private var loadedRaw: String? = null
    @Volatile private var connectedManager: McpManager? = null
    @Volatile private var lastAttemptAt: Long = 0L
    private val connectMutex = Mutex()
    private val runtimeScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    @Synchronized
    fun reload() {
        val raw = SettingsManager.mcpServersJson
        if (managerRef != null && raw == loadedRaw) return
        val old = managerRef
        loadedRaw = raw
        val decoded = runCatching { McpConfigCodec.decode(raw) }.getOrNull()
        if (old != null && decoded != null) {
            val toClose = old.reconfigure(decoded)
            if (toClose != null) {
                connectedManager = null
                lastAttemptAt = 0L
                if (toClose.isNotEmpty()) {
                    runtimeScope.launch {
                        for (client in toClose) runCatching { client.close() }
                    }
                }
                return
            }
        }
        connectedManager = null
        lastAttemptAt = 0L
        managerRef = runCatching {
            val servers = decoded ?: McpConfigCodec.decode(raw)
            McpManager(servers)
        }.getOrNull()
        if (old != null && old !== managerRef) {
            runtimeScope.launch { runCatching { old.closeAll() } }
        }
    }

    fun init() {
        reload()
    }

    fun manager(): McpManager? {
        reload()
        return managerRef
    }

    /** Подключает настроенные MCP-серверы один раз (или после смены конфига). */
    suspend fun connectIfNeeded() {
        val mgr = manager() ?: return
        connectMutex.withLock {
            if (connectedManager === mgr) return
            val snapshot = mgr.snapshot()
            val enabled = snapshot.servers.filter { it.enabled }
            if (enabled.isEmpty()) {
                connectedManager = mgr
                return
            }
            val pending = enabled.filter { it.status != McpServerStatus.READY }
            if (pending.isEmpty()) {
                connectedManager = mgr
                return
            }
            val now = System.currentTimeMillis()
            if (lastAttemptAt != 0L && now - lastAttemptAt < 20_000L) return
            lastAttemptAt = now
            try {
                for (item in pending) {
                    try {
                        mgr.connect(item.name)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        lastAttemptAt = 0L
                        throw e
                    } catch (_: Exception) {
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                lastAttemptAt = 0L
                throw e
            }
            val after = mgr.snapshot()
            val allReady = after.servers.filter { it.enabled }.all { it.status == McpServerStatus.READY }
            if (allReady) {
                connectedManager = mgr
                lastAttemptAt = 0L
            }
        }
    }

    fun promptSection(): String {
        val mgr = manager() ?: return ""
        return runCatching { mgr.promptSection() }.getOrDefault("")
    }

    /** Секция для окна контекста, когда серверы ещё не подключены в этой сессии. */
    fun promptSectionForDisplay(): String {
        val section = promptSection()
        if (section.isNotBlank()) return section
        val mgr = manager() ?: return ""
        val configured = runCatching {
            mgr.snapshot().servers.filter { it.enabled }
        }.getOrDefault(emptyList())
        if (configured.isEmpty()) return ""
        return configured.joinToString("\n") { "- ${it.name}: configured, connects on the next run" }
    }

    suspend fun call(params: org.json.JSONObject): String {
        val mgr = manager() ?: return ToolProtocol.errorMessage(
            "MCP_NOT_CONFIGURED",
            "MCP servers are not configured.",
            "Add servers in Settings -> MCP or check the config; then retry.",
        )
        connectIfNeeded()
        return mgr.handleAgentCall(params)
    }
}
