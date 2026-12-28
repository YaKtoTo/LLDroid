package com.lldroid.agent.debian

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.lldroid.agent.pid
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * qemu-user fallback for Android devices with 16 KB memory pages.
 *
 * The official Debian rootfs is built for 4 KB pages: its glibc dynamic
 * loader maps shared libraries at 4 KB alignment and refuses to start on a
 * 16 KB kernel ("ELF load command address/offset not page-aligned"). PRoot
 * cannot fix that because the guest linker itself performs the mapping.
 *
 * qemu-user implements its own ELF loader and reports the guest page size
 * (4096) through AT_PAGESZ, so a 4 KB Debian userland runs unchanged on top
 * of it. PRoot supports this mode with `-q <qemu>`: guest `execve` calls are
 * rewritten to `qemu -0 <argv0> <program>`, and qemu translates guest
 * syscalls back to the host through PRoot.
 *
 * The emulator binary and its bionic shared libraries are shipped as 16 KB
 * aligned Termux builds (see tools/fetch_debian_runtime.py). Android only
 * extracts `lib*.so` files from jniLibs, so the executable is packaged as
 * `libqemu-user.so` in nativeLibraryDir. Its shared libraries keep their
 * SONAME file names and are staged into filesDir/linux/lib (which is already
 * on LD_LIBRARY_PATH for PRoot).
 */
object QemuRuntime {
    /** Native page size of the current Android device. */
    const val PAGE_SIZE_4K: Long = 4096L

    /** How the Debian runtime is started on this device. */
    enum class Mode {
        /** Regular PRoot path (4 KB pages). */
        NATIVE,

        /** PRoot with the bundled qemu-user runner (16 KB pages). */
        QEMU,

        /** Page size is not supported by this build. */
        UNSUPPORTED,
    }

    /** Name of the executable inside jniLibs/nativeLibraryDir. */
    const val BINARY_NAME: String = "libqemu-user.so"

    private const val DEPS_VERSION = 1
    private const val ASSET_ROOT = "debian/qemu"

    /** Device page size in bytes; falls back to 4 KB when sysconf is unavailable. */
    fun pageSize(): Long = try {
        Os.sysconf(OsConstants._SC_PAGESIZE).takeIf { it > 0 } ?: PAGE_SIZE_4K
    } catch (_: Throwable) {
        PAGE_SIZE_4K
    }

    /** Resolves the runtime mode from the device page size and bundled binaries. */
    fun mode(
        context: Context?,
        abi: DebianAbi?,
        pageSize: Long = pageSize(),
    ): Mode {
        if (pageSize <= PAGE_SIZE_4K) return Mode.NATIVE
        if (abi == null || !abi.qemuUser || context == null) return Mode.UNSUPPORTED
        return if (isBundled(context, abi)) Mode.QEMU else Mode.UNSUPPORTED
    }

    /**
     * True when the regular PRoot path cannot work and the qemu runner must be
     * used. 4 KB devices keep the unchanged, faster path.
     */
    fun requiresQemu(pageSize: Long = pageSize()): Boolean = pageSize > PAGE_SIZE_4K

    fun isSupported(abi: DebianAbi): Boolean = abi.qemuUser

    fun binary(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)

    fun assetsDir(abi: DebianAbi): String = "$ASSET_ROOT/${abi.androidAbi}"

    /** SONAME-named libraries shipped as assets for [abi]. */
    fun bundledLibraries(context: Context, abi: DebianAbi): List<String> {
        if (!abi.qemuUser) return emptyList()
        return try {
            context.assets.list(assetsDir(abi))
                ?.filter { it.contains(".so") && !it.endsWith(".json") }
                ?.sorted()
                ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** True when qemu and its libraries are packaged in this build for [abi]. */
    fun isBundled(context: Context, abi: DebianAbi): Boolean {
        if (!abi.qemuUser) return false
        if (!binary(context).isFile) return false
        return bundledLibraries(context, abi).isNotEmpty()
    }

    /**
     * Ensures the qemu executable and its shared libraries are ready and
     * returns the executable. Throws [IllegalStateException] with a readable
     * message when the fallback is not available for this build/ABI.
     */
    fun prepare(context: Context, abi: DebianAbi): File {
        check(abi.qemuUser) {
            "qemu-user fallback is not bundled for ${abi.androidAbi}"
        }
        val executable = binary(context)
        check(executable.isFile) {
            "qemu binary is missing from nativeLibraryDir; reinstall the app"
        }
        val libraries = bundledLibraries(context, abi)
        check(libraries.isNotEmpty()) {
            "qemu libraries are missing from the APK assets for ${abi.androidAbi}"
        }
        stageLibraries(context, abi, libraries)
        return executable
    }

    /** Version banner of the bundled qemu, or null when it cannot be started. */
    fun version(context: Context, abi: DebianAbi): String? {
        val executable = binary(context)
        if (!executable.isFile || !abi.qemuUser) return null
        return try {
            val builder = ProcessBuilder(executable.absolutePath, "-version")
            builder.redirectErrorStream(true)
            builder.environment()["LD_LIBRARY_PATH"] =
                "${DebianPaths.libDir.absolutePath}:${context.applicationInfo.nativeLibraryDir}"
            val process = builder.start()
            val pid = runCatching { process.pid().toInt() }.getOrDefault(-1)
            val buffer = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().use { r ->
                        val chars = CharArray(1024)
                        while (buffer.length < 8_000) {
                            val n = r.read(chars)
                            if (n <= 0) break
                            synchronized(buffer) {
                                buffer.append(chars, 0, minOf(n, 8_000 - buffer.length))
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true }
            reader.start()
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                if (pid > 0) runCatching { com.lldroid.agent.ProcessTree.killTree(pid) }
                process.destroyForcibly()
            }
            reader.join(1_000)
            val text = synchronized(buffer) { buffer.toString() }
            if (!finished) return null
            text.lineSequence().firstOrNull { it.contains("version", ignoreCase = true) }
                ?.trim()
                ?: text.trim().ifBlank { null }
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    private fun stageLibraries(context: Context, abi: DebianAbi, libraries: List<String>) {
        DebianPaths.ensure()
        val stamp = depsStamp(context, abi)
        val marker = depsMarker(abi)
        val missing = libraries.any { !File(DebianPaths.libDir, it).isFile }
        if (marker.readTextOrEmpty() == stamp && !missing) return

        for (name in libraries) {
            val target = File(DebianPaths.libDir, name)
            val asset = "${assetsDir(abi)}/$name"
            val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
            try {
                context.assets.open(asset).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                // Some names (libandroid-shmem.so) are also staged for PRoot and
                // are read-only; rename replaces the directory entry atomically.
                if (!tmp.renameTo(target)) {
                    if (target.exists() && !target.delete()) {
                        throw IllegalStateException("cannot replace existing file")
                    }
                    if (!tmp.renameTo(target)) {
                        context.assets.open(asset).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            } catch (e: Throwable) {
                throw IllegalStateException("cannot extract qemu library $name: ${e.message}", e)
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
        marker.writeText(stamp, Charsets.UTF_8)
    }

    private fun depsStamp(context: Context, abi: DebianAbi): String {
        val updatedAt = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (_: Throwable) {
            0L
        }
        return "${abi.androidAbi}:$DEPS_VERSION:$updatedAt"
    }

    private fun depsMarker(abi: DebianAbi): File =
        File(DebianPaths.libDir, ".qemu-deps-${abi.androidAbi}")

    private fun File.readTextOrEmpty(): String = try {
        if (isFile) readText().trim() else ""
    } catch (_: Throwable) {
        ""
    }
}
