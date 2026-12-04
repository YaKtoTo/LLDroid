package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ActionExecutor {
    private val a11y: LldroidAccessibilityService?
        get() = LldroidAccessibilityService.instance

    private fun clampX(srv: LldroidAccessibilityService, x: Int): Int {
        val w = srv.resources.displayMetrics.widthPixels
        return x.coerceIn(0, (w - 1).coerceAtLeast(0))
    }

    private fun clampY(srv: LldroidAccessibilityService, y: Int): Int {
        val h = srv.resources.displayMetrics.heightPixels
        return y.coerceIn(0, (h - 1).coerceAtLeast(0))
    }

    fun tap(x: Int, y: Int, callback: (Boolean) -> Unit) {
        val srv = a11y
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

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, callback: (Boolean) -> Unit) {
        val srv = a11y ?: run { callback(false); return }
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
            srv.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(desc: GestureDescription?) { callback(true) }
                override fun onCancelled(desc: GestureDescription?) { callback(false) }
            }, null)
        } catch (e: Exception) {
            Log.w("LLDroid", "swipe($ax,$ay->$bx,$by) failed: ${e.message}")
            callback(false)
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
    )

    private val SHELL_DENY_RE = listOf(
        Regex("""\brm\s+(?:-[^\s]*\s+)*/(?:\s|$|;)"""),
        Regex("""\bdd\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsu\b"""),
        Regex("""\b(sudo|run-as)\b"""),
        Regex("""\b(reboot|shutdown|halt|poweroff|mkfs|mke2fs|mount|umount)\b""", RegexOption.IGNORE_CASE),
        Regex(""":\s*\(\s*\)\s*\{"""),
        Regex("""\b(chmod|chown)\s+.*\s+/(?:\s|$|;)"""),
    )

    /** Команды, которым нужны привилегии — авто-эскалация на root/Shizuku. */
    private val PRIVILEGED_PREFIXES = listOf("logcat")

    private fun normCmd(s: String): String =
        s.lowercase().replace(Regex("""['"`\\]+"""), "").replace(Regex("""\s+"""), " ")

    private fun isBlocked(command: String): Boolean {
        val n = " ${normCmd(command)} "
        return SHELL_DENY_RE.any { it.containsMatchIn(n) }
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

    fun shell(
        command: String,
        timeoutMs: Long = 15000L,
        maxChars: Int = 4000,
        cwd: String? = null,
        privileged: Boolean = false,
    ): ShellResult {
        val srv = a11y ?: return ShellResult("", "service unavailable", 1)
        if (command.isBlank()) return ShellResult("", "empty command", 1)
        if (isBlocked(command)) {
            Log.w("LLDroid", "shell blocked by policy: ${command.take(120)}")
            return ShellResult("", "blocked by policy: ${command.take(120)}", 126)
        }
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
        if (backend == "shizuku") {
            val shizukuWorkDir = if (cwd.isNullOrBlank()) null else workDir.absolutePath
            val r = ShizukuBridge.exec(command, shizukuWorkDir)
            if (r != null && !(r.exitCode != 0 && r.err.contains("not bound"))) {
                return ShellResult(r.out.take(maxChars), r.err.take(maxChars), r.exitCode, "shizuku")
            }
            Log.w("LLDroid", "shizuku exec unavailable, falling back to plain")
        }
        val effectiveBackend = if (backend == "shizuku") "plain" else backend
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
            val out = StringBuilder()
            val err = StringBuilder()
            var outTruncated = false
            var errTruncated = false
            fun drain(
                stream: java.io.InputStream, sb: StringBuilder,
                markTruncated: (Boolean) -> Unit,
            ): Thread = Thread {
                try {
                    stream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        synchronized(sb) {
                            if (sb.length < maxChars) {
                                sb.appendLine(line)
                                if (sb.length >= maxChars) markTruncated(true)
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
            val t1 = drain(proc.inputStream, out) { outTruncated = it }
            val t2 = drain(proc.errorStream, err) { errTruncated = it }
            t1.start()
            t2.start()
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                t1.join(2000)
                t2.join(2000)
                val timeoutNote = "timed out after ${timeoutMs}ms"
                val errText = (err.toString().trim() + "\n" + timeoutNote).trim()
                return ShellResult(out.toString(), errText, 124, effectiveBackend)
            }
            t1.join()
            t2.join()
            var o = out.toString().take(maxChars)
            var e = err.toString().take(maxChars)
            if (outTruncated) o += "\n...[stdout truncated at $maxChars chars]"
            if (errTruncated) e += "\n...[stderr truncated at $maxChars chars]"
            ShellResult(o, e, proc.exitValue(), effectiveBackend)
        } catch (e: Exception) {
            ShellResult("", "exec error: ${e.message}", 1, effectiveBackend)
        }
    }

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
    ): ShellResult {
        if (command.isBlank()) return ShellResult("", "empty command", 1)
        if (isBlocked(command)) {
            Log.w("LLDroid", "connector shell blocked: ${command.take(120)}")
            return ShellResult("", "blocked by policy", 126)
        }
        val dir = a11y?.filesDir
        return try {
            val builder = ProcessBuilder("sh", "-c", command).redirectErrorStream(false)
            if (dir != null) builder.directory(dir)
            val proc = builder.start()
            onStart?.invoke(proc)
            val out = StringBuilder()
            val err = StringBuilder()
            var outTruncated = false
            var errTruncated = false

            fun drain(
                stream: java.io.InputStream,
                sb: StringBuilder,
                mark: (Boolean) -> Unit,
            ): Thread = Thread {
                try {
                    stream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        synchronized(sb) {
                            if (sb.length < maxChars) {
                                sb.appendLine(line)
                                if (sb.length >= maxChars) mark(true)
                            } else {
                                mark(true)
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { stream.close() } catch (_: Exception) {}
                }
            }

            val t1 = drain(proc.inputStream, out) { outTruncated = it }
            val t2 = drain(proc.errorStream, err) { errTruncated = it }
            t1.start()
            t2.start()
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                t1.join(2000)
                t2.join(2000)
                val note = "timed out after ${timeoutMs}ms"
                val errText = (err.toString().trim() + "\n" + note).trim()
                return ShellResult(out.toString(), errText, 124, "plain", outTruncated, true)
            }
            t1.join()
            t2.join()
            ShellResult(
                out.toString().take(maxChars),
                err.toString().take(maxChars),
                proc.exitValue(),
                "plain",
                outTruncated,
                errTruncated,
            )
        } catch (e: Exception) {
            ShellResult("", "exec error: ${e.message}", 1)
        }
    }

    /** Снимок экрана в Bitmap. Вызывающий обязан recycle(). */
    fun captureScreenshotBitmap(timeoutMs: Long = 4000L): Bitmap? {
        val srv = a11y ?: return null
        var bmp: Bitmap? = null
        val latch = CountDownLatch(1)
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        srv.takeScreenshotBitmap { b ->
            if (timedOut.get()) {
                b?.recycle()
                return@takeScreenshotBitmap
            }
            bmp = b
            latch.countDown()
        }
        val ok = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        timedOut.set(true)
        return if (ok) bmp else null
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
