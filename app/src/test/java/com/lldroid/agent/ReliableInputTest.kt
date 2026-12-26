package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliableInputTest {

    // -----------------------------------------------------------------------
    // TextPreflight
    // -----------------------------------------------------------------------

    @Test
    fun preflightPreservesEmojiCombiningAndZwjSequences() {
        val input = "Привет 👋🏽 👨‍👩‍👧‍👦 e\u0301 ✓"
        val prepared = TextPreflight.prepare(input)
        assertTrue(prepared.ok)
        assertEquals(input, prepared.text)
        assertEquals(TextPreflight.prepare(input, singleLine = true).text, input)
    }

    @Test
    fun preflightCountsCodePointsAndUtf8Bytes() {
        val byCodePoints = InputLimits(maxCodePoints = 3, maxUtf8Bytes = 12)
        assertTrue(TextPreflight.prepare("😀😀😀", byCodePoints).ok)
        val tooMany = TextPreflight.prepare("😀😀😀😀", byCodePoints)
        assertEquals(InputTextIssue.TOO_LONG, tooMany.issue)
        assertEquals("", tooMany.text)
        assertTrue(tooMany.message.contains("4 code points"))

        val byBytes = InputLimits(maxCodePoints = 100, maxUtf8Bytes = 7)
        val tooManyBytes = TextPreflight.prepare("😀😀", byBytes)
        assertEquals(InputTextIssue.TOO_LONG, tooManyBytes.issue)
        assertTrue(tooManyBytes.message.contains("8 UTF-8 bytes"))
    }

    @Test
    fun preflightRejectsLoneSurrogates() {
        val high = TextPreflight.prepare("bad\uD83D")
        assertEquals(InputTextIssue.INVALID_UNICODE, high.issue)
        assertFalse(high.ok)
        val low = TextPreflight.prepare("\uDE00tail")
        assertEquals(InputTextIssue.INVALID_UNICODE, low.issue)
    }

    @Test
    fun preflightStripsTrailingNewlinesToPreventAccidentalSubmit() {
        val prepared = TextPreflight.prepare(
            raw = "query\r\n\n",
            stripTrailingNewlines = true,
        )
        assertTrue(prepared.ok)
        assertEquals("query", prepared.text)
        assertEquals(2, prepared.strippedTrailingNewlines)
    }

    @Test
    fun preflightSingleLineRemovesTrailingAndReplacesInternalNewlines() {
        val prepared = TextPreflight.prepare(
            raw = "a\r\nb\u2028c\u0000\u0007d",
            singleLine = true,
        )
        assertTrue(prepared.ok)
        assertEquals("a b cd", prepared.text)
        assertEquals(2, prepared.replacedNewlines)
        assertEquals(2, prepared.removedControlChars)

        val trailing = TextPreflight.prepare("hi\n", singleLine = true)
        assertEquals("hi", trailing.text)
        assertEquals(1, trailing.strippedTrailingNewlines)
        assertEquals(0, trailing.replacedNewlines)
    }

    // -----------------------------------------------------------------------
    // MarkerGenerator
    // -----------------------------------------------------------------------

    @Test
    fun markerGeneratorIsUniqueAsciiAndShort() {
        val generator = MarkerGenerator("test-1!")
        val first = generator.next()
        val second = generator.next()
        assertNotEquals(first, second)
        assertTrue(first.startsWith("[["))
        assertTrue(first.endsWith("]]"))
        assertTrue(first.all { it.code in 0x20..0x7E })
        assertFalse(first.contains('\n'))
        assertTrue(first.length <= 20)
    }

    // -----------------------------------------------------------------------
    // writeText: ACTION_SET_TEXT
    // -----------------------------------------------------------------------

    @Test
    fun writeTextUsesActionSetTextWhenFieldMatches() {
        val platform = FakePlatform("old")
        val text = "Привет, мир 👋🏽 123"
        val result = ReliableInput.writeText(
            text,
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 2, pasteAttempts = 2)),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(WriteStatus.SUCCESS, result.status)
        assertEquals(InputMethod.ACTION_SET_TEXT, result.method)
        assertEquals(InputVerification.EXACT_TEXT, result.verification)
        assertEquals(1, result.attempts)
        assertEquals(text, platform.fieldText())
        assertEquals(listOf(text), platform.setTextCalls)
        assertTrue(platform.putClipboardCalls.isEmpty())
        assertEquals("user-clip", platform.clipboardText)
    }

    @Test
    fun writeTextRetriesSetTextBeforeClipboardFallback() {
        val platform = FakePlatform("old")
        var calls = 0
        platform.setTextImpl = { requested ->
            calls++
            if (calls >= 2) {
                platform.snapshot = platform.snapshot?.copy(text = requested)
            }
            true // первый вызов «успешен», но поле не изменилось
        }
        val result = ReliableInput.writeText(
            "new",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 2, pasteAttempts = 2)),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(InputMethod.ACTION_SET_TEXT, result.method)
        assertEquals(InputVerification.EXACT_TEXT, result.verification)
        assertEquals(2, result.attempts)
        assertEquals("new", platform.fieldText())
        assertTrue(platform.putClipboardCalls.isEmpty())
    }

    // -----------------------------------------------------------------------
    // writeText: clipboard fallback + marker
    // -----------------------------------------------------------------------

    @Test
    fun writeTextFallsBackToClipboardMarkerAndCleansUp() {
        val platform = FakePlatform("old")
        platform.setTextImpl = { false }
        val text = "Привет 👋🏽"
        val limits = InputLimits(setTextAttempts = 2, pasteAttempts = 2)
        val result = ReliableInput.writeText(
            text,
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(WriteStatus.SUCCESS, result.status)
        assertEquals(InputMethod.CLIPBOARD_MARKER, result.method)
        assertEquals(InputVerification.MARKER_AND_TEXT, result.verification)
        assertEquals(3, result.attempts)
        assertTrue(result.markerUsed)
        assertEquals(true, result.markerRemoved)
        assertEquals(true, result.clipboardCleaned)
        assertEquals(text, platform.fieldText())
        assertEquals(1, platform.putClipboardCalls.size)
        assertEquals("[[t1]]", platform.putClipboardCalls[0].removePrefix(text))
        assertEquals("user-clip", platform.clipboardText)
        assertEquals(1, platform.restoreClipboardCalls)
        assertFalse(platform.clipboardText.orEmpty().contains("[["))
        assertEquals(listOf(6), platform.deleteCalls)
        assertEquals(1, platform.clearCalls)
    }

    @Test
    fun writeTextRetriesClipboardWithFreshMarkerWhenMarkerMissing() {
        val platform = FakePlatform("")
        platform.setTextImpl = { false }
        platform.pasteImpl = { true } // поле не меняется
        val limits = InputLimits(setTextAttempts = 1, pasteAttempts = 2)
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.MARKER_NOT_FOUND, result.error)
        assertEquals(2, result.attempts)
        assertTrue(result.markerUsed)
        assertNull(result.markerRemoved)
        assertEquals(true, result.clipboardCleaned)
        assertEquals(2, platform.putClipboardCalls.size)
        assertNotEquals(platform.putClipboardCalls[0], platform.putClipboardCalls[1])
        assertEquals("abc[[t1]]", platform.putClipboardCalls[0])
        assertEquals("abc[[t2]]", platform.putClipboardCalls[1])
        assertEquals("user-clip", platform.clipboardText)
        assertEquals(2, platform.restoreClipboardCalls)
        assertEquals("", platform.fieldText())
    }

    @Test
    fun writeTextRestoresEmptyClipboardWhenThereWasNoPreviousClip() {
        val platform = FakePlatform("")
        platform.setTextImpl = { false }
        platform.clipboardText = null
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 1, pasteAttempts = 1)),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertNull(platform.clipboardText)
        assertEquals(true, result.clipboardCleaned)
    }

    @Test
    fun writeTextFailsClearAndLeavesClipboardUntouched() {
        val platform = FakePlatform("keep")
        platform.setTextImpl = { false }
        platform.clearTextImpl = { false }
        val limits = InputLimits(setTextAttempts = 1, pasteAttempts = 2)
        val result = ReliableInput.writeText(
            "new",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.CLEAR_FAILED, result.error)
        assertEquals("keep", platform.fieldText())
        assertEquals("user-clip", platform.clipboardText)
        assertTrue(platform.putClipboardCalls.isEmpty())
        assertNull(result.clipboardCleaned)
        assertEquals(2, platform.clearCalls)
    }

    @Test
    fun writeTextRemovesMarkerViaSetTextWhenDeleteBackwardFails() {
        val platform = FakePlatform("old")
        platform.setTextImpl = { requested ->
            val current = platform.fieldText().orEmpty()
            if (current.contains("[[")) {
                platform.snapshot = platform.snapshot?.copy(text = requested)
                true
            } else {
                false
            }
        }
        platform.deleteBackwardImpl = { false }
        val limits = InputLimits(
            setTextAttempts = 1,
            pasteAttempts = 1,
            markerDeleteAttempts = 2,
        )
        val result = ReliableInput.writeText(
            "hi",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(InputMethod.CLIPBOARD_MARKER, result.method)
        assertEquals(true, result.markerRemoved)
        assertEquals("hi", platform.fieldText())
        assertEquals(listOf(6, 6), platform.deleteCalls)
        assertEquals(listOf("hi", "hi"), platform.setTextCalls)
        assertEquals("user-clip", platform.clipboardText)
    }

    @Test
    fun writeTextReportsMarkerCleanupFailureButStillCleansClipboard() {
        val platform = FakePlatform("old")
        platform.setTextImpl = { false }
        platform.deleteBackwardImpl = { false }
        val limits = InputLimits(
            setTextAttempts = 1,
            pasteAttempts = 1,
            markerDeleteAttempts = 2,
        )
        val result = ReliableInput.writeText(
            "hi",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.MARKER_CLEANUP_FAILED, result.error)
        assertEquals(false, result.markerRemoved)
        assertEquals(true, result.clipboardCleaned)
        assertEquals("hi[[t1]]", platform.fieldText())
        assertEquals("user-clip", platform.clipboardText)
    }

    @Test
    fun writeTextCleansClipboardWhenPasteThrows() {
        val platform = FakePlatform("")
        platform.setTextImpl = { false }
        platform.pasteImpl = { throw IllegalStateException("paste failed") }
        val limits = InputLimits(setTextAttempts = 1, pasteAttempts = 1)
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.PASTE_FAILED, result.error)
        assertEquals(true, result.clipboardCleaned)
        assertEquals("user-clip", platform.clipboardText)
        assertEquals(1, platform.restoreClipboardCalls)
    }

    @Test
    fun writeTextReturnsClipboardUnavailableWithoutCleanup() {
        val platform = FakePlatform("old")
        platform.setTextImpl = { false }
        platform.putClipboardResult = false
        val limits = InputLimits(setTextAttempts = 1, pasteAttempts = 1)
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = limits),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.CLIPBOARD_UNAVAILABLE, result.error)
        assertNull(result.clipboardCleaned)
        assertEquals(0, platform.restoreClipboardCalls)
        assertEquals("user-clip", platform.clipboardText)
        assertEquals("", platform.fieldText())
    }

    // -----------------------------------------------------------------------
    // writeText: пароль, фокус, лимиты, submit
    // -----------------------------------------------------------------------

    @Test
    fun writeTextTrustsActionSetTextOnPasswordFieldWithoutClipboard() {
        val platform = FakePlatform(password = true)
        val result = ReliableInput.writeText(
            "secret",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 1)),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(WriteStatus.SUCCESS_UNVERIFIED, result.status)
        assertEquals(InputMethod.ACTION_SET_TEXT, result.method)
        assertEquals(InputVerification.ACTION_ONLY, result.verification)
        assertTrue(platform.putClipboardCalls.isEmpty())
        assertEquals("user-clip", platform.clipboardText)
    }

    @Test
    fun writeTextDoesNotUseClipboardOnUnverifiablePasswordField() {
        val platform = FakePlatform(password = true)
        platform.setTextImpl = { false }
        val result = ReliableInput.writeText(
            "secret",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 1)),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.PASSWORD_FIELD_UNVERIFIABLE, result.error)
        assertTrue(platform.putClipboardCalls.isEmpty())
    }

    @Test
    fun writeTextFocusesEditableFieldWhenFocusWasLost() {
        val platform = FakePlatform("")
        platform.snapshot = platform.snapshot?.copy(focused = false)
        platform.setTextImpl = { requested ->
            platform.snapshot = platform.snapshot?.copy(text = requested)
            true
        }
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 1)),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(1, platform.focusCalls)
        assertEquals("abc", platform.fieldText())
    }

    @Test
    fun writeTextFailsWhenNoEditableFieldExists() {
        val platform = FakePlatform("")
        platform.snapshot = null
        platform.focusResult = false
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(limits = InputLimits(setTextAttempts = 1)),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.NO_EDITABLE_FIELD, result.error)
        assertTrue(platform.setTextCalls.isEmpty())
        assertTrue(platform.putClipboardCalls.isEmpty())
    }

    @Test
    fun writeTextRejectsOverlongTextBeforeTouchingPlatform() {
        val platform = FakePlatform("keep")
        val result = ReliableInput.writeText(
            "😀😀😀😀",
            platform,
            WriteOptions(limits = InputLimits(maxCodePoints = 3, maxUtf8Bytes = 100)),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.TEXT_TOO_LONG, result.error)
        assertTrue(platform.setTextCalls.isEmpty())
        assertTrue(platform.putClipboardCalls.isEmpty())
        assertTrue(platform.deleteCalls.isEmpty())
        assertTrue(platform.sleeps.isEmpty())
    }

    @Test
    fun writeTextSubmitStripsTrailingNewlineAndPressesImeAction() {
        val platform = FakePlatform("")
        platform.performImeActionImpl = { true }
        val result = ReliableInput.writeText(
            "hello\n\n",
            platform,
            WriteOptions(
                limits = InputLimits(setTextAttempts = 1, pasteAttempts = 1),
                submitAfterWrite = true,
            ),
            MarkerGenerator("t"),
        )
        assertTrue(result.ok)
        assertEquals(WriteStatus.SUCCESS, result.status)
        assertEquals(2, result.strippedTrailingNewlines)
        assertEquals("hello", platform.fieldText())
        assertEquals(listOf("hello"), platform.setTextCalls)
        assertNotNull(result.enter)
        assertTrue(result.enter!!.ok)
        assertEquals(EnterStrategy.IME_ACTION, result.enter!!.strategy)
    }

    @Test
    fun writeTextSubmitFailsWhenImeWouldInsertNewline() {
        val platform = FakePlatform("")
        platform.performImeActionImpl = {
            val current = platform.fieldText().orEmpty()
            platform.snapshot = platform.snapshot?.copy(text = current + "\n")
            true
        }
        val result = ReliableInput.writeText(
            "hello\n",
            platform,
            WriteOptions(
                limits = InputLimits(setTextAttempts = 1, pasteAttempts = 1),
                submitAfterWrite = true,
            ),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(WriteStatus.FAILED, result.status)
        assertEquals(InputError.ENTER_FAILED, result.error)
        assertEquals("hello", platform.fieldText())
        assertEquals(listOf(1), platform.deleteCalls)
        assertNotNull(result.enter)
        assertEquals(EnterError.ACCIDENTAL_NEWLINE, result.enter!!.error)
        assertTrue(result.enter!!.newlineDetected)
        assertTrue(result.enter!!.newlineRolledBack)
    }

    @Test
    fun writeTextRejectsWhenBothMethodsDisabled() {
        val platform = FakePlatform("")
        val result = ReliableInput.writeText(
            "abc",
            platform,
            WriteOptions(allowSetText = false, allowClipboardFallback = false),
            MarkerGenerator("t"),
        )
        assertFalse(result.ok)
        assertEquals(InputError.NO_WRITE_METHOD, result.error)
        assertTrue(platform.setTextCalls.isEmpty())
        assertTrue(platform.putClipboardCalls.isEmpty())
    }

    // -----------------------------------------------------------------------
    // pressEnter: IME action и защита от перевода строки
    // -----------------------------------------------------------------------

    @Test
    fun pressEnterUsesImeAction() {
        val platform = FakePlatform("query")
        platform.performImeActionImpl = { true }
        val result = ReliableInput.pressEnter(platform)
        assertTrue(result.ok)
        assertEquals(EnterStrategy.IME_ACTION, result.strategy)
        assertEquals(1, result.attempts)
        assertNull(result.error)
        assertEquals("query", platform.fieldText())
        assertEquals(1, platform.performImeActionCalls)
        assertTrue(platform.pressKeyCalls.isEmpty())
    }

    @Test
    fun pressEnterDetectsAndRollsBackAccidentalNewline() {
        val platform = FakePlatform("query")
        platform.performImeActionImpl = {
            platform.snapshot = platform.snapshot?.copy(text = "query\n")
            true
        }
        val result = ReliableInput.pressEnter(platform)
        assertFalse(result.ok)
        assertEquals(EnterStrategy.IME_ACTION, result.strategy)
        assertEquals(EnterError.ACCIDENTAL_NEWLINE, result.error)
        assertTrue(result.newlineDetected)
        assertTrue(result.newlineRolledBack)
        assertEquals("query", platform.fieldText())
        assertEquals(listOf(1), platform.deleteCalls)
    }

    @Test
    fun pressEnterFallsBackToPreferredImeKey() {
        val platform = FakePlatform("query")
        platform.performImeActionImpl = { false }
        platform.candidates = listOf(
            candidate("nl", listOf("New line")),
            candidate("app", listOf("Done"), source = ImeKeySource.APP_WINDOW),
            candidate("enter", listOf("Enter")),
            candidate("done", listOf("Done")),
        )
        platform.pressKeyImpl = { true }
        val result = ReliableInput.pressEnter(
            platform,
            EnterOptions(preferredAction = ImeAction.DONE),
        )
        assertTrue(result.ok)
        assertEquals(EnterStrategy.IME_WINDOW_KEY, result.strategy)
        assertEquals("done", result.candidateId)
        assertEquals(listOf("done"), platform.pressKeyCalls)
        assertEquals("query", platform.fieldText())
    }

    @Test
    fun pressEnterUsesAppWindowFallbackOnlyWhenAllowed() {
        val platform = FakePlatform("query")
        platform.performImeActionImpl = { false }
        platform.candidates = listOf(
            candidate("app", listOf("Done"), source = ImeKeySource.APP_WINDOW),
        )
        platform.pressKeyImpl = { true }

        val denied = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 1, allowAppWindowFallback = false),
        )
        assertFalse(denied.ok)
        assertEquals(EnterError.NO_IME_ACTION_KEY, denied.error)
        assertTrue(platform.pressKeyCalls.isEmpty())

        val allowed = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 1, allowAppWindowFallback = true),
        )
        assertTrue(allowed.ok)
        assertEquals(EnterStrategy.APP_WINDOW_KEY, allowed.strategy)
        assertEquals("app", allowed.candidateId)
    }

    @Test
    fun pressEnterRejectsNewlineEditableAndUnclickableCandidates() {
        val platform = FakePlatform("query")
        platform.performImeActionImpl = { false }
        platform.candidates = listOf(
            candidate("nl", listOf("Перенос строки")),
            candidate("nl2", listOf("Enter a newline")),
            candidate("editable", listOf("Done"), editable = true),
            candidate("no-target", listOf("Done"), clickable = false, bounds = null),
            candidate("unknown", listOf("foo")),
        )
        platform.pressKeyImpl = { true }
        val result = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 1),
        )
        assertFalse(result.ok)
        assertEquals(EnterError.NO_IME_ACTION_KEY, result.error)
        assertTrue(platform.pressKeyCalls.isEmpty())
        assertEquals("query", platform.fieldText())
    }

    @Test
    fun pressEnterRollsBackNewlineInsertedByImeKey() {
        val platform = FakePlatform("q")
        platform.performImeActionImpl = { false }
        platform.candidates = listOf(candidate("enter", listOf("ENTER")))
        platform.pressKeyImpl = {
            platform.snapshot = platform.snapshot?.copy(text = "q\n")
            true
        }
        val result = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 1),
        )
        assertFalse(result.ok)
        assertEquals(EnterStrategy.IME_WINDOW_KEY, result.strategy)
        assertEquals("enter", result.candidateId)
        assertEquals(EnterError.ACCIDENTAL_NEWLINE, result.error)
        assertTrue(result.newlineDetected)
        assertTrue(result.newlineRolledBack)
        assertEquals("q", platform.fieldText())
        assertEquals(listOf("enter"), platform.pressKeyCalls)
        assertEquals(listOf(1), platform.deleteCalls)
    }

    @Test
    fun pressEnterTriesNextCandidateWhenPressFails() {
        val platform = FakePlatform("q")
        platform.performImeActionImpl = { false }
        platform.candidates = listOf(
            candidate("done", listOf("Done")),
            candidate("enter", listOf("Enter")),
        )
        platform.pressKeyImpl = { candidate -> candidate.id == "enter" }
        val result = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 1, preferredAction = ImeAction.DONE),
        )
        assertTrue(result.ok)
        assertEquals("enter", result.candidateId)
        assertEquals(listOf("done", "enter"), platform.pressKeyCalls)
        assertEquals(3, result.attempts)
    }

    @Test
    fun pressEnterReportsMissingFieldAndDisabledFallback() {
        val missing = FakePlatform("")
        missing.snapshot = null
        val noField = ReliableInput.pressEnter(missing)
        assertFalse(noField.ok)
        assertEquals(EnterError.NO_FOCUSED_FIELD, noField.error)
        assertEquals(0, missing.performImeActionCalls)

        val platform = FakePlatform("q")
        platform.performImeActionImpl = { false }
        val disabled = ReliableInput.pressEnter(
            platform,
            EnterOptions(imeActionAttempts = 2, allowEnterKeyFallback = false),
        )
        assertFalse(disabled.ok)
        assertEquals(EnterError.IME_ACTION_UNAVAILABLE, disabled.error)
        assertEquals(2, disabled.attempts)
        assertTrue(platform.pressKeyCalls.isEmpty())
    }

    // -----------------------------------------------------------------------
    // NewlineGuard, ImeKeyClassifier, ImeKeyMatcher
    // -----------------------------------------------------------------------

    @Test
    fun newlineGuardDetectsOnlySingleInsertedLineBreak() {
        assertEquals(1, NewlineGuard.detectInsertedNewline("ab", "ab\n"))
        assertEquals(2, NewlineGuard.detectInsertedNewline("ab", "ab\r\n"))
        assertEquals(1, NewlineGuard.detectInsertedNewline("ab", "a\nb"))
        assertEquals(2, NewlineGuard.detectInsertedNewline("ab", "a\r\nb"))
        assertNull(NewlineGuard.detectInsertedNewline("ab", "ab"))
        assertNull(NewlineGuard.detectInsertedNewline("ab", "abc"))
        assertNull(NewlineGuard.detectInsertedNewline("ab", "a\n\nb"))
        assertNull(NewlineGuard.detectInsertedNewline(null, "\n"))
        assertNull(NewlineGuard.detectInsertedNewline("ab", ""))
        assertNull(NewlineGuard.detectInsertedNewline("ab", null))
    }

    @Test
    fun imeKeyClassifierRecognizesLocalizedLabelsAndActions() {
        assertEquals(ImeKeyKind.IME_ACTION, ImeKeyClassifier.classify(listOf("Готово")))
        assertEquals(ImeKeyKind.IME_ACTION, ImeKeyClassifier.classify(listOf("Search")))
        assertEquals(ImeKeyKind.ENTER, ImeKeyClassifier.classify(listOf("ENTER")))
        assertEquals(ImeKeyKind.NEWLINE, ImeKeyClassifier.classify(listOf("New line")))
        assertEquals(ImeKeyKind.NEWLINE, ImeKeyClassifier.classify(listOf("Перенос строки")))
        assertEquals(ImeKeyKind.UNKNOWN, ImeKeyClassifier.classify(listOf("foo")))
        assertEquals(ImeAction.DONE, ImeKeyClassifier.actionFor(listOf("Готово")))
        assertEquals(ImeAction.SEARCH, ImeKeyClassifier.actionFor(listOf("Search")))
        assertEquals(ImeAction.SEND, ImeKeyClassifier.actionFor(listOf("Отправить")))
        assertNull(ImeKeyClassifier.actionFor(listOf("Enter")))
    }

    @Test
    fun imeKeyMatcherSortsPreferredActionFirstAndHonorsFallbackFlag() {
        val candidates = listOf(
            candidate("enter", listOf("Enter")),
            candidate("search", listOf("Search")),
            candidate("app", listOf("Done"), source = ImeKeySource.APP_WINDOW),
            candidate("nl", listOf("New line")),
        )
        val selected = ImeKeyMatcher.select(
            candidates = candidates,
            preferredAction = ImeAction.SEARCH,
            maxCandidates = 10,
        )
        assertEquals(listOf("search", "enter"), selected.map { it.id })

        val withApp = ImeKeyMatcher.select(
            candidates = candidates,
            preferredAction = ImeAction.SEARCH,
            allowAppWindowFallback = true,
            maxCandidates = 10,
        )
        assertEquals(listOf("search", "enter", "app"), withApp.map { it.id })
    }

    // -----------------------------------------------------------------------
    // Фейковая платформа
    // -----------------------------------------------------------------------

    private class FakePlatform(initialText: String = "", password: Boolean = false) : InputPlatform {
        var snapshot: FieldSnapshot? = FieldSnapshot(
            text = if (password) null else initialText,
            editable = true,
            focused = true,
            password = password,
        )
        var readImpl: (() -> FieldSnapshot?)? = null

        var focusCalls = 0
        var focusResult = true
        var setTextCalls = mutableListOf<String>()
        var clearCalls = 0
        var pasteCalls = 0
        var deleteCalls = mutableListOf<Int>()
        var sleeps = mutableListOf<Long>()

        var clipboardText: String? = "user-clip"
        var savedClipboard: String? = null
        var tempClipboardActive = false
        var putClipboardCalls = mutableListOf<String>()
        var putClipboardResult = true
        var restoreClipboardResult = true
        var restoreClipboardCalls = 0

        var performImeActionCalls = 0
        var performImeActionImpl: () -> Boolean = { false }
        var candidates: List<ImeKeyCandidate> = emptyList()
        var pressKeyCalls = mutableListOf<String>()
        var pressKeyImpl: (ImeKeyCandidate) -> Boolean = { false }

        var setTextImpl: (String) -> Boolean = { requested ->
            this@FakePlatform.snapshot = this@FakePlatform.snapshot?.copy(text = requested)
            true
        }
        var clearTextImpl: () -> Boolean = {
            this@FakePlatform.snapshot = this@FakePlatform.snapshot?.copy(text = "")
            true
        }
        var pasteImpl: () -> Boolean = {
            val clip = this@FakePlatform.clipboardText
            if (clip != null) {
                val current = this@FakePlatform.snapshot?.text.orEmpty()
                this@FakePlatform.snapshot =
                    this@FakePlatform.snapshot?.copy(text = current + clip)
                true
            } else {
                false
            }
        }
        var deleteBackwardImpl: (Int) -> Boolean = { count ->
            val current = this@FakePlatform.snapshot?.text
            if (current != null) {
                val newLength = (current.length - count).coerceAtLeast(0)
                this@FakePlatform.snapshot =
                    this@FakePlatform.snapshot?.copy(text = current.substring(0, newLength))
                true
            } else {
                false
            }
        }

        fun fieldText(): String? = snapshot?.text

        override val reader = object : FieldReader {
            override fun readFocusedField(): FieldSnapshot? =
                if (readImpl != null) readImpl!!.invoke() else snapshot
        }

        override val writer = object : TextWriter {
            override fun focusEditableField(): Boolean {
                focusCalls++
                if (!focusResult) return false
                snapshot = snapshot?.copy(focused = true)
                return true
            }

            override fun setText(text: String): Boolean {
                setTextCalls += text
                return setTextImpl(text)
            }

            override fun clearText(): Boolean {
                clearCalls++
                return clearTextImpl()
            }

            override fun pasteFromClipboard(): Boolean {
                pasteCalls++
                return pasteImpl()
            }

            override fun deleteBackward(count: Int): Boolean {
                deleteCalls += count
                return deleteBackwardImpl(count)
            }
        }

        override val clipboard = object : ClipboardPort {
            override fun putTemporary(text: String, label: String): Boolean {
                putClipboardCalls += text
                if (!putClipboardResult) return false
                if (!tempClipboardActive) {
                    savedClipboard = clipboardText
                    tempClipboardActive = true
                }
                clipboardText = text
                return true
            }

            override fun restoreAfterTemporary(): Boolean {
                restoreClipboardCalls++
                if (!restoreClipboardResult) return false
                if (tempClipboardActive) {
                    clipboardText = savedClipboard
                    savedClipboard = null
                    tempClipboardActive = false
                }
                return true
            }
        }

        override val ime = object : ImeController {
            override fun isImeVisible(): Boolean = true

            override fun performImeAction(): Boolean {
                performImeActionCalls++
                return performImeActionImpl()
            }

            override fun findEnterKeyCandidates(): List<ImeKeyCandidate> = candidates

            override fun pressKey(candidate: ImeKeyCandidate): Boolean {
                pressKeyCalls += candidate.id
                return pressKeyImpl(candidate)
            }
        }

        override val sleeper = InputSleeper { ms -> sleeps += ms }
    }

    private fun candidate(
        id: String,
        labels: List<String>,
        source: ImeKeySource = ImeKeySource.IME_WINDOW,
        clickable: Boolean = true,
        bounds: PixelBounds? = PixelBounds(0, 0, 100, 100),
        editable: Boolean = false,
    ): ImeKeyCandidate = ImeKeyCandidate(
        id = id,
        labels = labels,
        source = source,
        clickable = clickable,
        bounds = bounds,
        editable = editable,
    )
}
