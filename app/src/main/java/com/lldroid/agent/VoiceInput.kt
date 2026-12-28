package com.lldroid.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Состояния голосового ввода (push-to-talk).
 *
 * IDLE — сессия готова и не активна.
 * LISTENING — идёт захват речи.
 * PROCESSING — пользователь отпустил кнопку (stop) или распознаватель
 *   закончил речь; ждём финальный результат.
 * ERROR — ошибка (см. [VoiceError] и [VoiceError.toJson]).
 * STOPPED — сессия явно остановлена/отменена/замьючена.
 */
enum class VoiceState {
    IDLE,
    LISTENING,
    PROCESSING,
    ERROR,
    STOPPED,
}

enum class SubtitleKind {
    PARTIAL,
    FINAL,
}

/**
 * Снимок субтитров. [text] — то, что показывает оверлей (финальные сегменты
 * плюс текущая частичная гипотеза), [finalText] — только зафиксированный текст.
 */
data class VoiceSubtitle(
    val text: String,
    val finalText: String,
    val partialText: String,
    val kind: SubtitleKind,
    val sequence: Long,
    val timestampMs: Long,
) {
    val isFinal: Boolean get() = kind == SubtitleKind.FINAL
}

/** Абстрактная ошибка распознавателя (не зависит от Android-констант). */
enum class RecognizerErrorCode {
    PERMISSION_DENIED,
    UNAVAILABLE,
    AUDIO,
    CLIENT,
    NETWORK,
    NETWORK_TIMEOUT,
    NO_MATCH,
    SPEECH_TIMEOUT,
    BUSY,
    SERVER,
    SERVER_DISCONNECTED,
    TOO_MANY_REQUESTS,
    LANGUAGE_UNAVAILABLE,
    UNKNOWN,
}

/**
 * Структурированная ошибка голосового ввода. В JSON попадают только
 * код/причина/подсказка/повторяемость — без текста распознанной речи.
 */
data class VoiceError(
    val code: String,
    val reason: String,
    val hint: String,
    val retryable: Boolean,
    /** Техническая деталь для диагностики; не сериализуется в JSON. */
    val detail: String? = null,
) {
    fun toJson(): JSONObject = ToolProtocol.errorJson(
        code = code,
        reason = reason,
        hint = hint,
        retryable = retryable,
    )

    fun toJsonString(): String = toJson().toString()

    companion object {
        const val CODE_PERMISSION_DENIED = "VOICE_PERMISSION_DENIED"
        const val CODE_UNAVAILABLE = "VOICE_UNAVAILABLE"
        const val CODE_AUDIO_FOCUS_DENIED = "VOICE_AUDIO_FOCUS_DENIED"
        const val CODE_AUDIO_FOCUS_LOST = "VOICE_AUDIO_FOCUS_LOST"
        const val CODE_MUTED = "VOICE_MUTED"
        const val CODE_RECOGNIZER_START_FAILED = "VOICE_RECOGNIZER_START_FAILED"
        const val CODE_NETWORK_ERROR = "VOICE_NETWORK_ERROR"
        const val CODE_NETWORK_TIMEOUT = "VOICE_NETWORK_TIMEOUT"
        const val CODE_NO_MATCH = "VOICE_NO_MATCH"
        const val CODE_SPEECH_TIMEOUT = "VOICE_SPEECH_TIMEOUT"
        const val CODE_RECOGNIZER_BUSY = "VOICE_RECOGNIZER_BUSY"
        const val CODE_AUDIO_ERROR = "VOICE_AUDIO_ERROR"
        const val CODE_SERVER_ERROR = "VOICE_SERVER_ERROR"
        const val CODE_SERVER_DISCONNECTED = "VOICE_SERVER_DISCONNECTED"
        const val CODE_CLIENT_ERROR = "VOICE_CLIENT_ERROR"
        const val CODE_TOO_MANY_REQUESTS = "VOICE_TOO_MANY_REQUESTS"
        const val CODE_LANGUAGE_UNAVAILABLE = "VOICE_LANGUAGE_UNAVAILABLE"
        const val CODE_UNKNOWN_ERROR = "VOICE_UNKNOWN_ERROR"
        const val CODE_TIMEOUT_START = "VOICE_TIMEOUT_START"
        const val CODE_TIMEOUT_NO_SPEECH = "VOICE_TIMEOUT_NO_SPEECH"
        const val CODE_TIMEOUT_FINAL = "VOICE_TIMEOUT_FINAL"
        const val CODE_TIMEOUT_MAX_DURATION = "VOICE_TIMEOUT_MAX_DURATION"

        fun fromRecognizer(code: RecognizerErrorCode, detail: String? = null): VoiceError =
            when (code) {
                RecognizerErrorCode.PERMISSION_DENIED -> VoiceError(
                    CODE_PERMISSION_DENIED,
                    "Microphone permission (RECORD_AUDIO) is not granted.",
                    "Grant microphone permission and add RECORD_AUDIO to the manifest, then retry.",
                    retryable = false,
                    detail = detail,
                )
                RecognizerErrorCode.UNAVAILABLE -> VoiceError(
                    CODE_UNAVAILABLE,
                    "Speech recognition service is not available on this device.",
                    "Install or enable a speech recognition service in system settings.",
                    retryable = false,
                    detail = detail,
                )
                RecognizerErrorCode.AUDIO -> VoiceError(
                    CODE_AUDIO_ERROR,
                    "Audio recording failed.",
                    "Check microphone availability and that no other app holds it.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.CLIENT -> VoiceError(
                    CODE_CLIENT_ERROR,
                    "Speech recognizer client error.",
                    "Reset the voice session and try again.",
                    retryable = false,
                    detail = detail,
                )
                RecognizerErrorCode.NETWORK -> VoiceError(
                    CODE_NETWORK_ERROR,
                    "Speech recognition network error.",
                    "Check network connection or use an offline recognition language.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.NETWORK_TIMEOUT -> VoiceError(
                    CODE_NETWORK_TIMEOUT,
                    "Speech recognition network timeout.",
                    "Check network connection and try again.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.NO_MATCH -> VoiceError(
                    CODE_NO_MATCH,
                    "No speech was recognized.",
                    "Speak clearly and try again.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.SPEECH_TIMEOUT -> VoiceError(
                    CODE_SPEECH_TIMEOUT,
                    "No speech was detected in time.",
                    "Speak after the microphone becomes ready.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.BUSY -> VoiceError(
                    CODE_RECOGNIZER_BUSY,
                    "Speech recognizer is busy.",
                    "Wait for the current recognition to finish and try again.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.SERVER -> VoiceError(
                    CODE_SERVER_ERROR,
                    "Speech recognition server error.",
                    "Try again later or use offline recognition.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.SERVER_DISCONNECTED -> VoiceError(
                    CODE_SERVER_DISCONNECTED,
                    "Speech recognition server disconnected.",
                    "Check network connection and try again.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.TOO_MANY_REQUESTS -> VoiceError(
                    CODE_TOO_MANY_REQUESTS,
                    "Too many speech recognition requests.",
                    "Wait a moment before retrying.",
                    retryable = true,
                    detail = detail,
                )
                RecognizerErrorCode.LANGUAGE_UNAVAILABLE -> VoiceError(
                    CODE_LANGUAGE_UNAVAILABLE,
                    "Requested recognition language is not available.",
                    "Choose another language or install offline language data.",
                    retryable = false,
                    detail = detail,
                )
                RecognizerErrorCode.UNKNOWN -> VoiceError(
                    CODE_UNKNOWN_ERROR,
                    "Unknown speech recognition error.",
                    "Try again.",
                    retryable = true,
                    detail = detail,
                )
            }

        fun muted(): VoiceError = VoiceError(
            CODE_MUTED,
            "Voice input is muted.",
            "Unmute the microphone before starting push-to-talk.",
            retryable = false,
        )

        fun audioFocusDenied(): VoiceError = VoiceError(
            CODE_AUDIO_FOCUS_DENIED,
            "Audio focus was denied by the system.",
            "Stop other audio playback or calls and try again.",
            retryable = true,
        )

        fun audioFocusLost(): VoiceError = VoiceError(
            CODE_AUDIO_FOCUS_LOST,
            "Audio focus was lost during voice input.",
            "Restart push-to-talk when audio focus is available again.",
            retryable = true,
        )

        fun recognizerStartFailed(detail: String? = null): VoiceError = VoiceError(
            CODE_RECOGNIZER_START_FAILED,
            "Failed to start speech recognition.",
            "Reset the voice session and try again.",
            retryable = true,
            detail = detail,
        )

        fun startTimeout(): VoiceError = VoiceError(
            CODE_TIMEOUT_START,
            "Speech recognizer did not become ready in time.",
            "Try again; the recognition service may still be starting.",
            retryable = true,
        )

        fun noSpeechTimeout(): VoiceError = VoiceError(
            CODE_TIMEOUT_NO_SPEECH,
            "No speech was detected before the timeout.",
            "Speak after the microphone becomes ready.",
            retryable = true,
        )

        fun finalTimeout(): VoiceError = VoiceError(
            CODE_TIMEOUT_FINAL,
            "Final recognition result did not arrive in time.",
            "Try again; partial transcription was not committed.",
            retryable = true,
        )

        fun maxDurationTimeout(): VoiceError = VoiceError(
            CODE_TIMEOUT_MAX_DURATION,
            "Maximum voice input duration exceeded.",
            "Try a shorter utterance.",
            retryable = true,
        )
    }
}

/** Настройки таймаутов и ограничений хранения стенограммы. */
data class VoiceConfig(
    val startTimeoutMs: Long = 5_000L,
    val noSpeechTimeoutMs: Long = 8_000L,
    val maxListeningMs: Long = 60_000L,
    val finalTimeoutMs: Long = 4_000L,
    val maxTranscriptChars: Int = 8_000,
    val languageTag: String? = null,
)

/**
 * Абстракция распознавателя речи: JVM-тесты подставляют fake,
 * Android-реализация — [AndroidSpeechRecognizer].
 */
interface RecognizerPort {
    interface Callback {
        fun onReadyForSpeech()
        fun onBeginningOfSpeech()
        fun onPartialResult(text: String)
        fun onFinalResult(text: String)
        fun onError(code: RecognizerErrorCode, detail: String?)
        fun onEndOfSpeech()
    }

    fun isAvailable(): Boolean
    fun start(languageTag: String?, callback: Callback)
    fun stopListening()
    fun cancel()
    fun destroy()
}

/** Абстракция аудиофокуса (JVM-тесты подставляют fake-политику). */
interface AudioFocusPolicy {
    /** Запросить фокус; [onLoss] вызывается, если фокус отобрали во время захвата. */
    fun request(onLoss: () -> Unit): Boolean
    fun abandon()
}

/**
 * Потоковая склейка partial/final субтитров. Partial заменяет текущую
 * гипотезу, final фиксирует сегмент и очищает partial. Хранит только
 * ограниченный объём текста в памяти (без диска и логов).
 */
class VoiceTranscriptBuffer(private val maxChars: Int = 8_000) {
    private val finals = ArrayList<String>()
    private var partial = ""
    private var sequence = 0L
    private var last: VoiceSubtitle? = null

    val limit: Int get() = maxChars.coerceAtLeast(1)

    val lastSubtitle: VoiceSubtitle? get() = last
    val finalText: String get() = finals.joinToString(" ")
    val partialText: String get() = partial

    fun hasContent(): Boolean = finals.isNotEmpty() || partial.isNotEmpty()

    fun fullText(): String = listOf(finalText, partial)
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    fun updatePartial(raw: String, nowMs: Long): VoiceSubtitle? {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return null
        partial = capTail(normalized)
        trimToLimit()
        return snapshot(SubtitleKind.PARTIAL, nowMs).also { last = it }
    }

    /**
     * Зафиксировать финальный текст. Пустой final при наличии partial
     * повышает partial до финального (некоторые сервисы присылают пустой
     * результат после частичных гипотез). Повторный идентичный final
     * без нового partial игнорируется, чтобы не дублировать текст.
     */
    fun commitFinal(raw: String, nowMs: Long): VoiceSubtitle? {
        val normalized = normalize(raw)
        val hadPartial = partial.isNotEmpty()
        val chosen = if (normalized.isNotEmpty()) normalized else partial
        partial = ""
        val trimmed = chosen.trim()
        if (trimmed.isEmpty()) return null
        val capped = capTail(trimmed)
        val duplicate = !hadPartial && finals.lastOrNull() == capped
        if (!duplicate) {
            finals.add(capped)
            trimToLimit()
        }
        return snapshot(SubtitleKind.FINAL, nowMs).also { last = it }
    }

    /**
     * Отбросить незафиксированный partial (например, при ошибке/таймауте).
     * Возвращает снимок оставшихся финалов или null, если текста не осталось.
     */
    fun discardPartial(nowMs: Long): VoiceSubtitle? {
        if (partial.isEmpty()) return last
        partial = ""
        if (finals.isEmpty()) {
            last = null
            return null
        }
        return snapshot(SubtitleKind.FINAL, nowMs).also { last = it }
    }

    fun clear() {
        finals.clear()
        partial = ""
        last = null
    }

    private fun snapshot(kind: SubtitleKind, nowMs: Long): VoiceSubtitle {
        sequence += 1L
        return VoiceSubtitle(
            text = fullText(),
            finalText = finalText,
            partialText = partial,
            kind = kind,
            sequence = sequence,
            timestampMs = nowMs,
        )
    }

    private fun normalize(raw: String): String =
        raw.trim().replace(WHITESPACE, " ")

    private fun capTail(text: String): String {
        val limit = limit
        return if (text.length <= limit) text else text.takeLast(limit)
    }

    private fun trimToLimit() {
        val limit = limit
        while (finals.size > 1 && fullText().length > limit) {
            finals.removeAt(0)
        }
        if (finals.isNotEmpty()) {
            val reserved = if (partial.isEmpty()) 0 else partial.length + 1
            val availableForFinal = limit - reserved
            if (availableForFinal <= 0) {
                finals.clear()
            } else if (finals[0].length > availableForFinal) {
                finals[0] = finals[0].takeLast(availableForFinal)
            }
        }
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}

/** Модель для оверлея субтитров. */
data class VoiceOverlayModel(
    val state: VoiceState,
    val text: String,
    val finalText: String,
    val partialText: String,
    val isFinal: Boolean,
    val muted: Boolean,
    val error: VoiceError?,
    val errorJson: String?,
)

/**
 * JVM-тестируемая машина состояний голосового ввода.
 * Не зависит от Android API; таймеры детерминированы через [clockMs] и [tick].
 */
class VoiceSession(
    private val recognizer: RecognizerPort,
    private val audioFocus: AudioFocusPolicy,
    private val config: VoiceConfig = VoiceConfig(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val listener: Listener? = null,
) : RecognizerPort.Callback {
    interface Listener {
        fun onStateChanged(state: VoiceState) {}
        fun onSubtitle(subtitle: VoiceSubtitle) {}
        fun onSubtitlesCleared() {}
        fun onError(error: VoiceError) {}
    }

    @Volatile
    var state: VoiceState = VoiceState.IDLE
        private set

    @Volatile
    var lastSubtitle: VoiceSubtitle? = null
        private set

    @Volatile
    var lastError: VoiceError? = null
        private set

    @Volatile
    var isMuted: Boolean = false
        private set

    val lastText: String get() = lastSubtitle?.text.orEmpty()
    val lastFinalText: String get() = lastSubtitle?.finalText.orEmpty()

    private val buffer = VoiceTranscriptBuffer(config.maxTranscriptChars)
    private var startDeadlineMs: Long? = null
    private var speechDeadlineMs: Long? = null
    private var maxDeadlineMs: Long? = null
    private var finalDeadlineMs: Long? = null
    private var stopRequested = false
    private var maxDurationExceeded = false

    val isActive: Boolean
        get() = state == VoiceState.LISTENING || state == VoiceState.PROCESSING

    /** Push-to-talk: нажатие. Возвращает true, если захват начался. */
    @Synchronized
    fun start(): Boolean {
        if (isMuted) {
            val error = VoiceError.muted()
            lastError = error
            notify { it.onError(error) }
            return false
        }
        if (isActive) return false

        lastError = null
        stopRequested = false
        maxDurationExceeded = false
        clearTranscriptLocked()
        clearTimersLocked()

        val focused = try {
            audioFocus.request { onAudioFocusLost() }
        } catch (_: Exception) {
            false
        }
        if (!focused) {
            failLocked(VoiceError.audioFocusDenied(), cancelRecognizer = false)
            return false
        }

        val now = clockMs()
        startDeadlineMs = now + config.startTimeoutMs
        speechDeadlineMs = null
        maxDeadlineMs = now + config.maxListeningMs
        finalDeadlineMs = null
        setStateLocked(VoiceState.LISTENING)
        try {
            recognizer.start(config.languageTag, this)
        } catch (e: Exception) {
            failLocked(
                VoiceError.recognizerStartFailed(e.javaClass.simpleName),
                cancelRecognizer = true,
            )
            return false
        }
        return true
    }

    /** Push-to-talk: отпускание кнопки. Ждём финальный результат до таймаута. */
    @Synchronized
    fun stop() {
        if (state != VoiceState.LISTENING) return
        stopRequested = true
        startDeadlineMs = null
        speechDeadlineMs = null
        maxDeadlineMs = null
        finalDeadlineMs = clockMs() + config.finalTimeoutMs
        setStateLocked(VoiceState.PROCESSING)
        try {
            recognizer.stopListening()
        } catch (e: Exception) {
            failLocked(
                VoiceError.recognizerStartFailed(e.javaClass.simpleName),
                cancelRecognizer = true,
            )
        }
    }

    /** Полная отмена: распознаватель сбрасывается, текст очищается. */
    @Synchronized
    fun cancel() {
        val wasActive = isActive
        clearTimersLocked()
        stopRequested = false
        maxDurationExceeded = false
        lastError = null
        clearTranscriptLocked()
        setStateLocked(VoiceState.STOPPED)
        if (wasActive) safeRecognizerCancel()
        audioFocus.abandon()
    }

    /** Mute: запретить захват и очистить незавершённые субтитры. */
    @Synchronized
    fun mute() {
        isMuted = true
        clearTranscriptLocked()
        if (isActive) {
            clearTimersLocked()
            stopRequested = false
            maxDurationExceeded = false
            setStateLocked(VoiceState.STOPPED)
            safeRecognizerCancel()
            audioFocus.abandon()
        }
    }

    @Synchronized
    fun unmute() {
        isMuted = false
    }

    @Synchronized
    fun setMuted(muted: Boolean) {
        if (muted) mute() else unmute()
    }

    /** Сброс ошибки/остановки в IDLE и очистка стенограммы. */
    @Synchronized
    fun reset() {
        val wasActive = isActive
        clearTimersLocked()
        stopRequested = false
        maxDurationExceeded = false
        clearTranscriptLocked()
        lastError = null
        if (wasActive) safeRecognizerCancel()
        audioFocus.abandon()
        setStateLocked(VoiceState.IDLE)
    }

    /** Очистить последние субтитры (без изменения состояния). */
    @Synchronized
    fun clearTranscript() {
        clearTranscriptLocked()
    }

    /** Освободить ресурсы распознавателя. */
    @Synchronized
    fun destroy() {
        val wasActive = isActive
        clearTimersLocked()
        if (wasActive) safeRecognizerCancel()
        audioFocus.abandon()
        try {
            recognizer.destroy()
        } catch (_: Exception) {
        }
        buffer.clear()
        lastSubtitle = null
        lastError = null
        stopRequested = false
        maxDurationExceeded = false
        state = VoiceState.IDLE
    }

    /**
     * Проверка таймаутов. Вызывается периодически (на Android — тикером
     * [VoiceInput]); в тестах — вручную после сдвига fake-часов.
     */
    @Synchronized
    fun tick(nowMs: Long = clockMs()) {
        when (state) {
            VoiceState.LISTENING -> {
                val startDeadline = startDeadlineMs
                if (startDeadline != null && nowMs >= startDeadline) {
                    failLocked(VoiceError.startTimeout(), cancelRecognizer = true)
                    return
                }
                val speechDeadline = speechDeadlineMs
                if (speechDeadline != null && nowMs >= speechDeadline) {
                    failLocked(VoiceError.noSpeechTimeout(), cancelRecognizer = true)
                    return
                }
                val maxDeadline = maxDeadlineMs
                if (maxDeadline != null && nowMs >= maxDeadline) {
                    beginMaxDurationStopLocked(nowMs)
                }
            }
            VoiceState.PROCESSING -> {
                val deadline = finalDeadlineMs
                if (deadline != null && nowMs >= deadline) {
                    failLocked(
                        if (maxDurationExceeded) {
                            VoiceError.maxDurationTimeout()
                        } else {
                            VoiceError.finalTimeout()
                        },
                        cancelRecognizer = true,
                    )
                }
            }
            else -> Unit
        }
    }

    /** Ближайший дедлайн активной фазы (null, если таймеров нет). */
    @Synchronized
    fun nextDeadlineMs(): Long? {
        val deadlines = when (state) {
            VoiceState.LISTENING -> listOfNotNull(startDeadlineMs, speechDeadlineMs, maxDeadlineMs)
            VoiceState.PROCESSING -> listOfNotNull(finalDeadlineMs)
            else -> emptyList()
        }
        return deadlines.minOrNull()
    }

    /** Структурированная ошибка для агента; null, если ошибки нет. */
    @Synchronized
    fun errorJson(): JSONObject? = lastError?.toJson()

    @Synchronized
    fun errorMessage(): String? = lastError?.toJsonString()

    @Synchronized
    fun overlayModel(): VoiceOverlayModel {
        val subtitle = lastSubtitle
        val error = lastError
        return VoiceOverlayModel(
            state = state,
            text = subtitle?.text.orEmpty(),
            finalText = subtitle?.finalText.orEmpty(),
            partialText = subtitle?.partialText.orEmpty(),
            isFinal = subtitle?.isFinal == true,
            muted = isMuted,
            error = error,
            errorJson = error?.toJsonString(),
        )
    }

    // --- Callback-и RecognizerPort ---

    @Synchronized
    override fun onReadyForSpeech() {
        if (state != VoiceState.LISTENING) return
        startDeadlineMs = null
        speechDeadlineMs = clockMs() + config.noSpeechTimeoutMs
    }

    @Synchronized
    override fun onBeginningOfSpeech() {
        if (state != VoiceState.LISTENING) return
        speechDeadlineMs = null
    }

    @Synchronized
    override fun onPartialResult(text: String) {
        if (state != VoiceState.LISTENING) return
        val snapshot = buffer.updatePartial(text, clockMs()) ?: return
        lastSubtitle = snapshot
        notify { it.onSubtitle(snapshot) }
    }

    @Synchronized
    override fun onFinalResult(text: String) {
        if (state != VoiceState.LISTENING && state != VoiceState.PROCESSING) return
        val snapshot = buffer.commitFinal(text, clockMs())
        if (snapshot != null) {
            lastSubtitle = snapshot
            notify { it.onSubtitle(snapshot) }
        }
        finishLocked()
    }

    @Synchronized
    override fun onError(code: RecognizerErrorCode, detail: String?) {
        if (state != VoiceState.LISTENING && state != VoiceState.PROCESSING) return
        failLocked(VoiceError.fromRecognizer(code, detail), cancelRecognizer = true)
    }

    @Synchronized
    override fun onEndOfSpeech() {
        if (state != VoiceState.LISTENING) return
        startDeadlineMs = null
        speechDeadlineMs = null
        maxDeadlineMs = null
        finalDeadlineMs = clockMs() + config.finalTimeoutMs
        setStateLocked(VoiceState.PROCESSING)
    }

    /** Колбэк аудиофокус-политики при потере фокуса. */
    @Synchronized
    fun onAudioFocusLost() {
        if (!isActive) return
        failLocked(VoiceError.audioFocusLost(), cancelRecognizer = true)
    }

    // --- Внутренние переходы (вызываются под synchronized) ---

    private fun beginMaxDurationStopLocked(nowMs: Long) {
        stopRequested = true
        maxDurationExceeded = true
        startDeadlineMs = null
        speechDeadlineMs = null
        maxDeadlineMs = null
        finalDeadlineMs = nowMs + config.finalTimeoutMs
        setStateLocked(VoiceState.PROCESSING)
        try {
            recognizer.stopListening()
        } catch (e: Exception) {
            failLocked(
                VoiceError.recognizerStartFailed(e.javaClass.simpleName),
                cancelRecognizer = true,
            )
        }
    }

    private fun finishLocked() {
        val target = if (stopRequested) VoiceState.STOPPED else VoiceState.IDLE
        clearTimersLocked()
        stopRequested = false
        maxDurationExceeded = false
        lastError = null
        audioFocus.abandon()
        setStateLocked(target)
    }

    private fun failLocked(error: VoiceError, cancelRecognizer: Boolean) {
        clearTimersLocked()
        stopRequested = false
        maxDurationExceeded = false
        lastError = error
        val discarded = buffer.discardPartial(clockMs())
        if (lastSubtitle?.partialText?.isNotEmpty() == true) {
            lastSubtitle = discarded
            if (discarded != null) {
                notify { it.onSubtitle(discarded) }
            } else {
                notify { it.onSubtitlesCleared() }
            }
        }
        audioFocus.abandon()
        setStateLocked(VoiceState.ERROR)
        if (cancelRecognizer) safeRecognizerCancel()
        notify { it.onError(error) }
    }

    private fun clearTimersLocked() {
        startDeadlineMs = null
        speechDeadlineMs = null
        maxDeadlineMs = null
        finalDeadlineMs = null
    }

    private fun clearTranscriptLocked() {
        val hadContent = lastSubtitle != null || buffer.hasContent()
        buffer.clear()
        lastSubtitle = null
        if (hadContent) notify { it.onSubtitlesCleared() }
    }

    private fun setStateLocked(newState: VoiceState) {
        if (state == newState) return
        state = newState
        notify { it.onStateChanged(newState) }
    }

    private fun safeRecognizerCancel() {
        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }
    }

    private inline fun notify(block: (Listener) -> Unit) {
        val target = listener ?: return
        try {
            block(target)
        } catch (_: Exception) {
            // Сбой слушателя не должен ломать машину состояний.
        }
    }
}

/**
 * Android-адаптер [RecognizerPort] поверх [SpeechRecognizer].
 * Работает без изменения AndroidManifest: если RECORD_AUDIO не выдан
 * (или не объявлен), возвращает структурированную ошибку PERMISSION_DENIED.
 */
class AndroidSpeechRecognizer(
    context: Context,
) : RecognizerPort {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var callback: RecognizerPort.Callback? = null

    @Volatile
    private var sessionId: Long = 0L

    override fun isAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext)

    override fun start(languageTag: String?, callback: RecognizerPort.Callback) {
        onMain {
            val token = ++sessionId
            this.callback = callback
            if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                callback.onError(
                    RecognizerErrorCode.PERMISSION_DENIED,
                    "RECORD_AUDIO permission is not granted",
                )
                return@onMain
            }
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                callback.onError(
                    RecognizerErrorCode.UNAVAILABLE,
                    "Speech recognition service is not available",
                )
                return@onMain
            }
            releaseRecognizerLocked()
            val created = try {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } catch (e: Exception) {
                callback.onError(RecognizerErrorCode.UNKNOWN, e.javaClass.simpleName)
                return@onMain
            }
            recognizer = created
            created.setRecognitionListener(object : RecognitionListener {
                private fun current(): Boolean = token == sessionId

                override fun onReadyForSpeech(params: Bundle?) {
                    if (current()) callback.onReadyForSpeech()
                }

                override fun onBeginningOfSpeech() {
                    if (current()) callback.onBeginningOfSpeech()
                }

                override fun onRmsChanged(rmsdB: Float) = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    if (current()) callback.onEndOfSpeech()
                }

                override fun onError(error: Int) {
                    if (current()) callback.onError(
                        mapError(error),
                        "SpeechRecognizer error $error",
                    )
                }

                override fun onResults(results: Bundle?) {
                    if (current()) callback.onFinalResult(firstResult(results))
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!current()) return
                    val text = firstResult(partialResults)
                    if (text.isNotEmpty()) callback.onPartialResult(text)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = buildIntent(languageTag)
            try {
                created.startListening(intent)
            } catch (e: Exception) {
                if (token == sessionId) {
                    releaseRecognizerLocked()
                    callback.onError(RecognizerErrorCode.UNKNOWN, e.javaClass.simpleName)
                }
            }
        }
    }

    override fun stopListening() {
        onMain {
            try {
                recognizer?.stopListening()
            } catch (_: Exception) {
            }
        }
    }

    override fun cancel() {
        onMain {
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
        }
    }

    override fun destroy() {
        onMain {
            sessionId++
            callback = null
            releaseRecognizerLocked()
        }
    }

    private fun buildIntent(languageTag: String?): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            languageTag?.trim()?.takeIf { it.isNotEmpty() }?.let {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, it)
            }
        }

    private fun firstResult(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            .orEmpty()

    private fun releaseRecognizerLocked() {
        val current = recognizer
        recognizer = null
        if (current != null) {
            try {
                current.cancel()
            } catch (_: Exception) {
            }
            try {
                current.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun mapError(error: Int): RecognizerErrorCode = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> RecognizerErrorCode.AUDIO
        SpeechRecognizer.ERROR_CLIENT -> RecognizerErrorCode.CLIENT
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> RecognizerErrorCode.PERMISSION_DENIED
        SpeechRecognizer.ERROR_NETWORK -> RecognizerErrorCode.NETWORK
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> RecognizerErrorCode.NETWORK_TIMEOUT
        SpeechRecognizer.ERROR_NO_MATCH -> RecognizerErrorCode.NO_MATCH
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> RecognizerErrorCode.BUSY
        SpeechRecognizer.ERROR_SERVER -> RecognizerErrorCode.SERVER
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> RecognizerErrorCode.SERVER_DISCONNECTED
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> RecognizerErrorCode.SPEECH_TIMEOUT
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> RecognizerErrorCode.TOO_MANY_REQUESTS
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        -> RecognizerErrorCode.LANGUAGE_UNAVAILABLE
        else -> RecognizerErrorCode.UNKNOWN
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}

/** Android-политика аудиофокуса: кратковременный эксклюзивный фокус на речь. */
class AndroidAudioFocusPolicy(context: Context) : AudioFocusPolicy {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null

    override fun request(onLoss: () -> Unit): Boolean {
        val manager = audioManager ?: return false
        abandon()
        val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                -> {
                    abandon()
                    onLoss()
                }
            }
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
        )
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
            .build()
        val granted = manager.requestAudioFocus(request) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) focusRequest = request
        return granted
    }

    override fun abandon() {
        val request = focusRequest ?: return
        focusRequest = null
        try {
            audioManager?.abandonAudioFocusRequest(request)
        } catch (_: Exception) {
        }
    }
}

/**
 * Публичный фасад голосового ввода для оверлея и агента.
 * Инициализируется один раз из MainActivity/сервиса; работает поверх
 * [VoiceSession] + Android-адаптеров (SpeechRecognizer, аудиофокус).
 */
object VoiceInput {
    /** Слушатель для оверлея субтитров и UI. */
    interface Listener {
        fun onStateChanged(state: VoiceState) {}
        fun onSubtitle(subtitle: VoiceSubtitle) {}
        fun onSubtitlesCleared() {}
        fun onError(error: VoiceError) {}
    }

    private const val TICK_INTERVAL_MS = 100L

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var tickerScheduled = false
    private val ticker = object : Runnable {
        override fun run() {
            synchronized(lock) { tickerScheduled = false }
            val current = session ?: return
            current.tick()
            if (current.isActive) scheduleTicker()
        }
    }

    @Volatile
    private var session: VoiceSession? = null

    fun isInitialized(): Boolean = session != null

    /** Создать сессию с Android-адаптерами (идемпотентно). */
    fun init(context: Context, config: VoiceConfig = VoiceConfig()): VoiceSession {
        synchronized(lock) {
            session?.let { return it }
            val appContext = context.applicationContext
            val created = VoiceSession(
                recognizer = AndroidSpeechRecognizer(appContext),
                audioFocus = AndroidAudioFocusPolicy(appContext),
                config = config,
                listener = object : VoiceSession.Listener {
                    override fun onStateChanged(state: VoiceState) {
                        if (state == VoiceState.LISTENING || state == VoiceState.PROCESSING) {
                            scheduleTicker()
                        } else {
                            cancelTicker()
                        }
                        dispatch { it.onStateChanged(state) }
                    }

                    override fun onSubtitle(subtitle: VoiceSubtitle) {
                        dispatch { it.onSubtitle(subtitle) }
                    }

                    override fun onSubtitlesCleared() {
                        dispatch { it.onSubtitlesCleared() }
                    }

                    override fun onError(error: VoiceError) {
                        dispatch { it.onError(error) }
                    }
                },
            )
            session = created
            return created
        }
    }

    /** Агент/UI: старт push-to-talk. */
    fun start(): Boolean = startPushToTalk()

    fun startPushToTalk(): Boolean {
        val current = session ?: return false
        val started = current.start()
        if (started) scheduleTicker()
        return started
    }

    /** Агент/UI: завершение push-to-talk (ожидание финала). */
    fun stop() {
        session?.stop()
    }

    fun stopPushToTalk() = stop()

    /** Отмена текущей сессии с очисткой незавершённых субтитров. */
    fun cancel() {
        session?.cancel()
        cancelTicker()
    }

    fun mute() {
        session?.mute()
        cancelTicker()
    }

    fun unmute() {
        session?.unmute()
    }

    fun toggleMute(): Boolean {
        val current = session ?: return false
        if (current.isMuted) current.unmute() else current.mute()
        return current.isMuted
    }

    fun isMuted(): Boolean = session?.isMuted ?: false

    val state: VoiceState get() = session?.state ?: VoiceState.IDLE

    val lastSubtitle: VoiceSubtitle? get() = session?.lastSubtitle

    val lastText: String get() = session?.lastText.orEmpty()

    val lastFinalText: String get() = session?.lastFinalText.orEmpty()

    val lastError: VoiceError? get() = session?.lastError

    /** Структурированный JSON ошибки для агента (или null). */
    fun errorJson(): JSONObject? = session?.errorJson()

    fun errorMessage(): String? = session?.errorMessage()

    /** Очистить сохранённые субтитры (приватность). */
    fun clearTranscript() {
        session?.clearTranscript()
    }

    fun reset() {
        session?.reset()
        cancelTicker()
    }

    /** Снимок для оверлея субтитров. */
    fun overlayModel(): VoiceOverlayModel = session?.overlayModel() ?: VoiceOverlayModel(
        state = VoiceState.IDLE,
        text = "",
        finalText = "",
        partialText = "",
        isFinal = false,
        muted = false,
        error = null,
        errorJson = null,
    )

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** Освободить распознаватель и подписки (например, при выходе). */
    fun shutdown() {
        cancelTicker()
        val current = session
        session = null
        current?.destroy()
        listeners.clear()
    }

    private fun scheduleTicker() {
        synchronized(lock) {
            if (tickerScheduled) return
            tickerScheduled = true
        }
        mainHandler.postDelayed(ticker, TICK_INTERVAL_MS)
    }

    private fun cancelTicker() {
        val handler = mainHandler
        handler.removeCallbacks(ticker)
        synchronized(lock) { tickerScheduled = false }
    }

    private inline fun dispatch(block: (Listener) -> Unit) {
        for (listener in listeners) {
            try {
                block(listener)
            } catch (_: Exception) {
            }
        }
    }
}
