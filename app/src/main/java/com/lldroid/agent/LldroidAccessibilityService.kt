package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.lldroid.agent.connector.ConnectorRedaction
import com.lldroid.agent.connector.toConnectorFieldHints
import kotlinx.coroutines.*

class LldroidAccessibilityService : AccessibilityService() {

    companion object {
        const val ACTION_STOP = "com.lldroid.agent.STOP"
        // Состояние наблюдаемое: UI скрывает баннер, как только сервис подключился.
        private val instanceState =
            androidx.compose.runtime.mutableStateOf<LldroidAccessibilityService?>(null)
        var instance: LldroidAccessibilityService?
            get() = instanceState.value
            private set(value) {
                instanceState.value = value
            }
        @Volatile var overlayRect: Rect? = null
            private set

        /** Здоровье Accessibility: grace при перепривязке и честные OEM-ошибки. */
        val healthGuard: SessionHealthGuard = SessionHealthGuard(
            device = DeviceProfile(
                manufacturer = Build.MANUFACTURER,
                brand = Build.BRAND,
                model = Build.MODEL,
                sdkInt = Build.VERSION.SDK_INT,
                fingerprint = Build.FINGERPRINT,
                display = Build.DISPLAY,
            ),
        )

        private fun inOverlay(rect: Rect): Boolean {
            val o = overlayRect ?: return false
            return o.contains(rect)
        }

        fun getUiTree(): String {
            val srv = instance ?: return ""
            val root = srv.rootInActiveWindow ?: pickWindowRoot(srv)
            if (root == null) return ""
            return try {
                srv.dumpTree(root)
            } finally {
                runCatching { root.recycle() }
            }
        }

        fun isReady(): Boolean {
            val root = instance?.rootInActiveWindow ?: return false
            return try {
                true
            } finally {
                root.recycle()
            }
        }

    fun getUiSummary(): String {
        return a11ySummary(null)
    }


        private fun a11ySummary(note: String?): String {
            val srv = instance ?: return "(no service)"
            val sb = StringBuilder()
            if (note != null) sb.appendLine(note)
            val root = srv.rootInActiveWindow ?: pickWindowRoot(srv)
            if (root == null) {
                sb.appendLine("(no window)")
                return sb.toString()
            }
            return try {
                sb.append(buildSummary(root))
                sb.toString()
            } finally {
                runCatching { root.recycle() }
            }
        }

        /** Chooses the most relevant window root instead of an arbitrary first window. */
        private fun pickWindowRoot(srv: LldroidAccessibilityService): AccessibilityNodeInfo? {
            val windows = try {
                srv.windows
            } catch (_: Exception) {
                return null
            }
            val sorted = windows.sortedWith(
                compareByDescending<android.view.accessibility.AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending {
                        it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                    },
            )
            for (window in sorted) {
                try {
                    val root = window.root ?: continue
                    return root
                } catch (_: Exception) {
                }
            }
            return null
        }

        private fun buildSummary(root: AccessibilityNodeInfo): String {
            val sb = StringBuilder()
            val pkg = root.packageName?.toString() ?: ""
            val dm = instance?.resources?.displayMetrics
            val screen = if (dm != null) {
                val density = String.format(java.util.Locale.US, "%.2f", dm.density)
                " | screen ${dm.widthPixels}x${dm.heightPixels} @${density}x"
            } else {
                ""
            }
            sb.appendLine("App: $pkg$screen | children: ${root.childCount}")
            val idx = intArrayOf(0)
            collectLabeled(root, sb, idx, 0, lenient = false)
            if (idx[0] == 0) {
                collectLabeled(root, sb, idx, 0, lenient = true)
            }
            if (idx[0] == 0) {
                sb.appendLine("(!) UI tree degraded — showing element outlines.")
                dumpCoords(root, sb, intArrayOf(0), 0)
            }
            return sb.toString()
        }

        private fun dumpCoords(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray, depth: Int,
        ) {
            if (idx[0] >= 35 || depth > 50) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (inOverlay(rect)) return
            val w = rect.right - rect.left
            val h = rect.bottom - rect.top
            val dm = instance?.resources?.displayMetrics
            val fullW = dm?.widthPixels ?: 0
            val fullH = dm?.heightPixels ?: 0
            val fullscreen = fullW > 0 && fullH > 0 && w >= fullW * 0.9 && h >= fullH * 0.9
            if (!fullscreen && w in 12..1600 && h in 12..1600) {
                val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
                sb.appendLine("[${idx[0]}] UNKNOWN $cls @ (${(rect.left+rect.right)/2},${(rect.top+rect.bottom)/2}) ${w}x$h")
                idx[0]++
            }
            for (i in 0 until node.childCount) {
                if (idx[0] >= 35) return
                val child = node.getChild(i) ?: continue
                dumpCoords(child, sb, idx, depth + 1)
                child.recycle()
            }
        }

        data class NodeFields(
            val text: String,
            val desc: String,
            val hint: String,
            val rid: String,
        )

        private fun nodeFields(node: AccessibilityNodeInfo): NodeFields {
            val sensitive = ConnectorRedaction.isSensitive(node.toConnectorFieldHints())
            return NodeFields(
                text = ConnectorRedaction.text(sensitive, node.text?.toString()),
                desc = ConnectorRedaction.text(sensitive, node.contentDescription?.toString()),
                hint = ConnectorRedaction.text(sensitive, node.hintText?.toString()),
                rid = node.viewIdResourceName?.substringAfterLast('/') ?: "",
            )
        }

        private fun isSignificant(
            node: AccessibilityNodeInfo,
            fields: NodeFields,
            lenient: Boolean,
        ): Boolean {
            val strict = node.isClickable || node.isEditable ||
                fields.text.isNotEmpty() || fields.desc.isNotEmpty() || fields.hint.isNotEmpty()
            val extra = lenient && (node.isScrollable || fields.rid.isNotEmpty())
            return strict || extra
        }

        private fun collectLabeled(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray, depth: Int, lenient: Boolean,
        ) {
            if (idx[0] >= 35 || depth > 50) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (inOverlay(rect)) return
            val fields = nodeFields(node)
            val text = fields.text
            val desc = fields.desc
            val hint = fields.hint
            val rid = fields.rid
            if (isSignificant(node, fields, lenient)) {
                val cx = (rect.left + rect.right) / 2
                val cy = (rect.top + rect.bottom) / 2
                val type = when {
                    node.isEditable -> "EDIT"
                    node.isClickable -> "BTN"
                    desc.isNotEmpty() -> "DESC"
                    text.isNotEmpty() -> "TXT"
                    hint.isNotEmpty() -> "HINT"
                    node.isScrollable -> "SCROLL"
                    else -> "RID"
                }
                val label = text.ifBlank { desc.ifBlank { hint.ifBlank { rid } } }
                // Длинный текст (терминал, лог, статья) обрезаем с двух сторон:
                // по хвосту видно результат последней команды и приглашение.
                val shown = if (label.length <= 120) {
                    label
                } else {
                    label.take(60) + " … " + label.takeLast(220)
                }
                val r = if (rid.isNotEmpty()) " #$rid" else ""
                val state = buildString {
                    if (node.isCheckable) append(if (node.isChecked) " [ON]" else " [OFF]")
                    if (node.isPassword) append(" [pw]")
                    if (node.isScrollable) append(" [scroll]")
                    if (!node.isEnabled) append(" [disabled]")
                }
                sb.appendLine(
                    "[${idx[0]}] $type \"${shown.take(300)}\"$r$state " +
                        "@ ($cx,$cy) ${rect.width()}x${rect.height()}",
                )
                idx[0]++
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                collectLabeled(child, sb, idx, depth + 1, lenient)
                child.recycle()
                if (idx[0] >= 35) return
            }
        }
    }

    /** Пакет активного окна без построения полного XML-дерева. */
    fun getCurrentPackage(): String {
        val root = rootInActiveWindow ?: pickWindowRoot(this) ?: return ""
        return try {
            root.packageName?.toString().orEmpty()
        } finally {
            root.recycle()
        }
    }

    /** Тап по элементу дерева: индекс из снимка, текст или resource-id. */
    fun clickUiElement(nodeIndex: Int?, label: String?, rid: String?): Boolean =
        withUiElement(nodeIndex, label, rid, requireEditable = false) { node ->
            val chain = mutableListOf<AccessibilityNodeInfo>()
            var target: AccessibilityNodeInfo? = node
            var depth = 0
            while (target != null && !target.isClickable && depth < 8) {
                val parent = target.parent ?: break
                chain.add(parent)
                target = parent
                depth++
            }
            val clicked = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            val result = if (clicked) true else tapElementBounds(node)
            chain.forEach { it.recycle() }
            result
        }

    /** Ввод текста через ACTION_SET_TEXT, без IME и буфера обмена. */
    fun setUiElementText(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        value: String,
    ): Boolean = withUiElement(nodeIndex, label, rid, requireEditable = true) { node ->
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = android.os.Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                value,
            )
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Скролл конкретного элемента, а не всего экрана. */
    fun scrollUiElement(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        forward: Boolean,
    ): Boolean = withUiElement(nodeIndex, label, rid, requireEditable = false) { node ->
        node.performAction(
            if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            },
        )
    }

    private fun withUiElement(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        requireEditable: Boolean,
        block: (AccessibilityNodeInfo) -> Boolean,
    ): Boolean {
        val root = rootInActiveWindow ?: pickWindowRoot(this) ?: return false
        try {
            var node = findUiElement(
                root,
                nodeIndex,
                label,
                rid,
                requireEditable,
                lenient = false,
            )
            if (node == null && nodeIndex != null) {
                node = findUiElement(
                    root,
                    nodeIndex,
                    label,
                    rid,
                    requireEditable,
                    lenient = true,
                )
            }
            if (node == null) return false
            return try {
                block(node)
            } finally {
                node.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private fun findUiElement(
        root: AccessibilityNodeInfo,
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        requireEditable: Boolean,
        lenient: Boolean,
    ): AccessibilityNodeInfo? = findUiElementRec(
        root,
        intArrayOf(0),
        nodeIndex,
        label,
        rid,
        requireEditable,
        lenient,
    )

    private fun findUiElementRec(
        node: AccessibilityNodeInfo,
        counter: IntArray,
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        requireEditable: Boolean,
        lenient: Boolean,
    ): AccessibilityNodeInfo? {
        if (counter[0] >= 35) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (inOverlay(rect)) return null
        val fields = nodeFields(node)
        val text = fields.text
        val desc = fields.desc
        val hint = fields.hint
        val nodeRid = fields.rid
        if (isSignificant(node, fields, lenient)) {
            val index = counter[0]++
            val nodeLabel = text.ifBlank { desc.ifBlank { hint.ifBlank { nodeRid } } }
            val matches = when {
                nodeIndex != null -> index == nodeIndex
                rid != null -> nodeRid.equals(rid, ignoreCase = true)
                label != null -> nodeLabel.equals(label, ignoreCase = true) ||
                    text.contains(label, ignoreCase = true) ||
                    desc.contains(label, ignoreCase = true) ||
                    hint.contains(label, ignoreCase = true)
                else -> false
            }
            if (matches && (!requireEditable || node.isEditable)) return node
        }
        for (i in 0 until node.childCount) {
            if (counter[0] >= 35) return null
            val child = node.getChild(i) ?: continue
            val found = findUiElementRec(
                child,
                counter,
                nodeIndex,
                label,
                rid,
                requireEditable,
                lenient,
            )
            if (found != null) return found
            child.recycle()
        }
        return null
    }

    private fun tapElementBounds(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        val path = android.graphics.Path().apply {
            moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(
                android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 1),
            )
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun takeScreenshotBitmap(callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null)
            return
        }
        try {
            val display = getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display == null) {
                callback(null)
                return
            }
            takeScreenshot(
                display.displayId,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val hb = screenshot.hardwareBuffer
                        try {
                            val raw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            try {
                                callback(raw?.copy(Bitmap.Config.ARGB_8888, false))
                            } finally {
                                raw?.recycle()
                            }
                        } catch (_: Exception) {
                            callback(null)
                        } finally {
                            try { hb.close() } catch (_: Exception) {}
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w("LLDroid", "sysScreenshot failed: errorCode=$errorCode")
                        callback(null)
                    }
                },
            )
        } catch (_: Exception) {
            callback(null)
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var agentJob: Job? = null
    private var runSeq = 0L
    private val uiEventLock = Any()
    private val recentUiEvents = ArrayDeque<UiEvent>()
    private val uiEventWaiters = ArrayList<UiEventWaiter>()

    private class UiEventWaiter(
        val packageName: String?,
        val kinds: Set<String>,
        val contains: String?,
        val deferred: CompletableDeferred<UiEvent>,
    )
    private var pendingStart: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var annotationOverlay: ScreenAnnotationOverlay? = null

    fun annotate(params: org.json.JSONObject): ScreenAnnotationOverlay.ApplyResult {
        val overlay = annotationOverlay
            ?: ScreenAnnotationOverlay(this).also { annotationOverlay = it }
        return overlay.apply(params)
    }

    fun clearAnnotations(): Int = annotationOverlay?.clear() ?: 0

    private var bubbleView: OverlayBubble? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleWm: WindowManager? = null
    private var bubbleMoveAnimator: ValueAnimator? = null
    private var bubbleDismissedForRun = false
    private var bubbleOwnForeground: Boolean? = null
    private var lastRunCompleted = false
    private var bubbleAccX = 0f
    private var bubbleAccY = 0f

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        healthGuard.onServiceConnected()
        SettingsManager.init(applicationContext)
        MemoryStore.init(applicationContext)
        AgentSession.init(this)
        createNotificationChannel()
        annotationOverlay = ScreenAnnotationOverlay(this)
        refreshBubbleForForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopAgent()
        return START_NOT_STICKY
    }

    fun runAgent(
        task: String,
        history: List<AgentCore.ChatTurn> = emptyList(),
        attachments: List<Attachment> = emptyList(),
    ) {
        AgentSession.init(this)
        mainHandler.post {
            // Старый run должен полностью завершиться, иначе два цикла
            // делят eventSink, lastTreeHash и foreground-уведомление.
            val old = agentJob
            if (old != null && old.isActive) {
                old.cancel()
                old.invokeOnCompletion {
                    mainHandler.post { startAgentRun(task, history, attachments) }
                }
            } else {
                startAgentRun(task, history, attachments)
            }
        }
    }

    /** Продолжает прерванный run из чекпоинта в том же чате. */
    fun resumeAgent(checkpoint: RunCheckpoint) {
        AgentSession.init(this)
        mainHandler.post {
            startAgentRun(checkpoint.task, emptyList(), emptyList(), checkpoint)
        }
    }

    private fun startAgentRun(
        task: String,
        history: List<AgentCore.ChatTurn>,
        attachments: List<Attachment> = emptyList(),
        resume: RunCheckpoint? = null,
    ) {
        if (AgentSession.isRunning) return
        val runId = ++runSeq
        if (resume == null) {
            RunCheckpointStore.clear()
            AgentSession.addUserMessage(task, attachments)
        } else if (resume.chatId.isNotBlank() && AgentSession.currentId != resume.chatId) {
            if (!AgentSession.openChat(resume.chatId)) {
                RunCheckpointStore.clear()
                return
            }
        }
        val chatId = AgentSession.currentId
        val agentId = AgentSession.startRun(task)
        val userMessageId = AgentSession.messages
            .lastOrNull { it.role == ChatRole.USER && it.id != 0L }
            ?.id ?: 0L
        val existingCheckpoint = AgentSession.checkpoint
        Log.d("LLDroid", "CHECKPOINT start chat=$chatId agent=$agentId resume=${resume != null}")
        bubbleDismissedForRun = false
        refreshBubbleForForeground()
        agentJob = serviceScope.launch {
            var success = false
            try {
                startForegroundNotification(
                    AppText.f("Выполняется: {0}", task.take(60)),
                )
            } catch (e: Exception) {
                Log.w("LLDroid", "startForeground failed: ${e.message}")
            }
            try {
                val result = AgentCore.execute(
                    task,
                    history,
                    attachments,
                    chatId = chatId,
                    agentId = agentId,
                    resume = resume,
                    userMessageId = userMessageId,
                    existingCheckpoint = existingCheckpoint,
                ) { event ->
                    launch(Dispatchers.Main) {
                        if (runId == runSeq) applyEvent(agentId, event)
                    }
                }
                withContext(Dispatchers.Main) {
                    if (runId != runSeq) return@withContext
                    if (result.startsWith(AgentCore.INCOMPLETE_PREFIX)) {
                        finishIncomplete(
                            agentId,
                            result.removePrefix(AgentCore.INCOMPLETE_PREFIX),
                        )
                    } else {
                        success = true
                        finishOk(agentId, result, success = true)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (runId == runSeq) {
                        finishOk(
                            agentId,
                            AppText.f("Ошибка: {0}", e.message ?: "?"),
                            success = false,
                        )
                    }
                }
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (success) {
                    mainHandler.post { maybeStartNextQueued(runId) }
                }
            }
        }
    }

    private fun applyEvent(agentId: Long, event: AgentCore.AgentEvent) {
        when (event) {
            is AgentCore.AgentEvent.Thinking ->
                AgentSession.appendThinking(agentId, event.text.take(4000))
            is AgentCore.AgentEvent.ThinkingDelta ->
                AgentSession.appendThinkingDelta(agentId, event.text)
            is AgentCore.AgentEvent.ToolCall ->
                AgentSession.appendCard(
                    agentId,
                    ToolCard(event.title, event.detail, event.ok, event.terminalId),
                )
            is AgentCore.AgentEvent.Note ->
                AgentSession.appendThinking(agentId, event.text)
            is AgentCore.AgentEvent.Reply ->
                AgentSession.setReply(agentId, event.text)
            is AgentCore.AgentEvent.ReplyDelta ->
                AgentSession.appendReplyDelta(agentId, event.text)
            is AgentCore.AgentEvent.Ask ->
                AgentSession.setAsk(event.id, event.question, event.options, event.secret)
            is AgentCore.AgentEvent.Checkpoint ->
                AgentSession.applyCheckpoint(event.checkpoint)
            is AgentCore.AgentEvent.ContextUsage ->
                AgentSession.updateContextUsage(
                    event.usedTokens,
                    event.limitTokens,
                    event.exact,
                )
            is AgentCore.AgentEvent.ContextSnapshot ->
                AgentSession.updateContextOverview(event.overview)
            is AgentCore.AgentEvent.TodoUpdate ->
                AgentSession.updateTaskProgress(event.steps)
            AgentCore.AgentEvent.Verifying -> { /* тихий шаг, без мусора в ленте */ }
        }
    }

    private fun finishOk(agentId: Long, result: String, success: Boolean = true) {
        RunCheckpointStore.clear()
        AgentSession.finishTaskProgress(failed = !success)
        if (!success) {
            AgentSession.finishError(agentId, result)
            lastRunCompleted = false
            setBubbleRunning(false)
            setBubbleCompleted(false)
            Toast.makeText(this, AppText.t("Ошибка"), Toast.LENGTH_SHORT).show()
            vibrateShort()
            return
        }
        AgentSession.finishRun(agentId, result)
        val task = AgentSession.messages
            .lastOrNull { it.role == ChatRole.USER }
            ?.plainText()
            .orEmpty()
        if (task.isNotBlank()) {
            AgentSession.maybeGenerateTitle(task, result)
        }
        lastRunCompleted = true
        setBubbleRunning(false)
        setBubbleCompleted(true)
        Toast.makeText(this, AppText.t("Готово"), Toast.LENGTH_SHORT).show()
        vibrateShort()
    }

    private fun finishIncomplete(agentId: Long, reason: String) {
        RunCheckpointStore.clear()
        AgentSession.finishTaskProgress(failed = true)
        AgentSession.finishIncomplete(agentId, reason)
        lastRunCompleted = false
        setBubbleRunning(false)
        setBubbleCompleted(false)
        Toast.makeText(this, AppText.t("Не подтверждено"), Toast.LENGTH_SHORT).show()
        vibrateShort()
    }

    /** После успешного run запускает следующее сообщение из очереди. */
    private fun maybeStartNextQueued(runId: Long) {
        if (runId != runSeq) return
        if (AgentSession.isRunning || AgentSession.queue.isEmpty()) return
        val next = AgentSession.takeNextQueued() ?: return
        val conversationId = AgentSession.currentId
        scheduleStart(350L) {
            when {
                AgentSession.currentId != conversationId -> AgentSession.requeueFront(next)
                AgentSession.isRunning -> AgentSession.requeueFront(next)
                else -> runAgent(next.text, AgentSession.historyForLlm())
            }
        }
    }

    private fun scheduleStart(delayMs: Long, block: () -> Unit) {
        pendingStart?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingStart = null
            block()
        }
        pendingStart = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    fun stopAgent(startText: String? = null) {
        pendingStart?.let {
            mainHandler.removeCallbacks(it)
            pendingStart = null
        }
        val wasRunning = AgentSession.isRunning
        RunCheckpointStore.clear()
        val old = agentJob
        runSeq++
        // КРИТИЧНО: отменяем корутину run. Без этого UI/сессия уже
        // показывают «Остановлено», но фоновый цикл AgentCore продолжает
        // выполнять действия (открывает приложения/настройки) невидимо.
        if (old != null && old.isActive) {
            old.cancel()
        }
        if (wasRunning) {
            AgentSession.markStopped(AppText.t("Остановлено пользователем"))
            Toast.makeText(this, AppText.t("Агент остановлен"), Toast.LENGTH_SHORT).show()
        }
        lastRunCompleted = false
        setBubbleRunning(false)
        setBubbleCompleted(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (startText != null) {
            if (old != null && old.isActive) {
                old.invokeOnCompletion {
                    mainHandler.post {
                        if (!AgentSession.isRunning) {
                            runAgent(startText, AgentSession.historyForLlm())
                        }
                    }
                }
            } else {
                mainHandler.post {
                    if (!AgentSession.isRunning) {
                        runAgent(startText, AgentSession.historyForLlm())
                    }
                }
            }
        }
    }

    private fun startForegroundNotification(text: String) {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, LldroidAccessibilityService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, "lldroid_agent")
            .setContentTitle("LLDroid Agent")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, AppText.t("Стоп"), stopPi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        startForeground(1, n)
    }

    private fun vibrateShort() {
        try {
            val vib = getSystemService(Vibrator::class.java) ?: return
            vib.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    fun refreshBubbleVisibility() {
        bubbleDismissedForRun = false
        refreshBubbleForForeground()
    }

    /** MainActivity сообщает, что хост-приложение вышло на передний план. */
    fun onHostForegroundChanged() {
        mainHandler.postDelayed({ refreshBubbleForForeground() }, 250L)
    }

    private fun ownAppForeground(): Boolean = getCurrentPackage() == packageName

    private fun refreshBubbleForForeground() {
        val own = ownAppForeground()
        val changed = bubbleOwnForeground != own
        bubbleOwnForeground = own
        if (!SettingsManager.bubbleEnabled || bubbleDismissedForRun || own) {
            hideBubble()
            return
        }
        if (changed || bubbleView == null) {
            showBubble()
            setBubbleRunning(AgentSession.isRunning)
            setBubbleCompleted(!AgentSession.isRunning && lastRunCompleted)
            if (bubbleView == null) {
                // Окно ещё не успело смениться — повторим чуть позже.
                mainHandler.postDelayed({
                    if (!ownAppForeground() && bubbleView == null) {
                        showBubble()
                        setBubbleRunning(AgentSession.isRunning)
                        setBubbleCompleted(!AgentSession.isRunning && lastRunCompleted)
                    }
                }, 300L)
            }
        }
    }

    private fun showBubble() {
        if (!SettingsManager.bubbleEnabled || bubbleDismissedForRun) return
        if (ownAppForeground()) return
        if (bubbleView != null) {
            setBubbleRunning(AgentSession.isRunning)
            return
        }
        val wm = getSystemService(WindowManager::class.java) ?: return
        val size = dp(72)
        val view = OverlayBubble(this, object : OverlayBubble.Listener {
            override fun onOpen() {
                hideBubble()
                try {
                    startActivity(
                        Intent(this@LldroidAccessibilityService, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                } catch (_: Exception) {}
            }

            override fun onStop() {
                stopAgent()
            }

            override fun onDismiss() {
                // Скрываем только до следующего запуска; навсегда — выключателем в настройках.
                bubbleDismissedForRun = true
                hideBubble()
                Toast.makeText(
                    this@LldroidAccessibilityService,
                    AppText.t("Индикатор скрыт до следующего запуска."),
                    Toast.LENGTH_SHORT,
                ).show()
            }

            override fun onDragBy(dx: Float, dy: Float) = moveBubbleBy(dx, dy)

            override fun onDragEnd() = snapBubbleToEdge()
        })
        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = SettingsManager.bubbleX.takeIf { it >= 0 }
                ?.coerceIn(0, dm.widthPixels - size)
                ?: (dm.widthPixels - size - dp(8))
            y = SettingsManager.bubbleY.takeIf { it >= 0 }
                ?.coerceIn(dp(24), dm.heightPixels - size - dp(24))
                ?: (dm.heightPixels - size - dp(120))
        }
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            Log.w("LLDroid", "bubble add failed: ${e.message}")
            return
        }
        bubbleView = view
        bubbleParams = params
        bubbleWm = wm
        updateOverlayRect()
        setBubbleRunning(AgentSession.isRunning)
    }

    private fun moveBubbleBy(dx: Float, dy: Float) {
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        val wm = bubbleWm ?: return
        val dm = resources.displayMetrics
        val w = if (view.width > 0) view.width else dp(72)
        val h = if (view.height > 0) view.height else dp(72)
        bubbleAccX += dx
        bubbleAccY += dy
        val stepX = bubbleAccX.toInt()
        val stepY = bubbleAccY.toInt()
        if (stepX == 0 && stepY == 0) return
        bubbleAccX -= stepX
        bubbleAccY -= stepY
        params.x = (params.x + stepX).coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
        params.y = (params.y + stepY).coerceIn(
            dp(24),
            (dm.heightPixels - h - dp(24)).coerceAtLeast(dp(24)),
        )
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {}
        updateOverlayRect()
    }

    private fun snapBubbleToEdge() {
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        val wm = bubbleWm ?: return
        val dm = resources.displayMetrics
        val margin = dp(8)
        val targetX = if (params.x + view.width / 2 < dm.widthPixels / 2) {
            margin
        } else {
            (dm.widthPixels - view.width - margin).coerceAtLeast(margin)
        }
        val startX = params.x
        bubbleMoveAnimator?.cancel()
        bubbleMoveAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                params.x = it.animatedValue as Int
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Exception) {}
                updateOverlayRect()
            }
            start()
        }
        SettingsManager.bubbleX = targetX
        SettingsManager.bubbleY = params.y
    }

    /** Программное перемещение индикатора: x/y — центр в экранных пикселях. */
    fun moveBubbleTo(x: Int, y: Int, center: Boolean = true): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return moveBubbleOnMain(x, y, center)
        // updateViewLayout можно звать только из main thread (агент — worker).
        val latch = java.util.concurrent.CountDownLatch(1)
        var result = false
        mainHandler.post {
            result = moveBubbleOnMain(x, y, center)
            latch.countDown()
        }
        return try {
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS) && result
        } catch (_: InterruptedException) {
            false
        }
    }

    private fun moveBubbleOnMain(x: Int, y: Int, center: Boolean): Boolean {
        Log.d("LLDroid", "moveBubbleTo($x,$y,center=$center) view=${bubbleView != null}")
        if (!SettingsManager.bubbleEnabled || bubbleDismissedForRun) return false
        val dm = resources.displayMetrics
        val existing = bubbleView
        val w = if (existing != null && existing.width > 0) existing.width else dp(72)
        val h = if (existing != null && existing.height > 0) existing.height else dp(72)
        val nx = (if (center) x - w / 2 else x)
            .coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
        val ny = (if (center) y - h / 2 else y)
            .coerceIn(dp(24), (dm.heightPixels - h - dp(24)).coerceAtLeast(dp(24)))
        // Запоминаем даже при скрытом индикаторе: в своём чате он не рисуется,
        // но появится на этой позиции при переходе в другое приложение.
        SettingsManager.bubbleX = nx
        SettingsManager.bubbleY = ny
        if (existing == null) {
            if (ownAppForeground()) return true
            showBubble()
            return bubbleView != null
        }
        val params = bubbleParams ?: return false
        val wm = bubbleWm ?: return false
        bubbleMoveAnimator?.cancel()
        bubbleMoveAnimator = null
        params.x = nx
        params.y = ny
        try {
            wm.updateViewLayout(existing, params)
        } catch (e: Exception) {
            Log.w("LLDroid", "moveBubbleTo failed: ${e.message}")
            return false
        }
        bubbleAccX = 0f
        bubbleAccY = 0f
        updateOverlayRect()
        return true
    }

    /** Перемещение по углам: агенту проще, чем угадывать координаты. */
    fun moveBubbleToCorner(corner: String): Boolean {
        val dm = resources.displayMetrics
        val margin = dp(8)
        val top = dp(32)
        val bottom = dm.heightPixels - dp(72) - dp(32)
        val left = margin
        val right = dm.widthPixels - dp(72) - margin
        val (x, y) = when (corner.lowercase().replace('-', '_').replace(' ', '_')) {
            "top_left" -> left to top
            "top_right" -> right to top
            "bottom_left" -> left to bottom
            "bottom_right" -> right to bottom
            else -> return false
        }
        return moveBubbleTo(x, y, center = false)
    }

    fun bubbleBounds(): Rect? = overlayRect

    private fun updateOverlayRect() {
        val view = bubbleView
        val params = bubbleParams
        if (view == null || params == null) {
            overlayRect = null
            return
        }
        val w = if (view.width > 0) view.width else dp(72)
        val h = if (view.height > 0) view.height else dp(72)
        val pad = dp(6)
        overlayRect = Rect(
            params.x - pad,
            params.y - pad,
            params.x + w + pad,
            params.y + h + pad,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        val dm = resources.displayMetrics
        val w = if (view.width > 0) view.width else dp(72)
        val h = if (view.height > 0) view.height else dp(72)
        params.x = params.x.coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
        params.y = params.y.coerceIn(dp(24), (dm.heightPixels - h - dp(24)).coerceAtLeast(dp(24)))
        try {
            bubbleWm?.updateViewLayout(view, params)
        } catch (_: Exception) {}
        updateOverlayRect()
    }

    private fun setBubbleRunning(running: Boolean) {
        bubbleView?.running = running
        if (running) bubbleView?.completed = false
    }

    private fun setBubbleCompleted(completed: Boolean) {
        bubbleView?.completed = completed
    }

    private fun hideBubble() {
        bubbleMoveAnimator?.cancel()
        bubbleMoveAnimator = null
        val view = bubbleView ?: return
        val wm = bubbleWm
        bubbleView = null
        bubbleParams = null
        bubbleWm = null
        overlayRect = null
        try {
            wm?.removeView(view)
        } catch (_: Exception) {}
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                "lldroid_agent", "Agent", NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    /** Последние события окон/уведомлений (новые первыми). */
    fun recentUiEvents(
        limit: Int,
        packageName: String?,
        kind: String?,
        contains: String?,
    ): List<UiEvent> {
        val kinds = UiEventFilter.parseKinds(kind, null)
        val snapshot = synchronized(uiEventLock) { recentUiEvents.toList() }
        return snapshot.asReversed()
            .filter { UiEventFilter.matches(it, packageName, kinds, contains) }
            .take(limit.coerceIn(1, 30))
    }

    /** Ждёт событие доступности без опроса (окно/уведомление). */
    suspend fun awaitUiEvent(
        timeoutMs: Long,
        packageName: String?,
        kind: String?,
        kinds: List<String>?,
        contains: String?,
    ): UiEvent? {
        val kindSet = UiEventFilter.parseKinds(kind, kinds)
        val deferred = CompletableDeferred<UiEvent>()
        val waiter = UiEventWaiter(
            packageName = packageName?.trim()?.takeIf { it.isNotEmpty() },
            kinds = kindSet,
            contains = contains?.trim()?.takeIf { it.isNotEmpty() },
            deferred = deferred,
        )
        synchronized(uiEventLock) { uiEventWaiters.add(waiter) }
        return try {
            withTimeoutOrNull(timeoutMs.coerceIn(250L, 60_000L)) { deferred.await() }
        } finally {
            synchronized(uiEventLock) { uiEventWaiters.remove(waiter) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        when (ev.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> refreshBubbleForForeground()
        }
        val kind = UiEventFilter.kindOf(ev.eventType) ?: return
        val text = ev.text?.joinToString(" ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
            .take(500)
        val info = UiEvent(
            at = System.currentTimeMillis(),
            kind = kind,
            packageName = ev.packageName?.toString().orEmpty(),
            className = ev.className?.toString().orEmpty(),
            text = text,
        )
        synchronized(uiEventLock) {
            recentUiEvents.addLast(info)
            while (recentUiEvents.size > 30) recentUiEvents.removeFirst()
            if (uiEventWaiters.isNotEmpty()) {
                val it = uiEventWaiters.iterator()
                while (it.hasNext()) {
                    val waiter = it.next()
                    if (UiEventFilter.matches(
                            info,
                            waiter.packageName,
                            waiter.kinds,
                            waiter.contains,
                        )
                    ) {
                        waiter.deferred.complete(info)
                        it.remove()
                    }
                }
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        healthGuard.onAccessibilityLost("service_destroyed")
        agentJob?.cancel()
        serviceScope.cancel()
        TesseractVisionProvider.close()
        annotationOverlay?.destroy()
        annotationOverlay = null
        AgentSession.forceIdle(AppText.t("Сервис остановлен"))
        AgentSession.flush()
        hideBubble()
        instance = null
        super.onDestroy()
    }

    private fun dumpTree(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        sb.appendLine("<hierarchy rotation=\"$displayRotation\">")
        dumpNode(root, sb, 0, intArrayOf(0), 0)
        sb.appendLine("</hierarchy>")
        return sb.toString()
    }

    private val displayRotation: Int
        get() = try {
            val rotation = getSystemService(WindowManager::class.java).defaultDisplay.rotation
            when (rotation) {
                android.view.Surface.ROTATION_90 -> 90
                android.view.Surface.ROTATION_180 -> 180
                android.view.Surface.ROTATION_270 -> 270
                else -> 0
            }
        } catch (_: Throwable) {
            0
        }

    private fun dumpNode(
        node: AccessibilityNodeInfo,
        sb: StringBuilder,
        depth: Int,
        budget: IntArray,
        indexInParent: Int,
    ) {
        if (depth > 50 || budget[0] >= 400) return
        budget[0]++
        val indent = "  ".repeat(depth)
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (depth > 0 && inOverlay(bounds)) return

        sb.append("${indent}<node")
        sb.append(" index=\"$indexInParent\"")
        sb.append(" text=\"${node.text?.toString()?.replace("&", "&amp;")?.replace("<", "&lt;")?.replace(">", "&gt;")?.replace("\"", "&quot;") ?: ""}\"")
        sb.append(" resource-id=\"${node.viewIdResourceName ?: ""}\"")
        sb.append(" class=\"${node.className ?: ""}\"")
        sb.append(" package=\"${node.packageName ?: ""}\"")
        sb.append(" content-desc=\"${node.contentDescription?.toString()?.replace("&", "&amp;")?.replace("<", "&lt;")?.replace(">", "&gt;")?.replace("\"", "&quot;") ?: ""}\"")
        sb.append(" checkable=\"${node.isCheckable}\"")
        sb.append(" checked=\"${node.isChecked}\"")
        sb.append(" clickable=\"${node.isClickable}\"")
        sb.append(" enabled=\"${node.isEnabled}\"")
        sb.append(" focusable=\"${node.isFocusable}\"")
        sb.append(" focused=\"${node.isFocused}\"")
        sb.append(" scrollable=\"${node.isScrollable}\"")
        sb.append(" long-clickable=\"${node.isLongClickable}\"")
        sb.append(" password=\"${node.isPassword}\"")
        sb.append(" selected=\"${node.isSelected}\"")
        if (node.isEditable) sb.append(" editable=\"true\"")
        sb.append(" bounds=\"[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]\"")

        val childCount = node.childCount
        if (childCount == 0) {
            sb.appendLine("/>")
        } else {
            sb.appendLine(">")
            for (i in 0 until childCount) {
                val child = node.getChild(i) ?: continue
                dumpNode(child, sb, depth + 1, budget, i)
                child.recycle()
            }
            sb.appendLine("${indent}</node>")
        }
    }
}
