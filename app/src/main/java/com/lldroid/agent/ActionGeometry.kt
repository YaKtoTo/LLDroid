package com.lldroid.agent

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Формальная геометрия координат LLDroid 1.0.
 *
 * Пространства:
 *  - **Wire** — координаты изображения, которое видит модель (vision-скриншот
 *    после масштабирования [VisionImageScale]). Источник для see/region/ocr.
 *  - **View** — локальные координаты контента приложения внутри viewport
 *    (viewport за вычетом системных вставок [insets]). Начало (0,0) — левый
 *    верхний угол [contentBounds].
 *  - **Pixel** — экранные пиксели дисплея в текущей ориентации (то, что
 *    принимает AccessibilityService.dispatchGesture и отдают bounds UI-дерева).
 *
 * Пайплайн: Wire → (rotation + масштаб в captureBounds) → Pixel → (−offset
 * contentBounds) → View, и обратно. Поддерживаются поворот 0/90/180/270,
 * плотность экрана, ненулевое начало displayBounds (мультидисплей/внешний
 * экран), вложенный viewport (split-screen/складные устройства), системные
 * вставки и crops через настраиваемый captureBounds.
 *
 * Все точки — непрерывные координаты с началом в левом верхнем углу
 * (0..width, 0..height); прямоугольники — полуоткрытые [left, right) x
 * [top, bottom). Перевод в целочисленные пиксели выполняют методы snap*:
 * точка округляется half-up и зажимается в [left, right-1]/[top, bottom-1],
 * прямоугольник — наружу или к ближайшему с обязательным клиппингом в bounds.
 */
data class GeoPoint(val x: Int, val y: Int) {
    fun distanceTo(other: GeoPoint): Double =
        hypot((x - other.x).toDouble(), (y - other.y).toDouble())
}

data class GeoPointF(val x: Double, val y: Double) {
    init {
        require(x.isFinite() && y.isFinite()) { "point must be finite: ($x, $y)" }
    }

    fun distanceTo(other: GeoPointF): Double = hypot(x - other.x, y - other.y)
}

data class GeoSize(val width: Int, val height: Int) {
    val longSide: Int get() = max(width, height)
    val shortSide: Int get() = min(width, height)
}

/** Полуоткрытый прямоугольник [left, right) x [top, bottom). */
data class GeoRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(right >= left && bottom >= top) {
            "rect edges must be ordered: [$left,$top,$right,$bottom]"
        }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = right <= left || bottom <= top
    val centerX: Double get() = (left + right) / 2.0
    val centerY: Double get() = (top + bottom) / 2.0

    fun contains(point: GeoPoint): Boolean =
        point.x >= left && point.x < right && point.y >= top && point.y < bottom

    fun containsRect(other: GeoRect): Boolean =
        !other.isEmpty &&
            other.left >= left &&
            other.top >= top &&
            other.right <= right &&
            other.bottom <= bottom

    fun intersect(other: GeoRect): GeoRect {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (r <= l || b <= t) GeoRect(l, t, l, t) else GeoRect(l, t, r, b)
    }

    fun inset(insets: GeoInsets): GeoRect {
        val l = left + insets.left
        val t = top + insets.top
        val r = right - insets.right
        val b = bottom - insets.bottom
        return if (r <= l || b <= t) GeoRect(left, top, left, top) else GeoRect(l, t, r, b)
    }

    fun offset(dx: Int, dy: Int): GeoRect =
        GeoRect(left + dx, top + dy, right + dx, bottom + dy)

    fun toRectF(): GeoRectF =
        GeoRectF(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
}

data class GeoRectF(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    init {
        require(
            left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite(),
        ) { "rect must be finite: [$left,$top,$right,$bottom]" }
        require(right >= left && bottom >= top) {
            "rect edges must be ordered: [$left,$top,$right,$bottom]"
        }
    }

    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val isEmpty: Boolean get() = right <= left || bottom <= top

    fun intersect(other: GeoRectF): GeoRectF {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (r <= l || b <= t) {
            GeoRectF(l, t, l, t)
        } else {
            GeoRectF(l, t, r, b)
        }
    }

    fun offset(dx: Double, dy: Double): GeoRectF =
        GeoRectF(left + dx, top + dy, right + dx, bottom + dy)

    fun snap(bounds: GeoRect, mode: SnapMode = SnapMode.OUTWARD): GeoRect =
        ActionGeometry.snapRect(this, bounds, mode)
}

/** Системные вставки в пикселях экрана относительно краёв viewport. */
data class GeoInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    init {
        require(left >= 0 && top >= 0 && right >= 0 && bottom >= 0) {
            "insets must be non-negative: [$left,$top,$right,$bottom]"
        }
    }

    val horizontal: Int get() = left + right
    val vertical: Int get() = top + bottom
    val isZero: Boolean get() = left == 0 && top == 0 && right == 0 && bottom == 0

    companion object {
        val Zero = GeoInsets()

        /** Переводит dp-вставки в пиксели с округлением half-up. */
        fun fromDp(
            leftDp: Float = 0f,
            topDp: Float = 0f,
            rightDp: Float = 0f,
            bottomDp: Float = 0f,
            density: Float,
        ): GeoInsets {
            require(density.isFinite() && density > 0f) {
                "density must be finite and > 0: $density"
            }
            fun px(dp: Float): Int {
                require(dp.isFinite() && dp >= 0f) { "inset dp must be finite and >= 0: $dp" }
                return max(0, floor(dp.toDouble() * density + 0.5).toInt())
            }
            return GeoInsets(px(leftDp), px(topDp), px(rightDp), px(bottomDp))
        }
    }
}

enum class SnapMode { OUTWARD, NEAREST }

/**
 * Поворот по часовой стрелке. [Rotation] применяется к изображению/системе
 * координат Wire, чтобы совместить её с текущей ориентацией экрана.
 */
enum class Rotation(val degrees: Int) {
    R0(0),
    R90(90),
    R180(180),
    R270(270);

    val inverse: Rotation
        get() = when (this) {
            R0 -> R0
            R90 -> R270
            R180 -> R180
            R270 -> R90
        }

    fun rotateSize(size: GeoSize): GeoSize =
        if (this == R90 || this == R270) GeoSize(size.height, size.width) else size

    /** Непрерывная точка (x,y) из холста sourceSize поворачивается на this. */
    fun rotatePoint(point: GeoPointF, sourceSize: GeoSize): GeoPointF {
        val w = sourceSize.width.toDouble()
        val h = sourceSize.height.toDouble()
        return when (this) {
            R0 -> point
            R90 -> GeoPointF(h - point.y, point.x)
            R180 -> GeoPointF(w - point.x, h - point.y)
            R270 -> GeoPointF(point.y, w - point.x)
        }
    }

    /** Обратное преобразование: rotatedPoint лежит в холсте rotatedSize. */
    fun unrotatePoint(rotatedPoint: GeoPointF, rotatedSize: GeoSize): GeoPointF =
        inverse.rotatePoint(rotatedPoint, rotatedSize)

    /** Поворот прямоугольника с сохранением полуоткрытых границ. */
    fun rotateRect(rect: GeoRect, sourceSize: GeoSize): GeoRect {
        val w = sourceSize.width
        val h = sourceSize.height
        return when (this) {
            R0 -> rect
            R90 -> GeoRect(h - rect.bottom, rect.left, h - rect.top, rect.right)
            R180 -> GeoRect(
                w - rect.right,
                h - rect.bottom,
                w - rect.left,
                h - rect.top,
            )
            R270 -> GeoRect(rect.top, w - rect.right, rect.bottom, w - rect.left)
        }
    }

    fun rotateRectF(rect: GeoRectF, sourceSize: GeoSize): GeoRectF {
        val w = sourceSize.width.toDouble()
        val h = sourceSize.height.toDouble()
        return when (this) {
            R0 -> rect
            R90 -> GeoRectF(h - rect.bottom, rect.left, h - rect.top, rect.right)
            R180 -> GeoRectF(
                w - rect.right,
                h - rect.bottom,
                w - rect.left,
                h - rect.top,
            )
            R270 -> GeoRectF(rect.top, w - rect.right, rect.bottom, w - rect.left)
        }
    }

    /** Точный поворот индекса пикселя [0..w-1]x[0..h-1]. */
    fun rotatePixelPoint(point: GeoPoint, sourceSize: GeoSize): GeoPoint {
        val w = sourceSize.width
        val h = sourceSize.height
        return when (this) {
            R0 -> point
            R90 -> GeoPoint(h - 1 - point.y, point.x)
            R180 -> GeoPoint(w - 1 - point.x, h - 1 - point.y)
            R270 -> GeoPoint(point.y, w - 1 - point.x)
        }
    }

    companion object {
        fun fromDegrees(degrees: Int): Rotation {
            val normalized = ((degrees % 360) + 360) % 360
            return when (normalized) {
                0 -> R0
                90 -> R90
                180 -> R180
                270 -> R270
                else -> throw IllegalArgumentException("rotation must be 0/90/180/270: $degrees")
            }
        }

        /** Android Surface.ROTATION_0/90/180/270 = 0/1/2/3 четверти. */
        fun fromQuarterTurns(turns: Int): Rotation = when (turns) {
            0 -> R0
            1 -> R90
            2 -> R180
            3 -> R270
            else -> throw IllegalArgumentException("quarter turns must be 0..3: $turns")
        }
    }
}

/**
 * Масштаб vision-скриншотов: длинная сторона не больше [MAX_LONG_SIDE] (1056),
 * обе стороны кратны [ALIGNMENT] (16). Без апскейла, кроме крошечных кадров
 * меньше 16 px (они поднимаются до 16, чтобы сохранить требование кратности).
 */
object VisionImageScale {
    const val MAX_LONG_SIDE = 1056
    const val ALIGNMENT = 16

    fun fit(
        source: GeoSize,
        maxLongSide: Int = MAX_LONG_SIDE,
        alignment: Int = ALIGNMENT,
    ): GeoSize {
        require(source.width > 0 && source.height > 0) {
            "source size must be positive: $source"
        }
        require(maxLongSide > 0 && alignment > 0) {
            "maxLongSide and alignment must be positive: $maxLongSide/$alignment"
        }
        val maxAligned = (maxLongSide / alignment) * alignment
        require(maxAligned >= alignment) {
            "maxLongSide=$maxLongSide is smaller than alignment=$alignment"
        }
        val widthIsLong = source.width >= source.height
        val srcLong = if (widthIsLong) source.width else source.height
        val srcShort = if (widthIsLong) source.height else source.width
        val outLong = if (srcLong >= maxAligned) {
            maxAligned
        } else {
            max(alignment, (srcLong / alignment) * alignment)
        }
        val exactShort = outLong.toDouble() * srcShort.toDouble() / srcLong.toDouble()
        val units = floor(exactShort / alignment + 0.5).toInt()
        val roundedShort = max(1, units) * alignment
        val outShort = roundedShort.coerceIn(alignment, outLong)
        return if (widthIsLong) {
            GeoSize(outLong, outShort)
        } else {
            GeoSize(outShort, outLong)
        }
    }

    fun isValid(
        size: GeoSize,
        maxLongSide: Int = MAX_LONG_SIDE,
        alignment: Int = ALIGNMENT,
    ): Boolean {
        if (size.width <= 0 || size.height <= 0) return false
        if (alignment <= 0 || maxLongSide <= 0) return false
        return size.longSide <= maxLongSide &&
            size.width % alignment == 0 &&
            size.height % alignment == 0
    }
}

data class ConsistencyReport(
    val ok: Boolean,
    val maxWireRoundTripPx: Double,
    val maxViewRoundTripPx: Double,
    val maxTapSeeErrorPx: Double,
    val aspectDistortion: Double,
    val issues: List<String>,
)

class ActionGeometry(
    val displayBounds: GeoRect,
    val captureSize: GeoSize,
    val viewportBounds: GeoRect = displayBounds,
    val insets: GeoInsets = GeoInsets.Zero,
    val rotation: Rotation = Rotation.R0,
    val density: Float = 1f,
    val captureBounds: GeoRect = displayBounds,
    val wireSize: GeoSize = VisionImageScale.fit(captureSize),
    val displayId: Int = 0,
) {
    init {
        require(density.isFinite() && density > 0f) {
            "density must be finite and > 0: $density"
        }
        require(!displayBounds.isEmpty) {
            "displayBounds must be non-empty: $displayBounds"
        }
        require(!viewportBounds.isEmpty) {
            "viewportBounds must be non-empty: $viewportBounds"
        }
        require(displayBounds.containsRect(viewportBounds)) {
            "viewportBounds $viewportBounds must be inside displayBounds $displayBounds"
        }
        require(!captureBounds.isEmpty) {
            "captureBounds must be non-empty: $captureBounds"
        }
        require(displayBounds.containsRect(captureBounds)) {
            "captureBounds $captureBounds must be inside displayBounds $displayBounds"
        }
        require(captureSize.width > 0 && captureSize.height > 0) {
            "captureSize must be positive: $captureSize"
        }
        require(wireSize.width > 0 && wireSize.height > 0) {
            "wireSize must be positive: $wireSize"
        }
        val content = viewportBounds.inset(insets)
        require(!content.isEmpty) {
            "insets $insets collapse viewport $viewportBounds"
        }
    }

    /** Контент приложения в экранных пикселях (viewport минус insets). */
    val contentBounds: GeoRect = viewportBounds.inset(insets)

    /** Локальные границы View: [0,0,contentWidth,contentHeight). */
    val localViewBounds: GeoRect = GeoRect(0, 0, contentBounds.width, contentBounds.height)

    /** Размер Wire после поворота в ориентацию экрана. */
    val orientedWireSize: GeoSize = rotation.rotateSize(wireSize)

    val wirePixelBounds: GeoRect = GeoRect(0, 0, wireSize.width, wireSize.height)
    val capturePixelBounds: GeoRect = GeoRect(0, 0, captureSize.width, captureSize.height)

    /** Масштаб Wire (после rotation) → экранные пиксели по осям. */
    val wireToDisplayScaleX: Double =
        captureBounds.width.toDouble() / orientedWireSize.width
    val wireToDisplayScaleY: Double =
        captureBounds.height.toDouble() / orientedWireSize.height

    /** Относительное искажение аспекта из-за округления Wire до кратного 16. */
    val aspectDistortion: Double
        get() {
            val lo = min(wireToDisplayScaleX, wireToDisplayScaleY)
            val hi = max(wireToDisplayScaleX, wireToDisplayScaleY)
            return if (hi <= 0.0) 0.0 else abs(hi - lo) / hi
        }

    // ---------------------------------------------------------------- Wire → Pixel/View

    fun wireToDisplayPoint(point: GeoPointF): GeoPointF {
        val rotated = rotation.rotatePoint(point, wireSize)
        return GeoPointF(
            captureBounds.left + rotated.x * wireToDisplayScaleX,
            captureBounds.top + rotated.y * wireToDisplayScaleY,
        )
    }

    fun displayToWirePoint(point: GeoPointF): GeoPointF {
        val rx = (point.x - captureBounds.left) / wireToDisplayScaleX
        val ry = (point.y - captureBounds.top) / wireToDisplayScaleY
        return rotation.unrotatePoint(GeoPointF(rx, ry), orientedWireSize)
    }

    fun wireToViewPoint(point: GeoPointF): GeoPointF {
        val display = wireToDisplayPoint(point)
        return GeoPointF(
            display.x - contentBounds.left,
            display.y - contentBounds.top,
        )
    }

    fun viewToWirePoint(point: GeoPointF): GeoPointF {
        val display = GeoPointF(
            contentBounds.left + point.x,
            contentBounds.top + point.y,
        )
        return displayToWirePoint(display)
    }

    // ---------------------------------------------------------------- View ↔ Pixel

    fun viewToDisplayPoint(point: GeoPointF): GeoPointF =
        GeoPointF(contentBounds.left + point.x, contentBounds.top + point.y)

    fun displayToViewPoint(point: GeoPointF): GeoPointF =
        GeoPointF(point.x - contentBounds.left, point.y - contentBounds.top)

    fun wireToPixelPoint(
        point: GeoPointF,
        clampTo: GeoRect = captureBounds,
    ): GeoPoint = snapPoint(wireToDisplayPoint(point), clampTo)

    fun viewToPixelPoint(
        point: GeoPointF,
        clampTo: GeoRect = contentBounds,
    ): GeoPoint = snapPoint(viewToDisplayPoint(point), clampTo)

    fun pixelToWirePoint(point: GeoPoint): GeoPointF =
        displayToWirePoint(GeoPointF(point.x.toDouble(), point.y.toDouble()))

    fun pixelToViewPoint(point: GeoPoint): GeoPointF =
        displayToViewPoint(GeoPointF(point.x.toDouble(), point.y.toDouble()))

    // ---------------------------------------------------------------- Rect: Wire → Pixel/View

    fun wireToDisplayRectF(rect: GeoRect): GeoRectF = wireToDisplayRectF(rect.toRectF())

    fun wireToDisplayRectF(rect: GeoRectF): GeoRectF {
        val rotated = rotation.rotateRectF(rect, wireSize)
        return GeoRectF(
            captureBounds.left + rotated.left * wireToDisplayScaleX,
            captureBounds.top + rotated.top * wireToDisplayScaleY,
            captureBounds.left + rotated.right * wireToDisplayScaleX,
            captureBounds.top + rotated.bottom * wireToDisplayScaleY,
        )
    }

    fun wireToDisplayRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(wireToDisplayRectF(rect), captureBounds, mode)

    fun wireToViewRectF(rect: GeoRect): GeoRectF {
        val d = wireToDisplayRectF(rect)
        return GeoRectF(
            d.left - contentBounds.left,
            d.top - contentBounds.top,
            d.right - contentBounds.left,
            d.bottom - contentBounds.top,
        )
    }

    fun wireToViewRectF(rect: GeoRectF): GeoRectF {
        val d = wireToDisplayRectF(rect)
        return GeoRectF(
            d.left - contentBounds.left,
            d.top - contentBounds.top,
            d.right - contentBounds.left,
            d.bottom - contentBounds.top,
        )
    }

    fun wireToViewRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(wireToViewRectF(rect), localViewBounds, mode)

    fun displayToWireRectF(rect: GeoRectF): GeoRectF {
        val scaled = GeoRectF(
            (rect.left - captureBounds.left) / wireToDisplayScaleX,
            (rect.top - captureBounds.top) / wireToDisplayScaleY,
            (rect.right - captureBounds.left) / wireToDisplayScaleX,
            (rect.bottom - captureBounds.top) / wireToDisplayScaleY,
        )
        return rotation.inverse.rotateRectF(scaled, orientedWireSize)
    }

    fun displayToWireRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(displayToWireRectF(rect.toRectF()), wirePixelBounds, mode)

    fun displayToViewRectF(rect: GeoRectF): GeoRectF =
        rect.offset(-contentBounds.left.toDouble(), -contentBounds.top.toDouble())

    fun viewToDisplayRectF(rect: GeoRectF): GeoRectF =
        rect.offset(contentBounds.left.toDouble(), contentBounds.top.toDouble())

    fun viewToDisplayRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
        clampTo: GeoRect = displayBounds,
    ): GeoRect = snapRect(viewToDisplayRectF(rect.toRectF()), clampTo, mode)

    fun displayToViewRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(displayToViewRectF(rect.toRectF()), localViewBounds, mode)

    // ---------------------------------------------------------------- Raw capture ↔ Wire/Display

    fun wirePointToCapturePoint(point: GeoPointF): GeoPointF = GeoPointF(
        point.x * captureSize.width / wireSize.width,
        point.y * captureSize.height / wireSize.height,
    )

    fun capturePointToWirePoint(point: GeoPointF): GeoPointF = GeoPointF(
        point.x * wireSize.width / captureSize.width,
        point.y * wireSize.height / captureSize.height,
    )

    fun wireRectToCaptureRectF(rect: GeoRect): GeoRectF = scaleRectF(
        rect.toRectF(),
        captureSize.width.toDouble() / wireSize.width,
        captureSize.height.toDouble() / wireSize.height,
    )

    fun wireRectToCaptureRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(wireRectToCaptureRectF(rect), capturePixelBounds, mode)

    fun captureRectToWireRectF(rect: GeoRect): GeoRectF {
        val scaleX = wireSize.width.toDouble() / captureSize.width
        val scaleY = wireSize.height.toDouble() / captureSize.height
        return GeoRectF(
            rect.left * scaleX,
            rect.top * scaleY,
            rect.right * scaleX,
            rect.bottom * scaleY,
        )
    }

    fun captureRectToWireRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect = snapRect(captureRectToWireRectF(rect), wirePixelBounds, mode)

    fun displayPointToCapturePoint(point: GeoPointF): GeoPointF =
        wirePointToCapturePoint(displayToWirePoint(point))

    fun capturePointToDisplayPoint(point: GeoPointF): GeoPointF =
        wireToDisplayPoint(capturePointToWirePoint(point))

    fun displayRectToCaptureRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect {
        val wire = displayToWireRectF(rect.toRectF())
        val capture = scaleRectF(
            wire,
            captureSize.width.toDouble() / wireSize.width,
            captureSize.height.toDouble() / wireSize.height,
        )
        return snapRect(capture, capturePixelBounds, mode)
    }

    fun captureRectToDisplayRect(
        rect: GeoRect,
        mode: SnapMode = SnapMode.OUTWARD,
    ): GeoRect {
        val wire = captureRectToWireRectF(rect)
        return snapRect(wireToDisplayRectF(wire), captureBounds, mode)
    }

    // ---------------------------------------------------------------- Инструменты визуальных координат

    /** Точка, названная моделью по see-скриншоту, → экранный пиксель для tap. */
    fun seePointToScreenPoint(seeWirePoint: GeoPointF): GeoPoint =
        wireToPixelPoint(seeWirePoint)

    /** Прямоугольник region/OCR в координатах Wire → экранный прямоугольник. */
    fun regionToScreenRect(wireRegion: GeoRect): GeoRect =
        wireToDisplayRect(wireRegion)

    fun ocrBoxToScreenRect(wireBox: GeoRect): GeoRect =
        wireToDisplayRect(wireBox)

    fun screenPointToWirePoint(screenPixel: GeoPoint): GeoPointF =
        pixelToWirePoint(screenPixel)

    fun screenRectToWireRect(screenRect: GeoRect): GeoRect =
        displayToWireRect(screenRect)

    // ---------------------------------------------------------------- Плотность

    fun dpToPx(dp: Float): Double {
        require(dp.isFinite()) { "dp must be finite: $dp" }
        return dp.toDouble() * density
    }

    fun dpToPxRounded(dp: Float): Int {
        require(dp.isFinite()) { "dp must be finite: $dp" }
        return floor(dp.toDouble() * density + 0.5).toInt()
    }

    fun pxToDp(px: Int): Double = px.toDouble() / density

    fun pxToDp(px: Double): Double = px / density

    // ---------------------------------------------------------------- Валидация и согласованность

    fun isInsideDisplay(point: GeoPoint): Boolean = displayBounds.contains(point)

    fun isInsideCapture(point: GeoPoint): Boolean = captureBounds.contains(point)

    fun isInsideView(point: GeoPoint): Boolean = localViewBounds.contains(point)

    /** Проверка, что tap в экранных пикселях совпадает с see-целью в Wire. */
    fun isTapConsistentWithSee(
        seeWirePoint: GeoPointF,
        tapPixel: GeoPoint,
        tolerancePx: Double = 1.5,
    ): Boolean {
        require(tolerancePx.isFinite() && tolerancePx >= 0.0) {
            "tolerancePx must be finite and >= 0: $tolerancePx"
        }
        val expected = wireToPixelPoint(seeWirePoint)
        return expected.distanceTo(tapPixel) <= tolerancePx
    }

    /**
     * Проверяет обратимость Wire↔Pixel, View↔Pixel, композицию Wire→View→Pixel
     * и согласованность округления see→tap. ok=true, если все ошибки в пределах
     * tolerancePx.
     */
    fun checkConsistency(tolerancePx: Double = 1.0): ConsistencyReport {
        require(tolerancePx.isFinite() && tolerancePx >= 0.0) {
            "tolerancePx must be finite and >= 0: $tolerancePx"
        }
        val issues = ArrayList<String>()
        val w = wireSize.width.toDouble()
        val h = wireSize.height.toDouble()
        val wireSamples = listOf(
            GeoPointF(0.0, 0.0),
            GeoPointF(w, 0.0),
            GeoPointF(0.0, h),
            GeoPointF(w, h),
            GeoPointF(w / 2.0, h / 2.0),
            GeoPointF(w / 4.0, h / 4.0),
            GeoPointF(3.0 * w / 4.0, 3.0 * h / 4.0),
        )
        var maxWire = 0.0
        var maxTapSee = 0.0
        var maxViewComposition = 0.0
        for (sample in wireSamples) {
            val display = wireToDisplayPoint(sample)
            val back = displayToWirePoint(display)
            maxWire = max(maxWire, back.distanceTo(sample))

            val pixel = wireToPixelPoint(sample)
            val clampedX = display.x.coerceIn(
                captureBounds.left.toDouble(),
                (captureBounds.right - 1).toDouble(),
            )
            val clampedY = display.y.coerceIn(
                captureBounds.top.toDouble(),
                (captureBounds.bottom - 1).toDouble(),
            )
            maxTapSee = max(
                maxTapSee,
                hypot(pixel.x - clampedX, pixel.y - clampedY),
            )
            val backDisplay = wireToDisplayPoint(pixelToWirePoint(pixel))
            if (backDisplay.x >= captureBounds.left &&
                backDisplay.x <= captureBounds.right &&
                backDisplay.y >= captureBounds.top &&
                backDisplay.y <= captureBounds.bottom
            ) {
                maxTapSee = max(
                    maxTapSee,
                    hypot(backDisplay.x - pixel.x, backDisplay.y - pixel.y),
                )
            }

            if (display.x >= contentBounds.left &&
                display.x <= contentBounds.right &&
                display.y >= contentBounds.top &&
                display.y <= contentBounds.bottom
            ) {
                val viaView = viewToDisplayPoint(wireToViewPoint(sample))
                val compositionError = viaView.distanceTo(display)
                if (compositionError > maxViewComposition) {
                    maxViewComposition = compositionError
                }
                if (compositionError > tolerancePx) {
                    issues.add(
                        "wire->view->pixel error ${format(compositionError)} px " +
                            "at ($sample)",
                    )
                }
            }
        }

        var maxView = 0.0
        val vw = localViewBounds.width.toDouble()
        val vh = localViewBounds.height.toDouble()
        val viewSamples = listOf(
            GeoPointF(0.0, 0.0),
            GeoPointF(vw, 0.0),
            GeoPointF(0.0, vh),
            GeoPointF(vw, vh),
            GeoPointF(vw / 2.0, vh / 2.0),
        )
        for (sample in viewSamples) {
            val display = viewToDisplayPoint(sample)
            val back = displayToViewPoint(display)
            maxView = max(maxView, back.distanceTo(sample))
        }

        if (maxWire > tolerancePx) {
            issues.add("wire round-trip error ${format(maxWire)} px > $tolerancePx")
        }
        maxView = max(maxView, maxViewComposition)
        if (maxView > tolerancePx) {
            issues.add("view round-trip error ${format(maxView)} px > $tolerancePx")
        }
        if (maxTapSee > tolerancePx) {
            issues.add("see->tap rounding error ${format(maxTapSee)} px > $tolerancePx")
        }
        return ConsistencyReport(
            ok = issues.isEmpty(),
            maxWireRoundTripPx = maxWire,
            maxViewRoundTripPx = maxView,
            maxTapSeeErrorPx = maxTapSee,
            aspectDistortion = aspectDistortion,
            issues = issues,
        )
    }

    companion object {
        /** Границы дисплея в текущей ориентации из naturalSize и rotation. */
        fun displayBoundsForNatural(
            naturalSize: GeoSize,
            rotation: Rotation,
            origin: GeoPoint = GeoPoint(0, 0),
        ): GeoRect {
            require(naturalSize.width > 0 && naturalSize.height > 0) {
                "naturalSize must be positive: $naturalSize"
            }
            val size = rotation.rotateSize(naturalSize)
            return GeoRect(
                origin.x,
                origin.y,
                origin.x + size.width,
                origin.y + size.height,
            )
        }

        /** Округление точки half-up с зажимом в пиксельные границы bounds. */
        fun snapPoint(point: GeoPointF, bounds: GeoRect): GeoPoint {
            require(!bounds.isEmpty) { "bounds must be non-empty: $bounds" }
            val x = floor(point.x + 0.5).toInt()
                .coerceIn(bounds.left, bounds.right - 1)
            val y = floor(point.y + 0.5).toInt()
                .coerceIn(bounds.top, bounds.bottom - 1)
            return GeoPoint(x, y)
        }

        /**
         * Округление прямоугольника и клиппинг в bounds. Для непустого
         * пересечения результат гарантированно непустой (минимум 1x1) и
         * всегда внутри bounds; полностью снаружи — пустой прямоугольник в
         * левом верхнем углу bounds.
         */
        fun snapRect(
            rect: GeoRectF,
            bounds: GeoRect,
            mode: SnapMode = SnapMode.OUTWARD,
        ): GeoRect {
            require(!bounds.isEmpty) { "bounds must be non-empty: $bounds" }
            val l = max(rect.left, bounds.left.toDouble())
            val t = max(rect.top, bounds.top.toDouble())
            val r = min(rect.right, bounds.right.toDouble())
            val b = min(rect.bottom, bounds.bottom.toDouble())
            if (r <= l || b <= t) {
                return GeoRect(bounds.left, bounds.top, bounds.left, bounds.top)
            }
            val eps = 1e-9
            var left: Int
            var top: Int
            var right: Int
            var bottom: Int
            when (mode) {
                SnapMode.OUTWARD -> {
                    left = floor(l + eps).toInt()
                    top = floor(t + eps).toInt()
                    right = ceil(r - eps).toInt()
                    bottom = ceil(b - eps).toInt()
                }
                SnapMode.NEAREST -> {
                    left = floor(l + 0.5).toInt()
                    top = floor(t + 0.5).toInt()
                    right = floor(r + 0.5).toInt()
                    bottom = floor(b + 0.5).toInt()
                }
            }
            left = left.coerceIn(bounds.left, bounds.right - 1)
            top = top.coerceIn(bounds.top, bounds.bottom - 1)
            right = right.coerceIn(bounds.left + 1, bounds.right)
            bottom = bottom.coerceIn(bounds.top + 1, bounds.bottom)
            if (right <= left) {
                if (left < bounds.right - 1) {
                    right = left + 1
                } else {
                    left = bounds.right - 1
                    right = bounds.right
                }
            }
            if (bottom <= top) {
                if (top < bounds.bottom - 1) {
                    bottom = top + 1
                } else {
                    top = bounds.bottom - 1
                    bottom = bounds.bottom
                }
            }
            return GeoRect(left, top, right, bottom)
        }

    }
}

private fun scaleRectF(rect: GeoRectF, sx: Double, sy: Double): GeoRectF =
    GeoRectF(rect.left * sx, rect.top * sy, rect.right * sx, rect.bottom * sy)

private fun format(value: Double): String {
    val rounded = floor(value * 1000.0 + 0.5) / 1000.0
    return rounded.toString()
}
