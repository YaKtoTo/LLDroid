package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SubagentsTest {

    private fun testRunner(block: (SubagentStepRequest) -> SubagentAction) =
        SubagentRunner { request -> block(request) }

    private fun collectingExecutor(calls: MutableList<SubagentToolCall> = CopyOnWriteArrayList()) =
        SubagentToolExecutor { call ->
            calls.add(call)
            "ok:${call.tool}:${call.arguments}"
        }

    @Test
    fun successRecordsStepsAndPropagatesOverrides() {
        val requests = Collections.synchronizedList(ArrayList<SubagentStepRequest>())
        val calls = Collections.synchronizedList(ArrayList<SubagentToolCall>())
        SubagentOrchestrator(
            runner = testRunner { request ->
                requests.add(request)
                when (request.stepNumber) {
                    1 -> SubagentAction.ToolCall("ui_dump", "{\"fast\":true}")
                    else -> SubagentAction.Final("Готово: экран снят")
                }
            },
            toolExecutor = collectingExecutor(calls),
        ).use { orchestrator ->
            val spec = SubagentSpec(
                task = "  Снять дамп экрана  ",
                role = "researcher",
                provider = "deepseek",
                model = "deepseek-v4-flash",
                allowedTools = setOf("ui_dump"),
                maxSteps = 5,
                timeoutMs = 5_000,
            )
            val result = orchestrator.run(spec, parentId = "main-chat")

            assertEquals(SubagentStatus.COMPLETED, result.status)
            assertTrue(result.isSuccess)
            assertEquals("Готово: экран снят", result.output)
            assertNull(result.error)
            assertEquals("researcher", result.role)
            assertEquals("Снять дамп экрана", result.task)
            assertEquals("deepseek", result.provider)
            assertEquals("deepseek-v4-flash", result.model)
            assertEquals("main-chat", result.parentId)

            assertEquals(2, result.steps.size)
            val toolStep = result.steps[0]
            assertEquals(1, toolStep.index)
            assertEquals(StepKind.TOOL_CALL, toolStep.kind)
            assertEquals("ui_dump", toolStep.tool)
            assertEquals("{\"fast\":true}", toolStep.arguments)
            assertEquals("ok:ui_dump:{\"fast\":true}", toolStep.output)
            assertNull(toolStep.error)

            val finalStep = result.steps[1]
            assertEquals(2, finalStep.index)
            assertEquals(StepKind.FINAL, finalStep.kind)
            assertEquals("Готово: экран снят", finalStep.text)

            assertEquals(1, calls.size)
            assertEquals("ui_dump", calls[0].tool)

            assertEquals(2, requests.size)
            assertEquals("researcher", requests[0].role)
            assertEquals("deepseek", requests[0].provider)
            assertEquals("deepseek-v4-flash", requests[0].model)
            assertEquals(1, requests[0].stepNumber)
            assertEquals(5, requests[0].maxSteps)
            assertTrue(requests[0].history.isEmpty())
            assertEquals(1, requests[1].history.size)
            assertEquals("ui_dump", requests[1].history[0].tool)

            val session = orchestrator.session(result.sessionId)
            assertNotNull(session)
            assertEquals(SubagentStatus.COMPLETED, session!!.status)
            assertEquals(2, session.steps.size)
            // Внешний родитель (не зарегистрированная сессия) — корневая глубина.
            assertEquals(0, session.depth)
        }
    }

    @Test
    fun runnerFailAndThrowProduceStructuredErrors() {
        SubagentOrchestrator(
            runner = testRunner { request ->
                if (request.sessionId.endsWith("1")) {
                    SubagentAction.Fail(
                        SubagentError("MODEL_REFUSED", "Model declined the task", "Rephrase"),
                    )
                } else {
                    error("boom")
                }
            },
        ).use { orchestrator ->
            val failed = orchestrator.run(SubagentSpec(task = "decline"))
            assertEquals(SubagentStatus.FAILED, failed.status)
            assertFalse(failed.isSuccess)
            assertEquals("MODEL_REFUSED", failed.error?.code)
            assertEquals(1, failed.steps.size)
            assertEquals(StepKind.ERROR, failed.steps[0].kind)
            assertEquals("MODEL_REFUSED", failed.steps[0].error?.code)
            assertNull(failed.output)

            val thrown = orchestrator.run(SubagentSpec(task = "crash"))
            assertEquals(SubagentStatus.FAILED, thrown.status)
            assertEquals(SubagentErrorCodes.RUNNER_ERROR, thrown.error?.code)
            assertTrue(thrown.error?.reason.orEmpty().contains("boom"))
            assertTrue(thrown.error?.retryable == true)
        }
    }

    @Test
    fun cancelInterruptsBlockingRunner() {
        val started = CountDownLatch(1)
        val runner = object : SubagentRunner {
            override fun nextStep(request: SubagentStepRequest): SubagentAction {
                started.countDown()
                Thread.sleep(10_000)
                return SubagentAction.Final("never")
            }
        }
        SubagentOrchestrator(runner = runner).use { orchestrator ->
            val session = orchestrator.spawn(SubagentSpec(task = "block", timeoutMs = 30_000))
            var result: SubagentResult? = null
            val worker = Thread {
                result = orchestrator.run(session.id)
            }
            worker.start()
            assertTrue(started.await(3, TimeUnit.SECONDS))

            assertEquals(SubagentStatus.RUNNING, orchestrator.session(session.id)?.status)
            assertTrue(orchestrator.cancel(session.id, "родитель отменил задачу"))
            worker.join(3_000)
            assertFalse(worker.isAlive)

            val cancelled = result!!
            assertEquals(SubagentStatus.CANCELLED, cancelled.status)
            assertEquals(SubagentErrorCodes.CANCELLED, cancelled.error?.code)
            assertEquals("родитель отменил задачу", cancelled.error?.reason)
            assertEquals(SubagentStatus.CANCELLED, orchestrator.session(session.id)?.status)
            assertFalse(orchestrator.cancel(session.id))
        }
    }

    @Test
    fun cancelPendingSessionDoesNotRunRunner() {
        val calls = AtomicInteger(0)
        SubagentOrchestrator(
            runner = testRunner {
                calls.incrementAndGet()
                SubagentAction.Final("done")
            },
        ).use { orchestrator ->
            val session = orchestrator.spawn(SubagentSpec(task = "pending"))
            assertTrue(orchestrator.cancel(session.id))
            val result = orchestrator.run(session.id)
            assertEquals(SubagentStatus.CANCELLED, result.status)
            assertEquals(SubagentErrorCodes.CANCELLED, result.error?.code)
            assertEquals(0, calls.get())
        }
    }

    @Test
    fun stepLimitStopsRunawayToolLoop() {
        val toolCalls = AtomicInteger(0)
        SubagentOrchestrator(
            runner = testRunner { SubagentAction.ToolCall("ui_dump") },
            toolExecutor = SubagentToolExecutor {
                toolCalls.incrementAndGet()
                "tree"
            },
        ).use { orchestrator ->
            val result = orchestrator.run(
                SubagentSpec(
                    task = "loop",
                    allowedTools = setOf("ui_dump"),
                    maxSteps = 2,
                    timeoutMs = 5_000,
                ),
            )
            assertEquals(SubagentStatus.FAILED, result.status)
            assertEquals(SubagentErrorCodes.STEP_LIMIT, result.error?.code)
            assertEquals(2, result.steps.size)
            assertEquals(2, toolCalls.get())
            assertTrue(result.steps.all { it.kind == StepKind.TOOL_CALL })
        }
    }

    @Test
    fun timeLimitProducesTimedOutResultWithoutHanging() {
        SubagentOrchestrator(
            runner = testRunner {
                Thread.sleep(10_000)
                SubagentAction.Final("late")
            },
            config = SubagentConfig(maxTimeoutMs = 5_000),
        ).use { orchestrator ->
            val start = System.currentTimeMillis()
            val result = orchestrator.run(SubagentSpec(task = "slow", timeoutMs = 80))
            val elapsed = System.currentTimeMillis() - start

            assertEquals(SubagentStatus.TIMED_OUT, result.status)
            assertEquals(SubagentErrorCodes.TIME_LIMIT, result.error?.code)
            assertNull(result.output)
            assertTrue("elapsed=$elapsed", elapsed < 2_000)
            assertEquals(SubagentStatus.TIMED_OUT, orchestrator.session(result.sessionId)?.status)
        }
    }

    @Test
    fun parallelChildrenRunConcurrentlyAndDeliverResultsToParent() {
        val bothStarted = CountDownLatch(2)
        val sharedTools = AtomicInteger(0)
        SubagentOrchestrator(
            runner = testRunner { request ->
                bothStarted.countDown()
                assertTrue(
                    "runner must be invoked concurrently",
                    bothStarted.await(3, TimeUnit.SECONDS),
                )
                if (request.stepNumber == 1) {
                    SubagentAction.ToolCall("ui_dump", request.role)
                } else {
                    SubagentAction.Final("result-${request.role}")
                }
            },
            toolExecutor = SubagentToolExecutor { call ->
                sharedTools.incrementAndGet()
                "tool-${call.arguments}"
            },
            config = SubagentConfig(maxParallel = 4),
        ).use { orchestrator ->
            val specs = listOf(
                SubagentSpec(task = "first", role = "alpha", allowedTools = setOf("ui_dump")),
                SubagentSpec(task = "second", role = "beta", allowedTools = setOf("ui_dump")),
            )
            val results = orchestrator.runParallel(specs, parentId = "main-chat")

            assertEquals(2, results.size)
            assertEquals(listOf("alpha", "beta"), results.map { it.role })
            assertTrue(results.all { it.status == SubagentStatus.COMPLETED })
            assertEquals(listOf("result-alpha", "result-beta"), results.map { it.output })
            assertEquals(2, sharedTools.get())

            val delivered = orchestrator.resultsForParent("main-chat")
            assertEquals(2, delivered.size)
            assertTrue(delivered.all { it.parentId == "main-chat" })

            val message = orchestrator.takeParentMessage("main-chat")
            assertNotNull(message)
            assertTrue(message!!.contains("result-alpha"))
            assertTrue(message.contains("result-beta"))
            assertTrue(message.contains("status=COMPLETED"))
            assertTrue(message.contains(results[0].sessionId))
            assertNull(orchestrator.takeParentMessage("main-chat"))
            assertTrue(orchestrator.resultsForParent("main-chat").isEmpty())
        }
    }

    @Test
    fun parallelLimitRejectsExcessChildren() {
        val release = CountDownLatch(1)
        val firstStarted = CountDownLatch(1)
        SubagentOrchestrator(
            runner = testRunner { request ->
                if (request.task == "hold") {
                    firstStarted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                SubagentAction.Final("done-${request.task}")
            },
            config = SubagentConfig(maxParallel = 1),
        ).use { orchestrator ->
            val holder = orchestrator.spawn(SubagentSpec(task = "hold", timeoutMs = 10_000))
            val other = orchestrator.spawn(SubagentSpec(task = "fast", timeoutMs = 5_000))
            val holderFuture = orchestrator.submit(holder.id)
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS))

            val rejected = orchestrator.run(other.id)
            assertEquals(SubagentStatus.FAILED, rejected.status)
            assertEquals(SubagentErrorCodes.MAX_PARALLEL, rejected.error?.code)
            assertTrue(rejected.error?.retryable == true)

            release.countDown()
            val ok = holderFuture.get(3, TimeUnit.SECONDS)
            assertEquals(SubagentStatus.COMPLETED, ok.status)
            assertEquals("done-hold", ok.output)
        }
    }

    @Test
    fun disallowedToolFailsWithStructuredErrorAndIsNotExecuted() {
        val calls = AtomicInteger(0)
        SubagentOrchestrator(
            runner = testRunner { SubagentAction.ToolCall("shell", "id") },
            toolExecutor = SubagentToolExecutor {
                calls.incrementAndGet()
                "root"
            },
        ).use { orchestrator ->
            val result = orchestrator.run(
                SubagentSpec(task = "hack", allowedTools = setOf("ui_dump")),
            )
            assertEquals(SubagentStatus.FAILED, result.status)
            assertEquals(SubagentErrorCodes.TOOL_NOT_ALLOWED, result.error?.code)
            assertTrue(result.error?.hint.orEmpty().contains("ui_dump"))
            assertEquals(0, calls.get())
            assertEquals(1, result.steps.size)
            val step = result.steps[0]
            assertEquals(StepKind.TOOL_CALL, step.kind)
            assertEquals("shell", step.tool)
            assertEquals(SubagentErrorCodes.TOOL_NOT_ALLOWED, step.error?.code)
            assertNull(step.output)
        }
    }

    @Test
    fun toolExecutorFailureIsStructured() {
        SubagentOrchestrator(
            runner = testRunner { SubagentAction.ToolCall("ui_dump") },
            toolExecutor = SubagentToolExecutor { throw IllegalStateException("service down") },
        ).use { orchestrator ->
            val result = orchestrator.run(
                SubagentSpec(task = "tool-crash", allowedTools = setOf("ui_dump")),
            )
            assertEquals(SubagentStatus.FAILED, result.status)
            assertEquals(SubagentErrorCodes.TOOL_FAILED, result.error?.code)
            assertTrue(result.error?.reason.orEmpty().contains("service down"))
            assertEquals(1, result.steps.size)
            assertEquals(SubagentErrorCodes.TOOL_FAILED, result.steps[0].error?.code)
        }
    }

    @Test
    fun recursionForbiddenByDepthAndInsideRunner() {
        val created = CopyOnWriteArrayList<String>()
        lateinit var orchestratorRef: SubagentOrchestrator
        val runner = SubagentRunner { request ->
            when (request.role) {
                "root" -> {
                    // Разрешённый ребёнок: глубина 1 при maxDepth=1.
                    val child = orchestratorRef.spawn(
                        SubagentSpec(task = "child", role = "child"),
                    )
                    created.add(child.id)
                    assertEquals(1, child.depth)
                    val childResult = orchestratorRef.run(child.id)
                    assertEquals(SubagentStatus.COMPLETED, childResult.status)
                    SubagentAction.Final("root-done")
                }
                "child" -> {
                    // Из потока ребёнка parentId подставляется автоматически,
                    // поэтому внук запрещён.
                    try {
                        orchestratorRef.spawn(SubagentSpec(task = "grandchild"))
                        fail("expected recursion rejection")
                    } catch (e: SubagentException) {
                        assertEquals(SubagentErrorCodes.RECURSION_FORBIDDEN, e.error.code)
                        created.add("rejected")
                    }
                    SubagentAction.Final("child-done")
                }
                else -> SubagentAction.Final("unexpected")
            }
        }
        SubagentOrchestrator(runner = runner).use { orchestrator ->
            orchestratorRef = orchestrator
            val root = orchestrator.run(
                SubagentSpec(task = "root-task", role = "root"),
                parentId = null,
            )
            assertEquals(SubagentStatus.COMPLETED, root.status)
            assertEquals("root-done", root.output)
            assertEquals(2, created.size)
            assertTrue(created.contains("rejected"))

            val rootSession = orchestrator.spawn(SubagentSpec(task = "r", role = "root"))
            val child = orchestrator.spawn(SubagentSpec(task = "c"), parentId = rootSession.id)
            assertEquals(1, child.depth)
            try {
                orchestrator.spawn(SubagentSpec(task = "g"), parentId = child.id)
                fail("expected SubagentException")
            } catch (e: SubagentException) {
                assertEquals(SubagentErrorCodes.RECURSION_FORBIDDEN, e.error.code)
            }
            assertEquals(1, orchestrator.session(rootSession.id)!!.childIds.size)
        }
    }

    @Test
    fun deadlockForbiddenWhenChildRunsSelfOrAncestor() {
        lateinit var orchestratorRef: SubagentOrchestrator
        lateinit var rootId: String
        val deadlockErrors = CopyOnWriteArrayList<String>()
        val runner = SubagentRunner { request ->
            when (request.role) {
                "root" -> {
                    val blocked = orchestratorRef.run(request.sessionId)
                    deadlockErrors.add(blocked.error?.code.orEmpty())
                    SubagentAction.Final("root-ok")
                }
                "child" -> {
                    val blocked = orchestratorRef.run(rootId)
                    deadlockErrors.add(blocked.error?.code.orEmpty())
                    if (blocked.error?.code != SubagentErrorCodes.DEADLOCK_FORBIDDEN) {
                        fail("expected DEADLOCK_FORBIDDEN, got ${blocked.error}")
                    }
                    SubagentAction.Final("child-ok")
                }
                else -> SubagentAction.Final("ok")
            }
        }
        SubagentOrchestrator(runner = runner).use { orchestrator ->
            orchestratorRef = orchestrator
            val root = orchestrator.spawn(SubagentSpec(task = "root", role = "root"))
            rootId = root.id
            val child = orchestrator.spawn(SubagentSpec(task = "child", role = "child"), rootId)
            val childResult = orchestrator.run(child.id)
            val rootResult = orchestrator.run(root.id)
            assertEquals(SubagentStatus.COMPLETED, childResult.status)
            assertEquals(SubagentStatus.COMPLETED, rootResult.status)
            assertEquals(
                listOf(SubagentErrorCodes.DEADLOCK_FORBIDDEN, SubagentErrorCodes.DEADLOCK_FORBIDDEN),
                deadlockErrors.toList(),
            )
        }
    }

    @Test
    fun validationAndUnknownSessionAreStructured() {
        SubagentOrchestrator(runner = testRunner { SubagentAction.Final("x") }).use { orchestrator ->
            try {
                orchestrator.spawn(SubagentSpec(task = "   "))
                fail("expected INVALID_TASK")
            } catch (e: SubagentException) {
                assertEquals(SubagentErrorCodes.INVALID_TASK, e.error.code)
            }
            try {
                orchestrator.spawn(SubagentSpec(task = "ok", maxSteps = 0))
                fail("expected INVALID_LIMITS")
            } catch (e: SubagentException) {
                assertEquals(SubagentErrorCodes.INVALID_LIMITS, e.error.code)
            }
            try {
                orchestrator.spawn(SubagentSpec(task = "ok", timeoutMs = 0))
                fail("expected INVALID_LIMITS")
            } catch (e: SubagentException) {
                assertEquals(SubagentErrorCodes.INVALID_LIMITS, e.error.code)
            }
            val unknown = orchestrator.run("subagent-missing")
            assertEquals(SubagentStatus.FAILED, unknown.status)
            assertEquals(SubagentErrorCodes.UNKNOWN_SESSION, unknown.error?.code)
            assertNull(orchestrator.session("subagent-missing"))
        }
    }

    @Test
    fun stepsAndResultSerializeRoundTrip() {
        val steps = listOf(
            SubagentStep(
                index = 1,
                kind = StepKind.TOOL_CALL,
                tool = "ui_dump",
                arguments = "{\"a\":1}",
                output = "<node/>",
                durationMs = 12,
            ),
            SubagentStep(
                index = 2,
                kind = StepKind.ERROR,
                error = SubagentError("TOOL_FAILED", "bad \"tool\"", "retry", true),
                durationMs = 3,
            ),
            SubagentStep(
                index = 3,
                kind = StepKind.FINAL,
                text = "Итог\nстрока",
                durationMs = 5,
            ),
        )
        val stepsJson = SubagentCodec.stepsToJson(steps)
        assertEquals(steps, SubagentCodec.stepsFromJson(stepsJson))

        val result = SubagentResult(
            sessionId = "subagent-7",
            status = SubagentStatus.FAILED,
            output = null,
            error = SubagentError("STEP_LIMIT", "limit", "hint"),
            steps = steps,
            durationMs = 20,
            provider = "deepseek",
            model = "deepseek-v4-pro",
            role = "worker",
            task = "test task",
            parentId = "main",
        )
        val restored = SubagentCodec.resultFromJson(SubagentCodec.resultToJson(result))
        assertEquals(result, restored)

        val errorJson = SubagentCodec.errorToJson(result.error!!)
        assertEquals(result.error, SubagentCodec.errorFromJson(errorJson))

        val parentText = SubagentCodec.formatForParent(result)
        assertTrue(parentText.contains("[subagent subagent-7]"))
        assertTrue(parentText.contains("status=FAILED"))
        assertTrue(parentText.contains("STEP_LIMIT"))
        assertTrue(parentText.contains("test task"))

        val okText = SubagentCodec.formatForParent(
            result.copy(status = SubagentStatus.COMPLETED, output = "готово", error = null),
        )
        assertTrue(okText.contains("готово"))
        assertTrue(okText.contains("status=COMPLETED"))
    }

    @Test
    fun listenerReceivesFinishedResult() {
        val seen = CopyOnWriteArrayList<SubagentResult>()
        SubagentOrchestrator(
            runner = testRunner { SubagentAction.Final("ok") },
            listener = { seen.add(it) },
        ).use { orchestrator ->
            val result = orchestrator.run(SubagentSpec(task = "listener"))
            assertEquals(1, seen.size)
            assertEquals(result, seen[0])
        }
    }
}
