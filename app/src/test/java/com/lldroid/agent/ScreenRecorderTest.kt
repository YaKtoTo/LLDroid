package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRecorderTest {
    private class FakeBackend(
        var failStart: Throwable? = null,
        var failStop: Throwable? = null,
        var failAbort: Throwable? = null,
        var stopBytes: Long = 1_234L,
        var reportedBytes: Long = 0L,
    ) : ScreenRecordBackend {
        var startCount = 0
        var stopCount = 0
        var abortCount = 0
        var lastRequest: ScreenRecordRequest? = null

        override fun start(request: ScreenRecordRequest) {
            startCount++
            lastRequest = request
            failStart?.let { throw it }
        }

        override fun stop(): Long {
            stopCount++
            failStop?.let { throw it }
            return stopBytes
        }

        override fun abort() {
            abortCount++
            failAbort?.let { throw it }
        }

        override fun currentBytes(): Long = reportedBytes
    }

    private class FakeBackendFactory : ScreenRecordBackendFactory {
        val created = mutableListOf<FakeBackend>()
        var onCreate: (ScreenRecordRequest) -> FakeBackend = { FakeBackend() }

        override fun create(request: ScreenRecordRequest): ScreenRecordBackend =
            onCreate(request).also { created += it }
    }

    private fun config(
        maxDurationMs: Long = 1_000L,
        maxFileSizeBytes: Long = 1_000L,
    ) = ScreenRecordConfig(
        maxDurationMs = maxDurationMs,
        maxFileSizeBytes = maxFileSizeBytes,
        videoWidth = 320,
        videoHeight = 640,
        bitrate = 250_000,
        frameRate = 15,
    )

    private fun recorder(
        factory: FakeBackendFactory,
        config: ScreenRecordConfig = config(),
    ) = ScreenRecorder(config = config, backendFactory = factory)

    // --- ScreenRecorder: state machine, elapsed, save path ---

    @Test
    fun startStopLifecycleRecordsElapsedAndSavePath() {
        val factory = FakeBackendFactory()
        val backend = FakeBackend(stopBytes = 777L)
        factory.onCreate = { backend }
        val rec = recorder(factory)

        assertEquals(ScreenRecordState.IDLE, rec.currentState)
        assertFalse(rec.isRecording)
        assertNull(rec.savePath)
        assertEquals(0L, rec.elapsedMs(1_000L))

        val started = rec.start("  /tmp/rec.mp4  ", 1_000L)
        assertTrue(started.ok)
        assertEquals(ScreenRecordState.RECORDING, started.state)
        assertTrue(rec.isRecording)
        assertEquals("/tmp/rec.mp4", rec.savePath)
        assertEquals(1, factory.created.size)
        assertEquals(1, backend.startCount)
        val request = backend.lastRequest!!
        assertEquals("/tmp/rec.mp4", request.outputPath)
        assertEquals(320, request.videoWidth)
        assertEquals(640, request.videoHeight)
        assertEquals(250_000, request.bitrate)
        assertEquals(15, request.frameRate)
        assertEquals(1_000L, request.maxDurationMs)
        assertEquals(1_000L, request.maxFileSizeBytes)
        assertEquals(500L, rec.elapsedMs(1_500L))

        val status = rec.status(1_400L)
        assertTrue(status.ok)
        assertEquals(400L, status.summary?.durationMs)
        assertEquals(400L, rec.elapsedMs(1_400L))

        val stopped = rec.stop(1_400L)
        assertTrue(stopped.ok)
        assertEquals(ScreenRecordState.COMPLETED, stopped.state)
        assertFalse(rec.isRecording)
        assertEquals(1, backend.stopCount)
        val summary = stopped.summary!!
        assertEquals("/tmp/rec.mp4", summary.outputPath)
        assertEquals(1_000L, summary.startedAtMs)
        assertEquals(1_400L, summary.stoppedAtMs)
        assertEquals(400L, summary.durationMs)
        assertEquals(777L, summary.sizeBytes)
        assertEquals(ScreenRecordStopReason.USER, summary.stopReason)
        assertTrue(summary.saved)
        assertEquals(400L, rec.elapsedMs(9_999L))
        assertEquals("/tmp/rec.mp4", rec.savePath)
        assertEquals(777L, rec.sizeBytes())
    }

    @Test
    fun startWhileRecordingAndStopOrCancelWhenIdleReturnStructuredErrors() {
        val factory = FakeBackendFactory()
        val rec = recorder(factory)

        val idleStop = rec.stop(10L)
        assertFalse(idleStop.ok)
        assertEquals("NOT_RECORDING", idleStop.error?.code)
        assertEquals(ScreenRecordState.IDLE, idleStop.state)

        val idleCancel = rec.cancel(10L)
        assertFalse(idleCancel.ok)
        assertEquals("NOT_RECORDING", idleCancel.error?.code)

        assertTrue(rec.start("/tmp/a.mp4", 100L).ok)
        val again = rec.start("/tmp/b.mp4", 200L)
        assertFalse(again.ok)
        assertEquals("ALREADY_RECORDING", again.error?.code)
        assertEquals(ScreenRecordState.RECORDING, again.state)
        assertEquals(1, factory.created.size)
        assertEquals("/tmp/a.mp4", rec.savePath)

        assertTrue(rec.stop(300L).ok)
        val stopAgain = rec.stop(400L)
        assertFalse(stopAgain.ok)
        assertEquals("NOT_RECORDING", stopAgain.error?.code)
        val cancelAgain = rec.cancel(400L)
        assertFalse(cancelAgain.ok)
        assertEquals("NOT_RECORDING", cancelAgain.error?.code)
    }

    @Test
    fun startRejectsBlankPathWithoutTouchingBackend() {
        val factory = FakeBackendFactory()
        val rec = recorder(factory)
        val result = rec.start("   ", 100L)
        assertFalse(result.ok)
        assertEquals("INVALID_PARAMS", result.error?.code)
        assertEquals(ScreenRecordState.IDLE, result.state)
        assertTrue(factory.created.isEmpty())
    }

    @Test
    fun permissionAndStartErrorsTransitionToFailed() {
        val permissionFactory = FakeBackendFactory()
        permissionFactory.onCreate = { throw SecurityException("consent revoked") }
        val permissionRec = recorder(permissionFactory)
        val denied = permissionRec.start("/tmp/a.mp4", 100L)
        assertFalse(denied.ok)
        assertEquals(ScreenRecordState.FAILED, denied.state)
        assertEquals("PERMISSION_DENIED", denied.error?.code)
        assertFalse(denied.error!!.retryable)
        assertFalse(denied.summary!!.saved)
        assertEquals(ScreenRecordStopReason.ERROR, denied.summary?.stopReason)
        assertEquals("PERMISSION_DENIED", permissionRec.error?.code)

        val startFailFactory = FakeBackendFactory()
        val backend = FakeBackend(failStart = IllegalStateException("encoder unavailable"))
        startFailFactory.onCreate = { backend }
        val startFailRec = recorder(startFailFactory)
        val failed = startFailRec.start("/tmp/b.mp4", 100L)
        assertFalse(failed.ok)
        assertEquals(ScreenRecordState.FAILED, failed.state)
        assertEquals("BACKEND_START_FAILED", failed.error?.code)
        assertTrue(failed.error!!.retryable)
        assertEquals(1, backend.abortCount)
        assertFalse(startFailRec.isRecording)
    }

    @Test
    fun defaultFactoryWithoutBackendReturnsBackendUnavailable() {
        val rec = ScreenRecorder(config = config())
        val result = rec.start("/tmp/a.mp4", 100L)
        assertFalse(result.ok)
        assertEquals("BACKEND_UNAVAILABLE", result.error?.code)
        assertEquals(ScreenRecordState.FAILED, result.state)
    }

    @Test
    fun stopFailureMarksFailedAndAllowsRestart() {
        val factory = FakeBackendFactory()
        val broken = FakeBackend(failStop = IllegalStateException("mp4 muxer failed"))
        broken.reportedBytes = 321L
        val healthy = FakeBackend()
        var call = 0
        factory.onCreate = { if (call++ == 0) broken else healthy }
        val rec = recorder(factory)

        assertTrue(rec.start("/tmp/bad.mp4", 100L).ok)
        val stopped = rec.stop(250L)
        assertFalse(stopped.ok)
        assertEquals(ScreenRecordState.FAILED, stopped.state)
        assertEquals("BACKEND_STOP_FAILED", stopped.error?.code)
        val summary = stopped.summary!!
        assertFalse(summary.saved)
        assertEquals(150L, summary.durationMs)
        assertEquals(321L, summary.sizeBytes)
        assertEquals(ScreenRecordStopReason.USER, summary.stopReason)
        assertEquals(1, broken.stopCount)

        val restarted = rec.start("/tmp/good.mp4", 1_000L)
        assertTrue(restarted.ok)
        assertEquals(ScreenRecordState.RECORDING, restarted.state)
        assertEquals(2, factory.created.size)
        assertEquals("/tmp/good.mp4", rec.savePath)
        assertEquals(1, healthy.startCount)
    }

    @Test
    fun cancelAbortsBackendWithoutSaving() {
        val factory = FakeBackendFactory()
        val backend = FakeBackend(stopBytes = 9_999L)
        backend.reportedBytes = 300L
        factory.onCreate = { backend }
        val rec = recorder(factory)

        assertTrue(rec.start("/tmp/cancel.mp4", 1_000L).ok)
        val cancelled = rec.cancel(1_150L)
        assertTrue(cancelled.ok)
        assertEquals(ScreenRecordState.CANCELLED, cancelled.state)
        assertEquals(1, backend.abortCount)
        assertEquals(0, backend.stopCount)
        val summary = cancelled.summary!!
        assertFalse(summary.saved)
        assertEquals(ScreenRecordStopReason.CANCELLED, summary.stopReason)
        assertEquals(150L, summary.durationMs)
        assertEquals(300L, summary.sizeBytes)
        assertEquals("/tmp/cancel.mp4", rec.savePath)
        assertFalse(rec.isRecording)

        val cancelAgain = rec.cancel(1_200L)
        assertFalse(cancelAgain.ok)
        assertEquals("NOT_RECORDING", cancelAgain.error?.code)

        val abortFailFactory = FakeBackendFactory()
        val bad = FakeBackend(failAbort = IllegalStateException("already released"))
        abortFailFactory.onCreate = { bad }
        val badRec = recorder(abortFailFactory)
        assertTrue(badRec.start("/tmp/x.mp4", 1_000L).ok)
        val result = badRec.cancel(1_100L)
        assertFalse(result.ok)
        assertEquals(ScreenRecordState.CANCELLED, result.state)
        assertEquals("BACKEND_ABORT_FAILED", result.error?.code)
        assertEquals(ScreenRecordStopReason.CANCELLED, result.summary?.stopReason)
    }

    // --- ScreenRecorder: limits ---

    @Test
    fun maxDurationLimitAutoStopsRecording() {
        val factory = FakeBackendFactory()
        val backend = FakeBackend(stopBytes = 512L)
        factory.onCreate = { backend }
        val rec = recorder(factory, config(maxDurationMs = 1_000L, maxFileSizeBytes = 100_000L))

        assertTrue(rec.start("/tmp/long.mp4", 5_000L).ok)
        val before = rec.tick(nowMs = 5_999L, reportedBytes = 100L)
        assertTrue(before.ok)
        assertEquals(ScreenRecordState.RECORDING, before.state)
        assertEquals(0, backend.stopCount)

        val limited = rec.tick(nowMs = 6_500L, reportedBytes = 100L)
        assertTrue(limited.ok)
        assertEquals(ScreenRecordState.COMPLETED, limited.state)
        assertEquals(1, backend.stopCount)
        val summary = limited.summary!!
        assertEquals(ScreenRecordStopReason.MAX_DURATION, summary.stopReason)
        assertEquals(1_000L, summary.durationMs)
        assertEquals(6_000L, summary.stoppedAtMs)
        assertEquals(512L, summary.sizeBytes)
        assertTrue(summary.saved)
        assertFalse(rec.isRecording)
    }

    @Test
    fun maxFileSizeLimitAutoStopsUsingReportedOrBackendBytes() {
        val factory = FakeBackendFactory()
        val backend = FakeBackend(stopBytes = 2_048L)
        factory.onCreate = { backend }
        val rec = recorder(factory, config(maxDurationMs = 60_000L, maxFileSizeBytes = 1_000L))

        assertTrue(rec.start("/tmp/size.mp4", 100L).ok)
        val below = rec.tick(nowMs = 200L, reportedBytes = 999L)
        assertEquals(ScreenRecordState.RECORDING, below.state)
        assertEquals(0, backend.stopCount)

        backend.reportedBytes = 1_000L
        val over = rec.tick(nowMs = 250L)
        assertTrue(over.ok)
        assertEquals(ScreenRecordState.COMPLETED, over.state)
        val summary = over.summary!!
        assertEquals(ScreenRecordStopReason.MAX_FILE_SIZE, summary.stopReason)
        assertEquals(150L, summary.durationMs)
        assertEquals(2_048L, summary.sizeBytes)
        assertTrue(summary.saved)
    }

    @Test
    fun invalidConfigIsRejected() {
        var threw = false
        try {
            ScreenRecordConfig(maxDurationMs = 0L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            ScreenRecordConfig(maxFileSizeBytes = -1L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    // --- ScreenFrameRing: N/N-1 ring buffer, diff, duplicates, export ---

    private fun sample(
        cells: IntArray,
        width: Int,
        height: Int,
        screenWidth: Int = width,
        screenHeight: Int = height,
    ): FrameSample = FrameSample(cells, width, height, screenWidth, screenHeight)

    @Test
    fun ringFirstFrameIsBaselineAndNextFrameDiffsAgainstPrevious() {
        val ring = ScreenFrameRing(capacity = 4)
        val first = ring.pushGrid(IntArray(4), 2, 2, timestampMs = 100L, screenWidth = 20, screenHeight = 40)
        assertTrue(first.accepted)
        assertFalse(first.duplicate)
        assertTrue(first.metadata.baseline)
        assertEquals(0, first.metadata.index)
        assertEquals(100L, first.metadata.timestampMs)
        assertEquals(0, first.metadata.changedPercent)
        assertTrue(first.metadata.regions.isEmpty())
        assertNull(first.diff)

        val second = ring.pushGrid(
            intArrayOf(0, 255, 0, 0),
            2,
            2,
            timestampMs = 250L,
            screenWidth = 20,
            screenHeight = 40,
        )
        assertTrue(second.accepted)
        assertFalse(second.metadata.baseline)
        assertEquals(1, second.metadata.index)
        assertEquals(250L, second.metadata.timestampMs)
        assertEquals(25, second.metadata.changedPercent)
        assertEquals(1, second.metadata.changedCells)
        assertEquals(4, second.metadata.totalCells)
        assertEquals(1, second.metadata.regions.size)
        val region = second.metadata.regions.single()
        assertEquals(10, region.left)
        assertEquals(0, region.top)
        assertEquals(20, region.right)
        assertEquals(20, region.bottom)
        assertEquals(2, ring.size)
        assertEquals(0, ring.previous()?.metadata?.index)
        assertEquals(1, ring.latest()?.metadata?.index)
        assertEquals(1, ring.compareLatest()?.changedCells)
        assertEquals(25, ring.compareLatest()?.percent)
    }

    @Test
    fun ringSkipsDuplicateFramesAndDoesNotConsumeIndex() {
        val ring = ScreenFrameRing(capacity = 4)
        ring.push(sample(IntArray(4), 2, 2), 100L)
        val duplicate = ring.push(sample(IntArray(4), 2, 2), 200L)
        assertFalse(duplicate.accepted)
        assertTrue(duplicate.duplicate)
        assertTrue(duplicate.metadata.duplicate)
        assertFalse(duplicate.metadata.baseline)
        assertEquals(0, duplicate.metadata.index)
        assertEquals(200L, duplicate.metadata.timestampMs)
        assertEquals(0, duplicate.metadata.changedPercent)
        assertEquals(0, duplicate.diff?.changedCells)
        assertEquals(1, ring.size)
        assertEquals(1, ring.skippedDuplicates)
        assertEquals(2, ring.totalPushed)
        assertEquals(0, ring.latest()?.metadata?.index)

        val changed = ring.push(sample(intArrayOf(0, 255, 0, 0), 2, 2), 300L)
        assertTrue(changed.accepted)
        assertEquals(1, changed.metadata.index)
        assertEquals(25, changed.metadata.changedPercent)
        assertEquals(2, ring.size)
        assertEquals(3, ring.totalPushed)
        assertEquals(1, ring.skippedDuplicates)

        val duplicateOfSecond = ring.push(sample(intArrayOf(0, 255, 0, 0), 2, 2), 400L)
        assertFalse(duplicateOfSecond.accepted)
        assertEquals(1, duplicateOfSecond.metadata.index)
        assertEquals(0, duplicateOfSecond.diff?.changedCells)
        assertEquals(2, ring.skippedDuplicates)
        assertEquals(2, ring.size)
        assertEquals(1, ring.lastComparison()?.metadata?.index)
        assertTrue(ring.lastComparison()?.metadata?.duplicate == true)
    }

    @Test
    fun ringHonorsDuplicatePercentThreshold() {
        val ring = ScreenFrameRing(capacity = 4, duplicatePercent = 30)
        ring.push(sample(IntArray(4), 2, 2), 100L)
        val small = ring.push(sample(intArrayOf(255, 0, 0, 0), 2, 2), 200L)
        assertFalse(small.accepted)
        assertTrue(small.duplicate)
        assertEquals(25, small.metadata.changedPercent)
        assertEquals(1, ring.size)
        assertEquals(1, ring.skippedDuplicates)

        val exact = ScreenFrameRing(capacity = 4)
        exact.push(sample(IntArray(4), 2, 2), 100L)
        val accepted = exact.push(sample(intArrayOf(255, 0, 0, 0), 2, 2), 200L)
        assertTrue(accepted.accepted)
        assertEquals(25, accepted.metadata.changedPercent)
    }

    @Test
    fun ringEvictsOldestAndKeepsOrder() {
        val ring = ScreenFrameRing(capacity = 3)
        val values = listOf(0, 60, 120, 180, 255)
        values.forEachIndexed { i, v ->
            val result = ring.push(sample(IntArray(4) { v }, 2, 2), timestampMs = (i + 1) * 100L)
            assertTrue(result.accepted)
            assertEquals(i, result.metadata.index)
        }
        assertEquals(3, ring.size)
        assertEquals(5, ring.totalPushed)
        assertEquals(listOf(2, 3, 4), ring.snapshot().map { it.metadata.index })
        assertEquals(listOf(300L, 400L, 500L), ring.snapshot().map { it.metadata.timestampMs })
        assertEquals(3, ring.previous()?.metadata?.index)
        assertEquals(4, ring.latest()?.metadata?.index)
        val diff = ring.compareLatest()
        assertNotNull(diff)
        assertEquals(4, diff?.changedCells)
        assertEquals(100, diff?.percent)
    }

    @Test
    fun ringCapacityOneStillDiffsAgainstPreviousAcceptedFrame() {
        val ring = ScreenFrameRing(capacity = 1)
        ring.push(sample(intArrayOf(0, 0), 2, 1), 100L)
        val second = ring.push(sample(intArrayOf(100, 0), 2, 1), 200L)
        assertTrue(second.accepted)
        assertEquals(1, second.metadata.changedCells)
        assertEquals(1, ring.size)
        assertNull(ring.previous())
        assertNull(ring.compareLatest())

        val third = ring.push(sample(intArrayOf(100, 30), 2, 1), 300L)
        assertTrue(third.accepted)
        assertEquals(2, third.metadata.index)
        assertEquals(1, third.metadata.changedCells)
        assertEquals(1, third.diff?.changedCells)
        assertEquals(2, ring.latest()?.metadata?.index)
    }

    @Test
    fun ringGridSizeChangeIsNotDuplicateAndReportsFullChange() {
        val ring = ScreenFrameRing(capacity = 4)
        ring.push(sample(IntArray(4), 2, 2, screenWidth = 20, screenHeight = 40), 100L)
        val resized = ring.push(sample(IntArray(9), 3, 3, screenWidth = 30, screenHeight = 60), 200L)
        assertTrue(resized.accepted)
        assertFalse(resized.duplicate)
        assertTrue(resized.diff?.gridSizeChanged == true)
        assertEquals(100, resized.metadata.changedPercent)
        assertEquals(9, resized.metadata.totalCells)
        assertEquals(1, resized.metadata.index)
        assertEquals(2, ring.size)
        assertEquals(0, ring.skippedDuplicates)
    }

    @Test
    fun ringExportSerializesMetadataRegionsAndRoundTrips() {
        val ring = ScreenFrameRing(capacity = 4)
        ring.pushGrid(IntArray(4), 2, 2, timestampMs = 100L, screenWidth = 20, screenHeight = 40)
        val second = ring.pushGrid(
            intArrayOf(0, 255, 0, 0),
            2,
            2,
            timestampMs = 250L,
            screenWidth = 20,
            screenHeight = 40,
        )
        val json = ring.exportJson()
        assertEquals(4, json.getInt("capacity"))
        assertEquals(2, json.getInt("size"))
        assertEquals(2, json.getInt("total_pushed"))
        assertEquals(0, json.getInt("skipped_duplicates"))
        val frames = json.getJSONArray("frames")
        assertEquals(2, frames.length())
        assertTrue(frames.getJSONObject(0).getBoolean("baseline"))
        assertEquals(100L, frames.getJSONObject(0).getLong("timestamp_ms"))
        val secondJson = frames.getJSONObject(1)
        assertEquals(1, secondJson.getInt("index"))
        assertEquals(25, secondJson.getInt("changed_percent"))
        val regions = secondJson.getJSONArray("regions")
        assertEquals(1, regions.length())
        assertEquals(10, regions.getJSONObject(0).getInt("left"))
        assertEquals(20, regions.getJSONObject(0).getInt("right"))
        val last = json.getJSONObject("last_comparison")
        assertEquals(1, last.getInt("index"))
        assertTrue(last.getBoolean("accepted"))
        assertFalse(last.getBoolean("duplicate"))
        assertFalse(last.getBoolean("grid_size_changed"))

        val withPixels = ring.exportJson(includePixels = true)
        assertEquals(
            4,
            withPixels.getJSONArray("frames").getJSONObject(0).getJSONArray("cells").length(),
        )
        assertFalse(ring.exportMetadataJson().getJSONArray("frames").getJSONObject(0).has("cells"))
        assertTrue(ring.exportJsonString().contains("\"frames\""))

        val restored = FrameMetadata.fromJson(secondJson)
        assertEquals(second.metadata, restored)
        assertEquals(second.metadata.regions, restored.regions)
        assertEquals(second.metadata.gridWidth, restored.gridWidth)
        assertEquals(second.metadata.screenHeight, restored.screenHeight)
    }

    @Test
    fun ringClearResetsStateAndNextFrameIsBaseline() {
        val ring = ScreenFrameRing(capacity = 2)
        ring.push(sample(IntArray(4), 2, 2), 100L)
        ring.push(sample(IntArray(4), 2, 2), 200L)
        ring.push(sample(intArrayOf(255, 0, 0, 0), 2, 2), 300L)
        assertTrue(ring.skippedDuplicates > 0)
        ring.clear()
        assertEquals(0, ring.size)
        assertEquals(0, ring.totalPushed)
        assertEquals(0, ring.skippedDuplicates)
        assertNull(ring.latest())
        assertNull(ring.lastComparison())
        val baseline = ring.push(sample(IntArray(4), 2, 2), 400L)
        assertTrue(baseline.metadata.baseline)
        assertEquals(0, baseline.metadata.index)
        assertEquals(1, ring.totalPushed)
    }

    // --- ScreenRecordToolHandler: ToolProtocol-compatible JSON operations ---

    private class ToolFixture(
        val factory: FakeBackendFactory = FakeBackendFactory(),
        val backend: FakeBackend = FakeBackend(),
        val ring: ScreenFrameRing = ScreenFrameRing(capacity = 4),
        val config: ScreenRecordConfig = ScreenRecordConfig(),
    ) {
        var nowMs: Long = 1_000L
        val clock = ScreenRecordClock { nowMs }
        val recorder = ScreenRecorder(config = config, backendFactory = factory)
        val handler = ScreenRecordToolHandler(recorder, ring, clock)

        init {
            factory.onCreate = { backend }
        }
    }

    private fun parse(result: String): JSONObject = JSONObject(result)

    @Test
    fun toolValidationRejectsUnknownActionAndBadParams() {
        val f = ToolFixture()
        val unknown = parse(f.handler.handle("screen_record_fly", JSONObject()))
        assertFalse(unknown.getBoolean("ok"))
        assertEquals("UNKNOWN_ACTION", unknown.getJSONObject("error").getString("code"))
        assertFalse(unknown.getJSONObject("error").getBoolean("retryable"))

        val missingPath = parse(f.handler.handle(ScreenRecordToolActions.START, JSONObject()))
        assertFalse(missingPath.getBoolean("ok"))
        assertEquals("INVALID_PARAMS", missingPath.getJSONObject("error").getString("code"))
        assertEquals(0, f.factory.created.size)

        val badLimit = parse(
            f.handler.handle(
                ScreenRecordToolActions.DIFF,
                JSONObject().put("limit", 0),
            ),
        )
        assertFalse(badLimit.getBoolean("ok"))
        assertEquals("INVALID_PARAMS", badLimit.getJSONObject("error").getString("code"))

        val badLimitType = parse(
            f.handler.handle(
                ScreenRecordToolActions.DIFF,
                JSONObject().put("limit", "many"),
            ),
        )
        assertFalse(badLimitType.getBoolean("ok"))
        assertEquals("INVALID_PARAMS", badLimitType.getJSONObject("error").getString("code"))
    }

    @Test
    fun toolStartStatusStopRoundTripAndErrors() {
        val f = ToolFixture()
        val dryRun = parse(
            f.handler.handle(
                ScreenRecordToolActions.START,
                JSONObject().put("path", "/tmp/dry.mp4").put("dry_run", true),
            ),
        )
        assertTrue(dryRun.getBoolean("ok"))
        assertTrue(dryRun.getBoolean("dry_run"))
        assertTrue(dryRun.getBoolean("would_start"))
        assertEquals(0, f.factory.created.size)
        assertEquals(ScreenRecordState.IDLE, f.recorder.currentState)

        val started = parse(
            f.handler.handle(
                ScreenRecordToolActions.START,
                JSONObject().put("path", "/tmp/tool.mp4"),
            ),
        )
        assertTrue(started.getBoolean("ok"))
        assertEquals("RECORDING", started.getString("state"))
        assertEquals("/tmp/tool.mp4", started.getString("output_path"))

        val again = parse(
            f.handler.handle(
                ScreenRecordToolActions.START,
                JSONObject().put("path", "/tmp/other.mp4"),
            ),
        )
        assertFalse(again.getBoolean("ok"))
        assertEquals("ALREADY_RECORDING", again.getJSONObject("error").getString("code"))

        f.nowMs = 3_500L
        val status = parse(
            f.handler.handle(ScreenRecordToolActions.STATUS, JSONObject()),
        )
        assertTrue(status.getBoolean("ok"))
        assertEquals("RECORDING", status.getString("state"))
        assertTrue(status.getBoolean("recording"))
        assertEquals(2_500L, status.getLong("elapsed_ms"))
        assertEquals(2_500L, status.getLong("duration_ms"))
        assertEquals(f.config.maxDurationMs, status.getLong("max_duration_ms"))
        assertEquals(f.config.maxFileSizeBytes, status.getLong("max_file_size_bytes"))
        assertEquals(0, status.getJSONObject("frames").getInt("size"))

        val stopped = parse(
            f.handler.handle(ScreenRecordToolActions.STOP, JSONObject()),
        )
        assertTrue(stopped.getBoolean("ok"))
        assertEquals("COMPLETED", stopped.getString("state"))
        assertEquals("USER", stopped.getString("stop_reason"))
        assertEquals(2_500L, stopped.getLong("duration_ms"))
        assertTrue(stopped.getBoolean("saved"))
        assertEquals("/tmp/tool.mp4", stopped.getString("output_path"))
        assertEquals(1, f.backend.stopCount)

        val stopAgain = parse(
            f.handler.handle(ScreenRecordToolActions.STOP, JSONObject()),
        )
        assertFalse(stopAgain.getBoolean("ok"))
        assertEquals("NOT_RECORDING", stopAgain.getJSONObject("error").getString("code"))
    }

    @Test
    fun toolStatusEnforcesDurationLimitAndSerializesErrorShape() {
        val f = ToolFixture(config = ScreenRecordConfig(maxDurationMs = 1_000L, maxFileSizeBytes = 5_000L))
        val started = parse(
            f.handler.handle(
                ScreenRecordToolActions.START,
                JSONObject().put("path", "/tmp/limit.mp4"),
            ),
        )
        assertTrue(started.getBoolean("ok"))
        f.nowMs = 2_500L
        val status = parse(
            f.handler.handle(ScreenRecordToolActions.STATUS, JSONObject()),
        )
        assertTrue(status.getBoolean("ok"))
        assertEquals("COMPLETED", status.getString("state"))
        assertFalse(status.getBoolean("recording"))
        assertEquals("MAX_DURATION", status.getString("stop_reason"))
        assertEquals(1_000L, status.getLong("duration_ms"))
        assertTrue(status.getBoolean("saved"))
        assertEquals(1, f.backend.stopCount)
    }

    @Test
    fun toolDiffReturnsNoFramesErrorThenLatestMetadata() {
        val f = ToolFixture()
        val empty = parse(
            f.handler.handle(ScreenRecordToolActions.DIFF, JSONObject()),
        )
        assertFalse(empty.getBoolean("ok"))
        assertEquals("NO_FRAMES", empty.getJSONObject("error").getString("code"))
        assertTrue(empty.getJSONObject("error").getBoolean("retryable"))

        f.ring.pushGrid(IntArray(4), 2, 2, timestampMs = 100L, screenWidth = 20, screenHeight = 40)
        val baseline = parse(
            f.handler.handle(ScreenRecordToolActions.DIFF, JSONObject()),
        )
        assertTrue(baseline.getBoolean("ok"))
        assertEquals(1, baseline.getInt("frame_count"))
        assertEquals(0, baseline.getJSONObject("diff").getInt("index"))
        assertTrue(baseline.getJSONObject("diff").getBoolean("accepted"))
        assertTrue(baseline.getJSONObject("diff").getBoolean("baseline"))

        f.ring.pushGrid(
            intArrayOf(0, 255, 0, 0),
            2,
            2,
            timestampMs = 250L,
            screenWidth = 20,
            screenHeight = 40,
        )
        val diff = parse(
            f.handler.handle(
                ScreenRecordToolActions.DIFF,
                JSONObject().put("limit", 2),
            ),
        )
        assertTrue(diff.getBoolean("ok"))
        assertEquals("screen_record_diff", diff.getString("action"))
        assertEquals(2, diff.getInt("frame_count"))
        assertEquals(0, diff.getInt("skipped_duplicates"))
        val meta = diff.getJSONObject("diff")
        assertEquals(1, meta.getInt("index"))
        assertEquals(25, meta.getInt("changed_percent"))
        assertEquals(1, meta.getJSONArray("regions").length())
        assertEquals(2, diff.getJSONArray("frames").length())

        val defaultLimit = parse(
            f.handler.handle(ScreenRecordToolActions.DIFF, JSONObject()),
        )
        assertEquals(1, defaultLimit.getJSONArray("frames").length())
        assertEquals(1, defaultLimit.getJSONArray("frames").getJSONObject(0).getInt("index"))
    }

    @Test
    fun toolErrorJsonMatchesToolProtocolShape() {
        val f = ToolFixture()
        val response = parse(f.handler.handle(ScreenRecordToolActions.STOP, JSONObject()))
        assertFalse(response.getBoolean("ok"))
        val error = response.getJSONObject("error")
        assertEquals("NOT_RECORDING", error.getString("code"))
        assertTrue(error.getString("reason").isNotBlank())
        assertTrue(error.getString("hint").isNotBlank())
        assertFalse(error.getBoolean("retryable"))
        assertEquals(setOf("ok", "error"), response.keySet())
        assertEquals(setOf("code", "reason", "hint", "retryable"), error.keySet())
    }
}
