package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class LldroidAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are handled passively — UI tree is polled via getUiTree()
    }

    override fun onInterrupt() {}

    fun getUiTree(): String {
        val root = rootInActiveWindow ?: return ""
        val sb = StringBuilder()
        sb.appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        sb.appendLine("<hierarchy rotation=\"0\">")
        dumpNode(root, sb, 0)
        sb.appendLine("</hierarchy>")
        return sb.toString()
    }

    private fun dumpNode(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        val indent = "  ".repeat(depth)
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)

        sb.append("${indent}<node")
        sb.append(" index=\"0\"")
        sb.append(" text=\"${node.text?.toString()?.replace("\"", "\\\"") ?: ""}\"")
        sb.append(" resource-id=\"${node.viewIdResourceName ?: ""}\"")
        sb.append(" class=\"${node.className ?: ""}\"")
        sb.append(" package=\"${node.packageName ?: ""}\"")
        sb.append(" content-desc=\"${node.contentDescription?.toString()?.replace("\"", "\\\"") ?: ""}\"")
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
        sb.append(" bounds=\"[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]\"")

        val childCount = node.childCount
        if (childCount == 0) {
            sb.appendLine("/>")
        } else {
            sb.appendLine(">")
            for (i in 0 until childCount) {
                val child = node.getChild(i)
                if (child != null) {
                    dumpNode(child, sb, depth + 1)
                    child.recycle()
                }
            }
            sb.appendLine("${indent}</node>")
        }
    }
}
