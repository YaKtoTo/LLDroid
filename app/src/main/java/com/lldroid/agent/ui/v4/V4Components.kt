package com.lldroid.agent.ui.v4

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lldroid.agent.AppText
import com.lldroid.agent.Haptics
import androidx.activity.compose.BackHandler

/** Концентричные радиусы референса v4. */
object V4Radius {
    val Capsule = 30.dp
    val CapsuleInner = 24.dp
    val Composer = 32.dp
    val ComposerInner = 24.dp
    val Sheet = 28.dp
    val Card = 20.dp
    val Control = 16.dp
    val GroupPad = 4.dp
    val GroupRow = 16.dp
}

enum class V4Sheet { MODEL, MENU, CONTEXT }

@Composable
internal fun Modifier.v4Button(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced = LocalV4ReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) pressedScale else 1f,
        animationSpec = v4Tween(if (pressed) 85 else 190, reduced),
        label = "buttonPress",
    )
    return graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(
            interactionSource = source,
            indication = LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
}

@Composable
fun V4IconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = V4Colors.On,
    size: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .v4Button(enabled, pressedScale = 0.9f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun V4SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = V4Colors.OnVar,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 0.dp),
    )
}

@Composable
fun V4Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = V4Colors.OnFaint,
        modifier = modifier.padding(horizontal = 4.dp),
    )
}

@Composable
fun V4Group(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(V4Radius.Card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, V4Colors.LineSoft, shape)
            .padding(V4Radius.GroupPad),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
fun V4Row(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    painter: Painter? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    chevron: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.GroupRow)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(start = 8.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null || painter != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(accent.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent.primary,
                        modifier = Modifier.size(20.dp),
                    )
                } else if (painter != null) {
                    Icon(
                        painter = painter,
                        contentDescription = null,
                        tint = accent.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = V4Colors.On,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = V4Colors.OnVar,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing(this)
        if (chevron) {
            Icon(
                imageVector = V4Icons.ChevronRight,
                contentDescription = null,
                tint = V4Colors.OnFaint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun V4RadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.GroupRow)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) accent.primary.copy(alpha = 0.11f) else Color.Transparent)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leading != null) {
            leading()
        } else {
            RadioMark(selected)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = V4Colors.On,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = V4Colors.OnVar,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun RadioMark(selected: Boolean, modifier: Modifier = Modifier) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val border by animateColorAsState(
        if (selected) accent.primary else Color.White.copy(alpha = 0.28f),
        v4Tween(180, reduced),
        label = "radioBorder",
    )
    val fill by animateFloatAsState(
        if (selected) 1f else 0f, v4Tween(180, reduced), label = "radioFill",
    )
    Canvas(modifier = modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        drawCircle(
            color = accent.primary.copy(alpha = 0.14f * fill),
            radius = size.minDimension / 2f,
        )
        drawCircle(
            color = border,
            radius = size.minDimension / 2f - stroke / 2f,
            style = Stroke(width = stroke),
        )
        if (fill > 0f) {
            drawCircle(color = accent.primary, radius = size.minDimension * 0.24f * fill)
        }
    }
}

@Composable
fun V4Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val view = LocalView.current
    val offset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = v4Tween(200, reduced),
        label = "switchKnob",
    )
    val track by animateColorAsState(
        targetValue = if (checked) accent.primary else Color.White.copy(alpha = 0.16f),
        animationSpec = v4Tween(200, reduced),
        label = "switchTrack",
    )
    val knob by animateColorAsState(
        targetValue = if (checked) accent.onPrimary else Color(0xFFD5DBE5),
        animationSpec = v4Tween(200, reduced),
        label = "switchKnobColor",
    )
    val change = onCheckedChange
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(width = 56.dp, height = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (change != null) {
                    Modifier.toggleable(
                        value = checked,
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Switch,
                    ) { value ->
                        Haptics.tick(view)
                        change(value)
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 28.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(track)
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(99.dp)),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = 3.dp + offset, y = 3.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(knob),
            )
        }
    }
}

@Composable
fun V4SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val accent = LocalV4Accent.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .padding(start = 8.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(accent.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = V4Colors.On,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = V4Colors.OnVar,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        V4Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
fun V4PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    loading: Boolean = false,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(accent.primary)
            .v4Button(enabled && !loading, pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            SpinnerRing(size = 18.dp, color = accent.onPrimary, strokeWidth = 2.dp)
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent.onPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        if (loading || icon != null) Spacer(Modifier.width(9.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = accent.onPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.055f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), shape)
            .v4Button(enabled, pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = V4Colors.On,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = V4Colors.On,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4DangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(V4Colors.DangerBg)
            .border(1.dp, V4Colors.DangerBorder, shape)
            .v4Button(enabled, pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = V4Colors.DangerText,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = V4Colors.DangerText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4Field(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    mono: Boolean = false,
    password: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val shape = RoundedCornerShape(V4Radius.Control)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> accent.primary.copy(alpha = 0.55f)
            else -> Color.White.copy(alpha = 0.09f)
        },
        animationSpec = v4Tween(180, reduced),
        label = "fieldBorder",
    )
    val bg by animateColorAsState(
        targetValue = Color.White.copy(alpha = if (focused) 0.06f else 0.045f),
        animationSpec = v4Tween(180, reduced),
        label = "fieldBg",
    )
    val textStyle: TextStyle = MaterialTheme.typography.bodyMedium.copy(
        color = V4Colors.On,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        fontSize = if (mono) 14.sp else 15.sp,
        lineHeight = if (mono) 20.sp else 21.sp,
    )
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            enabled = enabled,
            readOnly = readOnly,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else maxLines,
            textStyle = textStyle,
            visualTransformation = if (password) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            cursorBrush = SolidColor(accent.primary),
            interactionSource = interaction,
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            style = textStyle.copy(color = V4Colors.OnFaint),
                            maxLines = if (singleLine) 1 else maxLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
fun V4SearchBox(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val shape = RoundedCornerShape(V4Radius.Control)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        if (focused) accent.primary.copy(alpha = 0.5f) else V4Colors.LineSoft,
        v4Tween(180, reduced),
        label = "searchBorder",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = V4Icons.Search,
            contentDescription = null,
            tint = V4Colors.OnFaint,
            modifier = Modifier.size(18.dp),
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = V4Colors.OnFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = V4Colors.On),
                cursorBrush = SolidColor(accent.primary),
                interactionSource = interaction,
            )
        }
        trailing(this)
    }
}

@Composable
fun V4Checkbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(6.dp)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(40.dp)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(shape)
                .background(if (checked) accent.primary else Color.Transparent)
                .border(2.dp, if (checked) accent.primary else Color.White.copy(alpha = 0.28f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = V4Icons.Check,
                    contentDescription = null,
                    tint = accent.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
fun V4ModelChip(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(
                if (selected) accent.primary.copy(alpha = 0.17f) else Color.White.copy(alpha = 0.045f),
            )
            .border(
                1.dp,
                if (selected) accent.primary.copy(alpha = 0.46f) else Color.White.copy(alpha = 0.08f),
                shape,
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(start = 15.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) accent.primary else V4Colors.On,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Icon(
                imageVector = V4Icons.Check,
                contentDescription = null,
                tint = accent.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun V4Segment(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.045f))
            .border(1.dp, Color.White.copy(alpha = 0.07f), shape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(V4Radius.Control))
                    .background(if (active) accent.primary.copy(alpha = 0.18f) else Color.Transparent)
                    .then(
                        if (active) {
                            Modifier.border(
                                1.dp,
                                accent.primary.copy(alpha = 0.26f),
                                RoundedCornerShape(V4Radius.Control),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clickable(role = Role.RadioButton) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        fontSize = 14.sp,
                    ),
                    color = if (active) accent.primary else V4Colors.OnVar,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun V4Dividers(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(V4Colors.LineSoft),
    )
}

@Composable
fun V4RingProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    strokeWidth: Dp = 2.6.dp,
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val animated by androidx.compose.animation.core.animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = v4Tween(350, reduced),
        label = "ring",
    )
    Canvas(modifier = modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val radius = this.size.minDimension * 0.375f
        drawCircle(
            color = accent.primary.copy(alpha = 0.24f),
            radius = radius,
            style = Stroke(width = stroke),
        )
        if (animated > 0f) {
            drawArc(
                color = accent.primary,
                startAngle = -90f,
                sweepAngle = 360f * animated,
                useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
fun SpinnerRing(
    size: Dp = 20.dp,
    color: Color? = null,
    strokeWidth: Dp = 2.6.dp,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val tint = color ?: accent.primary
    val reduced = LocalV4ReducedMotion.current
    val angle = if (reduced) null else {
        val transition = rememberInfiniteTransition(label = "spin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "spinAngle",
        )
    }
    Canvas(modifier = modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val radius = this.size.minDimension / 2f - stroke / 2f
        drawCircle(
            color = tint.copy(alpha = 0.24f),
            radius = radius,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = tint,
            startAngle = angle?.value ?: -90f,
            sweepAngle = 200f,
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
fun V4PulseDot(
    modifier: Modifier = Modifier,
    color: Color? = null,
    active: Boolean = true,
    haloSize: Dp = 16.dp,
    dotSize: Dp = 8.dp,
) {
    val accent = LocalV4Accent.current
    val tint = color ?: accent.primary
    val reduced = LocalV4ReducedMotion.current
    val pulse = if (reduced || !active) null else {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.45f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pulseAlpha",
        )
    }
    Canvas(modifier = modifier.size(haloSize)) {
        val strength = pulse?.value ?: 1f
        drawCircle(tint.copy(alpha = 0.15f * strength), radius = size.minDimension / 2f)
        drawCircle(tint, radius = dotSize.toPx() / 2f)
    }
}

@Composable
fun V4ConfirmDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = AppText.t("Отмена"),
    dangerous: Boolean = false,
) {
    val accent = LocalV4Accent.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(4, 6, 10).copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(V4Radius.Sheet))
                    .background(V4Colors.SurfaceStrong)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(V4Radius.Sheet))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(20.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = V4Colors.On,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = V4Colors.OnVar,
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val tonalShape = RoundedCornerShape(V4Radius.Control)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(tonalShape)
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), tonalShape)
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = dismissText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                            color = V4Colors.On,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(tonalShape)
                            .background(if (dangerous) Color(0xFFFFB4AE) else accent.primary)
                            .clickable(role = Role.Button, onClick = onConfirm),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = confirmText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (dangerous) V4Colors.OnError else accent.onPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun V4Page(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .v4Background(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(start = 8.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onBack != null) {
                    V4IconButton(
                        icon = V4Icons.Back,
                        contentDescription = AppText.t("Назад"),
                        onClick = onBack,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = V4Colors.On,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = if (onBack == null) 12.dp else 2.dp),
                )
                actions()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                content = content,
            )
            if (footer != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 22.dp),
                ) {
                    footer()
                }
            }
        }
    }
}

/**
 * Шторка v4: затемнение + стеклянная карточка снизу с ручкой, заголовком и
 * крестиком. Контент прокручивается, анимация открытия/закрытия уважает
 * reduced-motion.
 */
@Composable
fun V4SheetHost(
    sheet: V4Sheet?,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(V4Sheet) -> Unit,
) {
    val reduced = LocalV4ReducedMotion.current
    BackHandler(enabled = sheet != null) { onDismiss() }
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = sheet != null,
            enter = fadeIn(v4Tween(250, reduced)),
            exit = fadeOut(v4Tween(200, reduced)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(4, 6, 10).copy(alpha = 0.68f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        // Keep the last panel measured until it has fully left the screen.
        var lastSheet by remember { mutableStateOf(sheet) }
        if (sheet != null) SideEffect { lastSheet = sheet }
        AnimatedVisibility(
            visible = sheet != null,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = if (reduced) EnterTransition.None else
                slideInVertically(tween(315, easing = V4Ease)) { it },
            exit = if (reduced) ExitTransition.None else
                slideOutVertically(tween(215, easing = FastOutLinearInEasing)) { it },
            label = "v4Sheet",
        ) {
            AnimatedContent(
                targetState = sheet ?: lastSheet ?: return@AnimatedVisibility,
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomCenter,
                transitionSpec = {
                    (fadeIn(v4Tween(165, reduced)) togetherWith fadeOut(v4Tween(110, reduced)))
                        .using(null)
                },
                label = "sheetContent",
            ) { target ->
                val title = when (target) {
                    V4Sheet.MODEL -> AppText.t("Модель")
                    V4Sheet.MENU -> AppText.t("Меню")
                    V4Sheet.CONTEXT -> AppText.t("Контекст")
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val maxSheetHeight = maxHeight
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxSheetHeight)
                            .wrapContentHeight(Alignment.Top)
                            .clip(RoundedCornerShape(V4Radius.Sheet))
                            .background(V4Colors.SurfaceStrong)
                            .border(
                                1.dp,
                                V4Colors.LineSoft,
                                RoundedCornerShape(V4Radius.Sheet),
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .size(width = 36.dp, height = 4.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(Color.White.copy(alpha = 0.28f)),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = V4Colors.On,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                V4IconButton(
                                    icon = V4Icons.Close,
                                    contentDescription = AppText.t("Закрыть"),
                                    onClick = onDismiss,
                                    tint = V4Colors.OnVar,
                                    iconSize = 20.dp,
                                    modifier = Modifier.offset(x = 8.dp),
                                )
                            }
                            content(target)
                            Spacer(Modifier.height(2.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Меню из строки или кнопки открывается от нижней границы, независимо от позиции кнопки. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun V4BottomMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var mounted by remember { mutableStateOf(false) }
    if (!expanded && !mounted) return
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(expanded) {
        if (expanded) {
            mounted = true
        } else {
            state.hide()
            mounted = false
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = state,
        containerColor = V4Colors.SurfaceStrong,
        contentColor = V4Colors.On,
        shape = RoundedCornerShape(topStart = V4Radius.Sheet, topEnd = V4Radius.Sheet),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 12.dp),
            content = content,
        )
    }
}

@Composable
fun V4OkValue(text: String, modifier: Modifier = Modifier) {
    val accent = LocalV4Accent.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(accent.primary),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = accent.primary,
            maxLines = 1,
        )
    }
}

@Composable
fun V4Card(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(V4Radius.Card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, V4Colors.LineSoft, shape)
            .padding(16.dp),
        content = content,
    )
}

@Composable
fun V4GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = V4Radius.Card,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.v4Glass(radius = radius),
        content = content,
    )
}


