package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyStreamExtractorTest {
    private fun collect(json: String, chunk: Int): String {
        val extractor = ReplyStreamExtractor()
        val out = StringBuilder()
        var i = 0
        while (i < json.length) {
            val end = minOf(json.length, i + chunk)
            out.append(extractor.feed(json.substring(i, end)))
            i = end
        }
        return out.toString()
    }

    @Test
    fun extractsReplyInSmallChunks() {
        val json = """{"thinking":"t","action":"reply","params":{"text":"Hello world"}}"""
        assertEquals("Hello world", collect(json, 3))
        assertEquals("Hello world", collect(json, 1))
        assertEquals("Hello world", collect(json, 100))
    }

    @Test
    fun decodesEscapesAndUnicodeAcrossChunks() {
        val json = """{"thinking":"t","action":"reply","params":{"text":"line1\nline2 \"q\" \u00e9"}}"""
        val expected = "line1\nline2 \"q\" \u00e9"
        assertEquals(expected, collect(json, 1))
        assertEquals(expected, collect(json, 4))
        assertEquals(expected, collect(json, 7))
    }

    @Test
    fun ignoresNonReplyActions() {
        val json = """{"action":"tap","params":{"text":"do not stream"}}"""
        assertEquals("", collect(json, 2))
    }

    @Test
    fun handlesParamsBeforeAction() {
        val json = """{"params":{"text":"Hi"},"action":"reply"}"""
        assertEquals("Hi", collect(json, 2))
    }

    @Test
    fun doesNotDuplicateOnGrowingBuffer() {
        val extractor = ReplyStreamExtractor()
        val first = extractor.feed("""{"action":"reply","params":{"text":"ab""")
        val second = extractor.feed("""c"}}""")
        assertEquals("ab", first)
        assertEquals("c", second)
    }
}
