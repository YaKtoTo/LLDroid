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

/** Хронологическая часть сообщения — как парты в OpenCode. */
sealed interface ChatPart {
    data class Text(val text: String) : ChatPart
    data class Thinking(val text: String) : ChatPart
    data class Tool(val card: ToolCard) : ChatPart
}

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val parts: List<ChatPart> = emptyList(),
    val streaming: Boolean = false,
    val createdAt: Long = 0L,
) {
    fun plainText(): String = parts
        .filterIsInstance<ChatPart.Text>()
        .joinToString("\n") { it.text }
        .trim()
}

data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ChatMessage>,
)

data class ConvMeta(
    val id: String,
    val title: String,
    val updatedAt: Long,
)
