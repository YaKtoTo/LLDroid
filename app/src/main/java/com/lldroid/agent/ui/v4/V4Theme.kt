package com.lldroid.agent.ui.v4

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * UI v4 (docs/assets/ui-concepts/v4/index.html): тёмная M3-тема с системным
 * акцентом, матовым стеклом на плавающих слоях и концентричными радиусами.
 */

data class V4AccentColors(
    val primary: Color,
    val onPrimary: Color,
    val bubbleBg: Color,
    val bubbleText: Color,
)

enum class V4Accent(
    val id: String,
    val label: String,
    val primary: Color,
    val onPrimary: Color,
    val bubbleBg: Color,
    val bubbleText: Color,
) {
    AUTO(
        id = "auto",
        label = "Auto",
        primary = Color(0xFFADC6FF),
        onPrimary = Color(0xFF0B2F63),
        bubbleBg = Color(0xFF1E3557),
        bubbleText = Color(0xFFE3ECFF),
    ),
    BLUE(
        id = "blue",
        label = "Blue",
        primary = Color(0xFFADC6FF),
        onPrimary = Color(0xFF0B2F63),
        bubbleBg = Color(0xFF1E3557),
        bubbleText = Color(0xFFE3ECFF),
    ),
    GREEN(
        id = "green",
        label = "Green",
        primary = Color(0xFF8FD9B2),
        onPrimary = Color(0xFF063A24),
        bubbleBg = Color(0xFF1B3B2E),
        bubbleText = Color(0xFFDDF4E7),
    ),
    AMBER(
        id = "amber",
        label = "Amber",
        primary = Color(0xFFF0C36C),
        onPrimary = Color(0xFF432D00),
        bubbleBg = Color(0xFF3B311B),
        bubbleText = Color(0xFFF7E5C0),
    ),
    ROSE(
        id = "rose",
        label = "Rose",
        primary = Color(0xFFFFB2C3),
        onPrimary = Color(0xFF5E112F),
        bubbleBg = Color(0xFF3C2330),
        bubbleText = Color(0xFFF9DEE7),
    ),
    ;

    fun colors(): V4AccentColors = V4AccentColors(primary, onPrimary, bubbleBg, bubbleText)

    companion object {
        fun fromId(id: String?): V4Accent = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** Хранилище настроек именно v4-оформления (акцент), отдельно от SettingsManager. */
object V4Appearance {
    private const val PREFS_NAME = "lldroid_v4_ui"
    private const val KEY_ACCENT = "accent"
    private const val KEY_ACCENT_MIGRATED = "accent_migrated"
    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private var prefs: SharedPreferences? = null

    var accent by mutableStateOf(V4Accent.AUTO)
        private set

    var liquidGlassEnabled by mutableStateOf(true)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        // На Android 12–12L (API 31–32) нет AGSL и fallback — полноэкранный blur;
        // по умолчанию там стекло выключено, на API 33+ включено.
        liquidGlassEnabled = p.getBoolean(KEY_LIQUID_GLASS, Build.VERSION.SDK_INT >= 33)
        val stored = p.getString(KEY_ACCENT, null)
        val migrated = p.getBoolean(KEY_ACCENT_MIGRATED, false)
        // Одноразовая миграция старого дефолта "blue" на Auto.
        accent = when {
            stored == null -> V4Accent.AUTO
            !migrated && stored == V4Accent.BLUE.id -> V4Accent.AUTO
            else -> V4Accent.fromId(stored)
        }
        if (!migrated || stored != accent.id) {
            p.edit().putString(KEY_ACCENT, accent.id).putBoolean(KEY_ACCENT_MIGRATED, true).apply()
        }
    }

    fun select(value: V4Accent) {
        accent = value
        try {
            prefs?.edit()?.putString(KEY_ACCENT, value.id)?.apply()
        } catch (_: Exception) {
        }
    }

    fun setLiquidGlass(enabled: Boolean) {
        liquidGlassEnabled = enabled
        try {
            prefs?.edit()?.putBoolean(KEY_LIQUID_GLASS, enabled)?.apply()
        } catch (_: Exception) {
        }
    }
}

object V4Colors {
    val Page = Color(0xFF07090C)
    val Background = Color(0xFF0F1217)
    val On = Color(0xFFE9EDF3)
    val OnVar = Color(0xFFAAB3C1)
    val OnFaint = Color(0xFF8B95A5)
    val Line = Color(0x14FFFFFF)
    val LineSoft = Color(0x0FFFFFFF)
    val Surface = Color(0x0AFFFFFF)
    val Surface2 = Color(0x11FFFFFF)
    val SurfaceStrong = Color(0xFF171C24)
    val DangerBg = Color(0x1AFFB0AA)
    val DangerBorder = Color(0x38FFB0AA)
    val DangerText = Color(0xFFFFD3CF)
    val Error = Color(0xFFFFB4AE)
    val OnError = Color(0xFF3B1210)
}

val LocalV4Accent = compositionLocalOf { V4Accent.AUTO.colors() }
val LocalV4ReducedMotion = compositionLocalOf { false }

val V4Ease = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

fun <T> v4Tween(
    durationMillis: Int,
    reduced: Boolean = false,
): DurationBasedAnimationSpec<T> =
    if (reduced) snap() else tween(durationMillis = durationMillis, easing = V4Ease)

fun v4Duration(durationMillis: Int, reduced: Boolean): Int =
    if (reduced) 0 else durationMillis

private val V4Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 31.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 31.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 29.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 29.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 15.5.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
    ),
)

private val V4Shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember { mutableStateOf(readReducedMotion(context)) }
    DisposableEffect(context) {
        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                reduced = readReducedMotion(context)
            }
        }
        try {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.TRANSITION_ANIMATION_SCALE),
                false,
                observer,
            )
        } catch (_: Exception) {
        }
        onDispose {
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (_: Exception) {
            }
        }
    }
    return reduced
}

private fun readReducedMotion(context: Context): Boolean = try {
    val animator = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
    val transition = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.TRANSITION_ANIMATION_SCALE,
        1f,
    )
    animator == 0f || transition == 0f
} catch (_: Exception) {
    false
}

@Composable
fun V4Theme(content: @Composable () -> Unit) {
    val selectedAccent = V4Appearance.accent
    val context = LocalContext.current
    val reduced = rememberReducedMotion()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val dynamicScheme = remember(selectedAccent, context, configuration) {
        if (selectedAccent == V4Accent.AUTO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { dynamicDarkColorScheme(context) }.getOrNull()
        } else {
            null
        }
    }
    val accent = if (dynamicScheme != null) {
        V4AccentColors(
            primary = dynamicScheme.primary,
            onPrimary = dynamicScheme.onPrimary,
            bubbleBg = dynamicScheme.primaryContainer,
            bubbleText = dynamicScheme.onPrimaryContainer,
        )
    } else {
        selectedAccent.colors()
    }
    val scheme = darkColorScheme(
        primary = accent.primary,
        onPrimary = accent.onPrimary,
        primaryContainer = accent.bubbleBg,
        onPrimaryContainer = accent.bubbleText,
        secondary = accent.primary,
        onSecondary = accent.onPrimary,
        secondaryContainer = accent.bubbleBg,
        onSecondaryContainer = accent.bubbleText,
        tertiary = accent.primary,
        onTertiary = accent.onPrimary,
        tertiaryContainer = accent.bubbleBg,
        onTertiaryContainer = accent.bubbleText,
        background = V4Colors.Background,
        onBackground = V4Colors.On,
        surface = V4Colors.Background,
        onSurface = V4Colors.On,
        surfaceVariant = Color(0xFF1B222C),
        onSurfaceVariant = V4Colors.OnVar,
        surfaceContainerLowest = V4Colors.Page,
        surfaceContainerLow = Color(0xFF12161D),
        surfaceContainer = Color(0xFF141922),
        surfaceContainerHigh = V4Colors.SurfaceStrong,
        surfaceContainerHighest = Color(0xFF1D232D),
        outline = V4Colors.OnFaint,
        outlineVariant = Color(0xFF2B323D),
        error = V4Colors.Error,
        onError = V4Colors.OnError,
        errorContainer = Color(0xFF4A1E1B),
        onErrorContainer = Color(0xFFFFDAD6),
        scrim = Color(0xFF04060A),
    )
    androidx.compose.runtime.CompositionLocalProvider(
        LocalV4Accent provides accent,
        LocalV4ReducedMotion provides reduced,
        // Без этого Text в MarkdownMessage (и другие Text без явного цвета)
        // наследует чёрный LocalContentColor по умолчанию и теряется на тёмном фоне.
        LocalContentColor provides V4Colors.On,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = V4Typography,
            shapes = V4Shapes,
            content = content,
        )
    }
}

@Composable
fun Modifier.v4Background(): Modifier {
    val accent = LocalV4Accent.current
    return drawBehind {
        drawRect(V4Colors.Background)
        val radius = size.width * 0.95f
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(accent.primary.copy(alpha = 0.15f), Color.Transparent),
                center = Offset(size.width * 0.88f, -size.height * 0.03f),
                radius = radius,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(accent.primary.copy(alpha = 0.13f), Color.Transparent),
                center = Offset(size.width * 0.5f, size.height * 1.06f),
                radius = size.width * 1.15f,
            ),
        )
    }
}

/**
 * Захваченный фон для настоящего backdrop-blur «жидкого стекла».
 * Слой записывается модификатором [v4BackdropSource], а стеклянные элементы
 * рисуют его размытым (RenderEffect, Android 12+) со сдвигом под свой прямоугольник.
 */
internal class V4GlassSlot {
    var layer: GraphicsLayer? = null
    // Any?, а не RuntimeShader?: поле класса с типом API 33 приводит к
    // NoClassDefFoundError на Android 10–12 при загрузке/верификации класса.
    var shader: Any? = null
    var position: Offset = Offset.Zero
    var size: IntSize = IntSize.Zero
    var density: Density? = null
    var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    var radiusPx: Float = 0f
    var marginPx: Float = 0f
    var edgeBandPx: Float = 0f
    var blurPx: Float = 0f
    var recorded: Boolean = false
    var effectKey: V4GlassEffectKey? = null
    var chainShader: Any? = null
    var chainBlur: Float = -1f
}

internal data class V4GlassEffectKey(
    val size: IntSize,
    val margin: Float,
    val radius: Float,
    val band: Float,
    val blur: Float,
)

class V4Backdrop internal constructor(
    internal val layer: GraphicsLayer,
    internal val blurredLayer: GraphicsLayer,
) {
    internal var positionInRoot: Offset = Offset.Zero
    internal val slots = ArrayList<V4GlassSlot>()
    internal var revision by mutableIntStateOf(0)
    internal var fallbackReady = false
    internal var blurScaleX: Float = 1f
    internal var blurScaleY: Float = 1f
}

val LocalV4Backdrop = compositionLocalOf<V4Backdrop?> { null }

@Composable
fun rememberV4Backdrop(): V4Backdrop {
    val context = LocalGraphicsContext.current
    val layer = remember(context) { context.createGraphicsLayer() }
    val blurred = remember(context) { context.createGraphicsLayer() }
    DisposableEffect(context, layer, blurred) {
        onDispose {
            context.releaseGraphicsLayer(layer)
            context.releaseGraphicsLayer(blurred)
        }
    }
    return remember(layer, blurred) { V4Backdrop(layer, blurred) }
}

/**
 * Записывает содержимое в [backdrop] и рисует его как обычно. Ставится на
 * контейнер с фоном и лентой (под стеклянными слоями), чтобы blur мог
 * захватить актуальную картинку под капсулой/композером/шторками.
 */
@Composable
fun Modifier.v4BackdropSource(backdrop: V4Backdrop): Modifier {
    val density = LocalDensity.current
    val blurPx = with(density) { 12.dp.toPx() }
    val fallbackEffect = remember(blurPx) { BlurEffect(blurPx, blurPx, TileMode.Clamp) }
    val glassEnabled = V4Appearance.liquidGlassEnabled
    if (!glassEnabled) {
        backdrop.fallbackReady = false
        return this
    }
    return this
        .onGloballyPositioned { coords ->
            backdrop.positionInRoot = coords.positionInRoot()
        }
        .drawWithContent {
                @Suppress("UNUSED_VARIABLE")
                val revision = backdrop.revision
                if (backdrop.slots.isEmpty()) {
                    backdrop.fallbackReady = false
                    drawContent()
                    return@drawWithContent
                }
                val width = size.width.toInt().coerceAtLeast(1)
                val height = size.height.toInt().coerceAtLeast(1)
                try {
                    backdrop.layer.record(IntSize(width, height)) {
                        this@drawWithContent.drawContent()
                    }
                    // AGSL RuntimeShader и его uniforms доступны только с API 33;
                    // на API 31–32 остаётся blur-фолбэк через blurredLayer.
                    if (Build.VERSION.SDK_INT >= 33) {
                        backdrop.slots.forEach { slot ->
                            val layer = slot.layer
                            val shader = slot.shader as? RuntimeShader
                            val sw = slot.size.width
                            val sh = slot.size.height
                            if (layer == null || shader == null || sw <= 0 || sh <= 0) {
                                slot.recorded = false
                                return@forEach
                            }
                            try {
                                val margin = slot.marginPx
                                val lw = (sw + margin * 2f).toInt().coerceAtLeast(1)
                                val lh = (sh + margin * 2f).toInt().coerceAtLeast(1)
                                // Фаска не должна перекрывать весь элемент: для
                                // капсулы берём ~30% её меньшей стороны.
                                val band = minOf(
                                    slot.edgeBandPx,
                                    minOf(sw.toFloat(), sh.toFloat()) * 0.30f,
                                )
                                val key = V4GlassEffectKey(
                                    slot.size, margin, slot.radiusPx, band, slot.blurPx,
                                )
                                // Uniforms обновляем при смене геометрии, но нативную
                                // цепочку RenderEffect пересоздаём только при смене blur/shader.
                                if (slot.effectKey != key) {
                                    shader.setFloatUniform("resolution", lw.toFloat(), lh.toFloat())
                                    shader.setFloatUniform("elementOrigin", margin, margin)
                                    shader.setFloatUniform("elementSize", sw.toFloat(), sh.toFloat())
                                    shader.setFloatUniform("cornerRadius", slot.radiusPx)
                                    shader.setFloatUniform("edgeBand", band)
                                    shader.setFloatUniform("refraction", 0.44f)
                                    shader.setFloatUniform("chromatic", 0.6f)
                                    shader.setFloatUniform("rimStrength", 0.08f)
                                    slot.effectKey = key
                                }
                                if (slot.chainShader !== shader || slot.chainBlur != slot.blurPx) {
                                    val lensEffect = RenderEffect.createRuntimeShaderEffect(
                                        shader, "content",
                                    )
                                    val blurEffect = RenderEffect.createBlurEffect(
                                        slot.blurPx, slot.blurPx, Shader.TileMode.CLAMP,
                                    )
                                    layer.renderEffect = RenderEffect
                                        .createChainEffect(blurEffect, lensEffect)
                                        .asComposeRenderEffect()
                                    slot.chainShader = shader
                                    slot.chainBlur = slot.blurPx
                                }
                                layer.record(IntSize(lw, lh)) {
                                    translate(
                                        left = backdrop.positionInRoot.x + margin -
                                            slot.position.x,
                                        top = backdrop.positionInRoot.y + margin -
                                            slot.position.y,
                                    ) {
                                        // Переиспользуем уже записанный фон, не обходим
                                        // заново всё дерево сообщений для каждой линзы.
                                        drawLayer(backdrop.layer)
                                    }
                                }
                                slot.recorded = true
                            } catch (_: Throwable) {
                                slot.recorded = false
                            }
                        }
                    }
                    // Fallback для Android 10–12 (API 29–32): AGSL RuntimeShader
                    // доступен только с API 33, RenderEffect blur — с API 31.
                    backdrop.fallbackReady = false
                    if (Build.VERSION.SDK_INT < 33 &&
                        backdrop.slots.any { !it.recorded && it.size.width > 0 && it.size.height > 0 }
                    ) {
                        if (Build.VERSION.SDK_INT >= 31) {
                            backdrop.blurredLayer.renderEffect = fallbackEffect
                            backdrop.blurredLayer.record(IntSize(width, height)) {
                                drawLayer(backdrop.layer)
                            }
                            backdrop.blurScaleX = 1f
                            backdrop.blurScaleY = 1f
                        } else {
                            // Без RenderEffect записываем backdrop в 1/5 разрешения
                            // и растягиваем с билинейной фильтрацией — дешёвое размытие.
                            val down = 5
                            val bw = (width / down).coerceAtLeast(1)
                            val bh = (height / down).coerceAtLeast(1)
                            val downSx = bw.toFloat() / width.toFloat()
                            val downSy = bh.toFloat() / height.toFloat()
                            backdrop.blurredLayer.record(IntSize(bw, bh)) {
                                scale(downSx, downSy, pivot = Offset.Zero) {
                                    drawLayer(backdrop.layer)
                                }
                            }
                            backdrop.blurScaleX = 1f / downSx
                            backdrop.blurScaleY = 1f / downSy
                        }
                        backdrop.fallbackReady = true
                    }
                    drawLayer(backdrop.layer)
                } catch (_: Throwable) {
                    backdrop.fallbackReady = false
                    backdrop.slots.forEach { it.recorded = false }
                    drawContent()
                }
        }
}

/**
 * AGSL-шейдер «жидкого стекла» в духе Apple Liquid Glass: преломляет фон у
 * кромки (линза), даёт хроматическое расщепление, лёгкое усиление насыщенности,
 * внутреннее затемнение и яркий specular-ободок по контуру.
 */
private const val LIQUID_GLASS_AGSL = """
uniform shader content;
uniform float2 resolution;
uniform float2 elementOrigin;
uniform float2 elementSize;
uniform float cornerRadius;
uniform float edgeBand;
uniform float refraction;
uniform float chromatic;
uniform float rimStrength;

half4 main(float2 fragCoord) {
    float2 center = elementOrigin + elementSize * 0.5;
    float2 halfSize = elementSize * 0.5;
    float2 q = abs(fragCoord - center) - (halfSize - float2(cornerRadius, cornerRadius));
    float sdf = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - cornerRadius;
    // За пределами скруглённого прямоугольника слой прозрачный: не тратим
    // выборки content и расчёт бликов на поля вокруг стекла.
    if (sdf > 0.0) return half4(0.0);
    float inside = max(-sdf, 0.0);
    float bevel = edgeBand;
    float t = clamp(inside / bevel, 0.0, 1.0);
    // Профиль скруглённого края толстой стеклянной пластины: у кромки наклон
    // максимальный, к центру поверхность выходит на плоскость.
    float slope = pow(1.0 - t, 2.0);

    float2 n;
    if (q.x > 0.0 || q.y > 0.0) {
        float2 m = max(q, float2(0.0, 0.0));
        n = (m / max(length(m), 0.0001)) * sign(fragCoord - center);
    } else if (q.x > q.y) {
        n = float2(sign(fragCoord.x - center.x), 0.0);
    } else {
        n = float2(0.0, sign(fragCoord.y - center.y));
    }

    // Линза: заметное увеличение по всей площади + сильное преломление на
    // фаске у кромки, чтобы содержимое под стеклом изгибалось по контуру.
    // Центр стекла не искажает фон (как в эталонной капле); к самой кромке
    // пиксели уходят к центру по нормали. refraction < 0.5, поэтому
    // отображение монотонное — буквы сжимаются/изгибаются у края, но не
    // дублируются и не заворачиваются.
    float2 uv = fragCoord - n * (slope * bevel * refraction);
    float2 clamped = clamp(uv, float2(0.0, 0.0), resolution);
    // Один точечный семпл: размытие делает штатный GPU BlurEffect в цепочке
    // RenderEffect, поэтому нет 13-точечных «призраков» букв.
    half4 base = content.eval(clamped);
    float fringe = clamp(slope * slope * slope, 0.0, 1.0) * 0.65;
    float3 rgb = float3(base.rgb);
    // В центре линзы fringe == 0: дополнительные выборки нужны только на фаске.
    if (fringe > 0.0) {
        half4 cr = content.eval(clamp(clamped + n * chromatic, float2(0.0, 0.0), resolution));
        half4 cb = content.eval(clamp(clamped - n * chromatic, float2(0.0, 0.0), resolution));
        rgb.r = mix(rgb.r, float(cr.r), fringe);
        rgb.b = mix(rgb.b, float(cb.b), fringe);
    }
    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    rgb = mix(float3(luma, luma, luma), rgb, 1.05);

    // Деликатный specular: едва заметный ободок, чуть ярче сверху.
    float2 lightDir = normalize(float2(-0.45, -0.9));
    float lit = 0.5 + 0.5 * dot(n, lightDir);
    float rim = 1.0 - smoothstep(0.0, bevel * 0.10, inside);
    float rimSharp = 1.0 - smoothstep(0.0, bevel * 0.035, inside);
    float spec = rim * rimStrength * (0.18 + 0.82 * lit) + rimSharp * 0.04 * lit;
    rgb = rgb + float3(spec, spec, spec);
    float inner = smoothstep(0.0, bevel * 0.35, inside)
        * (1.0 - smoothstep(bevel * 0.35, bevel, inside));
    float innerAdd = inner * 0.01;
    rgb = rgb + float3(innerAdd, innerAdd, innerAdd);
    return half4(rgb, 1.0);
}
"""

/**
 * «Жидкое стекло» v4: размытый и преломлённый фон (AGSL RuntimeShader на
 * Android 13+, RenderEffect blur на Android 12+), лёгкая тонировка и одна
 * тонкая скруглённая обводка без прямых «двойных» линий.
 */
@Composable
fun Modifier.v4Glass(
    radius: Dp = 28.dp,
    focused: Boolean = false,
): Modifier {
    val accent = LocalV4Accent.current
    val backdrop = LocalV4Backdrop.current
    val glassEnabled = V4Appearance.liquidGlassEnabled
    val shape = RoundedCornerShape(radius)
    var position by remember { mutableStateOf(Offset.Zero) }
    val gfx = LocalGraphicsContext.current
    val slot = remember { V4GlassSlot() }
    val glassLayer = remember(gfx, backdrop, glassEnabled) {
        if (glassEnabled && backdrop != null && Build.VERSION.SDK_INT >= 33) {
            gfx.createGraphicsLayer()
        } else {
            null
        }
    }
    // Явный T = Any? у remember: иначе тип выводится как RuntimeShader?, и R8
    // оставляет безусловный check-cast через API-outline helper, который падает
    // с NoClassDefFoundError на Android 10–12 (API 29–32) даже при null.
    val lensShader: Any? = remember<Any?>(glassLayer, glassEnabled) {
        if (glassEnabled && glassLayer != null && Build.VERSION.SDK_INT >= 33) {
            runCatching { RuntimeShader(LIQUID_GLASS_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val marginPx = with(density) { 20.dp.toPx() }
    val edgeBandPx = with(density) { 24.dp.toPx() }
    val radiusPx = with(density) { radius.toPx() }
    val blurPx = with(density) { 3.dp.toPx() }
    val bd = backdrop
    DisposableEffect(gfx, glassLayer, bd, glassEnabled) {
        slot.layer = glassLayer
        slot.shader = lensShader
        slot.density = density
        slot.layoutDirection = layoutDirection
        slot.radiusPx = radiusPx
        slot.marginPx = marginPx
        slot.edgeBandPx = edgeBandPx
        slot.blurPx = blurPx
        if (glassEnabled) {
            bd?.slots?.add(slot)
            if (bd != null) bd.revision = bd.revision + 1
        }
        onDispose {
            if (glassEnabled) {
                bd?.slots?.remove(slot)
                if (bd != null) bd.revision = bd.revision + 1
            }
            slot.recorded = false
            slot.effectKey = null
            slot.chainShader = null
            slot.chainBlur = -1f
            slot.layer = null
            if (glassLayer != null) gfx.releaseGraphicsLayer(glassLayer)
        }
    }
    return this
        .onGloballyPositioned { coords ->
            if (!glassEnabled) return@onGloballyPositioned
            val newPosition = coords.positionInRoot()
            val moved = newPosition != slot.position || coords.size != slot.size
            position = newPosition
            slot.position = newPosition
            slot.size = coords.size
            if (moved && backdrop != null) {
                backdrop.revision = backdrop.revision + 1
            }
        }
        .shadow(
            elevation = 14.dp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.32f),
            spotColor = Color.Black.copy(alpha = 0.32f),
        )
        .clip(shape)
        .drawBehind {
            val corner = CornerRadius(radiusPx, radiusPx)
            var liquid = false
            if (glassEnabled && backdrop != null) {
                try {
                    if (slot.recorded && glassLayer != null && Build.VERSION.SDK_INT >= 33) {
                        translate(left = -marginPx, top = -marginPx) {
                            drawLayer(glassLayer)
                        }
                        liquid = true
                    } else if (backdrop.fallbackReady && slot.size.width > 0) {
                        drawFallbackGlass(
                            backdrop = backdrop,
                            position = position,
                            width = slot.size.width.toFloat(),
                            height = slot.size.height.toFloat(),
                            radiusPx = radiusPx,
                            edgeBandPx = edgeBandPx,
                        )
                        liquid = true
                    }
                } catch (_: Throwable) {
                    liquid = false
                }
            }
            // Тёмная база: интерфейс остаётся таким же тёмным, стекло лишь
            // слегка подсвечивается цветом акцента («перчинка»).
            drawRoundRect(
                color = if (liquid) Color(15, 18, 24, 104) else Color(15, 18, 24, 244),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.035f),
                    0.5f to Color.White.copy(alpha = 0.01f),
                    1f to Color.Transparent,
                ),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(
                        accent.primary.copy(alpha = 0.05f),
                        accent.primary.copy(alpha = 0.015f),
                    ),
                ),
                cornerRadius = corner,
            )
            // Едва заметная скруглённая кромка без прямых линий.
            drawRoundRect(
                brush = if (focused) {
                    Brush.verticalGradient(
                        listOf(
                            accent.primary.copy(alpha = 0.42f),
                            accent.primary.copy(alpha = 0.16f),
                        ),
                    )
                } else {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.16f),
                        0.4f to Color.White.copy(alpha = 0.05f),
                        1f to Color.White.copy(alpha = 0.07f),
                    )
                },
                cornerRadius = corner,
                style = Stroke(width = if (focused) 1.1.dp.toPx() else 0.75.dp.toPx()),
            )
        }
}

/**
 * Fallback «жидкого стекла» для Android 10–12 (API 29–32), где нет AGSL
 * RuntimeShader. Рисует размытый/уменьшенный backdrop (для API 31–32 —
 * RenderEffect blur, для API 29–30 — билинейно растянутый 1/5 слой) и
 * две кольцевые зоны у кромки со сдвигом к центру: это повторяет профиль
 * линзы AGSL-шейдера (максимум у края, плавный сход к центру).
 */
private fun DrawScope.drawFallbackGlass(
    backdrop: V4Backdrop,
    position: Offset,
    width: Float,
    height: Float,
    radiusPx: Float,
    edgeBandPx: Float,
) {
    if (width <= 0f || height <= 0f) return
    val offsetX = backdrop.positionInRoot.x - position.x
    val offsetY = backdrop.positionInRoot.y - position.y
    val bsX = backdrop.blurScaleX
    val bsY = backdrop.blurScaleY
    val center = Offset(width / 2f, height / 2f)
    drawFallbackBackdrop(backdrop, offsetX, offsetY, bsX, bsY, 1f, 1f, center)

    val minSide = minOf(width, height)
    val band = minOf(edgeBandPx, minSide * 0.30f)
    val radius = minOf(radiusPx, minSide * 0.5f)
    if (band < 1f) return

    val rings = arrayOf(
        floatArrayOf(0f, 0.40f, 0.29f),
        floatArrayOf(0.40f, 0.75f, 0.085f),
    )
    for (ring in rings) {
        val insetOuter = band * ring[0]
        val insetInner = band * ring[1]
        if (width <= insetInner * 2f || height <= insetInner * 2f) continue
        val shift = band * ring[2]
        val ringPath = Path()
        val outer = roundRectPath(width, height, radius, insetOuter)
        val inner = roundRectPath(width, height, radius, insetInner)
        if (!ringPath.op(outer, inner, PathOperation.Difference)) continue
        val ringScaleX = 1f + 2f * shift / width
        val ringScaleY = 1f + 2f * shift / height
        clipPath(ringPath) {
            drawFallbackBackdrop(
                backdrop = backdrop,
                offsetX = offsetX,
                offsetY = offsetY,
                scaleX = bsX,
                scaleY = bsY,
                ringScaleX = ringScaleX,
                ringScaleY = ringScaleY,
                pivot = center,
            )
        }
    }
}

private fun DrawScope.drawFallbackBackdrop(
    backdrop: V4Backdrop,
    offsetX: Float,
    offsetY: Float,
    scaleX: Float,
    scaleY: Float,
    ringScaleX: Float,
    ringScaleY: Float,
    pivot: Offset,
) {
    val drawBlock: DrawScope.() -> Unit = {
        translate(left = offsetX, top = offsetY) {
            if (scaleX == 1f && scaleY == 1f) {
                drawLayer(backdrop.blurredLayer)
            } else {
                scale(scaleX, scaleY, pivot = Offset.Zero) {
                    drawLayer(backdrop.blurredLayer)
                }
            }
        }
    }
    if (ringScaleX == 1f && ringScaleY == 1f) {
        drawBlock()
    } else {
        scale(ringScaleX, ringScaleY, pivot = pivot) {
            drawBlock()
        }
    }
}

private fun roundRectPath(
    width: Float,
    height: Float,
    radius: Float,
    inset: Float,
): Path {
    val corner = (radius - inset).coerceAtLeast(0f)
    return Path().apply {
        addRoundRect(
            RoundRect(
                Rect(inset, inset, width - inset, height - inset),
                CornerRadius(corner, corner),
            ),
        )
    }
}





