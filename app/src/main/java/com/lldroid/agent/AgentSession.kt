package com.lldroid.agent

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Общее состояние чата: сервис пишет сюда шаги агента,
 * MainActivity только читает. Переживает пересоздание экрана.
 * Мутации — только на Main-потоке.
 */
object AgentSession {
    val messages = mutableStateListOf<ChatMessage>()
    var isRunning by mutableStateOf(false)

    private var nextId = 1L
    private var loaded = false
    private var appCtx: Context? = null

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        ensureLoaded()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val ctx = appCtx ?: return
        val stored = ChatStore.load(ctx)
        if (stored.isEmpty()) {
            messages.add(
                ChatMessage(
                    id = 0L,
                    role = ChatRole.AGENT,
                    parts = listOf(
                        ChatPart.Text(
                            "LLDroid готов. Опишите задачу — буду действовать и показывать каждый шаг.",
                        ),
                    ),
                ),
            )
        } else {
            messages.addAll(stored)
        }
        nextId = (messages.maxOfOrNull { it.id } ?: 0L) + 1
    }

    private fun persist() {
        val ctx = appCtx ?: return
        ChatStore.save(ctx, messages.toList())
    }

    fun startRun(task: String): Long {
        val id = nextId++
        messages.add(
            ChatMessage(
                id = id,
                role = ChatRole.AGENT,
                parts = emptyList(),
                streaming = true,
                createdAt = System.currentTimeMillis(),
            ),
        )
        isRunning = true
        persist()
        return id
    }

    fun addUserMessage(text: String) {
        messages.add(
            ChatMessage(
                id = nextId++,
                role = ChatRole.USER,
                parts = listOf(ChatPart.Text(text)),
                createdAt = System.currentTimeMillis(),
            ),
        )
        persist()
    }

    private fun update(agentId: Long, transform: (List<ChatPart>) -> List<ChatPart>) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(parts = transform(cur.parts), streaming = true)
        persist()
    }

    fun appendAgent(agentId: Long, step: String) {
        update(agentId) { parts ->
            val last = parts.lastOrNull()
            if (last is ChatPart.Text) {
                parts.dropLast(1) + ChatPart.Text((last.text + "\n" + step).take(4000))
            } else {
                (parts + ChatPart.Text(step)).takeLast(120)
            }
        }
    }

    fun appendCard(agentId: Long, card: ToolCard) {
        update(agentId) { parts -> (parts + ChatPart.Tool(card)).takeLast(120) }
    }

    fun appendThinking(agentId: Long, line: String) {
        update(agentId) { parts ->
            val last = parts.lastOrNull()
            if (last is ChatPart.Thinking) {
                parts.dropLast(1) + ChatPart.Thinking((last.text + "\n" + line).take(3000))
            } else {
                (parts + ChatPart.Thinking(line)).takeLast(120)
            }
        }
    }

    fun setReply(agentId: Long, reply: String) {
        update(agentId) { parts -> (parts + ChatPart.Text(reply)).takeLast(120) }
    }

    fun finishRun(agentId: Long, result: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) {
            isRunning = false
            return
        }
        val cur = messages[idx]
        val lastText = cur.parts.filterIsInstance<ChatPart.Text>().lastOrNull()?.text?.trim().orEmpty()
        val parts = if (result.isBlank() || lastText == result.trim()) {
            cur.parts
        } else {
            (cur.parts + ChatPart.Text(result)).takeLast(120)
        }
        messages[idx] = cur.copy(parts = parts, streaming = false)
        isRunning = false
        persist()
    }

    fun markStopped(reason: String) {
        val idx = messages.indexOfLast { it.streaming }
        if (idx >= 0) {
            val cur = messages[idx]
            messages[idx] = cur.copy(
                parts = (cur.parts + ChatPart.Text(reason)).takeLast(120),
                streaming = false,
            )
        }
        isRunning = false
        persist()
    }

    fun clear() {
        if (isRunning) return
        messages.clear()
        messages.add(
            ChatMessage(
                id = nextId++,
                role = ChatRole.AGENT,
                parts = listOf(ChatPart.Text("Новый чат. Опишите задачу.")),
            ),
        )
        persist()
    }

    fun historyForLlm(): List<AgentCore.ChatTurn> {
        return messages
            .filter { it.role != ChatRole.SYSTEM && !it.streaming }
            .takeLast(10)
            .map { msg ->
                val rendered = msg.parts.mapNotNull { part ->
                    when (part) {
                        is ChatPart.Text -> part.text
                        is ChatPart.Thinking -> "thinking: " + part.text.take(200)
                        is ChatPart.Tool ->
                            "[${part.card.title}] ${part.card.detail} (${if (part.card.ok) "OK" else "FAIL"})"
                    }
                }.joinToString("\n")
                AgentCore.ChatTurn(
                    if (msg.role == ChatRole.USER) "user" else "assistant",
                    rendered.take(800),
                )
            }
    }
}
