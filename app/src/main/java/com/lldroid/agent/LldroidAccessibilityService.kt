package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class LldroidAccessibilityService : AccessibilityService() {

    companion object {
        var instance: LldroidAccessibilityService? = null
            private set

    fun getUiTree(): String {
        val srv = instance ?: return ""
        val root = srv.rootInActiveWindow
        if (root != null) {
            try {
                val rootPkg = root.packageName?.toString() ?: ""
                if (rootPkg != srv.packageName) {
                    val result = dumpTree(root, srv)
                    root.recycle()
                    return result
                }
            } catch (_: Exception) {}
            root.recycle()
        }
        for (window in srv.windows) {
            try {
                val winRoot = window.root ?: continue
                val winPkg = winRoot.packageName?.toString() ?: ""
                if (winPkg != srv.packageName) {
                    val result = dumpTree(winRoot, srv)
                    winRoot.recycle()
                    return result
                }
                winRoot.recycle()
            } catch (_: Exception) {}
        }
        return dumpTree(srv.rootInActiveWindow, srv)
    }

    private fun dumpTree(root: AccessibilityNodeInfo?, srv: LldroidAccessibilityService): String {
        if (root == null) return ""
        val sb = StringBuilder()
        sb.appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        sb.appendLine("<hierarchy rotation=\"0\">")
        srv.dumpNode(root, sb, 0)
        sb.appendLine("</hierarchy>")
        return sb.toString()
    }

        fun isReady(): Boolean = instance?.rootInActiveWindow != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun dumpNode(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        val indent = "  ".repeat(depth)
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        sb.append("${indent}<node")
        sb.appendAttr("index", "0")
        sb.appendAttr("text", node.text?.toString()?.replace("\"", "\\\"") ?: "")
        sb.appendAttr("resource-id", node.viewIdResourceName ?: "")
        sb.appendAttr("class", node.className?.toString() ?: "")
        sb.appendAttr("package", node.packageName?.toString() ?: "")
        sb.appendAttr("content-desc", node.contentDescription?.toString()?.replace("\"", "\\\"") ?: "")
        sb.appendAttrBool("checkable", node.isCheckable)
        sb.appendAttrBool("checked", node.isChecked)
        sb.appendAttrBool("clickable", node.isClickable)
        sb.appendAttrBool("enabled", node.isEnabled)
        sb.appendAttrBool("focusable", node.isFocusable)
        sb.appendAttrBool("focused", node.isFocused)
        sb.appendAttrBool("scrollable", node.isScrollable)
        sb.appendAttrBool("long-clickable", node.isLongClickable)
        sb.appendAttrBool("password", node.isPassword)
        sb.appendAttrBool("selected", node.isSelected)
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

    private fun StringBuilder.appendAttr(name: String, value: String) {
        append(" $name=\"${value}\"")
    }

    private fun StringBuilder.appendAttrBool(name: String, value: Boolean) {
        append(" $name=\"$value\"")
    }
}
