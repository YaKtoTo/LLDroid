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
    @Volatile private var reloadGeneration: Long = 0L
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
        reloadGeneration++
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

    /** Подключает настроенные MCP-серверы; недоступные не блокируют запуск агента. */
    suspend fun connectIfNeeded() {
        val mgr = manager() ?: return
        connectMutex.withLock {
            if (connectedManager === mgr) return
            val gen = reloadGeneration
            val now = System.currentTimeMillis()
            if (lastAttemptAt != 0L && now - lastAttemptAt < 20_000L) return
            val enabled = mgr.snapshot().servers.filter { it.enabled }
            if (enabled.isEmpty()) {
                connectedManager = mgr
                return
            }
            lastAttemptAt = now
            try {
                val budgetStart = System.currentTimeMillis()
                for (item in enabled) {
                    if (item.status == McpServerStatus.READY) continue
                    val elapsed = System.currentTimeMillis() - budgetStart
                    val remaining = 3_000L - elapsed
                    if (remaining <= 0L) break
                    try {
                        kotlinx.coroutines.withTimeoutOrNull(minOf(1_500L, remaining)) {
                            mgr.connect(item.name)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                lastAttemptAt = 0L
                throw e
            }
            if (gen != reloadGeneration || managerRef !== mgr) return
            connectedManager = mgr
            lastAttemptAt = 0L
            val failed = mgr.snapshot().servers.filter {
                it.enabled && it.status != McpServerStatus.READY && it.status != McpServerStatus.CONNECTING
            }
            if (failed.isNotEmpty()) {
                val failedNames = failed.map { it.name }.toSet()
                runtimeScope.launch {
                    var attempt = 0
                    while (managerRef === mgr && gen == reloadGeneration && attempt < 30) {
                        attempt++
                        kotlinx.coroutines.delay(
                            if (attempt <= 3) 30_000L * attempt else 300_000L,
                        )
                        if (managerRef !== mgr || gen != reloadGeneration) break
                        val still = mgr.snapshot().servers.filter { s ->
                            val code = s.errorCode.orEmpty()
                            val msg = s.errorMessage.orEmpty()
                            val permanent = !s.errorRetryable ||
                                code in setOf("INVALID_CONFIG", "INVALID_PARAMS") ||
                                msg.contains("HTTP 401") || msg.contains("HTTP 403") ||
                                msg.contains("HTTP 404")
                            s.enabled && s.name in failedNames &&
                                s.status != McpServerStatus.READY &&
                                s.status != McpServerStatus.CONNECTING &&
                                !permanent
                        }
                        if (still.isEmpty()) break
                        for (item in still) {
                            try {
                                mgr.connect(item.name)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        }
    }

    /** Ручное отключение из UI: разрешить следующему run переподключиться. */
    fun markDisconnected() {
        connectedManager = null
        lastAttemptAt = 0L
        // Останавливаем фоновый retry-loop: ручное отключение не должно переподключаться.
        reloadGeneration++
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
