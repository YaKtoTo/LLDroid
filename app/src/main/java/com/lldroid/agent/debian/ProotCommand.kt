package com.lldroid.agent.debian

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.system.Os
import java.io.File
import java.net.Inet4Address
import java.nio.charset.StandardCharsets

/**
 * Builds the PRoot command line and prepares host-side files for a Debian run.
 *
 * PRoot itself and its loader must be executed from nativeLibraryDir (Android
 * W^X). Guest binaries are loaded by PROOT_LOADER, so they never hit
 * execute_no_trans on app_data_file.
 */
object ProotCommand {
    private const val DEFAULT_PATH =
        "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    data class Spec(
        val abi: DebianAbi,
        val rootfs: File,
        val workspace: File = DebianPaths.workspace,
        val command: String,
        val cwd: String = "/workspace",
        val extraEnv: Map<String, String> = emptyMap(),
    )

    fun processBuilder(context: Context, spec: Spec): ProcessBuilder {
        DebianPaths.ensure()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot_loader.so")
        require(proot.isFile) { "libproot.so is missing from nativeLibraryDir" }
        require(loader.isFile) { "libproot_loader.so is missing from nativeLibraryDir" }

        stageLibraries(context)
        prepareRootfs(context, spec.rootfs)
        writeResolvConf(context, spec.rootfs)

        val rootfs = spec.rootfs.absolutePath
        val args = mutableListOf(
            proot.absolutePath,
            "-0",
            "-r", rootfs,
            "-w", spec.cwd,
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
            "-b", "${spec.workspace.absolutePath}:/workspace",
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
        for ((key, value) in spec.extraEnv) {
            args += "$key=$value"
        }
        args += listOf("/bin/bash", "-lc", spec.command)

        val pb = ProcessBuilder(args)
        pb.directory(spec.rootfs)
        pb.redirectErrorStream(false)
        val env = pb.environment()
        // PRoot must not see PROOT_NO_SECCOMP: any value disables seccomp and
        // breaks apt's rename() emulation.
        env.remove("PROOT_NO_SECCOMP")
        env["LD_LIBRARY_PATH"] = "${DebianPaths.libDir.absolutePath}:${nativeDir.absolutePath}"
        env["PROOT_LOADER"] = loader.absolutePath
        env["PROOT_TMP_DIR"] = DebianPaths.prootTmp.absolutePath
        env["PROOT_L2S_DIR"] = File(spec.rootfs, ".l2s").absolutePath
        return pb
    }

    private fun stageSharedLibraries(nativeDir: File) {
        copyLibrary(File(nativeDir, "libtalloc.so"), File(DebianPaths.libDir, "libtalloc.so.2"))
        copyLibrary(
            File(nativeDir, "libandroid-shmem.so"),
            File(DebianPaths.libDir, "libandroid-shmem.so"),
        )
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
        if (!target.isFile || target.length() != source.length()) {
            source.copyTo(target, overwrite = true)
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
        target.setWritable(false, false)
    }

    private fun prepareRootfs(context: Context, rootfs: File) {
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
        installGuestHelpers(context, rootfs)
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
                context.assets.open(asset).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                Os.chmod(target.absolutePath, 0x1ED) // 0755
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
        hosts.parentFile?.mkdirs()
        hosts.writeText(
            "127.0.0.1 localhost.localdomain localhost\n" +
                "::1 localhost.localdomain localhost ip6-localhost ip6-loopback\n",
            StandardCharsets.UTF_8,
        )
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
        resolv.parentFile?.mkdirs()
        resolv.writeText(
            servers.joinToString("") { "nameserver $it\n" },
            StandardCharsets.UTF_8,
        )
    }

    private fun writeIfMissing(file: File, content: String) {
        if (!file.isFile) {
            file.parentFile?.mkdirs()
            file.writeText(content, StandardCharsets.UTF_8)
        }
    }
}
