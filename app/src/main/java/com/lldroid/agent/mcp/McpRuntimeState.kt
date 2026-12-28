package com.lldroid.agent.mcp

import org.json.JSONObject

/** Потокобезопасное состояние daemon/run для HTTP-статуса. */
class McpRuntimeState(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class RunInfo(
        val id: String,
        val task: String,
        val status: String,
        val startedAt: Long,
        val updatedAt: Long,
        val finishedAt: Long?,
        val step: Int?,
        val note: String?,
    )

    private val lock = Any()
    private val startedAt: Long = clock()
    private var requests: Long = 0L
    private var toolCalls: Long = 0L
    private var errors: Long = 0L
    private var lastTool: String? = null
    private var lastError: String? = null
    private var lastActivityAt: Long = startedAt
    private var lastToolDurationMs: Long? = null
    private var run: RunInfo? = null

    fun recordRequest() {
        synchronized(lock) {
            requests++
            lastActivityAt = clock()
        }
    }

    fun recordToolCall(name: String, ok: Boolean, durationMs: Long, errorCode: String? = null) {
        synchronized(lock) {
            toolCalls++
            lastTool = name
            lastToolDurationMs = durationMs
            lastActivityAt = clock()
            if (!ok) {
                errors++
                lastError = errorCode ?: "TOOL_ERROR"
            }
        }
    }

    fun recordError(code: String) {
        synchronized(lock) {
            errors++
            lastError = code
            lastActivityAt = clock()
        }
    }

    fun startRun(id: String, task: String) {
        val now = clock()
        synchronized(lock) {
            run = RunInfo(
                id = id.take(64),
                task = task.trim().take(200),
                status = "running",
                startedAt = now,
                updatedAt = now,
                finishedAt = null,
                step = 0,
                note = null,
            )
            lastActivityAt = now
        }
    }

    fun updateRun(step: Int? = null, note: String? = null, status: String = "running") {
        val now = clock()
        synchronized(lock) {
            val current = run ?: return
            run = current.copy(
                status = status,
                updatedAt = now,
                step = step ?: current.step,
                note = note?.take(300) ?: current.note,
            )
            lastActivityAt = now
        }
    }

    fun finishRun(status: String, note: String? = null) {
        val now = clock()
        synchronized(lock) {
            val current = run ?: return
            run = current.copy(
                status = status,
                updatedAt = now,
                finishedAt = now,
                note = note?.take(300) ?: current.note,
            )
            lastActivityAt = now
        }
    }

    fun clearRun() {
        synchronized(lock) {
            run = null
            lastActivityAt = clock()
        }
    }

    fun runStatus(): JSONObject = synchronized(lock) {
        val current = run
        JSONObject().apply {
            put("ok", true)
            put("running", current?.status == "running")
            put(
                "run",
                current?.let { info ->
                    JSONObject().apply {
                        put("id", info.id)
                        put("task", info.task)
                        put("status", info.status)
                        put("startedAt", info.startedAt)
                        put("updatedAt", info.updatedAt)
                        if (info.finishedAt != null) put("finishedAt", info.finishedAt)
                        info.step?.let { put("step", it) }
                        info.note?.let { put("note", it) }
                    }
                } ?: JSONObject.NULL,
            )
            put("timestamp", clock())
        }
    }

    fun daemonStatus(policy: McpPolicy? = null): JSONObject = synchronized(lock) {
        val now = clock()
        val daemon = JSONObject().apply {
            put("name", "lldroid-mcp")
            put("version", McpProtocol.SERVER_VERSION)
            put("protocol", "MCP")
            put("lacpVersion", McpProtocol.LACP_VERSION)
            put("startedAt", startedAt)
            put("uptimeMs", (now - startedAt).coerceAtLeast(0L))
            put("requests", requests)
            put("toolCalls", toolCalls)
            put("errors", errors)
            put("lastActivityAt", lastActivityAt)
            put("lastTool", lastTool ?: JSONObject.NULL)
            put("lastToolDurationMs", lastToolDurationMs ?: JSONObject.NULL)
            put("lastError", lastError ?: JSONObject.NULL)
            put("running", run?.status == "running")
            if (policy != null) {
                put("authRequired", policy.requireAuth)
                put("readOnly", policy.readOnly)
                put("allowedTools", org.json.JSONArray(policy.visibleToolNames()))
            }
        }
        JSONObject().apply {
            put("ok", true)
            put("service", "lldroid-mcp")
            put("daemon", daemon)
            put("timestamp", now)
        }
    }

    fun status(policy: McpPolicy? = null): JSONObject {
        val daemon = daemonStatus(policy)
        val run = runStatus()
        return JSONObject().apply {
            put("ok", true)
            put("service", "lldroid-mcp")
            put("daemon", daemon.getJSONObject("daemon"))
            // Тот же формат, что и /run: status.run = объект run или null,
            // а не вложенный {ok,running,run:{...}}.
            put("run", run.opt("run") ?: JSONObject.NULL)
            put("running", run.optBoolean("running", false))
            put("timestamp", daemon.optLong("timestamp", clock()))
        }
    }
}
