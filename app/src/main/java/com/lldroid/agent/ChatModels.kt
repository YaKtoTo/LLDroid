package com.lldroid.agent

import androidx.compose.runtime.Immutable

enum class ChatRole {
    USER,
    AGENT,
}

@Immutable
data class ToolCard(
    val title: String,
    val detail: String,
    val ok: Boolean,
    val terminalId: String? = null,
)

/** Хронологическая часть сообщения — как парты в OpenCode. */
sealed interface ChatPart {
    @Immutable
    data class Text(val text: String) : ChatPart

    @Immutable
    data class Thinking(val text: String) : ChatPart

    @Immutable
    data class Tool(val card: ToolCard) : ChatPart
}

@Immutable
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

@Immutable
data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ChatMessage>,
)

@Immutable
data class ConvMeta(
    val id: String,
    val title: String,
    val updatedAt: Long,
)
