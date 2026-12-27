package com.lldroid.agent.ui.v4

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * UI v4 (docs/assets/ui-concepts/v4/index.html): тёмная M3-тема с системным
 * акцентом, матовым стеклом на плавающих слоях и концентричными радиусами.
 */

enum class V4Accent(
    val id: String,
    val label: String,
    val primary: Color,
    val onPrimary: Color,
    val bubbleBg: Color,
    val bubbleText: Color,
) {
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

    companion object {
        fun fromId(id: String?): V4Accent = entries.firstOrNull { it.id == id } ?: BLUE
    }
}

/** Хранилище настроек именно v4-оформления (акцент), отдельно от SettingsManager. */
object V4Appearance {
    private const val PREFS_NAME = "lldroid_v4_ui"
    private const val KEY_ACCENT = "accent"
    private var prefs: SharedPreferences? = null

    var accent by mutableStateOf(V4Accent.BLUE)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        accent = V4Accent.fromId(p.getString(KEY_ACCENT, V4Accent.BLUE.id))
    }

    fun select(value: V4Accent) {
        accent = value
        try {
            prefs?.edit()?.putString(KEY_ACCENT, value.id)?.apply()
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

val LocalV4Accent = compositionLocalOf { V4Accent.BLUE }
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
    val accent = V4Appearance.accent
    val reduced = rememberReducedMotion()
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
class V4Backdrop internal constructor(
    internal val layer: GraphicsLayer,
    internal val blurredLayer: GraphicsLayer,
) {
    internal var positionInRoot: Offset = Offset.Zero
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
    val layoutDirection = LocalLayoutDirection.current
    val blurPx = with(density) { 7.dp.toPx() }
    return this
        .onGloballyPositioned { coords ->
            backdrop.positionInRoot = coords.positionInRoot()
        }
        .drawWithContent {
            if (Build.VERSION.SDK_INT >= 31) {
                val width = size.width.toInt().coerceAtLeast(1)
                val height = size.height.toInt().coerceAtLeast(1)
                try {
                    val layerSize = IntSize(width, height)
                    backdrop.layer.record(density, layoutDirection, layerSize) {
                        this@drawWithContent.drawContent()
                    }
                    backdrop.blurredLayer.renderEffect =
                        BlurEffect(blurPx, blurPx, TileMode.Clamp)
                    backdrop.blurredLayer.record(density, layoutDirection, layerSize) {
                        drawLayer(backdrop.layer)
                    }
                    drawLayer(backdrop.layer)
                } catch (_: Throwable) {
                    drawContent()
                }
            } else {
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
uniform float blurRadius;

half4 blurSample(float2 p) {
    float2 c = clamp(p, float2(0.0, 0.0), resolution);
    float r = blurRadius;
    float d = r * 0.7071;
    half4 acc = content.eval(c) * 0.20;
    acc += content.eval(clamp(c + float2(r, 0.0), float2(0.0, 0.0), resolution)) * 0.08;
    acc += content.eval(clamp(c - float2(r, 0.0), float2(0.0, 0.0), resolution)) * 0.08;
    acc += content.eval(clamp(c + float2(0.0, r), float2(0.0, 0.0), resolution)) * 0.08;
    acc += content.eval(clamp(c - float2(0.0, r), float2(0.0, 0.0), resolution)) * 0.08;
    acc += content.eval(clamp(c + float2(d, d), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c + float2(-d, d), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c + float2(d, -d), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c + float2(-d, -d), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c + float2(r * 0.45, 0.0), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c - float2(r * 0.45, 0.0), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c + float2(0.0, r * 0.45), float2(0.0, 0.0), resolution)) * 0.06;
    acc += content.eval(clamp(c - float2(0.0, r * 0.45), float2(0.0, 0.0), resolution)) * 0.06;
    return acc;
}

half4 main(float2 fragCoord) {
    float2 center = elementOrigin + elementSize * 0.5;
    float2 halfSize = elementSize * 0.5;
    float2 q = abs(fragCoord - center) - (halfSize - float2(cornerRadius, cornerRadius));
    float sdf = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - cornerRadius;
    float inside = max(-sdf, 0.0);
    float band = 1.0 - smoothstep(0.0, edgeBand, inside);
    float strength = band * band * band;

    float2 n;
    if (q.x > 0.0 || q.y > 0.0) {
        float2 m = max(q, float2(0.0, 0.0));
        n = (m / max(length(m), 0.0001)) * sign(fragCoord - center);
    } else if (q.x > q.y) {
        n = float2(sign(fragCoord.x - center.x), 0.0);
    } else {
        n = float2(0.0, sign(fragCoord.y - center.y));
    }

    // Капля-линза: лёгкое увеличение по всей площади + сильное преломление у кромки,
    // чтобы прямоугольники и текст под стеклом заметно искажались.
    float2 uv = center + (fragCoord - center) * 0.91;
    uv = uv - n * (strength * edgeBand * refraction);
    float2 clamped = clamp(uv, float2(0.0, 0.0), resolution);
    float ca = chromatic * band * band;
    half4 base = blurSample(clamped);
    half4 cr = content.eval(clamp(clamped + n * ca, float2(0.0, 0.0), resolution));
    half4 cb = content.eval(clamp(clamped - n * ca, float2(0.0, 0.0), resolution));
    float edgeMix = 0.55 * band * band;
    float3 rgb = float3(
        mix(base.r, cr.r, edgeMix),
        base.g,
        mix(base.b, cb.b, edgeMix),
    );
    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    rgb = mix(float3(luma, luma, luma), rgb, 1.18);

    float rim = 1.0 - smoothstep(0.0, edgeBand * 0.22, inside);
    float topness = 1.0 - clamp((fragCoord.y - (center.y - halfSize.y)) / max(elementSize.y, 1.0), 0.0, 1.0);
    rgb += rim * rimStrength * (0.35 + 0.65 * topness);
    float inner = smoothstep(edgeBand * 0.06, edgeBand * 0.22, inside)
        * (1.0 - smoothstep(edgeBand * 0.22, edgeBand * 0.5, inside));
    rgb *= 1.0 - inner * 0.12;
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
    val shape = RoundedCornerShape(radius)
    var position by remember { mutableStateOf(Offset.Zero) }
    val gfx = LocalGraphicsContext.current
    val glassLayer = remember(gfx) { gfx.createGraphicsLayer() }
    DisposableEffect(gfx, glassLayer) {
        onDispose { gfx.releaseGraphicsLayer(glassLayer) }
    }
    val lensShader = remember {
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching { RuntimeShader(LIQUID_GLASS_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val marginPx = with(density) { 32.dp.toPx() }
    val edgeBandPx = with(density) { 28.dp.toPx() }
    val radiusPx = with(density) { radius.toPx() }
    return this
        .onGloballyPositioned { coords -> position = coords.positionInRoot() }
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
            if (backdrop != null && Build.VERSION.SDK_INT >= 31) {
                try {
                    if (backdrop.layer.size.width > 0) {
                        if (lensShader != null && Build.VERSION.SDK_INT >= 33) {
                            val w = size.width
                            val h = size.height
                            val lw = (w + marginPx * 2f).toInt().coerceAtLeast(1)
                            val lh = (h + marginPx * 2f).toInt().coerceAtLeast(1)
                            lensShader.setFloatUniform("resolution", lw.toFloat(), lh.toFloat())
                            lensShader.setFloatUniform("elementOrigin", marginPx, marginPx)
                            lensShader.setFloatUniform("elementSize", w, h)
                            lensShader.setFloatUniform("cornerRadius", radiusPx)
                            lensShader.setFloatUniform("edgeBand", edgeBandPx)
                            lensShader.setFloatUniform("refraction", 0.85f)
                            lensShader.setFloatUniform("chromatic", 2.4f)
                            lensShader.setFloatUniform("rimStrength", 0.24f)
                            lensShader.setFloatUniform(
                                "blurRadius",
                                with(density) { 12.dp.toPx() },
                            )
                            glassLayer.renderEffect = RenderEffect
                                .createRuntimeShaderEffect(lensShader, "content")
                                .asComposeRenderEffect()
                            glassLayer.record(density, layoutDirection, IntSize(lw, lh)) {
                                translate(
                                    left = backdrop.positionInRoot.x - position.x - marginPx,
                                    top = backdrop.positionInRoot.y - position.y - marginPx,
                                ) {
                                    drawLayer(backdrop.layer)
                                }
                            }
                            translate(left = -marginPx, top = -marginPx) {
                                drawLayer(glassLayer)
                            }
                            liquid = true
                        } else {
                            translate(
                                left = backdrop.positionInRoot.x - position.x,
                                top = backdrop.positionInRoot.y - position.y,
                            ) {
                                drawLayer(backdrop.blurredLayer)
                            }
                            liquid = true
                        }
                    }
                } catch (_: Throwable) {
                    liquid = false
                }
            }
            // Лёгкая тонировка, чтобы текст под стеклом читался, но просвечивал.
            drawRoundRect(
                color = if (liquid) Color(17, 21, 28, 96) else Color(17, 21, 28, 244),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.065f),
                    0.45f to Color.White.copy(alpha = 0.02f),
                    1f to Color.White.copy(alpha = 0.008f),
                ),
                cornerRadius = corner,
            )
            // Цвет стекла: акцентная тонировка, как у цветного «жидкого стекла».
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(
                        accent.primary.copy(alpha = 0.16f),
                        accent.primary.copy(alpha = 0.08f),
                    ),
                ),
                cornerRadius = corner,
            )
            if (focused) {
                drawRoundRect(
                    color = accent.primary.copy(alpha = 0.38f),
                    cornerRadius = corner,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
}
