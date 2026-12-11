package com.lldroid.agent

import com.lldroid.agent.debian.DebianAbi
import com.lldroid.agent.debian.QemuRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QemuRuntimeTest {
    @Test
    fun fourKbPagesUseNativeProot() {
        assertEquals(
            QemuRuntime.Mode.NATIVE,
            QemuRuntime.mode(context = null, abi = DebianAbi.X86_64, pageSize = 4096),
        )
        assertFalse(QemuRuntime.requiresQemu(4096))
        // Only page sizes above 4 KB need the emulator.
        assertFalse(QemuRuntime.requiresQemu(2048))
    }

    @Test
    fun sixteenKbPagesRequireQemu() {
        assertTrue(QemuRuntime.requiresQemu(16384))
        assertTrue(QemuRuntime.requiresQemu(65536))
    }

    @Test
    fun sixteenKbIsUnsupportedWithoutBundledRunner() {
        // No Context in a JVM test: bundles cannot be inspected, so the mode
        // must degrade to UNSUPPORTED instead of pretending to work.
        assertEquals(
            QemuRuntime.Mode.UNSUPPORTED,
            QemuRuntime.mode(context = null, abi = DebianAbi.X86_64, pageSize = 16384),
        )
    }

    @Test
    fun sixteenKbOn32BitAbiIsUnsupported() {
        assertEquals(
            QemuRuntime.Mode.UNSUPPORTED,
            QemuRuntime.mode(context = null, abi = DebianAbi.ARM, pageSize = 16384),
        )
        assertEquals(
            QemuRuntime.Mode.UNSUPPORTED,
            QemuRuntime.mode(context = null, abi = null, pageSize = 16384),
        )
    }
}
