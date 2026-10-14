package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LldroidAccessibilityService : AccessibilityService() {

    companion object {
        var instance: LldroidAccessibilityService? = null
            private set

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

        fun isReady(): Boolean = instance?.rootInActiveWindow != null

    fun getUiSummary(): String {
            return when (SettingsManager.visionMode) {
                VisionMode.TESSERACT -> ocrSummary() ?: a11ySummary("(OCR недоступен — A11Y фолбек)")
                VisionMode.SHIZUKU -> a11ySummary("(Shizuku не реализован — A11Y фолбек)")
                VisionMode.VISION_LLM -> a11ySummary("(VisionLLM не реализован — A11Y фолбек)")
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
            val text = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            val rid = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            val strict = node.isClickable || node.isEditable || text.isNotEmpty() || desc.isNotEmpty()
            val extra = lenient && (node.isScrollable || rid.isNotEmpty())
            if (strict || extra) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        SettingsManager.init(applicationContext)
        createNotificationChannel()
    }

    fun runAgent(
        task: String, history: List<AgentCore.ChatTurn> = emptyList(),
        onEvent: (AgentCore.AgentEvent) -> Unit, onResult: (String) -> Unit,
    ) {
        agentJob?.cancel()
        agentJob = serviceScope.launch {
            startForegroundNotification("Running: $task")
            try {
                val result = AgentCore.execute(task, history) { event ->
                    launch(Dispatchers.Main) { onEvent(event) }
                }
                launch(Dispatchers.Main) { onResult(result) }
            } catch (e: Exception) {
                launch(Dispatchers.Main) {
                    onResult("Error: ${e.message}")
                }
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
    }

    fun stopAgent() {
        agentJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun startForegroundNotification(text: String) {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, "lldroid_agent")
            .setContentTitle("LLDroid Agent")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        startForeground(1, n)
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
        instance = null
        super.onDestroy()
    }

    private fun dumpTree(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        sb.appendLine("<hierarchy rotation=\"0\">")
        dumpNode(root, sb, 0)
        sb.appendLine("</hierarchy>")
        return sb.toString()
    }

    private fun dumpNode(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        val indent = "  ".repeat(depth)
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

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
                dumpNode(child, sb, depth + 1)
                child.recycle()
            }
            sb.appendLine("${indent}</node>")
        }
    }
}
