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
            val result: String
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
