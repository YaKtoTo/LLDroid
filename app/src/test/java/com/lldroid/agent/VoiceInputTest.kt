package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputTest {
    private class FakeClock(var now: Long = 10_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    private class FakeRecognizer : RecognizerPort {
        var available = true
        var startCount = 0
        var stopCount = 0
        var cancelCount = 0
        var destroyCount = 0
        var lastLanguageTag: String? = null
        var callback: RecognizerPort.Callback? = null

        override fun isAvailable(): Boolean = available

        override fun start(languageTag: String?, callback: RecognizerPort.Callback) {
            startCount++
            lastLanguageTag = languageTag
            this.callback = callback
        }

        override fun stopListening() {
            stopCount++
        }

        override fun cancel() {
            cancelCount++
        }

        override fun destroy() {
            destroyCount++
        }

        fun ready() = callback!!.onReadyForSpeech()
        fun begin() = callback!!.onBeginningOfSpeech()
        fun partial(text: String) = callback!!.onPartialResult(text)
        fun final(text: String) = callback!!.onFinalResult(text)
        fun error(code: RecognizerErrorCode) = callback!!.onError(code, "test")
        fun endOfSpeech() = callback!!.onEndOfSpeech()
    }

    private class FakeAudioFocus(var grant: Boolean = true) : AudioFocusPolicy {
        var requestCount = 0
        var abandonCount = 0
        var onLoss: (() -> Unit)? = null

        override fun request(onLoss: () -> Unit): Boolean {
            requestCount++
            this.onLoss = onLoss
            return grant
        }

        override fun abandon() {
            abandonCount++
            onLoss = null
        }

        fun lose() {
            onLoss?.invoke()
        }
    }

    private class RecordingListener : VoiceSession.Listener {
        val states = mutableListOf<VoiceState>()
        val subtitles = mutableListOf<VoiceSubtitle>()
        val errors = mutableListOf<VoiceError>()
        var cleared = 0

        override fun onStateChanged(state: VoiceState) {
            states.add(state)
        }

        override fun onSubtitle(subtitle: VoiceSubtitle) {
            subtitles.add(subtitle)
        }

        override fun onSubtitlesCleared() {
            cleared++
        }

        override fun onError(error: VoiceError) {
            errors.add(error)
        }
    }

    private class Harness(
        val config: VoiceConfig = VoiceConfig(),
        grantFocus: Boolean = true,
        listener: RecordingListener = RecordingListener(),
    ) {
        val clock = FakeClock()
        val recognizer = FakeRecognizer()
        val focus = FakeAudioFocus(grantFocus)
        val listener = listener
        val session = VoiceSession(
            recognizer = recognizer,
            audioFocus = focus,
            config = config,
            clockMs = { clock.now },
            listener = listener,
        )

        fun startListening() {
            assertTrue(session.start())
            assertEquals(1, recognizer.startCount)
            assertEquals(VoiceState.LISTENING, session.state)
            recognizer.ready()
        }

        fun startSpeaking() {
            startListening()
            recognizer.begin()
        }
    }

    @Test
    fun initialStateIsIdleAndStartBeginsListening() {
        val h = Harness()

        assertEquals(VoiceState.IDLE, h.session.state)
        assertFalse(h.session.isMuted)
        assertNull(h.session.lastSubtitle)
        assertNull(h.session.lastError)
        assertNull(h.session.errorJson())
        assertEquals(0, h.recognizer.startCount)

        assertTrue(h.session.start())
        assertEquals(VoiceState.LISTENING, h.session.state)
        assertEquals(1, h.recognizer.startCount)
        assertEquals(1, h.focus.requestCount)
        assertEquals(listOf(VoiceState.LISTENING), h.listener.states)
        assertNotNull(h.session.nextDeadlineMs())

        // Повторный start во время активной сессии игнорируется.
        assertFalse(h.session.start())
        assertEquals(1, h.recognizer.startCount)
    }

    @Test
    fun languageTagIsPassedToRecognizer() {
        val h = Harness(config = VoiceConfig(languageTag = "ru-RU"))

        assertTrue(h.session.start())
        assertEquals("ru-RU", h.recognizer.lastLanguageTag)
    }

    @Test
    fun mutedStartIsRejectedWithStructuredError() {
        val h = Harness()
        h.session.mute()
        assertTrue(h.session.isMuted)
        assertEquals(VoiceState.IDLE, h.session.state)

        assertFalse(h.session.start())
        assertEquals(VoiceState.IDLE, h.session.state)
        assertEquals(0, h.recognizer.startCount)
        assertEquals(1, h.listener.errors.size)
        assertEquals(VoiceError.CODE_MUTED, h.session.lastError?.code)

        val json = h.session.errorJson()
        assertNotNull(json)
        assertEquals(false, json!!.getBoolean("ok"))
        assertEquals(
            VoiceError.CODE_MUTED,
            json.getJSONObject("error").getString("code"),
        )

        h.session.unmute()
        assertFalse(h.session.isMuted)
        assertTrue(h.session.start())
        assertEquals(VoiceState.LISTENING, h.session.state)
        assertNull(h.session.lastError)
    }

    @Test
    fun partialThenFinalMergesWithoutDuplication() {
        val h = Harness()
        h.startSpeaking()

        h.recognizer.partial("  привет   мир ")
        var subtitle = h.session.lastSubtitle!!
        assertEquals("привет мир", subtitle.text)
        assertEquals("привет мир", subtitle.partialText)
        assertEquals("", subtitle.finalText)
        assertEquals(SubtitleKind.PARTIAL, subtitle.kind)
        assertFalse(subtitle.isFinal)

        h.recognizer.partial("привет, мир!")
        subtitle = h.session.lastSubtitle!!
        assertEquals("привет, мир!", subtitle.text)
        assertEquals(SubtitleKind.PARTIAL, subtitle.kind)
        assertEquals(2L, subtitle.sequence)

        h.recognizer.final("привет, мир!")
        subtitle = h.session.lastSubtitle!!
        assertEquals("привет, мир!", subtitle.text)
        assertEquals("привет, мир!", subtitle.finalText)
        assertEquals("", subtitle.partialText)
        assertEquals(SubtitleKind.FINAL, subtitle.kind)
        assertTrue(subtitle.isFinal)
        assertEquals(3L, subtitle.sequence)
        assertEquals(3, h.listener.subtitles.size)
        assertEquals(VoiceState.IDLE, h.session.state)

        // Запоздалые partial после финала игнорируются.
        h.recognizer.partial("мусор")
        assertEquals("привет, мир!", h.session.lastSubtitle!!.text)
    }

    @Test
    fun pushToTalkStopWaitsForFinalAndEndsStopped() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("hello")

        h.session.stop()
        assertEquals(VoiceState.PROCESSING, h.session.state)
        assertEquals(1, h.recognizer.stopCount)
        assertEquals(listOf(VoiceState.LISTENING, VoiceState.PROCESSING), h.listener.states)

        // Повторный stop в PROCESSING не вызывает recognizer.stopListening снова.
        h.session.stop()
        assertEquals(1, h.recognizer.stopCount)

        // Partial во время PROCESSING игнорируется.
        h.recognizer.partial("ignored")
        assertEquals("hello", h.session.lastSubtitle!!.text)

        h.recognizer.final("hello world")
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertEquals("hello world", h.session.lastFinalText)
        assertEquals(
            listOf(VoiceState.LISTENING, VoiceState.PROCESSING, VoiceState.STOPPED),
            h.listener.states,
        )
        assertEquals(1, h.focus.abandonCount)
        assertNull(h.session.nextDeadlineMs())
    }

    @Test
    fun naturalEndOfSpeechThenFinalReturnsToIdle() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("test")

        h.recognizer.endOfSpeech()
        assertEquals(VoiceState.PROCESSING, h.session.state)
        assertEquals(0, h.recognizer.stopCount)

        h.recognizer.final("test done")
        assertEquals(VoiceState.IDLE, h.session.state)
        assertEquals("test done", h.session.lastFinalText)
    }

    @Test
    fun emptyFinalPromotesPartialToFinal() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("голос")

        h.session.stop()
        h.recognizer.final("")
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertEquals("голос", h.session.lastFinalText)
        assertEquals("", h.session.lastSubtitle!!.partialText)
    }

    @Test
    fun bufferDeduplicatesRepeatedFinalAndLimitsSize() {
        val buffer = VoiceTranscriptBuffer(maxChars = 12)
        buffer.commitFinal("one", 1L)
        buffer.commitFinal("one", 2L)
        assertEquals("one", buffer.finalText)
        assertEquals("one", buffer.lastSubtitle!!.text)

        buffer.updatePartial("abcdefghijklmnop", 3L)
        assertTrue(buffer.partialText.length <= 12)
        assertTrue(buffer.fullText().length <= 12)

        buffer.commitFinal("two", 4L)
        assertTrue(buffer.fullText().length <= 12)
        assertEquals(SubtitleKind.FINAL, buffer.lastSubtitle!!.kind)

        buffer.clear()
        assertNull(buffer.lastSubtitle)
        assertFalse(buffer.hasContent())
        assertEquals("", buffer.fullText())
    }

    @Test
    fun startTimeoutFailsIfRecognizerNeverBecomesReady() {
        val config = VoiceConfig(startTimeoutMs = 1_000L)
        val h = Harness(config = config)
        assertTrue(h.session.start())

        h.clock.advance(999L)
        h.session.tick()
        assertEquals(VoiceState.LISTENING, h.session.state)

        h.clock.advance(1L)
        h.session.tick()
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_TIMEOUT_START, h.session.lastError?.code)
        assertTrue(h.session.lastError!!.retryable)
        assertEquals(1, h.recognizer.cancelCount)
        assertEquals(1, h.focus.abandonCount)
        assertEquals(1, h.listener.errors.size)
    }

    @Test
    fun noSpeechTimeoutFailsAndBeginningOfSpeechCancelsIt() {
        val config = VoiceConfig(noSpeechTimeoutMs = 2_000L)
        val h = Harness(config = config)
        h.startListening()

        h.clock.advance(1_999L)
        h.session.tick()
        assertEquals(VoiceState.LISTENING, h.session.state)

        h.clock.advance(1L)
        h.session.tick()
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_TIMEOUT_NO_SPEECH, h.session.lastError?.code)

        val ok = Harness(config = config)
        ok.startListening()
        ok.recognizer.begin()
        ok.clock.advance(10_000L)
        ok.session.tick()
        assertEquals(VoiceState.LISTENING, ok.session.state)
    }

    @Test
    fun finalTimeoutFailsWhileProcessing() {
        val config = VoiceConfig(finalTimeoutMs = 1_500L)
        val h = Harness(config = config)
        h.startSpeaking()
        h.recognizer.partial("hi")

        h.session.stop()
        assertEquals(VoiceState.PROCESSING, h.session.state)

        h.clock.advance(1_499L)
        h.session.tick()
        assertEquals(VoiceState.PROCESSING, h.session.state)

        h.clock.advance(1L)
        h.session.tick()
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_TIMEOUT_FINAL, h.session.lastError?.code)
        assertTrue(h.session.lastError!!.retryable)
        // Незафиксированный partial отброшен.
        assertNull(h.session.lastSubtitle)
        assertEquals(1, h.recognizer.cancelCount)
    }

    @Test
    fun maxListeningDurationAutoStopsAndDeliversFinal() {
        val config = VoiceConfig(
            maxListeningMs = 1_000L,
            finalTimeoutMs = 500L,
        )
        val h = Harness(config = config)
        h.startSpeaking()
        h.recognizer.partial("long speech")

        h.clock.advance(1_000L)
        h.session.tick()
        assertEquals(VoiceState.PROCESSING, h.session.state)
        assertEquals(1, h.recognizer.stopCount)

        h.recognizer.final("long speech done")
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertEquals("long speech done", h.session.lastFinalText)
        assertNull(h.session.lastError)
    }

    @Test
    fun maxListeningDurationFailsIfFinalNeverArrives() {
        val config = VoiceConfig(
            maxListeningMs = 1_000L,
            finalTimeoutMs = 500L,
        )
        val h = Harness(config = config)
        h.startSpeaking()
        h.recognizer.partial("long speech")

        h.clock.advance(1_000L)
        h.session.tick()
        assertEquals(VoiceState.PROCESSING, h.session.state)

        h.clock.advance(500L)
        h.session.tick()
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_TIMEOUT_MAX_DURATION, h.session.lastError?.code)
        assertEquals(1, h.recognizer.cancelCount)
    }

    @Test
    fun recognizerErrorProducesStructuredJsonAndRetryableFlags() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("секретная фраза")
        h.recognizer.error(RecognizerErrorCode.PERMISSION_DENIED)

        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_PERMISSION_DENIED, h.session.lastError?.code)
        assertFalse(h.session.lastError!!.retryable)
        assertEquals(1, h.listener.errors.size)
        assertEquals(1, h.focus.abandonCount)
        assertEquals(1, h.recognizer.cancelCount)
        assertNull(h.session.lastSubtitle)

        val json = h.session.errorJson()!!
        assertFalse(json.getBoolean("ok"))
        val error = json.getJSONObject("error")
        assertEquals(VoiceError.CODE_PERMISSION_DENIED, error.getString("code"))
        assertTrue(error.getString("reason").isNotEmpty())
        assertTrue(error.getString("hint").isNotEmpty())
        assertFalse(error.getBoolean("retryable"))
        // Текст распознанной речи не должен попадать в JSON ошибки.
        assertFalse(json.toString().contains("секретная"))
        assertEquals(json.toString(), h.session.errorMessage())

        // Во время ERROR колбэки распознавателя игнорируются.
        h.recognizer.partial("late")
        assertNull(h.session.lastSubtitle)
        assertEquals(VoiceState.ERROR, h.session.state)

        // Повторный start после ошибки допустим и очищает ошибку.
        assertTrue(h.session.start())
        assertEquals(VoiceState.LISTENING, h.session.state)
        assertNull(h.session.lastError)
        assertNull(h.session.errorJson())
    }

    @Test
    fun allRecognizerErrorCodesMapToStructuredErrors() {
        val codes = RecognizerErrorCode.entries.map { code ->
            val error = VoiceError.fromRecognizer(code, "detail")
            assertTrue(error.code.startsWith("VOICE_"))
            assertTrue(error.reason.isNotEmpty())
            assertTrue(error.hint.isNotEmpty())
            val json = error.toJson()
            assertFalse(json.getBoolean("ok"))
            assertEquals(code.name, error.code, json.getJSONObject("error").getString("code"))
            error.code
        }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun audioFocusDeniedFailsStartWithoutStartingRecognizer() {
        val h = Harness(grantFocus = false)

        assertFalse(h.session.start())
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(0, h.recognizer.startCount)
        assertEquals(1, h.focus.requestCount)
        assertEquals(VoiceError.CODE_AUDIO_FOCUS_DENIED, h.session.lastError?.code)
        assertTrue(h.session.lastError!!.retryable)
        assertNotNull(h.session.errorJson())
    }

    @Test
    fun audioFocusLossAbortsActiveSession() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("hi")

        h.focus.lose()
        assertEquals(VoiceState.ERROR, h.session.state)
        assertEquals(VoiceError.CODE_AUDIO_FOCUS_LOST, h.session.lastError?.code)
        assertTrue(h.session.lastError!!.retryable)
        assertEquals(1, h.recognizer.cancelCount)
        assertNull(h.session.lastSubtitle)
    }

    @Test
    fun muteDuringListeningStopsClearsAndBlocksRestart() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("секрет")

        h.session.mute()
        assertTrue(h.session.isMuted)
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertEquals(1, h.recognizer.cancelCount)
        assertTrue(h.focus.abandonCount >= 1)
        assertNull(h.session.lastSubtitle)
        assertTrue(h.listener.cleared >= 1)

        // Поздние колбэки после mute игнорируются.
        h.recognizer.partial("поздно")
        h.recognizer.final("поздно")
        assertNull(h.session.lastSubtitle)
        assertEquals(VoiceState.STOPPED, h.session.state)

        assertFalse(h.session.start())
        assertEquals(1, h.recognizer.startCount)

        h.session.unmute()
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertTrue(h.session.start())
        assertEquals(VoiceState.LISTENING, h.session.state)
        assertEquals(2, h.recognizer.startCount)
    }

    @Test
    fun cancelDiscardsTranscriptAndAllowsRestart() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("черновик")

        h.session.cancel()
        assertEquals(VoiceState.STOPPED, h.session.state)
        assertEquals(1, h.recognizer.cancelCount)
        assertNull(h.session.lastSubtitle)
        assertNull(h.session.errorJson())
        assertTrue(h.listener.cleared >= 1)

        // После отмены распознаватель не принимает partial.
        h.recognizer.partial("поздно")
        assertNull(h.session.lastSubtitle)

        assertTrue(h.session.start())
        assertEquals(VoiceState.LISTENING, h.session.state)
    }

    @Test
    fun clearTranscriptAndResetKeepStateMachineConsistent() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.final("итог")
        assertEquals("итог", h.session.lastFinalText)
        assertEquals(VoiceState.IDLE, h.session.state)

        h.session.clearTranscript()
        assertNull(h.session.lastSubtitle)
        assertEquals("", h.session.lastFinalText)
        assertEquals(VoiceState.IDLE, h.session.state)
        assertTrue(h.listener.cleared >= 1)

        h.recognizer.error(RecognizerErrorCode.NO_MATCH)
        // После IDLE колбэк ошибки игнорируется.
        assertEquals(VoiceState.IDLE, h.session.state)
        assertNull(h.session.lastError)

        val active = Harness()
        active.startSpeaking()
        active.recognizer.error(RecognizerErrorCode.NO_MATCH)
        assertEquals(VoiceState.ERROR, active.session.state)
        assertEquals(VoiceError.CODE_NO_MATCH, active.session.lastError?.code)

        active.session.reset()
        assertEquals(VoiceState.IDLE, active.session.state)
        assertNull(active.session.lastError)
        assertNull(active.session.errorJson())
    }

    @Test
    fun stopFromIdleAndErrorIsNoOpAndDestroyReleasesResources() {
        val h = Harness()
        h.session.stop()
        assertEquals(VoiceState.IDLE, h.session.state)
        assertEquals(0, h.recognizer.stopCount)

        h.startListening()
        h.session.destroy()
        assertEquals(VoiceState.IDLE, h.session.state)
        assertEquals(1, h.recognizer.cancelCount)
        assertEquals(1, h.recognizer.destroyCount)
        assertTrue(h.focus.abandonCount >= 1)
    }

    @Test
    fun overlayModelReflectsSubtitlesMuteAndErrors() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.partial("abc")

        var model = h.session.overlayModel()
        assertEquals(VoiceState.LISTENING, model.state)
        assertEquals("abc", model.text)
        assertEquals("abc", model.partialText)
        assertEquals("", model.finalText)
        assertFalse(model.isFinal)
        assertFalse(model.muted)
        assertNull(model.error)
        assertNull(model.errorJson)

        h.recognizer.final("abc def")
        model = h.session.overlayModel()
        assertEquals("abc def", model.text)
        assertEquals("abc def", model.finalText)
        assertTrue(model.isFinal)
        assertEquals(VoiceState.IDLE, model.state)

        h.session.mute()
        model = h.session.overlayModel()
        assertTrue(model.muted)
        assertEquals("", model.text)
    }

    @Test
    fun throwingListenerDoesNotBreakTransitions() {
        val clock = FakeClock()
        val recognizer = FakeRecognizer()
        val focus = FakeAudioFocus()
        val broken = object : VoiceSession.Listener {
            override fun onStateChanged(state: VoiceState) = error("boom")
            override fun onSubtitle(subtitle: VoiceSubtitle) = error("boom")
            override fun onSubtitlesCleared() = error("boom")
            override fun onError(error: VoiceError) = error("boom")
        }
        val session = VoiceSession(
            recognizer = recognizer,
            audioFocus = focus,
            clockMs = { clock.now },
            listener = broken,
        )

        assertTrue(session.start())
        assertEquals(VoiceState.LISTENING, session.state)
        recognizer.ready()
        recognizer.begin()
        recognizer.partial("ok")
        assertEquals("ok", session.lastText)
        recognizer.final("ok")
        assertEquals(VoiceState.IDLE, session.state)
        assertEquals("ok", session.lastFinalText)
    }

    @Test
    fun errorJsonHasStableShape() {
        val h = Harness()
        h.startSpeaking()
        h.recognizer.error(RecognizerErrorCode.NETWORK_TIMEOUT)

        val json: JSONObject = h.session.errorJson()!!
        assertEquals(setOf("ok", "error"), json.keys().asSequence().toSet())
        val error = json.getJSONObject("error")
        assertEquals(
            setOf("code", "reason", "hint", "retryable"),
            error.keys().asSequence().toSet(),
        )
        assertEquals(VoiceError.CODE_NETWORK_TIMEOUT, error.getString("code"))
        assertTrue(error.getBoolean("retryable"))
    }
}
