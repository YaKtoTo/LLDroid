package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Модель экранных аннотаций LLDroid (инструмент `annotate`).
 *
 * Файл намеренно не зависит от Android API: парсер параметров, геометрия,
 * сериализация и правила жизненного цикла проверяются обычными JVM-тестами.
 *
 * Координаты — в пикселях экрана (x вправо, y вниз). Если в параметрах указан
 * `"normalized": true`, координаты задаются долями экрана 0..1 (радиус круга
 * масштабируется по меньшей стороне экрана). Всё, что выходит за границы,
 * обрезается/прижимается к экрану, а некорректные значения отклоняются.
 */
enum class AnnotationAction(val wire: String) {
    CIRCLE("circle"),
    HIGHLIGHT("highlight"),
    TEXT("text"),
    CLEAR("clear"),
    MULTI("multi"),
    ;

    fun toKind(): AnnotationKind? = when (this) {
        CIRCLE -> AnnotationKind.CIRCLE
        HIGHLIGHT -> AnnotationKind.HIGHLIGHT
        TEXT -> AnnotationKind.TEXT
        CLEAR, MULTI -> null
    }

    companion object {
        /** Действия, которые модель может передать в параметре `action`. */
        fun fromWire(raw: String?): AnnotationAction? {
            val value = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it != MULTI && it.wire == value }
        }
    }
}

enum class AnnotationKind(val wire: String) {
    CIRCLE("circle"),
    HIGHLIGHT("highlight"),
    TEXT("text"),
    ;

    companion object {
        fun fromWire(raw: String?): AnnotationKind? {
            val value = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == value }
        }
    }
}

/** Прямоугольник в пикселях экрана. Для круга — описанный квадрат, для текста — точка привязки. */
data class AnnotationRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun isEmpty(): Boolean = width <= 0f || height <= 0f

    fun inflated(delta: Float): AnnotationRect =
        AnnotationRect(left - delta, top - delta, right + delta, bottom + delta)

    /** Обрезка по экрану. Если прямоугольник целиком вне экрана, возвращается пустой. */
    fun clampTo(screenWidth: Float, screenHeight: Float): AnnotationRect {
        val l = left.coerceIn(0f, screenWidth)
        val t = top.coerceIn(0f, screenHeight)
        val r = right.coerceIn(0f, screenWidth)
        val b = bottom.coerceIn(0f, screenHeight)
        if (r < l || b < t) return AnnotationRect(0f, 0f, 0f, 0f)
        return AnnotationRect(l, t, r, b)
    }

    companion object {
        fun circle(cx: Float, cy: Float, radius: Float): AnnotationRect =
            AnnotationRect(cx - radius, cy - radius, cx + radius, cy + radius)

        fun fromPoints(x1: Float, y1: Float, x2: Float, y2: Float): AnnotationRect =
            AnnotationRect(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))

        fun point(x: Float, y: Float): AnnotationRect = AnnotationRect(x, y, x, y)
    }
}

/**
 * Одна аннотация. `createdAtMs` и `ttlMs` задаются в одном времени с `nowMs`
 * (в overlay используется SystemClock.elapsedRealtime(), в тестах — произвольное).
 * `ttlMs <= 0` означает «не истекает» (парсер такие значения не выдаёт).
 */
data class ScreenAnnotation(
    val id: Long,
    val kind: AnnotationKind,
    val rect: AnnotationRect,
    val label: String = "",
    val color: Int? = null,
    val createdAtMs: Long = 0L,
    val ttlMs: Long = AnnotationParams.DEFAULT_TTL_MS,
) {
    fun isExpired(nowMs: Long): Boolean =
        ttlMs > 0L && nowMs - createdAtMs >= ttlMs

    fun remainingMs(nowMs: Long): Long =
        if (ttlMs <= 0L) Long.MAX_VALUE else (createdAtMs + ttlMs - nowMs).coerceAtLeast(0L)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("kind", kind.wire)
        .put("left", rect.left.toDouble())
        .put("top", rect.top.toDouble())
        .put("right", rect.right.toDouble())
        .put("bottom", rect.bottom.toDouble())
        .put("text", label)
        .put("created_at_ms", createdAtMs)
        .put("ttl_ms", ttlMs)
        .apply { color?.let { put("color", it) } }
}

/**
 * Парсер параметров инструмента `annotate` и операции над списком аннотаций.
 *
 * Поддерживаемые формы params:
 *  - {"action":"circle","x":540,"y":900,"radius":80,"ttl_ms":6000,"color":"#FFC107"}
 *  - {"action":"highlight","x":100,"y":200,"width":300,"height":150}
 *  - {"action":"highlight","x1":100,"y1":200,"x2":400,"y2":350}
 *  - {"action":"text","x":300,"y":500,"text":"Нажмите сюда"}
 *  - {"action":"clear"}
 *  - {"items":[{"action":"circle",...},{"action":"highlight",...},{"action":"text",...}]}
 *
 * Все поля, кроме `action`, необязательны там, где есть разумное значение по
 * умолчанию; неизвестное действие, нечисловые/нефинитные координаты, пустой
 * текст, нулевой радиус или вырожденный прямоугольник отклоняются с причиной.
 */
object AnnotationParams {
    const val TOOL_NAME = "annotate"

    /** Максимум одновременно видимых аннотаций (старые вытесняются новыми). */
    const val MAX_VISIBLE = 16

    /** Максимум аннотаций за один вызов `items`. */
    const val MAX_BATCH = 8

    const val DEFAULT_TTL_MS = 8_000L
    const val MIN_TTL_MS = 500L
    const val MAX_TTL_MS = 60_000L
    const val MAX_TEXT_LENGTH = 120

    const val MIN_RADIUS_PX = 4f
    const val MIN_HIGHLIGHT_PX = 4f

    val DEFAULT_CIRCLE_COLOR: Int = 0xFFFFC107.toInt()
    val DEFAULT_HIGHLIGHT_COLOR: Int = 0xFFFFD400.toInt()
    val DEFAULT_TEXT_COLOR: Int = 0xFFFFD54F.toInt()

    fun defaultColor(kind: AnnotationKind): Int = when (kind) {
        AnnotationKind.CIRCLE -> DEFAULT_CIRCLE_COLOR
        AnnotationKind.HIGHLIGHT -> DEFAULT_HIGHLIGHT_COLOR
        AnnotationKind.TEXT -> DEFAULT_TEXT_COLOR
    }

    /** Краткая строка для system prompt (интеграция в AgentCore). */
    const val PROMPT_LINE =
        "- annotate {\"action\":\"circle|highlight|text|clear\", ...} — draw temporary touch-through " +
            "annotations over any app (circle: x,y,radius; highlight: x,y,width,height or x1,y1,x2,y2; " +
            "text: x,y,text; clear: remove all). Coordinates are screen pixels (or set \"normalized\":true " +
            "for 0..1 fractions). Optional ttl_ms (default ${DEFAULT_TTL_MS}, max ${MAX_TTL_MS}). " +
            "Items array allows several shapes in one call."

    sealed interface ParseResult {
        data class Plan(
            val action: AnnotationAction,
            val annotations: List<ScreenAnnotation>,
            val ttlMs: Long,
        ) : ParseResult

        data class Invalid(val reason: String) : ParseResult
    }

    private class ParamException(message: String) : Exception(message)

    fun parse(
        params: JSONObject,
        screenWidth: Int,
        screenHeight: Int,
        nowMs: Long,
        startId: Long = 1L,
    ): ParseResult {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return ParseResult.Invalid("screen size is unavailable")
        }
        val rawAction = params.optString("action", "").ifBlank { params.optString("type", "") }
            .trim().lowercase()
        if (rawAction == AnnotationAction.CLEAR.wire ||
            (rawAction.isEmpty() && params.optBoolean("clear", false))
        ) {
            return ParseResult.Plan(AnnotationAction.CLEAR, emptyList(), DEFAULT_TTL_MS)
        }
        return try {
            val ttlMs = parseTtl(params)
            val normalized = params.optBoolean("normalized", false)
            val items = params.optJSONArray("items") ?: params.optJSONArray("annotations")
            if (items != null) {
                if (items.length() == 0) {
                    return ParseResult.Invalid("items is empty")
                }
                if (items.length() > MAX_BATCH) {
                    return ParseResult.Invalid(
                        "too many items (${items.length()}); max $MAX_BATCH per call",
                    )
                }
                val list = ArrayList<ScreenAnnotation>(items.length())
                var id = startId
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i)
                        ?: return ParseResult.Invalid("items[$i] must be an object")
                    val itemAction = AnnotationAction.fromWire(
                        obj.optString("action", "").ifBlank { obj.optString("type", "") },
                    ) ?: return ParseResult.Invalid("items[$i] has unknown action")
                    val kind = itemAction.toKind()
                        ?: return ParseResult.Invalid("items[$i] cannot be ${itemAction.wire}")
                    val annotation = try {
                        parseSingle(
                            kind, obj, normalized, screenWidth, screenHeight,
                            nowMs, ttlMs, id,
                        )
                    } catch (e: ParamException) {
                        return ParseResult.Invalid("items[$i]: ${e.message}")
                    }
                    list += annotation
                    id++
                }
                return ParseResult.Plan(AnnotationAction.MULTI, list, ttlMs)
            }
            if (rawAction == "batch" || rawAction == "annotate" || rawAction == AnnotationAction.MULTI.wire) {
                return ParseResult.Invalid("items is required for batch annotation")
            }
            val action = AnnotationAction.fromWire(rawAction)
                ?: return ParseResult.Invalid(
                    "unknown action '$rawAction'; expected circle|highlight|text|clear",
                )
            val kind = action.toKind()
                ?: return ParseResult.Invalid("unsupported action '${action.wire}'")
            val annotation = parseSingle(
                kind, params, normalized, screenWidth, screenHeight,
                nowMs, ttlMs, startId,
            )
            ParseResult.Plan(action, listOf(annotation), ttlMs)
        } catch (e: ParamException) {
            ParseResult.Invalid(e.message ?: "invalid params")
        }
    }

    private fun parseTtl(obj: JSONObject, defaultTtl: Long = DEFAULT_TTL_MS): Long {
        val raw: Double = when {
            obj.has("ttl_ms") && !obj.isNull("ttl_ms") -> requireNumberValue(obj, "ttl_ms", "ttl_ms")
            obj.has("ttl") && !obj.isNull("ttl") -> requireNumberValue(obj, "ttl", "ttl") * 1000.0
            else -> return defaultTtl
        }
        if (raw.isNaN() || raw.isInfinite()) throw ParamException("ttl_ms must be finite")
        if (raw <= 0.0) throw ParamException("ttl_ms must be positive")
        return raw.toLong().coerceIn(MIN_TTL_MS, MAX_TTL_MS)
    }

    private fun parseSingle(
        kind: AnnotationKind,
        obj: JSONObject,
        normalized: Boolean,
        screenWidth: Int,
        screenHeight: Int,
        nowMs: Long,
        ttlMs: Long,
        id: Long,
    ): ScreenAnnotation {
        val color = parseOptionalColor(obj)
        val rect: AnnotationRect = when (kind) {
            AnnotationKind.CIRCLE -> parseCircle(obj, normalized, screenWidth, screenHeight)
            AnnotationKind.HIGHLIGHT -> parseHighlight(obj, normalized, screenWidth, screenHeight)
            AnnotationKind.TEXT -> parseTextPoint(obj, normalized, screenWidth, screenHeight)
        }
        val label = if (kind == AnnotationKind.TEXT) {
            val raw = readText(obj).trim()
            if (raw.length > MAX_TEXT_LENGTH) raw.take(MAX_TEXT_LENGTH) else raw
        } else {
            ""
        }
        return ScreenAnnotation(
            id = id,
            kind = kind,
            rect = rect,
            label = label,
            color = color,
            createdAtMs = nowMs,
            ttlMs = ttlMs,
        )
    }

    private fun parseCircle(
        obj: JSONObject,
        normalized: Boolean,
        screenWidth: Int,
        screenHeight: Int,
    ): AnnotationRect {
        val rawX = requireNumber(obj, "x", label = "x")
        val rawY = requireNumber(obj, "y", label = "y")
        val rawRadius = requireNumber(obj, "radius", "r", label = "radius")
        if (rawRadius <= 0.0) throw ParamException("radius must be positive")
        val scaleX = if (normalized) screenWidth.toDouble() else 1.0
        val scaleY = if (normalized) screenHeight.toDouble() else 1.0
        val radiusScale = if (normalized) min(screenWidth, screenHeight).toDouble() else 1.0
        val cx = (rawX * scaleX).coerceIn(0.0, screenWidth.toDouble())
        val cy = (rawY * scaleY).coerceIn(0.0, screenHeight.toDouble())
        val maxRadius = max(screenWidth, screenHeight).toDouble()
        val radius = (rawRadius * radiusScale)
            .coerceIn(MIN_RADIUS_PX.toDouble(), maxRadius)
        return AnnotationRect.circle(cx.toFloat(), cy.toFloat(), radius.toFloat())
    }

    private fun parseHighlight(
        obj: JSONObject,
        normalized: Boolean,
        screenWidth: Int,
        screenHeight: Int,
    ): AnnotationRect {
        val scaleX = if (normalized) screenWidth.toDouble() else 1.0
        val scaleY = if (normalized) screenHeight.toDouble() else 1.0
        val hasCorners = obj.has("x1") || obj.has("y1") || obj.has("x2") || obj.has("y2")
        val raw: AnnotationRect = if (hasCorners) {
            val x1 = requireNumber(obj, "x1", label = "x1") * scaleX
            val y1 = requireNumber(obj, "y1", label = "y1") * scaleY
            val x2 = requireNumber(obj, "x2", label = "x2") * scaleX
            val y2 = requireNumber(obj, "y2", label = "y2") * scaleY
            AnnotationRect.fromPoints(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
        } else {
            val x = requireNumber(obj, "x", label = "x") * scaleX
            val y = requireNumber(obj, "y", label = "y") * scaleY
            val w = requireNumber(obj, "width", "w", label = "width")
            val h = requireNumber(obj, "height", "h", label = "height")
            if (w <= 0.0) throw ParamException("width must be positive")
            if (h <= 0.0) throw ParamException("height must be positive")
            val width = w * scaleX
            val height = h * scaleY
            AnnotationRect(
                x.toFloat(),
                y.toFloat(),
                (x + width).toFloat(),
                (y + height).toFloat(),
            )
        }
        if (raw.width < MIN_HIGHLIGHT_PX || raw.height < MIN_HIGHLIGHT_PX) {
            throw ParamException("highlight is too small (min ${MIN_HIGHLIGHT_PX.toInt()} px)")
        }
        val clipped = raw.clampTo(screenWidth.toFloat(), screenHeight.toFloat())
        if (clipped.width < 1f || clipped.height < 1f) {
            throw ParamException("highlight is outside screen")
        }
        return clipped
    }

    private fun parseTextPoint(
        obj: JSONObject,
        normalized: Boolean,
        screenWidth: Int,
        screenHeight: Int,
    ): AnnotationRect {
        val rawX = requireNumber(obj, "x", label = "x")
        val rawY = requireNumber(obj, "y", label = "y")
        val scaleX = if (normalized) screenWidth.toDouble() else 1.0
        val scaleY = if (normalized) screenHeight.toDouble() else 1.0
        val x = (rawX * scaleX).coerceIn(0.0, screenWidth.toDouble())
        val y = (rawY * scaleY).coerceIn(0.0, screenHeight.toDouble())
        val text = readText(obj).trim()
        if (text.isEmpty()) throw ParamException("text is required and must not be blank")
        return AnnotationRect.point(x.toFloat(), y.toFloat())
    }

    private fun readText(obj: JSONObject): String = when {
        obj.has("text") && !obj.isNull("text") -> obj.optString("text", "")
        obj.has("label") && !obj.isNull("label") -> obj.optString("label", "")
        else -> ""
    }

    private fun parseOptionalColor(obj: JSONObject): Int? {
        if (!obj.has("color") || obj.isNull("color")) return null
        val raw = obj.optString("color", "")
        return parseColor(raw) ?: throw ParamException("invalid color '$raw' (use #RRGGBB or #AARRGGBB)")
    }

    /** Разбор `#RRGGBB` / `#AARRGGBB` (решётка необязательна). Возвращает null для мусора. */
    fun parseColor(raw: String?): Int? {
        val s = raw?.trim()?.removePrefix("#") ?: return null
        if (s.length != 6 && s.length != 8) return null
        if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val value = s.toLong(16)
        return if (s.length == 6) {
            (0xFF000000L or value).toInt()
        } else {
            value.toInt()
        }
    }

    private fun requireNumber(obj: JSONObject, vararg keys: String, label: String): Double {
        val key = keys.firstOrNull { obj.has(it) && !obj.isNull(it) }
            ?: throw ParamException("$label is required")
        return requireNumberValue(obj, key, label)
    }

    private fun requireNumberValue(obj: JSONObject, key: String, label: String): Double {
        val raw = obj.opt(key)
        val value: Double = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
                ?: throw ParamException("$label must be a number")
            else -> throw ParamException("$label must be a number")
        }
        if (value.isNaN() || value.isInfinite()) {
            throw ParamException("$label must be finite")
        }
        return value
    }

    // --- Операции над списком (чистые функции для overlay и тестов) ---

    fun pruneExpired(annotations: List<ScreenAnnotation>, nowMs: Long): List<ScreenAnnotation> =
        annotations.filter { !it.isExpired(nowMs) }

    /**
     * Добавляет новые аннотации к живым старым, удаляет истёкшие и оставляет
     * не более [maxVisible] самых свежих (по createdAtMs, затем по id).
     */
    fun mergeVisible(
        existing: List<ScreenAnnotation>,
        incoming: List<ScreenAnnotation>,
        nowMs: Long,
        maxVisible: Int = MAX_VISIBLE,
    ): List<ScreenAnnotation> {
        if (maxVisible <= 0) return emptyList()
        val alive = pruneExpired(existing, nowMs)
        val combined = (alive + incoming)
            .sortedWith(compareBy({ it.createdAtMs }, { it.id }))
        return if (combined.size <= maxVisible) combined else combined.takeLast(maxVisible)
    }

    fun nextId(annotations: List<ScreenAnnotation>): Long =
        (annotations.maxOfOrNull { it.id } ?: 0L) + 1L
}

/** JSON-сериализация аннотаций (для отладки, экспорта и восстановления состояния). */
object AnnotationCodec {
    fun toJson(annotation: ScreenAnnotation): JSONObject = annotation.toJson()

    fun toJsonArray(annotations: List<ScreenAnnotation>): JSONArray {
        val array = JSONArray()
        for (annotation in annotations) array.put(annotation.toJson())
        return array
    }

    fun serialize(annotations: List<ScreenAnnotation>): String = toJsonArray(annotations).toString()

    fun fromJson(obj: JSONObject): ScreenAnnotation {
        val kind = AnnotationKind.fromWire(obj.optString("kind", ""))
            ?: throw IllegalArgumentException("unknown annotation kind")
        fun req(key: String): Float {
            val value = obj.optDouble(key, Double.NaN)
            if (value.isNaN() || value.isInfinite()) {
                throw IllegalArgumentException("annotation.$key must be finite")
            }
            return value.toFloat()
        }
        val rect = AnnotationRect(req("left"), req("top"), req("right"), req("bottom"))
        if (rect.right < rect.left || rect.bottom < rect.top) {
            throw IllegalArgumentException("annotation rect is inverted")
        }
        val color = if (obj.has("color") && !obj.isNull("color")) obj.optInt("color") else null
        return ScreenAnnotation(
            id = obj.optLong("id", 0L),
            kind = kind,
            rect = rect,
            label = obj.optString("text", ""),
            color = color,
            createdAtMs = obj.optLong("created_at_ms", 0L),
            ttlMs = obj.optLong("ttl_ms", AnnotationParams.DEFAULT_TTL_MS),
        )
    }

    fun parse(raw: String): List<ScreenAnnotation> {
        val array = try {
            JSONArray(raw)
        } catch (e: Exception) {
            throw IllegalArgumentException("annotations JSON is invalid: ${e.message}")
        }
        val result = ArrayList<ScreenAnnotation>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i)
                ?: throw IllegalArgumentException("annotation[$i] is not an object")
            result += fromJson(obj)
        }
        return result
    }
}
