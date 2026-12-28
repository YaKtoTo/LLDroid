package com.lldroid.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.TreeMap

/**
 * Ядро диагностики LLDroid (doctor).
 *
 * Файл намеренно не зависит от Android API: все проверки — это инъектированные
 * suspend-функции [DoctorProbe], поэтому движок полностью тестируется на JVM.
 * Android-пробы живут в [DoctorAndroid], UI — в DoctorScreen.kt.
 */

enum class DoctorLang(val code: String) {
    RU("ru"),
    EN("en"),
    ;

    companion object {
        fun fromCode(code: String?): DoctorLang =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: RU
    }
}

/** Строка на двух языках: русский — основной, английский — для внешних клиентов и EN-UI. */
data class Localized(val ru: String, val en: String) {
    fun text(lang: DoctorLang): String = if (lang == DoctorLang.RU) ru else en
}

enum class DoctorStatus {
    OK,
    WARN,
    ERROR,
    UNKNOWN,
    ;

    fun label(lang: DoctorLang): String = when (this) {
        OK -> if (lang == DoctorLang.RU) "В норме" else "OK"
        WARN -> if (lang == DoctorLang.RU) "Внимание" else "Warning"
        ERROR -> if (lang == DoctorLang.RU) "Ошибка" else "Error"
        UNKNOWN -> if (lang == DoctorLang.RU) "Неизвестно" else "Unknown"
    }
}

/** Стабильные идентификаторы проверок (используются в JSON и fix-колбэках). */
enum class DoctorCheckId(val wire: String) {
    ACCESSIBILITY("accessibility"),
    OVERLAY("overlay"),
    IME("ime"),
    OCR("ocr"),
    DEBIAN("debian"),
    ROOT("root"),
    SHIZUKU("shizuku"),
    CONNECTOR("connector"),
    MEMORY("memory"),
    KEYS("keys"),
    ;

    companion object {
        fun fromWire(wire: String): DoctorCheckId? = entries.firstOrNull { it.wire == wire }
    }
}

/** Стабильные id действий «исправить», которые обрабатывает интеграция. */
object DoctorFixes {
    const val OPEN_SETTINGS = "open_settings"
    const val OPEN_ACCESSIBILITY_SETTINGS = "open_accessibility_settings"
    const val OPEN_OVERLAY_SETTINGS = "open_overlay_settings"
    const val TOGGLE_OVERLAY = "toggle_overlay"
    const val OPEN_IME_SETTINGS = "open_ime_settings"
    const val RETRY_OCR = "retry_ocr"
    const val OPEN_DEBIAN_SETTINGS = "open_debian_settings"
    const val OPEN_PRIVILEGED_SETTINGS = "open_privileged_settings"
    const val OPEN_ROOT_SETTINGS = "open_root_settings"
    const val REQUEST_ROOT = "request_root"
    const val REQUEST_SHIZUKU = "request_shizuku"
    const val OPEN_SHIZUKU_SETTINGS = "open_shizuku_settings"
    const val OPEN_CONNECTOR_SETTINGS = "open_connector_settings"
    const val OPEN_API_SETTINGS = "open_api_settings"
    const val OPEN_MEMORY = "open_memory"
    const val RERUN = "rerun"

    val all: Set<String> = setOf(
        OPEN_SETTINGS,
        OPEN_ACCESSIBILITY_SETTINGS,
        OPEN_OVERLAY_SETTINGS,
        TOGGLE_OVERLAY,
        OPEN_IME_SETTINGS,
        RETRY_OCR,
        OPEN_DEBIAN_SETTINGS,
        OPEN_PRIVILEGED_SETTINGS,
        OPEN_ROOT_SETTINGS,
        REQUEST_ROOT,
        REQUEST_SHIZUKU,
        OPEN_SHIZUKU_SETTINGS,
        OPEN_CONNECTOR_SETTINGS,
        OPEN_API_SETTINGS,
        OPEN_MEMORY,
        RERUN,
    )

    private val labels: Map<String, Localized> = mapOf(
        OPEN_SETTINGS to Localized("Открыть настройки", "Open settings"),
        OPEN_ACCESSIBILITY_SETTINGS to Localized(
            "Открыть специальные возможности",
            "Open accessibility settings",
        ),
        OPEN_OVERLAY_SETTINGS to Localized(
            "Настройки значка",
            "Overlay bubble settings",
        ),
        TOGGLE_OVERLAY to Localized("Включить значок", "Enable bubble"),
        OPEN_IME_SETTINGS to Localized(
            "Настройки клавиатуры",
            "Keyboard settings",
        ),
        RETRY_OCR to Localized("Подготовить OCR", "Prepare OCR"),
        OPEN_DEBIAN_SETTINGS to Localized(
            "Открыть настройки Debian",
            "Open Debian settings",
        ),
        OPEN_PRIVILEGED_SETTINGS to Localized(
            "Настройки привилегий",
            "Privileged access settings",
        ),
        OPEN_ROOT_SETTINGS to Localized(
            "Настройки Root",
            "Root settings",
        ),
        REQUEST_ROOT to Localized("Запросить Root", "Request root"),
        REQUEST_SHIZUKU to Localized(
            "Запросить доступ Shizuku",
            "Request Shizuku access",
        ),
        OPEN_SHIZUKU_SETTINGS to Localized(
            "Настройки Shizuku",
            "Shizuku settings",
        ),
        OPEN_CONNECTOR_SETTINGS to Localized(
            "Открыть коннектор",
            "Open connector settings",
        ),
        OPEN_API_SETTINGS to Localized(
            "Открыть API-ключи",
            "Open API keys",
        ),
        OPEN_MEMORY to Localized("Открыть память", "Open memory"),
        RERUN to Localized("Проверить снова", "Run again"),
    )

    fun label(fixId: String, lang: DoctorLang): String =
        labels[fixId]?.text(lang) ?: fixId
}

data class DoctorFixAction(
    val id: String,
    val label: Localized? = null,
) {
    fun label(lang: DoctorLang): String = label?.text(lang) ?: DoctorFixes.label(id, lang)
}

/** Результат одной пробы. Проба сама выбирает статус и человеческий текст. */
data class DoctorOutcome(
    val status: DoctorStatus,
    val summary: Localized,
    val hint: Localized? = null,
    val fixes: List<DoctorFixAction> = emptyList(),
    val details: Map<String, String> = emptyMap(),
)

fun interface DoctorProbe {
    suspend fun probe(lang: DoctorLang): DoctorOutcome
}

data class DoctorCheckResult(
    val id: DoctorCheckId,
    val status: DoctorStatus,
    val summary: Localized,
    val hint: Localized? = null,
    val fixes: List<DoctorFixAction> = emptyList(),
    val details: Map<String, String> = emptyMap(),
    val durationMs: Long = 0L,
) {
    fun title(lang: DoctorLang = DoctorLang.RU): String = DoctorChecks.title(id, lang)
}

data class DoctorReport(
    val schemaVersion: Int = DOCTOR_SCHEMA_VERSION,
    val version: String,
    val generatedAtMs: Long,
    val durationMs: Long,
    val language: DoctorLang,
    val overall: DoctorStatus,
    val checks: List<DoctorCheckResult>,
) {
    val generatedAt: String get() = Instant.ofEpochMilli(generatedAtMs).toString()

    fun count(status: DoctorStatus): Int = checks.count { it.status == status }

    fun headline(lang: DoctorLang = language): String = when (overall) {
        DoctorStatus.OK -> if (lang == DoctorLang.RU) {
            "Всё готово к работе"
        } else {
            "Everything is ready"
        }
        DoctorStatus.WARN -> if (lang == DoctorLang.RU) {
            "Есть замечания — агент работает с ограничениями"
        } else {
            "Some warnings — the agent has limited capabilities"
        }
        DoctorStatus.ERROR -> if (lang == DoctorLang.RU) {
            "Есть критические проблемы"
        } else {
            "Critical problems found"
        }
        DoctorStatus.UNKNOWN -> if (lang == DoctorLang.RU) {
            "Не все проверки удалось выполнить"
        } else {
            "Not all checks could be completed"
        }
    }

    fun toJsonObject(lang: DoctorLang = language): JSONObject {
        val summary = JSONObject().apply {
            DoctorStatus.entries.forEach { put(it.name.lowercase(), count(it)) }
        }
        val checksJson = JSONArray()
        checks.forEach { check ->
            val item = JSONObject().apply {
                put("id", check.id.wire)
                put("title", check.title(lang))
                put("status", check.status.name)
                put("statusLabel", check.status.label(lang))
                put("summary", check.summary.text(lang))
                put("hint", check.hint?.text(lang) ?: "")
                put("fixes", JSONArray().apply {
                    check.fixes.forEach { fix ->
                        put(
                            JSONObject().apply {
                                put("id", fix.id)
                                put("label", fix.label(lang))
                            },
                        )
                    }
                })
                put(
                    "details",
                    JSONObject().apply {
                        check.details.forEach { (key, value) -> put(key, value) }
                    },
                )
                put("durationMs", check.durationMs)
            }
            checksJson.put(item)
        }
        return JSONObject().apply {
            put("schema", DOCTOR_SCHEMA)
            put("schemaVersion", schemaVersion)
            put("version", version)
            put("generatedAt", generatedAt)
            put("timestamp", generatedAtMs)
            put("durationMs", durationMs)
            put("language", lang.code)
            put("overall", overall.name)
            put("overallLabel", overall.label(lang))
            put("headline", headline(lang))
            put("summary", summary)
            put("checks", checksJson)
        }
    }

    fun toJson(lang: DoctorLang = language, pretty: Boolean = false): String {
        val obj = toJsonObject(lang)
        return if (pretty) obj.toString(2) else obj.toString()
    }
}

const val DOCTOR_SCHEMA = "lldroid.doctor"
const val DOCTOR_SCHEMA_VERSION = 1

/** Человеческие названия проверок. */
object DoctorChecks {
    fun title(id: DoctorCheckId, lang: DoctorLang = DoctorLang.RU): String =
        titleLocalized(id).text(lang)

    fun titleLocalized(id: DoctorCheckId): Localized = when (id) {
        DoctorCheckId.ACCESSIBILITY -> Localized("Специальные возможности", "Accessibility")
        DoctorCheckId.OVERLAY -> Localized("Плавающий значок", "Overlay bubble")
        DoctorCheckId.IME -> Localized("Клавиатура (IME)", "Keyboard (IME)")
        DoctorCheckId.OCR -> Localized("OCR (Tesseract)", "OCR (Tesseract)")
        DoctorCheckId.DEBIAN -> Localized("Debian (PRoot)", "Debian (PRoot)")
        DoctorCheckId.ROOT -> Localized("Root", "Root")
        DoctorCheckId.SHIZUKU -> Localized("Shizuku", "Shizuku")
        DoctorCheckId.CONNECTOR -> Localized("Коннектор (LACP)", "Connector (LACP)")
        DoctorCheckId.MEMORY -> Localized("Память агента", "Agent memory")
        DoctorCheckId.KEYS -> Localized("API-ключи", "API keys")
    }
}

/**
 * Асинхронный движок диагностики.
 *
 * Все пробы запускаются параллельно; упавшая/зависшая проба превращается в
 * UNKNOWN и не ломает остальные проверки. Порядок проверок стабилен —
 * совпадает с порядком [DoctorCheckId].
 */
class DoctorEngine(
    private val probes: Map<DoctorCheckId, DoctorProbe>,
    private val appVersion: String = "1.0.0",
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    private val probeDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun run(
        lang: DoctorLang = DoctorLang.RU,
        only: Collection<DoctorCheckId>? = null,
    ): DoctorReport = coroutineScope {
        val startedAt = clock()
        val ids = DoctorCheckId.entries.filter { only == null || it in only }
        val results = ids.map { id ->
            async(probeDispatcher) { measure(id, lang) }
        }.awaitAll()
        val finishedAt = clock()
        val overall = overallOf(results)
        DoctorReport(
            version = appVersion,
            generatedAtMs = finishedAt,
            durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
            language = lang,
            overall = overall,
            checks = results,
        )
    }

    /** Неблокирующий запуск для UI/daemon: результат приходит в [onDone]. */
    fun runAsync(
        scope: CoroutineScope,
        lang: DoctorLang = DoctorLang.RU,
        only: Collection<DoctorCheckId>? = null,
        onDone: (Result<DoctorReport>) -> Unit,
    ): Job = scope.launch(probeDispatcher) {
        val result = try {
            Result.success(run(lang, only))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
        onDone(result)
    }

    private suspend fun measure(id: DoctorCheckId, lang: DoctorLang): DoctorCheckResult {
        val start = clock()
        val outcome = try {
            val probe = probes[id]
            if (probe == null) {
                missingOutcome()
            } else {
                val result = withTimeoutOrNull(probeTimeoutMs) { probe.probe(lang) }
                result ?: timeoutOutcome()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failureOutcome(e)
        }
        return DoctorCheckResult(
            id = id,
            status = outcome.status,
            summary = outcome.summary,
            hint = outcome.hint,
            fixes = outcome.fixes,
            details = outcome.details,
            durationMs = (clock() - start).coerceAtLeast(0L),
        )
    }

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS = 5_000L

        fun overallOf(results: List<DoctorCheckResult>): DoctorStatus {
            val statuses = results.map { it.status }.toSet()
            return when {
                statuses.isEmpty() -> DoctorStatus.UNKNOWN
                DoctorStatus.ERROR in statuses -> DoctorStatus.ERROR
                DoctorStatus.WARN in statuses -> DoctorStatus.WARN
                DoctorStatus.UNKNOWN in statuses -> DoctorStatus.UNKNOWN
                else -> DoctorStatus.OK
            }
        }

        private fun missingOutcome() = DoctorOutcome(
            status = DoctorStatus.UNKNOWN,
            summary = Localized(
                "Проверка недоступна на этом устройстве",
                "This check is not available on this device",
            ),
            hint = Localized(
                "Проба не зарегистрирована в движке диагностики.",
                "No probe is registered in the diagnostics engine.",
            ),
        )

        private fun timeoutOutcome() = DoctorOutcome(
            status = DoctorStatus.UNKNOWN,
            summary = Localized(
                "Проверка не ответила вовремя",
                "The check timed out",
            ),
            hint = Localized(
                "Повторите диагностику; если повторяется — перезапустите приложение.",
                "Run diagnostics again; if it repeats, restart the app.",
            ),
            fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
        )

        private fun failureOutcome(error: Throwable) = DoctorOutcome(
            status = DoctorStatus.UNKNOWN,
            summary = Localized(
                "Не удалось выполнить проверку: ${error.message ?: error.javaClass.simpleName}",
                "Failed to run the check: ${error.message ?: error.javaClass.simpleName}",
            ),
            hint = Localized(
                "Повторите диагностику; подробности в журнале.",
                "Run diagnostics again; see log for details.",
            ),
            fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
            details = mapOf("error" to (error.message ?: error.javaClass.simpleName)),
        )
    }
}

/** Состояние экрана/подписчика диагностики. */
data class DoctorUiState(
    val running: Boolean = false,
    val report: DoctorReport? = null,
    val error: String? = null,
)

/** Небольшой контроллер для Compose и внешних подписчиков (StateFlow). */
class DoctorController(
    private val engine: DoctorEngine,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(DoctorUiState())
    val state: StateFlow<DoctorUiState> = _state.asStateFlow()

    private var job: Job? = null

    fun refresh(lang: DoctorLang, only: Collection<DoctorCheckId>? = null) {
        job?.cancel()
        _state.value = DoctorUiState(running = true, report = _state.value.report)
        job = scope.launch {
            try {
                val report = engine.run(lang, only)
                _state.value = DoctorUiState(running = false, report = report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = DoctorUiState(
                    running = false,
                    report = _state.value.report,
                    error = e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.value = _state.value.copy(running = false)
    }

    /** Последний отчёт в виде JSON для внешних клиентов (MCP / daemon / run). */
    fun toJson(lang: DoctorLang? = null, pretty: Boolean = false): String? {
        val report = _state.value.report ?: return null
        return report.toJson(lang ?: report.language, pretty)
    }
}
