package com.lldroid.agent.ui.v4

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lldroid.agent.AgentManager
import com.lldroid.agent.AgentSession
import com.lldroid.agent.AppText
import com.lldroid.agent.ChatMessage
import com.lldroid.agent.ChatPart
import com.lldroid.agent.ContextCheckpoint
import com.lldroid.agent.QueuedMessage
import com.lldroid.agent.RunCheckpoint
import com.lldroid.agent.TerminalStore
import kotlinx.coroutines.delay

private enum class V4StepState { DONE, ACTIVE, WAITING }

private data class V4RunStep(
    val title: String,
    val sub: String,
    val state: V4StepState,
    val detail: String? = null,
    val terminalId: String? = null,
)

private fun lastLine(text: String): String =
    text.replace("\r", "")
        .split('\n')
        .map { it.trim() }
        .lastOrNull { it.isNotEmpty() }
        .orEmpty()

private fun buildRunSteps(
    activeMsg: ChatMessage?,
    queue: List<QueuedMessage>,
    taskHint: String,
): List<V4RunStep> {
    data class Entry(
        val title: String,
        val sub: String,
        val detail: String?,
        val terminalId: String? = null,
        val isTool: Boolean = false,
    )

    val entries = ArrayList<Entry>()
    activeMsg?.parts?.forEach { part ->
        when (part) {
            is ChatPart.Thinking -> {
                val text = part.text.trim()
                if (text.isNotEmpty()) {
                    entries += Entry(
                        title = AppText.t("Размышляю"),
                        sub = lastLine(text).take(90),
                        detail = text,
                    )
                }
            }
            is ChatPart.Tool -> {
                val card = part.card
                val detail = card.detail.trim()
                entries += Entry(
                    title = AppText.toolKind(card.title),
                    sub = detail.replace('\n', ' ').take(90).ifBlank { card.title.take(90) },
                    detail = card.title + if (detail.isNotEmpty()) "\n$detail" else "",
                    terminalId = card.terminalId,
                    isTool = true,
                )
            }
            is ChatPart.Text -> {
                val text = part.text.trim()
                if (text.isNotEmpty()) {
                    entries += Entry(
                        title = AppText.t("Пишу ответ"),
                        sub = lastLine(text).take(90),
                        detail = text,
                    )
                }
            }
            is ChatPart.AttachmentPart -> Unit
        }
    }
    if (entries.isEmpty()) {
        entries += Entry(
            title = AppText.t("Начинаю задачу"),
            sub = taskHint.replace('\n', ' ').trim().take(90),
            detail = null,
        )
    }

    val steps = ArrayList<V4RunStep>()
    val lastIndex = entries.lastIndex
    val lastIsTool = entries.lastOrNull()?.isTool == true
    entries.forEachIndexed { idx, entry ->
        val state = when {
            idx < lastIndex -> V4StepState.DONE
            // Последний инструмент уже выполнен, а run продолжается — ждём
            // следующего шага модели и показываем его активным.
            lastIsTool && idx == lastIndex -> V4StepState.DONE
            else -> V4StepState.ACTIVE
        }
        steps += V4RunStep(
            title = entry.title,
            sub = entry.sub,
            state = state,
            detail = entry.detail,
            terminalId = entry.terminalId,
        )
    }
    if (lastIsTool) {
        steps += V4RunStep(
            title = AppText.t("Обдумываю результат"),
            sub = AppText.t("Следующий шаг"),
            state = V4StepState.ACTIVE,
        )
    }
    queue.forEach { item ->
        steps += V4RunStep(
            title = item.text.replace('\n', ' ').trim().take(80),
            sub = AppText.t("Ожидает"),
            state = V4StepState.WAITING,
        )
    }
    // Если все уже DONE (не должно случаться во время run), активным оставляем шаг ожидания.
    if (steps.none { it.state == V4StepState.ACTIVE }) {
        steps += V4RunStep(
            title = AppText.t("Продолжаю"),
            sub = AppText.t("Следующий шаг"),
            state = V4StepState.ACTIVE,
        )
    }
    return steps
}

private fun formatElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val minutes = safe / 60
    val rest = safe % 60
    return "$minutes:${rest.toString().padStart(2, '0')}"
}

@Composable
fun V4RunCard(
    activeMsg: ChatMessage?,
    taskHint: String,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val queue = AgentSession.queue
    val steps = remember(activeMsg?.id, activeMsg?.parts, queue.toList(), taskHint, AppText.language) {
        buildRunSteps(activeMsg, queue.toList(), taskHint)
    }
    var expandedStep by remember(activeMsg?.id) { mutableIntStateOf(-1) }
    val doneCount = steps.count { it.state == V4StepState.DONE }
    val activeIndex = steps.indexOfFirst { it.state == V4StepState.ACTIVE }
    val total = steps.size.coerceAtLeast(1)
    val stepNo = (if (activeIndex >= 0) activeIndex + 1 else doneCount + 1).coerceIn(1, total)
    val targetProgress = ((doneCount + if (activeIndex >= 0) 0.5f else 0f) / total)
        .coerceIn(0f, 1f)
    val progress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = v4Tween(350, reduced),
        label = "runProgress",
    )
    val runKey = activeMsg?.id ?: -1L
    val startedAt = remember(runKey) { System.currentTimeMillis() }
    val elapsed by produceState(initialValue = 0L, key1 = runKey) {
        while (true) {
            value = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0L)
            delay(500)
        }
    }

    val shape = RoundedCornerShape(V4Radius.Card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, V4Colors.LineSoft, shape)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = AppText.t("Выполняю задачу"),
                    style = MaterialTheme.typography.titleMedium,
                    color = V4Colors.On,
                )
                Text(
                    text = AppText.f(
                        "Шаг {0} из {1} · {2}",
                        stepNo,
                        total,
                        formatElapsed(elapsed),
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = V4Colors.OnVar,
                )
            }
            Row(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(accent.primary.copy(alpha = 0.13f))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                V4PulseDot(haloSize = 12.dp, dotSize = 6.dp)
                Text(
                    text = AppText.t("Идёт"),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.5.sp,
                    ),
                    color = accent.primary,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(Color.White.copy(alpha = 0.09f)),
        ) {
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(99.dp))
                        .background(accent.primary),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            steps.forEachIndexed { index, step ->
                val expanded = expandedStep == index
                val hasDetail = !step.detail.isNullOrBlank() || step.terminalId != null
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .then(
                            if (hasDetail) {
                                Modifier.clickable {
                                    expandedStep = if (expanded) -1 else index
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(vertical = 1.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier.size(20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = step.state,
                                transitionSpec = {
                                    (fadeIn(v4Tween(180, reduced)) + scaleIn(
                                        initialScale = 0.6f,
                                        animationSpec = v4Tween(180, reduced),
                                    )) togetherWith (fadeOut(v4Tween(120, reduced)) + scaleOut(
                                        targetScale = 0.6f,
                                        animationSpec = v4Tween(120, reduced),
                                    ))
                                },
                                label = "stepIcon",
                            ) { state ->
                                when (state) {
                                    V4StepState.DONE -> Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(accent.primary.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = V4Icons.Check,
                                            contentDescription = AppText.t("Готово"),
                                            tint = accent.primary,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                    V4StepState.ACTIVE -> SpinnerRing(
                                        size = 20.dp,
                                        strokeWidth = 2.2.dp,
                                    )
                                    V4StepState.WAITING -> Canvas(modifier = Modifier.size(20.dp)) {
                                        drawCircle(
                                            color = Color.White.copy(alpha = 0.20f),
                                            radius = size.minDimension / 2f - 1.dp.toPx(),
                                            style = Stroke(width = 2.dp.toPx()),
                                        )
                                    }
                                }
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = step.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.5.sp,
                                    lineHeight = 20.sp,
                                ),
                                color = if (step.state == V4StepState.ACTIVE) {
                                    accent.primary
                                } else {
                                    V4Colors.On
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (step.sub.isNotBlank()) {
                                Text(
                                    text = step.sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = V4Colors.OnVar,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (hasDetail) {
                            Icon(
                                imageVector = if (expanded) V4Icons.ChevronDown else V4Icons.ChevronRight,
                                contentDescription = null,
                                tint = V4Colors.OnFaint,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp),
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically(v4Tween(200, reduced)) +
                            fadeIn(v4Tween(180, reduced)),
                        exit = shrinkVertically(v4Tween(160, reduced)) +
                            fadeOut(v4Tween(120, reduced)),
                    ) {
                        Column(
                            modifier = Modifier.padding(start = 32.dp, top = 6.dp, bottom = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val detail = step.detail
                            if (!detail.isNullOrBlank()) {
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                    ),
                                    color = V4Colors.OnVar,
                                )
                            }
                            val terminalId = step.terminalId
                            if (!terminalId.isNullOrBlank()) {
                                TextButton(onClick = { TerminalStore.requestOpen(terminalId) }) {
                                    Text(AppText.t("Открыть терминал"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun V4QueueRow(
    agentManager: AgentManager,
    modifier: Modifier = Modifier,
) {
    val queue = AgentSession.queue
    if (queue.isEmpty()) return
    val isRunning = AgentSession.isRunning
    val reduced = LocalV4ReducedMotion.current
    var expanded by remember { mutableIntStateOf(0) }
    val first = queue.first()
    val shape = RoundedCornerShape(V4Radius.Control)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(Color.White.copy(alpha = 0.028f))
                .border(1.dp, V4Colors.LineSoft, shape)
                .clickable { expanded = if (expanded == 0) 1 else 0 }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = V4Icons.Clock,
                contentDescription = null,
                tint = V4Colors.OnFaint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = buildString {
                    append(AppText.t("Следом: "))
                    append(first.text.replace('\n', ' ').trim())
                    if (queue.size > 1) {
                        append(" · ")
                        append(AppText.f("ещё {0}", queue.size - 1))
                    }
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                color = V4Colors.OnVar,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded != 0) V4Icons.ChevronDown else V4Icons.ChevronRight,
                contentDescription = null,
                tint = V4Colors.OnFaint,
                modifier = Modifier.size(16.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded != 0,
            enter = expandVertically(v4Tween(200, reduced)) + fadeIn(v4Tween(180, reduced)),
            exit = shrinkVertically(v4Tween(160, reduced)) + fadeOut(v4Tween(120, reduced)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(V4Radius.Card))
                    .background(V4Colors.Surface)
                    .border(1.dp, V4Colors.LineSoft, RoundedCornerShape(V4Radius.Card))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = AppText.f("В очереди: {0}", queue.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = V4Colors.On,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isRunning) {
                        TextButton(onClick = { agentManager.startQueue() }) {
                            Text(AppText.t("Отправить"))
                        }
                    }
                    TextButton(onClick = { AgentSession.clearQueue() }) {
                        Text(AppText.t("Очистить"))
                    }
                }
                queue.take(6).forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.text.replace('\n', ' ').trim().take(90),
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnVar,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = { agentManager.sendQueuedNow(item.id) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 6.dp,
                            ),
                        ) {
                            Text(AppText.t("Сейчас"), style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(
                            onClick = { AgentSession.removeQueued(item.id) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 6.dp,
                            ),
                        ) {
                            Text("×", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                if (queue.size > 6) {
                    Text(
                        text = AppText.f("ещё {0}", queue.size - 6),
                        style = MaterialTheme.typography.labelSmall,
                        color = V4Colors.OnFaint,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** Чекпойнт контекста: только заголовок и текст (без id/метаданных). */
@Composable
fun V4CheckpointCard(
    checkpoint: ContextCheckpoint,
    modifier: Modifier = Modifier,
    full: Boolean = false,
) {
    val shape = RoundedCornerShape(V4Radius.Card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.045f))
            .border(1.dp, Color.White.copy(alpha = 0.075f), shape)
            .padding(16.dp),
    ) {
        Text(
            text = AppText.t("Чекпойнт"),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = V4Colors.On,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = checkpoint.summary.trim(),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 21.5.sp),
            color = V4Colors.OnVar,
            maxLines = if (full) Int.MAX_VALUE else 6,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4StoppedNote(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .clip(shape)
            .background(V4Colors.DangerBg)
            .border(1.dp, V4Colors.DangerBorder, shape)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = V4Icons.Stop,
            contentDescription = null,
            tint = V4Colors.DangerText,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = AppText.t("Выполнение остановлено"),
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 13.5.sp,
            ),
            color = V4Colors.DangerText,
        )
    }
}

@Composable
fun V4RunResumeCard(
    checkpoint: RunCheckpoint,
    onDismiss: () -> Unit,
    onResume: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.Card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.primary.copy(alpha = 0.07f))
            .border(1.dp, accent.primary.copy(alpha = 0.20f), shape)
            .padding(14.dp),
    ) {
        Text(
            text = AppText.t("Задача была прервана"),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = V4Colors.On,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = checkpoint.task.replace('\n', ' ').trim().take(140),
            style = MaterialTheme.typography.bodySmall,
            color = V4Colors.OnVar,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text(AppText.t("Удалить"), color = V4Colors.OnVar)
            }
            TextButton(onClick = onResume) {
                Text(AppText.t("Продолжить с места остановки"))
            }
        }
    }
}


