package com.lldroid.agent.debian

import android.content.Context
import java.io.File

/** Fixed on-disk layout of the embedded Debian environment. */
object DebianPaths {
    private lateinit var appContext: Context

    @Volatile private var initialized = false

    fun init(context: Context) {
        if (!initialized) {
            appContext = context.applicationContext
            initialized = true
        }
    }

    private val context: Context
        get() {
            check(initialized) { "DebianPaths.init(context) was not called" }
            return appContext
        }

    val linuxDir: File get() = File(context.filesDir, "linux")
    val debianDir: File get() = File(linuxDir, "debian")
    val rootfs: File get() = File(debianDir, "rootfs")
    val staging: File get() = File(debianDir, "rootfs.tmp")
    val libDir: File get() = File(linuxDir, "lib")
    val workspace: File get() = File(context.filesDir, "workspace")
    val prootTmp: File get() = File(context.cacheDir, "proot-tmp")
    val runDir: File get() = File(linuxDir, "run")
    val bridgeAudit: File get() = File(linuxDir, "bridge-audit.log")
    val installLog: File get() = File(linuxDir, "install.log")
    val terminalDir: File get() = File(context.filesDir, "terminal")
    val marker: File get() = File(rootfs, ".lldroid-base.json")

    fun tarball(abi: DebianAbi): File =
        File(context.cacheDir, "debian-rootfs-${abi.androidAbi}.tar.gz")

    fun ensure() {
        linuxDir.mkdirs()
        debianDir.mkdirs()
        libDir.mkdirs()
        workspace.mkdirs()
        prootTmp.mkdirs()
        runDir.mkdirs()
        terminalDir.mkdirs()
    }
}
