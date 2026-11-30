package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

        private fun inOverlay(rect: Rect): Boolean {
            val o = overlayRect ?: return false
            return o.contains(rect)
        }

        fun getUiTree(): String {
            val srv = instance ?: return ""
            val root = srv.rootInActiveWindow
            var result: String
            if (root != null) {
                result = srv.dumpTree(root)
                root.recycle()
            } else {
                for (window in srv.windows) {
                    try {
                        val winRoot = window.root ?: continue
                        result = srv.dumpTree(winRoot)
                        winRoot.recycle()
                        return result
                    } catch (_: Exception) {}
                }
                return ""
            }
            return result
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
            return when (SettingsManager.visionMode) {
                VisionMode.TESSERACT -> ocrSummary()
                    ?: a11ySummary(AppText.t("(OCR недоступен — A11Y фолбек)"))
                VisionMode.SHIZUKU -> a11ySummary(AppText.t("(Shizuku не реализован — A11Y фолбек)"))
                VisionMode.VISION_LLM -> a11ySummary(
                    AppText.t("(VisionLLM не реализован — A11Y фолбек)"),
                )
                VisionMode.A11Y -> a11ySummary(null)
            }
        }

        private fun ocrSummary(): String? {
            val srv = instance ?: return null
            TesseractVisionProvider.init(srv.applicationContext)
            if (!TesseractVisionProvider.isReady) return null
            var bmp: Bitmap? = null
            val latch = CountDownLatch(1)
            srv.takeScreenshotBitmap { b -> bmp = b; latch.countDown() }
            latch.await(4, TimeUnit.SECONDS)
            val bitmap = bmp
            if (bitmap == null) {
                Log.w("LLDroid", "ocrSummary: no bitmap from system screenshot")
                return null
            }
            return try {
                TesseractVisionProvider.getUiSummary(bitmap, srv.cacheDir)
            } finally {
                bitmap.recycle()
            }
        }

        private fun a11ySummary(note: String?): String {
            val srv = instance ?: return "(no service)"
            val sb = StringBuilder()
            if (note != null) sb.appendLine(note)
            val root = srv.rootInActiveWindow
            if (root != null) {
                val result = buildSummary(root)
                root.recycle()
                sb.append(result)
                return sb.toString()
            }
            for (window in srv.windows) {
                try {
                    val wr = window.root ?: continue
                    val result = buildSummary(wr)
                    wr.recycle()
                    sb.append(result)
                    return sb.toString()
                } catch (_: Exception) {}
            }
            sb.appendLine("(no window)")
            return sb.toString()
        }

        private fun buildSummary(root: AccessibilityNodeInfo): String {
            val sb = StringBuilder()
            val pkg = root.packageName?.toString() ?: ""
            sb.appendLine("App: $pkg | children: ${root.childCount}")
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

        private fun collectLabeled(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray, depth: Int, lenient: Boolean,
        ) {
            if (idx[0] >= 35 || depth > 50) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (inOverlay(rect)) return
            val text = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            val rid = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            val strict = node.isClickable || node.isEditable || text.isNotEmpty() || desc.isNotEmpty()
            val extra = lenient && (node.isScrollable || rid.isNotEmpty())
            if (strict || extra) {
                val cx = (rect.left + rect.right) / 2
                val cy = (rect.top + rect.bottom) / 2
                val type = when {
                    node.isEditable -> "EDIT"
                    node.isClickable -> "BTN"
                    desc.isNotEmpty() -> "DESC"
                    text.isNotEmpty() -> "TXT"
                    node.isScrollable -> "SCROLL"
                    else -> "RID"
                }
                val label = text.ifBlank { desc.ifBlank { rid } }
                val r = if (rid.isNotEmpty()) " #$rid" else ""
                sb.appendLine("[${idx[0]}] $type \"${label.take(45)}\"$r @ ($cx,$cy)")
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
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var bubbleSpinner: ProgressBar? = null
    private var bubbleHideTask: Runnable? = null
    private var bubbleHintShown = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        SettingsManager.init(applicationContext)
        AgentSession.init(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopAgent()
        return START_NOT_STICKY
    }

    fun runAgent(task: String, history: List<AgentCore.ChatTurn> = emptyList()) {
        AgentSession.init(this)
        mainHandler.post {
            // Отмена и проверка — внутри Main-поста, иначе два быстрых вызова
            // могут запустить два агента одновременно.
            agentJob?.cancel()
            AgentSession.addUserMessage(task)
            val agentId = AgentSession.startRun(task)
            showBubble()
            agentJob = serviceScope.launch {
                try {
                    startForegroundNotification(
                        AppText.f("Выполняется: {0}", task.take(60)),
                    )
                } catch (e: Exception) {
                    Log.w("LLDroid", "startForeground failed: ${e.message}")
                }
                try {
                    val result = AgentCore.execute(task, history) { event ->
                        launch(Dispatchers.Main) { applyEvent(agentId, event) }
                    }
                    launch(Dispatchers.Main) { finishOk(agentId, result) }
                } catch (e: Exception) {
                    launch(Dispatchers.Main) {
                        finishOk(agentId, AppText.f("Ошибка: {0}", e.message ?: "?"))
                    }
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
            }
        }
    }

    private fun applyEvent(agentId: Long, event: AgentCore.AgentEvent) {
        when (event) {
            is AgentCore.AgentEvent.Thinking ->
                AgentSession.appendThinking(agentId, event.text.take(300))
            is AgentCore.AgentEvent.ToolCall ->
                AgentSession.appendCard(agentId, ToolCard(event.title, event.detail, event.ok))
            is AgentCore.AgentEvent.Note ->
                AgentSession.appendThinking(agentId, event.text)
            is AgentCore.AgentEvent.Reply ->
                AgentSession.setReply(agentId, event.text)
            AgentCore.AgentEvent.Verifying -> { /* тихий шаг, без мусора в ленте */ }
        }
    }

    private fun finishOk(agentId: Long, result: String) {
        AgentSession.finishRun(agentId, result)
        setBubbleRunning(false)
        Toast.makeText(this, AppText.t("Готово"), Toast.LENGTH_SHORT).show()
        vibrateShort()
        scheduleBubbleHide(8000L)
    }

    fun stopAgent() {
        val wasRunning = AgentSession.isRunning
        agentJob?.cancel()
        AgentSession.markStopped(AppText.t("Остановлено пользователем"))
        if (wasRunning) {
            Toast.makeText(this, AppText.t("Агент остановлен"), Toast.LENGTH_SHORT).show()
        }
        setBubbleRunning(false)
        scheduleBubbleHide(4000L)
        stopForeground(STOP_FOREGROUND_REMOVE)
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

    private fun showBubble() {
        bubbleHideTask?.let { mainHandler.removeCallbacks(it); bubbleHideTask = null }
        if (bubbleView != null) {
            setBubbleRunning(true)
            return
        }
        val wm = getSystemService(WindowManager::class.java) ?: return
        val size = dp(56)
        val frame = FrameLayout(this)
        val bg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(0xCC111418.toInt())
            setStroke(dp(2), 0xFF5B8CFF.toInt())
        }
        frame.background = bg
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val logoSize = dp(40)
        frame.addView(logo, FrameLayout.LayoutParams(logoSize, logoSize, Gravity.CENTER))
        val spinner = ProgressBar(this).apply { isIndeterminate = true }
        frame.addView(spinner, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        bubbleSpinner = spinner
        val margin = dp(16)
        val bottom = dp(96)
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = margin
            y = bottom
        }
        try {
            wm.addView(frame, params)
        } catch (e: Exception) {
            Log.w("LLDroid", "bubble add failed: ${e.message}")
            return
        }
        bubbleView = frame
        val dm = resources.displayMetrics
        val pad = dp(12)
        overlayRect = Rect(
            dm.widthPixels - margin - size - pad,
            dm.heightPixels - bottom - size - pad,
            dm.widthPixels - margin + pad,
            dm.heightPixels - bottom + pad,
        )
        frame.setOnClickListener {
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {}
            hideBubble()
        }
        frame.setOnLongClickListener {
            stopAgent()
            true
        }
        if (!bubbleHintShown) {
            bubbleHintShown = true
            Toast.makeText(
                this,
                AppText.t("Тап — чат, долгое нажатие — стоп"),
                Toast.LENGTH_LONG,
            ).show()
        }
        setBubbleRunning(true)
    }

    private fun setBubbleRunning(running: Boolean) {
        bubbleSpinner?.visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun scheduleBubbleHide(delayMs: Long) {
        bubbleHideTask?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable { hideBubble() }
        bubbleHideTask = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun hideBubble() {
        bubbleHideTask?.let { mainHandler.removeCallbacks(it); bubbleHideTask = null }
        val view = bubbleView ?: return
        bubbleView = null
        bubbleSpinner = null
        overlayRect = null
        try {
            getSystemService(WindowManager::class.java)?.removeView(view)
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        agentJob?.cancel()
        serviceScope.cancel()
        TesseractVisionProvider.close()
        AgentSession.forceIdle(AppText.t("Сервис остановлен"))
        AgentSession.flush()
        hideBubble()
        instance = null
        super.onDestroy()
    }

    private fun dumpTree(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        sb.appendLine("<hierarchy rotation=\"0\">")
        dumpNode(root, sb, 0, intArrayOf(0))
        sb.appendLine("</hierarchy>")
        return sb.toString()
    }

    private fun dumpNode(
        node: AccessibilityNodeInfo,
        sb: StringBuilder,
        depth: Int,
        budget: IntArray,
    ) {
        if (depth > 50 || budget[0] >= 400) return
        budget[0]++
        val indent = "  ".repeat(depth)
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (depth > 0 && inOverlay(bounds)) return

        sb.append("${indent}<node")
        sb.append(" index=\"0\"")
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
                dumpNode(child, sb, depth + 1, budget)
                child.recycle()
            }
            sb.appendLine("${indent}</node>")
        }
    }
}
