package com.lldroid.agent

import kotlin.math.floor
import kotlin.math.min

/** Направление прокрутки: FORWARD — контент вверх (палец снизу вверх). */
enum class ScrollDirection {
    FORWARD,
    BACKWARD,
}

/**
 * Инсеты экрана в пикселях.
 *  - [left]/[top]/[right]/[bottom] — системные панели (статус-бар, нав-бар, вырезы);
 *  - [imeBottom] — высота открытой клавиатуры от нижнего края экрана (перекрывает
 *    нижнюю системную панель, поэтому берётся максимум из [bottom] и [imeBottom]);
 *  - [gestureLeft]/[gestureRight]/[gestureTop]/[gestureBottom] — дополнительные
 *    «мёртвые» полосы системных жестов у краёв экрана (edge-to-edge / landscape).
 */
data class ScrollInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val imeBottom: Int = 0,
    val gestureLeft: Int = 0,
    val gestureRight: Int = 0,
    val gestureTop: Int = 0,
    val gestureBottom: Int = 0,
)

data class Viewport(
    val width: Int,
    val height: Int,
    val insets: ScrollInsets = ScrollInsets(),
)

/** Безопасная прямоугольная область, внутри которой можно начинать и вести жест. */
data class SafeArea(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class SmartRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)

    fun containsX(x: Int): Boolean = x in left..right
}

data class SmartScrollConfig(
    /** Жёсткий предел хода: не более 55% доступной высоты. */
    val maxTravelFraction: Double = 0.55,
    val edgeMarginPx: Int = 24,
    val minSafeWidthPx: Int = 48,
    val minSafeHeightPx: Int = 120,
    val minTravelPx: Int = 40,
    val gestureEdgeInsetPx: Int = 40,
    val minGestureLanePx: Int = 80,
    val gestureDurationMs: Long = 320L,
    /** Свежие кадры после завершения жеста принимаются не раньше этой задержки. */
    val frameMinDelayMs: Long = 80L,
    val settleTimeoutMs: Long = 1200L,
    val settlePollIntervalMs: Long = 80L,
    val maxSettleFrames: Int = 12,
    val requiredStableFrames: Int = 2,
    val stableFrameThresholdPercent: Int = 1,
    val minProgressPercent: Int = 2,
    val maxAttemptsPerGesture: Int = 2,
)

data class GesturePlan(
    val direction: ScrollDirection,
    val startX: Int,
    val startY: Int,
    val endX: Int,
    val endY: Int,
    val durationMs: Long,
    val travelPx: Int,
    val safeArea: SafeArea,
    val attempt: Int,
)

/**
 * Наблюдение кадра экрана после жеста.
 *  - [timestampMs] — время захвата кадра (монотонное, мс);
 *  - [baselineDiffPercent] — процент изменения относительно кадра до жеста;
 *  - [consecutiveDiffPercent] — процент изменения относительно предыдущего кадра;
 *  - [signature] — необязательная подпись содержимого (хеш/текст UI-дерева);
 *  - [observedDirection] — необязательное фактическое направление сдвига контента.
 */
data class ScrollFrame(
    val timestampMs: Long,
    val baselineDiffPercent: Int,
    val consecutiveDiffPercent: Int,
    val signature: String? = null,
    val observedDirection: ScrollDirection? = null,
)

enum class ScrollPhase {
    IDLE,
    GESTURE_PENDING,
    SETTLING,
    DONE,
}

enum class ScrollOutcome {
    STABILIZED,
    EDGE_REACHED,
    REVERSED,
    TIMEOUT,
    FAILED,
    CANCELLED,
    UNAVAILABLE,
}

data class ScrollProgress(
    val direction: ScrollDirection,
    val attempt: Int,
    val framesObserved: Int,
    val changedPercent: Int,
    val stableFrames: Int,
    val elapsedMs: Long,
    val retrying: Boolean,
    val finalizing: Boolean,
)

data class ScrollResult(
    val outcome: ScrollOutcome,
    val direction: ScrollDirection,
    val attempts: Int,
    val changedPercent: Int,
    val elapsedMs: Long,
)

/** Визуальная обратная связь: начало / прогресс / конец прокрутки. */
interface ScrollFeedback {
    fun onStart(plan: GesturePlan) {}
    fun onProgress(progress: ScrollProgress) {}
    fun onEnd(result: ScrollResult) {}

    companion object {
        val NONE: ScrollFeedback = object : ScrollFeedback {}
    }
}

sealed class ScrollCommand {
    data class PerformGesture(val plan: GesturePlan) : ScrollCommand()
    data class AwaitFrame(val deadlineMs: Long, val nextCheckMs: Long) : ScrollCommand()
    data class Done(val result: ScrollResult) : ScrollCommand()
    object Idle : ScrollCommand()
}

/** Чистые расчёты безопасной области и параметров жеста. */
object SmartScrollPlanner {
    const val MAX_TRAVEL_FRACTION: Double = 0.55

    fun safeArea(viewport: Viewport, config: SmartScrollConfig = SmartScrollConfig()): SafeArea? {
        if (viewport.width <= 0 || viewport.height <= 0) return null
        val insets = viewport.insets
        val rawLeft = insets.left.coerceAtLeast(0) + insets.gestureLeft.coerceAtLeast(0)
        val rawRight = viewport.width - insets.right.coerceAtLeast(0) -
            insets.gestureRight.coerceAtLeast(0)
        val bottomInset = maxOf(insets.bottom.coerceAtLeast(0), insets.imeBottom.coerceAtLeast(0))
        val rawTop = insets.top.coerceAtLeast(0) + insets.gestureTop.coerceAtLeast(0)
        val rawBottom = viewport.height - bottomInset - insets.gestureBottom.coerceAtLeast(0)
        if (rawRight - rawLeft <= 0 || rawBottom - rawTop <= 0) return null

        val margin = config.edgeMarginPx.coerceAtLeast(0)
        val verticalRoom = rawBottom - rawTop
        val usableMargin = if (verticalRoom - 2 * margin >= config.minSafeHeightPx) margin else 0
        val left = rawLeft + usableMargin
        val right = rawRight - usableMargin
        val top = rawTop + usableMargin
        val bottom = rawBottom - usableMargin
        if (right - left < config.minSafeWidthPx || bottom - top < config.minSafeHeightPx) {
            return null
        }
        return SafeArea(left, top, right, bottom)
    }

    /** Доля хода в зависимости от доступной высоты (не больше 55%). */
    fun adaptiveFraction(safeHeight: Int): Double = when {
        safeHeight <= 800 -> 0.55
        safeHeight <= 1200 -> 0.52
        safeHeight <= 1800 -> 0.50
        safeHeight <= 2400 -> 0.47
        else -> 0.45
    }

    fun travelPx(safeHeight: Int, config: SmartScrollConfig = SmartScrollConfig()): Int {
        if (safeHeight <= 0) return 0
        val hardLimit = min(MAX_TRAVEL_FRACTION, config.maxTravelFraction.coerceAtLeast(0.0))
        if (hardLimit <= 0.0) return 0
        val fraction = min(hardLimit, adaptiveFraction(safeHeight))
        val cap = floor(safeHeight * hardLimit).toInt()
        val desired = floor(safeHeight * fraction).toInt()
        val floorTravel = min(config.minTravelPx.coerceAtLeast(1), cap)
        return desired.coerceIn(floorTravel, cap)
    }

    fun gestureDurationMs(config: SmartScrollConfig): Long =
        config.gestureDurationMs.coerceIn(150L, 2000L)

    fun plan(
        viewport: Viewport,
        direction: ScrollDirection,
        config: SmartScrollConfig = SmartScrollConfig(),
        attempt: Int = 1,
        avoid: SmartRect? = null,
    ): GesturePlan? {
        val safe = safeArea(viewport, config) ?: return null
        val travel = travelPx(safe.height, config)
        if (travel <= 0) return null
        val maxInset = ((safe.height - travel) / 2).coerceAtLeast(0)
        val edgeInset = min(config.gestureEdgeInsetPx.coerceAtLeast(0), maxInset)
        val startY = when (direction) {
            ScrollDirection.FORWARD -> safe.bottom - edgeInset
            ScrollDirection.BACKWARD -> safe.top + edgeInset
        }
        val endY = when (direction) {
            ScrollDirection.FORWARD -> startY - travel
            ScrollDirection.BACKWARD -> startY + travel
        }
        val x = chooseX(safe, avoid, config)
        return GesturePlan(
            direction = direction,
            startX = x,
            startY = startY,
            endX = x,
            endY = endY,
            durationMs = gestureDurationMs(config),
            travelPx = travel,
            safeArea = safe,
            attempt = attempt,
        )
    }

    private fun chooseX(safe: SafeArea, avoid: SmartRect?, config: SmartScrollConfig): Int {
        val center = safe.centerX
        if (avoid == null) return center
        if (avoid.bottom <= safe.top || avoid.top >= safe.bottom) return center
        if (!avoid.containsX(center)) return center
        val leftWidth = avoid.left - safe.left
        val rightWidth = safe.right - avoid.right
        val minLane = maxOf(config.minGestureLanePx, safe.width / 4)
        return when {
            leftWidth >= minLane && leftWidth >= rightWidth -> safe.left + leftWidth / 2
            rightWidth >= minLane -> avoid.right + rightWidth / 2
            leftWidth >= minLane -> safe.left + leftWidth / 2
            else -> center
        }
    }
}

/**
 * Конечный автомат умной прокрутки. Не зависит от Android API: время, кадры и
 * результат диспатча жеста инжектируются извне, поэтому полностью тестируется на JVM.
 *
 * Сценарий: start() -> PerformGesture -> onGestureResult(true) -> AwaitFrame ->
 * onFrame()... -> Done(STABILIZED | EDGE_REACHED | REVERSED | TIMEOUT | FAILED | CANCELLED).
 */
class SmartScrollEngine(
    private val viewport: Viewport,
    private val config: SmartScrollConfig = SmartScrollConfig(),
    private val feedback: ScrollFeedback = ScrollFeedback.NONE,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    var phase: ScrollPhase = ScrollPhase.IDLE
        private set

    val isActive: Boolean
        get() = phase == ScrollPhase.GESTURE_PENDING || phase == ScrollPhase.SETTLING

    var lastResult: ScrollResult? = null
        private set

    /** Текущая базовая подпись содержимого (обновляется после успешной стабилизации). */
    var baselineSignature: String? = null
        private set

    private var direction: ScrollDirection = ScrollDirection.FORWARD
    private var avoid: SmartRect? = null
    private var attempt: Int = 0
    private var operationStartMs: Long = 0L
    private var gestureEndMs: Long = 0L
    private var settleDeadlineMs: Long = 0L
    private var framesSinceGesture: Int = 0
    private var stableFrames: Int = 0
    private var maxBaselineDiff: Int = 0
    private var lastObservedSignature: String? = null
    private var reverseObserved: Boolean = false
    private val seenSignatures = LinkedHashSet<String>()

    fun reset() {
        phase = ScrollPhase.IDLE
        lastResult = null
        baselineSignature = null
        direction = ScrollDirection.FORWARD
        avoid = null
        attempt = 0
        operationStartMs = 0L
        gestureEndMs = 0L
        settleDeadlineMs = 0L
        resetSettleState()
        seenSignatures.clear()
    }

    fun start(
        direction: ScrollDirection,
        baselineSignature: String? = null,
        avoid: SmartRect? = null,
        nowMs: Long = clockMs(),
    ): ScrollCommand {
        if (isActive) return ScrollCommand.Idle
        this.direction = direction
        this.avoid = avoid
        this.baselineSignature = baselineSignature
        baselineSignature?.let { seenSignatures.add(it) }
        this.attempt = 1
        this.operationStartMs = nowMs
        this.lastResult = null
        this.reverseObserved = false
        val plan = SmartScrollPlanner.plan(viewport, direction, config, attempt, avoid)
        if (plan == null) {
            return finish(ScrollOutcome.UNAVAILABLE, 0, nowMs)
        }
        phase = ScrollPhase.GESTURE_PENDING
        feedback.onStart(plan)
        return ScrollCommand.PerformGesture(plan)
    }

    fun onGestureResult(success: Boolean, nowMs: Long = clockMs()): ScrollCommand {
        if (phase != ScrollPhase.GESTURE_PENDING) return currentCommand()
        if (!success) return finish(ScrollOutcome.FAILED, 0, nowMs)
        gestureEndMs = nowMs
        settleDeadlineMs = nowMs + config.settleTimeoutMs.coerceAtLeast(1L)
        resetSettleState()
        phase = ScrollPhase.SETTLING
        return awaitFrame(nowMs)
    }

    fun onFrame(frame: ScrollFrame, nowMs: Long = frame.timestampMs): ScrollCommand {
        if (phase != ScrollPhase.SETTLING) return currentCommand()
        val earliest = gestureEndMs + config.frameMinDelayMs.coerceAtLeast(0L)
        val stale = frame.timestampMs <= gestureEndMs || frame.timestampMs < earliest
        if (stale) {
            if (nowMs >= settleDeadlineMs) {
                return finish(timeoutOutcome(), maxBaselineDiff, nowMs)
            }
            return awaitFrame(nowMs)
        }
        if (frame.timestampMs > settleDeadlineMs || nowMs > settleDeadlineMs) {
            return finish(timeoutOutcome(), maxBaselineDiff, nowMs)
        }

        framesSinceGesture++
        val baselineDiff = frame.baselineDiffPercent.coerceIn(0, 100)
        val consecutiveDiff = frame.consecutiveDiffPercent.coerceIn(0, 100)
        if (baselineDiff > maxBaselineDiff) maxBaselineDiff = baselineDiff
        val observed = frame.observedDirection
        if (observed != null && observed != direction && baselineDiff >= config.minProgressPercent) {
            reverseObserved = true
        }

        val consecutiveStable = consecutiveDiff <= config.stableFrameThresholdPercent.coerceAtLeast(0)
        val signatureChanged = frame.signature != null &&
            lastObservedSignature != null &&
            frame.signature != lastObservedSignature
        if (consecutiveStable && !signatureChanged) stableFrames++ else stableFrames = 0
        if (frame.signature != null) lastObservedSignature = frame.signature

        val settled = stableFrames >= config.requiredStableFrames.coerceAtLeast(1) ||
            framesSinceGesture >= config.maxSettleFrames.coerceAtLeast(1)
        val elapsed = (frame.timestampMs - operationStartMs).coerceAtLeast(0L)
        if (!settled) {
            feedback.onProgress(
                ScrollProgress(
                    direction = direction,
                    attempt = attempt,
                    framesObserved = framesSinceGesture,
                    changedPercent = maxBaselineDiff,
                    stableFrames = stableFrames,
                    elapsedMs = elapsed,
                    retrying = false,
                    finalizing = false,
                ),
            )
            return awaitFrame(frame.timestampMs)
        }
        return settle(elapsed, frame.timestampMs)
    }

    fun onTick(nowMs: Long = clockMs()): ScrollCommand {
        return when (phase) {
            ScrollPhase.SETTLING -> {
                if (nowMs >= settleDeadlineMs) {
                    finish(timeoutOutcome(), maxBaselineDiff, nowMs)
                } else {
                    awaitFrame(nowMs)
                }
            }
            else -> ScrollCommand.Idle
        }
    }

    fun cancel(nowMs: Long = clockMs()): ScrollCommand {
        if (!isActive) return currentCommand()
        return finish(ScrollOutcome.CANCELLED, maxBaselineDiff, nowMs)
    }

    private fun settle(elapsedMs: Long, nowMs: Long): ScrollCommand {
        val progress = maxBaselineDiff
        val signature = lastObservedSignature
        val signatureMoved = signature != null &&
            baselineSignature != null &&
            signature != baselineSignature
        val hasProgress = progress >= config.minProgressPercent || signatureMoved

        if (!hasProgress) {
            if (attempt < config.maxAttemptsPerGesture.coerceAtLeast(1)) {
                attempt++
                resetSettleState()
                val plan = SmartScrollPlanner.plan(viewport, direction, config, attempt, avoid)
                if (plan != null) {
                    phase = ScrollPhase.GESTURE_PENDING
                    feedback.onProgress(
                        ScrollProgress(
                            direction = direction,
                            attempt = attempt,
                            framesObserved = 0,
                            changedPercent = progress,
                            stableFrames = 0,
                            elapsedMs = elapsedMs,
                            retrying = true,
                            finalizing = false,
                        ),
                    )
                    return ScrollCommand.PerformGesture(plan)
                }
            }
            return finish(ScrollOutcome.EDGE_REACHED, progress, nowMs)
        }

        val reversedBySignature = direction == ScrollDirection.FORWARD &&
            signature != null &&
            signature != baselineSignature &&
            signature in seenSignatures
        if (reverseObserved || reversedBySignature) {
            return finish(ScrollOutcome.REVERSED, progress, nowMs)
        }

        if (signature != null) {
            baselineSignature?.let { seenSignatures.add(it) }
            baselineSignature = signature
            seenSignatures.add(signature)
        }
        feedback.onProgress(
            ScrollProgress(
                direction = direction,
                attempt = attempt,
                framesObserved = framesSinceGesture,
                changedPercent = progress,
                stableFrames = stableFrames,
                elapsedMs = elapsedMs,
                retrying = false,
                finalizing = true,
            ),
        )
        return finish(ScrollOutcome.STABILIZED, progress, nowMs)
    }

    private fun timeoutOutcome(): ScrollOutcome =
        if (reverseObserved) ScrollOutcome.REVERSED else ScrollOutcome.TIMEOUT

    private fun awaitFrame(nowMs: Long): ScrollCommand.AwaitFrame {
        val earliest = gestureEndMs + config.frameMinDelayMs.coerceAtLeast(0L)
        val next = if (nowMs < earliest) {
            earliest
        } else {
            nowMs + config.settlePollIntervalMs.coerceAtLeast(1L)
        }
        return ScrollCommand.AwaitFrame(
            deadlineMs = settleDeadlineMs,
            nextCheckMs = min(next, settleDeadlineMs),
        )
    }

    private fun resetSettleState() {
        framesSinceGesture = 0
        stableFrames = 0
        maxBaselineDiff = 0
        lastObservedSignature = null
        reverseObserved = false
    }

    private fun finish(outcome: ScrollOutcome, changedPercent: Int, nowMs: Long): ScrollCommand {
        val result = ScrollResult(
            outcome = outcome,
            direction = direction,
            attempts = attempt,
            changedPercent = changedPercent,
            elapsedMs = (nowMs - operationStartMs).coerceAtLeast(0L),
        )
        lastResult = result
        phase = ScrollPhase.DONE
        feedback.onEnd(result)
        return ScrollCommand.Done(result)
    }

    private fun currentCommand(): ScrollCommand {
        val result = lastResult
        return if (phase == ScrollPhase.DONE && result != null) {
            ScrollCommand.Done(result)
        } else {
            ScrollCommand.Idle
        }
    }
}
