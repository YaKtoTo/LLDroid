package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TaskQueueTest {
    private class FakeRunner : TaskRunner {
        val started = mutableListOf<String>()
        val starts = mutableListOf<Pair<QueueTask, TaskQueue.TaskHandle>>()
        val cancelled = mutableListOf<String>()
        var throwOnStart: ((QueueTask) -> Unit)? = null

        override fun start(task: QueueTask, handle: TaskQueue.TaskHandle) {
            started.add(task.id)
            starts.add(task to handle)
            throwOnStart?.invoke(task)
        }

        override fun cancel(taskId: String) {
            cancelled.add(taskId)
        }

        fun handle(id: String): TaskQueue.TaskHandle =
            starts.last { it.first.id == id }.second

        fun startCount(id: String): Int = started.count { it == id }
    }

    private class FakeClock(var now: Long = 1_000L) {
        fun read(): Long = now
    }

    @Test
    fun priorityThenFifoOrder() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("low", "Низкий", priority = 0, nowMs = clock.now)
        queue.submit("high", "Высокий", priority = 10, nowMs = clock.now)
        queue.submit("mid1", "Средний 1", priority = 5, nowMs = clock.now)
        queue.submit("mid2", "Средний 2", priority = 5, nowMs = clock.now)
        assertTrue(runner.started.isEmpty())

        queue.tick(clock.now)
        assertEquals(listOf("high"), runner.started)
        assertEquals(QueueTaskState.RUNNING, queue.get("high")?.state)

        runner.handle("high").succeed("ok")
        assertEquals(listOf("high", "mid1"), runner.started)
        runner.handle("mid1").succeed()
        assertEquals(listOf("high", "mid1", "mid2"), runner.started)
        runner.handle("mid2").succeed()
        assertEquals(listOf("high", "mid1", "mid2", "low"), runner.started)
        runner.handle("low").succeed()
        assertEquals(4, runner.started.size)
        assertTrue(queue.tasksInState(QueueTaskState.QUEUED).isEmpty())
        assertEquals(4, queue.tasksInState(QueueTaskState.DONE).size)
    }

    @Test
    fun respectsMaxParallelism() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "B", nowMs = clock.now)
        queue.submit("c", "C", nowMs = clock.now)
        queue.submit("d", "D", nowMs = clock.now)
        queue.tick(clock.now)

        assertEquals(listOf("a", "b"), runner.started)
        assertEquals(2, queue.runningCount())
        assertEquals(QueueTaskState.QUEUED, queue.get("c")?.state)

        runner.handle("a").succeed("A-done")
        assertEquals(listOf("a", "b", "c"), runner.started)
        assertEquals(2, queue.runningCount())

        // Увеличение лимита сразу запускает следующую ожидающую задачу.
        queue.maxParallel = 3
        assertEquals(listOf("a", "b", "c", "d"), runner.started)
        assertEquals(3, queue.runningCount())

        // Сверх лимита не запускается.
        queue.submit("e", "E", nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(QueueTaskState.QUEUED, queue.get("e")?.state)
        assertFalse(runner.started.contains("e"))

        runner.handle("b").succeed()
        assertEquals(QueueTaskState.RUNNING, queue.get("e")?.state)
    }

    @Test
    fun cancelQueuedAndRunningTasks() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "B", nowMs = clock.now)
        queue.submit("c", "C", nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(listOf("a", "b"), runner.started)

        val handleA = runner.handle("a")
        assertTrue(queue.cancel("a", clock.now + 1))
        assertEquals(QueueTaskState.CANCELLED, queue.get("a")?.state)
        assertEquals(listOf("a"), runner.cancelled)
        // Освободившийся слот занимает следующая задача.
        assertEquals(QueueTaskState.RUNNING, queue.get("c")?.state)
        // Поздний результат отменённой попытки игнорируется.
        assertFalse(handleA.succeed("late"))
        assertEquals(QueueTaskState.CANCELLED, queue.get("a")?.state)
        assertNull(queue.get("a")?.result)

        // Отмена в очереди: задача не запускается.
        val runner2 = FakeRunner()
        val queue2 = TaskQueue(runner2, clock::read, maxParallel = 1)
        queue2.submit("x", "X", nowMs = clock.now)
        queue2.submit("y", "Y", nowMs = clock.now)
        queue2.tick(clock.now)
        assertTrue(queue2.cancel("y", clock.now))
        runner2.handle("x").succeed()
        assertEquals(listOf("x"), runner2.started)
        assertEquals(QueueTaskState.CANCELLED, queue2.get("y")?.state)
        // Повторная отмена/отмена готовой задачи — false.
        assertFalse(queue2.cancel("y", clock.now))
        assertFalse(queue2.cancel("x", clock.now))
        // Отменённые не порождают уведомлений модели.
        assertTrue(queue2.drainNotices().none { it.taskId == "y" })
    }

    @Test
    fun retryRetryableFailureUntilSuccess() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("t", "Задача", maxAttempts = 3, nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(1, runner.handle("t").attempt)
        assertEquals(1, queue.get("t")?.attempts)

        assertTrue(runner.handle("t").fail("TEMP", "Временная ошибка", retryable = true))
        // Повтор без задержки стартует сразу, хендл новой попытки.
        assertEquals(2, runner.startCount("t"))
        val firstHandle = runner.starts.first { it.first.id == "t" }.second
        assertEquals(2, runner.handle("t").attempt)
        // Старый хендл не может завершить новую попытку.
        assertFalse(firstHandle.succeed("stale"))
        assertEquals(QueueTaskState.RUNNING, queue.get("t")?.state)

        assertTrue(runner.handle("t").fail("TEMP", "Ещё раз", retryable = true))
        assertEquals(3, runner.startCount("t"))
        assertEquals(3, queue.get("t")?.attempts)

        assertTrue(runner.handle("t").succeed("готово"))
        val done = queue.get("t")!!
        assertEquals(QueueTaskState.DONE, done.state)
        assertEquals("готово", done.result)
        assertEquals(3, done.attempts)
        assertNull(done.error)
        assertEquals(1, queue.drainNotices().size)
    }

    @Test
    fun retryStopsOnNonRetryableOrExhaustedAttempts() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit("fatal", "Фатальная", maxAttempts = 5, nowMs = clock.now)
        queue.submit("exhaust", "Исчерпано", maxAttempts = 2, nowMs = clock.now)
        queue.tick(clock.now)

        assertTrue(runner.handle("fatal").fail("BAD", "Нет доступа", retryable = false, hint = "Проверьте права"))
        val fatal = queue.get("fatal")!!
        assertEquals(QueueTaskState.ERROR, fatal.state)
        assertEquals(1, runner.startCount("fatal"))
        assertEquals("BAD", fatal.error?.code)
        assertEquals("Проверьте права", fatal.error?.hint)
        assertFalse(fatal.error!!.retryable)

        assertTrue(runner.handle("exhaust").fail("TEMP", "Сбой", retryable = true))
        assertEquals(2, runner.startCount("exhaust"))
        assertEquals(QueueTaskState.RUNNING, queue.get("exhaust")?.state)
        assertTrue(runner.handle("exhaust").fail("TEMP", "Сбой снова", retryable = true))
        val exhausted = queue.get("exhaust")!!
        assertEquals(QueueTaskState.ERROR, exhausted.state)
        assertEquals(2, runner.startCount("exhaust"))
        assertEquals(2, exhausted.attempts)
        assertEquals("Сбой снова", exhausted.error?.message)

        val notices = queue.drainNotices()
        assertEquals(2, notices.size)
        assertTrue(notices.all { it.state == QueueTaskState.ERROR })
        assertTrue(notices.any { it.toModelText().contains("BAD") })
        assertTrue(queue.drainNotices().isEmpty())
    }

    @Test
    fun delayedTaskAndRetryDelayUseInjectedClock() {
        val runner = FakeRunner()
        val clock = FakeClock(1_000L)
        val queue = TaskQueue(runner, clock::read, maxParallel = 1, retryDelayMs = 500L)
        queue.submit("later", "Позже", delayedAt = 5_000L, maxAttempts = 2, nowMs = clock.now)

        queue.tick(4_999L)
        assertTrue(runner.started.isEmpty())
        assertEquals(QueueTaskState.QUEUED, queue.get("later")?.state)

        queue.tick(5_000L)
        assertEquals(listOf("later"), runner.started)

        clock.now = 6_000L
        assertTrue(runner.handle("later").fail("TMP", "Повторить", retryable = true))
        val retried = queue.get("later")!!
        assertEquals(QueueTaskState.QUEUED, retried.state)
        assertEquals(6_500L, retried.delayedAt)

        queue.tick(6_499L)
        assertEquals(1, runner.startCount("later"))
        queue.tick(6_500L)
        assertEquals(2, runner.startCount("later"))
        assertEquals(QueueTaskState.RUNNING, queue.get("later")?.state)
    }

    @Test
    fun dependenciesRunAfterSuccessAndFailAfterError() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "Зависит от A", dependsOn = listOf("a"), nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(listOf("a"), runner.started)
        assertEquals(QueueTaskState.QUEUED, queue.get("b")?.state)

        runner.handle("a").succeed("res")
        assertEquals(listOf("a", "b"), runner.started)
        assertEquals(QueueTaskState.RUNNING, queue.get("b")?.state)

        // Зависимость упала — зависимые (каскадом) получают DEPENDENCY_FAILED.
        val runner2 = FakeRunner()
        val queue2 = TaskQueue(runner2, clock::read, maxParallel = 2)
        queue2.submit("root", "Корень", maxAttempts = 1, nowMs = clock.now)
        queue2.submit("child", "Ребёнок", dependsOn = listOf("root"), nowMs = clock.now)
        queue2.submit("grand", "Внук", dependsOn = listOf("child"), nowMs = clock.now)
        queue2.tick(clock.now)
        assertEquals(listOf("root"), runner2.started)

        runner2.handle("root").fail("BOOM", "Упал", retryable = false)
        assertEquals(QueueTaskState.ERROR, queue2.get("root")?.state)
        val child = queue2.get("child")!!
        val grand = queue2.get("grand")!!
        assertEquals(QueueTaskState.ERROR, child.state)
        assertEquals(TaskError.CODE_DEPENDENCY_FAILED, child.error?.code)
        assertEquals("root", child.error?.details?.get("dependency"))
        assertFalse(child.error!!.retryable)
        assertEquals(TaskError.CODE_DEPENDENCY_FAILED, grand.error?.code)
        assertEquals(listOf("root"), runner2.started)

        // Отмена зависимости-ожидающей задачи тоже валит зависимых.
        val runner3 = FakeRunner()
        val queue3 = TaskQueue(runner3, clock::read, maxParallel = 1)
        queue3.submit("first", "Первый", nowMs = clock.now)
        queue3.submit("dep", "Зависимый", dependsOn = listOf("first"), nowMs = clock.now)
        queue3.tick(clock.now)
        queue3.cancel("first", clock.now)
        assertEquals(TaskError.CODE_DEPENDENCY_FAILED, queue3.get("dep")?.error?.code)
        assertEquals(listOf("first"), runner3.started)
    }

    @Test
    fun stoppedTaskWaitsForDependencyAndCanBeRequeued() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("s", "Остановить", maxAttempts = 1, nowMs = clock.now)
        queue.submit("dep", "Зависимый", dependsOn = listOf("s"), nowMs = clock.now)
        queue.tick(clock.now)
        assertTrue(queue.stop("s", clock.now + 5))
        assertEquals(QueueTaskState.STOPPED, queue.get("s")?.state)
        assertEquals(5L + clock.now, queue.get("s")?.finishedAt)
        assertEquals(listOf("s"), runner.cancelled)
        // Зависимый от STOPPED ждёт, а не падает.
        assertEquals(QueueTaskState.QUEUED, queue.get("dep")?.state)
        // Поздний результат остановленной задачи игнорируется.
        assertFalse(runner.handle("s").succeed("late"))
        assertEquals(QueueTaskState.STOPPED, queue.get("s")?.state)

        assertTrue(queue.requeue("s", resetAttempts = true, nowMs = clock.now))
        assertEquals(2, runner.startCount("s"))
        assertEquals(QueueTaskState.RUNNING, queue.get("s")?.state)
        assertEquals(1, queue.get("s")?.attempts)
        runner.handle("s").succeed("ok")
        assertEquals(listOf("s", "s", "dep"), runner.started)
    }

    @Test
    fun stopAllAndStopRunning() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "B", nowMs = clock.now)
        queue.submit("c", "C", nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(3, queue.stopAll(clock.now))
        assertEquals(0, queue.runningCount())
        assertEquals(QueueTaskState.STOPPED, queue.get("a")?.state)
        assertEquals(QueueTaskState.STOPPED, queue.get("b")?.state)
        assertEquals(QueueTaskState.STOPPED, queue.get("c")?.state)
        assertEquals(listOf("a", "b"), runner.cancelled)

        // stopRunning освобождает слоты для ожидающих, а не останавливает очередь.
        val runner2 = FakeRunner()
        val queue2 = TaskQueue(runner2, clock::read, maxParallel = 1)
        queue2.submit("x", "X", nowMs = clock.now)
        queue2.submit("y", "Y", nowMs = clock.now)
        queue2.tick(clock.now)
        assertEquals(1, queue2.stopRunning(clock.now))
        assertEquals(QueueTaskState.STOPPED, queue2.get("x")?.state)
        assertEquals(listOf("x", "y"), runner2.started)
        assertEquals(QueueTaskState.RUNNING, queue2.get("y")?.state)
    }

    @Test
    fun runnerExceptionBecomesStructuredError() {
        val runner = FakeRunner()
        runner.throwOnStart = { throw IllegalStateException("boom") }
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("t", "Падает", maxAttempts = 2, nowMs = clock.now)
        queue.tick(clock.now)
        val task = queue.get("t")!!
        assertEquals(QueueTaskState.ERROR, task.state)
        assertEquals(TaskError.CODE_RUNNER_ERROR, task.error?.code)
        assertEquals("boom", task.error?.message)
        assertTrue(task.error!!.retryable)
        assertEquals(2, task.attempts)
        assertEquals(2, runner.startCount("t"))
    }

    @Test
    fun progressUpdatesTaskAndEmitsEvent() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val events = mutableListOf<TaskQueueEvent>()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.onEvent = { events.add(it) }
        queue.submit("t", "Прогресс", nowMs = clock.now)
        queue.tick(clock.now)
        val handle = runner.handle("t")
        assertTrue(handle.progress("шаг 1"))
        assertEquals("шаг 1", queue.get("t")?.progress)
        assertTrue(events.any { it is TaskQueueEvent.TaskProgress && it.progress == "шаг 1" })
        assertTrue(events.any { it is TaskQueueEvent.TaskQueued })
        assertTrue(events.any { it is TaskQueueEvent.TaskStarted })
        handle.succeed("done")
        assertEquals(1, events.count { it is TaskQueueEvent.TaskFinished })
        assertFalse(handle.progress("после завершения"))
        assertNull(queue.get("t")?.progress)
    }

    @Test
    fun submitValidatesIdsAndDependencies() {
        val runner = FakeRunner()
        val queue = TaskQueue(runner)
        queue.submit("a", "A")
        assertThrows(IllegalArgumentException::class.java) { queue.submit("a", "Дубль") }
        assertThrows(IllegalArgumentException::class.java) { queue.submit("", "Пусто") }
        assertThrows(IllegalArgumentException::class.java) { queue.submit("  ", "Пробелы") }
        assertThrows(IllegalArgumentException::class.java) {
            queue.submit("b", "B", dependsOn = listOf("missing"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            queue.submit("b", "B", dependsOn = listOf("b"))
        }
        assertTrue(queue.allTasks().size == 1)
    }

    @Test
    fun jsonRoundTripPersistsAllFields() {
        val runner = FakeRunner()
        val clock = FakeClock(10_000L)
        val queue = TaskQueue(runner, clock::read, maxParallel = 2)
        queue.submit(
            id = "a",
            title = "Первая",
            payload = "{\"x\":1}",
            priority = 7,
            delayedAt = 20_000L,
            maxAttempts = 3,
            nowMs = clock.now,
        )
        queue.submit("b", "Вторая", dependsOn = listOf("a"), nowMs = clock.now)
        queue.tick(clock.now)
        assertTrue(runner.started.isEmpty())
        clock.now = 25_000L
        queue.tick(clock.now)
        runner.handle("a").fail(
            TaskError(
                code = "NET",
                message = "Нет сети",
                retryable = false,
                hint = "Повторите позже",
                details = mapOf("host" to "example.com"),
            ),
        )
        assertEquals(QueueTaskState.ERROR, queue.get("a")?.state)

        val raw = queue.toJsonString()
        val snapshot = TaskQueueSnapshot.fromJsonString(raw)
        assertNotNull(snapshot)
        assertEquals(queue.allTasks(), snapshot!!.tasks)
        assertEquals(TaskQueueSnapshot.CURRENT_VERSION, snapshot.version)
        assertEquals(3L, snapshot.nextSequence)

        // Ошибка сериализуется структурно.
        val errorJson = TaskError.fromJson(JSONObject(raw).getJSONArray("tasks").getJSONObject(0).getJSONObject("error"))
        assertEquals("NET", errorJson?.code)
        assertEquals("Повторите позже", errorJson?.hint)
        assertEquals("example.com", errorJson?.details?.get("host"))

        val restored = TaskQueue.fromJsonString(raw, FakeRunner(), clock::read, maxParallel = 2, autoPump = false)
        assertNotNull(restored)
        assertEquals(queue.allTasks(), restored!!.allTasks())
    }

    @Test
    fun invalidJsonIsRejected() {
        assertNull(TaskQueueSnapshot.fromJsonString("{not json"))
        assertNull(TaskQueueSnapshot.fromJsonString("[]"))
        assertNull(TaskQueueSnapshot.fromJsonString(JSONObject().put("version", 2).put("tasks", org.json.JSONArray()).toString()))
        assertNull(TaskQueueSnapshot.fromJsonString(JSONObject().put("version", 1).toString()))
        assertNull(TaskQueue.fromJsonString("{bad", FakeRunner()))
    }

    @Test
    fun restoreRecoversRunningTaskAsQueuedAndContinuesSequence() {
        val runner = FakeRunner()
        val clock = FakeClock(2_000L)
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "B", dependsOn = listOf("a"), nowMs = clock.now)
        queue.tick(clock.now)
        assertEquals(QueueTaskState.RUNNING, queue.get("a")?.state)
        assertEquals(1, queue.get("a")?.attempts)
        val raw = queue.toJsonString()

        val runner2 = FakeRunner()
        val restored = TaskQueue.fromJsonString(raw, runner2, clock::read, maxParallel = 1, autoPump = false)!!
        assertEquals(QueueTaskState.QUEUED, restored.get("a")?.state)
        assertEquals(0, restored.get("a")?.attempts)
        assertNull(restored.get("a")?.startedAt)
        assertEquals(QueueTaskState.QUEUED, restored.get("b")?.state)
        assertTrue(runner2.started.isEmpty())

        // Новый id получает sequence больше сохранённых.
        restored.submit("c", "C", nowMs = clock.now)
        assertTrue(restored.get("c")!!.sequence > restored.get("b")!!.sequence)

        restored.tick(clock.now)
        assertEquals(listOf("a"), runner2.started)
        assertEquals(1, restored.get("a")?.attempts)
        runner2.handle("a").succeed()
        assertEquals(listOf("a", "b"), runner2.started)
    }

    @Test
    fun restoreAutoPumpsReadyTasks() {
        val runner = FakeRunner()
        val clock = FakeClock(3_000L)
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("a", "A", nowMs = clock.now)
        queue.tick(clock.now)
        val raw = queue.toJsonString()

        val runner2 = FakeRunner()
        val restored = TaskQueue.fromJsonString(raw, runner2, clock::read, maxParallel = 1)!!
        assertEquals(listOf("a"), runner2.started)
        assertEquals(QueueTaskState.RUNNING, restored.get("a")?.state)
    }

    @Test
    fun saveAndLoadFile() {
        val runner = FakeRunner()
        val clock = FakeClock(4_000L)
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("a", "Файл", priority = 3, nowMs = clock.now)
        val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "lldroid-taskqueue-test-${System.nanoTime()}")
        val file = File(dir, "tasks.json")
        try {
            assertTrue(queue.saveToFile(file))
            assertEquals(queue.toJsonString(), file.readText())

            val runner2 = FakeRunner()
            val loaded = TaskQueue.loadFromFile(file, runner2, clock::read, maxParallel = 1, autoPump = false)
            assertNotNull(loaded)
            assertEquals(queue.allTasks(), loaded!!.allTasks())
            loaded.tick(clock.now)
            assertEquals(listOf("a"), runner2.started)
        } finally {
            file.delete()
            dir.delete()
        }
        assertNull(TaskQueue.loadFromFile(File(file.parentFile, "missing.json"), FakeRunner()))
    }

    @Test
    fun pruneTerminalKeepsReferencedTasks() {
        val runner = FakeRunner()
        val clock = FakeClock()
        val queue = TaskQueue(runner, clock::read, maxParallel = 1)
        queue.submit("a", "A", nowMs = clock.now)
        queue.submit("b", "B", dependsOn = listOf("a"), delayedAt = clock.now + 1_000L, nowMs = clock.now)
        queue.tick(clock.now)
        runner.handle("a").succeed()
        assertEquals(QueueTaskState.DONE, queue.get("a")?.state)
        // b ещё в очереди (отложена) и ссылается на a — терминальную a удалять нельзя.
        assertEquals(0, queue.pruneTerminal())

        queue.tick(clock.now + 1_000L)
        assertEquals(listOf("a", "b"), runner.started)
        runner.handle("b").succeed()
        assertEquals(2, queue.pruneTerminal())
        assertTrue(queue.allTasks().isEmpty())
        assertNull(queue.get("a"))
    }

    private fun assertThrows(expected: Class<out Throwable>, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (expected.isInstance(e)) return
            throw AssertionError("Ожидалось ${expected.simpleName}, получено ${e.javaClass.simpleName}: ${e.message}", e)
        }
        throw AssertionError("Ожидалось исключение ${expected.simpleName}")
    }
}
