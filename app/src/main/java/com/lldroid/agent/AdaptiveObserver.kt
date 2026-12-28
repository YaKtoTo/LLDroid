package com.lldroid.agent

import kotlin.math.min

/**
 * Адаптивное наблюдение экрана без полноценного WebRTC-стрима.
 *
 * Файл намеренно не зависит от Android API (кроме чистых типов [ScreenRegion] и
 * [ScreenDiffCore] из ScreenDiff.kt) и состоит из трёх слоёв:
 *
 * 1. [FrameSample] / [FrameDiff] / [FrameCapture] / [FrameDiffer] / [ObserverClock] —
 *    интерфейсы захвата, сравнения и времени, которые легко подменить в тестах.
 * 2. [ScreenChangeSampler] — делает кадр, сравнивает с предыдущим, ждёт стабилизации
 *    экрана после изменения и умеет отменяться.
 * 3. [AdaptiveObserver] — чистая машина состояний: после действий агента решает,
 *    когда делать следующий кадр (debounce, минимальный интервал, backoff при
 *    статике, ускорение при серии изменений, лимит частоты и бюджета кадров) и
 *    отдаёт события/снимок состояния для UI и тестов.
 */

/** Кадр для сравнения: сетка яркости (0..255) и исходные размеры экрана. */
class FrameSample(
    cells: IntArray,
    val gridWidth: Int,
    val gridHeight: Int,
    val screenWidth: Int = gridWidth,
    val screenHeight: Int = gridHeight,
) {
    private val cellsData: IntArray = cells.copyOf()

    /** Копия, чтобы вызывающий не мог испортить baseline кадра. */
    val cells: IntArray get() = cellsData.copyOf()

    init {
        require(gridWidth > 0 && gridHeight > 0) { "grid size must be positive" }
        require(cellsData.size == gridWidth * gridHeight) {
            "cells size ${cellsData.size} != ${gridWidth}x$gridHeight"
        }
        require(screenWidth >= 0 && screenHeight >= 0) { "screen size must be non-negative" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrameSample) return false
        return gridWidth == other.gridWidth &&
            gridHeight == other.gridHeight &&
            screenWidth == other.screenWidth &&
            screenHeight == other.screenHeight &&
            cellsData.contentEquals(other.cellsData)
    }

    override fun hashCode(): Int {
        var result = cellsData.contentHashCode()
        result = 31 * result + gridWidth
        result = 31 * result + gridHeight
        result = 31 * result + screenWidth
        result = 31 * result + screenHeight
        return result
    }
}

/** Результат сравнения двух кадров; порог значимости задаётся в процентах. */
data class FrameDiff(
    val changedCells: Int,
    val totalCells: Int,
    val percent: Int,
    val regions: List<ScreenRegion> = emptyList(),
    val gridSizeChanged: Boolean = false,
) {
    fun isSignificant(minPercent: Int): Boolean = when {
        gridSizeChanged -> true
        minPercent <= 0 -> changedCells > 0
        else -> percent >= minPercent
    }
}

/** Источник кадра. Возвращает null, если кадр сейчас недоступен. */
fun interface FrameCapture {
    fun capture(): FrameSample?
}

/** Сравнение кадров с порогом различия яркости ячеек. */
fun interface FrameDiffer {
    fun diff(previous: FrameSample, current: FrameSample, threshold: Int): FrameDiff
}

/** Абстракция времени: нужна для детерминированных JVM-тестов. */
interface ObserverClock {
    fun nowMs(): Long
    fun sleep(ms: Long)
}

/** Монотонные часы для устройства: не прыгают при смене системного времени. */
object MonotonicClock : ObserverClock {
    override fun nowMs(): Long = System.nanoTime() / 1_000_000L

    override fun sleep(ms: Long) {
        if (ms <= 0L) return
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

/** Сигнал отмены для сэмплирования и ожидания стабилизации. */
fun interface CancelSignal {
    fun isCancelled(): Boolean

    companion object {
        val NEVER: CancelSignal = CancelSignal { false }
    }
}

/** Отменяемый токен, который можно передать в [ScreenChangeSampler.sample]. */
class ObserverCancellation : CancelSignal {
    @Volatile
    private var cancelled = false

    override fun isCancelled(): Boolean = cancelled

    @Synchronized
    fun cancel() {
        cancelled = true
    }

    fun reset() {
        cancelled = false
    }
}

/** Реализация [FrameDiffer] поверх существующего [ScreenDiffCore]. */
object ScreenDiffFrameDiffer : FrameDiffer {
    override fun diff(previous: FrameSample, current: FrameSample, threshold: Int): FrameDiff {
        if (previous.gridWidth != current.gridWidth ||
            previous.gridHeight != current.gridHeight ||
            previous.screenWidth != current.screenWidth ||
            previous.screenHeight != current.screenHeight
        ) {
            val total = current.cells.size
            return FrameDiff(
                changedCells = total,
                totalCells = total,
                percent = 100,
                regions = emptyList(),
                gridSizeChanged = true,
            )
        }
        val grid = ScreenDiffCore.diff(
            previous.cells,
            current.cells,
            current.gridWidth,
            current.gridHeight,
            threshold.coerceIn(0, 255),
        )
        val percent = ScreenDiffCore.percent(grid.changedCells, grid.totalCells)
        val regions = grid.regions.map { region ->
            ScreenRegion(
                left = region.left * current.screenWidth / current.gridWidth,
                top = region.top * current.screenHeight / current.gridHeight,
                right = region.right * current.screenWidth / current.gridWidth,
                bottom = region.bottom * current.screenHeight / current.gridHeight,
            )
        }
        return FrameDiff(
            changedCells = grid.changedCells,
            totalCells = grid.totalCells,
            percent = percent,
            regions = regions,
        )
    }
}

/** Настройки адаптивного наблюдения. */
data class ObserverConfig(
    val initialDelayMs: Long = 0L,
    val minIntervalMs: Long = 250L,
    val baseIntervalMs: Long = 800L,
    val maxIntervalMs: Long = 6_000L,
    val debounceMs: Long = 150L,
    val staticBackoffFactor: Double = 1.6,
    val burstWindowMs: Long = 4_000L,
    val burstThreshold: Int = 2,
    val burstIntervalMs: Long = 250L,
    val changeThresholdPercent: Int = 2,
    val pixelThreshold: Int = 28,
    val stabilizePollMs: Long = 150L,
    val stabilizeQuietMs: Long = 250L,
    val stabilizeTimeoutMs: Long = 1_500L,
    val maxStabilizeFrames: Int = 6,
    val maxCapturesPerMinute: Int = 30,
    val maxTotalCaptures: Int = 300,
) {
    init {
        require(initialDelayMs >= 0L) { "initialDelayMs < 0" }
        require(minIntervalMs >= 0L) { "minIntervalMs < 0" }
        require(baseIntervalMs > 0L) { "baseIntervalMs <= 0" }
        require(maxIntervalMs >= baseIntervalMs) { "maxIntervalMs < baseIntervalMs" }
        require(burstIntervalMs >= minIntervalMs) { "burstIntervalMs < minIntervalMs" }
        require(burstIntervalMs <= maxIntervalMs) { "burstIntervalMs > maxIntervalMs" }
        require(debounceMs >= 0L) { "debounceMs < 0" }
        require(staticBackoffFactor >= 1.0 && staticBackoffFactor.isFinite()) {
            "staticBackoffFactor must be >= 1"
        }
        require(burstWindowMs > 0L) { "burstWindowMs <= 0" }
        require(burstThreshold >= 1) { "burstThreshold < 1" }
        require(changeThresholdPercent in 0..100) { "changeThresholdPercent not in 0..100" }
        require(pixelThreshold in 0..255) { "pixelThreshold not in 0..255" }
        require(stabilizePollMs > 0L) { "stabilizePollMs <= 0" }
        require(stabilizeQuietMs >= 0L) { "stabilizeQuietMs < 0" }
        require(stabilizeTimeoutMs >= 0L) { "stabilizeTimeoutMs < 0" }
        require(maxStabilizeFrames >= 1) { "maxStabilizeFrames < 1" }
        require(maxCapturesPerMinute > 0) { "maxCapturesPerMinute <= 0" }
        require(maxTotalCaptures > 0) { "maxTotalCaptures <= 0" }
    }
}

/** Итог одного прохода [ScreenChangeSampler.sample]. */
sealed class SampleResult {
    data class Collected(
        val baseline: Boolean,
        val diff: FrameDiff?,
        val changed: Boolean,
        val stable: Boolean,
        val timedOut: Boolean,
        val frames: Int,
        val durationMs: Long,
        val maxPercentChanged: Int,
        val finalFrame: FrameSample,
    ) : SampleResult()

    data class CaptureFailed(
        val atMs: Long,
        val message: String? = null,
    ) : SampleResult()

    object Cancelled : SampleResult()
}

/**
 * Делает один кадр, сравнивает его с сохранённым базовым (или предыдущим
 * стабилизированным) кадром. Если экран изменился, продолжает снимать кадры с
 * шагом [ObserverConfig.stabilizePollMs], пока изменения не утихнут на
 * [ObserverConfig.stabilizeQuietMs], не истечёт таймаут/лимит кадров или не
 * сработает отмена. Полностью потоковый захват (WebRTC) не нужен.
 */
class ScreenChangeSampler(
    private val config: ObserverConfig,
    private val capture: FrameCapture,
    private val differ: FrameDiffer = ScreenDiffFrameDiffer,
    private val clock: ObserverClock = MonotonicClock,
) {
    private var previous: FrameSample? = null

    val hasBaseline: Boolean @Synchronized get() = previous != null

    @Synchronized
    fun currentBaseline(): FrameSample? = previous

    @Synchronized
    fun resetBaseline() {
        previous = null
    }

    @Synchronized
    fun sample(cancel: CancelSignal = CancelSignal.NEVER): SampleResult {
        val startedAt = clock.nowMs()
        if (cancel.isCancelled()) return SampleResult.Cancelled
        val first = capture.capture() ?: return SampleResult.CaptureFailed(clock.nowMs())
        val baselineFrame: FrameSample = previous ?: run {
            previous = first
            return SampleResult.Collected(
                baseline = true,
                diff = null,
                changed = false,
                stable = true,
                timedOut = false,
                frames = 1,
                durationMs = (clock.nowMs() - startedAt).coerceAtLeast(0L),
                maxPercentChanged = 0,
                finalFrame = first,
            )
        }
        if (cancel.isCancelled()) return SampleResult.Cancelled

        val deadline = startedAt + config.stabilizeTimeoutMs
        var prevStep = baselineFrame
        var current = first
        var frames = 1
        var stepDiff = differ.diff(prevStep, current, config.pixelThreshold)
        var maxPercent = stepDiff.percent
        var changedDuringSampling = stepDiff.isSignificant(config.changeThresholdPercent)
        var lastChangeAt = if (changedDuringSampling) clock.nowMs() else startedAt
        prevStep = current
        var timedOut = false

        while (changedDuringSampling) {
            val now = clock.nowMs()
            if (now >= deadline) {
                timedOut = true
                break
            }
            if (frames >= config.maxStabilizeFrames) {
                timedOut = true
                break
            }
            val significantNow = stepDiff.isSignificant(config.changeThresholdPercent)
            if (!significantNow && now - lastChangeAt >= config.stabilizeQuietMs) break
            val target = if (significantNow) {
                min(deadline, now + config.stabilizePollMs)
            } else {
                min(deadline, lastChangeAt + config.stabilizeQuietMs)
            }
            val sleepTarget = if (target <= now) min(deadline, now + config.stabilizePollMs) else target
            if (!sleepUntil(sleepTarget, cancel)) return SampleResult.Cancelled
            val next = capture.capture() ?: return SampleResult.CaptureFailed(clock.nowMs())
            if (cancel.isCancelled()) return SampleResult.Cancelled
            frames++
            stepDiff = differ.diff(prevStep, next, config.pixelThreshold)
            prevStep = next
            if (stepDiff.percent > maxPercent) maxPercent = stepDiff.percent
            if (stepDiff.isSignificant(config.changeThresholdPercent)) {
                changedDuringSampling = true
                lastChangeAt = clock.nowMs()
            }
        }

        val finalFrame = prevStep
        val totalDiff = differ.diff(baselineFrame, finalFrame, config.pixelThreshold)
        previous = finalFrame
        return SampleResult.Collected(
            baseline = false,
            diff = totalDiff,
            changed = totalDiff.isSignificant(config.changeThresholdPercent),
            stable = !timedOut,
            timedOut = timedOut,
            frames = frames,
            durationMs = (clock.nowMs() - startedAt).coerceAtLeast(0L),
            maxPercentChanged = maxOf(maxPercent, totalDiff.percent),
            finalFrame = finalFrame,
        )
    }

    private fun sleepUntil(targetMs: Long, cancel: CancelSignal): Boolean {
        while (true) {
            if (cancel.isCancelled()) return false
            val before = clock.nowMs()
            val remaining = targetMs - before
            if (remaining <= 0L) return true
            clock.sleep(min(remaining, CANCEL_SLICE_MS))
            if (clock.nowMs() <= before) return !cancel.isCancelled()
        }
    }

    private companion object {
        const val CANCEL_SLICE_MS = 25L
    }
}

enum class ObserverState {
    IDLE,
    SCHEDULED,
    CAPTURING,
    STOPPED,
}

enum class CaptureReason {
    INITIAL,
    AFTER_ACTION,
    CHANGE_FOLLOW_UP,
    PERIODIC,
}

enum class SkipReason {
    MIN_INTERVAL,
    RATE_LIMIT,
    BUDGET,
}

sealed class ObserverEvent {
    data class Started(val atMs: Long, val firstCaptureAtMs: Long) : ObserverEvent()
    data class ActionObserved(
        val action: String,
        val atMs: Long,
        val scheduledAtMs: Long?,
    ) : ObserverEvent()

    data class CaptureRequested(
        val atMs: Long,
        val reason: CaptureReason,
        val inBurst: Boolean,
    ) : ObserverEvent()

    data class CaptureSkipped(
        val atMs: Long,
        val reason: SkipReason,
        val retryAtMs: Long?,
    ) : ObserverEvent()

    data class FrameCaptured(
        val atMs: Long,
        val baseline: Boolean,
        val diff: FrameDiff?,
        val frames: Int,
        val durationMs: Long,
        val maxPercentChanged: Int,
    ) : ObserverEvent()

    data class SamplingFinished(
        val atMs: Long,
        val timedOut: Boolean,
        val frames: Int,
        val durationMs: Long,
    ) : ObserverEvent()

    data class ScreenChanged(
        val atMs: Long,
        val diff: FrameDiff,
        val nextIntervalMs: Long,
        val inBurst: Boolean,
    ) : ObserverEvent()

    data class ScreenStatic(
        val atMs: Long,
        val percent: Int,
        val staticStreak: Int,
        val nextIntervalMs: Long,
    ) : ObserverEvent()

    data class BurstStarted(val atMs: Long, val changesInWindow: Int) : ObserverEvent()
    data class BurstEnded(val atMs: Long) : ObserverEvent()

    data class CaptureFailed(
        val atMs: Long,
        val message: String,
        val retryAtMs: Long,
    ) : ObserverEvent()

    data class SamplingCancelled(val atMs: Long) : ObserverEvent()
    data class Cancelled(val atMs: Long) : ObserverEvent()
    data class Stopped(val atMs: Long) : ObserverEvent()
}

/** Снимок состояния наблюдателя для UI и тестов. */
data class ObserverSnapshot(
    val state: ObserverState,
    val nextCaptureAtMs: Long?,
    val nextReason: CaptureReason?,
    val lastCaptureAtMs: Long?,
    val currentIntervalMs: Long,
    val staticStreak: Int,
    val changeStreak: Int,
    val inBurst: Boolean,
    val debouncing: Boolean,
    val totalCaptures: Int,
    val capturesInLastMinute: Int,
    val rateLimitedSkips: Int,
    val failureStreak: Int,
    val budgetExhausted: Boolean,
    val lastPercent: Int,
    val lastDiff: FrameDiff?,
) {
    val isActive: Boolean
        get() = state == ObserverState.SCHEDULED || state == ObserverState.CAPTURING
}

/**
 * Чистая машина состояний адаптивного наблюдения.
 *
 * Все методы принимают `nowMs` явно — время не читается внутри, поэтому
 * поведение полностью детерминировано в JVM-тестах. Сэмплер (захват + diff +
 * ожидание стабилизации) вызывается интегратором: [onTick] сообщает
 * [ObserverEvent.CaptureRequested], после завершения сэмпла нужно вызвать
 * [onSampleResult] с результатом и текущим временем.
 */
class AdaptiveObserver(
    val config: ObserverConfig = ObserverConfig(),
    private val listener: ((ObserverEvent) -> Unit)? = null,
) {
    private var state = ObserverState.IDLE
    private var nextCaptureAtMs: Long? = null
    private var nextReason: CaptureReason? = null
    private var lastCaptureAtMs: Long? = null
    private var currentIntervalMs = config.baseIntervalMs
    private var staticStreak = 0
    private var changeStreak = 0
    private var inBurst = false
    private var debouncing = false
    private var failureStreak = 0
    private var budgetExhausted = false
    private var totalCaptures = 0
    private var rateLimitedSkips = 0
    private var pendingActionDuringCaptureAtMs: Long? = null
    private val captureTimestamps = mutableListOf<Long>()
    private val changeTimestamps = mutableListOf<Long>()
    private var lastPercent = 0
    private var lastDiff: FrameDiff? = null
    private var lastNowMs = 0L
    private val recent = mutableListOf<ObserverEvent>()

    val events: List<ObserverEvent>
        @Synchronized get() = recent.toList()

    @Synchronized
    fun start(nowMs: Long): List<ObserverEvent> {
        if (state == ObserverState.SCHEDULED || state == ObserverState.CAPTURING) return emptyList()
        resetState()
        lastNowMs = nowMs
        state = ObserverState.SCHEDULED
        val firstAt = nowMs + config.initialDelayMs
        nextCaptureAtMs = firstAt
        nextReason = CaptureReason.INITIAL
        return emit(ObserverEvent.Started(nowMs, firstAt))
    }

    @Synchronized
    fun stop(nowMs: Long): List<ObserverEvent> {
        lastNowMs = nowMs
        if (state == ObserverState.IDLE || state == ObserverState.STOPPED) return emptyList()
        state = ObserverState.STOPPED
        nextCaptureAtMs = null
        nextReason = null
        debouncing = false
        pendingActionDuringCaptureAtMs = null
        return emit(ObserverEvent.Stopped(nowMs))
    }

    fun cancel(nowMs: Long): List<ObserverEvent> {
        lastNowMs = nowMs
        if (state == ObserverState.IDLE || state == ObserverState.STOPPED) return emptyList()
        state = ObserverState.STOPPED
        nextCaptureAtMs = null
        nextReason = null
        debouncing = false
        pendingActionDuringCaptureAtMs = null
        return emit(ObserverEvent.Cancelled(nowMs))
    }

    /** Сообщает о действии агента; несколько действий подряд склеиваются debounce-ом. */
    @Synchronized
    fun onAction(action: String, nowMs: Long): List<ObserverEvent> {
        lastNowMs = nowMs
        if (state != ObserverState.SCHEDULED && state != ObserverState.CAPTURING) return emptyList()
        if (state == ObserverState.CAPTURING) {
            pendingActionDuringCaptureAtMs = nowMs
            return emit(ObserverEvent.ActionObserved(action, nowMs, null))
        }
        val scheduledAt = withMinGap(nowMs + config.debounceMs)
        nextCaptureAtMs = scheduledAt
        nextReason = CaptureReason.AFTER_ACTION
        debouncing = scheduledAt > nowMs
        return emit(ObserverEvent.ActionObserved(action, nowMs, scheduledAt))
    }

    /**
     * Продвигает время. Если пора делать кадр и лимиты позволяют — возвращает
     * [ObserverEvent.CaptureRequested] и переводит машину в [ObserverState.CAPTURING].
     * Иначе возвращает пустой список или [ObserverEvent.CaptureSkipped].
     */
    @Synchronized
    fun onTick(nowMs: Long): List<ObserverEvent> {
        lastNowMs = nowMs
        if (state != ObserverState.SCHEDULED) return emptyList()
        val due = nextCaptureAtMs ?: return emptyList()
        if (nowMs < due) return emptyList()
        val blocked = limitBlock(nowMs)
        if (blocked != null) {
            if (blocked.reason == SkipReason.BUDGET) {
                budgetExhausted = true
                nextCaptureAtMs = null
                nextReason = null
                state = ObserverState.STOPPED
            } else {
                nextCaptureAtMs = blocked.retryAtMs
            }
            rateLimitedSkips++
            return emit(ObserverEvent.CaptureSkipped(nowMs, blocked.reason, blocked.retryAtMs))
        }
        pruneCaptureWindow(nowMs)
        captureTimestamps += nowMs
        totalCaptures++
        lastCaptureAtMs = nowMs
        state = ObserverState.CAPTURING
        debouncing = false
        val reason = nextReason ?: CaptureReason.PERIODIC
        nextCaptureAtMs = null
        nextReason = null
        return emit(ObserverEvent.CaptureRequested(nowMs, reason, inBurst))
    }

    /** Применяет результат сэмпла и планирует следующий кадр по адаптивной политике. */
    @Synchronized
    fun onSampleResult(result: SampleResult, nowMs: Long): List<ObserverEvent> {
        lastNowMs = nowMs
        if (state != ObserverState.CAPTURING) return emptyList()
        state = ObserverState.SCHEDULED
        val pendingActionAt = pendingActionDuringCaptureAtMs
        pendingActionDuringCaptureAtMs = null
        val out = mutableListOf<ObserverEvent>()

        when (result) {
            is SampleResult.Cancelled -> {
                failureStreak = 0
                val retryInterval = currentIntervalMs.coerceAtLeast(config.minIntervalMs)
                out += record(ObserverEvent.SamplingCancelled(nowMs))
                schedule(nowMs, retryInterval, CaptureReason.PERIODIC)
            }
            is SampleResult.CaptureFailed -> {
                failureStreak++
                val retryInterval = minOf(
                    config.maxIntervalMs,
                    maxOf(
                        config.minIntervalMs,
                        (currentIntervalMs * config.staticBackoffFactor).toLong(),
                    ),
                )
                currentIntervalMs = retryInterval
                out += record(
                    ObserverEvent.CaptureFailed(
                        atMs = nowMs,
                        message = result.message ?: "capture failed",
                        retryAtMs = nowMs + retryInterval,
                    ),
                )
                schedule(nowMs, retryInterval, CaptureReason.PERIODIC)
            }
            is SampleResult.Collected -> {
                failureStreak = 0
                lastDiff = result.diff
                lastPercent = result.diff?.percent ?: 0
                out += record(
                    ObserverEvent.FrameCaptured(
                        atMs = nowMs,
                        baseline = result.baseline,
                        diff = result.diff,
                        frames = result.frames,
                        durationMs = result.durationMs,
                        maxPercentChanged = result.maxPercentChanged,
                    ),
                )
                out += record(
                    ObserverEvent.SamplingFinished(
                        atMs = nowMs,
                        timedOut = result.timedOut,
                        frames = result.frames,
                        durationMs = result.durationMs,
                    ),
                )
                when {
                    result.baseline -> {
                        staticStreak = 0
                        changeStreak = 0
                        inBurst = false
                        changeTimestamps.clear()
                        currentIntervalMs = config.baseIntervalMs
                        schedule(nowMs, config.baseIntervalMs, CaptureReason.PERIODIC)
                    }
                    result.changed -> handleChanged(nowMs, result.diff, out)
                    else -> handleStatic(nowMs, out)
                }
            }
        }

        if (pendingActionAt != null) {
            val pendingAt = withMinGap(maxOf(nowMs, pendingActionAt + config.debounceMs))
            nextCaptureAtMs = pendingAt
            nextReason = CaptureReason.AFTER_ACTION
            debouncing = pendingAt > nowMs
        }
        return out
    }

    @Synchronized
    fun snapshot(nowMs: Long = lastNowMs): ObserverSnapshot {
        pruneCaptureWindow(nowMs)
        return ObserverSnapshot(
            state = state,
            nextCaptureAtMs = nextCaptureAtMs,
            nextReason = nextReason,
            lastCaptureAtMs = lastCaptureAtMs,
            currentIntervalMs = currentIntervalMs,
            staticStreak = staticStreak,
            changeStreak = changeStreak,
            inBurst = inBurst,
            debouncing = debouncing,
            totalCaptures = totalCaptures,
            capturesInLastMinute = captureTimestamps.size,
            rateLimitedSkips = rateLimitedSkips,
            failureStreak = failureStreak,
            budgetExhausted = budgetExhausted,
            lastPercent = lastPercent,
            lastDiff = lastDiff,
        )
    }

    @Synchronized
    fun timeUntilNextCaptureMs(nowMs: Long): Long? {
        if (state != ObserverState.SCHEDULED) return null
        val due = nextCaptureAtMs ?: return null
        return (due - nowMs).coerceAtLeast(0L)
    }

    private fun handleChanged(
        nowMs: Long,
        diff: FrameDiff?,
        out: MutableList<ObserverEvent>,
    ) {
        staticStreak = 0
        changeStreak++
        changeTimestamps += nowMs
        changeTimestamps.removeAll { nowMs - it > config.burstWindowMs }
        val wasInBurst = inBurst
        inBurst = changeTimestamps.size >= config.burstThreshold
        if (inBurst && !wasInBurst) {
            out += record(ObserverEvent.BurstStarted(nowMs, changeTimestamps.size))
        }
        val interval = if (inBurst) {
            config.burstIntervalMs
        } else {
            maxOf(config.minIntervalMs, config.baseIntervalMs / 2)
        }
        currentIntervalMs = interval
        val safeDiff = diff ?: FrameDiff(0, 0, 0)
        out += record(ObserverEvent.ScreenChanged(nowMs, safeDiff, interval, inBurst))
        schedule(nowMs, interval, CaptureReason.CHANGE_FOLLOW_UP)
    }

    private fun handleStatic(
        nowMs: Long,
        out: MutableList<ObserverEvent>,
    ) {
        changeStreak = 0
        if (inBurst) {
            inBurst = false
            out += record(ObserverEvent.BurstEnded(nowMs))
        }
        changeTimestamps.clear()
        staticStreak++
        val exponent = (staticStreak - 1).coerceAtMost(30)
        val raw = (config.baseIntervalMs * Math.pow(config.staticBackoffFactor, exponent.toDouble())).toLong()
        val interval = raw.coerceIn(config.minIntervalMs, config.maxIntervalMs)
        currentIntervalMs = interval
        out += record(ObserverEvent.ScreenStatic(nowMs, lastPercent, staticStreak, interval))
        schedule(nowMs, interval, CaptureReason.PERIODIC)
    }

    private fun schedule(nowMs: Long, intervalMs: Long, reason: CaptureReason) {
        nextCaptureAtMs = withMinGap(nowMs + intervalMs)
        nextReason = reason
        debouncing = false
    }

    private fun withMinGap(targetMs: Long): Long {
        val last = lastCaptureAtMs ?: return targetMs
        return maxOf(targetMs, last + config.minIntervalMs)
    }

    private data class LimitBlock(val reason: SkipReason, val retryAtMs: Long?)

    private fun limitBlock(nowMs: Long): LimitBlock? {
        val last = lastCaptureAtMs
        if (last != null && nowMs - last < config.minIntervalMs) {
            return LimitBlock(SkipReason.MIN_INTERVAL, last + config.minIntervalMs)
        }
        pruneCaptureWindow(nowMs)
        if (captureTimestamps.size >= config.maxCapturesPerMinute) {
            val retryAt = captureTimestamps.min() + CAPTURE_WINDOW_MS
            return LimitBlock(SkipReason.RATE_LIMIT, maxOf(retryAt, nowMs + 1L))
        }
        if (totalCaptures >= config.maxTotalCaptures) {
            return LimitBlock(SkipReason.BUDGET, null)
        }
        return null
    }

    private fun pruneCaptureWindow(nowMs: Long) {
        captureTimestamps.removeAll { nowMs - it >= CAPTURE_WINDOW_MS }
    }

    private fun resetState() {
        nextCaptureAtMs = null
        nextReason = null
        lastCaptureAtMs = null
        currentIntervalMs = config.baseIntervalMs
        staticStreak = 0
        changeStreak = 0
        inBurst = false
        debouncing = false
        failureStreak = 0
        budgetExhausted = false
        totalCaptures = 0
        rateLimitedSkips = 0
        pendingActionDuringCaptureAtMs = null
        captureTimestamps.clear()
        changeTimestamps.clear()
        lastPercent = 0
        lastDiff = null
        recent.clear()
    }

    private fun emit(event: ObserverEvent): List<ObserverEvent> = listOf(record(event))

    private fun record(event: ObserverEvent): ObserverEvent {
        recent += event
        if (recent.size > MAX_EVENTS) recent.removeAt(0)
        listener?.invoke(event)
        return event
    }

    private companion object {
        const val CAPTURE_WINDOW_MS = 60_000L
        const val MAX_EVENTS = 512
    }
}
