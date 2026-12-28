package com.lldroid.agent.debian

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Owns the on-device Debian installation. The base environment is ordinary
 * app data; PRoot runs as the app UID and only fakes root inside the guest.
 */
object DebianManager {
    private const val PROVISION_VERSION = 2
    private const val MAX_LOG = 512 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .build()

    private lateinit var appContext: Context
    private var installJob: kotlinx.coroutines.Job? = null

    private val _state = MutableStateFlow<DebianStatus>(DebianStatus.NotInstalled)
    val state: StateFlow<DebianStatus> = _state.asStateFlow()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        DebianPaths.init(appContext)
        DebianPaths.ensure()
        scope.launch { refresh(cleanStaging = true) }
    }

    fun isReady(): Boolean =
        ::appContext.isInitialized && readMarker() != null && File(DebianPaths.rootfs, "bin/bash").isFile

    fun applicationContext(): Context {
        check(::appContext.isInitialized) { "DebianManager.init was not called" }
        return appContext
    }

    fun abi(): DebianAbi? = DebianAbi.forDevice()

    fun pageSize(): Long = QemuRuntime.pageSize()

    /** Native PRoot path on 4 KB devices, qemu-user fallback on 16 KB devices. */
    fun pageSizeMode(): QemuRuntime.Mode = QemuRuntime.mode(
        context = if (::appContext.isInitialized) appContext else null,
        abi = abi(),
        pageSize = pageSize(),
    )

    /**
     * Null when the device page size is supported. The official Debian rootfs
     * is built for 4 KB pages, so 16 KB devices need the bundled qemu-user
     * runner; without it the guest glibc cannot be loaded at all.
     */
    fun pageSizeProblem(): String? {
        if (pageSizeMode() != QemuRuntime.Mode.UNSUPPORTED) return null
        val size = pageSize()
        val abi = abi()
        return when {
            abi == null -> "No supported ABI on this device"
            !abi.qemuUser ->
                "Debian requires 4 KB memory pages; ${abi.label} builds have no " +
                    "16 KB qemu fallback (this device uses $size bytes)."
            else ->
                "qemu-user fallback is not bundled for ${abi.androidAbi}; " +
                    "this device uses $size-byte pages. Reinstall the app."
        }
    }

    fun isPageSizeSupported(): Boolean = pageSizeProblem() == null
    fun install(force: Boolean = false) {
        if (installJob?.isActive == true) return
        val pageProblem = pageSizeProblem()
        if (pageProblem != null) {
            _state.value = DebianStatus.Failed(pageProblem)
            return
        }
        if (!force && isReady()) {
            scope.launch { refresh() }
            return
        }
        val abi = abi() ?: run {
            _state.value = DebianStatus.Failed("No supported ABI on this device")
            return
        }
        installJob = scope.launch {
            try {
                installInternal(abi, force)
            } catch (e: Throwable) {
                Log.w("LLDroid", "Debian install failed: ${e.message}")
                DebianPaths.staging.deleteRecursively()
                _state.value = DebianStatus.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun remove() {
        if (installJob?.isActive == true) return
        scope.launch {
            DebianPaths.rootfs.deleteRecursively()
            DebianPaths.staging.deleteRecursively()
            _state.value = DebianStatus.NotInstalled
        }
    }

    fun refresh(cleanStaging: Boolean = false) {
        scope.launch {
            if (cleanStaging && DebianPaths.marker.let { !it.isFile } && DebianPaths.staging.exists()) {
                DebianPaths.staging.deleteRecursively()
            }
            val marker = readMarker()
            if (marker == null || !File(DebianPaths.rootfs, "bin/bash").isFile) {
                _state.value = DebianStatus.NotInstalled
                return@launch
            }
            val abi = DebianAbi.entries.firstOrNull { it.androidAbi == marker.optString("abi") }
                ?: DebianAbi.forDevice()
                ?: return@launch
            val version = readDebianVersion().ifBlank { "Debian" }
            val size = withContext(Dispatchers.IO) { directorySize(DebianPaths.rootfs) }
            _state.value = DebianStatus.Ready(abi, version, size)
        }
    }

    /** Returns a human-readable report for Settings → Diagnostics. */
    suspend fun diagnostics(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val mode = pageSizeMode()
        val qemuLabel = when (mode) {
            QemuRuntime.Mode.NATIVE -> "native"
            QemuRuntime.Mode.QEMU -> "qemu-user fallback"
            QemuRuntime.Mode.UNSUPPORTED -> "unsupported"
        }
        sb.append("Pages: ${pageSize()} bytes ($qemuLabel)\n")
        if (mode == QemuRuntime.Mode.QEMU) {
            val abi = abi()
            val version = if (abi != null) QemuRuntime.version(appContext, abi) else null
            sb.append("qemu: ").append(version ?: "not available").append("\n\n")
        } else {
            sb.append("\n")
        }
        val version = DebianRuntime.prootVersion(appContext)
        sb.append("PRoot: exit=${version.exitCode}\n")
        sb.append(version.stdout.trim().ifBlank { version.stderr.trim() }).append("\n\n")
        if (!isReady()) {
            sb.append("Debian: not installed")
            return@withContext sb.toString()
        }
        for (cmd in listOf(
            "uname -a",
            "id",
            "cat /etc/debian_version",
            "sudo -n id",
            "ls -ld /workspace /sdcard",
        )) {
            val r = DebianRuntime.exec(
                appContext,
                ProotCommand.Spec(
                    abi = DebianAbi.forDevice() ?: return@withContext "unsupported ABI",
                    rootfs = DebianPaths.rootfs,
                    command = cmd,
                    cwd = "/workspace",
                ),
                timeoutMs = 60_000,
                maxChars = 32_000,
            )
            sb.append("$ $cmd\n")
            sb.append("exit=${r.exitCode}")
            if (r.timedOut) sb.append(" timed out")
            sb.append("\n")
            sb.append(r.stdout.trim()).append("\n")
            if (r.stderr.isNotBlank()) sb.append("stderr: ").append(r.stderr.trim()).append("\n")
            sb.append("\n")
        }
        sb.toString()
    }

    private suspend fun installInternal(abi: DebianAbi, force: Boolean) = withContext(Dispatchers.IO) {
        DebianPaths.ensure()
        if (isReady() && !force) {
            refresh()
            return@withContext
        }
        // Keep a working rootfs intact until the new one is fully downloaded,
        // verified, extracted and provisioned. Only then swap directories.
        if (force) {
            DebianPaths.staging.deleteRecursively()
            val oldBackup = File(DebianPaths.debianDir, "rootfs.old")
            if (oldBackup.exists()) oldBackup.deleteRecursively()
        }

        _state.value = DebianStatus.Installing(DebianStage.DOWNLOADING, 0f, "Подготовка…")
        val archive = download(abi)

        _state.value = DebianStatus.Installing(DebianStage.VERIFYING, 1f, "Проверка SHA-256…")
        val actual = sha256(archive)
        if (!actual.equals(abi.sha256, ignoreCase = true)) {
            archive.delete()
            throw IOException("SHA-256 mismatch: $actual")
        }

        _state.value = DebianStatus.Installing(DebianStage.EXTRACTING, 0f, "Распаковка…")
        DebianPaths.staging.deleteRecursively()
        DebianPaths.staging.mkdirs()
        TarExtractor.extract(archive, DebianPaths.staging) { entries, name ->
            if (entries % 1000 == 0) {
                _state.value = DebianStatus.Installing(
                    DebianStage.EXTRACTING,
                    null,
                    "Распаковка: $entries файлов${if (name.isNotBlank()) " ($name)" else ""}",
                )
            }
        }

        _state.value = DebianStatus.Installing(DebianStage.PROVISIONING, null, "apt-get update…")
        seedSudoGroup()
        val provision = provisionScript()
        resetInstallLog()
        val result = DebianRuntime.exec(
            appContext,
            ProotCommand.Spec(
                abi = abi,
                rootfs = DebianPaths.staging,
                command = provision,
                cwd = "/",
            ),
            timeoutMs = 10 * 60 * 1000L,
            maxChars = MAX_LOG,
            onOutput = { text, _ ->
                appendInstallLog(text)
            },
        )
        if (!result.ok) {
            throw IOException(
                "provision failed: exit=${result.exitCode}" +
                    (if (result.timedOut) " (timeout)" else "") +
                    "\n${result.stderr.takeLast(2000)}",
            )
        }

        writeMarker(abi)
        val backup = File(DebianPaths.debianDir, "rootfs.old")
        if (backup.exists()) backup.deleteRecursively()
        val hadRootfs = DebianPaths.rootfs.exists()
        if (hadRootfs && !DebianPaths.rootfs.renameTo(backup)) {
            throw IOException("cannot move current rootfs aside")
        }
        if (!DebianPaths.staging.renameTo(DebianPaths.rootfs)) {
            if (hadRootfs && backup.exists()) backup.renameTo(DebianPaths.rootfs)
            throw IOException("cannot rename rootfs staging directory")
        }
        backup.deleteRecursively()
        archive.delete()
        _state.value = DebianStatus.Ready(abi, readDebianVersion(), directorySize(DebianPaths.rootfs))
    }

    private fun download(abi: DebianAbi): File {
        val target = DebianPaths.tarball(abi)
        if (target.isFile && target.length() == abi.bytes && sha256(target).equals(abi.sha256, true)) {
            _state.value = DebianStatus.Installing(
                DebianStage.DOWNLOADING,
                1f,
                "Используем скачанный образ…",
            )
            return target
        }
        target.delete()
        val part = File(target.parentFile, "${target.name}.part")
        part.delete()
        val request = Request.Builder().url(abi.url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("empty response")
            val total = body.contentLength().takeIf { it > 0 } ?: abi.bytes
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            var lastProgress = 0f
            body.byteStream().use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        written += read
                        val progress = (written.toFloat() / total).coerceIn(0f, 1f)
                        if (progress - lastProgress >= 0.01f || written == total) {
                            lastProgress = progress
                            _state.value = DebianStatus.Installing(
                                DebianStage.DOWNLOADING,
                                progress,
                                "Скачивание: ${written / 1024 / 1024} МБ" +
                                    " / ${total / 1024 / 1024} МБ",
                            )
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(abi.sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("SHA-256 mismatch: $actual")
            }
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("cannot rename downloaded rootfs")
        }
        return target
    }

    private fun provisionScript(): String {
        return """
            set -eu
            export DEBIAN_FRONTEND=noninteractive
            apt-get update
            apt-get install -y --no-install-recommends sudo
            mkdir -p /etc/sudoers.d
            printf '%s\n' 'ALL ALL=(ALL:ALL) NOPASSWD: ALL' > /etc/sudoers.d/90-lldroid
            chmod 0440 /etc/sudoers.d/90-lldroid
            sudo -n id
        """.trimIndent()
    }

    private fun seedSudoGroup() {
        val group = File(DebianPaths.staging, "etc/group")
        if (group.isFile) {
            val text = group.readText()
            if (!text.lineSequence().any { it.startsWith("sudo:") }) {
                group.appendText(if (text.endsWith("\n") || text.isEmpty()) "" else "\n")
                group.appendText("sudo:x:27:\n")
            }
        }
        val gshadow = File(DebianPaths.staging, "etc/gshadow")
        if (gshadow.isFile) {
            val text = gshadow.readText()
            if (!text.lineSequence().any { it.startsWith("sudo:") }) {
                gshadow.appendText(if (text.endsWith("\n") || text.isEmpty()) "" else "\n")
                gshadow.appendText("sudo:!::\n")
            }
        }
    }

    private val installLogLock = Any()
    private val installLogBuffer = StringBuilder()

    private fun resetInstallLog() {
        synchronized(installLogLock) {
            installLogBuffer.setLength(0)
            try {
                DebianPaths.installLog.writeText("", Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    private fun appendInstallLog(text: String) {
        if (text.isEmpty()) return
        synchronized(installLogLock) {
            try {
                installLogBuffer.append(text)
                val file = DebianPaths.installLog
                if (installLogBuffer.length <= MAX_LOG) {
                    file.appendText(text, Charsets.UTF_8)
                } else {
                    installLogBuffer.delete(0, installLogBuffer.length - MAX_LOG)
                    file.writeText(installLogBuffer.toString(), Charsets.UTF_8)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun writeMarker(abi: DebianAbi) {
        val marker = JSONObject()
            .put("abi", abi.androidAbi)
            .put("baseCommit", abi.commit)
            .put("baseSha256", abi.sha256)
            .put("provisionVersion", PROVISION_VERSION)
            .put("installedAt", System.currentTimeMillis())
            .put("debianVersion", readDebianVersionFrom(DebianPaths.staging))
        val out = File(DebianPaths.staging, ".lldroid-base.json")
        out.parentFile?.mkdirs()
        out.writeText(marker.toString(2), Charsets.UTF_8)
    }

    private fun readMarker(): JSONObject? {
        return try {
            val marker = DebianPaths.marker
            if (!marker.isFile) null else JSONObject(marker.readText())
        } catch (_: Throwable) {
            null
        }
    }

    private fun readDebianVersion(): String = readDebianVersionFrom(DebianPaths.rootfs)

    private fun readDebianVersionFrom(rootfs: File): String {
        return try {
            File(rootfs, "etc/debian_version").readText().trim()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun directorySize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue
                when {
                    child.isDirectory -> stack.add(child)
                    child.isFile -> total += child.length()
                }
            }
        }
        return total
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
