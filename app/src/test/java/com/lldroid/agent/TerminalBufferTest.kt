package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalBufferTest {
    @Test
    fun stripsAnsiColors() {
        val buffer = TerminalBuffer()
        buffer.append("\u001b[31mred\u001b[0m plain")
        assertEquals("red plain", buffer.text())
    }

    @Test
    fun handlesCarriageReturnProgress() {
        val buffer = TerminalBuffer()
        buffer.append("first\nprogress 10%\rprogress 50%\rprogress 100%\n")
        assertEquals("first\nprogress 100%\n", buffer.text())
    }

    @Test
    fun handlesBackspace() {
        val buffer = TerminalBuffer()
        buffer.append("abc\b\bZ")
        assertEquals("aZ", buffer.text())
    }

    @Test
    fun keepsPartialEscapeAcrossChunks() {
        val buffer = TerminalBuffer()
        buffer.append("a\u001b[")
        buffer.append("32mb")
        assertEquals("ab", buffer.text())
    }

    @Test
    fun stripsOscTitle() {
        val buffer = TerminalBuffer()
        buffer.append("\u001b]0;title\u0007ok")
        assertEquals("ok", buffer.text())
    }

    @Test
    fun dropsControlCharactersButKeepsTabs() {
        val buffer = TerminalBuffer()
        buffer.append("a\u0001b\tc")
        assertEquals("ab\tc", buffer.text())
    }

    @Test
    fun truncatesFromTheFrontAndMarksIt() {
        val buffer = TerminalBuffer(maxChars = 10)
        buffer.append("one\ntwo\nthree\nfour\n")
        assertTrue(buffer.truncated)
        assertTrue(buffer.text().length <= 10)
        assertTrue(buffer.text().endsWith("four\n"))
    }

    @Test
    fun sanitizeReturnsPlainText() {
        assertEquals("ok", TerminalBuffer.sanitize("\u001b[32mok\u001b[0m"))
        assertFalse(TerminalBuffer.sanitize("").contains("\u001b"))
    }

    @Test
    fun crlfIsLineBreakNotCarriageReturn() {
        val buffer = TerminalBuffer()
        buffer.append("hello\r\nworld\r\n")
        assertEquals("hello\nworld\n", buffer.text())
    }

    @Test
    fun splitCrLfAcrossChunks() {
        val buffer = TerminalBuffer()
        buffer.append("hello\r")
        buffer.append("\nworld")
        assertEquals("hello\nworld", buffer.text())
    }

    @Test
    fun longLineWithoutNewlineKeepsTail() {
        val buffer = TerminalBuffer(maxChars = 10)
        buffer.append("a".repeat(50))
        assertTrue(buffer.truncated)
        assertEquals("a".repeat(10), buffer.text())
    }
}
