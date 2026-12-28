package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.lldroid.agent.debian.DebianAbi
import com.lldroid.agent.debian.DebianManager
import com.lldroid.agent.debian.DebianPaths
import com.lldroid.agent.debian.DebianRuntime
import com.lldroid.agent.debian.ProotCommand
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object ActionExecutor {
    private val a11y: LldroidAccessibilityService?
        get() = LldroidAccessibilityService.instance

    fun annotate(params: org.json.JSONObject): org.json.JSONObject {
        val srv = a11y ?: return ToolProtocol.errorJson(
            "SERVICE_UNAVAILABLE",
            "annotate: accessibility service is unavailable.",
            "Check accessibility via check_permission; enable it or ask the user.",
            retryable = true,
        )
        return when (val result = srv.annotate(params)) {
            is ScreenAnnotationOverlay.ApplyResult.Applied -> org.json.JSONObject()
                .put("ok", true)
                .put("added", result.added)
                .put("visible", result.visible)
            is ScreenAnnotationOverlay.ApplyResult.Cleared -> org.json.JSONObject()
                .put("ok", true)
                .put("removed", result.removed)
            is ScreenAnnotationOverlay.ApplyResult.Error -> ToolProtocol.errorJson(
                "INVALID_PARAMS",
                result.reason,
                "Use action circle/highlight/text/clear with screen-pixel coordinates, or normalized=true.",
            )
        }
    }

    private fun clampX(srv: LldroidAccessibilityService, x: Int): Int {
        val w = srv.resources.displayMetrics.widthPixels
        return x.coerceIn(0, (w - 1).coerceAtLeast(0))
    }

    private fun clampY(srv: LldroidAccessibilityService, y: Int): Int {
        val h = srv.resources.displayMetrics.heightPixels
        return y.coerceIn(0, (h - 1).coerceAtLeast(0))
    }

    fun tap(x: Int, y: Int, callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.tap(x, y) { ok ->
                if (ok) callback(true) else tapAccessibility(a11y, x, y, callback)
            }
            return
        }
        tapAccessibility(a11y, x, y, callback)
    }

    private fun tapAccessibility(
        srv: LldroidAccessibilityService?,
        x: Int,
        y: Int,
        callback: (Boolean) -> Unit,
    ) {
        if (srv == null) { callback(false); return }
        val cx = clampX(srv, x)
        val cy = clampY(srv, y)
        try {
            val path = Path().apply { moveTo(cx.toFloat(), cy.toFloat()) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 1)
            val gesture = GestureDescription.Builder()
                .addStroke(stroke)
                .build()
            val dispatched = srv.dispatchGesture(gesture, null, null)
            if (!dispatched) {
                tryClickNode(srv, cx, cy, callback)
            } else {
                callback(true)
            }
        } catch (e: Exception) {
            LldroidAccessibilityService.healthGuard.recordException(e)
            Log.w("LLDroid", "tap($cx,$cy) failed: ${e.message}")
            callback(false)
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

    fun longPress(x: Int, y: Int, durationMs: Long, callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.longPress(x, y, durationMs) { ok ->
                if (ok) callback(true) else longPressAccessibility(a11y, x, y, durationMs, callback)
            }
            return
        }
        longPressAccessibility(a11y, x, y, durationMs, callback)
    }

    private fun longPressAccessibility(
        srv: LldroidAccessibilityService?,
        x: Int,
        y: Int,
        durationMs: Long,
        callback: (Boolean) -> Unit,
    ) {
        if (srv == null) { callback(false); return }
        val cx = clampX(srv, x)
        val cy = clampY(srv, y)
        try {
            val path = Path().apply { moveTo(cx.toFloat(), cy.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        path,
                        0,
                        durationMs.coerceIn(300L, 5000L),
                    ),
                )
                .build()
            val dispatched = srv.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(desc: GestureDescription?) { callback(true) }
                override fun onCancelled(desc: GestureDescription?) { callback(false) }
            }, null)
            if (!dispatched) callback(false)
        } catch (e: Exception) {
            LldroidAccessibilityService.healthGuard.recordException(e)
            Log.w("LLDroid", "longPress($cx,$cy) failed: ${e.message}")
            callback(false)
        }
    }

    fun drag(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        callback: (Boolean) -> Unit,
    ) = swipe(x1, y1, x2, y2, durationMs.coerceIn(400L, 5000L), callback)

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.swipe(x1, y1, x2, y2, durationMs) { ok ->
                if (ok) callback(true) else swipeAccessibility(a11y, x1, y1, x2, y2, durationMs, callback)
            }
            return
        }
        swipeAccessibility(a11y, x1, y1, x2, y2, durationMs, callback)
    }

    private fun swipeAccessibility(
        srv: LldroidAccessibilityService?,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        callback: (Boolean) -> Unit,
    ) {
        if (srv == null) { callback(false); return }
        val ax = clampX(srv, x1)
        val ay = clampY(srv, y1)
        val bx = clampX(srv, x2)
        val by = clampY(srv, y2)
        try {
            val path = Path().apply {
                moveTo(ax.toFloat(), ay.toFloat())
                lineTo(bx.toFloat(), by.toFloat())
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val dispatched = srv.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(desc: GestureDescription?) { callback(true) }
                override fun onCancelled(desc: GestureDescription?) { callback(false) }
            }, null)
            if (!dispatched) callback(false)
        } catch (e: Exception) {
            LldroidAccessibilityService.healthGuard.recordException(e)
            Log.w("LLDroid", "swipe($ax,$ay->$bx,$by) failed: ${e.message}")
            callback(false)
        }
    }

    fun tapNode(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        callback: (Boolean) -> Unit,
    ) {
        val srv = a11y ?: run { callback(false); return }
        try {
            callback(srv.clickUiElement(nodeIndex, label, rid))
        } catch (e: Exception) {
            Log.w("LLDroid", "tapNode failed: ${e.message}")
            callback(false)
        }
    }

    fun setTextNode(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        value: String,
        callback: (Boolean) -> Unit,
    ) {
        val srv = a11y ?: run { callback(false); return }
        try {
            callback(srv.setUiElementText(nodeIndex, label, rid, value))
        } catch (e: Exception) {
            Log.w("LLDroid", "setTextNode failed: ${e.message}")
            callback(false)
        }
    }

    fun scrollNode(
        nodeIndex: Int?,
        label: String?,
        rid: String?,
        forward: Boolean,
        callback: (Boolean) -> Unit,
    ) {
        val srv = a11y ?: run { callback(false); return }
        try {
            callback(srv.scrollUiElement(nodeIndex, label, rid, forward))
        } catch (e: Exception) {
            Log.w("LLDroid", "scrollNode failed: ${e.message}")
            callback(false)
        }
    }

    fun pressEnter(callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        // Сначала просим сам IME нажать свою Enter-кнопку через accessibility.
        // Это работает и когда софт-клавиатура не видна в дереве окон.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val root = srv.rootInActiveWindow
            if (root != null) {
                val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focus != null) {
                    Log.d(
                        "LLDroid",
                        "pressEnter: IME_ENTER on ${focus.className} editable=${focus.isEditable}",
                    )
                    val ok = focus.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id,
                    )
                    focus.recycle()
                    root.recycle()
                    if (ok) {
                        callback(true)
                        return
                    }
                } else {
                    root.recycle()
                }
            }
        }
        // Ищем клавишу Enter/Done/Go на IME-клавиатуре или в extra-keys Termux.
        val labels = setOf("enter", "done", "go", "search", "ввод", "готово", "далее", "→", "↵")
        try {
            for (window in srv.windows) {
                val wr = window.root ?: continue
                try {
                    val node = findClickableByLabel(wr, labels, 0)
                    if (node != null) {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        node.recycle()
                        if (ok) {
                            callback(true)
                            return
                        }
                        if (rect.width() > 0 && rect.height() > 0) {
                            tap(rect.centerX(), rect.centerY(), callback)
                            return
                        }
                    }
                } finally {
                    wr.recycle()
                }
            }
            // Последний шанс: правый нижний угол IME-окна — там Enter/Done.
            for (window in srv.windows) {
                if (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    continue
                }
                val rect = Rect()
                window.getBoundsInScreen(rect)
                val density = srv.resources.displayMetrics.density
                val x = rect.right - (40 * density).toInt()
                val y = rect.bottom - (40 * density).toInt()
                if (rect.width() > 0 && rect.height() > 0) {
                    tap(x, y, callback)
                    return
                }
            }
        } catch (_: Exception) {
        }
        callback(false)
    }

    private fun findClickableByLabel(
        node: AccessibilityNodeInfo,
        labels: Set<String>,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (depth > 20) return null
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        if (text in labels || desc in labels) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findClickableByLabel(child, labels, depth + 1)
            if (found != null) {
                if (found !== child) child.recycle()
                return found
            }
            child.recycle()
        }
        return null
    }

    fun pasteText(text: String, callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        try {
            val cm = srv.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("LLDroid", text))
        } catch (e: Exception) {
            Log.w("LLDroid", "paste clipboard failed: ${e.message}")
        }
        val dm = srv.resources.displayMetrics
        var cx = dm.widthPixels / 2
        var cy = dm.heightPixels / 2
        var pasted = false
        val root = srv.rootInActiveWindow
        if (root != null) {
            try {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    val rect = Rect()
                    focused.getBoundsInScreen(rect)
                    if (rect.width() > 0 && rect.height() > 0) {
                        cx = rect.centerX()
                        cy = rect.centerY()
                    }
                    pasted = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    focused.recycle()
                }
                if (!pasted) {
                    val nodes = root.findAccessibilityNodeInfosByText("")
                    for (node in nodes) {
                        val rect = Rect()
                        node.getBoundsInScreen(rect)
                        val ok = (node.isEditable || node.isFocused) &&
                            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        if (ok) {
                            if (rect.width() > 0 && rect.height() > 0) {
                                cx = rect.centerX()
                                cy = rect.centerY()
                            }
                            node.recycle()
                            pasted = true
                            break
                        }
                        node.recycle()
                    }
                }
            } catch (e: Exception) {
                Log.w("LLDroid", "paste direct failed: ${e.message}")
            } finally {
                try { root.recycle() } catch (_: Exception) {}
            }
        }
        if (pasted) {
            callback(true)
            return
        }
        // Termux/TerminalView: direct ACTION_PASTE часто отвергается.
        // Долгий тап по терминалу -> пункт Paste/Вставить в контекстном меню.
        longPress(cx, cy, 700) { gestureOk ->
            if (!gestureOk) {
                callback(false)
                return@longPress
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val ok = srv.clickUiElement(null, "Paste", null) ||
                    srv.clickUiElement(null, "Вставить", null) ||
                    srv.clickUiElement(null, "PASTE", null)
                callback(ok)
            }, 500L)
        }
    }

    fun inputText(text: String, callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        val root = srv.rootInActiveWindow ?: run { callback(false); return }
        try {
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
                )
            }
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null) {
                val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                focused.recycle()
                if (ok) { callback(true); return }
            }
            // root ещё жив — fallback по всем editable-узлам.
            val nodes = root.findAccessibilityNodeInfosByText("")
            for (node in nodes) {
                if (node.isEditable && node.isFocused) {
                    val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    node.recycle()
                    if (ok) { callback(true); return }
                } else {
                    node.recycle()
                }
            }
            callback(false)
        } catch (e: Exception) {
            Log.w("LLDroid", "inputText failed: ${e.message}")
            callback(false)
        } finally {
            try { root.recycle() } catch (_: Exception) {}
        }
    }

    fun clearFocusedText(callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
        val root = srv.rootInActiveWindow ?: run { callback(false); return }
        try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused == null) {
                callback(false)
                return
            }
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    "",
                )
            }
            val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            focused.recycle()
            callback(ok)
        } catch (e: Exception) {
            Log.w("LLDroid", "clearFocusedText failed: ${e.message}")
            callback(false)
        } finally {
            try { root.recycle() } catch (_: Exception) {}
        }
    }

    fun pressHome(callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.key("KEYCODE_HOME") { ok ->
                if (ok) callback(true) else {
                    val srv = a11y
                    callback(srv?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false)
                }
            }
            return
        }
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
    }

    fun pressBack(callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.key("KEYCODE_BACK") { ok ->
                if (ok) callback(true) else {
                    val srv = a11y
                    callback(srv?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false)
                }
            }
            return
        }
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    fun pressRecents(callback: (Boolean) -> Unit) {
        if (RootInputRuntime.enabled()) {
            RootInputRuntime.key("KEYCODE_APP_SWITCH") { ok ->
                if (ok) callback(true) else {
                    val srv = a11y
                    callback(srv?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: false)
                }
            }
            return
        }
        val srv = a11y ?: run { callback(false); return }
        callback(srv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS))
    }

    fun launchApp(context: Context, packageName: String, callback: (Boolean) -> Unit) {
        try {
            context.packageManager.getLaunchIntentForPackage(packageName)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(it)
                callback(true)
                return
            }
            val main = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(packageName)
            val ri = context.packageManager.queryIntentActivities(main, 0).firstOrNull()
            if (ri == null) {
                Log.w("LLDroid", "launchApp: no launcher activity for $packageName")
                callback(false)
                return
            }
            val launch = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(packageName, ri.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            callback(true)
        } catch (e: Exception) {
            Log.e("LLDroid", "launchApp $packageName failed", e)
            callback(false)
        }
    }

    data class ShellResult(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val backend: String = "plain",
        val stdoutTruncated: Boolean = false,
        val stderrTruncated: Boolean = false,
        val terminalId: String? = null,
    )

    data class BackgroundResult(
        val ok: Boolean,
        val jobId: String?,
        val backend: String,
        val logPath: String?,
        val error: String = "",
    )

    data class SessionLaunch(
        val builder: ProcessBuilder?,
        val backend: String,
        val cwd: String,
        val allowSudo: Boolean,
        val error: String = "",
    )

    /**
     * Готовит запуск долгоживущей shell-сессии (`shell_session_open`).
     * Процесс стартует ShellSessions; здесь проверяются политика, cwd и
     * выбирается бэкенд (Debian bash / Android sh / root sh).
     */
    fun shellSessionLaunch(
        sessionId: String,
        cwd: String?,
        privileged: Boolean,
        requestedBackend: String,
    ): SessionLaunch {
        val request = requestedBackend.trim().lowercase()
        val debianReady = DebianManager.isReady()
        val useDebian = when (request) {
            "debian" -> true
            "android" -> false
            else -> debianReady && SettingsManager.debianShellDefault
        }
        if (request == "debian" && !debianReady) {
            return SessionLaunch(null, "debian", "", false, "Debian is not installed")
        }
        if (useDebian && privileged) {
            return SessionLaunch(
                null, "debian", "", true,
                "privileged host commands must use backend=android; inside Debian use sudo/lldroid-priv",
            )
        }
        if (useDebian) {
            val abi = DebianAbi.forDevice()
                ?: return SessionLaunch(null, "debian", "", true, "unsupported ABI")
            val guestCwd = when {
                cwd.isNullOrBlank() -> "/workspace"
                cwd.trim().startsWith("/") -> cwd.trim()
                else -> return SessionLaunch(
                    null, "debian", "", true,
                    "Debian cwd must be an absolute guest path",
                )
            }
            return try {
                val ctx = DebianManager.applicationContext()
                PrivilegeBridge.ensureStarted(ctx)
                val spec = ProotCommand.Spec(
                    abi = abi,
                    rootfs = DebianPaths.rootfs,
                    workspace = DebianPaths.workspace,
                    command = "exec bash --noprofile --norc",
                    cwd = guestCwd,
                    extraEnv = PrivilegeBridge.env(sessionId),
                )
                val pb = ProotCommand.processBuilder(ctx, spec)
                pb.redirectErrorStream(true)
                SessionLaunch(pb, "debian", guestCwd, true)
            } catch (e: Exception) {
                SessionLaunch(
                    null, "debian", guestCwd, true,
                    "session start failed: ${e.message}",
                )
            }
        }
        if (request == "shizuku") {
            return SessionLaunch(
                null, "shizuku", "", false,
                "long-lived shell sessions are not supported with Shizuku; use Debian, plain or root",
            )
        }
        val srv = a11y
            ?: return SessionLaunch(null, "plain", "", false, "service unavailable")
        val backend = if (privileged) {
            when {
                SettingsManager.useRoot && rootAvailable() -> "root"
                SettingsManager.useShizuku && ShizukuBridge.granted() -> return SessionLaunch(
                    null, "shizuku", "", false,
                    "long-lived shell sessions are not supported with Shizuku; use Debian, plain or root",
                )
                else -> return SessionLaunch(
                    null, "plain", "", false,
                    "privileged shell is not enabled in Settings (root/Shizuku)",
                )
            }
        } else {
            "plain"
        }
        val workDir = resolveWorkDir(srv, cwd)
            ?: return SessionLaunch(
                null, backend, "", false,
                "cwd is not allowed or does not exist: ${cwd ?: "?"}",
            )
        return try {
            val pb = if (backend == "root") {
                ProcessBuilder(
                    "su", "-c",
                    "cd ${shQuote(workDir.absolutePath)} && exec sh",
                )
            } else {
                ProcessBuilder("sh").directory(workDir)
            }
            pb.redirectErrorStream(true)
            SessionLaunch(pb, backend, workDir.absolutePath, false)
        } catch (e: Exception) {
            SessionLaunch(
                null, backend, workDir.absolutePath, false,
                "session start failed: ${e.message}",
            )
        }
    }

    fun isSessionCommandAllowed(command: String, allowSudo: Boolean): Boolean =
        !isBlocked(command, allowSudo = allowSudo)

    private val SHELL_DENY_RE = listOf(
        // rm с рекурсией/удалением по корню, /storage, /sdcard, /data и т.п.
        Regex(
            """\brm\s+(?:[^\n;|&]*\s)?(?:-[a-z]*(?:r|f)[a-z]*|--recursive|--force)(?:\s+[^\n;|&]*)?\s+/(?:\s|$|[;|&*]|(?:storage|sdcard|system|data|etc|vendor|product|root|proc|sys|dev|mnt|boot|odm|oem|bin|sbin|usr|var|opt|home|apex|cache|config|metadata|persist|efs|linkerconfig|acct|debug_ramdisk|second_stage_resources))""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\brm\s+.*--no-preserve-root\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsu\b"""),
        Regex("""\b(run-as)\b"""),
        Regex("""\b(reboot|shutdown|halt|poweroff|mkfs|mke2fs|mount|umount)\b""", RegexOption.IGNORE_CASE),
        Regex(""":\s*\(\s*\)\s*\{"""),
        Regex("""\b(chmod|chown)\s+.*\s+/(?:\s|$|;)"""),
        Regex("""\bfind\s+[^\n;|&]*\s-delete\b""", RegexOption.IGNORE_CASE),
    )
    private val SUDO_RE = Regex("""\b(sudo|run-as)\b""")
    private val BRIDGE_DENY_RE = listOf(
        Regex("""\b(?:sh|bash|dash|zsh|ksh|ash)\s+-c\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:eval|xargs|env|bash)\b""", RegexOption.IGNORE_CASE),
        Regex("""\$\{?ifs\}?""", RegexOption.IGNORE_CASE),
        Regex("""\$\{?path\}?""", RegexOption.IGNORE_CASE),
    )

    /** Команды, которым нужны привилегии — авто-эскалация на root/Shizuku. */
    private val PRIVILEGED_PREFIXES = listOf("logcat")

    private fun normCmd(s: String): String =
        s.lowercase()
            .replace("${'$'}{ifs}", " ")
            .replace("${'$'}ifs", " ")
            .replace(Regex("""['"`\\]+"""), "")
            .replace(Regex("""\s+"""), " ")

    private fun isBlocked(command: String, allowSudo: Boolean = false): Boolean {
        val n = " ${normCmd(command)} "
        if (SHELL_DENY_RE.any { it.containsMatchIn(n) }) return true
        return !allowSudo && SUDO_RE.containsMatchIn(n)
    }

    /** Policy check used by the Debian → Android privilege bridge. */
    fun isBridgeBlocked(command: String): Boolean {
        if (isBlocked(command)) return true
        val n = " ${normCmd(command)} "
        return BRIDGE_DENY_RE.any { it.containsMatchIn(n) }
    }

    @Volatile private var rootCache: Boolean? = null
    @Volatile private var rootCacheAt = 0L
    private const val ROOT_CACHE_TTL_MS = 30_000L

    fun rootAvailable(): Boolean {
        val now = System.currentTimeMillis()
        rootCache?.let { if (now - rootCacheAt < ROOT_CACHE_TTL_MS) return it }
        rootCache = try {
            val p = ProcessBuilder("su", "-c", "id").start()
            val out = StringBuilder()
            val t = Thread {
                try { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
                catch (_: Exception) {}
            }
            t.start()
            val finished = p.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                t.join(500)
                false
            } else {
                t.join(500)
                p.exitValue() == 0 && out.contains("uid=0")
            }
        } catch (_: Exception) {
            false
        }
        rootCacheAt = now
        return rootCache!!
    }

    private fun pickBackend(command: String): String {
        val c = command.trimStart()
        if (PRIVILEGED_PREFIXES.any { c.startsWith(it) }) {
            if (SettingsManager.useRoot && rootAvailable()) return "root"
            if (SettingsManager.useShizuku && ShizukuBridge.granted()) return "shizuku"
        }
        return "plain"
    }

    private fun killProcessOnCancel(job: Job?, proc: Process): DisposableHandle? {
        if (job == null) return null
        return job.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { ProcessTree.killTree(proc.pid()) }
                runCatching { proc.destroyForcibly() }
            }
        }
    }

    /** Поток-читатель с ограничением накопления (не читает бесконечную строку целиком). */
    private fun drainBounded(
        stream: java.io.InputStream,
        sb: StringBuilder,
        maxChars: Int,
        onChunk: (String) -> Unit,
        markTruncated: (Boolean) -> Unit,
    ): Thread = Thread {
        try {
            val reader = stream.bufferedReader(Charsets.UTF_8)
            val buf = CharArray(4096)
            while (true) {
                val n = reader.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val chunk = String(buf, 0, n)
                onChunk(chunk)
                synchronized(sb) {
                    if (sb.length < maxChars) {
                        val take = minOf(n, maxChars - sb.length)
                        sb.append(buf, 0, take)
                        if (take < n) markTruncated(true)
                    } else {
                        markTruncated(true)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { stream.close() } catch (_: Exception) {}
        }
    }

    fun shell(
        command: String,
        timeoutMs: Long = 15000L,
        maxChars: Int = 4000,
        cwd: String? = null,
        privileged: Boolean = false,
        requestedBackend: String = "auto",
        show: Boolean = false,
        pty: Boolean = false,
        cancelJob: Job? = null,
    ): ShellResult {
        if (command.isBlank()) return ShellResult("", "empty command", 1)
        val request = requestedBackend.trim().lowercase()
        val debianReady = DebianManager.isReady()
        val useDebian = when (request) {
            "debian" -> true
            "android" -> false
            else -> debianReady && SettingsManager.debianShellDefault
        }
        if (request == "debian" && !debianReady) {
            return ShellResult("", "Debian is not installed. Open Settings → Linux.", 126)
        }
        if (useDebian && privileged) {
            return ShellResult(
                "",
                "privileged host commands must use backend=android; inside Debian use sudo/lldroid-priv",
                126,
            )
        }
        if (pty && !useDebian) {
            return ShellResult(
                "",
                "pty=true requires backend=debian (Android shell has no script)",
                126,
            )
        }
        if (isBlocked(command, allowSudo = useDebian)) {
            Log.w("LLDroid", "shell blocked by policy: ${command.take(120)}")
            return ShellResult("", "blocked by policy: ${command.take(120)}", 126)
        }
        if (useDebian) {
            return shellDebian(command, timeoutMs, maxChars, cwd, show, pty, cancelJob)
        }

        val srv = a11y ?: return ShellResult("", "service unavailable", 1)
        val backend = if (privileged) {
            when {
                SettingsManager.useRoot && rootAvailable() -> "root"
                SettingsManager.useShizuku && ShizukuBridge.granted() -> "shizuku"
                else -> return ShellResult(
                    "",
                    "privileged shell is not enabled in Settings (root/Shizuku)",
                    126,
                )
            }
        } else {
            pickBackend(command)
        }
        val workDir = resolveWorkDir(srv, cwd)
            ?: return ShellResult("", "cwd is not allowed or does not exist: ${cwd ?: "?"}", 126)
        val title = shellTitle(command)

        if (backend == "shizuku") {
            val shizukuWorkDir = if (cwd.isNullOrBlank()) null else workDir.absolutePath
            val r = ShizukuBridge.exec(command, shizukuWorkDir)
            if (r != null && !(r.exitCode != 0 && r.err.contains("not bound"))) {
                val session = TerminalStore.start(title, command, "shizuku")
                if (r.out.isNotBlank()) session.append(r.out)
                if (r.err.isNotBlank()) session.append("\n" + r.err)
                session.finish(r.exitCode)
                if (show) TerminalStore.requestOpen(session.id)
                return ShellResult(
                    r.out.take(maxChars),
                    r.err.take(maxChars),
                    r.exitCode,
                    "shizuku",
                    terminalId = session.id,
                )
            }
            Log.w("LLDroid", "shizuku exec unavailable, falling back to plain")
        }
        val effectiveBackend = if (backend == "shizuku") "plain" else backend
        val session = TerminalStore.start(title, command, effectiveBackend)
        if (show) TerminalStore.requestOpen(session.id)
        var cancelHandle: DisposableHandle? = null
        return try {
            val proc = when (effectiveBackend) {
                "root" -> ProcessBuilder(
                    "su",
                    "-c",
                    "cd ${shQuote(workDir.absolutePath)} && $command",
                )
                    .redirectErrorStream(false)
                    .start()
                else -> ProcessBuilder("sh", "-c", command)
                    .directory(workDir)
                    .redirectErrorStream(false)
                    .start()
            }
            cancelHandle = killProcessOnCancel(cancelJob, proc)
            session.cancel = {
                runCatching { ProcessTree.killTree(proc.pid()) }
                proc.destroyForcibly()
            }
            val out = StringBuilder()
            val err = StringBuilder()
            var outTruncated = false
            var errTruncated = false
            val t1 = drainBounded(proc.inputStream, out, maxChars, { session.append(it) }) {
                outTruncated = it
            }
            val t2 = drainBounded(proc.errorStream, err, maxChars, { session.append(it) }) {
                errTruncated = it
            }
            t1.start()
            t2.start()
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                runCatching { ProcessTree.killTree(proc.pid()) }
                proc.destroyForcibly()
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                t1.join(2000)
                t2.join(2000)
                val timeoutNote = "timed out after ${timeoutMs}ms"
                val outText = synchronized(out) { out.toString().take(maxChars) }
                val errText = synchronized(err) {
                    (err.toString().take(maxChars).trim() + "\n" + timeoutNote).trim()
                }
                session.append("\n" + timeoutNote + "\n")
                session.finish(124, wasTimedOut = true)
                return ShellResult(
                    outText,
                    errText,
                    124,
                    effectiveBackend,
                    outTruncated,
                    errTruncated,
                    terminalId = session.id,
                )
            }
            t1.join()
            t2.join()
            val outSnap = synchronized(out) { out.toString().take(maxChars) }
            val errSnap = synchronized(err) { err.toString().take(maxChars) }
            var o = outSnap
            var e = errSnap
            if (outTruncated) o += "\n...[stdout truncated at $maxChars chars]"
            if (errTruncated) e += "\n...[stderr truncated at $maxChars chars]"
            session.finish(proc.exitValue())
            ShellResult(o, e, proc.exitValue(), effectiveBackend, terminalId = session.id)
        } catch (e: Exception) {
            session.append("\nexec error: ${e.message}\n")
            session.finish(1)
            ShellResult("", "exec error: ${e.message}", 1, effectiveBackend, terminalId = session.id)
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun shellDebian(
        command: String,
        timeoutMs: Long,
        maxChars: Int,
        cwd: String?,
        show: Boolean,
        pty: Boolean = false,
        cancelJob: Job? = null,
    ): ShellResult {
        val abi = DebianAbi.forDevice()
            ?: return ShellResult("", "unsupported ABI", 126)
        val guestCwd = when {
            cwd.isNullOrBlank() -> "/workspace"
            cwd.trim().startsWith("/") -> cwd.trim()
            else -> return ShellResult("", "Debian cwd must be an absolute guest path", 126)
        }
        val session = TerminalStore.start(shellTitle(command), command, "debian")
        session.cancel = {
            DebianRuntime.cancel(session.id)
            PrivilegeBridge.cancel(session.id)
        }
        val cancelHandle = cancelJob?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { DebianRuntime.cancel(session.id) }
                runCatching { PrivilegeBridge.cancel(session.id) }
            }
        }
        if (show) TerminalStore.requestOpen(session.id)
        PrivilegeBridge.ensureStarted(DebianManager.applicationContext())
        val runCommand = if (pty) {
            "script -qec ${shQuote(command)} /dev/null"
        } else {
            command
        }
        return try {
            val result = DebianRuntime.exec(
                context = DebianManager.applicationContext(),
                spec = ProotCommand.Spec(
                    abi = abi,
                    rootfs = DebianPaths.rootfs,
                    workspace = DebianPaths.workspace,
                    command = runCommand,
                    cwd = guestCwd,
                    extraEnv = PrivilegeBridge.env(session.id),
                ),
                timeoutMs = timeoutMs.coerceIn(1_000L, 600_000L),
                maxChars = 256_000,
                sessionId = session.id,
            ) { chunk, _ -> session.append(chunk) }
            session.finish(result.exitCode, result.timedOut)
            ShellResult(
                stdout = result.stdout.take(maxChars),
                stderr = result.stderr.take(maxChars),
                exitCode = result.exitCode,
                backend = "debian",
                terminalId = session.id,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { DebianRuntime.cancel(session.id) }
            runCatching { PrivilegeBridge.cancel(session.id) }
            throw e
        } catch (e: Exception) {
            session.append("\nexec error: ${e.message}\n")
            session.finish(1)
            ShellResult("", "exec error: ${e.message}", 1, "debian", terminalId = session.id)
        } finally {
            cancelHandle?.dispose()
        }
    }

    /**
     * Запускает команду в фоне (`shell background=true`): сразу возвращает
     * job id и путь к логу, вывод пишется в файл. Управление — [ShellJobs].
     */
    fun shellBackground(
        command: String,
        cwd: String? = null,
        privileged: Boolean = false,
        requestedBackend: String = "auto",
        pty: Boolean = false,
    ): BackgroundResult {
        if (command.isBlank()) {
            return BackgroundResult(false, null, "plain", null, "empty command")
        }
        val request = requestedBackend.trim().lowercase()
        val debianReady = DebianManager.isReady()
        val useDebian = when (request) {
            "debian" -> true
            "android" -> false
            else -> debianReady && SettingsManager.debianShellDefault
        }
        if (request == "debian" && !debianReady) {
            return BackgroundResult(false, null, "debian", null, "Debian is not installed")
        }
        if (useDebian && privileged) {
            return BackgroundResult(
                false, null, "debian", null,
                "privileged host commands must use backend=android; inside Debian use sudo/lldroid-priv",
            )
        }
        if (isBlocked(command, allowSudo = useDebian)) {
            return BackgroundResult(false, null, "plain", null, "blocked by policy")
        }
        if (useDebian) {
            val abi = DebianAbi.forDevice()
                ?: return BackgroundResult(false, null, "debian", null, "unsupported ABI")
            val guestCwd = when {
                cwd.isNullOrBlank() -> "/workspace"
                cwd.trim().startsWith("/") -> cwd.trim()
                else -> return BackgroundResult(
                    false, null, "debian", null,
                    "Debian cwd must be an absolute guest path",
                )
            }
            val draft = ShellJobs.create(command, "debian")
                ?: return BackgroundResult(false, null, "debian", null, "app context unavailable")
            val effective = if (pty) {
                "script -qec ${shQuote(command)} /dev/null"
            } else {
                command
            }
            return try {
                val ctx = DebianManager.applicationContext()
                PrivilegeBridge.ensureStarted(ctx)
                val spec = ProotCommand.Spec(
                    abi = abi,
                    rootfs = DebianPaths.rootfs,
                    workspace = DebianPaths.workspace,
                    command = effective,
                    cwd = guestCwd,
                    extraEnv = PrivilegeBridge.env(draft.id),
                )
                val pb = ProotCommand.processBuilder(ctx, spec)
                val started = ShellJobs.launchProcess(draft, pb)
                BackgroundResult(
                    started.ok,
                    draft.id,
                    "debian",
                    draft.logPath,
                    started.error,
                )
            } catch (e: Exception) {
                BackgroundResult(
                    false, draft.id, "debian", draft.logPath,
                    "background start failed: ${e.message}",
                )
            }
        }
        if (pty) {
            return BackgroundResult(
                false, null, "plain", null,
                "pty=true requires backend=debian (Android shell has no script)",
            )
        }
        val srv = a11y
            ?: return BackgroundResult(false, null, "plain", null, "service unavailable")
        val backend = if (privileged) {
            when {
                SettingsManager.useRoot && rootAvailable() -> "root"
                SettingsManager.useShizuku && ShizukuBridge.granted() -> "shizuku"
                else -> return BackgroundResult(
                    false, null, "plain", null,
                    "privileged shell is not enabled in Settings (root/Shizuku)",
                )
            }
        } else {
            pickBackend(command)
        }
        val workDir = resolveWorkDir(srv, cwd)
            ?: return BackgroundResult(
                false, null, "plain", null,
                "cwd is not allowed or does not exist: ${cwd ?: "?"}",
            )
        val draft = ShellJobs.create(command, backend)
            ?: return BackgroundResult(false, null, backend, null, "app context unavailable")
        if (backend == "shizuku") {
            val shizukuWorkDir = if (cwd.isNullOrBlank()) null else workDir.absolutePath
            val started = ShellJobs.launchWorker(draft) { out ->
                val res = ShizukuBridge.exec(command, shizukuWorkDir, 600_000L)
                if (res == null) {
                    out.append("shizuku exec unavailable\n")
                    1
                } else {
                    out.append(res.out)
                    if (res.err.isNotBlank()) out.append("\n").append(res.err)
                    res.exitCode
                }
            }
            return BackgroundResult(
                started.ok, draft.id, "shizuku", draft.logPath, started.error,
            )
        }
        val effectiveBackend = if (backend == "shizuku") "plain" else backend
        return try {
            val pb = if (effectiveBackend == "root") {
                ProcessBuilder(
                    "su", "-c",
                    "cd ${shQuote(workDir.absolutePath)} && $command",
                )
            } else {
                ProcessBuilder("sh", "-c", command).directory(workDir)
            }
            val started = ShellJobs.launchProcess(draft, pb)
            BackgroundResult(
                started.ok,
                draft.id,
                effectiveBackend,
                draft.logPath,
                started.error,
            )
        } catch (e: Exception) {
            BackgroundResult(
                false,
                draft.id,
                effectiveBackend,
                draft.logPath,
                "background start failed: ${e.message}",
            )
        }
    }

    private fun shellTitle(command: String): String =
        "shell: " + command.replace('\n', ' ').trim().take(64)

    private fun resolveWorkDir(srv: LldroidAccessibilityService, cwd: String?): File? {
        val candidate = if (cwd.isNullOrBlank()) srv.filesDir else File(cwd)
        val canonical = try {
            candidate.canonicalFile
        } catch (_: Exception) {
            return null
        }
        if (!canonical.isDirectory) return null
        val roots = listOf(
            srv.filesDir.canonicalFile,
            Environment.getExternalStorageDirectory().canonicalFile,
            File("/storage/emulated/0").canonicalFile,
        )
        val allowed = roots.any { root ->
            canonical == root || canonical.path.startsWith(root.path + File.separator)
        }
        return if (allowed) canonical else null
    }

    private fun shQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * Shell без root/Shizuku: всегда app UID. Используется коннектором,
     * которому запрещена автоматическая эскалация привилегий.
     */
    fun shellPlain(
        command: String,
        timeoutMs: Long = 15000L,
        maxChars: Int = 16000,
        onStart: ((Process) -> Unit)? = null,
        cancelJob: Job? = null,
    ): ShellResult {
        if (command.isBlank()) return ShellResult("", "empty command", 1)
        if (isBlocked(command)) {
            Log.w("LLDroid", "connector shell blocked: ${command.take(120)}")
            return ShellResult("", "blocked by policy", 126)
        }
        val dir = a11y?.filesDir
        var cancelHandle: DisposableHandle? = null
        return try {
            val builder = ProcessBuilder("sh", "-c", command).redirectErrorStream(false)
            if (dir != null) builder.directory(dir)
            val proc = builder.start()
            onStart?.invoke(proc)
            cancelHandle = killProcessOnCancel(cancelJob, proc)
            val out = StringBuilder()
            val err = StringBuilder()
            var outTruncated = false
            var errTruncated = false
            val t1 = drainBounded(proc.inputStream, out, maxChars, {}, { outTruncated = it })
            val t2 = drainBounded(proc.errorStream, err, maxChars, {}, { errTruncated = it })
            t1.start()
            t2.start()
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                runCatching { ProcessTree.killTree(proc.pid()) }
                proc.destroyForcibly()
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                t1.join(2000)
                t2.join(2000)
                val note = "timed out after ${timeoutMs}ms"
                val outText = synchronized(out) { out.toString().take(maxChars) }
                val errText = synchronized(err) {
                    (err.toString().take(maxChars).trim() + "\n" + note).trim()
                }
                return ShellResult(outText, errText, 124, "plain", outTruncated, errTruncated)
            }
            t1.join()
            t2.join()
            ShellResult(
                synchronized(out) { out.toString().take(maxChars) },
                synchronized(err) { err.toString().take(maxChars) },
                proc.exitValue(),
                "plain",
                outTruncated,
                errTruncated,
            )
        } catch (e: Exception) {
            ShellResult("", "exec error: ${e.message}", 1)
        } finally {
            cancelHandle?.dispose()
        }
    }

    /** Снимок экрана в Bitmap. Вызывающий обязан recycle(). */
    fun captureScreenshotBitmap(timeoutMs: Long = 4000L): Bitmap? {
        val srv = a11y ?: return null
        val ref = AtomicReference<Bitmap?>(null)
        val done = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        srv.takeScreenshotBitmap { b ->
            if (done.compareAndSet(false, true)) {
                ref.set(b)
                latch.countDown()
            } else {
                b?.recycle()
            }
        }
        val ok = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!ok) {
            done.set(true)
            ref.getAndSet(null)?.let { runCatching { it.recycle() } }
            return null
        }
        return ref.get()
    }

    /**
     * Пиксельный скриншот текущего экрана в PNG.
     * Возвращает абсолютный путь или "" при ошибке.
     */
    fun saveScreenshot(explicitPath: String): String {
        val srv = a11y ?: return ""
        val bitmap = captureScreenshotBitmap() ?: return ""
        return try {
            val ts = System.currentTimeMillis()
            val hasAllFiles = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                    Environment.isExternalStorageManager()
            val file = if (explicitPath.isNotBlank()) {
                if (explicitPath.startsWith("/")) File(explicitPath)
                else File(srv.filesDir, explicitPath)
            } else if (hasAllFiles) {
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "lldroid_$ts.png",
                )
            } else {
                File(srv.filesDir, "screenshots/lldroid_$ts.png")
            }
            file.parentFile?.mkdirs()
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            Log.d("LLDroid", "screenshot saved: ${file.absolutePath}")
            file.absolutePath
        } catch (e: Exception) {
            Log.w("LLDroid", "saveScreenshot failed: ${e.message}")
            ""
        } finally {
            bitmap.recycle()
        }
    }
}
