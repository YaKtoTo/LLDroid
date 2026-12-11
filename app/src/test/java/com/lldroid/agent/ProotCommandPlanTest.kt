package com.lldroid.agent

import com.lldroid.agent.debian.ProotCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProotCommandPlanTest {
    private fun plan(qemu: String? = null) = ProotCommand.Plan(
        proot = "/data/app/lib/libproot.so",
        loader = "/data/app/lib/libproot_loader.so",
        rootfs = "/data/user/0/com.lldroid.agent/files/linux/debian/rootfs",
        workspace = "/data/user/0/com.lldroid.agent/files/workspace",
        cwd = "/workspace",
        command = "uname -a",
        qemu = qemu,
        libraryDir = "/data/app/lib",
        libDir = "/data/user/0/com.lldroid.agent/files/linux/lib",
        prootTmp = "/data/user/0/com.lldroid.agent/cache/proot-tmp",
    )

    @Test
    fun nativePlanHasNoQemuRunner() {
        val args = plan().arguments()
        assertFalse(args.contains("-q"))
        assertFalse(args.any { it.startsWith("PROOT_FORCE_FOREIGN_BINARY=") })
        assertFalse(args.contains("LLDROID_SUDO_DIRECT=1"))
        assertTrue(args.contains("--link2symlink"))
        assertTrue(args.contains("--sysvipc"))
        assertTrue(args.contains("--kill-on-exit"))
        assertTrue(args.contains("/storage/emulated/0:/sdcard"))
        assertEquals("uname -a", args.takeLast(1).single())
        assertEquals("/bin/bash", args[args.size - 3])
        assertEquals("-lc", args[args.size - 2])
    }

    @Test
    fun qemuPlanUsesRunnerAndDirectSudo() {
        val args = plan("/data/app/lib/libqemu-user.so").arguments()
        val index = args.indexOf("-q")
        assertTrue(index > 0)
        assertEquals("/data/app/lib/libqemu-user.so", args[index + 1])
        assertTrue(args.contains("LLDROID_SUDO_DIRECT=1"))
        assertTrue(args.contains("LLDROID_QEMU=1"))
    }

    @Test
    fun mountsKeepL2sAndSelfBind() {
        val rootfs = "/rootfs"
        val args = plan().copy(rootfs = rootfs).arguments()
        assertTrue(args.contains("$rootfs/.l2s:$rootfs/.l2s"))
        assertTrue(args.contains("$rootfs/tmp:/dev/shm"))
        assertTrue(args.contains("/data/user/0/com.lldroid.agent/files/workspace:/workspace"))
    }

    @Test
    fun environmentNeverDisablesSeccomp() {
        val env = plan().environment()
        assertFalse(env.containsKey("PROOT_NO_SECCOMP"))
        assertEquals("/data/app/lib/libproot_loader.so", env["PROOT_LOADER"])
        assertEquals("/data/user/0/com.lldroid.agent/cache/proot-tmp", env["PROOT_TMP_DIR"])
        assertEquals(
            "/data/user/0/com.lldroid.agent/files/linux/lib:/data/app/lib",
            env["LD_LIBRARY_PATH"],
        )
        assertFalse(env.containsKey("PROOT_FORCE_FOREIGN_BINARY"))
    }

    @Test
    fun qemuEnvironmentForcesForeignBinary() {
        val env = plan("/data/app/lib/libqemu-user.so").environment()
        assertEquals("1", env["PROOT_FORCE_FOREIGN_BINARY"])
        assertFalse(env.containsKey("PROOT_NO_SECCOMP"))
    }
}
