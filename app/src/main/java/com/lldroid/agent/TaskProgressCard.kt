package com.lldroid.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Карточка «Выполняю задачу»: прогресс-бар, таймер, чек-лист шагов
 * (галочка/спиннер/кружок/крестик) и подпись «Следом: …».
 *
 * @param progress состояние из [TaskProgress] / [TaskProgressReducer].
 * @param nowMs текущее время для таймера; null — встроенный тикер, пока run идёт.
 * @param title заголовок карточки; null — по состоянию run/шагов.
 * @param onStepClick callback нажатия на шаг (null — шаги не кликабельны).
 * @param onToggleExpanded callback сворачивания/разворачивания списка шагов.
 * @param initiallyExpanded начальное состояние раскрытия.
 * @param reducedMotion отключать длительные анимации (0 мс / статичный спиннер).
 */
@Composable
fun TaskProgressCard(
    progress: TaskProgress,
    modifier: Modifier = Modifier,
    nowMs: Long? = null,
    title: String? = null,
    onStepClick: ((TodoStep) -> Unit)? = null,
    onToggleExpanded: ((Boolean) -> Unit)? = null,
    initiallyExpanded: Boolean = true,
    reducedMotion: Boolean = false,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val liveNow by produceState(
        initialValue = progress.finishedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
        key1 = progress.running,
        key2 = progress.startedAtMs,
        key3 = progress.finishedAtMs,
    ) {
        if (progress.running) {
            while (true) {
                value = System.currentTimeMillis()
                delay(250L)
            }
        } else {
            value = progress.finishedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        }
    }
    val clockMs = nowMs ?: liveNow
    val header = title ?: when {
        progress.running -> AppText.t("Выполняю задачу")
        progress.failedCount > 0 || progress.runFailed -> AppText.t("Задача остановлена")
        progress.allDone -> AppText.t("Задача выполнена")
        else -> AppText.t("Выполняю задачу")
    }
    val targetProgress = progress.progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 420,
            easing = FastOutSlowInEasing,
        ),
        label = "taskProgress",
    )
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
        label = "taskProgressArrow",
    )
    val progressColor by animateColorAsState(
        targetValue = if (!progress.running && (progress.failedCount > 0 || progress.runFailed)) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 280),
        label = "taskProgressColor",
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable {
                        expanded = !expanded
                        onToggleExpanded?.invoke(expanded)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            if (!progress.running && (progress.failedCount > 0 || progress.runFailed)) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (!progress.running && (progress.failedCount > 0 || progress.runFailed)) {
                            Icons.Default.Close
                        } else {
                            Icons.Default.Check
                        },
                        contentDescription = null,
                        tint = if (!progress.running && (progress.failedCount > 0 || progress.runFailed)) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = header,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (progress.hasSteps) {
                        Text(
                            text = AppText.f(
                                "{0} из {1} шагов",
                                progress.doneCount,
                                progress.total,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = progress.formattedElapsed(clockMs),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = AppText.t(
                        if (expanded) "Свернуть шаги" else "Развернуть шаги",
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(arrowRotation),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(50)),
                color = progressColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(
                    animationSpec = tween(if (reducedMotion) 0 else 240),
                ) + fadeIn(tween(if (reducedMotion) 0 else 180)),
                exit = shrinkVertically(
                    animationSpec = tween(if (reducedMotion) 0 else 200),
                ) + fadeOut(tween(if (reducedMotion) 0 else 140)),
            ) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    progress.steps.forEach { step ->
                        TaskStepRow(
                            step = step,
                            running = progress.running,
                            reducedMotion = reducedMotion,
                            onClick = onStepClick?.let { callback -> { callback(step) } },
                        )
                    }
                    val nextTitle = progress.nextStep?.title
                    AnimatedVisibility(
                        visible = nextTitle != null,
                        enter = fadeIn(tween(if (reducedMotion) 0 else 180)),
                        exit = fadeOut(tween(if (reducedMotion) 0 else 120)),
                    ) {
                        Text(
                            text = AppText.f("Следом: {0}", nextTitle.orEmpty()),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskStepRow(
    step: TodoStep,
    running: Boolean,
    reducedMotion: Boolean,
    onClick: (() -> Unit)?,
) {
    val titleColor by animateColorAsState(
        targetValue = when (step.status) {
            TodoStatus.DONE -> MaterialTheme.colorScheme.onSurfaceVariant
            TodoStatus.FAILED -> MaterialTheme.colorScheme.error
            TodoStatus.ACTIVE -> MaterialTheme.colorScheme.onSurface
            TodoStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
        label = "taskStepTitleColor",
    )
    val baseModifier = Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.small)
    val modifier = if (onClick != null) {
        baseModifier.clickable(onClick = onClick)
    } else {
        baseModifier
    }
    Row(
        modifier = modifier.padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Crossfade(
            targetState = step.status,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
            label = "taskStepIcon",
        ) { status ->
            when (status) {
                TodoStatus.ACTIVE -> {
                    if (running) {
                        TaskStepSpinner(
                            color = MaterialTheme.colorScheme.primary,
                            reducedMotion = reducedMotion,
                        )
                    } else {
                        StepBadge(
                            container = MaterialTheme.colorScheme.surfaceVariant,
                            border = MaterialTheme.colorScheme.outlineVariant,
                            content = null,
                            reducedMotion = reducedMotion,
                            contentIcon = null,
                        )
                    }
                }
                TodoStatus.DONE -> StepBadge(
                    container = MaterialTheme.colorScheme.primary,
                    border = MaterialTheme.colorScheme.primary,
                    content = MaterialTheme.colorScheme.onPrimary,
                    reducedMotion = reducedMotion,
                    contentIcon = Icons.Default.Check,
                )
                TodoStatus.FAILED -> StepBadge(
                    container = MaterialTheme.colorScheme.errorContainer,
                    border = MaterialTheme.colorScheme.error,
                    content = MaterialTheme.colorScheme.onErrorContainer,
                    reducedMotion = reducedMotion,
                    contentIcon = Icons.Default.Close,
                )
                TodoStatus.PENDING -> StepBadge(
                    container = Color.Transparent,
                    border = MaterialTheme.colorScheme.outlineVariant,
                    content = MaterialTheme.colorScheme.onSurfaceVariant,
                    reducedMotion = reducedMotion,
                    contentIcon = null,
                )
            }
        }
        Text(
            text = step.title,
            style = MaterialTheme.typography.bodyMedium,
            color = titleColor,
            textDecoration = if (step.status == TodoStatus.DONE) {
                TextDecoration.LineThrough
            } else {
                TextDecoration.None
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StepBadge(
    container: Color,
    border: Color,
    content: Color?,
    reducedMotion: Boolean,
    contentIcon: androidx.compose.ui.graphics.vector.ImageVector?,
) {
    val bg by animateColorAsState(
        targetValue = container,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "taskStepBadgeBg",
    )
    val stroke by animateColorAsState(
        targetValue = border,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "taskStepBadgeBorder",
    )
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.5.dp, stroke, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (contentIcon != null && content != null) {
            Icon(
                imageVector = contentIcon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

@Composable
private fun TaskStepSpinner(
    color: Color,
    reducedMotion: Boolean,
) {
    val transition = rememberInfiniteTransition(label = "taskStepSpinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
        ),
        label = "taskStepSpinnerAngle",
    )
    val rotation = if (reducedMotion) 0f else angle
    Box(
        modifier = Modifier
            .size(20.dp)
            .rotate(rotation),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val strokeWidth = 2.2.dp.toPx()
            val inset = strokeWidth / 2f
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - strokeWidth, size.height - strokeWidth),
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
        }
    }
}
