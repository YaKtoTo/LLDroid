package com.lldroid.agent.connector

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.util.Log
import com.lldroid.agent.ActionExecutor
import com.lldroid.agent.AppText
import com.lldroid.agent.BuildConfig
import com.lldroid.agent.LldroidAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Одна авторизованная сессия внешнего агента: handshake, методы, действия.
 * Все UI-действия сериализуются мьютексом.
 */
class ConnectorSession(
    private val context: Context,
) {
    @Volatile
    var authorized: Boolean = false
        private set

    @Volatile
    var clientName: String = ""
        private set

    @Volatile
    var stopAfterResponse: Boolean = false
        private set

    private val actionMutex = Mutex()
    private val startedAt = android.os.SystemClock.elapsedRealtime()
    private var tokenVersion: Int = -1

    /**
     * Ответ на host-challenge. Секрет (pairing code / token) уходит только
     * в auth; хост не присылает секреты до проверки.
     */
    fun helloResult(params: JSONObject): JSONObject {
        val nonce = params.optString("nonce", "").trim()
        if (nonce.isBlank()) {
            throw ConnectorException(
                ConnectorErrors.UNSUPPORTED,
                "Missing handshake nonce",
            )
        }
        if (ConnectorAuthPayload.isLegacyHello(params)) {
            throw ConnectorException(
                ConnectorErrors.UNSUPPORTED,
                "Insecure handshake; update the host",
            )
        }
        clientName = params.optString("clientName", "")
        val auth = ConnectorAuthPayload.buildAuth(
            ConnectorSettings.currentPairingCode(),
            ConnectorSettings.token,
        )
        return JSONObject().apply {
            put("protocolVersion", ConnectorProtocol.VERSION)
            put("deviceId", ConnectorSettings.deviceId)
            put("deviceName", ConnectorSettings.deviceName)
            put("capabilities", capabilities(scoped = false))
            put("permissions", permissions(scoped = false))
            put("limits", limits())
            put("nonce", nonce)
            put("auth", auth)
        }
    }

    fun markAuthorized() {
        authorized = true
        tokenVersion = ConnectorSettings.tokenVersion
    }

    fun isCurrent(): Boolean =
        authorized &&
            tokenVersion == ConnectorSettings.tokenVersion &&
            !ConnectorAuthPayload.isExpired(ConnectorSettings.tokenExpiresAt)

    fun onTokenUpdated() {
        tokenVersion = ConnectorSettings.tokenVersion
    }

    private fun hasScope(scope: String): Boolean =
        ConnectorAuthPayload.hasScope(ConnectorSettings.tokenScopes, scope)

    fun capabilities(scoped: Boolean = true): JSONArray {
        val list = mutableListOf(
            "connector.ping",
            "connector.getCapabilities",
        )
        if (!scoped || hasScope("read")) {
            list += listOf(
                "ui.snapshot",
                "screen.capture",
                "device.info",
                "app.current",
                "artifact.read",
            )
        }
        if (ConnectorSettings.allowInput && (!scoped || hasScope("input"))) {
            list += listOf(
                "input.tap",
                "input.longPress",
                "input.swipe",
                "input.text",
                "input.key",
                "app.launch",
            )
        }
        if (ConnectorSettings.allowShell && (!scoped || hasScope("shell"))) {
            list += "shell.exec"
        }
        return JSONArray(list)
    }

    fun permissions(scoped: Boolean = true): JSONArray {
        val list = mutableListOf<String>()
        if (!scoped || hasScope("read")) list += "accessibility.read"
        if (ConnectorSettings.allowInput && (!scoped || hasScope("input"))) {
            list += "accessibility.actions"
        }
        if (ConnectorSettings.allowShell && (!scoped || hasScope("shell"))) {
            list += "shell.exec"
        }
        return JSONArray(list)
    }

    fun limits(): JSONObject = JSONObject().apply {
        put("maxFrameBytes", ConnectorProtocol.MAX_INCOMING_FRAME_BYTES)
        put("maxScreenshotBytes", ConnectorProtocol.MAX_SCREENSHOT_BYTES)
        put("maxInlineScreenshotBytes", ConnectorProtocol.MAX_INLINE_SCREENSHOT_BYTES)
        put("maxArtifactBytes", ConnectorArtifacts.MAX_TOTAL_BYTES)
        put("artifactTtlMs", ConnectorArtifacts.TTL_MS)
        put("requestTimeoutMs", ConnectorProtocol.REQUEST_TIMEOUT_MS)
    }

    suspend fun handle(method: String, params: JSONObject): JSONObject {
        if (!authorized || tokenVersion != ConnectorSettings.tokenVersion) {
            throw unauthorized()
        }
        if (ConnectorAuthPayload.isExpired(ConnectorSettings.tokenExpiresAt)) {
            throw unauthorized()
        }
        return when (method) {
            "connector.ping" -> ping()
            "connector.getCapabilities" -> JSONObject().apply {
                put("capabilities", capabilities())
                put("permissions", permissions())
                put("limits", limits())
            }
            "connector.stop" -> {
                stopAfterResponse = true
                JSONObject().put("stopped", true)
            }
            "device.info" -> deviceInfo()
            "accessibility.status" -> accessibilityStatus()
            "ui.snapshot" -> uiSnapshot(params)
            "screen.capture" -> screenCapture(params)
            "input.tap" -> inputTap(params)
            "input.longPress" -> inputLongPress(params)
            "input.swipe" -> inputSwipe(params)
            "input.text" -> inputText(params)
            "input.key" -> inputKey(params)
            "app.launch" -> appLaunch(params)
            "app.current" -> appCurrent()
            "shell.exec" -> shellExec(params)
            "artifact.read" -> artifactRead(params)
            else -> throw ConnectorException(
                ConnectorErrors.METHOD_NOT_FOUND,
                "Unknown method: $method",
            )
        }
    }

    private fun ping(): JSONObject = JSONObject().apply {
        put("time", DateTimeFormatter.ISO_INSTANT.format(Instant.now()))
        put("uptimeMs", android.os.SystemClock.elapsedRealtime() - startedAt)
    }

    private fun deviceInfo(): JSONObject {
        requireRead()
        val metrics = context.resources.displayMetrics
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) {
            BuildConfig.VERSION_NAME
        }
        return JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("androidVersion", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("screenWidth", metrics.widthPixels)
            put("screenHeight", metrics.heightPixels)
            put("densityDpi", metrics.densityDpi)
            put("locked", keyguard?.isKeyguardLocked == true)
            put("deviceName", ConnectorSettings.deviceName)
            put("appVersion", version ?: BuildConfig.VERSION_NAME)
        }
    }

    private fun accessibilityStatus(): JSONObject {
        val service = LldroidAccessibilityService.instance
        return JSONObject().apply {
            put("available", service != null)
            put("canRead", service != null)
            put("canAct", service != null && ConnectorSettings.allowInput)
            put("inputEnabled", ConnectorSettings.allowInput)
            put("shellEnabled", ConnectorSettings.allowShell)
        }
    }

    private fun uiSnapshot(params: JSONObject): JSONObject {
        requireRead()
        requireUnlocked()
        val includeInvisible = params.optBoolean("includeInvisible", false)
        val maxNodes = params.optInt("maxNodes", 200)
        val focusedPackage = params.optString("focusedPackage", "").ifBlank { null }
        return ConnectorSnapshot.capture(includeInvisible, maxNodes, focusedPackage)
    }

    private suspend fun screenCapture(params: JSONObject): JSONObject {
        requireRead()
        requireUnlocked()
        val inline = params.optBoolean("inline", false)
        val png = capturePng()
        if (png.size > ConnectorProtocol.MAX_SCREENSHOT_BYTES) {
            throw ConnectorException(
                ConnectorErrors.ARTIFACT_TOO_LARGE,
                "Screenshot exceeds the 8 MiB limit",
                details = JSONObject().put("sizeBytes", png.size),
            )
        }
        if (inline && png.size > ConnectorProtocol.MAX_INLINE_SCREENSHOT_BYTES) {
            throw ConnectorException(
                ConnectorErrors.ARTIFACT_TOO_LARGE,
                "Inline screenshot exceeds the 1 MiB limit; use artifact.read",
                details = JSONObject().apply {
                    put("sizeBytes", png.size)
                    put("inlineLimitBytes", ConnectorProtocol.MAX_INLINE_SCREENSHOT_BYTES)
                },
            )
        }
        val artifact = ConnectorArtifacts.put("image/png", png)
        return JSONObject().apply {
            put("artifactId", artifact.id)
            put("mimeType", artifact.mimeType)
            put("sizeBytes", artifact.bytes.size)
            put("sha256", artifact.sha256)
            put(
                "capturedAt",
                DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(artifact.createdAt)),
            )
            put("foregroundPackage", currentPackage())
            if (inline) {
                put("dataBase64", android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP))
            }
        }
    }

    private suspend fun inputTap(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val x = params.optInt("x", -1)
        val y = params.optInt("y", -1)
        val duration = params.optLong("durationMs", 0L).coerceIn(0L, 5000L)
        checkPoint(x, y)
        val ok = try {
            actionMutex.withLock {
                if (duration > 0) {
                    runAction { cb -> ActionExecutor.swipe(x, y, x, y, duration, cb) }
                } else {
                    runAction { cb -> ActionExecutor.tap(x, y, cb) }
                }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().apply {
            put("ok", ok)
            if (duration > 0) put("durationMs", duration)
        }
    }

    private suspend fun inputLongPress(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val x = params.optInt("x", -1)
        val y = params.optInt("y", -1)
        val duration = params.optLong("durationMs", 700L).coerceIn(500L, 5000L)
        checkPoint(x, y)
        val ok = try {
            actionMutex.withLock {
                runAction { cb -> ActionExecutor.swipe(x, y, x, y, duration, cb) }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().put("ok", ok)
    }

    private suspend fun inputSwipe(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val fromX = params.optInt("fromX", -1)
        val fromY = params.optInt("fromY", -1)
        val toX = params.optInt("toX", -1)
        val toY = params.optInt("toY", -1)
        val duration = params.optLong("durationMs", 300L).coerceIn(100L, 5000L)
        checkPoint(fromX, fromY)
        checkPoint(toX, toY)
        val ok = try {
            actionMutex.withLock {
                runAction { cb -> ActionExecutor.swipe(fromX, fromY, toX, toY, duration, cb) }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().put("ok", ok)
    }

    private suspend fun inputText(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val text = params.optString("text", "")
        val sensitive = params.optBoolean("sensitive", false)
        if (text.length > 5000) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "text is limited to 5000 characters",
            )
        }
        val ok = try {
            actionMutex.withLock {
                runAction { cb -> ActionExecutor.inputText(text, cb) }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().apply {
            put("ok", ok)
            put("length", text.length)
            put("sensitive", sensitive)
        }
    }

    private suspend fun inputKey(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val key = params.optString("key", "").uppercase()
        val ok = try {
            actionMutex.withLock {
                when (key) {
                    "BACK" -> runAction { cb -> ActionExecutor.pressBack(cb) }
                    "HOME" -> runAction { cb -> ActionExecutor.pressHome(cb) }
                    "RECENTS" -> runAction { cb -> ActionExecutor.pressRecents(cb) }
                    "ENTER" -> {
                        // Сначала настоящая IME-кнопка Enter (как в агенте): она
                        // отправляет форму там, где keyevent/новый абзац не работают.
                        val viaIme = runAction { cb -> ActionExecutor.pressEnter(cb) }
                        viaIme || withContext(Dispatchers.Main) { pressEnterNewline() }
                    }
                    else -> throw ConnectorException(
                        ConnectorErrors.INVALID_PARAMS,
                        "key must be BACK, HOME, RECENTS or ENTER",
                    )
                }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().apply {
            put("ok", ok)
            put("key", key)
        }
    }

    private suspend fun appLaunch(params: JSONObject): JSONObject {
        requireInput()
        requireUnlocked()
        requireSnapshot(params)
        val pkg = params.optString("package", "").trim()
        ConnectorPolicy.validatePackageName(pkg)
        if (context.packageManager.getLaunchIntentForPackage(pkg) == null) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "No launcher activity for $pkg",
            )
        }
        approve(
            "app.launch",
            AppText.t("Запуск приложения: {0}").replace("{0}", pkg),
            ConnectorAuthPayload.grantKey("app.launch", pkg),
        )
        val ok = try {
            actionMutex.withLock {
                runAction { cb -> ActionExecutor.launchApp(context, pkg, cb) }
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().apply {
            put("ok", ok)
            put("package", pkg)
        }
    }

    private fun appCurrent(): JSONObject {
        requireRead()
        return JSONObject().apply {
            put("package", currentPackage())
            put("activity", JSONObject.NULL)
        }
    }

    private suspend fun shellExec(params: JSONObject): JSONObject {
        if (!ConnectorSettings.allowShell || !hasScope("shell")) {
            throw ConnectorException(
                ConnectorErrors.CAPABILITY_DISABLED,
                "shell.exec is disabled on this device",
            )
        }
        requireUnlocked()
        requireSnapshot(params)
        val command = params.optString("command", "")
        val argv = ConnectorShell.parse(command)
        ConnectorShell.validate(argv)
        val timeout = params.optLong("timeoutMs", 15000L).coerceIn(1000L, 25000L)
        approve(
            "shell.exec",
            AppText.t("Shell-команда: {0}").replace("{0}", command.take(200)),
            ConnectorAuthPayload.grantKey("shell.exec", command),
            allowSession = false,
        )
        val result = try {
            withContext(Dispatchers.IO) {
                ConnectorShell.exec(context.filesDir, argv, timeout)
            }
        } finally {
            ConnectorSnapshot.invalidate()
        }
        return JSONObject().apply {
            put("stdout", result.stdout)
            put("stderr", result.stderr)
            put("exitCode", result.exitCode)
            put("stdoutTruncated", result.stdoutTruncated)
            put("stderrTruncated", result.stderrTruncated)
        }
    }

    private fun artifactRead(params: JSONObject): JSONObject {
        requireRead()
        val id = params.optString("id", "")
        if (id.isBlank()) {
            throw ConnectorException(ConnectorErrors.INVALID_PARAMS, "id is required")
        }
        val offset = params.optInt("offset", 0)
        val limit = params.optInt("limit", 256 * 1024)
        val chunk = ConnectorArtifacts.read(id, offset, limit)
            ?: throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "Unknown artifact or invalid offset",
            )
        return JSONObject().apply {
            put("id", id)
            put("offset", offset)
            put("nextOffset", chunk.nextOffset)
            put("eof", chunk.eof)
            put("dataBase64", android.util.Base64.encodeToString(chunk.data, android.util.Base64.NO_WRAP))
        }
    }

    private fun requireRead() {
        if (!hasScope("read")) {
            throw ConnectorException(
                ConnectorErrors.CAPABILITY_DISABLED,
                "Read access is not granted by the token scopes",
            )
        }
    }

    private fun requireInput() {
        if (!ConnectorSettings.allowInput || !hasScope("input")) {
            throw ConnectorException(
                ConnectorErrors.CAPABILITY_DISABLED,
                "Input control is disabled on this device",
            )
        }
        val pkg = currentPackage()
        if (ConnectorInputPolicy.isBlocked(pkg, ConnectorSettings.inputBlockedPackages)) {
            throw ConnectorException(
                ConnectorErrors.FORBIDDEN,
                "Input is blocked for package $pkg",
                details = JSONObject().put("package", pkg),
            )
        }
    }

    private fun requireSnapshot(params: JSONObject) {
        if (!params.has("snapshotId")) {
            throw ConnectorException(
                ConnectorErrors.INVALID_PARAMS,
                "snapshotId is required; take a fresh ui.snapshot first",
            )
        }
        ConnectorSnapshot.requireFresh(params.optLong("snapshotId", -1))
    }

    private fun requireUnlocked() {
        if (ConnectorSettings.allowWhileLocked) return
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) {
            throw ConnectorException(
                ConnectorErrors.DEVICE_LOCKED,
                "Device is locked; unlock it or enable allow-while-locked",
                retryable = true,
            )
        }
    }

    private suspend fun approve(
        method: String,
        detail: String,
        grantKey: String = method,
        allowSession: Boolean = true,
    ) {
        val started = System.currentTimeMillis()
        val decision = ConnectorApprovals.request(context, method, detail, grantKey, allowSession)
        ConnectorAudit.logApproval(
            method,
            decision,
            System.currentTimeMillis() - started,
        )
        when (decision) {
            ConnectorApprovals.ALLOW, ConnectorApprovals.ALLOW_SESSION -> Unit
            ConnectorApprovals.DENY -> throw ConnectorException(
                ConnectorErrors.FORBIDDEN,
                "Denied by the device user",
            )
            ConnectorApprovals.CANCEL -> throw ConnectorException(
                ConnectorErrors.CANCELLED,
                "Approval cancelled",
                retryable = true,
            )
            else -> throw ConnectorException(
                ConnectorErrors.TIMEOUT,
                "Approval timed out",
                retryable = true,
            )
        }
    }

    private fun checkPoint(x: Int, y: Int) {
        val (width, height) = ConnectorSnapshot.screenSize()
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw ConnectorException(
                ConnectorErrors.INVALID_COORDINATES,
                "Point ($x,$y) is outside ${width}x$height",
            )
        }
    }

    private fun currentPackage(): String {
        val service = LldroidAccessibilityService.instance ?: return ""
        val root = service.rootInActiveWindow ?: return ""
        return try {
            root.packageName?.toString().orEmpty()
        } finally {
            root.recycle()
        }
    }

    private suspend fun capturePng(): ByteArray {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw ConnectorException(
                ConnectorErrors.UNSUPPORTED,
                "screen.capture requires Android 11 (API 30) or newer",
            )
        }
        val service = LldroidAccessibilityService.instance
            ?: throw ConnectorException(
                ConnectorErrors.ACCESSIBILITY_UNAVAILABLE,
                "Accessibility service is not connected",
                retryable = true,
            )
        val bitmap = withContext(Dispatchers.Main) {
            try {
                withTimeout(5000) {
                    suspendCancellableCoroutine<Bitmap> { cont ->
                        service.takeScreenshotBitmap { bmp ->
                            if (!cont.isActive) {
                                bmp?.recycle()
                                return@takeScreenshotBitmap
                            }
                            if (bmp != null) {
                                cont.resume(bmp)
                            } else {
                                cont.resumeWithException(
                                    ConnectorException(
                                        ConnectorErrors.INTERNAL,
                                        "Screenshot failed",
                                        retryable = true,
                                    ),
                                )
                            }
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                throw ConnectorException(
                    ConnectorErrors.TIMEOUT,
                    "Screenshot timed out",
                    retryable = true,
                )
            }
        }
        return try {
            ByteArrayOutputStream().use { out ->
                val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (!compressed) {
                    throw ConnectorException(
                        ConnectorErrors.INTERNAL,
                        "Failed to encode screenshot",
                        retryable = true,
                    )
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun runAction(block: ((Boolean) -> Unit) -> Unit): Boolean {
        return try {
            withContext(Dispatchers.Main) {
                withTimeout(10_000) {
                    suspendCancellableCoroutine { cont ->
                        val done = AtomicBoolean(false)
                        try {
                            block { ok ->
                                if (done.compareAndSet(false, true) && cont.isActive) {
                                    cont.resume(ok)
                                }
                            }
                        } catch (e: Exception) {
                            if (done.compareAndSet(false, true) && cont.isActive) {
                                cont.resumeWithException(e)
                            }
                        }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw ConnectorException(
                ConnectorErrors.TIMEOUT,
                "Action timed out",
                retryable = true,
            )
        } catch (e: ConnectorException) {
            throw e
        } catch (e: Exception) {
            Log.w("LLDroid", "connector action failed: ${e.message}")
            false
        }
    }

    private fun pressEnterNewline(): Boolean {
        val service = LldroidAccessibilityService.instance ?: return false
        val root = service.rootInActiveWindow ?: return false
        try {
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            try {
                if (!node.isEditable) return false
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        (node.text?.toString().orEmpty()) + "\n",
                    )
                }
                return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } finally {
                node.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private fun unauthorized(): ConnectorException =
        ConnectorException(
            ConnectorErrors.UNAUTHORIZED,
            "Authentication failed",
        )
}
