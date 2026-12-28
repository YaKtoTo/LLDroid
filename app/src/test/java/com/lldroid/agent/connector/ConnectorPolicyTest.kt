package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorPolicyTest {
    @Test
    fun blocksDangerousShellCommands() {
        listOf(
            "su -c id",
            "rm -rf /",
            "rm -rf /storage/emulated/0/DCIM",
            "rm\${IFS}-rf\${IFS}/",
            "chmod 777 /data/local/tmp/x",
            "dd if=/dev/zero of=/dev/block/sda",
            "pm uninstall com.example.app",
            "settings put secure accessibility_enabled 0",
            ":(){ :|:& };:",
        ).forEach { command ->
            val error = assertThrows(ConnectorException::class.java) {
                ConnectorPolicy.validateShellCommand(command)
            }
            assertEquals(ConnectorErrors.FORBIDDEN, error.code)
        }
    }

    @Test
    fun allowsPlainDiagnostics() {
        ConnectorPolicy.validateShellCommand("getprop ro.build.version.release")
        ConnectorPolicy.validateShellCommand("ls -la /sdcard/Download")
    }

    @Test
    fun rejectsEmptyShellCommand() {
        val error = assertThrows(ConnectorException::class.java) {
            ConnectorPolicy.validateShellCommand("   ")
        }
        assertEquals(ConnectorErrors.INVALID_PARAMS, error.code)
    }

    @Test
    fun validatesPackageNames() {
        ConnectorPolicy.validatePackageName("com.android.settings")
        assertThrows(ConnectorException::class.java) {
            ConnectorPolicy.validatePackageName("../settings")
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorPolicy.validatePackageName("nodots")
        }
    }

    @Test
    fun rateLimiterRejectsBurst() {
        val limiter = ConnectorRateLimiter(limit = 3, windowMs = 60_000)
        assertTrue(limiter.allow())
        assertTrue(limiter.allow())
        assertTrue(limiter.allow())
        assertFalse(limiter.allow())
    }
}
