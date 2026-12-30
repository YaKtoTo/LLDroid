package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.strSafe(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback)

/** Версии протокола MCP (Streamable HTTP, JSON-RPC 2.0). */
object McpProtocol {
    const val VERSION_2025_06_18 = "2025-06-18"
    const val VERSION_2025_03_26 = "2025-03-26"
    const val VERSION_2024_11_05 = "2024-11-05"

    val SUPPORTED_VERSIONS: List<String> = listOf(
        VERSION_2025_06_18,
        VERSION_2025_03_26,
        VERSION_2024_11_05,
    )
}

/**
 * Ошибка MCP-клиента/транспорта с машинным кодом.
 *
 * Коды: INVALID_CONFIG, INVALID_PARAMS, TOOL_NOT_ALLOWED, UNKNOWN_SERVER,
 * SERVER_DISABLED, TIMEOUT, CANCELLED, TRANSPORT_ERROR, HTTP_ERROR,
 * INVALID_RESPONSE, RPC_ERROR, PROTOCOL_ERROR, MCP_TOOL_ERROR.
 */
class McpException(
    val code: String,
    message: String,
    val retryable: Boolean = false,
    val rpcCode: Int? = null,
    cause: Throwable? = null,
    val hint: String? = null,
) : Exception(message, cause)

data class McpInitializeResult(
    val protocolVersion: String,
    val capabilities: JSONObject,
    val serverInfo: JSONObject,
    val instructions: String?,
    val sessionId: String?,
) {
    val serverName: String get() = serverInfo.strSafe("name", "")
    val serverVersion: String get() = serverInfo.strSafe("version", "")
}

data class McpTool(
    val name: String,
    val title: String? = null,
    val description: String = "",
    val inputSchema: JSONObject = JSONObject().put("type", "object"),
    val outputSchema: JSONObject? = null,
    val annotations: JSONObject? = null,
) {
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: name

    companion object {
        fun fromJson(obj: JSONObject): McpTool = McpTool(
            name = obj.strSafe("name", ""),
            title = obj.strSafe("title", "").takeIf { it.isNotBlank() },
            description = obj.strSafe("description", ""),
            inputSchema = obj.optJSONObject("inputSchema") ?: JSONObject().put("type", "object"),
            outputSchema = obj.optJSONObject("outputSchema"),
            annotations = obj.optJSONObject("annotations"),
        )
    }
}

data class McpContent(
    val type: String,
    val text: String? = null,
    val mimeType: String? = null,
    val data: String? = null,
    val uri: String? = null,
    val name: String? = null,
    val raw: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("type", type)
        if (text != null) obj.put("text", text)
        if (mimeType != null) obj.put("mimeType", mimeType)
        if (data != null) obj.put("data", data)
        if (uri != null) obj.put("uri", uri)
        if (name != null) obj.put("name", name)
        return obj
    }

    fun toDisplayText(): String = when (type) {
        "text" -> text ?: ""
        "image" -> "[image${if (!mimeType.isNullOrBlank()) " $mimeType" else ""}]"
        "audio" -> "[audio${if (!mimeType.isNullOrBlank()) " $mimeType" else ""}]"
        "resource", "resource_link" -> {
            val body = text ?: raw.optJSONObject("resource")?.strSafe("text", "").orEmpty()
            when {
                body.isNotEmpty() -> body
                !uri.isNullOrBlank() -> "[resource $uri]"
                else -> "[resource]"
            }
        }
        else -> text ?: "[$type]"
    }

    companion object {
        fun fromJson(obj: JSONObject): McpContent {
            val type = obj.strSafe("type", "unknown")
            val resource = obj.optJSONObject("resource")
            return McpContent(
                type = type,
                text = obj.strSafe("text", "").takeIf { it.isNotEmpty() }
                    ?: if (type == "resource") resource?.strSafe("text", "")?.takeIf { it.isNotEmpty() } else null,
                mimeType = obj.strSafe("mimeType", "").takeIf { it.isNotBlank() }
                    ?: resource?.strSafe("mimeType", "")?.takeIf { it.isNotBlank() },
                data = obj.strSafe("data", "").takeIf { it.isNotEmpty() },
                uri = obj.strSafe("uri", "").takeIf { it.isNotBlank() }
                    ?: resource?.strSafe("uri", "")?.takeIf { it.isNotBlank() },
                name = obj.strSafe("name", "").takeIf { it.isNotBlank() },
                raw = obj,
            )
        }
    }
}

data class McpCallResult(
    val content: List<McpContent>,
    val isError: Boolean,
    val structuredContent: JSONObject? = null,
    val raw: JSONObject = JSONObject(),
) {
    fun plainText(): String = content.map { it.toDisplayText() }.filter { it.isNotEmpty() }.joinToString("\n")
}

/** Структурированные ошибки в формате ToolProtocol: {"ok":false,"error":{...}}. */
data class McpStructuredFailure(
    val code: String,
    val reason: String,
    val hint: String,
    val retryable: Boolean = false,
) {
    fun toJson(): JSONObject = McpStructuredErrors.errorJson(code, reason, hint, retryable)
}

object McpStructuredErrors {
    fun errorJson(code: String, reason: String, hint: String, retryable: Boolean = false): JSONObject =
        JSONObject()
            .put("ok", false)
            .put(
                "error",
                JSONObject()
                    .put("code", code)
                    .put("reason", reason)
                    .put("hint", hint)
                    .put("retryable", retryable),
            )

    fun hintFor(code: String): String = when (code) {
        "INVALID_PARAMS" -> "Pass server, tool and an arguments object."
        "TOOL_NOT_ALLOWED" -> "This MCP tool is disabled by the server allow-list in Settings."
        "UNKNOWN_SERVER" -> "Use one of the configured MCP servers from the tool description."
        "SERVER_DISABLED" -> "Enable this MCP server in Settings → MCP before calling it."
        "TIMEOUT" -> "The MCP server did not answer in time; retry or increase its timeout."
        "CANCELLED" -> "The call was cancelled."
        "TRANSPORT_ERROR" -> "Check that the MCP server is reachable from the device."
        "HTTP_ERROR" -> "The MCP server returned an HTTP error; check its URL and authorization."
        "INVALID_RESPONSE" -> "The MCP server returned an unexpected response; check the server version."
        "RPC_ERROR" -> "The MCP server rejected the request; check the tool name and arguments."
        "PROTOCOL_ERROR" -> "The MCP server failed protocol initialization."
        "INVALID_CONFIG" -> "Fix the MCP server URL, headers or timeout in Settings."
        "MCP_TOOL_ERROR" -> "The MCP tool reported an error; read the reason and adjust the arguments."
        else -> "Read the error reason and adjust the call."
    }

    fun fromException(e: McpException): McpStructuredFailure = McpStructuredFailure(
        code = e.code,
        reason = e.message ?: e.code,
        hint = e.hint?.takeIf { it.isNotBlank() } ?: hintFor(e.code),
        retryable = e.retryable,
    )

    fun fromThrowable(e: Throwable): McpStructuredFailure = when (e) {
        is CancellationException -> throw e
        is McpException -> fromException(e)
        else -> McpStructuredFailure(
            code = "MCP_CALL_FAILED",
            reason = "${e.javaClass.simpleName}: ${e.message ?: ""}".trim(),
            hint = "The MCP call failed unexpectedly; check the server and retry.",
            retryable = false,
        )
    }
}

/** JSON-RPC 2.0 сообщения. */
internal object McpJsonRpc {
    fun request(id: Long, method: String, params: JSONObject?): JSONObject {
        val obj = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
        if (params != null) obj.put("params", params)
        return obj
    }

    fun notification(method: String, params: JSONObject?): JSONObject {
        val obj = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
        if (params != null) obj.put("params", params)
        return obj
    }

    fun parseResult(id: Long, response: JSONObject?): JSONObject {
        if (response == null) {
            throw McpException("INVALID_RESPONSE", "Empty response for request $id", retryable = true)
        }
        val responseId = if (response.has("id") && !response.isNull("id")) response.opt("id") else null
        val idMatches = when (responseId) {
            is Number -> responseId.toLong() == id
            is String -> responseId == id.toString()
            else -> false
        }
        if (!idMatches) {
            throw McpException("INVALID_RESPONSE", "Response id does not match request $id")
        }
        if (response.has("error") && !response.isNull("error")) {
            val error = response.optJSONObject("error")
            val rpcCode = error?.optInt("code", 0) ?: 0
            val data = error?.optJSONObject("data")
            val dataCode = data?.strSafe("code", "")?.trim()?.takeIf { it.isNotEmpty() }
            val dataReason = data?.strSafe("reason", "")?.trim()?.takeIf { it.isNotEmpty() }
            val hint = data?.strSafe("hint", "")?.trim()?.takeIf { it.isNotEmpty() }
            val retryable = data?.optBoolean("retryable", false) ?: false
            val message = error?.strSafe("message", "").orEmpty().trim().ifEmpty {
                dataReason ?: "JSON-RPC error"
            }
            throw McpException(
                code = dataCode ?: "RPC_ERROR",
                message = message,
                retryable = retryable,
                rpcCode = rpcCode,
                hint = hint,
            )
        }
        val result = response.optJSONObject("result")
            ?: throw McpException("INVALID_RESPONSE", "Response has no result object")
        return result
    }
}
