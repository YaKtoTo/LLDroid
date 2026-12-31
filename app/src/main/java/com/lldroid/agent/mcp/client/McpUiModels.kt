package com.lldroid.agent.mcp.client

/** Чистые экранные модели для UI раздела MCP (без Android/Compose зависимостей). */
enum class McpServerStatus {
    DISABLED,
    IDLE,
    CONNECTING,
    READY,
    ERROR,
    CLOSED,
}

data class McpToolUiItem(
    val server: String,
    val name: String,
    val title: String? = null,
    val description: String = "",
    val inputSchemaJson: String = "{}",
    val allowed: Boolean = true,
) {
    val displayName: String get() = title?.takeIf { it.isNotBlank() } ?: name
}

data class McpServerUiItem(
    val name: String,
    val displayName: String,
    val url: String,
    val enabled: Boolean,
    val status: McpServerStatus,
    val protocolVersion: String?,
    val serverName: String?,
    val serverVersion: String?,
    val serverInstructions: String?,
    val tools: List<McpToolUiItem> = emptyList(),
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val errorRetryable: Boolean = true,
    val timeoutMs: Long,
    val maxRetries: Int,
    val authConfigured: Boolean,
    val headerCount: Int,
) {
    val allowedToolCount: Int get() = tools.count { it.allowed }
    val canCall: Boolean get() = enabled && status == McpServerStatus.READY
}

data class McpUiState(
    val servers: List<McpServerUiItem> = emptyList(),
) {
    val readyServers: Int get() = servers.count { it.status == McpServerStatus.READY }
    val totalTools: Int get() = servers.sumOf { it.tools.size }
    val allowedTools: Int get() = servers.sumOf { it.allowedToolCount }

    fun server(name: String): McpServerUiItem? =
        servers.firstOrNull { it.name == name } ?: servers.firstOrNull { it.name.equals(name, ignoreCase = true) }

    companion object {
        fun empty(): McpUiState = McpUiState(emptyList())
    }
}

/** Сборка безопасной UI-модели сервера (URL/заголовки/токен не раскрываются). */
internal fun McpServerConfig.toUiItem(
    status: McpServerStatus,
    init: McpInitializeResult?,
    tools: List<McpTool>,
    error: McpStructuredFailure?,
): McpServerUiItem = McpServerUiItem(
    name = name,
    displayName = displayName.ifBlank { name },
    url = McpRedaction.redactUrl(url),
    enabled = enabled,
    status = status,
    protocolVersion = init?.protocolVersion,
    serverName = init?.serverName?.takeIf { it.isNotBlank() },
    serverVersion = init?.serverVersion?.takeIf { it.isNotBlank() },
    serverInstructions = init?.instructions,
    tools = tools.map { tool ->
        McpToolUiItem(
            server = name,
            name = tool.name,
            title = tool.title,
            description = tool.description,
            inputSchemaJson = tool.inputSchema.toString(),
            allowed = isToolAllowed(tool.name),
        )
    },
    errorCode = error?.code,
    errorMessage = error?.reason,
    errorRetryable = error?.retryable ?: true,
    timeoutMs = timeoutMs,
    maxRetries = maxRetries,
    authConfigured = hasAuthorization(),
    headerCount = headers.size,
)
