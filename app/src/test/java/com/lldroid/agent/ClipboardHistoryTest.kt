package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryTest {
    private class FakeClipboardBackend(var text: String? = null) : ClipboardBackend {
        var writeResult = true
        val writes = mutableListOf<Pair<String, String>>()

        override fun readText(): String? = text

        override fun writeText(label: String, text: String): Boolean {
            writes += label to text
            if (writeResult) this.text = text
            return writeResult
        }
    }

    @Test
    fun historyRespectsLimitAndDeduplicates() {
        val history = ClipboardHistory(limit = 3)
        val first = history.add("one", createdAt = 1L)
        assertNotNull(first)
        history.add("two", createdAt = 2L)
        history.add("three", createdAt = 3L)
        assertEquals(listOf("three", "two", "one"), history.list().map { it.text })

        val dup = history.add("one", createdAt = 4L)
        assertEquals(first?.id, dup?.id)
        assertEquals(listOf("one", "three", "two"), history.list().map { it.text })
        assertEquals(3, history.size())

        history.add("four", createdAt = 5L)
        assertEquals(listOf("four", "one", "three"), history.list().map { it.text })
        assertEquals(3, history.size())
        assertEquals(listOf("four", "one", "three"), history.entries(pinnedFirst = false).map { it.text })
    }

    @Test
    fun pinnedEntriesSurviveEvictionAndCanBeKeptOnClear() {
        val history = ClipboardHistory(limit = 2)
        val a = history.add("alpha", createdAt = 1L)!!
        history.add("beta", createdAt = 2L)
        val pinned = history.togglePin(a.id)
        assertEquals(true, pinned?.pinned)

        history.add("gamma", createdAt = 3L)
        assertEquals(listOf("alpha", "gamma"), history.list().map { it.text })
        assertTrue(history.search("beta").isEmpty())
        assertNotNull(history.get(a.id))

        // Duplicate keeps pinned state and moves to top of its group.
        history.add("alpha", createdAt = 4L)
        assertTrue(history.get(a.id)?.pinned == true)

        val removed = history.clear(keepPinned = true)
        assertEquals(1, removed)
        assertEquals(listOf("alpha"), history.list().map { it.text })

        history.add("delta", createdAt = 5L)
        assertEquals(2, history.clear())
        assertEquals(0, history.size())
    }

    @Test
    fun searchMatchesTextAndSourceCaseInsensitively() {
        val history = ClipboardHistory()
        val hello = history.add("Hello World", source = "com.chat", createdAt = 1L)!!
        val secret = history.add("Password: hunter2", source = "com.bank", createdAt = 2L)!!
        history.setPinned(hello.id, true)

        assertEquals(listOf("Hello World"), history.search("world").map { it.text })
        assertEquals(listOf("Hello World"), history.search("COM.CHAT").map { it.text })
        assertEquals(listOf("Hello World"), history.search("", pinnedOnly = true).map { it.text })
        assertEquals(1, history.search("", pinnedOnly = true).size)
        assertTrue(history.search("hunter2").isEmpty())
        assertTrue(history.search("password").single().text.contains(SecretRedactor.MARKER))
        assertNotNull(history.get(secret.id))

        history.setPinned(secret.id, true)
        assertEquals(setOf("Hello World", "Password: [redacted]"), history.search("", pinnedOnly = true).map { it.text }.toSet())
    }

    @Test
    fun historyRedactsSecretsTruncatesAndIgnoresBlank() {
        val history = ClipboardHistory(maxEntryLength = 200)
        assertNull(history.add("   ", createdAt = 1L))

        val entry = history.add("Код подтверждения: 482913, пароль: hunter2", createdAt = 2L)!!
        assertTrue(entry.redacted)
        assertFalse(entry.text.contains("482913"))
        assertFalse(entry.text.contains("hunter2"))
        assertTrue(entry.text.contains(SecretRedactor.MARKER))
        assertFalse(entry.preview.contains("482913"))

        val plain = history.add("обычный текст", createdAt = 3L)!!
        assertFalse(plain.redacted)
        assertEquals("обычный текст", plain.text)

        val short = ClipboardHistory(maxEntryLength = 10)
        val truncated = short.add("abcdefghijklmno", createdAt = 4L)!!
        assertEquals(10, truncated.text.length)
        assertEquals("abcdefghij", truncated.text)
    }

    @Test
    fun copyAndPasteUseAbstractionAndRecordRedactedHistory() {
        val backend = FakeClipboardBackend()
        val tools = ClipboardTools(backend, ClipboardHistory(limit = 10))

        val copied = tools.copy("Hello clipboard") as ClipboardResult.Copied
        assertEquals(15, copied.chars)
        assertEquals("Hello clipboard", copied.preview)
        assertEquals("LLDroid" to "Hello clipboard", backend.writes.single())
        assertNotNull(copied.entry)
        assertEquals(1, tools.history.size())

        val pasted = tools.paste() as ClipboardResult.Pasted
        assertEquals("Hello clipboard", pasted.text)
        assertEquals("Hello clipboard", pasted.redactedText)
        assertEquals(1, tools.history.size())

        val secretCopy = tools.copy("Password: hunter2") as ClipboardResult.Copied
        assertNotNull(secretCopy.entry)
        assertTrue(secretCopy.entry!!.redacted)
        assertFalse(secretCopy.entry!!.text.contains("hunter2"))
        assertFalse(secretCopy.preview.contains("hunter2"))

        val secretPaste = tools.paste() as ClipboardResult.Pasted
        assertEquals("Password: hunter2", secretPaste.text)
        assertTrue(secretPaste.redactedText.contains(SecretRedactor.MARKER))
        assertFalse(secretPaste.redactedText.contains("hunter2"))

        val json = JSONObject(secretPaste.toJson())
        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("redacted"))
        assertFalse(json.toString().contains("hunter2"))

        val noRemember = tools.copy("ephemeral", remember = false) as ClipboardResult.Copied
        assertNull(noRemember.entry)
        assertTrue(tools.history.search("ephemeral").isEmpty())
    }

    @Test
    fun copyPasteReturnStructuredErrors() {
        val backend = FakeClipboardBackend()
        val tools = ClipboardTools(backend, ClipboardHistory(), maxTextLength = 16)

        val emptyCopy = tools.copy("") as ClipboardResult.Error
        assertEquals(ClipboardTools.ERR_EMPTY_TEXT, emptyCopy.error.code)
        assertFalse(emptyCopy.error.retryable)
        assertTrue(backend.writes.isEmpty())

        val large = tools.copy("x".repeat(17)) as ClipboardResult.Error
        assertEquals(ClipboardTools.ERR_TEXT_TOO_LARGE, large.error.code)

        val emptyPaste = tools.paste() as ClipboardResult.Error
        assertEquals(ClipboardTools.ERR_CLIPBOARD_EMPTY, emptyPaste.error.code)

        backend.writeResult = false
        val writeFailed = tools.copy("abc") as ClipboardResult.Error
        assertEquals(ClipboardTools.ERR_WRITE_FAILED, writeFailed.error.code)
        assertTrue(writeFailed.error.retryable)

        backend.text = "y".repeat(17)
        val largePaste = tools.paste() as ClipboardResult.Error
        assertEquals(ClipboardTools.ERR_TEXT_TOO_LARGE, largePaste.error.code)

        val unknown = JSONObject(tools.execute("unknown"))
        assertFalse(unknown.getBoolean("ok"))
        assertEquals(
            ClipboardTools.ERR_INVALID_PARAMS,
            unknown.getJSONObject("error").getString("code"),
        )

        val historyJson = JSONObject(tools.execute("clipboard_history"))
        assertTrue(historyJson.getBoolean("ok"))
        assertTrue(historyJson.has("entries"))
    }

    @Test
    fun safeClipboardTextExtractionAvoidsCoercion() {
        assertEquals(" plain ", ClipboardTextPolicy.extractText(" plain ", "<b>html</b>"))
        assertEquals("<b>html</b>", ClipboardTextPolicy.extractText(null, "<b>html</b>"))
        assertNull(ClipboardTextPolicy.extractText(null, null))
        assertNull(ClipboardTextPolicy.extractText("   ", "   "))
        assertEquals("abcd", ClipboardTextPolicy.extractText("abcdef", null, maxChars = 4))
    }

    @Test
    fun clipboardToolsPinAndClearHelpers() {
        val backend = FakeClipboardBackend()
        val tools = ClipboardTools(backend, ClipboardHistory(limit = 5))
        val entry = (tools.copy("pinned text") as ClipboardResult.Copied).entry!!
        val pinned = tools.pin(entry.id, true)
        assertEquals(true, pinned?.pinned)
        assertEquals(1, tools.history("", pinnedOnly = true).size)
        tools.copy("plain text")
        assertEquals(1, tools.clearHistory(keepPinned = true))
        assertEquals(1, tools.history.size())
        assertEquals(true, tools.history.list().single().pinned)
    }
}
