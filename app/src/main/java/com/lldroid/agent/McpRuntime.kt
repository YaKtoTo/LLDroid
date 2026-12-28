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
        connectedManager = null
        managerRef = runCatching {
            val servers = McpConfigCodec.decode(raw)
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
            val enabled = mgr.snapshot().servers.filter { it.enabled }
            if (enabled.isEmpty()) {
                connectedManager = mgr
                return
            }
            for (item in enabled) {
                if (item.status == McpServerStatus.READY) continue
                runCatching { mgr.connect(item.name) }
            }
            val after = mgr.snapshot()
            if (after.servers.any { it.enabled && it.status == McpServerStatus.READY }) {
                connectedManager = mgr
            }
        }
    }

    fun promptSection(): String {
        val mgr = manager() ?: return ""
        return runCatching { mgr.promptSection() }.getOrDefault("")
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
