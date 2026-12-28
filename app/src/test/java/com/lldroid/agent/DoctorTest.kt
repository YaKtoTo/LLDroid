package com.lldroid.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DoctorTest {
    private fun ok(ru: String = "Готово", en: String = "Ready") =
        DoctorOutcome(status = DoctorStatus.OK, summary = Localized(ru, en))

    private fun allOkProbes(): Map<DoctorCheckId, DoctorProbe> =
        DoctorCheckId.entries.associateWith { DoctorProbe { ok() } }

    @Test
    fun allOkProducesReportInStableOrder() = runBlocking {
        val report = DoctorEngine(
            probes = allOkProbes(),
            appVersion = "1.0.0",
            clock = { 1_700_000_000_000L },
        ).run(DoctorLang.RU)

        assertEquals(DoctorStatus.OK, report.overall)
        assertEquals("1.0.0", report.version)
        assertEquals(10, report.checks.size)
        assertEquals(DoctorCheckId.entries, report.checks.map { it.id })
        assertEquals(10, report.count(DoctorStatus.OK))
        assertEquals("2023-11-14T22:13:20Z", report.generatedAt)
    }

    @Test
    fun overallPriorityErrorWarnUnknown() {
        fun check(status: DoctorStatus) = DoctorCheckResult(
            id = DoctorCheckId.KEYS,
            status = status,
            summary = Localized("x", "x"),
        )
        assertEquals(
            DoctorStatus.OK,
            DoctorEngine.overallOf(listOf(check(DoctorStatus.OK))),
        )
        assertEquals(
            DoctorStatus.WARN,
            DoctorEngine.overallOf(listOf(check(DoctorStatus.OK), check(DoctorStatus.WARN))),
        )
        assertEquals(
            DoctorStatus.ERROR,
            DoctorEngine.overallOf(
                listOf(check(DoctorStatus.WARN), check(DoctorStatus.UNKNOWN), check(DoctorStatus.ERROR)),
            ),
        )
        assertEquals(
            DoctorStatus.UNKNOWN,
            DoctorEngine.overallOf(listOf(check(DoctorStatus.OK), check(DoctorStatus.UNKNOWN))),
        )
        assertEquals(DoctorStatus.UNKNOWN, DoctorEngine.overallOf(emptyList()))
    }

    @Test
    fun emptyOnlyFilterIsUnknownNotOk() = runBlocking {
        val report = DoctorEngine(probes = allOkProbes()).run(DoctorLang.EN, only = emptyList())
        assertTrue(report.checks.isEmpty())
        assertEquals(DoctorStatus.UNKNOWN, report.overall)
    }

    @Test
    fun missingProbeBecomesUnknownWithoutFixes() = runBlocking {
        val probes = allOkProbes() - DoctorCheckId.SHIZUKU
        val report = DoctorEngine(probes = probes).run(DoctorLang.EN)
        assertEquals(DoctorStatus.UNKNOWN, report.overall)
        val shizuku = report.checks.first { it.id == DoctorCheckId.SHIZUKU }
        assertEquals(DoctorStatus.UNKNOWN, shizuku.status)
        assertTrue(shizuku.summary.en.contains("not available"))
        assertTrue(shizuku.fixes.isEmpty())
    }

    @Test
    fun failingProbeBecomesUnknownAndOthersSurvive() = runBlocking {
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.ROOT] = DoctorProbe { throw IllegalStateException("boom") }
        val report = DoctorEngine(probes = probes).run(DoctorLang.RU)
        assertEquals(9, report.count(DoctorStatus.OK))
        val root = report.checks.first { it.id == DoctorCheckId.ROOT }
        assertEquals(DoctorStatus.UNKNOWN, root.status)
        assertTrue(root.summary.ru.contains("boom"))
        assertEquals("boom", root.details["error"])
        assertEquals(listOf(DoctorFixes.RERUN), root.fixes.map { it.id })
        assertEquals(DoctorStatus.UNKNOWN, report.overall)
    }

    @Test
    fun hangingProbeTimesOutAsUnknown() = runBlocking {
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.DEBIAN] = DoctorProbe {
            delay(5_000)
            ok()
        }
        val report = DoctorEngine(probes = probes, probeTimeoutMs = 60L).run(DoctorLang.RU)
        val debian = report.checks.first { it.id == DoctorCheckId.DEBIAN }
        assertEquals(DoctorStatus.UNKNOWN, debian.status)
        assertTrue(debian.summary.ru.contains("вовремя"))
        assertEquals(listOf(DoctorFixes.RERUN), debian.fixes.map { it.id })
        assertEquals(9, report.count(DoctorStatus.OK))
    }

    @Test
    fun probesRunConcurrently() = runBlocking {
        val bothStarted = CompletableDeferred<Unit>()
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.ACCESSIBILITY] = DoctorProbe {
            // Если движок запускает пробы последовательно, этот await упадёт по таймауту.
            withTimeout(2_000) { bothStarted.await() }
            ok()
        }
        probes[DoctorCheckId.OVERLAY] = DoctorProbe {
            bothStarted.complete(Unit)
            ok()
        }
        val report = DoctorEngine(probes = probes).run(DoctorLang.RU)
        assertEquals(DoctorStatus.OK, report.overall)
        assertEquals(DoctorStatus.OK, report.checks.first { it.id == DoctorCheckId.ACCESSIBILITY }.status)
    }

    @Test
    fun localizedTextAndFixesSwitchLanguage() = runBlocking {
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.ACCESSIBILITY] = DoctorProbe {
            DoctorOutcome(
                status = DoctorStatus.ERROR,
                summary = Localized(
                    "Служба выключена",
                    "Accessibility is off",
                ),
                hint = Localized("Включите в настройках", "Enable it in settings"),
                fixes = listOf(
                    DoctorFixAction(DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS),
                    DoctorFixAction(DoctorFixes.RERUN, Localized("Ещё раз", "Once more")),
                ),
            )
        }
        val engine = DoctorEngine(
            probes = probes,
            appVersion = "1.0.0",
            clock = { 1_700_000_000_000L },
        )
        val ru = engine.run(DoctorLang.RU)
        assertEquals(DoctorStatus.ERROR, ru.overall)
        val ruJson = JSONObject(ru.toJson(pretty = true))
        assertEquals("ru", ruJson.getString("language"))
        assertEquals("Error", ru.toJsonObject(DoctorLang.EN).getString("overallLabel"))
        assertEquals("Ошибка", ruJson.getString("overallLabel"))
        val ruCheck = ruJson.getJSONArray("checks").getJSONObject(0)
        assertEquals("accessibility", ruCheck.getString("id"))
        assertEquals("Специальные возможности", ruCheck.getString("title"))
        assertEquals("Служба выключена", ruCheck.getString("summary"))
        assertEquals("Включите в настройках", ruCheck.getString("hint"))
        assertEquals(
            DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS,
            ruCheck.getJSONArray("fixes").getJSONObject(0).getString("id"),
        )
        assertEquals(
            "Открыть специальные возможности",
            ruCheck.getJSONArray("fixes").getJSONObject(0).getString("label"),
        )
        assertEquals("Ещё раз", ruCheck.getJSONArray("fixes").getJSONObject(1).getString("label"))

        // EN-сериализация того же отчёта без повторного прогона.
        val enJson = JSONObject(ru.toJson(DoctorLang.EN))
        assertEquals("en", enJson.getString("language"))
        val enCheck = enJson.getJSONArray("checks").getJSONObject(0)
        assertEquals("Accessibility", enCheck.getString("title"))
        assertEquals("Accessibility is off", enCheck.getString("summary"))
        assertEquals("Enable it in settings", enCheck.getString("hint"))
        assertEquals(
            "Open accessibility settings",
            enCheck.getJSONArray("fixes").getJSONObject(0).getString("label"),
        )

        val en = engine.run(DoctorLang.EN)
        assertEquals(DoctorLang.EN, en.language)
        assertEquals("Accessibility is off", en.checks[0].summary.en)
        assertEquals("Служба выключена", en.checks[0].summary.ru)
    }

    @Test
    fun jsonStatusHasVersionTimeAndChecks() = runBlocking {
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.KEYS] = DoctorProbe {
            DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized("Нет ключа", "No key"),
                hint = Localized("Добавьте ключ", "Add a key"),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_API_SETTINGS)),
                details = mapOf("provider" to "deepseek", "hasKey" to "false"),
            )
        }
        val report = DoctorEngine(
            probes = probes,
            appVersion = "1.0.0-rc1",
            clock = { 1_700_000_000_000L },
        ).run(DoctorLang.EN)
        val json = JSONObject(report.toJson(pretty = true))
        assertEquals("lldroid.doctor", json.getString("schema"))
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals("1.0.0-rc1", json.getString("version"))
        assertEquals("2023-11-14T22:13:20Z", json.getString("generatedAt"))
        assertEquals(1_700_000_000_000L, json.getLong("timestamp"))
        assertEquals("WARN", json.getString("overall"))
        assertEquals("en", json.getString("language"))
        val summary = json.getJSONObject("summary")
        assertEquals(9, summary.getInt("ok"))
        assertEquals(1, summary.getInt("warn"))
        assertEquals(0, summary.getInt("error"))
        assertEquals(0, summary.getInt("unknown"))
        val checks = json.getJSONArray("checks")
        assertEquals(10, checks.length())
        assertEquals(
            DoctorCheckId.entries.map { it.wire },
            (0 until checks.length()).map { checks.getJSONObject(it).getString("id") },
        )
        val keys = checks.getJSONObject(checks.length() - 1)
        assertEquals("keys", keys.getString("id"))
        assertEquals("WARN", keys.getString("status"))
        assertEquals("Warning", keys.getString("statusLabel"))
        assertEquals("deepseek", keys.getJSONObject("details").getString("provider"))
        assertEquals("open_api_settings", keys.getJSONArray("fixes").getJSONObject(0).getString("id"))
        assertEquals("Open API keys", keys.getJSONArray("fixes").getJSONObject(0).getString("label"))
    }

    @Test
    fun onlySubsetRunsRequestedChecks() = runBlocking {
        val calls = AtomicInteger(0)
        val probes = allOkProbes().mapValues { (_, probe) ->
            DoctorProbe { lang -> calls.incrementAndGet(); probe.probe(lang) }
        }
        val report = DoctorEngine(probes = probes).run(
            lang = DoctorLang.RU,
            only = listOf(DoctorCheckId.OCR, DoctorCheckId.KEYS),
        )
        assertEquals(listOf(DoctorCheckId.OCR, DoctorCheckId.KEYS), report.checks.map { it.id })
        assertEquals(2, calls.get())
    }

    @Test
    fun runAsyncReportsResult() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val result = CompletableDeferred<Result<DoctorReport>>()
            DoctorEngine(probes = allOkProbes()).runAsync(
                scope = scope,
                lang = DoctorLang.RU,
                onDone = { result.complete(it) },
            )
            val report = withTimeout(3_000) { result.await() }.getOrThrow()
            assertEquals(DoctorStatus.OK, report.overall)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun controllerPublishesStateFlowAndJson() = runBlocking {
        val probes = allOkProbes().toMutableMap()
        probes[DoctorCheckId.OCR] = DoctorProbe {
            DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized("OCR не готов", "OCR is not ready"),
                fixes = listOf(DoctorFixAction(DoctorFixes.RETRY_OCR)),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = DoctorController(
                engine = DoctorEngine(probes = probes, appVersion = "1.0.0"),
                scope = scope,
            )
            controller.refresh(DoctorLang.RU)
            val state = withTimeout(3_000) {
                controller.state.first { !it.running && it.report != null }
            }
            assertNotNull(state.report)
            assertEquals(DoctorStatus.WARN, state.report?.overall)
            val json = JSONObject(controller.toJson() ?: "{}")
            assertEquals("WARN", json.getString("overall"))
            assertEquals(10, json.getJSONArray("checks").length())
            assertTrue(
                json.getJSONArray("checks").toString().contains(DoctorFixes.RETRY_OCR),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fixIdsAndLabelsAreHumanReadable() {
        assertEquals(16, DoctorFixes.all.size)
        DoctorFixes.all.forEach { id ->
            val ru = DoctorFixes.label(id, DoctorLang.RU)
            val en = DoctorFixes.label(id, DoctorLang.EN)
            assertFalse("RU label missing for $id", ru == id)
            assertFalse("EN label missing for $id", en == id)
            assertTrue(ru.isNotBlank())
            assertTrue(en.isNotBlank())
            assertFalse(ru == en)
        }
        DoctorCheckId.entries.forEach { id ->
            assertEquals(id, DoctorCheckId.fromWire(id.wire))
            assertTrue(DoctorChecks.title(id, DoctorLang.RU).isNotBlank())
            assertTrue(DoctorChecks.title(id, DoctorLang.EN).isNotBlank())
        }
    }
}
