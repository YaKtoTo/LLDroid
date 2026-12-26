package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartScrollTest {
    private val config = SmartScrollConfig()

    // --- Планировщик: безопасная область ---

    @Test
    fun safeAreaAccountsForImeBarsAndGestureZones() {
        val viewport = Viewport(
            width = 1080,
            height = 2400,
            insets = ScrollInsets(
                top = 80,
                bottom = 48,
                imeBottom = 900,
                gestureLeft = 24,
                gestureRight = 24,
                gestureTop = 16,
                gestureBottom = 32,
            ),
        )
        val safe = SmartScrollPlanner.safeArea(viewport, config)
        assertNotNull(safe)
        safe!!
        // raw: left=24, right=1056, top=96, bottom=2400-900-32=1468; margin=24
        assertEquals(48, safe.left)
        assertEquals(1032, safe.right)
        assertEquals(120, safe.top)
        assertEquals(1444, safe.bottom)
        assertEquals(984, safe.width)
        assertEquals(1324, safe.height)
    }

    @Test
    fun safeAreaWithoutKeyboardUsesBottomBar() {
        val viewport = Viewport(
            width = 1080,
            height = 2400,
            insets = ScrollInsets(top = 80, bottom = 48),
        )
        val safe = SmartScrollPlanner.safeArea(viewport, config)
        assertNotNull(safe)
        safe!!
        assertEquals(24, safe.left)
        assertEquals(1056, safe.right)
        assertEquals(104, safe.top)
        assertEquals(2328, safe.bottom)
    }

    @Test
    fun safeAreaIsNullForDegenerateViewportOrHugeIme() {
        assertNull(
            SmartScrollPlanner.safeArea(Viewport(0, 2400), config),
        )
        assertNull(
            SmartScrollPlanner.safeArea(
                Viewport(1080, 500, ScrollInsets(top = 80, imeBottom = 450)),
                config,
            ),
        )
    }

    @Test
    fun safeAreaDropsMarginWhenSpaceIsTight() {
        val viewport = Viewport(
            width = 400,
            height = 300,
            insets = ScrollInsets(top = 20, imeBottom = 120),
        )
        val tight = SmartScrollConfig(edgeMarginPx = 24, minSafeHeightPx = 120)
        val safe = SmartScrollPlanner.safeArea(viewport, tight)
        assertNotNull(safe)
        safe!!
        assertEquals(0, safe.left)
        assertEquals(400, safe.right)
        assertEquals(20, safe.top)
        assertEquals(180, safe.bottom)
    }

    // --- Планировщик: адаптивный шаг и лимит 55% ---

    @Test
    fun travelNeverExceeds55PercentOfSafeHeight() {
        for (height in 300..3200 step 37) {
            val travel = SmartScrollPlanner.travelPx(height, config)
            val limit = (height * 0.55).toInt()
            assertTrue("height=$height travel=$travel limit=$limit", travel <= limit)
            assertTrue("height=$height travel=$travel", travel > 0)
        }
    }

    @Test
    fun hardLimitIgnoresLargerConfiguredFraction() {
        val greedy = SmartScrollConfig(maxTravelFraction = 0.9)
        for (height in 400..3000 step 53) {
            val travel = SmartScrollPlanner.travelPx(height, greedy)
            assertTrue(travel <= (height * 0.55).toInt())
        }
    }

    @Test
    fun lowerConfiguredFractionIsRespected() {
        val gentle = SmartScrollConfig(maxTravelFraction = 0.3)
        val travel = SmartScrollPlanner.travelPx(2000, gentle)
        assertTrue(travel <= (2000 * 0.3).toInt())
        assertTrue(travel >= gentle.minTravelPx)
    }

    @Test
    fun adaptiveFractionScalesWithScreenSize() {
        assertEquals(0.55, SmartScrollPlanner.adaptiveFraction(800), 0.0)
        assertEquals(0.52, SmartScrollPlanner.adaptiveFraction(1000), 0.0)
        assertEquals(0.50, SmartScrollPlanner.adaptiveFraction(1600), 0.0)
        assertEquals(0.47, SmartScrollPlanner.adaptiveFraction(2200), 0.0)
        assertEquals(0.45, SmartScrollPlanner.adaptiveFraction(3000), 0.0)
        assertTrue(
            SmartScrollPlanner.adaptiveFraction(2400) >=
                SmartScrollPlanner.adaptiveFraction(3000),
        )
    }

    // --- Планировщик: координаты жеста ---

    @Test
    fun forwardGestureStartsBelowAndEndsAboveWithinSafeArea() {
        val viewport = Viewport(1080, 2400, ScrollInsets(top = 80, bottom = 48))
        val plan = SmartScrollPlanner.plan(viewport, ScrollDirection.FORWARD, config)
        assertNotNull(plan)
        plan!!
        val safe = plan.safeArea
        assertEquals(safe.centerX, plan.startX)
        assertEquals(plan.startX, plan.endX)
        assertTrue(plan.startY > plan.endY)
        assertEquals(plan.travelPx, plan.startY - plan.endY)
        assertEquals(SmartScrollPlanner.travelPx(safe.height, config), plan.travelPx)
        assertTrue(plan.travelPx <= (safe.height * 0.55).toInt())
        assertTrue(plan.startY <= safe.bottom)
        assertTrue(plan.endY >= safe.top)
        assertEquals(1, plan.attempt)
    }

    @Test
    fun backwardGestureIsMirroredInsideSafeArea() {
        val viewport = Viewport(1080, 2400, ScrollInsets(top = 80, bottom = 48))
        val plan = SmartScrollPlanner.plan(viewport, ScrollDirection.BACKWARD, config)
        assertNotNull(plan)
        plan!!
        val safe = plan.safeArea
        assertTrue(plan.startY < plan.endY)
        assertEquals(plan.travelPx, plan.endY - plan.startY)
        assertTrue(plan.startY >= safe.top)
        assertTrue(plan.endY <= safe.bottom)
    }

    @Test
    fun gestureAvoidsOpenKeyboardArea() {
        val insets = ScrollInsets(top = 80, bottom = 48, imeBottom = 900)
        val viewport = Viewport(1080, 2400, insets)
        val plan = SmartScrollPlanner.plan(viewport, ScrollDirection.FORWARD, config)
        assertNotNull(plan)
        plan!!
        assertTrue(plan.startY <= viewport.height - insets.imeBottom)
        assertTrue(plan.endY >= plan.safeArea.top)
    }

    @Test
    fun gestureShiftsAroundOverlayObstruction() {
        val viewport = Viewport(1080, 2400)
        val safe = SmartScrollPlanner.safeArea(viewport, config)!!
        val obstruction = SmartRect(safe.centerX - 80, safe.top, safe.centerX + 80, safe.bottom)
        val plan = SmartScrollPlanner.plan(
            viewport,
            ScrollDirection.FORWARD,
            config,
            avoid = obstruction,
        )
        assertNotNull(plan)
        plan!!
        assertFalse(obstruction.containsX(plan.startX))
        assertTrue(plan.startX in safe.left..safe.right)
        assertEquals(plan.startX, plan.endX)
    }

    @Test
    fun planIsNullWhenSafeAreaUnavailable() {
        val viewport = Viewport(200, 200, ScrollInsets(imeBottom = 190))
        assertNull(SmartScrollPlanner.plan(viewport, ScrollDirection.FORWARD, config))
    }

    // --- Конечный автомат ---

    private class RecordingFeedback : ScrollFeedback {
        val starts = ArrayList<GesturePlan>()
        val progress = ArrayList<ScrollProgress>()
        val ends = ArrayList<ScrollResult>()
        val order = ArrayList<String>()

        override fun onStart(plan: GesturePlan) {
            starts += plan
            order += "start"
        }

        override fun onProgress(progress: ScrollProgress) {
            this.progress += progress
            order += "progress"
        }

        override fun onEnd(result: ScrollResult) {
            ends += result
            order += "end"
        }
    }

    private fun engine(
        feedback: ScrollFeedback = ScrollFeedback.NONE,
        viewport: Viewport = Viewport(1080, 2400, ScrollInsets(top = 80, bottom = 48)),
        cfg: SmartScrollConfig = SmartScrollConfig(),
        clock: () -> Long = { 0L },
    ) = SmartScrollEngine(viewport, cfg, feedback, clock)

    private fun assertPlan(cmd: ScrollCommand): GesturePlan {
        assertTrue("expected PerformGesture, got $cmd", cmd is ScrollCommand.PerformGesture)
        return (cmd as ScrollCommand.PerformGesture).plan
    }

    private fun assertAwait(cmd: ScrollCommand): ScrollCommand.AwaitFrame {
        assertTrue("expected AwaitFrame, got $cmd", cmd is ScrollCommand.AwaitFrame)
        return cmd as ScrollCommand.AwaitFrame
    }

    private fun assertDone(cmd: ScrollCommand): ScrollResult {
        assertTrue("expected Done, got $cmd", cmd is ScrollCommand.Done)
        return (cmd as ScrollCommand.Done).result
    }

    @Test
    fun stableScrollEmitsStartProgressEndAndStabilizes() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertEquals(ScrollPhase.IDLE, eng.phase)

        val first = assertPlan(eng.start(ScrollDirection.FORWARD, "page-1", nowMs = 500))
        assertEquals(ScrollDirection.FORWARD, first.direction)
        assertEquals(ScrollPhase.GESTURE_PENDING, eng.phase)
        assertTrue(eng.isActive)

        val await = assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertEquals(2200, await.deadlineMs)
        assertEquals(1080, await.nextCheckMs) // gestureEnd + frameMinDelayMs
        assertEquals(ScrollPhase.SETTLING, eng.phase)

        // Устаревшие кадры (до/раньше задержки) игнорируются.
        val staleBefore = assertAwait(eng.onFrame(ScrollFrame(950, 40, 40, "page-2")))
        assertEquals(1080, staleBefore.nextCheckMs)
        val staleEarly = assertAwait(eng.onFrame(ScrollFrame(1050, 40, 40, "page-2")))
        assertEquals(1080, staleEarly.nextCheckMs)
        assertEquals(0, feedback.progress.size)
        assertTrue(feedback.ends.isEmpty())

        // Анимация: экран ещё меняется.
        val moving1 = assertAwait(eng.onFrame(ScrollFrame(1100, 30, 30, "page-2")))
        assertEquals(2200, moving1.deadlineMs)
        val moving2 = assertAwait(eng.onFrame(ScrollFrame(1200, 42, 8, "page-2")))
        assertEquals(2200, moving2.deadlineMs)
        // Первый стабильный кадр.
        val stable1 = assertAwait(eng.onFrame(ScrollFrame(1300, 42, 0, "page-2")))
        assertEquals(2200, stable1.deadlineMs)
        // Второй стабильный кадр — фиксация.
        val result = assertDone(eng.onFrame(ScrollFrame(1400, 42, 0, "page-2")))
        assertEquals(ScrollOutcome.STABILIZED, result.outcome)
        assertEquals(ScrollDirection.FORWARD, result.direction)
        assertEquals(1, result.attempts)
        assertEquals(42, result.changedPercent)
        assertEquals(900, result.elapsedMs) // 1400 - 500
        assertEquals(ScrollPhase.DONE, eng.phase)
        assertFalse(eng.isActive)
        assertEquals("page-2", eng.baselineSignature)

        assertEquals(1, feedback.starts.size)
        assertEquals(1, feedback.ends.size)
        assertEquals(result, feedback.ends.single())
        assertEquals("start", feedback.order.first())
        assertEquals("end", feedback.order.last())
        assertTrue(feedback.progress.any { it.finalizing && it.changedPercent == 42 })
        assertTrue(feedback.progress.any { !it.finalizing && it.framesObserved > 0 })
    }

    @Test
    fun duplicateDoneCommandAfterFinishDoesNotEmitAgain() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 100))
        assertAwait(eng.onFrame(ScrollFrame(200, 20, 20)))
        assertAwait(eng.onFrame(ScrollFrame(300, 20, 0)))
        val done = assertDone(eng.onFrame(ScrollFrame(400, 20, 0)))
        assertEquals(ScrollOutcome.STABILIZED, done.outcome)
        val again = eng.onFrame(ScrollFrame(500, 20, 0))
        assertDone(again)
        assertEquals(1, feedback.ends.size)
    }

    @Test
    fun noProgressRetriesOnceThenStabilizes() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, "page-1", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))

        // Жест не изменил экран: два стабильных кадра.
        assertAwait(eng.onFrame(ScrollFrame(1100, 0, 0, "page-1")))
        val retry = assertPlan(eng.onFrame(ScrollFrame(1200, 0, 0, "page-1")))
        assertEquals(2, retry.attempt)
        assertEquals(ScrollPhase.GESTURE_PENDING, eng.phase)
        assertEquals("onStart вызывается один раз на операцию", 1, feedback.starts.size)
        assertTrue(feedback.progress.any { it.retrying && it.attempt == 2 })

        assertAwait(eng.onGestureResult(true, nowMs = 2000))
        assertAwait(eng.onFrame(ScrollFrame(2100, 25, 25, "page-2")))
        assertAwait(eng.onFrame(ScrollFrame(2200, 35, 0, "page-2")))
        val result = assertDone(eng.onFrame(ScrollFrame(2300, 35, 0, "page-2")))
        assertEquals(ScrollOutcome.STABILIZED, result.outcome)
        assertEquals(2, result.attempts)
        assertEquals(35, result.changedPercent)
    }

    @Test
    fun repeatedNoProgressReportsEdgeWithoutInfiniteLoop() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.BACKWARD, "top", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 0, 0, "top")))
        assertPlan(eng.onFrame(ScrollFrame(1200, 0, 0, "top")))
        assertAwait(eng.onGestureResult(true, nowMs = 2000))
        assertAwait(eng.onFrame(ScrollFrame(2100, 0, 0, "top")))
        val edge = assertDone(eng.onFrame(ScrollFrame(2200, 0, 0, "top")))
        assertEquals(ScrollOutcome.EDGE_REACHED, edge.outcome)
        assertEquals(2, edge.attempts)
        assertEquals(0, edge.changedPercent)
        assertEquals(1, feedback.ends.size)
        // После завершения новые вызовы не запускают жесты.
        assertTrue(eng.onTick(2300) is ScrollCommand.Idle)
    }

    @Test
    fun signatureChangeCountsAsProgressAndResetsStability() {
        val eng = engine()
        assertPlan(eng.start(ScrollDirection.FORWARD, "A", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 1, 1, "B")))
        // Подпись сменилась, хотя consecutive diff мал — стабильность сбрасывается.
        assertAwait(eng.onFrame(ScrollFrame(1200, 1, 0, "C")))
        assertAwait(eng.onFrame(ScrollFrame(1300, 1, 0, "C")))
        val result = assertDone(eng.onFrame(ScrollFrame(1400, 1, 0, "C")))
        assertEquals(ScrollOutcome.STABILIZED, result.outcome)
        assertEquals("C", eng.baselineSignature)
    }

    @Test
    fun detectsReverseByObservedDirection() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, "A", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(
            eng.onFrame(
                ScrollFrame(1100, 30, 30, "B", observedDirection = ScrollDirection.BACKWARD),
            ),
        )
        assertAwait(eng.onFrame(ScrollFrame(1200, 30, 0, "B")))
        val result = assertDone(eng.onFrame(ScrollFrame(1300, 30, 0, "B")))
        assertEquals(ScrollOutcome.REVERSED, result.outcome)
        assertEquals(ScrollOutcome.REVERSED, feedback.ends.single().outcome)
    }

    @Test
    fun detectsReverseWhenForwardScrollReturnsToSeenPage() {
        val eng = engine()
        assertPlan(eng.start(ScrollDirection.FORWARD, "A", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 30, 30, "B")))
        assertAwait(eng.onFrame(ScrollFrame(1200, 30, 0, "B")))
        val first = assertDone(eng.onFrame(ScrollFrame(1300, 30, 0, "B")))
        assertEquals(ScrollOutcome.STABILIZED, first.outcome)
        assertEquals("B", eng.baselineSignature)

        // Вторая прокрутка вперёд возвращает содержимое на уже виденную страницу A.
        assertPlan(eng.start(ScrollDirection.FORWARD, "B", nowMs = 2000))
        assertAwait(eng.onGestureResult(true, nowMs = 3000))
        assertAwait(eng.onFrame(ScrollFrame(3100, 28, 28, "A")))
        assertAwait(eng.onFrame(ScrollFrame(3200, 28, 0, "A")))
        val second = assertDone(eng.onFrame(ScrollFrame(3300, 28, 0, "A")))
        assertEquals(ScrollOutcome.REVERSED, second.outcome)
    }

    @Test
    fun backwardScrollToSeenPageIsNotTreatedAsReverse() {
        val eng = engine()
        assertPlan(eng.start(ScrollDirection.FORWARD, "A", nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 30, 30, "B")))
        assertAwait(eng.onFrame(ScrollFrame(1200, 30, 0, "B")))
        assertEquals(
            ScrollOutcome.STABILIZED,
            assertDone(eng.onFrame(ScrollFrame(1300, 30, 0, "B"))).outcome,
        )

        assertPlan(eng.start(ScrollDirection.BACKWARD, "B", nowMs = 2000))
        assertAwait(eng.onGestureResult(true, nowMs = 3000))
        assertAwait(eng.onFrame(ScrollFrame(3100, 28, 28, "A")))
        assertAwait(eng.onFrame(ScrollFrame(3200, 28, 0, "A")))
        val back = assertDone(eng.onFrame(ScrollFrame(3300, 28, 0, "A")))
        assertEquals(ScrollOutcome.STABILIZED, back.outcome)
        assertEquals(ScrollDirection.BACKWARD, back.direction)
    }

    @Test
    fun timeoutBoundsWaitingWhenNoFramesArrive() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        val waiting = assertAwait(eng.onTick(2100))
        assertEquals(2200, waiting.deadlineMs)
        val timedOut = assertDone(eng.onTick(2200))
        assertEquals(ScrollOutcome.TIMEOUT, timedOut.outcome)
        assertEquals(ScrollOutcome.TIMEOUT, feedback.ends.single().outcome)
        assertEquals(ScrollPhase.DONE, eng.phase)
    }

    @Test
    fun lateFrameAfterDeadlineTimesOut() {
        val eng = engine()
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 20, 20)))
        val result = assertDone(eng.onFrame(ScrollFrame(2300, 20, 20)))
        assertEquals(ScrollOutcome.TIMEOUT, result.outcome)
    }

    @Test
    fun framesCapPreventsInfiniteSettling() {
        val cfg = SmartScrollConfig(maxSettleFrames = 5, settleTimeoutMs = 10_000)
        val feedback = RecordingFeedback()
        val eng = engine(feedback, cfg = cfg)
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        var cmd: ScrollCommand = ScrollCommand.Idle
        for (i in 1..5) {
            cmd = eng.onFrame(ScrollFrame(1000L + i * 100L, 20, 20))
        }
        val result = assertDone(cmd)
        assertEquals(ScrollOutcome.STABILIZED, result.outcome)
        assertEquals(4, feedback.progress.count { !it.finalizing })
        assertTrue(feedback.progress.last().finalizing)
    }

    @Test
    fun gestureFailureIsReported() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        val result = assertDone(eng.onGestureResult(false, nowMs = 500))
        assertEquals(ScrollOutcome.FAILED, result.outcome)
        assertEquals(1, result.attempts)
        assertEquals(1, feedback.ends.size)
    }

    @Test
    fun cancelEmitsSingleCancelledResult() {
        val feedback = RecordingFeedback()
        val eng = engine(feedback)
        assertPlan(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertAwait(eng.onGestureResult(true, nowMs = 1000))
        assertAwait(eng.onFrame(ScrollFrame(1100, 10, 10)))
        val cancelled = assertDone(eng.cancel(nowMs = 1500))
        assertEquals(ScrollOutcome.CANCELLED, cancelled.outcome)
        assertEquals(10, cancelled.changedPercent)
        assertEquals(1500, cancelled.elapsedMs)
        assertDone(eng.cancel(nowMs = 1600))
        assertEquals(1, feedback.ends.size)
    }

    @Test
    fun unavailableViewportReportsUnavailable() {
        val feedback = RecordingFeedback()
        val eng = engine(
            feedback,
            viewport = Viewport(100, 100, ScrollInsets(imeBottom = 95)),
        )
        val result = assertDone(eng.start(ScrollDirection.FORWARD, nowMs = 0))
        assertEquals(ScrollOutcome.UNAVAILABLE, result.outcome)
        assertEquals(0, feedback.starts.size)
        assertEquals(1, feedback.ends.size)
    }

    @Test
    fun startUsesInjectedClockByDefault() {
        var now = 10_000L
        val eng = engine(clock = { now })
        assertPlan(eng.start(ScrollDirection.FORWARD))
        now = 11_000L
        assertAwait(eng.onGestureResult(true))
        now = 11_100L
        assertAwait(eng.onFrame(ScrollFrame(11_100, 30, 30, "B")))
        now = 11_200L
        assertAwait(eng.onFrame(ScrollFrame(11_200, 30, 0, "B")))
        now = 11_300L
        val result = assertDone(eng.onFrame(ScrollFrame(11_300, 30, 0, "B")))
        assertEquals(ScrollOutcome.STABILIZED, result.outcome)
        assertEquals(1300, result.elapsedMs)
    }
}
