package com.lldroid.agent

enum class ChatRole {
    USER,
    AGENT,
    SYSTEM,
}

data class ToolCard(
    val title: String,
    val detail: String,
    val ok: Boolean,
)

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val streaming: Boolean = false,
    val cards: List<ToolCard> = emptyList(),
    val thinking: String = "",
)
