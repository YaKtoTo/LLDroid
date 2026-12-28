package com.lldroid.agent.debian

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.system.Os
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.nio.charset.StandardCharsets

/**
 * Builds the PRoot command line and prepares host-side files for a Debian run.
 *
 * PRoot itself and its loader must be executed from nativeLibraryDir (Android
 * W^X). Guest binaries are loaded by PROOT_LOADER, so they never hit
 * execute_no_trans on app_data_file.
 *
 * On 16 KB page-size devices the guest glibc cannot be loaded by the kernel /
 * guest dynamic loader, so PRoot is started in qemu mode (`-q`): every guest
 * exec goes through the bundled qemu-user binary instead. See [QemuRuntime].
 */
object ProotCommand {
    private const val DEFAULT_PATH =
        "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    /** Guest apt configuration used only when the qemu runner is active. */
    private const val APT_QEMU_CONF = "APT::Sandbox::User \"root\";\n"

    /** Serializes staging of shared libraries across concurrent Debian runs. */
    private val LIBRARY_LOCK = Any()

    data class Spec(
        val abi: DebianAbi,
        val rootfs: File,
        val workspace: File = DebianPaths.workspace,
        val command: String,
        val cwd: String = "/workspace",
        val extraEnv: Map<String, String> = emptyMap(),
    )

    /**
     * Fully resolved PRoot invocation. Kept free of Android types so the
     * argument/env contract can be unit-tested on the JVM.
     */
    data class Plan(
        val proot: String,
        val loader: String,
        val rootfs: String,
        val workspace: String,
        val cwd: String,
        val command: String,
        val qemu: String? = null,
        val libraryDir: String = "",
        val libDir: String = "",
        val prootTmp: String = "",
        val extraEnv: Map<String, String> = emptyMap(),
    ) {
        val usesQemu: Boolean get() = qemu != null

        fun arguments(): List<String> {
            val args = mutableListOf(
                proot,
                "-0",
                "-r", rootfs,
                "-w", cwd,
                "--link2symlink",
                "--sysvipc",
                "--kill-on-exit",
                "-b", "/dev",
                "-b", "/dev/urandom:/dev/random",
                "-b", "/proc",
                "-b", "/sys",
                "-b", "$rootfs/.l2s:$rootfs/.l2s",
                "-b", "$rootfs/tmp:/dev/shm",
                "-b", "$rootfs/sys/.empty:/sys/fs/selinux",
                "-b", "$rootfs/proc/.loadavg:/proc/loadavg",
                "-b", "$rootfs/proc/.stat:/proc/stat",
                "-b", "$rootfs/proc/.uptime:/proc/uptime",
                "-b", "$rootfs/proc/.version:/proc/version",
                "-b", "$rootfs/proc/.vmstat:/proc/vmstat",
                "-b", "/storage",
                "-b", "/storage/emulated/0:/sdcard",
                "-b", "$workspace:/workspace",
            )
            qemu?.let {
                args += "-q"
                args += it
            }
            args += listOf(
                "/usr/bin/env",
                "-i",
                "HOME=/root",
                "USER=root",
                "LOGNAME=root",
                "SHELL=/bin/bash",
                "LANG=C.UTF-8",
                "LC_ALL=C.UTF-8",
                "TERM=dumb",
                "TMPDIR=/tmp",
                "TZ=UTC",
                "DEBIAN_FRONTEND=noninteractive",
                "APT_LISTCHANGES_FRONTEND=none",
                "PATH=$DEFAULT_PATH",
            )
            if (usesQemu) {
                // The guest is already fake root; real sudo cannot switch ids
                // under qemu, so the wrapper executes commands directly.
                args += "LLDROID_SUDO_DIRECT=1"
                args += "LLDROID_QEMU=1"
            }
            for ((key, value) in extraEnv) {
                args += "$key=$value"
            }
            args += listOf("/bin/bash", "-lc", command)
            return args
        }

        fun environment(): Map<String, String> = buildMap {
            // PRoot must not see PROOT_NO_SECCOMP: any value disables seccomp
            // and breaks apt's rename() emulation.
            put("LD_LIBRARY_PATH", listOf(libDir, libraryDir).filter { it.isNotEmpty() }.joinToString(":"))
            put("PROOT_LOADER", loader)
            put("PROOT_TMP_DIR", prootTmp)
            put("PROOT_L2S_DIR", "$rootfs/.l2s")
            if (usesQemu) {
                // Guest binaries are the host architecture on arm64/x86_64;
                // PRoot would otherwise treat them as native "mixed mode"
                // programs and skip qemu.
                put("PROOT_FORCE_FOREIGN_BINARY", "1")
            }
        }
    }

    fun processBuilder(context: Context, spec: Spec): ProcessBuilder {
        DebianPaths.ensure()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot_loader.so")
        require(proot.isFile) { "libproot.so is missing from nativeLibraryDir" }
        require(loader.isFile) { "libproot_loader.so is missing from nativeLibraryDir" }

        // PRoot's own libraries are staged first: libandroid-shmem.so is shared
        // with the qemu runtime and must not be overwritten later.
        stageLibraries(context)
        val qemu = if (QemuRuntime.requiresQemu()) {
            QemuRuntime.prepare(context, spec.abi)
        } else {
            null
        }
        prepareRootfs(context, spec.rootfs, spec.abi)
        writeResolvConf(context, spec.rootfs)

        val plan = Plan(
            proot = proot.absolutePath,
            loader = loader.absolutePath,
            rootfs = spec.rootfs.absolutePath,
            workspace = spec.workspace.absolutePath,
            cwd = spec.cwd,
            command = spec.command,
            qemu = qemu?.absolutePath,
            libraryDir = nativeDir.absolutePath,
            libDir = DebianPaths.libDir.absolutePath,
            prootTmp = DebianPaths.prootTmp.absolutePath,
            extraEnv = spec.extraEnv,
        )

        val pb = ProcessBuilder(plan.arguments())
        pb.directory(spec.rootfs)
        pb.redirectErrorStream(false)
        val env = pb.environment()
        env.remove("PROOT_NO_SECCOMP")
        env.putAll(plan.environment())
        return pb
    }

    private fun stageSharedLibraries(nativeDir: File) {
        synchronized(LIBRARY_LOCK) {
            copyLibrary(File(nativeDir, "libtalloc.so"), File(DebianPaths.libDir, "libtalloc.so.2"))
            copyLibrary(
                File(nativeDir, "libandroid-shmem.so"),
                File(DebianPaths.libDir, "libandroid-shmem.so"),
            )
        }
    }

    /** Copies PRoot's shared libraries into an app-owned staging directory. */
    fun stageLibraries(context: Context) {
        DebianPaths.ensure()
        stageSharedLibraries(File(context.applicationInfo.nativeLibraryDir))
    }

    private fun copyLibrary(source: File, target: File) {
        if (!source.isFile) {
            throw IllegalStateException("Missing native runtime library: ${source.name}")
        }
        target.parentFile?.mkdirs()
        if (target.isFile && sameContent(source, target)) {
            applyLibraryPermissions(target)
            return
        }
        val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            source.inputStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            if (tmp.length() != source.length()) {
                throw IOException("short copy for ${source.name}")
            }
            applyLibraryPermissions(tmp)
            // Staged libraries are read-only; unlink the old name before rename.
            if (target.exists() && !target.delete()) {
                throw IllegalStateException("Cannot replace native runtime library: ${target.name}")
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                source.copyTo(target, overwrite = true)
                applyLibraryPermissions(target)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        applyLibraryPermissions(target)
    }

    private fun sameContent(a: File, b: File): Boolean {
        if (!b.isFile || a.length() != b.length()) return false
        return try {
            var equal = true
            a.inputStream().buffered().use { ia ->
                b.inputStream().buffered().use { ib ->
                    val ba = ByteArray(8192)
                    val bb = ByteArray(8192)
                    loop@ while (equal) {
                        val ra = ia.read(ba)
                        val rb = ib.read(bb)
                        if (ra != rb) {
                            equal = false
                            break@loop
                        }
                        if (ra <= 0) break@loop
                        for (i in 0 until ra) {
                            if (ba[i] != bb[i]) {
                                equal = false
                                break@loop
                            }
                        }
                    }
                }
            }
            equal
        } catch (_: Throwable) {
            false
        }
    }

    private fun applyLibraryPermissions(file: File) {
        file.setReadable(true, false)
        file.setExecutable(true, false)
        file.setWritable(false, false)
    }

    @Synchronized
    private fun prepareRootfs(context: Context, rootfs: File, abi: DebianAbi) {
        File(rootfs, ".l2s").mkdirs()
        File(rootfs, "tmp").mkdirs()
        File(rootfs, "dev").mkdirs()
        File(rootfs, "proc").mkdirs()
        File(rootfs, "sys/.empty").mkdirs()
        try {
            Os.chmod(File(rootfs, "tmp").absolutePath, 0x3FF) // 01777
        } catch (_: Throwable) {
            // Best effort; PRoot fakes root but the host app UID still needs write.
            File(rootfs, "tmp").setWritable(true, false)
        }
        writeFakeProc(rootfs)
        writeHosts(rootfs)
        configureApt(rootfs, abi)
        installGuestHelpers(context, rootfs)
    }

    /**
     * Under qemu the guest cannot drop privileges (setgroups/seteuid are not
     * emulated by PRoot for the emulator process), so apt's `_apt` sandbox
     * would fail. Run apt's methods as root inside the fake-root environment.
     */
    private fun configureApt(rootfs: File, abi: DebianAbi) {
        val confDir = File(rootfs, "etc/apt/apt.conf.d")
        val target = File(confDir, "99lldroid-qemu")
        if (abi.qemuUser && QemuRuntime.requiresQemu()) {
            confDir.mkdirs()
            if (!target.isFile || target.readText() != APT_QEMU_CONF) {
                atomicReplace(target, APT_QEMU_CONF.toByteArray(StandardCharsets.UTF_8))
            }
        } else if (target.isFile) {
            target.delete()
        }
    }

    private fun installGuestHelpers(context: Context, rootfs: File) {
        val bin = File(rootfs, "usr/local/bin")
        bin.mkdirs()
        val helpers = mapOf(
            "debian/lldroid-priv.sh" to "lldroid-priv",
            "debian/sudo.sh" to "sudo",
        )
        for ((asset, name) in helpers) {
            val target = File(bin, name)
            try {
                val bytes = context.assets.open(asset).use { it.readBytes() }
                if (target.isFile && target.length() == bytes.size.toLong() &&
                    target.readBytes().contentEquals(bytes)
                ) {
                    try {
                        Os.chmod(target.absolutePath, 0x1ED)
                    } catch (_: Throwable) {
                    }
                    continue
                }
                atomicReplace(target, bytes, mode = 0x1ED) // 0755
            } catch (e: Throwable) {
                android.util.Log.w("LLDroid", "cannot install $name helper: ${e.message}")
            }
        }
    }

    private fun writeFakeProc(rootfs: File) {
        val proc = File(rootfs, "proc")
        writeIfMissing(File(proc, ".loadavg"), "0.00 0.00 0.00 1/1 1\n")
        writeIfMissing(
            File(proc, ".stat"),
            "cpu  0 0 0 0 0 0 0 0 0 0\n" +
                "cpu0 0 0 0 0 0 0 0 0 0 0\n" +
                "ctxt 0\nbtime 0\nprocesses 1\nprocs_running 1\nprocs_blocked 0\n",
        )
        writeIfMissing(File(proc, ".uptime"), "1.00 1.00\n")
        writeIfMissing(
            File(proc, ".version"),
            "Linux version 6.2.1-PRoot-Distro (proot@termux) #1 SMP PREEMPT_DYNAMIC\n",
        )
        writeIfMissing(File(proc, ".vmstat"), "nr_free_pages 1\n")
    }

    private fun writeHosts(rootfs: File) {
        val hosts = File(rootfs, "etc/hosts")
        val content =
            "127.0.0.1 localhost.localdomain localhost\n" +
                "::1 localhost.localdomain localhost ip6-localhost ip6-loopback\n"
        if (!hosts.isFile || hosts.readText(StandardCharsets.UTF_8) != content) {
            atomicReplace(hosts, content.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun writeResolvConf(context: Context, rootfs: File) {
        val servers = mutableListOf<String>()
        try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val lp: LinkProperties? = cm?.getLinkProperties(cm.activeNetwork)
            lp?.dnsServers
                ?.filterIsInstance<Inet4Address>()
                ?.mapNotNull { it.hostAddress }
                ?.forEach { if (it !in servers) servers += it }
        } catch (_: Throwable) {
            // Fall through to public resolvers.
        }
        for (fallback in listOf("8.8.8.8", "1.1.1.1")) {
            if (fallback !in servers) servers += fallback
        }
        val resolv = File(rootfs, "etc/resolv.conf")
        val content = servers.joinToString("") { "nameserver $it\n" }
        if (!resolv.isFile || resolv.readText(StandardCharsets.UTF_8) != content) {
            atomicReplace(resolv, content.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun writeIfMissing(file: File, content: String) {
        if (!file.isFile) {
            atomicReplace(file, content.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun atomicReplace(target: File, bytes: ByteArray, mode: Int? = null) {
        target.parentFile?.mkdirs()
        val tmp = File(
            target.parentFile,
            ".${target.name}.${System.nanoTime()}.${Thread.currentThread().id}.tmp",
        )
        try {
            tmp.writeBytes(bytes)
            if (mode != null) {
                try {
                    Os.chmod(tmp.absolutePath, mode)
                } catch (_: Throwable) {
                }
            }
            try {
                Os.rename(tmp.absolutePath, target.absolutePath)
            } catch (_: Throwable) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    throw IOException("cannot replace ${target.absolutePath}")
                }
                if (mode != null) {
                    try {
                        Os.chmod(target.absolutePath, mode)
                    } catch (_: Throwable) {
                    }
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
