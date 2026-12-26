package com.lldroid.agent.mcp

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** HTTP/JSON статус: health, run, daemon, doctor. */
class McpStatusService(
    private val bridge: McpDeviceBridge,
    private val state: McpRuntimeState,
    private val policy: McpPolicy,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun health(): JSONObject = JSONObject().apply {
        put("ok", true)
        put("status", "ok")
        put("service", "lldroid-mcp")
        put("version", McpProtocol.SERVER_VERSION)
        put("protocol", "MCP")
        put("lacpVersion", McpProtocol.LACP_VERSION)
        put("timestamp", clock())
    }

    fun runStatus(): JSONObject = state.runStatus()

    fun daemonStatus(): JSONObject = state.daemonStatus(policy)

    fun status(): JSONObject = state.status(policy)

    suspend fun doctor(): JSONObject {
        return try {
            val result = bridge.doctor(JSONObject())
            if (!result.has("ok")) result.put("ok", true)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val toolError = McpJson.errorFromThrowable(e)
            McpJson.failure(
                code = toolError.code,
                reason = toolError.message,
                hint = toolError.hint,
                retryable = toolError.retryable,
                details = toolError.details,
            ).put("timestamp", clock())
        }
    }
}
