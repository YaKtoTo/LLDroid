package com.lldroid.agent

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.view.Surface
import org.json.JSONObject
import java.io.File

/**
 * Запись экрана (MediaProjection + MediaRecorder) с детерминированной машиной
 * состояний, лимитами размера/времени, отменой и структурированными ошибками.
 *
 * Чистая часть ([ScreenRecorder], [ScreenRecordConfig], [ScreenRecordBackend])
 * не вызывает Android API и полностью тестируется на JVM через фейковый backend.
 * Android-реализация ([MediaProjectionScreenRecordBackend] /
 * [MediaProjectionBackendFactory]) изолирована в конце файла.
 */

/** Часы записи; в тестах подменяются ручным временем. */
fun interface ScreenRecordClock {
    fun nowMs(): Long

    companion object {
        val SYSTEM: ScreenRecordClock = ScreenRecordClock { System.nanoTime() / 1_000_000L }
    }
}

/** Настройки записи. Лимиты проверяются контроллером на каждом [ScreenRecorder.tick]. */
data class ScreenRecordConfig(
    val maxDurationMs: Long = 120_000L,
    val maxFileSizeBytes: Long = 200L * 1024L * 1024L,
    val videoWidth: Int = 720,
    val videoHeight: Int = 1280,
    val bitrate: Int = 4_000_000,
    val frameRate: Int = 30,
) {
    init {
        require(maxDurationMs > 0L) { "maxDurationMs must be positive" }
        require(maxFileSizeBytes > 0L) { "maxFileSizeBytes must be positive" }
        require(videoWidth > 0 && videoHeight > 0) { "video size must be positive" }
        require(bitrate > 0) { "bitrate must be positive" }
        require(frameRate > 0) { "frameRate must be positive" }
    }
}

/** Запрос на запись, который получает backend при старте. */
data class ScreenRecordRequest(
    val outputPath: String,
    val videoWidth: Int,
    val videoHeight: Int,
    val bitrate: Int,
    val frameRate: Int,
    val maxDurationMs: Long,
    val maxFileSizeBytes: Long,
)

/** Ошибка backend'а, означающая отсутствие/недоступность реализации записи. */
class ScreenRecordBackendUnavailableException(message: String) : IllegalStateException(message)

/** Абстракция MediaRecorder: позволяет тестировать контроллер без Android API. */
interface ScreenRecordBackend {
    /** Подготавливает и запускает запись. При ошибке бросает исключение. */
    fun start(request: ScreenRecordRequest)

    /** Останавливает запись, освобождает ресурсы и возвращает итоговый размер файла. */
    fun stop(): Long

    /** Прерывает запись и освобождает ресурсы (файл может быть недописан). */
    fun abort()

    /** Текущий размер файла записи в байтах (для проверки лимита размера). */
    fun currentBytes(): Long = 0L
}

/** Фабрика backend'ов: создаёт новый backend на каждую запись. */
fun interface ScreenRecordBackendFactory {
    fun create(request: ScreenRecordRequest): ScreenRecordBackend
}

enum class ScreenRecordState {
    IDLE,
    RECORDING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

enum class ScreenRecordStopReason {
    USER,
    MAX_DURATION,
    MAX_FILE_SIZE,
    ERROR,
    CANCELLED,
}

/** Структурированная ошибка; сериализуется в формате ToolProtocol. */
data class ScreenRecordError(
    val code: String,
    val reason: String,
    val hint: String,
    val retryable: Boolean = false,
) {
    internal fun toToolFailure(): ToolProtocol.Failure =
        ToolProtocol.Failure(code, reason, hint, retryable)

    fun toJson(): JSONObject = ToolProtocol.errorJson(toToolFailure())
}

/** Итог/снимок записи: путь сохранения, длительность и размер файла. */
data class ScreenRecordingSummary(
    val outputPath: String,
    val startedAtMs: Long,
    val stoppedAtMs: Long?,
    val durationMs: Long,
    val sizeBytes: Long,
    val stopReason: ScreenRecordStopReason?,
    val saved: Boolean,
)

data class ScreenRecordOperationResult(
    val ok: Boolean,
    val state: ScreenRecordState,
    val summary: ScreenRecordingSummary? = null,
    val error: ScreenRecordError? = null,
)

/**
 * Машина состояний записи экрана.
 *
 * Переходы:
 *  - IDLE/COMPLETED/FAILED/CANCELLED --start--> RECORDING | FAILED
 *  - RECORDING --stop--> COMPLETED | FAILED
 *  - RECORDING --tick (лимит)--> COMPLETED | FAILED
 *  - RECORDING --cancel--> CANCELLED
 *
 * Время передаётся явно (`nowMs`), поэтому поведение детерминировано в тестах.
 */
class ScreenRecorder(
    val config: ScreenRecordConfig = ScreenRecordConfig(),
    private val backendFactory: ScreenRecordBackendFactory = ScreenRecordBackendFactory {
        throw ScreenRecordBackendUnavailableException(
            "Screen recording backend is not configured.",
        )
    },
    private val clock: ScreenRecordClock = ScreenRecordClock.SYSTEM,
) {
    private var state: ScreenRecordState = ScreenRecordState.IDLE
    private var startedAtMs: Long = 0L
    private var activeRequest: ScreenRecordRequest? = null
    private var backend: ScreenRecordBackend? = null
    private var lastSummary: ScreenRecordingSummary? = null
    private var lastError: ScreenRecordError? = null
    private var lastBytes: Long = 0L

    val currentState: ScreenRecordState get() = state

    val isRecording: Boolean get() = state == ScreenRecordState.RECORDING

    /** Путь последней/текущей записи (null до первого запуска). */
    val savePath: String? get() = activeRequest?.outputPath ?: lastSummary?.outputPath

    val error: ScreenRecordError? get() = lastError

    val summary: ScreenRecordingSummary? get() = lastSummary

    fun start(outputPath: String): ScreenRecordOperationResult = start(outputPath, clock.nowMs())

    @Synchronized
    fun start(outputPath: String, nowMs: Long): ScreenRecordOperationResult {
        if (state == ScreenRecordState.RECORDING) {
            return rejected(
                state,
                ScreenRecordError(
                    code = "ALREADY_RECORDING",
                    reason = "Screen recording is already in progress.",
                    hint = "Stop or cancel the current recording before starting a new one.",
                ),
                lastSummary,
            )
        }
        val trimmedPath = outputPath.trim()
        if (trimmedPath.isEmpty()) {
            return rejected(
                state,
                ScreenRecordError(
                    code = "INVALID_PARAMS",
                    reason = "screen_record_start: missing output path.",
                    hint = "Pass a non-empty file path (for example cacheDir/screen_record.mp4).",
                ),
                lastSummary,
            )
        }
        val request = ScreenRecordRequest(
            outputPath = trimmedPath,
            videoWidth = config.videoWidth,
            videoHeight = config.videoHeight,
            bitrate = config.bitrate,
            frameRate = config.frameRate,
            maxDurationMs = config.maxDurationMs,
            maxFileSizeBytes = config.maxFileSizeBytes,
        )
        val created: ScreenRecordBackend = try {
            backendFactory.create(request)
        } catch (t: Throwable) {
            return failStart(trimmedPath, nowMs, t)
        }
        return try {
            created.start(request)
            backend = created
            activeRequest = request
            startedAtMs = nowMs
            lastBytes = 0L
            lastError = null
            state = ScreenRecordState.RECORDING
            val summary = activeSummary(nowMs, 0L)
            lastSummary = summary
            ScreenRecordOperationResult(ok = true, state = state, summary = summary)
        } catch (t: Throwable) {
            runCatching { created.abort() }
            failStart(trimmedPath, nowMs, t)
        }
    }

    fun stop(): ScreenRecordOperationResult = stop(clock.nowMs())

    @Synchronized
    fun stop(nowMs: Long): ScreenRecordOperationResult {
        if (state != ScreenRecordState.RECORDING) return notRecording()
        return finish(nowMs, ScreenRecordStopReason.USER)
    }

    fun cancel(): ScreenRecordOperationResult = cancel(clock.nowMs())

    @Synchronized
    fun cancel(nowMs: Long): ScreenRecordOperationResult {
        if (state != ScreenRecordState.RECORDING) return notRecording()
        val request = activeRequest
        val activeBackend = backend
        var abortError: ScreenRecordError? = null
        try {
            activeBackend?.abort()
        } catch (t: Throwable) {
            abortError = ScreenRecordError(
                code = "BACKEND_ABORT_FAILED",
                reason = "Failed to abort screen recording: ${t.message ?: t.javaClass.simpleName}",
                hint = "The recording was marked cancelled; release MediaProjection resources manually.",
            )
        }
        val bytes = runCatching { activeBackend?.currentBytes() ?: 0L }
            .getOrDefault(lastBytes)
            .coerceAtLeast(0L)
        lastBytes = bytes
        val stoppedAt = nowMs.coerceAtLeast(startedAtMs)
        val summary = ScreenRecordingSummary(
            outputPath = request?.outputPath ?: lastSummary?.outputPath.orEmpty(),
            startedAtMs = startedAtMs,
            stoppedAtMs = stoppedAt,
            durationMs = stoppedAt - startedAtMs,
            sizeBytes = bytes,
            stopReason = ScreenRecordStopReason.CANCELLED,
            saved = false,
        )
        state = ScreenRecordState.CANCELLED
        backend = null
        activeRequest = null
        lastSummary = summary
        lastError = abortError
        return ScreenRecordOperationResult(
            ok = abortError == null,
            state = state,
            summary = summary,
            error = abortError,
        )
    }

    /**
     * Проверяет лимиты времени/размера. При превышении автоматически останавливает
     * запись ([ScreenRecordStopReason.MAX_DURATION] / [ScreenRecordStopReason.MAX_FILE_SIZE]).
     */
    fun tick(nowMs: Long = clock.nowMs(), reportedBytes: Long? = null): ScreenRecordOperationResult {
        return tickChecked(nowMs, reportedBytes)
    }

    @Synchronized
    private fun tickChecked(nowMs: Long, reportedBytes: Long?): ScreenRecordOperationResult {
        if (state != ScreenRecordState.RECORDING) {
            return ScreenRecordOperationResult(ok = true, state = state, summary = lastSummary)
        }
        val bytes = when {
            reportedBytes != null -> reportedBytes.coerceAtLeast(0L)
            else -> runCatching { backend?.currentBytes() ?: lastBytes }
                .getOrDefault(lastBytes)
                .coerceAtLeast(0L)
        }
        lastBytes = bytes
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
        if (elapsed >= config.maxDurationMs) {
            return finish(nowMs, ScreenRecordStopReason.MAX_DURATION)
        }
        if (bytes >= config.maxFileSizeBytes) {
            return finish(nowMs, ScreenRecordStopReason.MAX_FILE_SIZE)
        }
        val summary = activeSummary(nowMs, bytes)
        lastSummary = summary
        return ScreenRecordOperationResult(ok = true, state = state, summary = summary)
    }

    fun status(nowMs: Long = clock.nowMs()): ScreenRecordOperationResult = statusChecked(nowMs)

    @Synchronized
    private fun statusChecked(nowMs: Long): ScreenRecordOperationResult {
        if (state != ScreenRecordState.RECORDING) {
            return ScreenRecordOperationResult(
                ok = true,
                state = state,
                summary = lastSummary,
                error = lastError,
            )
        }
        val bytes = runCatching { backend?.currentBytes() ?: lastBytes }
            .getOrDefault(lastBytes)
            .coerceAtLeast(0L)
        lastBytes = bytes
        val summary = activeSummary(nowMs, bytes)
        lastSummary = summary
        return ScreenRecordOperationResult(ok = true, state = state, summary = summary)
    }

    /** Пройденное время записи в мс: текущее для активной, итоговое для завершённой. */
    fun elapsedMs(nowMs: Long = clock.nowMs()): Long {
        return if (state == ScreenRecordState.RECORDING) {
            (nowMs - startedAtMs).coerceAtLeast(0L)
        } else {
            lastSummary?.durationMs ?: 0L
        }
    }

    /** Текущий размер файла записи (или итоговый после остановки). */
    @Synchronized
    fun sizeBytes(): Long {
        if (state != ScreenRecordState.RECORDING) return lastSummary?.sizeBytes ?: 0L
        val bytes = runCatching { backend?.currentBytes() ?: lastBytes }
            .getOrDefault(lastBytes)
            .coerceAtLeast(0L)
        lastBytes = bytes
        return bytes
    }

    @Synchronized
    private fun finish(nowMs: Long, reason: ScreenRecordStopReason): ScreenRecordOperationResult {
        val request = activeRequest
        val activeBackend = backend
        val stoppedAt = when (reason) {
            ScreenRecordStopReason.MAX_DURATION ->
                minOf(nowMs, startedAtMs + config.maxDurationMs).coerceAtLeast(startedAtMs)
            else -> nowMs.coerceAtLeast(startedAtMs)
        }
        val finalBytes: Long
        try {
            finalBytes = activeBackend?.stop() ?: lastBytes
        } catch (t: Throwable) {
            val observed = runCatching { activeBackend?.currentBytes() ?: lastBytes }
                .getOrDefault(lastBytes)
                .coerceAtLeast(0L)
            val summary = ScreenRecordingSummary(
                outputPath = request?.outputPath ?: lastSummary?.outputPath.orEmpty(),
                startedAtMs = startedAtMs,
                stoppedAtMs = stoppedAt,
                durationMs = stoppedAt - startedAtMs,
                sizeBytes = observed,
                stopReason = reason,
                saved = false,
            )
            val error = ScreenRecordError(
                code = "BACKEND_STOP_FAILED",
                reason = "Failed to stop screen recording: ${t.message ?: t.javaClass.simpleName}",
                hint = "The recorder was released; check whether the output file is playable.",
            )
            state = ScreenRecordState.FAILED
            backend = null
            activeRequest = null
            lastSummary = summary
            lastError = error
            return ScreenRecordOperationResult(
                ok = false,
                state = state,
                summary = summary,
                error = error,
            )
        }
        val size = finalBytes.coerceAtLeast(0L)
        val summary = ScreenRecordingSummary(
            outputPath = request?.outputPath ?: lastSummary?.outputPath.orEmpty(),
            startedAtMs = startedAtMs,
            stoppedAtMs = stoppedAt,
            durationMs = stoppedAt - startedAtMs,
            sizeBytes = size,
            stopReason = reason,
            saved = true,
        )
        state = ScreenRecordState.COMPLETED
        backend = null
        activeRequest = null
        lastSummary = summary
        lastError = null
        return ScreenRecordOperationResult(ok = true, state = state, summary = summary)
    }

    private fun failStart(
        outputPath: String,
        nowMs: Long,
        throwable: Throwable,
    ): ScreenRecordOperationResult {
        val error = when (throwable) {
            is SecurityException -> ScreenRecordError(
                code = "PERMISSION_DENIED",
                reason = "Screen capture permission is missing or was revoked.",
                hint = "Request MediaProjection consent again via createScreenCaptureIntent().",
            )
            is ScreenRecordBackendUnavailableException -> ScreenRecordError(
                code = "BACKEND_UNAVAILABLE",
                reason = throwable.message ?: "Screen recording backend is unavailable.",
                hint = "Initialize ScreenRecorder with MediaProjectionBackendFactory.",
            )
            else -> ScreenRecordError(
                code = "BACKEND_START_FAILED",
                reason = "Failed to start screen recording: ${throwable.message ?: throwable.javaClass.simpleName}",
                hint = "Check the output path, storage space and MediaProjection consent, then retry.",
                retryable = true,
            )
        }
        val summary = ScreenRecordingSummary(
            outputPath = outputPath,
            startedAtMs = nowMs,
            stoppedAtMs = nowMs,
            durationMs = 0L,
            sizeBytes = 0L,
            stopReason = ScreenRecordStopReason.ERROR,
            saved = false,
        )
        state = ScreenRecordState.FAILED
        backend = null
        activeRequest = null
        lastSummary = summary
        lastError = error
        return ScreenRecordOperationResult(
            ok = false,
            state = state,
            summary = summary,
            error = error,
        )
    }

    private fun activeSummary(nowMs: Long, bytes: Long): ScreenRecordingSummary {
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
        return ScreenRecordingSummary(
            outputPath = activeRequest?.outputPath ?: lastSummary?.outputPath.orEmpty(),
            startedAtMs = startedAtMs,
            stoppedAtMs = null,
            durationMs = elapsed,
            sizeBytes = bytes,
            stopReason = null,
            saved = false,
        )
    }

    private fun notRecording(): ScreenRecordOperationResult = rejected(
        state,
        ScreenRecordError(
            code = "NOT_RECORDING",
            reason = "No active screen recording.",
            hint = "Call screen_record_start first.",
        ),
        lastSummary,
    )

    private fun rejected(
        state: ScreenRecordState,
        error: ScreenRecordError,
        summary: ScreenRecordingSummary?,
    ): ScreenRecordOperationResult {
        lastError = error
        return ScreenRecordOperationResult(
            ok = false,
            state = state,
            summary = summary,
            error = error,
        )
    }
}

/**
 * Android-реализация backend'а: MediaRecorder (MPEG_4/H264) + VirtualDisplay из
 * MediaProjection. Вызывать только на устройстве; в JVM-тестах не используется.
 */
class MediaProjectionScreenRecordBackend(
    private val context: Context,
    private val projection: MediaProjection,
    private val densityDpi: Int,
) : ScreenRecordBackend {
    private var recorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var inputSurface: Surface? = null
    private var request: ScreenRecordRequest? = null
    @Volatile
    private var autoStopped: Boolean = false

    @Suppress("DEPRECATION")
    override fun start(request: ScreenRecordRequest) {
        this.request = request
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }
        autoStopped = false
        try {
            mr.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) {
                    autoStopped = true
                }
            }
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            mr.setVideoSize(request.videoWidth, request.videoHeight)
            mr.setVideoFrameRate(request.frameRate)
            mr.setVideoEncodingBitRate(request.bitrate)
            mr.setMaxDuration(
                request.maxDurationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
            mr.setMaxFileSize(request.maxFileSizeBytes)
            mr.setOutputFile(request.outputPath)
            mr.prepare()
            val surface = mr.surface
            inputSurface = surface
            virtualDisplay = projection.createVirtualDisplay(
                "LLDroidScreenRecord",
                request.videoWidth,
                request.videoHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null,
            )
            mr.start()
            recorder = mr
        } catch (t: Throwable) {
            runCatching { mr.reset() }
            runCatching { mr.release() }
            releaseDisplay()
            throw t
        }
    }

    override fun stop(): Long {
        val mr = recorder
        val req = request
        var failure: Throwable? = null
        try {
            if (mr != null && !autoStopped) {
                try {
                    mr.stop()
                } catch (t: Throwable) {
                    // MediaRecorder may have already stopped itself at a limit.
                    if (outputLength(req) <= 0L) failure = t
                }
            }
        } finally {
            releaseAll()
        }
        failure?.let { throw it }
        return outputLength(req)
    }

    override fun abort() {
        runCatching { recorder?.stop() }
        releaseAll()
    }

    override fun currentBytes(): Long = outputLength(request)

    private fun outputLength(req: ScreenRecordRequest?): Long {
        val path = req?.outputPath ?: return 0L
        return runCatching { File(path).length() }.getOrDefault(0L)
    }

    private fun releaseDisplay() {
        runCatching { virtualDisplay?.release() }
        runCatching { inputSurface?.release() }
        virtualDisplay = null
        inputSurface = null
    }

    private fun releaseAll() {
        releaseDisplay()
        val mr = recorder
        recorder = null
        if (mr != null) {
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
    }
}

/** Фабрика Android-backend'ов поверх уже выданного MediaProjection. */
class MediaProjectionBackendFactory(
    private val context: Context,
    private val projection: MediaProjection,
    private val densityDpi: Int = context.resources.displayMetrics.densityDpi,
) : ScreenRecordBackendFactory {
    override fun create(request: ScreenRecordRequest): ScreenRecordBackend =
        MediaProjectionScreenRecordBackend(context.applicationContext ?: context, projection, densityDpi)
}

/** Имена действий агента для записи экрана и сравнения кадров. */
object ScreenRecordToolActions {
    const val START = "screen_record_start"
    const val STOP = "screen_record_stop"
    const val STATUS = "screen_record_status"
    const val DIFF = "screen_record_diff"

    val ALL: Set<String> = setOf(START, STOP, STATUS, DIFF)
}

/**
 * Операции агента start/stop/status/diff. Возвращают строки JSON:
 * успех — `{"ok":true,...}`, ошибка — формат ToolProtocol
 * `{"ok":false,"error":{"code":...,"reason":...,"hint":...,"retryable":...}}`.
 */
class ScreenRecordToolHandler(
    private val recorder: ScreenRecorder,
    private val frames: ScreenFrameRing,
    private val clock: ScreenRecordClock = ScreenRecordClock.SYSTEM,
) {
    internal fun validate(action: String, params: JSONObject): ToolProtocol.Failure? {
        if (action !in ScreenRecordToolActions.ALL) {
            return ToolProtocol.Failure(
                code = "UNKNOWN_ACTION",
                reason = "Unknown action '$action'.",
                hint = "Use screen_record_start, screen_record_stop, screen_record_status or screen_record_diff.",
            )
        }
        return when (action) {
            ScreenRecordToolActions.START -> {
                if (params.optString("path", "").isBlank()) {
                    ToolProtocol.Failure(
                        code = "INVALID_PARAMS",
                        reason = "screen_record_start: missing path.",
                        hint = "Pass params.path for the output MP4 file.",
                    )
                } else {
                    null
                }
            }
            ScreenRecordToolActions.DIFF -> {
                if (!params.has("limit") || params.isNull("limit")) {
                    null
                } else {
                    val raw = params.opt("limit")
                    val limit = (raw as? Number)?.toInt()
                    if (limit == null || limit !in 1..MAX_DIFF_LIMIT) {
                        ToolProtocol.Failure(
                            code = "INVALID_PARAMS",
                            reason = "screen_record_diff: limit must be an integer in 1..$MAX_DIFF_LIMIT.",
                            hint = "Omit limit or pass a value between 1 and $MAX_DIFF_LIMIT.",
                        )
                    } else {
                        null
                    }
                }
            }
            else -> null
        }
    }

    fun handle(action: String, params: JSONObject): String {
        val failure = validate(action, params)
        if (failure != null) return ToolProtocol.errorMessage(failure)
        if (params.optBoolean("dry_run", false)) return dryRunJson(action, params).toString()
        val nowMs = clock.nowMs()
        return when (action) {
            ScreenRecordToolActions.START -> {
                val path = params.optString("path").trim()
                val result = recorder.start(path, nowMs)
                val error = result.error
                if (!result.ok && error != null) {
                    ToolProtocol.errorMessage(error.toToolFailure())
                } else {
                    successJson(action, result, nowMs).toString()
                }
            }
            ScreenRecordToolActions.STOP -> {
                val result = recorder.stop(nowMs)
                val error = result.error
                if (!result.ok && error != null) {
                    ToolProtocol.errorMessage(error.toToolFailure())
                } else {
                    successJson(action, result, nowMs).toString()
                }
            }
            ScreenRecordToolActions.STATUS -> {
                val result = recorder.tick(nowMs)
                val error = result.error
                if (!result.ok && error != null) {
                    ToolProtocol.errorMessage(error.toToolFailure())
                } else {
                    val json = successJson(action, result, nowMs)
                    json.put("recording", result.state == ScreenRecordState.RECORDING)
                    json.put("max_duration_ms", recorder.config.maxDurationMs)
                    json.put("max_file_size_bytes", recorder.config.maxFileSizeBytes)
                    json.put(
                        "frames",
                        JSONObject()
                            .put("capacity", frames.capacity)
                            .put("size", frames.size)
                            .put("total_pushed", frames.totalPushed)
                            .put("skipped_duplicates", frames.skippedDuplicates)
                            .put("latest_index", frames.latest()?.metadata?.index ?: JSONObject.NULL)
                            .put(
                                "last_changed_percent",
                                frames.lastComparison()?.metadata?.changedPercent ?: JSONObject.NULL,
                            ),
                    )
                    json.toString()
                }
            }
            ScreenRecordToolActions.DIFF -> diffJson(params).toString()
            else -> ToolProtocol.errorMessage(failure ?: UNKNOWN_FAILURE)
        }
    }

    private fun diffJson(params: JSONObject): JSONObject {
        if (frames.size == 0) {
            return ToolProtocol.errorJson("NO_FRAMES", NO_FRAMES_REASON, NO_FRAMES_HINT, retryable = true)
        }
        val limit = if (params.has("limit") && !params.isNull("limit")) {
            params.optInt("limit", 1).coerceIn(1, MAX_DIFF_LIMIT)
        } else {
            1
        }
        val json = JSONObject()
            .put("ok", true)
            .put("action", ScreenRecordToolActions.DIFF)
            .put("frame_count", frames.size)
            .put("capacity", frames.capacity)
            .put("total_pushed", frames.totalPushed)
            .put("skipped_duplicates", frames.skippedDuplicates)
        val last = frames.lastComparison()
        if (last != null) {
            json.put(
                "diff",
                last.metadata.toJson()
                    .put("accepted", last.accepted)
                    .put("grid_size_changed", last.diff?.gridSizeChanged ?: false),
            )
        } else {
            json.put("diff", JSONObject.NULL)
        }
        val recent = frames.snapshot().takeLast(limit)
        json.put(
            "frames",
            org.json.JSONArray().apply {
                recent.forEach { put(it.metadata.toJson()) }
            },
        )
        return json
    }

    private fun successJson(
        action: String,
        result: ScreenRecordOperationResult,
        nowMs: Long,
    ): JSONObject {
        val json = JSONObject()
            .put("ok", true)
            .put("action", action)
            .put("state", result.state.name)
        val summary = result.summary
        if (summary != null) {
            json.put("output_path", summary.outputPath)
            json.put("path", summary.outputPath)
            json.put("started_at_ms", summary.startedAtMs)
            if (summary.stoppedAtMs != null) json.put("stopped_at_ms", summary.stoppedAtMs)
            json.put("duration_ms", summary.durationMs)
            json.put("elapsed_ms", summary.durationMs)
            json.put("size_bytes", summary.sizeBytes)
            json.put("saved", summary.saved)
            if (summary.stopReason != null) {
                json.put("stop_reason", summary.stopReason.name)
            }
        } else {
            json.put("elapsed_ms", recorder.elapsedMs(nowMs))
        }
        return json
    }

    private fun dryRunJson(action: String, params: JSONObject): JSONObject {
        val json = JSONObject()
            .put("ok", true)
            .put("dry_run", true)
            .put("action", action)
        when (action) {
            ScreenRecordToolActions.START -> {
                json.put("would_start", true)
                json.put("output_path", params.optString("path").trim())
                json.put("max_duration_ms", recorder.config.maxDurationMs)
                json.put("max_file_size_bytes", recorder.config.maxFileSizeBytes)
            }
            ScreenRecordToolActions.STOP -> json.put("would_stop", recorder.isRecording)
            ScreenRecordToolActions.STATUS -> json.put("state", recorder.currentState.name)
            ScreenRecordToolActions.DIFF -> {
                json.put("limit", params.optInt("limit", 1))
                json.put("frame_count", frames.size)
            }
        }
        return json
    }

    private companion object {
        const val MAX_DIFF_LIMIT = 50
        const val NO_FRAMES_REASON = "No frames have been captured yet."
        const val NO_FRAMES_HINT =
            "Capture a frame with ScreenFrameRing.push() (e.g. via screen_diff) before requesting the diff."
        val UNKNOWN_FAILURE = ToolProtocol.Failure(
            "UNKNOWN_ACTION",
            "Unsupported screen record action.",
            "Use screen_record_start, screen_record_stop, screen_record_status or screen_record_diff.",
        )
    }
}
