package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
    private fun ok(raw: String): List<TodoStep> {
        val result = TodoWrite.parse(raw)
        assertTrue("expected success, got $result", result is TodoWriteResult.Success)
        return (result as TodoWriteResult.Success).steps
    }

    private fun err(raw: String): TodoWriteError {
        val result = TodoWrite.parse(raw)
        assertTrue("expected failure, got $result", result is TodoWriteResult.Failure)
        return (result as TodoWriteResult.Failure).error
    }

    @Test
    fun parseValidTodos() {
        val steps = ok(
            """
            {"todos":[
              {"id":"1","title":"Открыть настройки","status":"done"},
              {"id":"2","title":"Включить Accessibility","status":"active"},
              {"id":"3","title":"Проверить","status":"pending"}
            ]}
            """.trimIndent(),
        )
        assertEquals(3, steps.size)
        assertEquals(TodoStep("1", "Открыть настройки", TodoStatus.DONE), steps[0])
        assertEquals(TodoStatus.ACTIVE, steps[1].status)
        assertEquals(TodoStatus.PENDING, steps[2].status)
    }

    @Test
    fun parseSupportsAliasesAndDefaults() {
        val steps = ok(
            """
            {"steps":[
              {"id":" a ","content":" Шаг A ","status":"in_progress"},
              {"id":"b","text":"Шаг B","status":"completed"},
              {"id":"c","title":"Шаг C"},
              {"id":"d","title":"Шаг D","status":"error"}
            ]}
            """.trimIndent(),
        )
        assertEquals(listOf("a", "b", "c", "d"), steps.map { it.id })
        assertEquals("Шаг A", steps[0].title)
        assertEquals(TodoStatus.ACTIVE, steps[0].status)
        assertEquals(TodoStatus.DONE, steps[1].status)
        assertEquals(TodoStatus.PENDING, steps[2].status)
        assertEquals(TodoStatus.FAILED, steps[3].status)
    }

    @Test
    fun parseAcceptsRootArrayAndSerializeRoundTrips() {
        val original = listOf(
            TodoStep("1", "A", TodoStatus.PENDING),
            TodoStep("2", "B", TodoStatus.ACTIVE),
            TodoStep("3", "C", TodoStatus.FAILED),
        )
        val json = TodoWrite.serialize(original)
        assertEquals(3, json.getJSONArray("todos").length())
        assertEquals(original, ok(TodoWrite.serializeJson(original)))
        val rootArray = """[{"id":"1","title":"A","status":"pending"}]"""
        assertEquals(listOf(TodoStep("1", "A")), ok(rootArray))
    }

    @Test
    fun parseRejectsInvalidJsonAndShape() {
        assertEquals("EMPTY_INPUT", err("   ").code)
        assertEquals("INVALID_JSON", err("{not json").code)
        assertEquals("INVALID_JSON", err("\"string\"").code)
        assertEquals("INVALID_TODOS", err("{\"items\":[]}").code)
        val objError = TodoWrite.parse(JSONObject().put("foo", 1))
        assertEquals(
            "INVALID_TODOS",
            (objError as TodoWriteResult.Failure).error.code,
        )
    }

    @Test
    fun parseEnforcesStepLimits() {
        assertEquals("EMPTY_TODOS", err("{\"todos\":[]}").code)
        val tooMany = JSONObject().put(
            "todos",
            JSONArray().apply {
                for (i in 1..TodoWrite.MAX_STEPS + 1) {
                    put(JSONObject().put("id", "$i").put("title", "Шаг $i"))
                }
            },
        )
        assertEquals("TOO_MANY_STEPS", err(tooMany.toString()).code)

        val max = JSONArray().apply {
            for (i in 1..TodoWrite.MAX_STEPS) {
                put(JSONObject().put("id", "$i").put("title", "Шаг $i"))
            }
        }
        assertEquals(
            TodoWrite.MAX_STEPS,
            ok(JSONObject().put("todos", max).toString()).size,
        )
    }

    @Test
    fun parseRejectsBadSteps() {
        assertEquals(
            "INVALID_STEP",
            err("{\"todos\":[1]}").code,
        )
        assertEquals(
            "MISSING_ID",
            err("{\"todos\":[{\"title\":\"A\"}]}").code,
        )
        assertEquals(
            "MISSING_TITLE",
            err("{\"todos\":[{\"id\":\"1\",\"title\":\"  \"}]}").code,
        )
        assertEquals(
            "DUPLICATE_ID",
            err(
                "{\"todos\":[{\"id\":\"1\",\"title\":\"A\"},{\"id\":\"1\",\"title\":\"B\"}]}",
            ).code,
        )
        assertEquals(
            "TITLE_TOO_LONG",
            err(
                "{\"todos\":[{\"id\":\"1\",\"title\":\"${"x".repeat(TodoWrite.MAX_TITLE_LENGTH + 1)}\"}]}",
            ).code,
        )
        assertEquals(
            "ID_TOO_LONG",
            err(
                "{\"todos\":[{\"id\":\"${"i".repeat(TodoWrite.MAX_ID_LENGTH + 1)}\",\"title\":\"A\"}]}",
            ).code,
        )
    }

    @Test
    fun parseRejectsBadStatusAndMultipleActive() {
        val badStatus = err("{\"todos\":[{\"id\":\"1\",\"title\":\"A\",\"status\":\"paused\"}]}")
        assertEquals("INVALID_STATUS", badStatus.code)
        assertTrue(badStatus.retryable)
        val twoActive = err(
            """
            {"todos":[
              {"id":"1","title":"A","status":"active"},
              {"id":"2","title":"B","status":"active"}
            ]}
            """.trimIndent(),
        )
        assertEquals("MULTIPLE_ACTIVE", twoActive.code)
    }

    @Test
    fun errorJsonMatchesToolProtocolShape() {
        val error = err("{\"todos\":[]}")
        val json = error.toJson()
        assertFalse(json.getBoolean("ok"))
        val detail = json.getJSONObject("error")
        assertEquals("EMPTY_TODOS", detail.getString("code"))
        assertTrue(detail.getString("reason").isNotBlank())
        assertTrue(detail.getString("hint").isNotBlank())
        assertTrue(detail.getBoolean("retryable"))
        val parsedMessage = JSONObject(TodoWrite.errorMessage(error))
        assertEquals("EMPTY_TODOS", parsedMessage.getJSONObject("error").getString("code"))
    }

    @Test
    fun successJsonSummarizesProgress() {
        val steps = listOf(
            TodoStep("1", "A", TodoStatus.DONE),
            TodoStep("2", "B", TodoStatus.ACTIVE),
            TodoStep("3", "C", TodoStatus.PENDING),
        )
        val json = TodoWrite.successJson(steps)
        assertTrue(json.getBoolean("ok"))
        assertEquals(3, json.getInt("total"))
        assertEquals(1, json.getInt("done"))
        assertEquals(0, json.getInt("failed"))
        assertEquals("2", json.getString("active"))
        assertEquals("C", json.getString("next"))
        assertEquals(3, json.getJSONArray("todos").length())
    }

    @Test
    fun updateStatusIsIdempotentAndKeepsSingleActive() {
        val steps = listOf(
            TodoStep("1", "A", TodoStatus.ACTIVE),
            TodoStep("2", "B", TodoStatus.PENDING),
        )
        val same = TodoWrite.updateStatus(steps, "1", TodoStatus.ACTIVE)
        assertSame(steps, same)
        val unknown = TodoWrite.updateStatus(steps, "missing", TodoStatus.DONE)
        assertSame(steps, unknown)

        val activated = TodoWrite.updateStatus(steps, "2", TodoStatus.ACTIVE)
        assertEquals(TodoStatus.PENDING, activated.first { it.id == "1" }.status)
        assertEquals(TodoStatus.ACTIVE, activated.first { it.id == "2" }.status)
        assertSame(activated, TodoWrite.updateStatus(activated, "2", TodoStatus.ACTIVE))

        val done = TodoWrite.updateStatus(steps, "1", TodoStatus.DONE)
        assertEquals(TodoStatus.DONE, done.first { it.id == "1" }.status)
        assertEquals(TodoStatus.PENDING, done.first { it.id == "2" }.status)
    }

    @Test
    fun progressComputesCountsNextAndFraction() {
        val empty = TaskProgress()
        assertEquals(0f, empty.progress)
        assertFalse(empty.hasSteps)
        assertNull(empty.nextStep)

        val progress = TaskProgress(
            steps = listOf(
                TodoStep("1", "A", TodoStatus.DONE),
                TodoStep("2", "B", TodoStatus.ACTIVE),
                TodoStep("3", "C", TodoStatus.PENDING),
                TodoStep("4", "D", TodoStatus.FAILED),
                TodoStep("5", "E", TodoStatus.PENDING),
            ),
            running = true,
            startedAtMs = 1_000L,
        )
        assertEquals(5, progress.total)
        assertEquals(1, progress.doneCount)
        assertEquals(1, progress.failedCount)
        assertEquals("2", progress.activeStep?.id)
        assertEquals("3", progress.nextStep?.id)
        assertEquals(0.2f, progress.progress, 0.0001f)
        assertFalse(progress.allDone)

        val done = progress.copy(
            steps = progress.steps.map {
                if (it.status == TodoStatus.ACTIVE) it.copy(status = TodoStatus.DONE) else it
            },
        )
        assertEquals("5", done.nextStep?.id)
        assertEquals(0.4f, done.progress, 0.0001f)

        val allDone = TaskProgress(
            steps = listOf(TodoStep("1", "A", TodoStatus.DONE)),
            running = false,
            startedAtMs = 100L,
            finishedAtMs = 200L,
        )
        assertEquals(1f, allDone.progress)
        assertTrue(allDone.allDone)
        assertNull(allDone.nextStep)
    }

    @Test
    fun elapsedTicksWhileRunningAndFreezesAfterFinish() {
        val running = TaskProgress(running = true, startedAtMs = 5_000L)
        assertEquals(0L, running.elapsedMs(5_000L))
        assertEquals(4_200L, running.elapsedMs(9_200L))
        assertEquals("0:04", running.formattedElapsed(9_200L))

        val finished = running.copy(running = false, finishedAtMs = 8_000L)
        assertEquals(3_000L, finished.elapsedMs(99_000L))
        assertEquals(0L, TaskProgress().elapsedMs(5_000L))

        assertEquals("0:00", formatTaskElapsed(-10L))
        assertEquals("0:07", formatTaskElapsed(7_000L))
        assertEquals("1:05", formatTaskElapsed(65_000L))
        assertEquals("1:02:03", formatTaskElapsed(3_723_000L))
    }

    @Test
    fun reducerStartsRunAndAppliesTodos() {
        val started = TaskProgress().reduce(TaskProgressEvent.RunStarted(1_000L))
        assertTrue(started.running)
        assertEquals(1_000L, started.startedAtMs)
        assertEquals(0L, started.finishedAtMs)
        assertTrue(started.steps.isEmpty())

        val steps = listOf(
            TodoStep("1", "A", TodoStatus.ACTIVE),
            TodoStep("2", "B", TodoStatus.PENDING),
        )
        val updated = started.reduce(TaskProgressEvent.TodosUpdated(steps, 1_500L))
        assertEquals(steps, updated.steps)
        assertTrue(updated.running)
        assertEquals(1_000L, updated.startedAtMs)
        assertSame(updated, updated.reduce(TaskProgressEvent.TodosUpdated(steps, 1_600L)))

        // Обновление без предварительного RunStarted само запускает таймер.
        val auto = TaskProgress().reduce(TaskProgressEvent.TodosUpdated(steps, 2_000L))
        assertTrue(auto.running)
        assertEquals(2_000L, auto.startedAtMs)
    }

    @Test
    fun reducerRunFinishedMarksActiveDoneOrFailed() {
        val steps = listOf(
            TodoStep("1", "A", TodoStatus.DONE),
            TodoStep("2", "B", TodoStatus.ACTIVE),
            TodoStep("3", "C", TodoStatus.PENDING),
        )
        val running = TaskProgress(
            steps = steps,
            running = true,
            startedAtMs = 100L,
        )
        val ok = running.reduce(TaskProgressEvent.RunFinished(1_100L))
        assertFalse(ok.running)
        assertEquals(1_100L, ok.finishedAtMs)
        assertEquals(TodoStatus.DONE, ok.steps.first { it.id == "2" }.status)
        assertEquals(TodoStatus.PENDING, ok.steps.first { it.id == "3" }.status)
        assertEquals(1_000L, ok.elapsedMs(50_000L))
        assertSame(ok, ok.reduce(TaskProgressEvent.RunFinished(5_000L)))

        val failed = running.reduce(TaskProgressEvent.RunFinished(1_100L, failed = true))
        assertEquals(TodoStatus.FAILED, failed.steps.first { it.id == "2" }.status)
        assertFalse(failed.running)

        val beforeStart = TaskProgress().reduce(TaskProgressEvent.RunFinished(1_100L))
        assertFalse(beforeStart.running)
        assertEquals(1_100L, beforeStart.finishedAtMs)
        assertEquals(0L, beforeStart.elapsedMs(9_000L))
    }

    @Test
    fun reducerTodoWriteEventParsesAndIgnoresInvalid() {
        val started = TaskProgress().reduce(TaskProgressEvent.RunStarted(100L))
        val raw = """
            {"todos":[{"id":"1","title":"A","status":"active"},{"id":"2","title":"B"}]}
        """.trimIndent()
        val updated = started.reduce(TaskProgressEvent.TodoWriteEvent(raw, 200L))
        assertEquals(2, updated.total)
        assertEquals("1", updated.activeStep?.id)
        assertEquals("B", updated.nextStep?.title)

        val bad = updated.reduce(TaskProgressEvent.TodoWriteEvent("{oops", 300L))
        assertSame(updated, bad)
        val invalidStatus = updated.reduce(
            TaskProgressEvent.TodoWriteEvent(
                "{\"todos\":[{\"id\":\"1\",\"title\":\"A\",\"status\":\"paused\"}]}",
                300L,
            ),
        )
        assertSame(updated, invalidStatus)
    }

    @Test
    fun reducerStepStatusChangedIsIdempotent() {
        val steps = listOf(
            TodoStep("1", "A", TodoStatus.ACTIVE),
            TodoStep("2", "B", TodoStatus.PENDING),
        )
        val state = TaskProgress(steps = steps, running = true, startedAtMs = 100L)
        val unchanged = state.reduce(TaskProgressEvent.StepStatusChanged("1", TodoStatus.ACTIVE, 200L))
        assertSame(state, unchanged)
        val unknown = state.reduce(TaskProgressEvent.StepStatusChanged("nope", TodoStatus.DONE, 200L))
        assertSame(state, unknown)

        val moved = state.reduce(TaskProgressEvent.StepStatusChanged("2", TodoStatus.ACTIVE, 200L))
        assertEquals(TodoStatus.PENDING, moved.steps.first { it.id == "1" }.status)
        assertEquals(TodoStatus.ACTIVE, moved.steps.first { it.id == "2" }.status)
        assertSame(
            moved,
            moved.reduce(TaskProgressEvent.StepStatusChanged("2", TodoStatus.ACTIVE, 300L)),
        )

        // После завершения run смена статуса не перезапускает таймер.
        val finished = state.reduce(TaskProgressEvent.RunFinished(500L))
        val late = finished.reduce(TaskProgressEvent.StepStatusChanged("2", TodoStatus.PENDING, 900L))
        assertFalse(late.running)
        assertEquals(500L, late.finishedAtMs)
        assertEquals(TodoStatus.PENDING, late.steps.first { it.id == "2" }.status)
    }

    @Test
    fun reducerResetAndDuplicateRunStarted() {
        val steps = listOf(TodoStep("1", "A", TodoStatus.ACTIVE))
        val first = TaskProgress().reduce(TaskProgressEvent.RunStarted(100L))
        val withSteps = first.reduce(TaskProgressEvent.TodosUpdated(steps, 200L))
        // Повторный RunStarted с той же меткой не стирает чек-лист.
        assertSame(withSteps, withSteps.reduce(TaskProgressEvent.RunStarted(100L)))
        val newRun = withSteps.reduce(TaskProgressEvent.RunStarted(900L))
        assertTrue(newRun.steps.isEmpty())
        assertEquals(900L, newRun.startedAtMs)

        val reset = newRun.reduce(TaskProgressEvent.Reset)
        assertEquals(TaskProgress(), reset)
        assertSame(reset, reset.reduce(TaskProgressEvent.Reset))
        assertNotNull(reset)
    }
}
