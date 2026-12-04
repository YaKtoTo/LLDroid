package com.lldroid.agent

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Состояние чата: сервис пишет сюда шаги агента, UI читает.
 * Поддерживает историю разговоров (ChatGPT/Gemini-style).
 * Мутации — только на Main-потоке.
 */
object AgentSession {
    val messages = mutableStateListOf<ChatMessage>()
    var isRunning by mutableStateOf(false)
    var currentId by mutableStateOf("")
    var chats by mutableStateOf<List<ConvMeta>>(emptyList())

    private var nextId = 1L
    private var title = ""
    private var createdAt = 0L
    private var appCtx: Context? = null
    private var loaded = false
    private val ioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob(),
    )
    private var persistJob: kotlinx.coroutines.Job? = null
    private var chatsJob: kotlinx.coroutines.Job? = null
    private var pending: Conversation? = null

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        ensureLoaded()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val ctx = appCtx ?: return
        val last = ConversationStore.list(ctx).maxByOrNull { it.updatedAt }
        if (last == null) {
            createNewInternal()
        } else {
            openInternal(last.id)
        }
        refreshChats()
    }

    private fun greeting(): ChatMessage =
        ChatMessage(
            id = 0L,
            role = ChatRole.AGENT,
            parts = listOf(
                ChatPart.Text(
                    AppText.t(
                        "LLDroid готов. Опишите задачу — буду действовать и показывать каждый шаг.",
                    ),
                ),
            ),
        )

    private fun createNewInternal() {
        val ctx = appCtx ?: return
        val conv = ConversationStore.create(ctx)
        currentId = conv.id
        title = ""
        createdAt = conv.createdAt
        messages.clear()
        messages.add(greeting())
        nextId = 1L
        refreshChats()
    }

    private fun openInternal(id: String) {
        val ctx = appCtx ?: return
        val conv = ConversationStore.load(ctx, id)
        if (conv == null) {
            refreshChats()
            return
        }
        currentId = conv.id
        title = conv.title
        createdAt = conv.createdAt
        messages.clear()
        messages.addAll(conv.messages)
        nextId = (messages.maxOfOrNull { it.id } ?: 0L) + 1
    }

    private fun refreshChats() {
        val ctx = appCtx ?: return
        chatsJob?.cancel()
        chatsJob = ioScope.launch {
            val metas = ConversationStore.list(ctx)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                chats = metas
            }
        }
    }

    /** Неблокирующее обновление списка чатов (например, при открытии экрана «Чаты»). */
    fun refreshChatsNow() = refreshChats()

    private fun snapshot(): Conversation = Conversation(
        id = currentId,
        title = title,
        createdAt = createdAt,
        updatedAt = System.currentTimeMillis(),
        messages = messages.toList(),
    )

    /** Немедленное сохранение текущего чата (финал, первое сообщение, смена чата). */
    fun saveNow() {
        val ctx = appCtx ?: return
        val snap = snapshot()
        pending = null
        persistJob?.cancel()
        persistJob = null
        ConversationStore.save(ctx, snap)
        refreshChats()
    }

    /** Отложенное сохранение для частых апдейтов стрима. */
    private fun persistDebounced() {
        val ctx = appCtx ?: return
        pending = snapshot()
        persistJob?.cancel()
        persistJob = ioScope.launch {
            kotlinx.coroutines.delay(350)
            val snap = pending ?: return@launch
            pending = null
            ConversationStore.save(ctx, snap)
            val metas = ConversationStore.list(ctx)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                chats = metas
            }
        }
    }

    /** Принудительно дописать несохранённое (вызывается при уходе приложения в фон). */
    fun flush() {
        val ctx = appCtx ?: return
        val snap = pending ?: return
        pending = null
        persistJob?.cancel()
        persistJob = null
        ConversationStore.save(ctx, snap)
        refreshChats()
    }

    /** Сброс «работает» при смерти сервиса, чтобы UI не завис в running. */
    fun forceIdle(reason: String) {
        if (!isRunning) return
        markStopped(reason)
    }

    fun newChat(): Boolean {
        if (isRunning) return false
        // Не плодим пустые чаты: текущий без сообщений пользователя остаётся текущим.
        if (messages.none { it.role == ChatRole.USER }) return true
        saveNow()
        createNewInternal()
        return true
    }

    fun openChat(id: String): Boolean {
        if (id == currentId) return true
        if (isRunning) return false
        saveNow()
        val ctx = appCtx ?: return false
        if (ConversationStore.load(ctx, id) == null) {
            refreshChats()
            return false
        }
        openInternal(id)
        return true
    }

    fun deleteChat(id: String): Boolean {
        if (isRunning && id == currentId) return false
        val ctx = appCtx ?: return false
        persistJob?.cancel()
        persistJob = null
        pending = null
        ConversationStore.delete(ctx, id)
        if (id == currentId) {
            val rest = ConversationStore.list(ctx).maxByOrNull { it.updatedAt }
            if (rest == null) createNewInternal() else openInternal(rest.id)
        }
        refreshChats()
        return true
    }

    fun renameChat(id: String, newTitle: String) {
        val ctx = appCtx ?: return
        val clean = newTitle.trim().take(80)
        if (clean.isBlank()) return
        val conv = ConversationStore.load(ctx, id) ?: return
        ConversationStore.save(ctx, conv.copy(title = clean))
        if (id == currentId) title = clean
        refreshChats()
    }

    private fun update(agentId: Long, transform: (List<ChatPart>) -> List<ChatPart>) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(parts = transform(cur.parts), streaming = true)
        persistDebounced()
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
        saveNow()
        return id
    }

    fun addUserMessage(text: String) {
        if (title.isBlank()) title = text.replace("\n", " ").trim().take(48)
        messages.add(
            ChatMessage(
                id = nextId++,
                role = ChatRole.USER,
                parts = listOf(ChatPart.Text(text)),
                createdAt = System.currentTimeMillis(),
            ),
        )
        saveNow()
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
        clearStreamingFlags()
        isRunning = false
        saveNow()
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
        clearStreamingFlags()
        isRunning = false
        saveNow()
    }

    private fun clearStreamingFlags() {
        for (i in messages.indices) {
            if (messages[i].streaming) {
                messages[i] = messages[i].copy(streaming = false)
            }
        }
    }

    fun historyForLlm(): List<AgentCore.ChatTurn> {
        return messages
            .filter { !it.streaming }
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
