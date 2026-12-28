package com.lldroid.agent.mcp

import com.lldroid.agent.connector.ConnectorException
import com.lldroid.agent.connector.ConnectorShell
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter

enum class McpToolCategory { READ, INPUT, SHELL, CONTROL, DIAGNOSTIC }

data class McpToolSpec(
    val name: String,
    val title: String,
    val description: String,
    val inputSchema: JSONObject,
    val timeoutMs: Long,
    val category: McpToolCategory,
    val readOnlyHint: Boolean = false,
    val extraValidate: ((JSONObject) -> McpToolException?)? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("title", title)
        put("description", description)
        put("inputSchema", inputSchema)
        put(
            "annotations",
            JSONObject()
                .put("readOnlyHint", readOnlyHint)
                .put("openWorldHint", false),
        )
    }
}

/**
 * Политика MCP-сервера: bearer-token, allow-list инструментов и read-only режим.
 * Проверка токена выполняется за постоянное время.
 */
data class McpPolicy(
    val authToken: String? = null,
    val requireAuth: Boolean = !authToken.isNullOrBlank(),
    val allowedTools: Set<String>? = null,
    val readOnly: Boolean = false,
) {
    init {
        require(!requireAuth || !authToken.isNullOrBlank()) {
            "authToken is required when requireAuth=true"
        }
    }

    fun authorize(providedToken: String?): Boolean {
        if (!requireAuth) return true
        val expected = authToken ?: return false
        val provided = providedToken ?: return false
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8),
        )
    }

    fun allowsTool(tool: McpToolSpec): Boolean {
        if (allowedTools != null && tool.name !in allowedTools) return false
        if (readOnly && tool.category in setOf(McpToolCategory.INPUT, McpToolCategory.SHELL)) {
            return false
        }
        return true
    }

    fun visibleTools(all: List<McpToolSpec>): List<McpToolSpec> = all.filter(::allowsTool)

    fun visibleToolNames(all: List<McpToolSpec> = McpToolCatalog.tools): List<String> =
        visibleTools(all).map { it.name }
}

data class McpServerConfig(
    val policy: McpPolicy = McpPolicy(),
    val maxToolTimeoutMs: Long = 60_000L,
    val maxRequestBytes: Int = McpProtocol.MAX_REQUEST_BYTES,
)

/** Мост MCP-инструментов к LACP/устройству. Реализация подключается в ConnectorService. */
interface McpDeviceBridge {
    suspend fun uiSnapshot(params: JSONObject): JSONObject
    suspend fun tap(params: JSONObject): JSONObject
    suspend fun launchApp(params: JSONObject): JSONObject
    suspend fun shellReadonly(params: JSONObject): JSONObject
    suspend fun stop(params: JSONObject): JSONObject
    suspend fun doctor(params: JSONObject): JSONObject
}

/** Транспорт LACP: ConnectorService/хост передаёт method+params и получает result. */
fun interface McpLacpTransport {
    suspend fun request(method: String, params: JSONObject): JSONObject
}

/**
 * Готовый адаптер MCP -> LACP 0.1.
 * `onStopRun` подключается к AgentCore/AgentSession, чтобы `stop(target="run"|"all")`
 * останавливал локальный run, а не только коннектор.
 */
class LacpDeviceBridge(
    private val transport: McpLacpTransport,
    private val onStopRun: (suspend (String) -> Boolean)? = null,
) : McpDeviceBridge {
    override suspend fun uiSnapshot(params: JSONObject): JSONObject {
        val mapped = JSONObject()
        if (params.has("includeInvisible")) mapped.put("includeInvisible", params.getBoolean("includeInvisible"))
        if (params.has("maxNodes")) mapped.put("maxNodes", params.getInt("maxNodes"))
        if (params.has("focusedPackage")) mapped.put("focusedPackage", params.getString("focusedPackage"))
        return transport.request("ui.snapshot", mapped)
    }

    override suspend fun tap(params: JSONObject): JSONObject {
        val mapped = JSONObject()
            .put("snapshotId", params.getLong("snapshotId"))
            .put("x", params.getInt("x"))
            .put("y", params.getInt("y"))
        if (params.has("durationMs")) mapped.put("durationMs", params.getInt("durationMs"))
        return transport.request("input.tap", mapped)
    }

    override suspend fun launchApp(params: JSONObject): JSONObject {
        val mapped = JSONObject()
            .put("snapshotId", params.getLong("snapshotId"))
            .put("package", params.getString("package"))
        return transport.request("app.launch", mapped)
    }

    override suspend fun shellReadonly(params: JSONObject): JSONObject {
        val mapped = JSONObject()
            .put("snapshotId", params.getLong("snapshotId"))
            .put("command", params.getString("command"))
        if (params.has("timeoutMs")) mapped.put("timeoutMs", params.getLong("timeoutMs"))
        return transport.request("shell.exec", mapped)
    }

    override suspend fun stop(params: JSONObject): JSONObject {
        val target = params.optString("target", "all")
        val reason = params.optString("reason", "")
        var runStopped: Boolean? = null
        var connectorStopped: Boolean? = null
        if (target != "connector") {
            val stopRun = onStopRun
                ?: throw McpToolException(
                    code = McpErrorCodes.CODE_UNSUPPORTED,
                    message = "Stopping an agent run is not connected in this build",
                    hint = "Wire onStopRun in LacpDeviceBridge or use target=\"connector\".",
                )
            runStopped = stopRun(reason)
        }
        if (target != "run") {
            val response = transport.request("connector.stop", JSONObject())
            connectorStopped = response.optBoolean("stopped", false)
        }
        val stopped = when (target) {
            "run" -> runStopped == true
            "connector" -> connectorStopped == true
            else -> runStopped == true && connectorStopped == true
        }
        return JSONObject().apply {
            put("ok", stopped)
            put("stopped", stopped)
            put("target", target)
            if (runStopped != null) put("runStopped", runStopped)
            if (connectorStopped != null) put("connectorStopped", connectorStopped)
            put("reason", reason)
        }
    }

    override suspend fun doctor(params: JSONObject): JSONObject {
        val checks = JSONArray()
        var allOk = true
        val data = JSONObject()

        suspend fun check(
            name: String,
            method: String,
            required: Boolean = true,
        ): JSONObject? {
            return try {
                val result = transport.request(method, JSONObject())
                checks.put(
                    JSONObject()
                        .put("name", name)
                        .put("method", method)
                        .put("ok", true),
                )
                result
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                allOk = false
                if (required) {
                    checks.put(
                        JSONObject()
                            .put("name", name)
                            .put("method", method)
                            .put("ok", false)
                            .put("error", (e as? ConnectorException)?.code ?: e.javaClass.simpleName)
                            .put("reason", e.message ?: "failed"),
                    )
                }
                null
            }
        }

        // connector.ping обязателен; остальные проверки диагностические.
        check("ping", "connector.ping")
        check("accessibility", "accessibility.status")?.let {
            data.put("accessibility", it)
            if (!it.optBoolean("available", false)) allOk = false
        }
        check("device", "device.info")?.let { data.put("device", it) }
        check("foregroundApp", "app.current")?.let { data.put("foregroundApp", it) }

        return JSONObject().apply {
            put("ok", allOk)
            put("checks", checks)
            for (key in data.keys()) put(key, data.opt(key))
            put("checkedAt", DateTimeFormatter.ISO_INSTANT.format(Instant.now()))
        }
    }
}

object McpToolCatalog {
    private fun schema(block: JSONObject.() -> Unit): JSONObject = JSONObject().apply(block)

    private fun stringProp(
        description: String,
        minLength: Int = 1,
        maxLength: Int = 4000,
        pattern: String? = null,
        options: List<String>? = null,
    ): JSONObject = JSONObject().apply {
        put("type", "string")
        put("description", description)
        if (minLength > 0) put("minLength", minLength)
        put("maxLength", maxLength)
        if (pattern != null) put("pattern", pattern)
        if (options != null) put("enum", JSONArray(options))
    }

    private fun intProp(description: String, minimum: Int? = null, maximum: Int? = null): JSONObject =
        JSONObject().apply {
            put("type", "integer")
            put("description", description)
            if (minimum != null) put("minimum", minimum)
            if (maximum != null) put("maximum", maximum)
        }

    private val packagePattern = "^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$"

    private fun validateShellReadonly(params: JSONObject): McpToolException? {
        val command = params.optString("command", "")
        if (command.contains('\u0000') || command.contains('\n') || command.contains('\r')) {
            return McpToolException(
                code = McpErrorCodes.CODE_INVALID_PARAMS,
                message = "shell_readonly: command must be a single line without control characters",
                hint = "Pass one read-only command, e.g. getprop ro.build.version.release.",
            )
        }
        return try {
            val argv = ConnectorShell.parse(command)
            ConnectorShell.validate(argv)
            null
        } catch (e: ConnectorException) {
            McpToolException(
                code = e.code,
                message = e.message,
                hint = when (e.code) {
                    "FORBIDDEN" -> "Only read-only allowlisted commands are permitted; use doctor instead."
                    else -> "Pass a single valid read-only command string."
                },
                retryable = false,
                details = e.details,
            )
        }
    }

    val tools: List<McpToolSpec> = listOf(
        McpToolSpec(
            name = "ui_snapshot",
            title = "UI snapshot",
            description = "Capture the current accessibility UI tree as a LACP snapshot. " +
                "Returns snapshotId, foreground package and nodes; call before tap/launch_app/shell_readonly.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put(
                    "properties",
                    JSONObject()
                        .put("includeInvisible", JSONObject().put("type", "boolean").put("description", "Include invisible nodes (default false)."))
                        .put("maxNodes", intProp("Maximum nodes to return (1-1000, default 200).", 1, 1000))
                        .put("focusedPackage", stringProp("Optional foreground package filter.", maxLength = 255)),
                )
            },
            timeoutMs = 15_000L,
            category = McpToolCategory.READ,
            readOnlyHint = true,
        ),
        McpToolSpec(
            name = "tap",
            title = "Tap",
            description = "Tap at screen coordinates using a fresh snapshotId from ui_snapshot.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put("required", JSONArray(listOf("snapshotId", "x", "y")))
                put(
                    "properties",
                    JSONObject()
                        .put("snapshotId", intProp("Fresh snapshot id from ui_snapshot.", 1))
                        .put("x", intProp("Screen X coordinate in pixels.", 0))
                        .put("y", intProp("Screen Y coordinate in pixels.", 0))
                        .put("durationMs", intProp("Optional press duration in milliseconds (0-5000).", 0, 5000)),
                )
            },
            timeoutMs = 10_000L,
            category = McpToolCategory.INPUT,
        ),
        McpToolSpec(
            name = "launch_app",
            title = "Launch app",
            description = "Launch an installed Android application by package name using a fresh snapshotId.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put("required", JSONArray(listOf("snapshotId", "package")))
                put(
                    "properties",
                    JSONObject()
                        .put("snapshotId", intProp("Fresh snapshot id from ui_snapshot.", 1))
                        .put(
                            "package",
                            stringProp(
                                "Android package name, e.g. com.android.settings.",
                                maxLength = 255,
                                pattern = packagePattern,
                            ),
                        ),
                )
            },
            timeoutMs = 30_000L,
            category = McpToolCategory.INPUT,
        ),
        McpToolSpec(
            name = "shell_readonly",
            title = "Read-only shell",
            description = "Run one allowlisted read-only shell command (getprop, dumpsys, pm list/path, " +
                "settings get/list, logcat -d, etc.) on the device.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put("required", JSONArray(listOf("snapshotId", "command")))
                put(
                    "properties",
                    JSONObject()
                        .put("snapshotId", intProp("Fresh snapshot id from ui_snapshot.", 1))
                        .put("command", stringProp("Read-only shell command (single line).", maxLength = 4000))
                        .put("timeoutMs", intProp("Command timeout in milliseconds (1000-25000).", 1000, 25000)),
                )
            },
            timeoutMs = 30_000L,
            category = McpToolCategory.SHELL,
            readOnlyHint = true,
            extraValidate = ::validateShellReadonly,
        ),
        McpToolSpec(
            name = "stop",
            title = "Stop",
            description = "Stop the active agent run and/or the connector session safely.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put(
                    "properties",
                    JSONObject()
                        .put(
                            "target",
                            stringProp(
                                "What to stop: all (default), run or connector.",
                                minLength = 1,
                                maxLength = 16,
                                options = listOf("all", "run", "connector"),
                            ),
                        )
                        .put("reason", stringProp("Optional stop reason.", minLength = 0, maxLength = 200)),
                )
            },
            timeoutMs = 5_000L,
            category = McpToolCategory.CONTROL,
        ),
        McpToolSpec(
            name = "doctor",
            title = "Doctor",
            description = "Run connectivity and device diagnostics: connector ping, accessibility, device info, foreground app.",
            inputSchema = schema {
                put("type", "object")
                put("additionalProperties", false)
                put("properties", JSONObject())
            },
            timeoutMs = 15_000L,
            category = McpToolCategory.DIAGNOSTIC,
            readOnlyHint = true,
        ),
    )

    private val byName: Map<String, McpToolSpec> = tools.associateBy { it.name }

    fun find(name: String): McpToolSpec? = byName[name]

    fun names(): List<String> = tools.map { it.name }
}
