package com.lldroid.agent

import androidx.compose.runtime.Immutable

enum class ChatRole {
    USER,
    AGENT,
}

enum class MessageStatus {
    QUEUED,
    RUNNING,
    DONE,
    ERROR,
    STOPPED,
    INCOMPLETE,
}

/** Сообщение, которое ждёт завершения текущего run. */
@Immutable
data class QueuedMessage(
    val id: Long,
    val text: String,
    val createdAt: Long,
)

@Immutable
data class ToolCard(
    val title: String,
    val detail: String,
    val ok: Boolean,
    val terminalId: String? = null,
)

@Immutable
data class Attachment(
    val path: String,
    val name: String,
    val mime: String,
    val size: Long,
)

/** Хронологическая часть сообщения — как парты в OpenCode. */
sealed interface ChatPart {
    @Immutable
    data class Text(val text: String) : ChatPart

    @Immutable
    data class Thinking(val text: String) : ChatPart

    @Immutable
    data class Tool(val card: ToolCard) : ChatPart

    @Immutable
    data class AttachmentPart(val attachment: Attachment) : ChatPart
}

@Immutable
data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val parts: List<ChatPart> = emptyList(),
    val streaming: Boolean = false,
    val createdAt: Long = 0L,
    val status: MessageStatus = MessageStatus.DONE,
    /** ID модели, которой отвечал агент (пусто у пользовательских/старых сообщений). */
    val model: String = "",
) {
    fun plainText(): String = parts
        .filterIsInstance<ChatPart.Text>()
        .joinToString("\n") { it.text }
        .trim()
}

/**
 * Сохранённый чекпойнт контекста (аналог compaction в OpenCode).
 *
 * [summary] заменяет старую часть диалога, [recentContext] собирается заново
 * из сообщений с id в диапазоне [keepFromId]..[coveredThroughId], а сообщения
 * после [coveredThroughId] отправляются модели как есть.
 */
@Immutable
data class ContextCheckpoint(
    val summary: String,
    val keepFromId: Long,
    val coveredThroughId: Long,
    val createdAt: Long = 0L,
    val model: String = "",
)

@Immutable
data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ChatMessage>,
    val queued: List<QueuedMessage> = emptyList(),
    val draft: String = "",
    val titleGenerated: Boolean = false,
    val checkpoint: ContextCheckpoint? = null,
    val contextUsedTokens: Int = 0,
    val contextLimitTokens: Int = 0,
    val contextExact: Boolean = false,
)

@Immutable
data class ConvMeta(
    val id: String,
    val title: String,
    val updatedAt: Long,
)
