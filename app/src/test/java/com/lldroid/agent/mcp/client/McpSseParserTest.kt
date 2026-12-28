package com.lldroid.agent.mcp.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class McpSseParserTest {
    @Test
    fun parsesSimpleEventWithCrlf() {
        val events = McpSseParser.parseAll("event: message\r\ndata: {\"a\":1}\r\n\r\n")
        assertEquals(1, events.size)
        assertEquals("message", events[0].event)
        assertEquals("{\"a\":1}", events[0].data)
    }

    @Test
    fun parsesMultilineDataCommentsIdAndRetry() {
        val text = buildString {
            append(": keep-alive\n")
            append("event: custom\n")
            append("id: 42\n")
            append("retry: 1500\n")
            append("data: line1\n")
            append("data: line2\n")
            append("\n")
            append("data: second\n")
            append("\n")
        }
        val events = McpSseParser.parseAll(text)
        assertEquals(2, events.size)
        assertEquals("custom", events[0].event)
        assertEquals("line1\nline2", events[0].data)
        assertEquals("42", events[0].id)
        assertEquals(1500L, events[0].retryMs)
        assertEquals("message", events[1].event)
        assertEquals("second", events[1].data)
    }

    @Test
    fun handlesChunksSplitInsideLinesAndCrLf() {
        val events = mutableListOf<McpSseEvent>()
        val parser = McpSseParser { events += it }
        val chunks = listOf(
            "data: hel",
            "lo\r",
            "\n\r",
            "\nevent: next\ndata: wo",
            "rld\n\n",
        )
        for (chunk in chunks) parser.feed(chunk)
        parser.end()
        assertEquals(2, events.size)
        assertEquals("hello", events[0].data)
        assertEquals("next", events[1].event)
        assertEquals("world", events[1].data)
    }

    @Test
    fun handlesBareCarriageReturnSeparators() {
        val events = McpSseParser.parseAll("data: a\r\rdata: b\r\r")
        assertEquals(listOf("a", "b"), events.map { it.data })
    }

    @Test
    fun dispatchesPendingEventOnEndOfStream() {
        val events = McpSseParser.parseAll("data: tail")
        assertEquals(1, events.size)
        assertEquals("tail", events[0].data)
    }

    @Test
    fun feedLineWorksLikeOkHttpReadLine() {
        val events = mutableListOf<McpSseEvent>()
        val parser = McpSseParser { events += it }
        val lines = listOf(
            "event: message",
            "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
            "",
            "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}",
            "",
        )
        for (line in lines) parser.feedLine(line)
        parser.end()
        assertEquals(2, events.size)
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", events[0].data)
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}", events[1].data)
    }

    @Test
    fun ignoresCommentsAndUnknownFields() {
        val events = McpSseParser.parseAll(": ping\nfoo: bar\ndata: ok\n\n")
        assertEquals(1, events.size)
        assertEquals("ok", events[0].data)
        assertEquals("message", events[0].event)
    }

    @Test
    fun stripsBomAtStartOfStream() {
        val events = McpSseParser.parseAll("\uFEFFdata: ok\n\n")
        assertEquals(1, events.size)
        assertEquals("ok", events[0].data)
    }

    @Test
    fun feedLineKeepsPendingFragmentFromFeed() {
        val events = mutableListOf<McpSseEvent>()
        val parser = McpSseParser { events += it }
        parser.feed("data: hel")
        parser.feedLine("lo")
        parser.feedLine("")
        parser.end()
        assertEquals(1, events.size)
        assertEquals("hello", events[0].data)
    }

    @Test
    fun rejectsOversizedSseLine() {
        val huge = "data: " + "x".repeat(McpSseParser.MAX_LINE_CHARS + 1)
        val parser = McpSseParser { }
        assertThrows(McpException::class.java) {
            parser.feedLine(huge)
        }
    }
}
