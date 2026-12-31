package com.lldroid.agent.ui.v4

import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.LaunchedEffect
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lldroid.agent.AgentSession
import com.lldroid.agent.AppText
import com.lldroid.agent.LlmApi
import com.lldroid.agent.ModelSupport
import com.lldroid.agent.ProviderConfig
import com.lldroid.agent.ReasoningLevel
import com.lldroid.agent.SettingsManager
import kotlinx.coroutines.launch

private fun modelCountLabel(count: Int): String = when (count) {
    0 -> AppText.t("модели не загружены")
    else -> v4CountLabel(
        count,
        ruOne = "модель",
        ruFew = "модели",
        ruMany = "моделей",
        enOne = "model",
        enMany = "models",
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun V4ModelSheetContent(
    provider: ProviderConfig,
    model: String,
    reasoning: ReasoningLevel,
    onSelectModel: (String) -> Unit,
    onSelectProviderModel: (ProviderConfig, String) -> Unit,
    onReasoningChange: (ReasoningLevel) -> Unit,
) {
    val accent = LocalV4Accent.current
    val reducedMotion = LocalV4ReducedMotion.current
    val scope = rememberCoroutineScope()
    val allProviders = remember(provider.id) {
        SettingsManager.providers().filter {
            it.id != provider.id && SettingsManager.isProviderConfigured(it)
        }
    }
    var currentModels by remember(provider.id) { mutableStateOf(SettingsManager.models(provider.id)) }
    var reasoningOptions by remember(provider.id, model) {
        mutableStateOf(SettingsManager.reasoningOptions(provider, model))
    }
    var loadingCurrent by remember(provider.id) { mutableStateOf(false) }
    var currentError by remember(provider.id) { mutableStateOf("") }
    var otherModels by remember(provider.id) {
        mutableStateOf(
            allProviders.associate { it.id to SettingsManager.models(it.id) },
        )
    }
    var expandedId by remember(provider.id) { mutableStateOf<String?>(null) }
    var loadingOtherId by remember(provider.id) { mutableStateOf<String?>(null) }
    var otherErrors by remember(provider.id) { mutableStateOf<Map<String, String>>(emptyMap()) }

    suspend fun fetchModels(target: ProviderConfig): List<String> {
        val key = SettingsManager.apiKey(target)
        if (key.isBlank() && target.builtIn) {
            throw IllegalStateException(AppText.t("Ключ не задан"))
        }
        return LlmApi.listModels(target, key)
    }

    fun loadCurrent() {
        if (loadingCurrent) return
        loadingCurrent = true
        currentError = ""
        scope.launch {
            try {
                val list = fetchModels(provider)
                if (list.isEmpty()) {
                    currentError = AppText.t("Провайдер не вернул моделей")
                } else {
                    SettingsManager.setModels(provider.id, list)
                    currentModels = SettingsManager.models(provider.id)
                    reasoningOptions = SettingsManager.reasoningOptions(provider, model)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                currentError = e.message ?: AppText.t("Не удалось загрузить модели")
            } finally {
                loadingCurrent = false
            }
        }
    }

    fun loadOther(target: ProviderConfig) {
        if (loadingOtherId != null) return
        loadingOtherId = target.id
        otherErrors = otherErrors - target.id
        scope.launch {
            try {
                val list = fetchModels(target)
                if (list.isEmpty()) {
                    otherErrors = otherErrors + (target.id to AppText.t("Провайдер не вернул моделей"))
                } else {
                    SettingsManager.setModels(target.id, list)
                    otherModels = otherModels + (target.id to SettingsManager.models(target.id))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                otherErrors = otherErrors + (
                    target.id to (e.message ?: AppText.t("Не удалось загрузить модели"))
                )
            } finally {
                loadingOtherId = null
            }
        }
    }

    // Текущий провайдер: только его модели.
    val currentList = buildList {
        if (model.isNotBlank() && model !in currentModels) add(model)
        addAll(currentModels.distinct())
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            V4SectionLabel(AppText.f("Модели {0}", provider.label))
            if (currentList.isEmpty()) {
                V4Caption(
                    if (loadingCurrent) {
                        AppText.t("Загрузка…")
                    } else {
                        AppText.t("Список моделей пуст")
                    },
                )
                V4SecondaryButton(
                    text = if (loadingCurrent) {
                        AppText.t("Загрузка…")
                    } else {
                        AppText.t("Загрузить модели")
                    },
                    onClick = { loadCurrent() },
                    enabled = !loadingCurrent,
                )
                if (currentError.isNotBlank()) {
                    Text(
                        text = currentError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    currentList.forEach { id ->
                        V4ModelChip(
                            title = id,
                            selected = id == model,
                            onClick = { onSelectModel(id) },
                            modifier = Modifier.widthIn(max = 300.dp),
                        )
                    }
                }
                if (loadingCurrent) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SpinnerRing(size = 16.dp, strokeWidth = 2.dp)
                        Text(
                            AppText.t("Загрузка…"),
                            style = MaterialTheme.typography.labelSmall,
                            color = V4Colors.OnVar,
                        )
                    }
                }
                if (currentError.isNotBlank()) {
                    Text(
                        text = currentError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (allProviders.isNotEmpty()) {
            V4Dividers()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Другие провайдеры"))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    allProviders.forEach { other ->
                        val expanded = expandedId == other.id
                        val models = otherModels[other.id].orEmpty()
                        val loading = loadingOtherId == other.id
                        val error = otherErrors[other.id].orEmpty()
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(V4Radius.Control))
                                    .background(
                                        if (expanded) Color.White.copy(alpha = 0.045f) else Color.Transparent,
                                    )
                                    .clickable {
                                        expandedId = if (expanded) null else other.id
                                    }
                                    .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = other.label,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = V4Colors.On,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = modelCountLabel(models.size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = V4Colors.OnVar,
                                        maxLines = 1,
                                    )
                                }
                                Icon(
                                    imageVector = V4Icons.ChevronRight,
                                    contentDescription = null,
                                    tint = V4Colors.OnFaint,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .rotate(if (expanded) 90f else 0f),
                                )
                            }
                            AnimatedVisibility(
                                visible = expanded,
                                enter = expandVertically(v4Tween(200, reducedMotion)) +
                                    fadeIn(v4Tween(180, reducedMotion)),
                                exit = shrinkVertically(v4Tween(160, reducedMotion)) +
                                    fadeOut(v4Tween(120, reducedMotion)),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (models.isEmpty()) {
                                        V4Caption(
                                            if (loading) {
                                                AppText.t("Загрузка…")
                                            } else {
                                                AppText.t("Модели не загружены — откройте Настройки → API")
                                            },
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = AppText.t("Загрузить модели"),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = accent.primary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable(enabled = loadingOtherId == null) {
                                                        loadOther(other)
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                            )
                                            if (loading) {
                                                SpinnerRing(size = 16.dp, strokeWidth = 2.dp)
                                            }
                                        }
                                    } else {
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            models.distinct().forEach { id ->
                                                V4ModelChip(
                                                    title = id,
                                                    selected = false,
                                                    onClick = { onSelectProviderModel(other, id) },
                                                    modifier = Modifier.widthIn(max = 280.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (error.isNotBlank()) {
                                        Text(
                                            text = error,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            V4SectionLabel(AppText.t("Рассуждения"))
            if (reasoningOptions.supported) {
                val levels = reasoningOptions.levels
                val active = reasoningOptions.normalize(reasoning)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    levels.forEach { level ->
                        V4ModelChip(
                            title = v4ReasoningLabel(level),
                            selected = level.id == active.id ||
                                (level.isOff && active.isOff),
                            onClick = { onReasoningChange(level) },
                        )
                    }
                }
            } else {
                V4Caption(AppText.t("Модель не поддерживает рассуждения"))
            }
        }
    }
}

@Composable
fun V4MenuSheetContent(
    onChats: () -> Unit,
    onNewChat: () -> Unit,
    onSettings: () -> Unit,
    onMcp: () -> Unit,
    onSkills: () -> Unit,
    onContext: () -> Unit,
    onShareMarkdown: () -> Unit,
    onShareJson: () -> Unit,
    onSearch: () -> Unit,
    onSelectMessages: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            V4SectionLabel(AppText.t("Быстрые действия"))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4QuickTile(
                        icon = V4Icons.Chat,
                        title = AppText.t("Чаты"),
                        onClick = onChats,
                        modifier = Modifier.weight(1f),
                    )
                    V4QuickTile(
                        icon = V4Icons.NewChat,
                        title = AppText.t("Новый чат"),
                        onClick = onNewChat,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4QuickTile(
                        icon = V4Icons.Settings,
                        title = AppText.t("Настройки"),
                        onClick = onSettings,
                        modifier = Modifier.weight(1f),
                    )
                    V4QuickTile(
                        icon = V4Icons.Layers,
                        title = AppText.t("Контекст"),
                        onClick = onContext,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            V4SectionLabel(AppText.t("Расширения"))
            V4Group {
                V4Row(
                    title = "MCP",
                    subtitle = AppText.t("Серверы и инструменты MCP"),
                    icon = V4Icons.Mcp,
                    onClick = onMcp,
                    chevron = true,
                )
                V4Row(
                    title = AppText.t("Скиллы"),
                    subtitle = AppText.t("Локальные инструкции для агента"),
                    icon = V4Icons.Skill,
                    onClick = onSkills,
                    chevron = true,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            V4SectionLabel(AppText.t("Чат"))
            V4Group {
                V4Row(
                    title = AppText.t("Поделиться Markdown"),
                    onClick = onShareMarkdown,
                    chevron = true,
                )
                V4Row(
                    title = AppText.t("Поделиться JSON"),
                    onClick = onShareJson,
                    chevron = true,
                )
                V4Row(
                    title = AppText.t("Поиск по чату"),
                    onClick = onSearch,
                    chevron = true,
                )
                V4Row(
                    title = AppText.t("Выбрать сообщения"),
                    onClick = onSelectMessages,
                    chevron = true,
                )
            }
        }
    }
}

@Composable
private fun V4QuickTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(V4Radius.Control)
    Row(
        modifier = modifier
            .height(64.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.045f))
            .border(1.dp, Color.White.copy(alpha = 0.075f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = V4Colors.OnVar,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 14.5.sp,
                lineHeight = 17.sp,
            ),
            color = V4Colors.On,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4ContextSheetContent() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    // Compaction must finish even if the user closes the context sheet mid-request.
    val scope = remember {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate,
        )
    }
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val isRunning = AgentSession.isRunning
    val compacting = AgentSession.compacting
    val checkpoint = AgentSession.checkpoint
    val live = AgentSession.liveContextOverview
    val usedState = AgentSession.contextUsedTokens
    val limitState = AgentSession.contextLimitTokens
    val exactState = AgentSession.contextExact
    var autoCompact by remember { mutableStateOf(SettingsManager.autoCompact) }
    var expandedIndex by remember { mutableIntStateOf(-1) }
    var fallback by remember { mutableStateOf<com.lldroid.agent.ContextOverview?>(null) }
    var lastLive by remember { mutableStateOf<com.lldroid.agent.ContextOverview?>(live) }
    LaunchedEffect(live) {
        if (live != null) lastLive = live
    }
    LaunchedEffect(isRunning, checkpoint, compacting, usedState, limitState, exactState) {
        if (!isRunning) {
            fallback = withContext(Dispatchers.Default) { AgentSession.buildContextOverview() }
        }
    }
    val ov = if (isRunning) (live ?: fallback) else (fallback ?: lastLive)
    if (ov == null) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(AppText.t("Загрузка…"), color = V4Colors.OnVar)
        }
        return
    }
    val limit = ov.limitTokens.coerceAtLeast(1)
    val fraction = (ov.usedTokens.toFloat() / limit).coerceIn(0f, 1f)
    val triggerPercent = ((ov.autoTriggerTokens.toLong() * 100L) / limit)
        .toInt()
        .coerceIn(1, 100)
    val animatedFill by animateFloatAsState(
        targetValue = fraction,
        animationSpec = v4Tween(350, reduced),
        label = "ctxFill",
    )

    fun toast(text: String) {
        Toast.makeText(appCtx, text, Toast.LENGTH_SHORT).show()
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${ov.percent}%",
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 40.sp,
                        lineHeight = 46.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = V4Colors.On,
                )
                Text(
                    text = AppText.f(
                        "{0} из {1} токенов{2}",
                        v4FormatTokens(ov.usedTokens),
                        v4FormatTokens(ov.limitTokens),
                        if (ov.exact) "" else " · " + AppText.t("оценка"),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = V4Colors.OnVar,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val noteOffset = (maxWidth * (triggerPercent / 100f) - 34.dp)
                    .coerceAtLeast(0.dp)
                Text(
                    text = AppText.f("порог {0}%", triggerPercent),
                    style = MaterialTheme.typography.labelSmall,
                    color = V4Colors.OnFaint,
                    modifier = Modifier.offset(x = noteOffset),
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp),
            ) {
                val cy = size.height / 2f
                val trackH = 10.dp.toPx()
                val corner = CornerRadius(trackH / 2f, trackH / 2f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.09f),
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(size.width, trackH),
                    cornerRadius = corner,
                )
                if (animatedFill > 0f) {
                    drawRoundRect(
                        color = accent.primary,
                        topLeft = Offset(0f, cy - trackH / 2f),
                        size = Size(size.width * animatedFill, trackH),
                        cornerRadius = corner,
                    )
                }
                val tickX = size.width * (triggerPercent / 100f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.55f),
                    topLeft = Offset(tickX - 1.dp.toPx(), cy - 9.dp.toPx()),
                    size = Size(2.dp.toPx(), 18.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = AppText.t("Автосжатие"),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = V4Colors.On,
                )
                Text(
                    text = AppText.f(
                        "при {0}% окна · {1} токенов",
                        triggerPercent,
                        v4FormatTokens(ov.autoTriggerTokens),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = V4Colors.OnVar,
                )
            }
            V4Switch(
                checked = autoCompact,
                onCheckedChange = {
                    autoCompact = it
                    SettingsManager.autoCompact = it
                },
            )
        }

        V4PrimaryButton(
            text = if (compacting) {
                AppText.t("Сжимаю…")
            } else {
                AppText.t("Сжать контекст")
            },
            icon = V4Icons.Compress,
            loading = compacting,
            enabled = !compacting,
            onClick = {
                if (isRunning) {
                    AgentSession.requestCompactDuringRun()
                    toast(AppText.t("Сожму контекст на следующем шаге"))
                } else {
                    scope.launch {
                        val err = AgentSession.compactContextNow()
                        toast(err ?: AppText.t("Контекст сжат"))
                    }
                }
            },
        )

        if (checkpoint != null) {
            V4CheckpointCard(checkpoint = checkpoint, full = true)
            V4SecondaryButton(
                text = AppText.t("Сбросить чекпойнт"),
                onClick = {
                    AgentSession.clearCheckpoint()
                    toast(AppText.t("Чекпойнт сброшен"))
                },
                enabled = !isRunning && !compacting,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = AppText.t("Состав контекста"),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = V4Colors.On,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            if (ov.entries.isEmpty()) {
                V4Caption(AppText.t("Нет данных о составе контекста"))
            } else {
                ov.entries.forEachIndexed { index, entry ->
                    if (index > 0) V4Dividers()
                    val expanded = expandedIndex == entry.index
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    expandedIndex = if (expanded) -1 else entry.index
                                }
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = v4ContextKindLabel(entry.kind),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                                color = if (expanded) V4Colors.On else V4Colors.OnVar,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (AppText.isRu) {
                                    "${entry.tokens} ток."
                                } else {
                                    "${entry.tokens} tok."
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = V4Colors.On,
                                maxLines = 1,
                            )
                        }
                        AnimatedVisibility(
                            visible = expanded,
                            enter = expandVertically(v4Tween(200, reduced)) +
                                fadeIn(v4Tween(180, reduced)),
                            exit = shrinkVertically(v4Tween(160, reduced)) +
                                fadeOut(v4Tween(120, reduced)),
                        ) {
                            Column(
                                modifier = Modifier.padding(bottom = 9.dp, end = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = entry.preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = V4Colors.OnFaint,
                                )
                                if (entry.chars > entry.preview.length) {
                                    Text(
                                        text = AppText.f(
                                            "Показаны первые {0} из {1} символов",
                                            entry.preview.length,
                                            entry.chars,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = V4Colors.OnFaint,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
