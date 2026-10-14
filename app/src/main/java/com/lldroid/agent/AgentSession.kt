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
                    text = "LLDroid готов. Опишите задачу — буду действовать и показывать каждый шаг.",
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
        messages.add(ChatMessage(id = id, role = ChatRole.AGENT, text = "…", streaming = true))
        isRunning = true
        persist()
        return id
    }

    fun addUserMessage(text: String) {
        messages.add(ChatMessage(id = nextId++, role = ChatRole.USER, text = text))
        persist()
    }

    fun appendAgent(agentId: Long, step: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            text = (cur.text + "\n" + step).take(6000),
            streaming = true,
        )
        persist()
    }

    fun appendCard(agentId: Long, card: ToolCard) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            cards = (cur.cards + card).takeLast(60),
            streaming = true,
        )
        persist()
    }

    fun appendThinking(agentId: Long, line: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            thinking = (cur.thinking + "\n" + line).take(4000),
            streaming = true,
        )
        persist()
    }

    fun setReply(agentId: Long, reply: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(text = reply, streaming = true)
        persist()
    }

    fun finishRun(agentId: Long, result: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) {
            isRunning = false
            return
        }
        val cur = messages[idx]
        val base = cur.text.removePrefix("…").trimStart('\n')
        val finalText = when {
            result.isBlank() || base.trim() == result.trim() -> base.ifBlank { result }
            base.isBlank() -> result
            else -> "$base\n\n$result"
        }
        messages[idx] = cur.copy(text = finalText, streaming = false)
        isRunning = false
        persist()
    }

    fun markStopped(reason: String) {
        val idx = messages.indexOfLast { it.streaming }
        if (idx >= 0) {
            val cur = messages[idx]
            messages[idx] = cur.copy(
                text = cur.text + "\n\n" + reason,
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
                text = "Новый чат. Опишите задачу.",
            ),
        )
        persist()
    }

    fun historyForLlm(): List<AgentCore.ChatTurn> {
        return messages
            .filter { it.role != ChatRole.SYSTEM && !it.streaming }
            .takeLast(10)
            .map { msg ->
                val parts = listOf(
                    msg.text,
                    msg.thinking.take(200).ifBlank { null },
                    msg.cards.joinToString("\n") { card ->
                        "[${card.title}] ${card.detail} (${if (card.ok) "OK" else "FAIL"})"
                    }.ifBlank { null },
                ).filterNotNull()
                AgentCore.ChatTurn(
                    if (msg.role == ChatRole.USER) "user" else "assistant",
                    parts.joinToString("\n").take(800),
                )
            }
    }
}
