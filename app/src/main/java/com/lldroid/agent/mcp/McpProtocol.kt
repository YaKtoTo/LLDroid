package com.lldroid.agent.mcp

import org.json.JSONArray
import org.json.JSONObject

/** Константы MCP/JSON-RPC 2.0 и структурированные ошибки. */
object McpProtocol {
    const val JSON_RPC = "2.0"
    const val SERVER_NAME = "lldroid-android"
    const val SERVER_VERSION = "1.0.0"
    const val LACP_VERSION = "0.1"
    const val DEFAULT_PROTOCOL_VERSION = "2024-11-05"
    const val MAX_REQUEST_BYTES = 1024 * 1024

    val SUPPORTED_PROTOCOL_VERSIONS: List<String> = listOf(
        "2024-11-05",
        "2025-03-26",
        "2025-06-18",
    )

    fun negotiateProtocolVersion(requested: String?): String =
        requested?.takeIf { it in SUPPORTED_PROTOCOL_VERSIONS } ?: DEFAULT_PROTOCOL_VERSION
}

/** Числовые коды JSON-RPC/MCP и строковые коды структурированных ошибок. */
object McpErrorCodes {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    const val UNAUTHORIZED = -32001
    const val FORBIDDEN = -32002
    const val TIMEOUT = -32003
    const val NOT_FOUND = -32004
    const val NOT_READY = -32005
    const val RATE_LIMITED = -32011
    const val UNSUPPORTED = -32013

    // Строковые коды (совпадают с LACP там, где смысл тот же).
    const val CODE_PARSE_ERROR = "PARSE_ERROR"
    const val CODE_INVALID_REQUEST = "INVALID_REQUEST"
    const val CODE_METHOD_NOT_FOUND = "METHOD_NOT_FOUND"
    const val CODE_INVALID_PARAMS = "INVALID_PARAMS"
    const val CODE_INTERNAL = "INTERNAL"
    const val CODE_UNAUTHORIZED = "UNAUTHORIZED"
    const val CODE_FORBIDDEN = "FORBIDDEN"
    const val CODE_TIMEOUT = "TIMEOUT"
    const val CODE_NOT_FOUND = "NOT_FOUND"
    const val CODE_RATE_LIMITED = "RATE_LIMITED"
    const val CODE_UNSUPPORTED = "UNSUPPORTED"
    const val CODE_TOOL_NOT_FOUND = "TOOL_NOT_FOUND"
    const val CODE_TOOL_NOT_ALLOWED = "TOOL_NOT_ALLOWED"
    const val CODE_NOT_READY = "NOT_READY"

    fun numericCode(code: String): Int = when (code) {
        CODE_UNAUTHORIZED -> UNAUTHORIZED
        CODE_FORBIDDEN -> FORBIDDEN
        CODE_TIMEOUT -> TIMEOUT
        CODE_RATE_LIMITED -> RATE_LIMITED
        CODE_INVALID_PARAMS -> INVALID_PARAMS
        CODE_METHOD_NOT_FOUND -> METHOD_NOT_FOUND
        CODE_TOOL_NOT_FOUND -> INVALID_PARAMS
        CODE_TOOL_NOT_ALLOWED -> FORBIDDEN
        CODE_NOT_FOUND -> NOT_FOUND
        CODE_UNSUPPORTED -> UNSUPPORTED
        "CAPABILITY_DISABLED" -> FORBIDDEN
        "ACCESSIBILITY_UNAVAILABLE" -> NOT_READY
        "DEVICE_LOCKED" -> NOT_READY
        "BUSY" -> -32006
        "SNAPSHOT_STALE" -> -32007
        "INVALID_COORDINATES" -> -32008
        "CANCELLED" -> -32010
        "ARTIFACT_TOO_LARGE" -> -32012
        CODE_PARSE_ERROR -> PARSE_ERROR
        CODE_INVALID_REQUEST -> INVALID_REQUEST
        else -> INTERNAL_ERROR
    }
}

/**
 * Ошибка уровня инструмента MCP (возвращается клиенту как `isError: true`
 * и структурированный JSON `{ok:false,error:{code,reason,hint,retryable}}`).
 */
class McpToolException(
    val code: String,
    override val message: String,
    val hint: String = "",
    val retryable: Boolean = false,
    val details: JSONObject? = null,
) : Exception(message)

/** Ошибка JSON-RPC-запроса (ответ `error` с `data.code/reason/hint/retryable`). */
class McpRpcException(
    val httpCode: Int,
    val code: Int,
    val errorCode: String,
    override val message: String,
    val hint: String = "",
    val retryable: Boolean = false,
    val details: JSONObject? = null,
) : Exception(message)

object McpJson {
    fun errorObject(
        code: String,
        reason: String,
        hint: String = "",
        retryable: Boolean = false,
        details: JSONObject? = null,
    ): JSONObject = JSONObject().apply {
        put("code", code)
        put("reason", reason)
        put("hint", hint)
        put("retryable", retryable)
        if (details != null) put("details", details)
    }

    fun failure(
        code: String,
        reason: String,
        hint: String = "",
        retryable: Boolean = false,
        details: JSONObject? = null,
    ): JSONObject = JSONObject().apply {
        put("ok", false)
        put("error", errorObject(code, reason, hint, retryable, details))
    }

    fun success(data: JSONObject): JSONObject = JSONObject().apply {
        put("ok", true)
        data.keys().forEach { key -> if (key != "ok") put(key, data.opt(key)) }
    }

    fun resultResponse(id: Any?, result: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", McpProtocol.JSON_RPC)
        put("id", id ?: JSONObject.NULL)
        put("result", result)
    }

    fun errorResponse(
        id: Any?,
        numericCode: Int,
        code: String,
        reason: String,
        hint: String = "",
        retryable: Boolean = false,
        details: JSONObject? = null,
    ): JSONObject {
        val error = JSONObject().apply {
            put("code", numericCode)
            put("message", reason)
            put(
                "data",
                errorObject(code, reason, hint, retryable, details),
            )
        }
        return JSONObject().apply {
            put("jsonrpc", McpProtocol.JSON_RPC)
            put("id", id ?: JSONObject.NULL)
            put("error", error)
        }
    }

    fun rpcError(id: Any?, e: McpRpcException): JSONObject =
        errorResponse(
            id = id,
            numericCode = e.code,
            code = e.errorCode,
            reason = e.message,
            hint = e.hint,
            retryable = e.retryable,
            details = e.details,
        )

    fun parseError(reason: String = "Parse error"): JSONObject =
        errorResponse(
            id = null,
            numericCode = McpErrorCodes.PARSE_ERROR,
            code = McpErrorCodes.CODE_PARSE_ERROR,
            reason = reason,
            hint = "Send one JSON-RPC 2.0 object per message.",
        )

    fun toolResult(result: JSONObject, isError: Boolean = false): JSONObject {
        val content = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", result.toString()),
        )
        return JSONObject().apply {
            put("content", content)
            put("structuredContent", result)
            put("isError", isError)
        }
    }

    fun toolError(e: McpToolException): JSONObject {
        val body = failure(e.code, e.message, e.hint, e.retryable, e.details)
        val content = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", body.toString()),
        )
        return JSONObject().apply {
            put("content", content)
            put("structuredContent", body)
            put("isError", true)
        }
    }

    fun errorFromThrowable(t: Throwable, fallbackCode: String = McpErrorCodes.CODE_INTERNAL): McpToolException =
        when (t) {
            is McpToolException -> t
            is com.lldroid.agent.connector.ConnectorException -> McpToolException(
                code = t.code,
                message = t.message,
                hint = hintForConnectorCode(t.code),
                retryable = t.retryable,
                details = t.details,
            )
            else -> McpToolException(
                code = fallbackCode,
                message = t.message ?: t.javaClass.simpleName,
                hint = "Check device state and connector logs.",
                retryable = false,
            )
        }

    private fun hintForConnectorCode(code: String): String = when (code) {
        "INVALID_PARAMS" -> "Check the tool input schema and arguments."
        "FORBIDDEN" -> "The device or connector policy rejected this action."
        "UNAUTHORIZED" -> "Pair the connector again or refresh the device token."
        "CAPABILITY_DISABLED" -> "Enable the capability in LLDroid connector settings."
        "ACCESSIBILITY_UNAVAILABLE" -> "Enable the LLDroid accessibility service."
        "DEVICE_LOCKED" -> "Unlock the device or enable allow-while-locked."
        "SNAPSHOT_STALE" -> "Call ui_snapshot again and use the fresh snapshotId."
        "INVALID_COORDINATES" -> "Use coordinates inside the current screen bounds."
        "TIMEOUT" -> "The device did not respond in time; retry if safe."
        "BUSY" -> "Another command is in progress; cancel it or wait."
        else -> "Check the structured error details."
    }
}
