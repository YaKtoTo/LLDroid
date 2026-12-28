package com.lldroid.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * View-слой, который рисует экранные аннотации поверх чужих приложений.
 *
 * Окно создаётся с TYPE_ACCESSIBILITY_OVERLAY и флагами
 * FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE: касания проходят насквозь
 * (touch-through), фокус и IME не перехватываются.
 *
 * Рисование сознательно на обычном View/Canvas (без Compose), чтобы не
 * зависеть от lifecycle/CompositionLocal и без проблем обновляться из
 * main-thread колбэков overlay-контроллера.
 */
class AnnotationOverlayView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val screenWidth = resources.displayMetrics.widthPixels
    private val screenHeight = resources.displayMetrics.heightPixels

    private var annotations: List<ScreenAnnotation> = emptyList()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = HALO_COLOR
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TEXT_COLOR
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val rect = RectF()

    /** Вызывать только из main thread. */
    fun setAnnotations(items: List<ScreenAnnotation>) {
        annotations = items.toList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (annotations.isEmpty()) return
        for (annotation in annotations) {
            when (annotation.kind) {
                AnnotationKind.CIRCLE -> drawCircleAnnotation(canvas, annotation)
                AnnotationKind.HIGHLIGHT -> drawHighlightAnnotation(canvas, annotation)
                AnnotationKind.TEXT -> drawTextAnnotation(canvas, annotation)
            }
        }
    }

    private fun drawCircleAnnotation(canvas: Canvas, annotation: ScreenAnnotation) {
        val color = annotation.color ?: AnnotationParams.defaultColor(AnnotationKind.CIRCLE)
        rect.set(
            annotation.rect.left, annotation.rect.top,
            annotation.rect.right, annotation.rect.bottom,
        )
        // Матовая полупрозрачная заливка + тёмный контур + цветной штрих:
        // читается и на светлом, и на пёстром фоне.
        fillPaint.color = withAlpha(color, 0x38)
        canvas.drawOval(rect, fillPaint)
        haloPaint.strokeWidth = 6f * density
        canvas.drawOval(rect, haloPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = 3f * density
        canvas.drawOval(rect, strokePaint)
        val cx = annotation.rect.centerX
        val cy = annotation.rect.centerY
        fillPaint.color = HALO_COLOR
        canvas.drawCircle(cx, cy, 5f * density, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(cx, cy, 3f * density, fillPaint)
    }

    private fun drawHighlightAnnotation(canvas: Canvas, annotation: ScreenAnnotation) {
        val color = annotation.color ?: AnnotationParams.defaultColor(AnnotationKind.HIGHLIGHT)
        rect.set(
            annotation.rect.left, annotation.rect.top,
            annotation.rect.right, annotation.rect.bottom,
        )
        val radius = 10f * density
        fillPaint.color = withAlpha(color, 0x4D)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        haloPaint.strokeWidth = 6f * density
        canvas.drawRoundRect(rect, radius, radius, haloPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = 3f * density
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun drawTextAnnotation(canvas: Canvas, annotation: ScreenAnnotation) {
        val label = annotation.label
        if (label.isEmpty()) return
        val color = annotation.color ?: AnnotationParams.defaultColor(AnnotationKind.TEXT)
        textPaint.textSize = 15f * scaledDensity
        val padH = 10f * density
        val padV = 6f * density
        val metrics = textPaint.fontMetrics
        val pillWidth = textPaint.measureText(label) + padH * 2f
        val pillHeight = (metrics.descent - metrics.ascent) + padV * 2f
        val margin = 8f * density
        val viewWidth = (if (width > 0) width else screenWidth).toFloat()
        val viewHeight = (if (height > 0) height else screenHeight).toFloat()
        val anchorX = annotation.rect.centerX
        val anchorY = annotation.rect.centerY
        val left = (anchorX - pillWidth / 2f)
            .coerceIn(margin, max(margin, viewWidth - pillWidth - margin))
        val top = (anchorY - pillHeight / 2f)
            .coerceIn(margin, max(margin, viewHeight - pillHeight - margin))
        rect.set(left, top, left + pillWidth, top + pillHeight)
        val radius = 8f * density
        fillPaint.color = TEXT_BG_COLOR
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = 2f * density
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
        val baseline = top + padV - metrics.ascent
        canvas.drawText(label, left + padH, baseline, textPaint)
        // Точка привязки, чтобы было видно, к какому месту относится подпись.
        fillPaint.color = HALO_COLOR
        canvas.drawCircle(anchorX, anchorY, 4.5f * density, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(anchorX, anchorY, 2.5f * density, fillPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    companion object {
        val HALO_COLOR: Int = 0xD9000000.toInt()
        val TEXT_BG_COLOR: Int = 0xF2121212.toInt()
        val TEXT_COLOR: Int = 0xFFFFFFFF.toInt()
    }
}

/**
 * Контроллер оверлея аннотаций.
 *
 * Создаётся из AccessibilityService (контекст сервиса обязателен для
 * TYPE_ACCESSIBILITY_OVERLAY). Все обращения к WindowManager и View
 * выполняются в main thread: методы можно звать из worker-потока агента,
 * они синхронно переключаются на main looper через [onMain].
 *
 * Жизненный цикл:
 *  - первая аннотация добавляет полноэкранное прозрачное окно;
 *  - `clear`/`destroy`/истечение TTL последней аннотации снимают окно;
 *  - истёкшие аннотации удаляются по таймеру (Handler.postDelayed на ближайший TTL);
 *  - при превышении [AnnotationParams.MAX_VISIBLE] вытесняются самые старые.
 */
class ScreenAnnotationOverlay(
    private val context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    sealed interface ApplyResult {
        data class Applied(val added: Int, val visible: Int) : ApplyResult
        data class Cleared(val removed: Int) : ApplyResult
        data class Error(val reason: String) : ApplyResult
    }

    private var view: AnnotationOverlayView? = null
    private var windowManager: WindowManager? = null
    private var annotations: MutableList<ScreenAnnotation> = mutableListOf()
    @Volatile
    private var destroyed: Boolean = false

    private val expiryRunnable = Runnable { pruneExpiredOnMain() }

    /**
     * Применяет params инструмента `annotate` (`circle`/`highlight`/`text`/`clear`
     * или `items`). Возвращает результат применения; ошибки парсинга не бросаются,
     * а возвращаются как [ApplyResult.Error] с причиной для ToolProtocol/LLM.
     */
    fun apply(params: JSONObject): ApplyResult {
        return try {
            onMain {
                if (destroyed) {
                    return@onMain ApplyResult.Error("annotation overlay is destroyed")
                }
                val dm = context.resources.displayMetrics
                val now = SystemClock.elapsedRealtime()
                val startId = AnnotationParams.nextId(annotations)
                when (
                    val parsed = AnnotationParams.parse(
                        params = params,
                        screenWidth = dm.widthPixels,
                        screenHeight = dm.heightPixels,
                        nowMs = now,
                        startId = startId,
                    )
                ) {
                    is AnnotationParams.ParseResult.Invalid ->
                        ApplyResult.Error(parsed.reason)

                    is AnnotationParams.ParseResult.Plan -> {
                        if (parsed.action == AnnotationAction.CLEAR) {
                            val removed = annotations.size
                            clearOnMain()
                            ApplyResult.Cleared(removed)
                        } else {
                            val merged = AnnotationParams.mergeVisible(
                                existing = annotations,
                                incoming = parsed.annotations,
                                nowMs = now,
                            )
                            val mergedIds = merged.mapTo(HashSet()) { it.id }
                            val added = parsed.annotations.count { it.id in mergedIds }
                            annotations = merged.toMutableList()
                            if (!renderOnMain(now)) {
                                ApplyResult.Error("annotation overlay is unavailable")
                            } else {
                                ApplyResult.Applied(added = added, visible = annotations.size)
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "annotate failed: ${t.message}")
            ApplyResult.Error(t.message ?: "annotate failed")
        }
    }

    /** Удаляет все аннотации и снимает окно. Возвращает число удалённых. */
    fun clear(): Int = onMain {
        val removed = annotations.size
        clearOnMain()
        removed
    }

    /** Текущие неистёкшие аннотации (копия). */
    fun current(): List<ScreenAnnotation> = onMain {
        AnnotationParams.pruneExpired(annotations, SystemClock.elapsedRealtime())
    }

    fun visibleCount(): Int = current().size

    val isShowing: Boolean get() = onMain { view != null }

    /** Снять окно и отменить таймеры. Вызывать один раз в onDestroy сервиса. */
    fun destroy() {
        try {
            onMain {
                if (destroyed) return@onMain
                destroyed = true
                clearOnMain()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "annotation overlay destroy failed: ${t.message}")
        }
    }

    private fun clearOnMain() {
        handler.removeCallbacks(expiryRunnable)
        annotations.clear()
        removeViewOnMain()
    }

    private fun renderOnMain(now: Long): Boolean {
        annotations = AnnotationParams.pruneExpired(annotations, now).toMutableList()
        if (annotations.isEmpty()) {
            removeViewOnMain()
            return true
        }
        if (view == null && !addViewOnMain()) return false
        view?.setAnnotations(annotations)
        scheduleExpiryOnMain(now)
        return true
    }

    private fun addViewOnMain(): Boolean {
        if (view != null) return true
        val wm = context.getSystemService(WindowManager::class.java) ?: return false
        val overlayView = AnnotationOverlayView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            setTitle("LLDroid annotations")
        }
        return try {
            wm.addView(overlayView, params)
            view = overlayView
            windowManager = wm
            true
        } catch (e: Exception) {
            Log.w(TAG, "annotation overlay add failed: ${e.message}")
            false
        }
    }

    private fun removeViewOnMain() {
        handler.removeCallbacks(expiryRunnable)
        val currentView = view
        val wm = windowManager
        view = null
        windowManager = null
        if (currentView != null && wm != null) {
            try {
                wm.removeViewImmediate(currentView)
            } catch (e: Exception) {
                Log.w(TAG, "annotation overlay remove failed: ${e.message}")
            }
        }
    }

    private fun scheduleExpiryOnMain(now: Long) {
        handler.removeCallbacks(expiryRunnable)
        val next = annotations.minOfOrNull { it.remainingMs(now) } ?: return
        if (next == Long.MAX_VALUE) return
        handler.postDelayed(expiryRunnable, (next + 16L).coerceAtLeast(16L))
    }

    private fun pruneExpiredOnMain() {
        if (destroyed) return
        val now = SystemClock.elapsedRealtime()
        annotations = AnnotationParams.pruneExpired(annotations, now).toMutableList()
        if (annotations.isEmpty()) {
            removeViewOnMain()
        } else {
            view?.setAnnotations(annotations)
            scheduleExpiryOnMain(now)
        }
    }

    /**
     * Синхронный переход в main thread. Если уже в main — выполняется сразу.
     * Таймаут защищает worker агента от зависания при мёртвом looper.
     */
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val holder = arrayOfNulls<Any?>(1)
        val failure = arrayOfNulls<Throwable>(1)
        val latch = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val runnable = Runnable {
            if (cancelled.get()) return@Runnable
            try {
                holder[0] = block()
            } catch (t: Throwable) {
                failure[0] = t
            } finally {
                latch.countDown()
            }
        }
        val posted = handler.post(runnable)
        if (!posted) throw IllegalStateException("main looper is not accepting tasks")
        if (!latch.await(3, TimeUnit.SECONDS)) {
            cancelled.set(true)
            handler.removeCallbacks(runnable)
            throw IllegalStateException("main thread did not respond in time")
        }
        failure[0]?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return holder[0] as T
    }

    companion object {
        private const val TAG = "LLDroid"
    }
}
