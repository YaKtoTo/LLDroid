package com.lldroid.agent

import java.util.Locale
import java.util.UUID

/**
 * Надёжный ввод текста и IME-действий без зависимостей от Android SDK.
 *
 * Модуль состоит из двух частей:
 *  - чистый планировщик ([ReliableInput.writeText], [ReliableInput.pressEnter]) с retry,
 *    проверкой фактического значения поля, маркером вставки и защитой от случайного Enter;
 *  - абстракции над платформой ([InputPlatform], [FieldReader], [TextWriter],
 *    [ClipboardPort], [ImeController]), которые адаптируются к AccessibilityService
 *    и ClipboardManager в ActionExecutor/LldroidAccessibilityService.
 *
 * Планировщик синхронный: вызывающий код запускает его на worker-потоке, а
 * [InputSleeper] выполняет паузы между попытками. Все вызовы платформы обёрнуты в
 * безопасные обёртки, поэтому исключения из Accessibility не роняют run и не
 * оставляют временный маркер в буфере обмена.
 */

// ---------------------------------------------------------------------------
// Лимиты и предварительная проверка текста
// ---------------------------------------------------------------------------

data class InputLimits(
    /** Максимум Unicode code points (эмодзи считается одним символом, а не суррогатной парой). */
    val maxCodePoints: Int = 20_000,
    /** Максимум байт UTF-8 — защита от переполнения Binder/полей ввода. */
    val maxUtf8Bytes: Int = 64 * 1024,
    /** Сколько раз пробовать ACTION_SET_TEXT до clipboard-fallback. */
    val setTextAttempts: Int = 2,
    /** Сколько раз пробовать вставку через буфер обмена (с новым маркером на попытку). */
    val pasteAttempts: Int = 2,
    /** Сколько раз пробовать удалить маркер из поля перед fallback на ACTION_SET_TEXT. */
    val markerDeleteAttempts: Int = 4,
    /** Пауза после действия перед чтением поля. */
    val settleMs: Long = 70L,
    /** Пауза между повторами. */
    val retryDelayMs: Long = 90L,
) {
    init {
        require(maxCodePoints > 0) { "maxCodePoints must be > 0" }
        require(maxUtf8Bytes > 0) { "maxUtf8Bytes must be > 0" }
        require(setTextAttempts >= 1) { "setTextAttempts must be >= 1" }
        require(pasteAttempts >= 1) { "pasteAttempts must be >= 1" }
        require(markerDeleteAttempts >= 1) { "markerDeleteAttempts must be >= 1" }
        require(settleMs >= 0L) { "settleMs must be >= 0" }
        require(retryDelayMs >= 0L) { "retryDelayMs must be >= 0" }
    }

    companion object {
        const val DEFAULT_MAX_CODE_POINTS = 20_000
        const val DEFAULT_MAX_UTF8_BYTES = 64 * 1024
        val DEFAULT = InputLimits()
    }
}

enum class InputTextIssue { NONE, INVALID_UNICODE, TOO_LONG }

data class PreparedInputText(
    val text: String,
    val issue: InputTextIssue = InputTextIssue.NONE,
    val message: String = "",
    /** Сколько завершающих переводов строк убрано (защита от случайного Enter). */
    val strippedTrailingNewlines: Int = 0,
    /** Сколько внутренних переводов строк заменено пробелами в однострочном режиме. */
    val replacedNewlines: Int = 0,
    /** Сколько управляющих C0/DEL символов удалено. */
    val removedControlChars: Int = 0,
) {
    val ok: Boolean get() = issue == InputTextIssue.NONE
}

object TextPreflight {
    /**
     * Готовит пользовательский текст к вводу:
     *  - отвергает непарные суррогаты (Android может упасть/исказить текст);
     *  - нормализует CRLF/CR/U+2028/U+2029 в `\n`;
     *  - удаляет завершающие переводы строк, если [stripTrailingNewlines] или [singleLine];
     *  - в [singleLine] заменяет оставшиеся переводы строк пробелами;
     *  - удаляет NUL и опасные управляющие символы, сохраняя `\n` и `\t`;
     *  - проверяет лимиты в code points и UTF-8 байтах.
     */
    fun prepare(
        raw: String,
        limits: InputLimits = InputLimits.DEFAULT,
        stripTrailingNewlines: Boolean = false,
        singleLine: Boolean = false,
    ): PreparedInputText {
        if (!isWellFormedUnicode(raw)) {
            return PreparedInputText(
                text = "",
                issue = InputTextIssue.INVALID_UNICODE,
                message = "text contains an unpaired UTF-16 surrogate",
            )
        }

        var normalized = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u2028', '\n')
            .replace('\u2029', '\n')

        var stripped = 0
        if (stripTrailingNewlines || singleLine) {
            var end = normalized.length
            while (end > 0 && normalized[end - 1] == '\n') {
                end--
                stripped++
            }
            if (end != normalized.length) normalized = normalized.substring(0, end)
        }

        var replaced = 0
        if (singleLine) {
            val sb = StringBuilder(normalized.length)
            for (ch in normalized) {
                if (ch == '\n') {
                    sb.append(' ')
                    replaced++
                } else {
                    sb.append(ch)
                }
            }
            normalized = sb.toString()
        }

        val cleaned = StringBuilder(normalized.length)
        var removedControls = 0
        for (ch in normalized) {
            val code = ch.code
            val unsafeC0 = code < 0x20 && ch != '\n' && ch != '\t'
            if (unsafeC0 || code == 0x7F) {
                removedControls++
            } else {
                cleaned.append(ch)
            }
        }
        val text = cleaned.toString()

        val codePoints = text.codePointCount(0, text.length)
        val utf8Bytes = text.toByteArray(Charsets.UTF_8).size
        if (codePoints > limits.maxCodePoints || utf8Bytes > limits.maxUtf8Bytes) {
            return PreparedInputText(
                text = "",
                issue = InputTextIssue.TOO_LONG,
                message = "text is too long: $codePoints code points / $utf8Bytes UTF-8 bytes " +
                    "(limit ${limits.maxCodePoints} / ${limits.maxUtf8Bytes})",
                strippedTrailingNewlines = stripped,
                replacedNewlines = replaced,
                removedControlChars = removedControls,
            )
        }
        return PreparedInputText(
            text = text,
            strippedTrailingNewlines = stripped,
            replacedNewlines = replaced,
            removedControlChars = removedControls,
        )
    }

    /** Проверяет, что в строке нет одиночных суррогатов (эмодзи и ZWJ-последовательности валидны). */
    fun isWellFormedUnicode(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return false
                i += 2
            } else if (Character.isLowSurrogate(c)) {
                return false
            } else {
                i++
            }
        }
        return true
    }
}

// ---------------------------------------------------------------------------
// Маркер вставки
// ---------------------------------------------------------------------------

/**
 * Генератор временных ASCII-маркеров вида `[[<seed><n>]]`.
 * Маркер виден в поле, не содержит переводов строк, уникален для каждой попытки
 * и достаточно короткий, чтобы не упираться в лимиты полей ввода.
 */
class MarkerGenerator(seed: String = defaultSeed()) {
    private val safeSeed: String = sanitizeSeed(seed)
    private var counter: Int = 0

    @Synchronized
    fun next(): String {
        counter++
        return "[[$safeSeed${counter.toString(36)}]]"
    }

    companion object {
        private fun defaultSeed(): String =
            UUID.randomUUID().toString().replace("-", "").take(8)

        private fun sanitizeSeed(seed: String): String {
            val filtered = seed.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            return if (filtered.isEmpty()) "m" else filtered.take(12)
        }
    }
}

// ---------------------------------------------------------------------------
// Абстракции над платформой
// ---------------------------------------------------------------------------

enum class ImeAction { DONE, GO, SEARCH, SEND, NEXT, PREVIOUS, UNSPECIFIED, NONE }

/**
 * Снимок сфокусированного поля.
 *
 * [text] = null означает, что значение прочитать нельзя (пароль/недоступный узел).
 * При [password] = true clipboard-проверка маркера невозможна — используется только
 * доверенный результат ACTION_SET_TEXT.
 */
data class FieldSnapshot(
    val text: String?,
    val editable: Boolean = true,
    val focused: Boolean = true,
    val password: Boolean = false,
    val imeAction: ImeAction? = null,
    val packageName: String = "",
) {
    val readable: Boolean get() = !password && text != null
}

interface FieldReader {
    /** Текущее сфокусированное поле ввода или null, если фокуса на редактируемом поле нет. */
    fun readFocusedField(): FieldSnapshot?
}

interface TextWriter {
    /** Пытается сфокусировать редактируемое поле, если фокус потерян. */
    fun focusEditableField(): Boolean

    /** ACTION_SET_TEXT: заменяет всё содержимое сфокусированного поля на [text]. */
    fun setText(text: String): Boolean

    /** Очищает сфокусированное поле (ACTION_SET_TEXT("") или выделить всё + удалить). */
    fun clearText(): Boolean

    /**
     * Вставляет текст из текущего буфера обмена в сфокусированное поле.
     * Адаптер может внутри использовать ACTION_PASTE, а при отказе — контекстное
     * меню Paste/Вставить (Termux/WebView). Метод должен завершиться после того,
     * как вставка реально инициирована, чтобы планировщик мог прочитать поле.
     */
    fun pasteFromClipboard(): Boolean

    /**
     * Удаляет [count] символов перед курсором (DEL/backspace, не Enter).
     * Должен вернуть true, если действие отправлено; фактический результат
     * планировщик всё равно проверяет чтением поля.
     */
    fun deleteBackward(count: Int): Boolean
}

interface ClipboardPort {
    /**
     * Сохраняет текущее содержимое буфера (если платформа позволяет) и кладёт
     * временный [text]. Возвращает false, если буфер обмена недоступен.
     */
    fun putTemporary(text: String, label: String): Boolean

    /**
     * Восстанавливает сохранённое содержимое или очищает буфер, если сохранить
     * его не удалось. Не должен оставлять временный маркер. Вызов идемпотентен.
     */
    fun restoreAfterTemporary(): Boolean
}

data class PixelBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isValid: Boolean get() = width > 0 && height > 0
}

enum class ImeKeySource { IME_WINDOW, APP_WINDOW }

enum class ImeKeyKind { IME_ACTION, ENTER, NEWLINE, UNKNOWN }

data class ImeKeyCandidate(
    val id: String,
    val labels: List<String>,
    val source: ImeKeySource,
    val clickable: Boolean,
    val bounds: PixelBounds? = null,
    val editable: Boolean = false,
    val kind: ImeKeyKind = ImeKeyClassifier.classify(labels),
    val action: ImeAction? = ImeKeyClassifier.actionFor(labels),
)

/**
 * Классификация подписей IME-клавиш (RU/EN) без Android-ресурсов.
 * Клавиши переноса строки ("New line"/"Перенос строки") никогда не считаются Enter-действием.
 */
object ImeKeyClassifier {
    private val ACTION_LABELS: Map<String, ImeAction> = mapOf(
        "done" to ImeAction.DONE,
        "готово" to ImeAction.DONE,
        "ok" to ImeAction.DONE,
        "ок" to ImeAction.DONE,
        "complete" to ImeAction.DONE,
        "завершить" to ImeAction.DONE,
        "go" to ImeAction.GO,
        "перейти" to ImeAction.GO,
        "переход" to ImeAction.GO,
        "вперёд" to ImeAction.GO,
        "вперед" to ImeAction.GO,
        "search" to ImeAction.SEARCH,
        "поиск" to ImeAction.SEARCH,
        "найти" to ImeAction.SEARCH,
        "искать" to ImeAction.SEARCH,
        "send" to ImeAction.SEND,
        "отправить" to ImeAction.SEND,
        "отправка" to ImeAction.SEND,
        "next" to ImeAction.NEXT,
        "далее" to ImeAction.NEXT,
        "следующий" to ImeAction.NEXT,
        "следующее" to ImeAction.NEXT,
        "previous" to ImeAction.PREVIOUS,
        "prev" to ImeAction.PREVIOUS,
        "назад" to ImeAction.PREVIOUS,
        "предыдущий" to ImeAction.PREVIOUS,
    )

    private val ACTION_SYMBOLS = setOf("→", "➤", "➔", "▸", "▶", "✓", "✔")
    private val ENTER_LABELS = setOf("enter", "return", "ввод")
    private val ENTER_SYMBOLS = setOf("↵", "⏎", "↩")
    private val NEWLINE_LABELS = setOf(
        "new line",
        "newline",
        "line break",
        "перенос строки",
        "новая строка",
        "enter a newline",
    )
    private val NEWLINE_SYMBOLS = setOf("↳", "⏎\\n")

    fun normalizeLabel(raw: String): String =
        raw.trim()
            .lowercase(Locale.ROOT)
            .replace("\uFE0F", "")
            .replace("\u200B", "")
            .replace("\u200D", "")
            .replace(Regex("\\s+"), " ")

    fun classify(labels: List<String>): ImeKeyKind {
        val normalized = labels.map(::normalizeLabel).filter { it.isNotEmpty() }
        if (normalized.isEmpty()) return ImeKeyKind.UNKNOWN
        if (normalized.any { it in NEWLINE_LABELS || it in NEWLINE_SYMBOLS }) {
            return ImeKeyKind.NEWLINE
        }
        if (normalized.any { it in ACTION_LABELS || it in ACTION_SYMBOLS }) {
            return ImeKeyKind.IME_ACTION
        }
        if (normalized.any { it in ENTER_LABELS || it in ENTER_SYMBOLS }) {
            return ImeKeyKind.ENTER
        }
        return ImeKeyKind.UNKNOWN
    }

    fun actionFor(labels: List<String>): ImeAction? {
        for (raw in labels) {
            val label = normalizeLabel(raw)
            ACTION_LABELS[label]?.let { return it }
        }
        return null
    }
}

/** Чистый выбор безопасной IME-клавиши из кандидатов окон. */
object ImeKeyMatcher {
    fun select(
        candidates: List<ImeKeyCandidate>,
        preferredAction: ImeAction? = null,
        allowEnterKeyFallback: Boolean = true,
        allowAppWindowFallback: Boolean = false,
        maxCandidates: Int = 3,
    ): List<ImeKeyCandidate> {
        if (maxCandidates <= 0) return emptyList()
        return candidates.asSequence()
            .filter { !it.editable }
            .filter { it.source == ImeKeySource.IME_WINDOW || allowAppWindowFallback }
            .filter {
                it.kind == ImeKeyKind.IME_ACTION ||
                    (allowEnterKeyFallback && it.kind == ImeKeyKind.ENTER)
            }
            .filter { it.clickable || it.bounds?.isValid == true }
            .distinctBy { it.id }
            .sortedWith(
                compareByDescending<ImeKeyCandidate> { score(it, preferredAction) }
                    .thenBy { it.id },
            )
            .take(maxCandidates)
            .toList()
    }

    private fun score(candidate: ImeKeyCandidate, preferredAction: ImeAction?): Int {
        var value = 0
        if (candidate.source == ImeKeySource.IME_WINDOW) value += 100
        when (candidate.kind) {
            ImeKeyKind.IME_ACTION -> value += 40
            ImeKeyKind.ENTER -> value += 20
            else -> Unit
        }
        val action = candidate.action ?: ImeKeyClassifier.actionFor(candidate.labels)
        if (preferredAction != null && action == preferredAction) value += 30
        if (candidate.clickable) value += 10
        if (candidate.bounds?.isValid == true) value += 5
        return value
    }
}

interface ImeController {
    /** Видна ли экранная клавиатура (используется только для порядка fallback в адаптере). */
    fun isImeVisible(): Boolean = true

    /**
     * ACTION_IME_ENTER на сфокусированном узле (Accessibility API 30+).
     * Возвращает результат performAction; фактический ввод проверяет планировщик.
     */
    fun performImeAction(): Boolean

    /** Кандидаты Enter/Done/Search из окон IME и (опционально) приложения. */
    fun findEnterKeyCandidates(): List<ImeKeyCandidate>

    /** Нажимает выбранную клавишу (ACTION_CLICK по узлу или tap по bounds). */
    fun pressKey(candidate: ImeKeyCandidate): Boolean
}

fun interface InputSleeper {
    fun sleep(ms: Long)
}

interface InputPlatform {
    val reader: FieldReader
    val writer: TextWriter
    val clipboard: ClipboardPort
    val ime: ImeController
    val sleeper: InputSleeper
}

// ---------------------------------------------------------------------------
// Результаты и опции
// ---------------------------------------------------------------------------

enum class InputMethod { ACTION_SET_TEXT, CLIPBOARD_MARKER }

enum class InputVerification { EXACT_TEXT, MARKER_AND_TEXT, ACTION_ONLY, NONE }

enum class WriteStatus { SUCCESS, SUCCESS_UNVERIFIED, FAILED }

enum class InputError {
    INVALID_UNICODE,
    TEXT_TOO_LONG,
    NO_EDITABLE_FIELD,
    NO_WRITE_METHOD,
    SET_TEXT_FAILED,
    FIELD_NOT_VERIFIED,
    PASSWORD_FIELD_UNVERIFIABLE,
    CLEAR_FAILED,
    CLIPBOARD_UNAVAILABLE,
    PASTE_FAILED,
    MARKER_NOT_FOUND,
    MARKER_CLEANUP_FAILED,
    ENTER_FAILED,
}

data class WriteOptions(
    val limits: InputLimits = InputLimits.DEFAULT,
    /** Автоматически убрать завершающие переводы строк: защита от случайного Enter. */
    val stripTrailingNewlines: Boolean = false,
    /** Однострочный режим: завершающие `\n` убираются, внутренние заменяются пробелами. */
    val singleLine: Boolean = false,
    val allowSetText: Boolean = true,
    val allowClipboardFallback: Boolean = true,
    /** Разрешить доверенный ACTION_SET_TEXT для пароля, когда поле нельзя прочитать. */
    val allowUnverifiedPasswordField: Boolean = true,
    val focusEditableIfNeeded: Boolean = true,
    val clipboardLabel: String = "LLDroid",
    /** После успешной записи выполнить IME-safe Enter. */
    val submitAfterWrite: Boolean = false,
    val enterOptions: EnterOptions = EnterOptions(),
)

data class WriteResult(
    val ok: Boolean,
    val status: WriteStatus,
    val method: InputMethod? = null,
    val verification: InputVerification = InputVerification.NONE,
    val attempts: Int = 0,
    val markerUsed: Boolean = false,
    val markerRemoved: Boolean? = null,
    /** null — буфер обмена не трогали; false — временный маркер не удалось убрать. */
    val clipboardCleaned: Boolean? = null,
    val strippedTrailingNewlines: Int = 0,
    val replacedNewlines: Int = 0,
    val removedControlChars: Int = 0,
    val enter: EnterResult? = null,
    val error: InputError? = null,
    val message: String = "",
)

enum class EnterStrategy { IME_ACTION, IME_WINDOW_KEY, APP_WINDOW_KEY }

enum class EnterError {
    NO_FOCUSED_FIELD,
    IME_ACTION_UNAVAILABLE,
    NO_IME_ACTION_KEY,
    PRESS_FAILED,
    ACCIDENTAL_NEWLINE,
}

data class EnterOptions(
    val imeActionAttempts: Int = 2,
    val preferredAction: ImeAction? = null,
    val allowEnterKeyFallback: Boolean = true,
    /** Fallback на кнопки Enter в окне приложения (например, Termux extra-keys). */
    val allowAppWindowFallback: Boolean = false,
    val guardAgainstNewline: Boolean = true,
    val maxKeyCandidates: Int = 3,
    val maxKeyPresses: Int = 3,
    val settleMs: Long = 90L,
    val retryDelayMs: Long = 80L,
)

data class EnterResult(
    val ok: Boolean,
    val strategy: EnterStrategy? = null,
    val attempts: Int = 0,
    val candidateId: String? = null,
    val newlineDetected: Boolean = false,
    val newlineRolledBack: Boolean = false,
    val error: EnterError? = null,
    val message: String = "",
)

/**
 * Распознавание случайного перевода строки после IME-действия.
 * Сравнивает поле до и после: изменение ровно на один `\n`/`\r\n` в любом месте
 * (в конце или в позиции курсора) считается случайным Enter.
 */
object NewlineGuard {
    fun detectInsertedNewline(before: String?, after: String?): Int? {
        if (before == null || after == null || before == after) return null
        val delta = after.length - before.length
        if (delta != 1 && delta != 2) return null
        if (delta == 1 && after == before + "\n") return 1
        if (delta == 2 && after == before + "\r\n") return 2
        if (delta == 1 && after == before + "\r") return 1

        for (i in after.indices) {
            val ch = after[i]
            if (ch == '\n') {
                val start = if (i > 0 && after[i - 1] == '\r') i - 1 else i
                if (after.removeRange(start, i + 1) == before) return i + 1 - start
            } else if (ch == '\r' && (i + 1 >= after.length || after[i + 1] != '\n')) {
                if (after.removeRange(i, i + 1) == before) return 1
            }
        }
        return null
    }
}

// ---------------------------------------------------------------------------
// Планировщик
// ---------------------------------------------------------------------------

object ReliableInput {
    fun writeText(
        rawText: String,
        platform: InputPlatform,
        options: WriteOptions = WriteOptions(),
        markerGenerator: MarkerGenerator = MarkerGenerator(),
    ): WriteResult {
        val limits = options.limits
        val prepared = TextPreflight.prepare(
            rawText = rawText,
            limits = limits,
            stripTrailingNewlines = options.stripTrailingNewlines || options.submitAfterWrite,
            singleLine = options.singleLine,
        )
        if (!prepared.ok) {
            val error = when (prepared.issue) {
                InputTextIssue.INVALID_UNICODE -> InputError.INVALID_UNICODE
                InputTextIssue.TOO_LONG -> InputError.TEXT_TOO_LONG
                InputTextIssue.NONE -> InputError.FIELD_NOT_VERIFIED
            }
            return WriteResult(
                ok = false,
                status = WriteStatus.FAILED,
                error = error,
                message = prepared.message,
                strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                replacedNewlines = prepared.replacedNewlines,
                removedControlChars = prepared.removedControlChars,
            )
        }
        val text = prepared.text
        if (!options.allowSetText && !options.allowClipboardFallback) {
            return WriteResult(
                ok = false,
                status = WriteStatus.FAILED,
                error = InputError.NO_WRITE_METHOD,
                message = "both ACTION_SET_TEXT and clipboard fallback are disabled",
                strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                replacedNewlines = prepared.replacedNewlines,
                removedControlChars = prepared.removedControlChars,
            )
        }

        var attempts = 0
        var field = safeRead(platform)
        if (field == null || !field.editable || !field.focused) {
            if (!options.focusEditableIfNeeded || !safeBool { platform.writer.focusEditableField() }) {
                return WriteResult(
                    ok = false,
                    status = WriteStatus.FAILED,
                    error = InputError.NO_EDITABLE_FIELD,
                    message = "no focused editable field",
                    attempts = attempts,
                    strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                    replacedNewlines = prepared.replacedNewlines,
                    removedControlChars = prepared.removedControlChars,
                )
            }
            sleep(platform, limits.settleMs)
            field = safeRead(platform)
            if (field == null || !field.editable || !field.focused) {
                return WriteResult(
                    ok = false,
                    status = WriteStatus.FAILED,
                    error = InputError.NO_EDITABLE_FIELD,
                    message = "editable field did not gain focus",
                    attempts = attempts,
                    strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                    replacedNewlines = prepared.replacedNewlines,
                    removedControlChars = prepared.removedControlChars,
                )
            }
        }

        var lastError: InputError = InputError.FIELD_NOT_VERIFIED
        var lastMessage = ""

        // 1. ACTION_SET_TEXT с проверкой фактического значения поля.
        if (options.allowSetText) {
            for (attempt in 1..limits.setTextAttempts) {
                attempts++
                val dispatched = safeBool { platform.writer.setText(text) }
                sleep(platform, limits.settleMs)
                val after = safeRead(platform)

                if (after != null && after.editable) {
                    if (after.password || after.text == null) {
                        if (dispatched) {
                            if (options.allowUnverifiedPasswordField) {
                                val result = finishWriteResult(
                                    platform = platform,
                                    ok = true,
                                    status = WriteStatus.SUCCESS_UNVERIFIED,
                                    method = InputMethod.ACTION_SET_TEXT,
                                    verification = InputVerification.ACTION_ONLY,
                                    attempts = attempts,
                                    prepared = prepared,
                                    options = options,
                                )
                                return result
                            }
                            lastError = InputError.PASSWORD_FIELD_UNVERIFIABLE
                            lastMessage = "password field cannot be verified and unverified input is disabled"
                            break
                        }
                    } else if (after.text == text) {
                        return finishWriteResult(
                            platform = platform,
                            ok = true,
                            status = WriteStatus.SUCCESS,
                            method = InputMethod.ACTION_SET_TEXT,
                            verification = InputVerification.EXACT_TEXT,
                            attempts = attempts,
                            prepared = prepared,
                            options = options,
                        )
                    }
                }

                lastError = if (dispatched) {
                    InputError.FIELD_NOT_VERIFIED
                } else {
                    InputError.SET_TEXT_FAILED
                }
                lastMessage = if (dispatched) {
                    "ACTION_SET_TEXT returned true, but field value differs"
                } else {
                    "ACTION_SET_TEXT rejected"
                }
                if (attempt < limits.setTextAttempts) sleep(platform, limits.retryDelayMs)
            }
            if (lastError == InputError.PASSWORD_FIELD_UNVERIFIABLE) {
                return WriteResult(
                    ok = false,
                    status = WriteStatus.FAILED,
                    error = lastError,
                    message = lastMessage,
                    attempts = attempts,
                    strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                    replacedNewlines = prepared.replacedNewlines,
                    removedControlChars = prepared.removedControlChars,
                )
            }
        } else {
            lastError = InputError.SET_TEXT_FAILED
            lastMessage = "ACTION_SET_TEXT is disabled"
        }

        if (!options.allowClipboardFallback) {
            val noMethod = if (!options.allowSetText) InputError.NO_WRITE_METHOD else lastError
            return WriteResult(
                ok = false,
                status = WriteStatus.FAILED,
                error = noMethod,
                message = lastMessage.ifEmpty { "clipboard fallback is disabled" },
                attempts = attempts,
                strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                replacedNewlines = prepared.replacedNewlines,
                removedControlChars = prepared.removedControlChars,
            )
        }

        // 2. Clipboard fallback: очистка -> временный маркер -> вставка -> проверка -> удаление маркера.
        val current = safeRead(platform)
        if (current == null || !current.editable) {
            return WriteResult(
                ok = false,
                status = WriteStatus.FAILED,
                error = InputError.NO_EDITABLE_FIELD,
                message = "editable field disappeared before clipboard fallback",
                attempts = attempts,
                strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                replacedNewlines = prepared.replacedNewlines,
                removedControlChars = prepared.removedControlChars,
            )
        }
        if (current.password || current.text == null) {
            return WriteResult(
                ok = false,
                status = WriteStatus.FAILED,
                error = InputError.PASSWORD_FIELD_UNVERIFIABLE,
                message = "field value is unreadable; marker verification is impossible",
                attempts = attempts,
                strippedTrailingNewlines = prepared.strippedTrailingNewlines,
                replacedNewlines = prepared.replacedNewlines,
                removedControlChars = prepared.removedControlChars,
            )
        }

        var markerUsed = false
        var markerRemoved: Boolean? = null
        var clipboardTouched = false
        var clipboardCleaned: Boolean? = null
        lastError = InputError.FIELD_NOT_VERIFIED
        lastMessage = ""

        try {
            for (pasteAttempt in 1..limits.pasteAttempts) {
                val beforeClear = safeRead(platform)
                if (beforeClear == null || !beforeClear.editable) {
                    lastError = InputError.NO_EDITABLE_FIELD
                    lastMessage = "editable field disappeared"
                    break
                }
                if (beforeClear.password || beforeClear.text == null) {
                    lastError = InputError.PASSWORD_FIELD_UNVERIFIABLE
                    lastMessage = "field value is unreadable"
                    break
                }
                if (beforeClear.text.isNotEmpty()) {
                    safeBool { platform.writer.clearText() }
                    sleep(platform, limits.settleMs)
                    val afterClear = safeRead(platform)
                    if (afterClear == null || !afterClear.editable) {
                        lastError = InputError.NO_EDITABLE_FIELD
                        lastMessage = "editable field disappeared after clear"
                        break
                    }
                    if (afterClear.password || afterClear.text == null) {
                        lastError = InputError.PASSWORD_FIELD_UNVERIFIABLE
                        lastMessage = "field value is unreadable after clear"
                        break
                    }
                    if (afterClear.text.isNotEmpty()) {
                        lastError = InputError.CLEAR_FAILED
                        lastMessage = "field is not empty after clear"
                        if (pasteAttempt < limits.pasteAttempts) {
                            sleep(platform, limits.retryDelayMs)
                            continue
                        }
                        break
                    }
                }

                attempts++
                val marker = markerGenerator.next()
                markerUsed = true
                val payload = text + marker

                val clipboardReady = safeBool {
                    platform.clipboard.putTemporary(payload, options.clipboardLabel)
                }
                if (!clipboardReady) {
                    lastError = InputError.CLIPBOARD_UNAVAILABLE
                    lastMessage = "clipboard is unavailable"
                    break
                }
                clipboardTouched = true

                val pasteRequested = safeBool { platform.writer.pasteFromClipboard() }
                sleep(platform, limits.settleMs)
                val afterPaste = safeRead(platform)

                if (afterPaste == null || !afterPaste.editable) {
                    lastError = InputError.FIELD_NOT_VERIFIED
                    lastMessage = "focused field disappeared after paste"
                } else if (afterPaste.password || afterPaste.text == null) {
                    lastError = InputError.PASSWORD_FIELD_UNVERIFIABLE
                    lastMessage = "field became unreadable after paste"
                } else if (afterPaste.text == payload) {
                    // Маркер реально вставился целиком — теперь убираем его из поля.
                    val removed = removeMarker(platform, text, marker, limits)
                    if (removed) {
                        markerRemoved = true
                        clipboardTouched = false
                        clipboardCleaned = cleanupClipboard(platform)
                        val result = finishWriteResult(
                            platform = platform,
                            ok = true,
                            status = WriteStatus.SUCCESS,
                            method = InputMethod.CLIPBOARD_MARKER,
                            verification = InputVerification.MARKER_AND_TEXT,
                            attempts = attempts,
                            prepared = prepared,
                            options = options,
                            markerUsed = markerUsed,
                            markerRemoved = markerRemoved,
                            clipboardCleaned = clipboardCleaned,
                        )
                        return result
                    }
                    markerRemoved = false
                    lastError = InputError.MARKER_CLEANUP_FAILED
                    lastMessage = "marker was pasted but could not be removed from the field"
                } else if (afterPaste.text.contains(marker)) {
                    lastError = InputError.FIELD_NOT_VERIFIED
                    lastMessage = "marker found, but field content differs from expected text"
                } else {
                    lastError = if (pasteRequested) {
                        InputError.MARKER_NOT_FOUND
                    } else {
                        InputError.PASTE_FAILED
                    }
                    lastMessage = if (pasteRequested) {
                        "pasted text does not contain the verification marker"
                    } else {
                        "paste action was rejected"
                    }
                }

                clipboardTouched = false
                clipboardCleaned = cleanupClipboard(platform)
                if (pasteAttempt < limits.pasteAttempts) {
                    if (lastError == InputError.PASSWORD_FIELD_UNVERIFIABLE ||
                        lastError == InputError.NO_EDITABLE_FIELD
                    ) {
                        break
                    }
                    sleep(platform, limits.retryDelayMs)
                }
            }
        } finally {
            if (clipboardTouched) {
                clipboardTouched = false
                clipboardCleaned = cleanupClipboard(platform)
            }
        }

        return WriteResult(
            ok = false,
            status = WriteStatus.FAILED,
            method = if (markerUsed) InputMethod.CLIPBOARD_MARKER else null,
            verification = InputVerification.NONE,
            attempts = attempts,
            markerUsed = markerUsed,
            markerRemoved = markerRemoved,
            clipboardCleaned = clipboardCleaned,
            strippedTrailingNewlines = prepared.strippedTrailingNewlines,
            replacedNewlines = prepared.replacedNewlines,
            removedControlChars = prepared.removedControlChars,
            error = lastError,
            message = lastMessage,
        )
    }

    fun pressEnter(
        platform: InputPlatform,
        options: EnterOptions = EnterOptions(),
    ): EnterResult {
        val initial = safeRead(platform)
        if (initial == null || !initial.editable || !initial.focused) {
            return EnterResult(
                ok = false,
                error = EnterError.NO_FOCUSED_FIELD,
                message = "no focused editable field",
            )
        }

        var attempts = 0
        val imeActionAttempts = options.imeActionAttempts.coerceAtLeast(0)

        // 1. ACCESSIBILITY ACTION_IME_ENTER: не вставляет символ, работает и без окна IME.
        for (attempt in 1..imeActionAttempts) {
            val before = safeRead(platform) ?: initial
            attempts++
            val dispatched = safeBool { platform.ime.performImeAction() }
            if (dispatched) {
                sleep(platform, options.settleMs)
                val after = safeRead(platform)
                val newlineLength = if (options.guardAgainstNewline) {
                    NewlineGuard.detectInsertedNewline(before.text, after?.text)
                } else {
                    null
                }
                if (newlineLength != null) {
                    val rolledBack = rollbackNewline(platform, before.text, newlineLength, options.settleMs)
                    return EnterResult(
                        ok = false,
                        strategy = EnterStrategy.IME_ACTION,
                        attempts = attempts,
                        newlineDetected = true,
                        newlineRolledBack = rolledBack,
                        error = EnterError.ACCIDENTAL_NEWLINE,
                        message = "IME action inserted a line break" +
                            if (rolledBack) " (rolled back)" else " (rollback failed)",
                    )
                }
                return EnterResult(
                    ok = true,
                    strategy = EnterStrategy.IME_ACTION,
                    attempts = attempts,
                )
            }
            if (attempt < imeActionAttempts) sleep(platform, options.retryDelayMs)
        }

        // 2. Поиск и нажатие IME action / Enter-кнопки среди кандидатов.
        val candidates = if (options.allowEnterKeyFallback) {
            val raw = try {
                platform.ime.findEnterKeyCandidates()
            } catch (_: Exception) {
                emptyList()
            }
            ImeKeyMatcher.select(
                candidates = raw,
                preferredAction = options.preferredAction,
                allowEnterKeyFallback = options.allowEnterKeyFallback,
                allowAppWindowFallback = options.allowAppWindowFallback,
                maxCandidates = options.maxKeyCandidates.coerceAtLeast(1),
            )
        } else {
            emptyList()
        }

        if (candidates.isEmpty()) {
            val error = if (!options.allowEnterKeyFallback) {
                EnterError.IME_ACTION_UNAVAILABLE
            } else {
                EnterError.NO_IME_ACTION_KEY
            }
            return EnterResult(
                ok = false,
                attempts = attempts,
                error = error,
                message = if (error == EnterError.IME_ACTION_UNAVAILABLE) {
                    "IME action is unavailable and Enter-key fallback is disabled"
                } else {
                    "IME action failed and no safe Enter/Done/Search key was found"
                },
            )
        }

        val maxPresses = options.maxKeyPresses.coerceAtLeast(1)
        for (candidate in candidates.take(maxPresses)) {
            val before = safeRead(platform) ?: initial
            attempts++
            val pressed = safeBool { platform.ime.pressKey(candidate) }
            if (!pressed) continue
            sleep(platform, options.settleMs)
            val after = safeRead(platform)
            val strategy = if (candidate.source == ImeKeySource.IME_WINDOW) {
                EnterStrategy.IME_WINDOW_KEY
            } else {
                EnterStrategy.APP_WINDOW_KEY
            }
            val newlineLength = if (options.guardAgainstNewline) {
                NewlineGuard.detectInsertedNewline(before.text, after?.text)
            } else {
                null
            }
            if (newlineLength != null) {
                val rolledBack = rollbackNewline(platform, before.text, newlineLength, options.settleMs)
                return EnterResult(
                    ok = false,
                    strategy = strategy,
                    attempts = attempts,
                    candidateId = candidate.id,
                    newlineDetected = true,
                    newlineRolledBack = rolledBack,
                    error = EnterError.ACCIDENTAL_NEWLINE,
                    message = "IME key inserted a line break" +
                        if (rolledBack) " (rolled back)" else " (rollback failed)",
                )
            }
            return EnterResult(
                ok = true,
                strategy = strategy,
                attempts = attempts,
                candidateId = candidate.id,
            )
        }

        return EnterResult(
            ok = false,
            attempts = attempts,
            error = EnterError.PRESS_FAILED,
            message = "could not press any IME action/Enter key",
        )
    }

    // -----------------------------------------------------------------------
    // Внутренние помощники
    // -----------------------------------------------------------------------

    private fun finishWriteResult(
        platform: InputPlatform,
        ok: Boolean,
        status: WriteStatus,
        method: InputMethod?,
        verification: InputVerification,
        attempts: Int,
        prepared: PreparedInputText,
        options: WriteOptions,
        markerUsed: Boolean = false,
        markerRemoved: Boolean? = null,
        clipboardCleaned: Boolean? = null,
    ): WriteResult {
        var enterResult: EnterResult? = null
        if (ok && options.submitAfterWrite) {
            enterResult = pressEnter(platform, options.enterOptions)
        }
        val finalOk = ok && (enterResult?.ok ?: true)
        val finalStatus = when {
            !ok -> status
            enterResult != null && !enterResult.ok -> WriteStatus.FAILED
            else -> status
        }
        return WriteResult(
            ok = finalOk,
            status = finalStatus,
            method = method,
            verification = verification,
            attempts = attempts,
            markerUsed = markerUsed,
            markerRemoved = markerRemoved,
            clipboardCleaned = clipboardCleaned,
            strippedTrailingNewlines = prepared.strippedTrailingNewlines,
            replacedNewlines = prepared.replacedNewlines,
            removedControlChars = prepared.removedControlChars,
            enter = enterResult,
            error = if (enterResult != null && !enterResult.ok) InputError.ENTER_FAILED else null,
            message = if (enterResult != null && !enterResult.ok) {
                "text was entered, but IME submit failed: ${enterResult.message}"
            } else {
                ""
            },
        )
    }

    private fun removeMarker(
        platform: InputPlatform,
        text: String,
        marker: String,
        limits: InputLimits,
    ): Boolean {
        var current = safeRead(platform)
        for (attempt in 1..limits.markerDeleteAttempts) {
            val value = current?.text ?: break
            if (value == text) return true
            if (!value.startsWith(text)) break
            val tail = value.substring(text.length)
            if (tail.isEmpty() || !marker.startsWith(tail)) break
            safeBool { platform.writer.deleteBackward(tail.length) }
            sleep(platform, limits.settleMs)
            current = safeRead(platform)
        }
        if (current?.text == text) return true

        // Fallback: некоторые поля (WebView/кастомные) не принимают DEL через
        // accessibility, но принимают ACTION_SET_TEXT после вставки.
        safeBool { platform.writer.setText(text) }
        sleep(platform, limits.settleMs)
        val after = safeRead(platform)
        return after?.let { !it.password && it.text == text } == true
    }

    private fun rollbackNewline(
        platform: InputPlatform,
        beforeText: String?,
        newlineLength: Int,
        settleMs: Long,
    ): Boolean {
        if (beforeText == null || newlineLength <= 0) return false
        safeBool { platform.writer.deleteBackward(newlineLength) }
        sleep(platform, settleMs)
        val now = safeRead(platform)
        return now != null && now.text == beforeText
    }

    private fun cleanupClipboard(platform: InputPlatform): Boolean {
        if (safeBool { platform.clipboard.restoreAfterTemporary() }) return true
        // Один повтор: адаптер мог не успеть с восстановлением, но маркер
        // в буфере обмена оставлять нельзя.
        return safeBool { platform.clipboard.restoreAfterTemporary() }
    }

    private fun safeRead(platform: InputPlatform): FieldSnapshot? =
        try {
            platform.reader.readFocusedField()
        } catch (_: Exception) {
            null
        }

    private fun safeBool(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (_: Exception) {
            false
        }

    private fun sleep(platform: InputPlatform, ms: Long) {
        if (ms <= 0L) return
        try {
            platform.sleeper.sleep(ms)
        } catch (_: Exception) {
        }
    }
}
