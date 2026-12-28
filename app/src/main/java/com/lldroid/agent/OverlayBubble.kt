package com.lldroid.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.hypot
import kotlin.math.min

/**
 * Плавающий индикатор LLDroid.
 *
 * Круглый, перетаскивается за любое место, прилипает к краю после отпускания.
 * Пока агент работает — по краю бежит дуга. Крестик закрывает индикатор,
 * квадрат в углу останавливает агента, тап по центру открывает чат.
 */
class OverlayBubble(
    context: Context,
    private val listener: Listener,
) : View(context) {
    interface Listener {
        fun onOpen()
        fun onStop()
        fun onDismiss()
        fun onDragBy(dx: Float, dy: Float)
        fun onDragEnd()
    }

    var running: Boolean = false
        set(value) {
            field = value
            if (value) startArc() else stopArc()
            invalidate()
        }

    var completed: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val logo = BitmapFactory.decodeResource(resources, R.drawable.logo)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6111418.toInt()
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = 0xFF5B8CFF.toInt()
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        color = 0xFF7EA6FF.toInt()
    }
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1D7A4C.toInt()
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC1B2230.toInt()
    }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.7f)
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }
    private val logoRect = RectF()
    private val clipPath = Path()
    private val arcRect = RectF()

    private var arcAngle = 0f
    private var pressed = false
    private var dragging = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val arcAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            arcAngle = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (running) startArc()
    }

    override fun onDetachedFromWindow() {
        stopArc()
        logo?.recycle()
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun startArc() {
        if (!arcAnimator.isStarted) arcAnimator.start()
    }

    private fun stopArc() {
        if (arcAnimator.isStarted) arcAnimator.cancel()
        arcAngle = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - dp(4f)
        if (pressed) {
            canvas.save()
            canvas.scale(0.96f, 0.96f, cx, cy)
        }

        canvas.drawCircle(cx, cy, radius, backgroundPaint)
        canvas.drawCircle(cx, cy, radius, borderPaint)

        if (logo != null) {
            val side = radius * 1.12f
            logoRect.set(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
            clipPath.reset()
            clipPath.addCircle(cx, cy, radius - dp(3f), Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(logo, null, logoRect, logoPaint)
            canvas.restore()
        }

        if (running) {
            arcRect.set(
                cx - radius + dp(3f),
                cy - radius + dp(3f),
                cx + radius - dp(3f),
                cy + radius - dp(3f),
            )
            canvas.drawArc(arcRect, arcAngle - 90f, 270f, false, arcPaint)
        } else if (completed) {
            canvas.drawCircle(cx + radius * 0.66f, cy + radius * 0.66f, dp(4.5f), badgePaint)
        }

        // Крестик закрытия.
        val closeX = width - dp(13f)
        val closeY = dp(13f)
        canvas.drawCircle(closeX, closeY, dp(8f), buttonPaint)
        canvas.drawLine(
            closeX - dp(2.8f), closeY - dp(2.8f),
            closeX + dp(2.8f), closeY + dp(2.8f), symbolPaint,
        )
        canvas.drawLine(
            closeX - dp(2.8f), closeY + dp(2.8f),
            closeX + dp(2.8f), closeY - dp(2.8f), symbolPaint,
        )

        if (running) {
            val stopX = dp(13f)
            val stopY = height - dp(13f)
            canvas.drawCircle(stopX, stopY, dp(8f), buttonPaint)
            canvas.drawRect(
                stopX - dp(3f), stopY - dp(3f),
                stopX + dp(3f), stopY + dp(3f), symbolPaint,
            )
        }

        if (pressed) canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                pressed = true
                dragging = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastRawX
                val dy = event.rawY - lastRawY
                if (!dragging &&
                    hypot(event.rawX - downRawX, event.rawY - downRawY) > touchSlop
                ) {
                    dragging = true
                }
                if (dragging) {
                    listener.onDragBy(dx, dy)
                }
                lastRawX = event.rawX
                lastRawY = event.rawY
                return true
            }

            MotionEvent.ACTION_UP -> {
                pressed = false
                invalidate()
                if (dragging) {
                    dragging = false
                    listener.onDragEnd()
                } else {
                    performClick()
                    when {
                        inClose(event.x, event.y) -> listener.onDismiss()
                        running && inStop(event.x, event.y) -> listener.onStop()
                        else -> listener.onOpen()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                if (dragging) {
                    dragging = false
                    listener.onDragEnd()
                }
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun inClose(x: Float, y: Float): Boolean {
        val cx = width - dp(13f)
        val cy = dp(13f)
        return hypot(x - cx, y - cy) <= dp(14f)
    }

    private fun inStop(x: Float, y: Float): Boolean {
        val cx = dp(13f)
        val cy = height - dp(13f)
        return hypot(x - cx, y - cy) <= dp(14f)
    }
}
