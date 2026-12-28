package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Описание MCP-инструмента для агента (промпт + JSON schema).
 * Агент вызывает его единым действием [McpToolMapper.ACTION] = `mcp_call`.
 */
data class McpAgentTool(
    val server: String,
    val tool: McpTool,
) {
    val qualifiedName: String get() = "mcp:$server:${tool.name}"
    val description: String get() = tool.description.replace(Regex("\\s+"), " ").trim()

    /** Строка для системного промпта агента. */
    fun promptLine(): String {
        val example = JSONObject()
            .put("server", server)
            .put("tool", tool.name)
            .put("arguments", tool.inputSchema)
            .toString()
        val desc = description.ifEmpty { "MCP tool ${tool.name} on server $server" }
        return "- ${McpToolMapper.ACTION} $example — $desc"
    }
}

/** Запрос вызова MCP-инструмента, извлечённый из params действия `mcp_call`. */
data class McpCallRequest(
    val server: String,
    val tool: String,
    val arguments: JSONObject,
)

object McpToolMapper {
    const val ACTION = "mcp_call"

    fun mapTool(server: String, tool: McpTool): McpAgentTool = McpAgentTool(server, tool)

    fun mapTools(servers: List<Pair<String, List<McpTool>>>): List<McpAgentTool> {
        val result = mutableListOf<McpAgentTool>()
        for ((server, tools) in servers) {
            for (tool in tools) result.add(mapTool(server, tool))
        }
        return result
    }

    /** Секция системного промпта со всеми доступными MCP-инструментами. */
    fun promptSection(tools: List<McpAgentTool>): String {
        if (tools.isEmpty()) return ""
        return buildString {
            append("MCP tools (call them with action \"${ACTION}\" and params ")
            append("{\"server\":str,\"tool\":str,\"arguments\":object}):\n")
            for (tool in tools) append(tool.promptLine()).append('\n')
        }.trimEnd()
    }

    /** Разбор params `mcp_call`; при ошибке бросает [McpException] с INVALID_PARAMS. */
    fun parseCall(params: JSONObject): McpCallRequest {
        val server = params.optString("server", "").trim()
        val tool = params.optString("tool", "").trim()
        if (server.isEmpty() || tool.isEmpty()) {
            throw McpException("INVALID_PARAMS", "$ACTION: server and tool are required")
        }
        val argsValue = params.opt("arguments")
        val args = when {
            argsValue == null || argsValue == JSONObject.NULL -> JSONObject()
            argsValue is JSONObject -> JSONObject(argsValue.toString())
            argsValue is String && argsValue.isBlank() -> JSONObject()
            else -> throw McpException("INVALID_PARAMS", "$ACTION: arguments must be a JSON object")
        }
        return McpCallRequest(server, tool, args)
    }

    fun buildCallParams(server: String, tool: String, arguments: JSONObject = JSONObject()): JSONObject =
        JSONObject()
            .put("server", server)
            .put("tool", tool)
            .put("arguments", arguments)

    /**
     * Выполняет действие `mcp_call` и всегда возвращает JSON-строку:
     * успех — `{"ok":true,...}`, ошибка — `{"ok":false,"error":{"code","reason","hint","retryable"}}`.
     */
    suspend fun handleCall(
        params: JSONObject,
        call: suspend (server: String, tool: String, arguments: JSONObject) -> McpCallResult,
    ): String {
        val request = try {
            parseCall(params)
        } catch (e: McpException) {
            val failure = McpStructuredErrors.fromException(e)
            return failure.toJson().toString()
        }
        return try {
            val result = call(request.server, request.tool, request.arguments)
            if (result.isError) {
                val reason = result.plainText().take(MAX_ERROR_REASON).ifEmpty { "MCP tool returned isError=true" }
                McpStructuredErrors.errorJson(
                    code = "MCP_TOOL_ERROR",
                    reason = reason,
                    hint = McpStructuredErrors.hintFor("MCP_TOOL_ERROR"),
                    retryable = false,
                ).put("server", request.server).put("tool", request.tool).toString()
            } else {
                successJson(request.server, request.tool, result).toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpException) {
            McpStructuredErrors.fromException(e).toJson()
                .put("server", request.server)
                .put("tool", request.tool)
                .toString()
        } catch (e: Exception) {
            McpStructuredErrors.fromThrowable(e).toJson()
                .put("server", request.server)
                .put("tool", request.tool)
                .toString()
        }
    }

    fun successJson(server: String, tool: String, result: McpCallResult): JSONObject {
        val content = JSONArray()
        for (item in result.content) content.put(item.toJson())
        val obj = JSONObject()
            .put("ok", true)
            .put("server", server)
            .put("tool", tool)
            .put("is_error", result.isError)
            .put("text", result.plainText())
            .put("content", content)
        if (result.structuredContent != null) {
            obj.put("structured_content", result.structuredContent)
        }
        return obj
    }

    private const val MAX_ERROR_REASON = 1200
}
