package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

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
            try { java.io.File("/sdcard/lldroid_a11y.xml").writeText(result) } catch (_: Exception) {}
            return result
        }

        fun isReady(): Boolean = instance?.rootInActiveWindow != null

        fun isUiTreeDegraded(): Boolean {
            val srv = instance ?: return true
            val root = srv.rootInActiveWindow ?: return true
            val probe = intArrayOf(0)
            try {
                checkProps(root, probe, 0)
            } finally {
                root.recycle()
            }
            return probe[0] == 0
        }

        private fun checkProps(
            node: AccessibilityNodeInfo, probe: IntArray, depth: Int,
        ) {
            if (probe[0] != 0 || depth > 20) return
            val text = node.text?.toString()
            val desc = node.contentDescription?.toString()
            if (!text.isNullOrEmpty() || !desc.isNullOrEmpty() || node.isClickable || node.isEditable) {
                probe[0] = 1
                return
            }
            for (i in 0 until node.childCount) {
                if (probe[0] != 0) return
                val child = node.getChild(i) ?: continue
                checkProps(child, probe, depth + 1)
                child.recycle()
            }
        }

        fun getUiSummary(): String {
            val srv = instance ?: return "(no service)"
            val root = srv.rootInActiveWindow
            if (root != null) {
                val result = buildSummary(root)
                root.recycle()
                return result
            }
            for (window in srv.windows) {
                try {
                    val wr = window.root ?: continue
                    val result = buildSummary(wr)
                    wr.recycle()
                    return result
                } catch (_: Exception) {}
            }
            return "(no window)"
        }

        private fun buildSummary(root: AccessibilityNodeInfo): String {
            val sb = StringBuilder()
            val pkg = root.packageName?.toString() ?: ""
            val cc = root.childCount
            sb.appendLine("App: $pkg | rootChildren: $cc")
            val idx = intArrayOf(0)
            recurseNodes(root, sb, idx)
            if (idx[0] == 0) {
                for (i in 0 until cc) {
                    val child = root.getChild(i) ?: continue
                    recurseDeep(child, sb, idx, 0)
                    child.recycle()
                    if (idx[0] > 0) break
                }
            }
            if (idx[0] == 0) {
                sb.appendLine("(!) UI tree degraded — text/desc/clickable not available.")
                sb.appendLine("    Use visual heuristics or screenshot. Coordinates still work.")
                val coordIdx = intArrayOf(0)
                for (i in 0 until cc) {
                    val child = root.getChild(i) ?: continue
                    dumpCoords(child, sb, coordIdx, 0)
                    child.recycle()
                    if (coordIdx[0] >= 25) break
                }
            }
            return sb.toString()
        }

        private fun dumpCoords(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray, depth: Int,
        ) {
            if (idx[0] >= 25 || depth > 40) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val w = rect.right - rect.left
            val h = rect.bottom - rect.top
            if (w > 0 && h > 0 && w < 2000 && h < 2000) {
                val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
                sb.appendLine("[${idx[0]}] $cls (${rect.left},${rect.top})-(${rect.right},${rect.bottom}) " +
                        "center=(${(rect.left+rect.right)/2},${(rect.top+rect.bottom)/2}) size=${w}x$h")
                idx[0]++
            }
            for (i in 0 until node.childCount) {
                if (idx[0] >= 25) return
                val child = node.getChild(i) ?: continue
                dumpCoords(child, sb, idx, depth + 1)
                child.recycle()
            }
        }

        private fun recurseNodes(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray,
        ) {
            if (idx[0] >= 35) return
            val text = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            val rid = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            if (node.isClickable || node.isEditable || text.isNotEmpty() || desc.isNotEmpty()) {
                val rect = android.graphics.Rect()
                node.getBoundsInScreen(rect)
                val cx = (rect.left + rect.right) / 2
                val cy = (rect.top + rect.bottom) / 2
                val type = when {
                    node.isEditable -> "EDIT"
                    node.isClickable -> "BTN"
                    desc.isNotEmpty() -> "DESC"
                    else -> "TXT"
                }
                val label = text.ifBlank { desc }
                val r = if (rid.isNotEmpty()) " #$rid" else ""
                sb.appendLine("[${idx[0]}] $type \"${label.take(45)}\"$r @ ($cx,$cy)")
                idx[0]++
            }
        }

        private fun recurseDeep(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray, depth: Int,
        ) {
            recurseNodes(node, sb, idx)
            if (idx[0] >= 35 || depth > 50) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: break
                recurseDeep(child, sb, idx, depth + 1)
                child.recycle()
                if (idx[0] >= 35) return
            }
        }

        private fun collectNodes(
            node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray,
        ) {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            val cx = (rect.left + rect.right) / 2
            val cy = (rect.top + rect.bottom) / 2
            val text = node.text?.toString() ?: ""
            val desc = node.contentDescription?.toString() ?: ""
            val rid = node.viewIdResourceName?.substringAfterLast('/') ?: ""

            if (node.isClickable || node.isEditable || text.isNotEmpty() || desc.isNotEmpty()) {
                val type = when {
                    node.isEditable -> "EDIT"
                    node.isClickable -> "BTN"
                    desc.isNotEmpty() -> "DESC"
                    else -> "TXT"
                }
                val label = text.ifBlank { desc }
                val rt = if (rid.isNotEmpty()) " #$rid" else ""
                sb.appendLine("[${idx[0]}] $type \"${label.take(45)}\"$rt @ ($cx,$cy)")
                idx[0]++
            }
            if (idx[0] >= 35) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: break
                collectNodes(child, sb, idx)
                child.recycle()
                if (idx[0] >= 35) return
            }
        }
    }

    fun takeScreenshot(callback: (Boolean) -> Unit) {
        try {
            val p = Runtime.getRuntime().exec("screencap -p /sdcard/lldroid_ss.png")
            p.waitFor()
            callback(p.exitValue() == 0)
        } catch (_: Exception) {
            callback(false)
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var agentJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        createNotificationChannel()
    }

    fun runAgent(task: String, onStep: (String) -> Unit, onResult: (String) -> Unit) {
        agentJob?.cancel()
        agentJob = serviceScope.launch {
            startForegroundNotification("Running: $task")
            try {
                val result = AgentCore.execute(task) { step ->
                    launch(Dispatchers.Main) { onStep(step) }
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
        instance = null
        super.onDestroy()
    }

    private fun summarizeNode(
        node: AccessibilityNodeInfo, sb: StringBuilder, idx: IntArray,
    ) {
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        val cx = (rect.left + rect.right) / 2
        val cy = (rect.top + rect.bottom) / 2
        val text = node.text?.toString() ?: ""
        val desc = node.contentDescription?.toString() ?: ""
        val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
        val rid = node.viewIdResourceName?.substringAfterLast('/') ?: ""

        val type = when {
            node.isEditable -> "EDIT"
            node.isClickable -> "BTN"
            text.isNotEmpty() -> "TXT"
            desc.isNotEmpty() -> "DESC"
            node.isScrollable -> "SCROLL"
            else -> ""
        }
        val label = text.ifBlank { desc.ifBlank { "" } }
        if (label.isNotEmpty() || node.isClickable || node.isEditable || node.isScrollable) {
            val n = idx[0]
            idx[0]++
            val r = if (rid.isNotEmpty()) " #$rid" else ""
            val t = if (type.isNotEmpty()) type else cls.take(4).uppercase()
            sb.appendLine("[$n] $t \"${label.take(40)}\"$r @ ($cx,$cy)")
        }
        if (idx[0] >= 35) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            summarizeNode(child, sb, idx)
            child.recycle()
            if (idx[0] >= 35) return
        }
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
