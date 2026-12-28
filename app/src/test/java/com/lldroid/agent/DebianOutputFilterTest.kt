package com.lldroid.agent

import com.lldroid.agent.debian.DebianOutputFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebianOutputFilterTest {
    private val warning =
        "WARNING: linker: Warning: failed to find generated linker configuration " +
            "from \"/linkerconfig/ld.config.txt\""

    @Test
    fun stripsLinkerWarning() {
        val filter = DebianOutputFilter()
        val output = filter.accept("$warning\nhello\n")
        assertEquals("hello\n", output)
        assertEquals("", filter.flush())
    }

    @Test
    fun keepsRegularOutput() {
        val filter = DebianOutputFilter()
        assertEquals("uid=0(root)\n", filter.accept("uid=0(root)\n"))
    }

    @Test
    fun handlesSplitLines() {
        val filter = DebianOutputFilter()
        val half = warning.substring(0, 20)
        assertEquals("", filter.accept(half))
        assertEquals("ok\n", filter.accept(warning.substring(20) + "\nok\n"))
    }

    @Test
    fun forwardsPartialNonNoiseLine() {
        val filter = DebianOutputFilter()
        // Lines are buffered until a terminator, so a progress chunk without
        // one is emitted together with the next chunk.
        assertEquals("", filter.accept("progress 10%"))
        assertEquals("progress 10% done\r", filter.accept(" done\r"))
        assertEquals("", filter.flush())
    }

    @Test
    fun dropsBufferedNoisePrefixOnFlush() {
        val filter = DebianOutputFilter()
        filter.accept("failed to find generated")
        assertEquals("", filter.flush())
    }

    @Test
    fun flushesTrailingPartialOutput() {
        val filter = DebianOutputFilter()
        assertEquals("", filter.accept("no newline"))
        assertEquals("no newline", filter.flush())
    }

    @Test
    fun flushesShortPrefixThatLooksLikeNoise() {
        val filter = DebianOutputFilter()
        assertEquals("", filter.accept("failed"))
        assertEquals("failed", filter.flush())
    }

    @Test
    fun capsUnterminatedLineAcrossChunks() {
        val filter = DebianOutputFilter()
        // 16 * 4096 = 65536 chars fit under the pending cap.
        repeat(16) { assertEquals("", filter.accept("x".repeat(4096))) }
        val overflow = filter.accept("x".repeat(4096))
        assertTrue(overflow.length in 65_536..70_000)
        // Pending never grows without bound; later chunks are emitted as they
        // cross the cap instead of accumulating for the whole stream.
        var emitted = 0
        repeat(100) { emitted += filter.accept("y".repeat(4096)).length }
        assertTrue(emitted > 0)
    }
}
