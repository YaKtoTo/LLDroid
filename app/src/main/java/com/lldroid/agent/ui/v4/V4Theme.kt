package com.lldroid.agent.ui.v4

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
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
 * Матовое стекло v4: многослойная полупрозрачная заливка (белый блик +
 * акцентная тонировка + тёмная база), внутренняя обводка и верхний specular.
 * Полноценный backdrop-blur в Compose без внешних библиотек недоступен,
 * поэтому матовость передаётся слоями прозрачности и подсветки как в макете.
 */
@Composable
fun Modifier.v4Glass(
    radius: Dp = 28.dp,
    focused: Boolean = false,
): Modifier {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(radius)
    return this
        .shadow(
            elevation = 18.dp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.42f),
            spotColor = Color.Black.copy(alpha = 0.42f),
        )
        .clip(shape)
        .drawBehind {
            val corner = CornerRadius(radius.toPx(), radius.toPx())
            drawRoundRect(
                // Без настоящего blur полупрозрачность 60% пропускала текст чата
                // сквозь шторки и композер; почти непрозрачная база + блик дают
                // читаемое «матовое стекло».
                color = Color(17, 21, 28, 252),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.11f),
                    0.42f to Color.White.copy(alpha = 0.04f),
                    1f to Color.White.copy(alpha = 0.02f),
                ),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(
                        accent.primary.copy(alpha = 0.10f),
                        accent.primary.copy(alpha = 0.05f),
                    ),
                ),
                cornerRadius = corner,
            )
            if (focused) {
                drawRoundRect(
                    color = accent.primary.copy(alpha = 0.62f),
                    cornerRadius = corner,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            } else {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.14f),
                    cornerRadius = corner,
                    style = Stroke(width = 1.dp.toPx()),
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.28f),
                    start = Offset(radius.toPx(), 0.75.dp.toPx()),
                    end = Offset(size.width - radius.toPx(), 0.75.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.06f),
                    start = Offset(radius.toPx(), size.height - 0.75.dp.toPx()),
                    end = Offset(size.width - radius.toPx(), size.height - 0.75.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        }
}
