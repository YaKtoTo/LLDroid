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
    data class AskRequest(
        val id: Long,
        val question: String,
        val options: List<String>,
        val secret: Boolean,
    )

    val messages = mutableStateListOf<ChatMessage>()
    val queue = mutableStateListOf<QueuedMessage>()
    var isRunning by mutableStateOf(false)
    var pendingAsk by mutableStateOf<AskRequest?>(null)
    var currentId by mutableStateOf("")
    var chats by mutableStateOf<List<ConvMeta>>(emptyList())
    var draft by mutableStateOf("")
    /** Сохранённый чекпойнт контекста текущего чата (аналог compaction в OpenCode). */
    var checkpoint by mutableStateOf<ContextCheckpoint?>(null)
    /** Заполнение контекстного окна для индикатора в UI. */
    var contextUsedTokens by mutableStateOf(0)
    var contextLimitTokens by mutableStateOf(0)
    var contextExact by mutableStateOf(false)
    /** Живой снимок контекстного окна во время run (для экрана управления контекстом). */
    var liveContextOverview by mutableStateOf<ContextOverview?>(null)
    /** Идёт ручное сжатие контекста (ожидание модели). */
    var compacting by mutableStateOf(false)
    /** Чек-лист текущей задачи (todo_write) для карточки прогресса. */
    var taskProgress by mutableStateOf(TaskProgress())
        private set
    @Volatile private var manualCompactRequested = false

    private var nextId = 1L
    private var nextQueueId = 1L
    private var title = ""
    private var titleGenerated = false
    private var createdAt = 0L
    private var appCtx: Context? = null
    private var loaded = false
    private var titleJob: Job? = null
    private var replyStreamingId: Long? = null
    private val ioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob(),
    )
    private var persistJob: kotlinx.coroutines.Job? = null
    private var chatsJob: kotlinx.coroutines.Job? = null
    @Volatile private var pending: Conversation? = null
    @Volatile private var persistGeneration = 0L
    private var compactGeneration = 0L
    private val saveExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        ensureLoaded()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val ctx = appCtx ?: return
        val last = ConversationStore.list(ctx).maxByOrNull { it.updatedAt }
        if (last == null || !openInternal(last.id)) {
            createNewInternal()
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
        titleGenerated = false
        createdAt = conv.createdAt
        messages.clear()
        messages.add(greeting())
        queue.clear()
        draft = ""
        checkpoint = null
        contextUsedTokens = 0
        contextLimitTokens = 0
        contextExact = false
        compactGeneration++
        compacting = false
        manualCompactRequested = false
        liveContextOverview = null
        taskProgress = TaskProgress()
        refreshContextUsage()
        nextId = 1L
        nextQueueId = 1L
        titleJob?.cancel()
        refreshChats()
    }

    private fun openInternal(id: String): Boolean {
        val ctx = appCtx ?: return false
        val conv = ConversationStore.load(ctx, id)
        if (conv == null) {
            refreshChats()
            return false
        }
        currentId = conv.id
        title = conv.title
        titleGenerated = conv.titleGenerated
        createdAt = conv.createdAt
        messages.clear()
        messages.addAll(conv.messages)
        queue.clear()
        queue.addAll(conv.queued)
        draft = conv.draft
        checkpoint = conv.checkpoint
        contextUsedTokens = conv.contextUsedTokens
        contextLimitTokens = conv.contextLimitTokens
        contextExact = conv.contextExact
        compactGeneration++
        compacting = false
        manualCompactRequested = false
        liveContextOverview = null
        taskProgress = TaskProgress()
        refreshContextUsage()
        nextId = (messages.maxOfOrNull { it.id } ?: 0L) + 1
        nextQueueId = (queue.maxOfOrNull { it.id } ?: 0L) + 1
        titleJob?.cancel()
        return true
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
        queued = queue.toList(),
        draft = draft,
        titleGenerated = titleGenerated,
        checkpoint = checkpoint,
        contextUsedTokens = contextUsedTokens,
        contextLimitTokens = contextLimitTokens,
        contextExact = contextExact,
    )

    /** Сохраняет чекпойнт контекста после сжатия старой части диалога. */
    fun applyCheckpoint(cp: ContextCheckpoint) {
        checkpoint = cp
        saveNow()
    }

    /** Обновляет индикатор заполнения контекста из AgentCore (факт/оценка). */
    fun updateContextUsage(usedTokens: Int, limitTokens: Int, exact: Boolean) {
        if (limitTokens > 0) contextLimitTokens = limitTokens
        if (usedTokens >= 0) contextUsedTokens = usedTokens
        contextExact = exact
    }

    /** Живой снимок состава контекста из AgentCore. */
    fun updateContextOverview(overview: ContextOverview) {
        liveContextOverview = overview
    }

    /** Снимок контекста для экрана управления: живой во время run, иначе по истории. */
    fun buildContextOverview(): ContextOverview {
        if (isRunning) {
            liveContextOverview?.let { return it }
        }
        val provider = SettingsManager.activeProvider()
        val model = SettingsManager.model(provider)
        val limit = ContextWindow.resolve(provider, model)
        val reserve = when (SettingsManager.normalizeReasoningLevel(provider, model).rank) {
            0, 1, 2 -> 4096
            3 -> 8192
            else -> 12288
        }
        val trigger = TokenBudget.compactTrigger(limit, reserve)
        val history = historyForLlm()
        val lastTask = lastTaskText(history)
        val skillsBlock = SkillsRuntime.repository()?.indexForTask(lastTask).orEmpty()
        val mcpBlock = McpRuntime.promptSectionForDisplay()
        val memoryBlock = MemoryStore.promptBlock(lastTask)
        val estimated = AgentCore.estimateContextTokens(history, lastTask)
        val exact = !isRunning && contextExact && contextUsedTokens > 0
        val base = ContextInspector.fromHistory(
            systemPrompt = AgentCore.systemPromptText(),
            history = history,
            usedTokens = estimated,
            limitTokens = limit,
            exact = exact,
            autoTriggerTokens = trigger,
            skillsBlock = skillsBlock,
            mcpBlock = mcpBlock,
            memoryBlock = memoryBlock,
        )
        return if (exact) base.copy(usedTokens = contextUsedTokens) else base
    }

    /** Пользовательский сброс сохранённого чекпойнта (снова отправлять полную историю). */
    fun clearCheckpoint() {
        if (checkpoint == null) return
        checkpoint = null
        liveContextOverview = null
        refreshContextUsage()
        saveNow()
    }

    /** Последняя пользовательская задача: из истории, а после компакта — из сообщений чата. */
    private fun lastTaskText(history: List<AgentCore.ChatTurn>): String {
        val fromHistory = history.lastOrNull { it.role == "user" && !it.isCheckpoint }
            ?.text.orEmpty().trim()
        if (fromHistory.isNotEmpty()) return fromHistory
        return messages.lastOrNull { it.role == ChatRole.USER && it.id != 0L }
            ?.parts
            ?.filterIsInstance<ChatPart.Text>()
            ?.joinToString(" ") { it.text }
            ?.trim()
            .orEmpty()
    }

    /** Пересчитывает заполнение контекста по текущей истории (оценочно). */
    fun refreshContextUsage() {
        val provider = SettingsManager.activeProvider()
        val model = SettingsManager.model(provider)
        contextLimitTokens = ContextWindow.resolve(provider, model)
        val history = historyForLlm()
        val lastTask = lastTaskText(history)
        contextUsedTokens = AgentCore.estimateContextTokens(history, lastTask)
        contextExact = false
    }

    /** Просит AgentCore сжать контекст на следующем шаге текущего run. */
    fun requestCompactDuringRun() {
        manualCompactRequested = true
    }

    /** Вызывается из AgentCore (IO-поток). */
    fun consumeManualCompactRequest(): Boolean {
        if (!manualCompactRequested) return false
        manualCompactRequested = false
        return true
    }

    /**
     * Ручное сжатие контекста, когда агент не запущен. Вызывать с Main-потока.
     * Возвращает текст ошибки или null при успехе/запросе во время run.
     */
    suspend fun compactContextNow(): String? {
        if (isRunning) {
            requestCompactDuringRun()
            return null
        }
        if (compacting) return AppText.t("Сжатие уже выполняется")
        val chatAtStart = currentId
        val generation = ++compactGeneration
        compacting = true
        return try {
            val provider = SettingsManager.activeProvider()
            val model = SettingsManager.model(provider)
            val history = historyForLlm()
            val snapshotMessages = messages.toList()
            val previous = checkpoint
            val result = withContext(Dispatchers.IO) {
                ContextCompactor.buildIdleCheckpoint(history, snapshotMessages, previous, model)
            }
            if (generation != compactGeneration || currentId != chatAtStart || isRunning) {
                return AppText.t("Сжатие отменено: чат изменился")
            }
            when (result) {
                is ContextCompactor.IdleResult.Success -> {
                    checkpoint = result.checkpoint
                    val curProvider = SettingsManager.activeProvider()
                    val curModel = SettingsManager.model(curProvider)
                    contextLimitTokens = ContextWindow.resolve(curProvider, curModel)
                    val refreshed = historyForLlm()
                    val lastTask = lastTaskText(refreshed)
                    contextUsedTokens = AgentCore.estimateContextTokens(refreshed, lastTask)
                    contextExact = false
                    saveNow()
                    null
                }
                ContextCompactor.IdleResult.Empty -> AppText.t("Нечего сжимать")
                is ContextCompactor.IdleResult.Failed ->
                    AppText.t("Не удалось сжать: {0}").replace("{0}", result.reason)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: "?"
        } finally {
            if (generation == compactGeneration) compacting = false
        }
    }

    /** Немедленное сохранение текущего чата: постановка в очередь, без диска на Main. */
    fun saveNow() {
        val ctx = appCtx ?: return
        persistGeneration++
        val snap = snapshot()
        pending = null
        persistJob?.cancel()
        persistJob = null
        enqueueSave(ctx, snap)
    }

    /** Отложенное сохранение для частых апдейтов стрима. */
    private fun persistDebounced() {
        val ctx = appCtx ?: return
        val generation = ++persistGeneration
        pending = snapshot()
        persistJob?.cancel()
        persistJob = ioScope.launch {
            kotlinx.coroutines.delay(350)
            if (generation != persistGeneration) return@launch
            val snap = pending ?: return@launch
            pending = null
            enqueueSave(ctx, snap)
        }
    }

    /** Принудительно дописать несохранённое (вызывается при уходе приложения в фон). */
    fun flush() {
        val ctx = appCtx ?: return
        val snap = pending ?: return
        pending = null
        persistGeneration++
        persistJob?.cancel()
        persistJob = null
        enqueueSave(ctx, snap)
    }

    private fun enqueueSave(ctx: Context, snap: Conversation) {
        saveExecutor.execute {
            ConversationStore.save(ctx, snap)
            refreshChats()
        }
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
        if (!openInternal(id)) {
            refreshChats()
            return false
        }
        return true
    }

    fun deleteChat(id: String): Boolean {
        if (isRunning && id == currentId) return false
        val ctx = appCtx ?: return false
        persistGeneration++
        pending = null
        persistJob?.cancel()
        persistJob = null
        saveExecutor.execute {
            ConversationStore.delete(ctx, id)
            refreshChats()
        }
        if (id == currentId) {
            val rest = chats.filter { it.id != id }.maxByOrNull { it.updatedAt }
            if (rest == null || !openInternal(rest.id)) createNewInternal()
        }
        refreshChats()
        return true
    }

    fun renameChat(id: String, newTitle: String) {
        val ctx = appCtx ?: return
        val clean = newTitle.trim().take(80)
        if (clean.isBlank()) return
        if (id == currentId) {
            title = clean
            titleGenerated = true
            saveNow()
            return
        }
        saveExecutor.execute {
            val conv = ConversationStore.load(ctx, id) ?: return@execute
            ConversationStore.save(ctx, conv.copy(title = clean, titleGenerated = true))
            refreshChats()
        }
    }

    private fun update(agentId: Long, transform: (List<ChatPart>) -> List<ChatPart>) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        // Позднее событие остановленного/завершённого run не должно оживлять пузырь.
        if (cur.status != MessageStatus.RUNNING) return
        messages[idx] = cur.copy(parts = transform(cur.parts), streaming = true)
        persistDebounced()
    }

    fun startRun(task: String): Long {
        val id = nextId++
        taskProgress = taskProgress.reduce(
            TaskProgressEvent.RunStarted(System.currentTimeMillis()),
        )
        val activeModel = runCatching {
            SettingsManager.model(SettingsManager.activeProvider())
        }.getOrDefault("")
        messages.add(
            ChatMessage(
                id = id,
                role = ChatRole.AGENT,
                parts = emptyList(),
                streaming = true,
                createdAt = System.currentTimeMillis(),
                status = MessageStatus.RUNNING,
                model = activeModel,
            ),
        )
        liveContextOverview = null
        isRunning = true
        saveNow()
        return id
    }

    fun addUserMessage(text: String, attachments: List<Attachment> = emptyList()) {
        val titleSeed = text.ifBlank { attachments.firstOrNull()?.name.orEmpty() }
        if (title.isBlank()) title = titleSeed.replace("\n", " ").trim().take(48)
        val parts = buildList {
            if (text.isNotBlank()) add(ChatPart.Text(text))
            attachments.forEach { add(ChatPart.AttachmentPart(it)) }
        }
        messages.add(
            ChatMessage(
                id = nextId++,
                role = ChatRole.USER,
                parts = parts,
                createdAt = System.currentTimeMillis(),
                status = MessageStatus.DONE,
            ),
        )
        refreshContextUsage()
        saveNow()
    }

    fun appendAgent(agentId: Long, step: String) {
        update(agentId) { parts ->
            val last = parts.lastOrNull()
            if (last is ChatPart.Text) {
                parts.dropLast(1) + ChatPart.Text((last.text + "\n" + step).takeLast(4000))
            } else {
                (parts + ChatPart.Text(step)).takeLast(120)
            }
        }
    }

    fun appendCard(agentId: Long, card: ToolCard) {
        update(agentId) { parts -> (parts + ChatPart.Tool(card)).takeLast(120) }
    }

    fun updateTaskProgress(steps: List<TodoStep>) {
        taskProgress = taskProgress.reduce(
            TaskProgressEvent.TodosUpdated(steps, System.currentTimeMillis()),
        )
    }

    fun finishTaskProgress(failed: Boolean) {
        if (!taskProgress.running && !taskProgress.hasSteps) return
        taskProgress = taskProgress.reduce(
            TaskProgressEvent.RunFinished(System.currentTimeMillis(), failed),
        )
    }

    fun appendThinking(agentId: Long, line: String) {
        update(agentId) { parts -> appendThoughtPart(parts, line, delta = false) }
    }

    /** Дельта рассуждений из стрима: дописывается без перевода строки. */
    fun appendThinkingDelta(agentId: Long, delta: String) {
        if (delta.isEmpty()) return
        update(agentId) { parts -> appendThoughtPart(parts, delta, delta = true) }
    }

    /**
     * Мысль/план дописывается в текущий Thinking-блок. Если после него уже
     * идёт стримовый ответ (Text), план остаётся перед ответом, а не создаёт
     * второй блок после него.
     */
    private fun appendThoughtPart(
        parts: List<ChatPart>,
        text: String,
        delta: Boolean,
    ): List<ChatPart> {
        if (text.isEmpty()) return parts
        fun merge(old: String): String = if (delta) {
            (old + text).takeLast(6000)
        } else {
            (old + "\n" + text).takeLast(3000)
        }
        val last = parts.lastOrNull()
        if (last is ChatPart.Thinking) {
            return parts.dropLast(1) + ChatPart.Thinking(merge(last.text))
        }
        val lastThinkingIdx = parts.indexOfLast { it is ChatPart.Thinking }
        if (lastThinkingIdx >= 0) {
            val after = parts.subList(lastThinkingIdx + 1, parts.size)
            if (after.isNotEmpty() && after.all { it is ChatPart.Text }) {
                val old = parts[lastThinkingIdx] as ChatPart.Thinking
                return parts.toMutableList().also {
                    it[lastThinkingIdx] = ChatPart.Thinking(merge(old.text))
                }
            }
        }
        val trailingText = parts.takeLastWhile { it is ChatPart.Text }
        return if (trailingText.isNotEmpty()) {
            val head = parts.dropLast(trailingText.size)
            (head + ChatPart.Thinking(text) + trailingText).takeLast(120)
        } else {
            (parts + ChatPart.Thinking(text)).takeLast(120)
        }
    }

    fun setAsk(id: Long, question: String, options: List<String>, secret: Boolean) {
        pendingAsk = AskRequest(id, question, options, secret)
    }

    /** Ответ пользователя на ask_user; для secret значение уходит только в run. */
    fun answerAsk(answer: String) {
        val ask = pendingAsk ?: return
        AgentCore.submitAnswer(ask.id, answer)
        // Ответ (включая secret) уходит только в run и не остаётся в UI-состоянии;
        // устаревший pendingAsk тоже очищаем, даже если run уже не ждёт ответа.
        if (pendingAsk?.id == ask.id) pendingAsk = null
    }

    fun cancelAsk() {
        answerAsk("(cancelled by user)")
    }

    fun setReply(agentId: Long, reply: String) {
        val streamed = replyStreamingId == agentId
        if (streamed) replyStreamingId = null
        update(agentId) { parts ->
            if (streamed) {
                // Черновик уже показан стримом — заменяем последний Text,
                // даже если после него успел появиться блок мыслей.
                val idx = parts.indexOfLast { it is ChatPart.Text }
                if (idx >= 0) {
                    return@update parts.toMutableList().also {
                        it[idx] = ChatPart.Text(reply)
                    }
                }
            }
            (parts + ChatPart.Text(reply)).takeLast(120)
        }
    }

    /** Дельта финального ответа из стрима: дописывается в тот же Text-парт. */
    fun appendReplyDelta(agentId: Long, delta: String) {
        if (delta.isEmpty()) return
        replyStreamingId = agentId
        update(agentId) { parts ->
            val last = parts.lastOrNull()
            if (last is ChatPart.Text) {
                parts.dropLast(1) + ChatPart.Text((last.text + delta).takeLast(8000))
            } else {
                (parts + ChatPart.Text(delta)).takeLast(120)
            }
        }
    }

    fun finishRun(agentId: Long, result: String) {
        contextExact = false
        manualCompactRequested = false
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) {
            clearStreamingFlags()
            isRunning = false
            saveNow()
            return
        }
        val cur = messages[idx]
        val streamed = replyStreamingId == agentId
        val lastTextIdx = cur.parts.indexOfLast { it is ChatPart.Text }
        val lastText = if (lastTextIdx >= 0) {
            (cur.parts[lastTextIdx] as ChatPart.Text).text.trim()
        } else {
            ""
        }
        val parts = when {
            result.isBlank() || lastText == result.trim() -> cur.parts
            streamed && lastTextIdx >= 0 -> cur.parts.toMutableList().also {
                it[lastTextIdx] = ChatPart.Text(result)
            }
            else -> (cur.parts + ChatPart.Text(result)).takeLast(120)
        }
        messages[idx] = cur.copy(
            parts = parts,
            streaming = false,
            status = MessageStatus.DONE,
        )
        clearStreamingFlags()
        isRunning = false
        saveNow()
    }

    /** Завершение с ошибкой: текст ошибки остаётся в чате, очередь не запускается. */
    /** Run завершился, но цель не подтверждена: не выдаём это за успех. */
    fun finishIncomplete(agentId: Long, reason: String) {
        contextExact = false
        manualCompactRequested = false
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx >= 0) {
            val cur = messages[idx]
            val parts = if (reason.isBlank() || cur.plainText().contains(reason)) {
                cur.parts
            } else {
                (cur.parts + ChatPart.Text(reason)).takeLast(120)
            }
            messages[idx] = cur.copy(
                parts = parts,
                streaming = false,
                status = MessageStatus.INCOMPLETE,
            )
        }
        clearStreamingFlags()
        isRunning = false
        saveNow()
    }

    fun finishError(agentId: Long, reason: String) {
        contextExact = false
        manualCompactRequested = false
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx >= 0) {
            val cur = messages[idx]
            messages[idx] = cur.copy(
                parts = (cur.parts + ChatPart.Text(reason)).takeLast(120),
                streaming = false,
                status = MessageStatus.ERROR,
            )
        }
        clearStreamingFlags()
        isRunning = false
        saveNow()
    }

    fun markStopped(reason: String) {
        contextExact = false
        manualCompactRequested = false
        val idx = messages.indexOfLast { it.streaming }
        if (idx >= 0) {
            val cur = messages[idx]
            messages[idx] = cur.copy(
                parts = (cur.parts + ChatPart.Text(reason)).takeLast(120),
                streaming = false,
                status = MessageStatus.STOPPED,
            )
        }
        clearStreamingFlags()
        isRunning = false
        saveNow()
    }

    private fun clearStreamingFlags() {
        replyStreamingId = null
        pendingAsk = null
        for (i in messages.indices) {
            if (messages[i].streaming) {
                messages[i] = messages[i].copy(streaming = false)
            }
        }
    }

    /** Сброс чекпойнта, если изменение затронуло сообщения, уже покрытые саммари. */
    private fun dropCheckpointIfCovered(ids: Collection<Long>) {
        val cp = checkpoint ?: return
        if (ids.any { it <= cp.coveredThroughId }) checkpoint = null
    }

    /** Удаляет сообщения начиная с index (для retry/regenerate). */
    fun truncateFrom(index: Int) {
        compactGeneration++
        compacting = false
        if (index !in messages.indices) return
        dropCheckpointIfCovered(messages.subList(index, messages.size).map { it.id })
        while (messages.size > index) {
            messages.removeAt(messages.lastIndex)
        }
        refreshContextUsage()
        saveNow()
    }

    /** Удалить одно сообщение (кроме приветствия и во время run). */
    fun deleteMessage(id: Long): Boolean {
        compactGeneration++
        compacting = false
        if (isRunning || id == 0L) return false
        val index = messages.indexOfFirst { it.id == id }
        if (index < 0) return false
        dropCheckpointIfCovered(listOf(id))
        messages.removeAt(index)
        refreshContextUsage()
        saveNow()
        return true
    }

    /** Удалить несколько сообщений (мультивыбор). */
    /** Очищает историю текущего чата (slash-команда /clear). */
    fun clearMessages(): Boolean {
        compactGeneration++
        compacting = false
        if (isRunning) return false
        messages.clear()
        queue.clear()
        checkpoint = null
        taskProgress = TaskProgress()
        liveContextOverview = null
        contextUsedTokens = 0
        contextLimitTokens = 0
        contextExact = false
        nextId = 1L
        nextQueueId = 1L
        refreshContextUsage()
        saveNow()
        return true
    }

    fun deleteMessages(ids: Set<Long>): Int {
        compactGeneration++
        compacting = false
        if (isRunning) return 0
        val targets = ids - 0L
        if (targets.isEmpty()) return 0
        val removedCount = messages.count { it.id in targets }
        if (removedCount == 0) return 0
        dropCheckpointIfCovered(targets)
        messages.removeAll { it.id in targets }
        refreshContextUsage()
        saveNow()
        return removedCount
    }

    fun updateDraft(text: String) {
        if (draft == text) return
        draft = text
        persistDebounced()
    }

    fun enqueue(text: String): QueuedMessage {
        val clean = text.trim().take(4000)
        while (queue.size >= 20) queue.removeAt(0)
        val item = QueuedMessage(
            id = nextQueueId++,
            text = clean,
            createdAt = System.currentTimeMillis(),
        )
        queue.add(item)
        saveNow()
        return item
    }

    fun removeQueued(id: Long): Boolean {
        val removed = queue.removeAll { it.id == id }
        if (removed) saveNow()
        return removed
    }

    fun clearQueue() {
        if (queue.isEmpty()) return
        queue.clear()
        saveNow()
    }

    fun takeNextQueued(): QueuedMessage? {
        val next = queue.firstOrNull() ?: return null
        queue.removeAt(0)
        saveNow()
        return next
    }

    fun requeueFront(item: QueuedMessage) {
        queue.add(0, item)
        saveNow()
    }

    /** Просит модель придумать короткое имя чата; ошибки молча игнорируются. */
    fun maybeGenerateTitle(task: String, reply: String) {
        if (titleGenerated) return
        if (titleJob?.isActive == true) return
        val conversationId = currentId
        val titleProvider = SettingsManager.activeProvider()
        val titleKey = SettingsManager.apiKey(titleProvider)
        val titleModel = SettingsManager.model(titleProvider)
        titleJob = ioScope.launch {
            val generated = TitleGenerator.generate(
                task, reply, titleProvider, titleKey, titleModel,
            )
            if (generated == null) {
                android.util.Log.d("LLDroid", "TITLE: no title generated")
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (conversationId != currentId || titleGenerated) {
                    android.util.Log.d(
                        "LLDroid",
                        "TITLE: skipped current=$currentId generated=$titleGenerated",
                    )
                    return@withContext
                }
                android.util.Log.d("LLDroid", "TITLE apply: $generated")
                title = generated
                titleGenerated = true
                saveNow()
            }
        }
    }

    fun historyForLlm(): List<AgentCore.ChatTurn> {
        val cp = checkpoint?.takeIf { it.summary.isNotBlank() }
        val out = ArrayList<AgentCore.ChatTurn>()
        // Как в OpenCode: последний чекпойнт заменяет всё, что было до него,
        // кроме дословного recent-context из сохранённого хвоста.
        if (cp != null) {
            out.add(ContextHistory.checkpointTurn(cp, messages.toList()))
        }
        // Модель должна видеть прошлые шаги, рассуждения и результаты даже
        // после ошибки/остановки предыдущего run, чтобы «Продолжай» имел контекст.
        val newestFirst = ArrayList<AgentCore.ChatTurn>()
        var totalChars = 0
        for (msg in messages.asReversed()) {
            if (msg.streaming || msg.id == 0L) continue
            if (cp != null && msg.id <= cp.coveredThroughId) continue
            val role = if (msg.role == ChatRole.USER) "user" else "assistant"
            val chunks = msg.parts.mapNotNull { part ->
                when (part) {
                    is ChatPart.Text -> part.text.trim().take(6000).takeIf { it.isNotEmpty() }
                    is ChatPart.Thinking ->
                        part.text.trim().take(1500).takeIf { it.isNotEmpty() }?.let { "thinking: $it" }
                    is ChatPart.Tool ->
                        "history tool trace (context only, not a reply format): " +
                            "${part.card.title.take(160)} -> ${part.card.detail.take(1000)} " +
                            "[${if (part.card.ok) "OK" else "FAIL"}]"
                    is ChatPart.AttachmentPart ->
                        "[attachment: ${part.attachment.name}] ${part.attachment.path}"
                }
            }
            var body = chunks.joinToString("\n").trim()
            if (body.length > MESSAGE_HISTORY_MAX_CHARS) {
                val keep = MESSAGE_HISTORY_MAX_CHARS - 32
                body = "…[earlier parts truncated]\n" + body.takeLast(keep.coerceAtLeast(100))
            }
            if (body.isBlank()) body = "(empty step)"
            val prefix = if (msg.role == ChatRole.AGENT) {
                when (msg.status) {
                    MessageStatus.ERROR ->
                        "[previous run ended with error — continue from where it stopped]\n"
                    MessageStatus.STOPPED ->
                        "[previous run was stopped — continue if the user asks]\n"
                    MessageStatus.INCOMPLETE ->
                        "[previous run was not verified — continue if needed]\n"
                    else -> ""
                }
            } else {
                ""
            }
            val turn = AgentCore.ChatTurn(role, prefix + body, id = msg.id)
            if (newestFirst.isNotEmpty() &&
                totalChars + turn.text.length > HISTORY_TOTAL_CHARS
            ) {
                break
            }
            newestFirst.add(turn)
            totalChars += turn.text.length
            if (newestFirst.size >= HISTORY_MAX_MESSAGES) break
        }
        out.addAll(newestFirst.asReversed())
        return out
    }

    private const val MESSAGE_HISTORY_MAX_CHARS = 12_000
    private const val HISTORY_TOTAL_CHARS = 300_000
    private const val HISTORY_MAX_MESSAGES = 200
}
