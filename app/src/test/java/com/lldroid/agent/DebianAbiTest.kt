package com.lldroid.agent

import com.lldroid.agent.debian.DebianAbi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebianAbiTest {
    @Test
    fun selectsFirstSupportedAbi() {
        assertEquals(
            DebianAbi.ARM64,
            DebianAbi.forDevice(arrayOf("arm64-v8a", "armeabi-v7a")),
        )
        assertEquals(
            DebianAbi.ARM,
            DebianAbi.forDevice(arrayOf("armeabi-v7a")),
        )
        assertEquals(
            DebianAbi.X86_64,
            DebianAbi.forDevice(arrayOf("x86_64", "x86")),
        )
        assertEquals(
            DebianAbi.X86,
            DebianAbi.forDevice(arrayOf("x86")),
        )
    }

    @Test
    fun unsupportedAbiIsNull() {
        assertNull(DebianAbi.forDevice(arrayOf("mips64")))
    }

    @Test
    fun everyAbiHasPinnedImageAndUrl() {
        for (abi in DebianAbi.entries) {
            assertEquals(64, abi.sha256.length)
            assertTrue(abi.bytes > 1_000_000)
            assertTrue(abi.url.startsWith("https://raw.githubusercontent.com/"))
            assertTrue(abi.url.contains(abi.commit))
            assertTrue(abi.url.endsWith("/trixie/slim/oci/blobs/rootfs.tar.gz"))
        }
    }
}
