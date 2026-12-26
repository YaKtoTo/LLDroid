package com.lldroid.agent

import com.lldroid.agent.mcp.client.McpConfigCodec
import com.lldroid.agent.mcp.client.McpManager

/**
 * Runtime-обвязка MCP-клиента: конфиг серверов лежит в SharedPreferences
 * (`mcp_servers_json`), менеджер пересоздаётся при изменении конфига.
 */
object McpRuntime {
    @Volatile private var managerRef: McpManager? = null
    @Volatile private var loadedRaw: String? = null
    @Volatile private var connectedOnce: Boolean = false

    @Synchronized
    fun reload() {
        val raw = SettingsManager.mcpServersJson
        if (managerRef != null && raw == loadedRaw) return
        loadedRaw = raw
        connectedOnce = false
        managerRef = runCatching {
            val servers = McpConfigCodec.decode(raw)
            McpManager(servers)
        }.getOrNull()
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
        if (connectedOnce) return
        connectedOnce = true
        runCatching { mgr.connectAll() }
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
