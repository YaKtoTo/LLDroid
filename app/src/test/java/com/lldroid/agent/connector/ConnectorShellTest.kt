package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ConnectorShellTest {
    @Test
    fun parsesQuotedArguments() {
        assertEquals(
            listOf("echo", "a b", "c"),
            ConnectorShell.parse("echo 'a b' \"c\""),
        )
        assertEquals(
            listOf("echo", "a b"),
            ConnectorShell.parse("echo a\\ b"),
        )
    }

    @Test
    fun doesNotExpandSubstitutions() {
        assertEquals(
            listOf("echo", "\$(id)", "`id`", "\${HOME}"),
            ConnectorShell.parse("echo \$(id) `id` \${HOME}"),
        )
        assertEquals(
            listOf("echo", "a;", "rm", "-rf", "/"),
            ConnectorShell.parse("echo a; rm -rf /"),
        )
    }

    @Test
    fun rejectsUnclosedQuotesAndEmptyCommands() {
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.parse("echo 'oops")
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.parse("   ")
        }
    }

    @Test
    fun rejectsDangerousCommands() {
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("rm", "-rf", "/"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("cat", "/etc/passwd"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("sh", "-c", "id"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("pm", "uninstall", "com.example"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("settings", "put", "a", "b"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("dumpsys", "notification"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("getprop", "ro.serialno"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("logcat"))
        }
    }

    @Test
    fun allowsReadOnlyCommands() {
        ConnectorShell.validate(listOf("id"))
        ConnectorShell.validate(listOf("getprop", "ro.build.version.release"))
        ConnectorShell.validate(listOf("dumpsys", "window"))
        ConnectorShell.validate(listOf("logcat", "-d", "-t", "100"))
        ConnectorShell.validate(listOf("pm", "list", "packages"))
        ConnectorShell.validate(listOf("settings", "get", "secure", "accessibility_enabled"))
        ConnectorShell.validate(listOf("df", "-h"))
    }

    @Test
    fun getpropRequiresSingleArgument() {
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("getprop"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("getprop", "ro.build.version.release", "extra"))
        }
        assertThrows(ConnectorException::class.java) {
            ConnectorShell.validate(listOf("getprop", "-h"))
        }
    }

    @Test
    fun logcatRejectsWritingAndClearingOptions() {
        listOf(
            listOf("logcat", "-d", "-f", "/sdcard/out.txt"),
            listOf("logcat", "-d", "-f/sdcard/out.txt"),
            listOf("logcat", "-d", "-c"),
            listOf("logcat", "-d", "-r", "1024"),
            listOf("logcat", "-d", "-n", "2"),
            listOf("logcat", "-d", "-G", "16M"),
        ).forEach { argv ->
            val error = assertThrows(ConnectorException::class.java) {
                ConnectorShell.validate(argv)
            }
            assertEquals(ConnectorErrors.FORBIDDEN, error.code)
        }
        ConnectorShell.validate(listOf("logcat", "-d", "--regex", "foo"))
    }
}
