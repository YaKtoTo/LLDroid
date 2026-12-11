package com.lldroid.agent

import com.lldroid.agent.debian.DebianOutputFilter
import org.junit.Assert.assertEquals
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
}
