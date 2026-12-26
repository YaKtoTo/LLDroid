package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveObserverTest {
    @Test
    fun debouncesActionBurstIntoSingleCapture() {
        val observer = AdaptiveObserver(
            config(debounceMs = 100, minIntervalMs = 50, baseIntervalMs = 1_000, burstIntervalMs = 150),
        )
        observer.start(0)
        val initial = observer.onTick(0).single() as ObserverEvent.CaptureRequested
        assertEquals(CaptureReason.INITIAL, initial.reason)
        observer.onSampleResult(baselineResult(), 0)

        assertTrue(observer.onAction("tap", 100).single() is ObserverEvent.ActionObserved)
        val second = observer.onAction("tap", 150).single() as ObserverEvent.ActionObserved
        assertEquals(250L, second.scheduledAtMs)

        assertTrue(observer.onTick(249).isEmpty())
        val request = observer.onTick(250).single() as ObserverEvent.CaptureRequested
        assertEquals(CaptureReason.AFTER_ACTION, request.reason)
        assertEquals(ObserverState.CAPTURING, observer.snapshot(250).state)
    }

    @Test
    fun actionCaptureRespectsMinimumInterval() {
        val observer = AdaptiveObserver(
            config(
                debounceMs = 0,
                minIntervalMs = 300,
                baseIntervalMs = 1_000,
                burstIntervalMs = 300,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)

        val observed = observer.onAction("tap", 50).single() as ObserverEvent.ActionObserved
        assertEquals(300L, observed.scheduledAtMs)
        assertTrue(observer.onTick(299).isEmpty())
        val request = observer.onTick(300).single() as ObserverEvent.CaptureRequested
        assertEquals(CaptureReason.AFTER_ACTION, request.reason)
    }

    @Test
    fun rateLimitSkipsAndRetriesAfterWindow() {
        val observer = AdaptiveObserver(
            config(
                debounceMs = 0,
                minIntervalMs = 100,
                baseIntervalMs = 100,
                burstIntervalMs = 100,
                maxCapturesPerMinute = 2,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)

        observer.onTick(100)
        observer.onSampleResult(result(0), 100)

        val skipped = observer.onTick(200).single() as ObserverEvent.CaptureSkipped
        assertEquals(SkipReason.RATE_LIMIT, skipped.reason)
        assertEquals(60_000L, skipped.retryAtMs)
        val snap = observer.snapshot(200)
        assertEquals(1, snap.rateLimitedSkips)
        assertEquals(2, snap.totalCaptures)
        assertEquals(60_000L, snap.nextCaptureAtMs)

        assertTrue(observer.onTick(59_999).isEmpty())
        val retried = observer.onTick(60_000).single() as ObserverEvent.CaptureRequested
        assertEquals(CaptureReason.PERIODIC, retried.reason)
        assertEquals(3, observer.snapshot(60_000).totalCaptures)
    }

    @Test
    fun staticScreenBacksOffExponentiallyAndCaps() {
        val observer = AdaptiveObserver(
            config(
                minIntervalMs = 100,
                baseIntervalMs = 500,
                maxIntervalMs = 2_000,
                debounceMs = 0,
                burstIntervalMs = 150,
                staticBackoffFactor = 2.0,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)

        var expectedAt = 500L
        val intervals = listOf(500L, 1_000L, 2_000L, 2_000L)
        for ((index, interval) in intervals.withIndex()) {
            val request = observer.onTick(expectedAt).single() as ObserverEvent.CaptureRequested
            assertEquals(CaptureReason.PERIODIC, request.reason)
            val events = observer.onSampleResult(result(0), expectedAt)
            val static = events.filterIsInstance<ObserverEvent.ScreenStatic>().single()
            assertEquals(index + 1, static.staticStreak)
            assertEquals(interval, static.nextIntervalMs)
            expectedAt += interval
            assertEquals(expectedAt, observer.snapshot(expectedAt).nextCaptureAtMs)
        }
    }

    @Test
    fun seriesOfChangesAcceleratesAndEndsBurstOnStatic() {
        val observer = AdaptiveObserver(
            config(
                minIntervalMs = 100,
                baseIntervalMs = 1_000,
                maxIntervalMs = 8_000,
                debounceMs = 0,
                burstIntervalMs = 150,
                burstThreshold = 2,
                burstWindowMs = 5_000,
                staticBackoffFactor = 2.0,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)

        observer.onTick(1_000)
        val firstEvents = observer.onSampleResult(result(25), 1_000)
        val firstChanged = firstEvents.filterIsInstance<ObserverEvent.ScreenChanged>().single()
        assertFalse(firstChanged.inBurst)
        assertEquals(500L, firstChanged.nextIntervalMs)
        assertTrue(firstEvents.none { it is ObserverEvent.BurstStarted })

        observer.onTick(1_500)
        val secondEvents = observer.onSampleResult(result(25), 1_500)
        assertTrue(secondEvents.any { it is ObserverEvent.BurstStarted })
        val secondChanged = secondEvents.filterIsInstance<ObserverEvent.ScreenChanged>().single()
        assertTrue(secondChanged.inBurst)
        assertEquals(150L, secondChanged.nextIntervalMs)
        assertEquals(1_650L, observer.snapshot(1_500).nextCaptureAtMs)

        observer.onTick(1_650)
        val thirdEvents = observer.onSampleResult(result(25), 1_650)
        assertTrue(thirdEvents.none { it is ObserverEvent.BurstStarted })
        assertEquals(
            150L,
            thirdEvents.filterIsInstance<ObserverEvent.ScreenChanged>().single().nextIntervalMs,
        )

        observer.onTick(1_800)
        val settled = observer.onSampleResult(result(0), 1_800)
        assertTrue(settled.any { it is ObserverEvent.BurstEnded })
        val static = settled.filterIsInstance<ObserverEvent.ScreenStatic>().single()
        assertEquals(1_000L, static.nextIntervalMs)
        val snap = observer.snapshot(1_800)
        assertFalse(snap.inBurst)
        assertEquals(2_800L, snap.nextCaptureAtMs)
    }

    @Test
    fun actionDuringCaptureTriggersFollowUpAfterDebounce() {
        val observer = AdaptiveObserver(
            config(minIntervalMs = 100, baseIntervalMs = 1_000, debounceMs = 100, burstIntervalMs = 150),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)
        observer.onTick(1_000)

        val observed = observer.onAction("swipe", 1_010).single() as ObserverEvent.ActionObserved
        assertNull(observed.scheduledAtMs)

        val events = observer.onSampleResult(result(25), 1_200)
        assertTrue(events.any { it is ObserverEvent.ScreenChanged })
        val snap = observer.snapshot(1_200)
        assertEquals(CaptureReason.AFTER_ACTION, snap.nextReason)
        assertEquals(1_200L, snap.nextCaptureAtMs)

        val request = observer.onTick(1_200).single() as ObserverEvent.CaptureRequested
        assertEquals(CaptureReason.AFTER_ACTION, request.reason)
    }

    @Test
    fun totalCaptureBudgetStopsObservation() {
        val observer = AdaptiveObserver(
            config(
                debounceMs = 0,
                minIntervalMs = 50,
                baseIntervalMs = 100,
                burstIntervalMs = 100,
                maxTotalCaptures = 1,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)

        val skipped = observer.onTick(100).single() as ObserverEvent.CaptureSkipped
        assertEquals(SkipReason.BUDGET, skipped.reason)
        assertNull(skipped.retryAtMs)
        val snap = observer.snapshot(100)
        assertTrue(snap.budgetExhausted)
        assertEquals(1, snap.totalCaptures)
        assertNull(snap.nextCaptureAtMs)
        assertTrue(observer.onTick(1_000).isEmpty())
    }

    @Test
    fun stopAndCancelProduceEventsAndIgnoreActions() {
        val observer = AdaptiveObserver(config())
        assertTrue(observer.onTick(0).isEmpty())
        observer.start(0)
        assertEquals(ObserverState.SCHEDULED, observer.snapshot(0).state)
        assertTrue(observer.onAction("tap", 10).isNotEmpty())

        val stopped = observer.stop(20).single()
        assertTrue(stopped is ObserverEvent.Stopped)
        assertEquals(ObserverState.STOPPED, observer.snapshot(20).state)
        assertTrue(observer.onAction("tap", 30).isEmpty())
        assertTrue(observer.onTick(1_000).isEmpty())

        observer.start(40)
        val cancelled = observer.cancel(50).single()
        assertTrue(cancelled is ObserverEvent.Cancelled)
        assertEquals(ObserverState.STOPPED, observer.snapshot(50).state)
    }

    @Test
    fun listenerReceivesSameEventsAsReturned() {
        val seen = mutableListOf<ObserverEvent>()
        val observer = AdaptiveObserver(
            config(debounceMs = 0, minIntervalMs = 50, baseIntervalMs = 100, burstIntervalMs = 100),
            listener = { seen += it },
        )
        val started = observer.start(10)
        val ticked = observer.onTick(10)
        assertEquals(started + ticked, seen)
        assertEquals(started + ticked, observer.events)
    }

    @Test
    fun timedOutSampleIsReportedAndStillSchedulesFollowUp() {
        val observer = AdaptiveObserver(
            config(
                minIntervalMs = 100,
                baseIntervalMs = 1_000,
                debounceMs = 0,
                burstIntervalMs = 150,
                burstThreshold = 3,
            ),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)
        observer.onTick(1_000)

        val events = observer.onSampleResult(result(25, timedOut = true), 1_000)
        val finished = events.filterIsInstance<ObserverEvent.SamplingFinished>().single()
        assertTrue(finished.timedOut)
        val captured = events.filterIsInstance<ObserverEvent.FrameCaptured>().single()
        assertEquals(25, captured.maxPercentChanged)
        val changed = events.filterIsInstance<ObserverEvent.ScreenChanged>().single()
        assertFalse(changed.inBurst)
        assertEquals(500L, changed.nextIntervalMs)
        assertEquals(1_500L, observer.snapshot(1_000).nextCaptureAtMs)
    }

    @Test
    fun captureFailureBacksOffAndKeepsObserverActive() {
        val observer = AdaptiveObserver(
            config(minIntervalMs = 100, baseIntervalMs = 500, maxIntervalMs = 2_000, debounceMs = 0, burstIntervalMs = 150, staticBackoffFactor = 2.0),
        )
        observer.start(0)
        observer.onTick(0)
        observer.onSampleResult(baselineResult(), 0)
        observer.onTick(500)

        val events = observer.onSampleResult(SampleResult.CaptureFailed(510, "no screen"), 510)
        val failed = events.filterIsInstance<ObserverEvent.CaptureFailed>().single()
        assertEquals("no screen", failed.message)
        assertEquals(1_510L, failed.retryAtMs)
        val snap = observer.snapshot(510)
        assertEquals(1, snap.failureStreak)
        assertEquals(1_000L, snap.currentIntervalMs)
        assertEquals(1_510L, snap.nextCaptureAtMs)

        // Следующий успешный кадр сбрасывает серию ошибок.
        observer.onTick(1_510)
        val ok = observer.onSampleResult(result(0), 1_510)
        assertTrue(ok.any { it is ObserverEvent.ScreenStatic })
        assertEquals(0, observer.snapshot(1_510).failureStreak)
    }

    // ---- ScreenChangeSampler: capture/diff/clock, порог, стабилизация, отмена ----

    @Test
    fun samplerTakesBaselineThenReportsStaticImmediately() {
        val clock = FakeClock()
        val frame = withLeadingChanged(1)
        val sampler = ScreenChangeSampler(
            config(stabilizePollMs = 100, stabilizeQuietMs = 200, stabilizeTimeoutMs = 1_000),
            FrameCapture { frame },
            clock = clock,
        )
        val baseline = sampler.sample() as SampleResult.Collected
        assertTrue(baseline.baseline)
        assertFalse(baseline.changed)
        assertEquals(1, baseline.frames)
        assertTrue(sampler.hasBaseline)

        val static = sampler.sample() as SampleResult.Collected
        assertFalse(static.baseline)
        assertFalse(static.changed)
        assertTrue(static.stable)
        assertFalse(static.timedOut)
        assertEquals(1, static.frames)
        assertEquals(0, static.diff?.changedCells)
        assertEquals(0L, clock.totalSlept)
    }

    @Test
    fun samplerWaitsForQuietPeriodAfterChange() {
        val clock = FakeClock()
        val changedFrame = withLeadingChanged(4)
        var captureStep = 0
        val sampler = ScreenChangeSampler(
            config(
                stabilizePollMs = 100,
                stabilizeQuietMs = 200,
                stabilizeTimeoutMs = 1_000,
                changeThresholdPercent = 5,
            ),
            FrameCapture {
                captureStep++
                if (captureStep == 1) solid() else changedFrame
            },
            clock = clock,
        )
        sampler.sample() as SampleResult.Collected
        assertEquals(0L, clock.totalSlept)

        val result = sampler.sample() as SampleResult.Collected
        assertTrue(result.changed)
        assertTrue(result.stable)
        assertFalse(result.timedOut)
        assertEquals(3, result.frames)
        assertEquals(200L, result.durationMs)
        assertEquals(200L, clock.totalSlept)
        assertEquals(25, result.diff?.percent)
        assertEquals(4, result.diff?.changedCells)
        assertTrue(result.diff?.regions?.isNotEmpty() == true)
    }

    @Test
    fun samplerTimesOutWhenChangesNeverStop() {
        val clock = FakeClock()
        var captureStep = 0
        val sampler = ScreenChangeSampler(
            config(
                stabilizePollMs = 100,
                stabilizeQuietMs = 100,
                stabilizeTimeoutMs = 300,
                maxStabilizeFrames = 10,
                changeThresholdPercent = 5,
            ),
            FrameCapture {
                captureStep++
                withLeadingChanged(((captureStep - 1) % 4) + 1)
            },
            clock = clock,
        )
        sampler.sample() as SampleResult.Collected

        val result = sampler.sample() as SampleResult.Collected
        assertTrue(result.timedOut)
        assertFalse(result.stable)
        assertEquals(4, result.frames)
        assertEquals(300L, result.durationMs)
        assertEquals(300L, clock.totalSlept)
    }

    @Test
    fun samplerCancellationIsPromptAndKeepsPreviousBaseline() {
        val clock = FakeClock()
        var captureStep = 0
        val sampler = ScreenChangeSampler(
            config(
                stabilizePollMs = 100,
                stabilizeQuietMs = 100,
                stabilizeTimeoutMs = 1_000,
                changeThresholdPercent = 5,
            ),
            FrameCapture {
                captureStep++
                if (captureStep == 1) solid() else withLeadingChanged(4)
            },
            clock = clock,
        )
        sampler.sample() as SampleResult.Collected
        val baseline = sampler.currentBaseline()

        val result = sampler.sample(CancelSignal { clock.now >= 50L })
        assertTrue(result is SampleResult.Cancelled)
        assertEquals(50L, clock.totalSlept)
        assertTrue(clock.sleeps.all { it <= 25L })
        assertEquals(baseline, sampler.currentBaseline())

        val next = sampler.sample() as SampleResult.Collected
        assertTrue(next.changed)
        assertEquals(4, next.diff?.changedCells)
    }

    @Test
    fun observerCancellationTokenWorks() {
        val token = ObserverCancellation()
        assertFalse(token.isCancelled())
        token.cancel()
        assertTrue(token.isCancelled())
        token.reset()
        assertFalse(token.isCancelled())
    }

    @Test
    fun samplerCaptureFailureKeepsPreviousBaseline() {
        val clock = FakeClock()
        var captureStep = 0
        val sampler = ScreenChangeSampler(
            config(
                stabilizePollMs = 100,
                stabilizeQuietMs = 100,
                stabilizeTimeoutMs = 1_000,
                changeThresholdPercent = 5,
            ),
            FrameCapture {
                captureStep++
                when (captureStep) {
                    1 -> solid()
                    2 -> null
                    else -> withLeadingChanged(4)
                }
            },
            clock = clock,
        )
        sampler.sample() as SampleResult.Collected
        val baseline = sampler.currentBaseline()

        val failed = sampler.sample()
        assertTrue(failed is SampleResult.CaptureFailed)
        assertEquals(baseline, sampler.currentBaseline())

        val next = sampler.sample() as SampleResult.Collected
        assertTrue(next.changed)
        assertEquals(4, next.diff?.changedCells)
    }

    @Test
    fun samplerTreatsGridOrScreenSizeChangeAsFullChange() {
        val clock = FakeClock()
        val small = FrameSample(IntArray(4) { 10 }, 2, 2)
        val big = FrameSample(IntArray(16) { 10 }, 4, 4)
        var current = small
        val sampler = ScreenChangeSampler(
            config(
                stabilizePollMs = 100,
                stabilizeQuietMs = 100,
                stabilizeTimeoutMs = 1_000,
                changeThresholdPercent = 5,
            ),
            FrameCapture { current },
            clock = clock,
        )
        sampler.sample() as SampleResult.Collected
        current = big

        val result = sampler.sample() as SampleResult.Collected
        assertTrue(result.changed)
        assertTrue(result.stable)
        assertEquals(100, result.diff?.percent)
        assertTrue(result.diff?.gridSizeChanged == true)
    }

    @Test
    fun defaultDifferReportsPercentAndMapsRegionsToScreenPixels() {
        val previous = FrameSample(IntArray(16) { 0 }, 4, 4, screenWidth = 400, screenHeight = 800)
        val cells = IntArray(16) { 0 }
        cells[1 * 4 + 1] = 255
        val current = FrameSample(cells, 4, 4, screenWidth = 400, screenHeight = 800)

        val diff = ScreenDiffFrameDiffer.diff(previous, current, threshold = 28)
        assertEquals(1, diff.changedCells)
        assertEquals(16, diff.totalCells)
        assertEquals(6, diff.percent)
        assertFalse(diff.gridSizeChanged)
        assertTrue(diff.isSignificant(5))
        assertFalse(diff.isSignificant(7))
        assertTrue(diff.isSignificant(0))
        assertEquals(ScreenRegion(100, 200, 200, 400), diff.regions.single())
    }

    @Test
    fun identicalFramesAreNotSignificantEvenWithZeroThreshold() {
        val frame = solid()
        val diff = ScreenDiffFrameDiffer.diff(frame, solid(), threshold = 28)
        assertEquals(0, diff.changedCells)
        assertFalse(diff.isSignificant(0))
    }

    private fun config(
        initialDelayMs: Long = 0L,
        minIntervalMs: Long = 100L,
        baseIntervalMs: Long = 500L,
        maxIntervalMs: Long = 4_000L,
        debounceMs: Long = 100L,
        staticBackoffFactor: Double = 2.0,
        burstWindowMs: Long = 5_000L,
        burstThreshold: Int = 2,
        burstIntervalMs: Long = 150L,
        changeThresholdPercent: Int = 5,
        pixelThreshold: Int = 28,
        stabilizePollMs: Long = 100L,
        stabilizeQuietMs: Long = 200L,
        stabilizeTimeoutMs: Long = 1_000L,
        maxStabilizeFrames: Int = 10,
        maxCapturesPerMinute: Int = 30,
        maxTotalCaptures: Int = 300,
    ): ObserverConfig = ObserverConfig(
        initialDelayMs = initialDelayMs,
        minIntervalMs = minIntervalMs,
        baseIntervalMs = baseIntervalMs,
        maxIntervalMs = maxIntervalMs,
        debounceMs = debounceMs,
        staticBackoffFactor = staticBackoffFactor,
        burstWindowMs = burstWindowMs,
        burstThreshold = burstThreshold,
        burstIntervalMs = burstIntervalMs,
        changeThresholdPercent = changeThresholdPercent,
        pixelThreshold = pixelThreshold,
        stabilizePollMs = stabilizePollMs,
        stabilizeQuietMs = stabilizeQuietMs,
        stabilizeTimeoutMs = stabilizeTimeoutMs,
        maxStabilizeFrames = maxStabilizeFrames,
        maxCapturesPerMinute = maxCapturesPerMinute,
        maxTotalCaptures = maxTotalCaptures,
    )

    private fun solid(value: Int = 10): FrameSample =
        FrameSample(IntArray(16) { value }, 4, 4)

    private fun withLeadingChanged(count: Int, base: Int = 10, changedValue: Int = 200): FrameSample {
        val cells = IntArray(16) { base }
        for (i in 0 until count.coerceAtMost(16)) cells[i] = changedValue
        return FrameSample(cells, 4, 4)
    }

    private fun frameDiff(percent: Int, changedCells: Int = percent * 16 / 100): FrameDiff =
        FrameDiff(changedCells = changedCells, totalCells = 16, percent = percent)

    private fun result(percent: Int, timedOut: Boolean = false): SampleResult.Collected =
        SampleResult.Collected(
            baseline = false,
            diff = frameDiff(percent),
            changed = percent >= 5,
            stable = !timedOut,
            timedOut = timedOut,
            frames = 2,
            durationMs = 100L,
            maxPercentChanged = percent,
            finalFrame = solid(),
        )

    private fun baselineResult(frame: FrameSample = solid()): SampleResult.Collected =
        SampleResult.Collected(
            baseline = true,
            diff = null,
            changed = false,
            stable = true,
            timedOut = false,
            frames = 1,
            durationMs = 0L,
            maxPercentChanged = 0,
            finalFrame = frame,
        )

    private class FakeClock(var now: Long = 0L) : ObserverClock {
        var totalSlept = 0L
            private set
        val sleeps = mutableListOf<Long>()

        override fun nowMs(): Long = now

        override fun sleep(ms: Long) {
            require(ms >= 0L)
            sleeps += ms
            totalSlept += ms
            now += ms
        }
    }
}
