package com.lldroid.agent.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * MCP-сервер (JSON-RPC 2.0): initialize, tools/list, tools/call, ping.
 * Транспорт (stdio/WebSocket/HTTP) передаёт сюда одну строку/объект и получает
 * JSON-ответ (или null для notification). Реальные вызовы устройства идут через
 * [McpDeviceBridge].
 */
class McpServer(
    val bridge: McpDeviceBridge,
    val config: McpServerConfig = McpServerConfig(),
    val state: McpRuntimeState = McpRuntimeState(),
) {
    val policy: McpPolicy get() = config.policy

    @Volatile
    private var initialized: Boolean = false

    fun visibleTools(): List<McpToolSpec> = config.policy.visibleTools(McpToolCatalog.tools)

    /** Обрабатывает одно JSON-RPC сообщение. Возвращает null для notification. */
    suspend fun handle(message: String, authToken: String? = null): JSONObject? {
        if (message.toByteArray(Charsets.UTF_8).size > config.maxRequestBytes) {
            return McpJson.errorResponse(
                id = null,
                numericCode = McpErrorCodes.INVALID_REQUEST,
                code = McpErrorCodes.CODE_INVALID_REQUEST,
                reason = "Request exceeds ${config.maxRequestBytes} bytes",
                hint = "Send smaller arguments or fewer nodes.",
            )
        }
        val parsed = try {
            JSONObject(message)
        } catch (_: Exception) {
            return McpJson.parseError()
        }
        return handleObject(parsed, authToken)
    }

    suspend fun handleObject(message: JSONObject, authToken: String? = null): JSONObject? {
        val hasId = message.has("id")
        val rawId = message.opt("id")
        val id = when (rawId) {
            null, JSONObject.NULL -> null
            is String, is Number -> rawId
            else -> {
                return McpJson.errorResponse(
                    id = null,
                    numericCode = McpErrorCodes.INVALID_REQUEST,
                    code = McpErrorCodes.CODE_INVALID_REQUEST,
                    reason = "Invalid request id; expected string, number or null",
                )
            }
        }
        if (!policy.authorize(authToken)) {
            return McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.UNAUTHORIZED,
                code = McpErrorCodes.CODE_UNAUTHORIZED,
                reason = "Authentication required or token is invalid",
                hint = "Pass the configured bearer token in the Authorization header or auth parameter.",
            )
        }
        if (message.optString("jsonrpc", "") != McpProtocol.JSON_RPC) {
            return McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.INVALID_REQUEST,
                code = McpErrorCodes.CODE_INVALID_REQUEST,
                reason = "jsonrpc must be \"2.0\"",
            )
        }
        val methodValue = message.opt("method")
        if (methodValue !is String || methodValue.isBlank()) {
            return McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.INVALID_REQUEST,
                code = McpErrorCodes.CODE_INVALID_REQUEST,
                reason = "method must be a non-empty string",
            )
        }
        val rawParams = message.opt("params")
        if (rawParams != null && rawParams != JSONObject.NULL && rawParams !is JSONObject) {
            return McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.INVALID_REQUEST,
                code = McpErrorCodes.CODE_INVALID_REQUEST,
                reason = "params must be an object",
            )
        }
        val params = rawParams as? JSONObject ?: JSONObject()
        if (!hasId) {
            // notifications/initialized, notifications/cancelled и любые прочие
            // notification не получают ответа по JSON-RPC 2.0.
            return null
        }
        state.recordRequest()
        if (!initialized && methodValue in INITIALIZE_REQUIRED_METHODS) {
            state.recordError(McpErrorCodes.CODE_NOT_READY)
            return McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.NOT_READY,
                code = McpErrorCodes.CODE_NOT_READY,
                reason = "Server is not initialized; call initialize first",
                hint = "Send the MCP initialize request before $methodValue.",
            )
        }
        return try {
            val result = dispatch(methodValue, params)
            McpJson.resultResponse(id, result)
        } catch (e: McpRpcException) {
            McpJson.rpcError(id, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.recordError(McpErrorCodes.CODE_INTERNAL)
            McpJson.errorResponse(
                id = id,
                numericCode = McpErrorCodes.INTERNAL_ERROR,
                code = McpErrorCodes.CODE_INTERNAL,
                reason = e.message ?: "Internal error",
                hint = "Check the server logs.",
            )
        }
    }

    private suspend fun dispatch(method: String, params: JSONObject): JSONObject = when (method) {
        "initialize" -> {
            initialized = true
            initialize(params)
        }
        "ping" -> JSONObject()
        "tools/list" -> toolsList()
        "tools/call" -> toolsCall(params)
        else -> throw McpRpcException(
            httpCode = McpErrorCodes.METHOD_NOT_FOUND,
            code = McpErrorCodes.METHOD_NOT_FOUND,
            errorCode = McpErrorCodes.CODE_METHOD_NOT_FOUND,
            message = "Method not found: $method",
            hint = "Supported methods: initialize, ping, tools/list, tools/call.",
        )
    }

    private fun initialize(params: JSONObject): JSONObject {
        val requested = params.optString("protocolVersion", "").ifBlank { null }
        val version = McpProtocol.negotiateProtocolVersion(requested)
        initialized = true
        return JSONObject().apply {
            put("protocolVersion", version)
            put(
                "capabilities",
                JSONObject().put(
                    "tools",
                    JSONObject().put("listChanged", false),
                ),
            )
            put(
                "serverInfo",
                JSONObject()
                    .put("name", McpProtocol.SERVER_NAME)
                    .put("version", McpProtocol.SERVER_VERSION)
                    .put("title", "LLDroid Android MCP bridge"),
            )
            put(
                "instructions",
                "LLDroid exposes an Android device over MCP/LACP 0.1. Call ui_snapshot first, " +
                    "then pass its fresh snapshotId to tap, launch_app or shell_readonly. " +
                    "Use doctor for diagnostics and stop to halt the active run/connector. " +
                    "All errors are structured JSON with code, reason, hint and retryable.",
            )
        }
    }

    private fun toolsList(): JSONObject {
        val array = JSONArray()
        visibleTools().forEach { array.put(it.toJson()) }
        return JSONObject().put("tools", array)
    }

    private suspend fun toolsCall(params: JSONObject): JSONObject {
        val nameValue = params.opt("name")
        if (nameValue !is String) {
            throw McpRpcException(
                httpCode = McpErrorCodes.INVALID_PARAMS,
                code = McpErrorCodes.INVALID_PARAMS,
                errorCode = McpErrorCodes.CODE_INVALID_PARAMS,
                message = "tools/call: 'name' must be a non-empty string",
                hint = "Call tools/list to see available tool names.",
            )
        }
        val rawName = nameValue
        if (rawName.isBlank()) {
            throw McpRpcException(
                httpCode = McpErrorCodes.INVALID_PARAMS,
                code = McpErrorCodes.INVALID_PARAMS,
                errorCode = McpErrorCodes.CODE_INVALID_PARAMS,
                message = "tools/call: 'name' must be a non-empty string",
                hint = "Call tools/list to see available tool names.",
            )
        }
        val rawArguments = params.opt("arguments")
        val arguments = when (rawArguments) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> rawArguments
            else -> throw McpRpcException(
                httpCode = McpErrorCodes.INVALID_PARAMS,
                code = McpErrorCodes.INVALID_PARAMS,
                errorCode = McpErrorCodes.CODE_INVALID_PARAMS,
                message = "tools/call: 'arguments' must be an object",
                hint = "Pass arguments as a JSON object matching inputSchema.",
            )
        }
        val tool = McpToolCatalog.find(rawName) ?: throw McpRpcException(
            httpCode = McpErrorCodes.INVALID_PARAMS,
            code = McpErrorCodes.INVALID_PARAMS,
            errorCode = McpErrorCodes.CODE_TOOL_NOT_FOUND,
            message = "Unknown tool '$rawName'",
            hint = "Call tools/list to see available tools.",
            details = JSONObject().put("tool", rawName),
        )
        if (!policy.allowsTool(tool)) {
            throw McpRpcException(
                httpCode = McpErrorCodes.FORBIDDEN,
                code = McpErrorCodes.FORBIDDEN,
                errorCode = McpErrorCodes.CODE_TOOL_NOT_ALLOWED,
                message = "Tool '$rawName' is not allowed by policy",
                hint = "Enable this tool in the MCP allow-list or use an allowed tool.",
                details = JSONObject().put("tool", rawName),
            )
        }
        val violation = McpSchemaValidator.validate(tool.inputSchema, arguments)
        if (violation != null) {
            throw McpRpcException(
                httpCode = McpErrorCodes.INVALID_PARAMS,
                code = McpErrorCodes.INVALID_PARAMS,
                errorCode = McpErrorCodes.CODE_INVALID_PARAMS,
                message = violation.reason,
                hint = violation.hint,
                details = JSONObject()
                    .put("tool", tool.name)
                    .put("parameter", violation.path),
            )
        }
        tool.extraValidate?.invoke(arguments)?.let { e ->
            throw McpRpcException(
                httpCode = McpErrorCodes.numericCode(e.code),
                code = McpErrorCodes.numericCode(e.code),
                errorCode = e.code,
                message = e.message,
                hint = e.hint,
                retryable = e.retryable,
                details = e.details,
            )
        }

        val started = System.currentTimeMillis()
        val timeoutMs = minOf(tool.timeoutMs, config.maxToolTimeoutMs).coerceAtLeast(1L)
        val result = try {
            withTimeout(timeoutMs) { execute(tool.name, arguments) }
        } catch (e: TimeoutCancellationException) {
            state.recordToolCall(
                tool.name,
                false,
                System.currentTimeMillis() - started,
                McpErrorCodes.CODE_TIMEOUT,
            )
            throw McpRpcException(
                httpCode = McpErrorCodes.TIMEOUT,
                code = McpErrorCodes.TIMEOUT,
                errorCode = McpErrorCodes.CODE_TIMEOUT,
                message = "Tool '${tool.name}' timed out after ${timeoutMs}ms",
                hint = "Retry if safe or reduce the operation scope.",
                retryable = true,
                details = JSONObject()
                    .put("tool", tool.name)
                    .put("timeoutMs", timeoutMs),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val toolError = McpJson.errorFromThrowable(e)
            state.recordToolCall(
                tool.name,
                false,
                System.currentTimeMillis() - started,
                toolError.code,
            )
            return McpJson.toolError(toolError)
        }
        val ok = result.optBoolean("ok", true)
        state.recordToolCall(tool.name, ok, System.currentTimeMillis() - started)
        return McpJson.toolResult(result, isError = !ok)
    }

    private suspend fun execute(name: String, arguments: JSONObject): JSONObject = when (name) {
        "ui_snapshot" -> bridge.uiSnapshot(arguments)
        "tap" -> bridge.tap(arguments)
        "launch_app" -> bridge.launchApp(arguments)
        "shell_readonly" -> bridge.shellReadonly(arguments)
        "stop" -> bridge.stop(arguments)
        "doctor" -> bridge.doctor(arguments)
        else -> throw McpToolException(
            code = McpErrorCodes.CODE_TOOL_NOT_FOUND,
            message = "Unknown tool '$name'",
        )
    }

    companion object {
        private val INITIALIZE_REQUIRED_METHODS = setOf("tools/list", "tools/call")
    }
}
