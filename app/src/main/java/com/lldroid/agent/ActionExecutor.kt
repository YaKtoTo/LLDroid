package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

object ActionExecutor {
    private val a11y: LldroidAccessibilityService?
        get() = LldroidAccessibilityService.instance

    fun tap(x: Int, y: Int, callback: (Boolean) -> Unit) {
        val srv = a11y
        if (srv == null) { callback(false); return }

        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 1)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        val dispatched = srv.dispatchGesture(gesture, null, null)
        if (!dispatched) {
            tryClickNode(srv, x, y, callback)
        } else {
            callback(true)
        }
    }

    private fun tryClickNode(
        srv: LldroidAccessibilityService, x: Int, y: Int, callback: (Boolean) -> Unit,
    ) {
        val root = srv.rootInActiveWindow
        if (root == null) { callback(false); return }
        val nodes = root.findAccessibilityNodeInfosByText("")
        for (node in nodes) {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            if (rect.contains(x, y) && node.isClickable) {
                val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                node.recycle()
                root.recycle()
                callback(ok)
                return
            }
            node.recycle()
        }
        root.recycle()
        callback(false)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        srv.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(desc: GestureDescription?) { callback(true) }
            override fun onCancelled(desc: GestureDescription?) { callback(false) }
        }, null)
    }

    fun inputText(text: String, callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        val root = srv.rootInActiveWindow ?: run { callback(false); return }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) {
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
                )
            }
            val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            focused.recycle()
            root.recycle()
            if (ok) { callback(true); return }
        }
        val nodes = root.findAccessibilityNodeInfosByText("")
        for (node in nodes) {
            if (node.isEditable && node.isFocused) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
                    )
                }
                val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                node.recycle()
                root.recycle()
                if (ok) { callback(true); return }
            }
            node.recycle()
        }
        root.recycle()
        try {
            val escaped = text.replace("\"", "\\\"")
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", "input text \"$escaped\""))
            proc.waitFor()
            callback(proc.exitValue() == 0)
        } catch (_: Exception) {
            callback(false)
        }
    }

    fun pressHome(callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
    }

    fun pressBack(callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    fun pressRecents(callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS))
    }

    fun launchApp(context: Context, packageName: String, callback: (Boolean) -> Unit) {
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                callback(true)
                return
            }
        } catch (_: Exception) {}
        try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("monkey", "-p", packageName, "-c",
                        "android.intent.category.LAUNCHER", "1")
            )
            proc.waitFor()
            if (proc.exitValue() == 0) { callback(true); return }
        } catch (_: Exception) {}
        try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("am", "start", "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER",
                        "-n", "$packageName/.MainActivity")
            )
            proc.waitFor()
            if (proc.exitValue() == 0) { callback(true); return }
        } catch (_: Exception) {}
        try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("am", "start", "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER",
                        "-p", packageName)
            )
            proc.waitFor()
            if (proc.exitValue() == 0) { callback(true); return }
        } catch (_: Exception) {}
        try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("am", "start", "-a", "android.intent.action.MAIN",
                        packageName)
            )
            proc.waitFor()
            if (proc.exitValue() == 0) { callback(true); return }
        } catch (_: Exception) {}
        callback(false)
    }

    fun screenshot(callback: (String) -> Unit) {
        try {
            val process = Runtime.getRuntime().exec("screencap -p /sdcard/lldroid_ss.png")
            process.waitFor()
            callback(if (process.exitValue() == 0) "OK" else "FAIL")
        } catch (e: Exception) {
            callback("FAIL: ${e.message}")
        }
    }
}
