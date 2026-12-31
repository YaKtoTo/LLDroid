package com.lldroid.agent.ui.v4

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lldroid.agent.R
import com.lldroid.agent.AgentManager
import com.lldroid.agent.AgentSession
import com.lldroid.agent.AppText
import com.lldroid.agent.Attachment
import com.lldroid.agent.ChatExport
import com.lldroid.agent.ChatMessage
import com.lldroid.agent.ChatPart
import com.lldroid.agent.ChatRole
import com.lldroid.agent.Haptics
import com.lldroid.agent.LldroidAccessibilityService
import com.lldroid.agent.MessageStatus
import com.lldroid.agent.ModelSupport
import com.lldroid.agent.ProviderConfig
import com.lldroid.agent.ReasoningLevel
import com.lldroid.agent.RunCheckpointStore
import com.lldroid.agent.SettingsManager
import com.lldroid.agent.SlashCommand
import com.lldroid.agent.SlashCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun V4ChatScreen(
    onChats: () -> Unit,
    onSettings: () -> Unit,
    onMemory: () -> Unit,
    onMcp: () -> Unit,
    onSkills: () -> Unit,
    onEnableAccessibility: () -> Unit,
) {
    val ctx = LocalContext.current
    val hapticView = LocalView.current
    val scope = rememberCoroutineScope()
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val density = LocalDensity.current
    LaunchedEffect(Unit) { AgentSession.init(ctx) }

    val messages = AgentSession.messages
    val contextCheckpoint = AgentSession.checkpoint
    val isRunning = AgentSession.isRunning
    val queued = AgentSession.queue
    var input by remember(AgentSession.currentId) { mutableStateOf(AgentSession.draft) }
    var provider by remember { mutableStateOf(SettingsManager.activeProvider()) }
    var model by remember { mutableStateOf(SettingsManager.model(provider)) }
    var reasoning by remember { mutableStateOf(SettingsManager.reasoningLevel) }
    var activeSheet by remember { mutableStateOf<V4Sheet?>(null) }
    var queueDialogOpen by remember { mutableStateOf(false) }
    var queueInput by remember { mutableStateOf("") }
    var searchOpen by remember(AgentSession.currentId) { mutableStateOf(false) }
    var searchQuery by remember(AgentSession.currentId) { mutableStateOf("") }
    var searchIdx by remember(AgentSession.currentId) { mutableIntStateOf(-1) }
    var selectionMode by remember(AgentSession.currentId) { mutableStateOf(false) }
    val selectedIds = remember(AgentSession.currentId) { mutableStateListOf<Long>() }
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    var pendingAttachments by remember { mutableStateOf<List<Attachment>>(emptyList()) }
    val attachPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val targetChat = AgentSession.currentId
            scope.launch {
                val attachment = withContext(Dispatchers.IO) {
                    v4CopyAttachment(ctx, uri)
                }
                if (attachment != null) {
                    if (AgentSession.currentId == targetChat) {
                        pendingAttachments = pendingAttachments + attachment
                    }
                } else {
                    Toast.makeText(
                        ctx,
                        AppText.t("Не удалось прикрепить файл"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    LaunchedEffect(provider.id) {
        model = SettingsManager.model(provider)
        reasoning = SettingsManager.reasoningLevel
    }

    val agentManager = remember(ctx) { AgentManager(ctx) }
    val listState = rememberLazyListState()
    val isListDragged by listState.interactionSource.collectIsDraggedAsState()
    var stickToBottom by rememberSaveable { mutableStateOf(true) }
    var unread by remember { mutableIntStateOf(0) }
    var lastSeen by remember { mutableIntStateOf(messages.size) }
    var lastScrollVisible by remember {
        mutableIntStateOf(messages.count { it.id != 0L })
    }

    val visibleMessages = messages.filter { it.id != 0L }
    val searchTerm = searchQuery.trim()
    val searchHits = if (searchOpen && searchTerm.isNotEmpty()) {
        visibleMessages.mapIndexedNotNull { index, m ->
            if (m.plainText().contains(searchTerm, ignoreCase = true)) index else null
        }
    } else {
        emptyList()
    }
    LaunchedEffect(searchTerm) { searchIdx = -1 }
    LaunchedEffect(AgentSession.currentId) {
        searchOpen = false
        searchQuery = ""
        searchIdx = -1
        selectionMode = false
        selectedIds.clear()
        confirmDeleteSelection = false
        pendingAttachments = emptyList()
    }
    val hitPosition = if (searchHits.isEmpty() || searchIdx < 0) {
        -1
    } else {
        searchIdx.coerceIn(0, searchHits.size - 1)
    }
    val highlightedId = if (hitPosition >= 0) {
        visibleMessages.getOrNull(searchHits[hitPosition])?.id
    } else {
        null
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var serviceTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) serviceTick++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val serviceReady = remember(serviceTick) { LldroidAccessibilityService.instance != null }

    fun stepSearch(delta: Int) {
        if (searchHits.isEmpty()) return
        searchIdx = if (searchIdx < 0) {
            if (delta >= 0) 0 else searchHits.size - 1
        } else {
            (searchIdx + delta + searchHits.size) % searchHits.size
        }
        val itemIndex = searchHits[searchIdx]
        stickToBottom = false
        scope.launch { listState.animateScrollToItem(itemIndex) }
    }

    fun currentChatTitle(): String =
        AgentSession.chats.firstOrNull { it.id == AgentSession.currentId }
            ?.title
            ?.takeIf { it.isNotBlank() }
            ?: AppText.t("Чат LLDroid")

    suspend fun scrollToBottom(animate: Boolean) {
        val visible = AgentSession.messages.filter { it.id != 0L }
        if (visible.isEmpty()) return
        if (animate) {
            listState.animateScrollToItem(visible.lastIndex)
            listState.animateScrollBy(100_000f)
        } else {
            // Во время стрима встаём в конец после layout-прохода, без анимации
            // на каждый дельта-пакет — так лента не дёргается.
            listState.scrollToItem(visible.lastIndex)
            androidx.compose.runtime.withFrameNanos { }
            listState.scrollBy(100_000f)
        }
    }

    // Автопрокрутка больше не переключает «прилипание»: только жест пользователя.
    LaunchedEffect(isListDragged) {
        if (!isListDragged) {
            stickToBottom = !listState.canScrollForward
        }
    }

    var lastScrolledChatId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(AgentSession.currentId) {
        if (lastScrolledChatId != AgentSession.currentId) {
            lastScrolledChatId = AgentSession.currentId
            stickToBottom = true
            unread = 0
            lastSeen = messages.count { it.id != 0L }
            lastScrollVisible = lastSeen
            scrollToBottom(animate = false)
        }
        coroutineScope {
            launch {
                snapshotFlow {
                    val last = AgentSession.messages.lastOrNull()
                    val tailLen = last?.parts?.sumOf { part ->
                        when (part) {
                            is ChatPart.Text -> part.text.length
                            is ChatPart.Thinking -> part.text.length
                            is ChatPart.Tool -> part.card.title.length + part.card.detail.length
                            is ChatPart.AttachmentPart -> 1
                        }
                    } ?: 0
                    Triple(
                        AgentSession.messages.size,
                        last?.parts?.size ?: 0,
                        tailLen,
                    )
                }.conflate().collect {
                    val visibleCount = AgentSession.messages.count { it.id != 0L }
                    if (stickToBottom) {
                        val grew = visibleCount != lastScrollVisible
                        lastScrollVisible = visibleCount
                        lastSeen = visibleCount
                        unread = 0
                        if (visibleCount > 0) {
                            if (grew) {
                                scrollToBottom(animate = false)
                            } else {
                                // Тот же последний элемент растёт во время стрима:
                                // не прыгаем к его началу, а просто дотягиваемся до низа.
                                androidx.compose.runtime.withFrameNanos { }
                                listState.scrollBy(100_000f)
                            }
                        }
                    } else {
                        unread = (visibleCount - lastSeen).coerceAtLeast(0)
                    }
                }
            }
        }
    }

    fun compactContextAction() {
        if (AgentSession.isRunning) {
            AgentSession.requestCompactDuringRun()
            Toast.makeText(
                ctx,
                AppText.t("Сожму контекст на следующем шаге"),
                Toast.LENGTH_SHORT,
            ).show()
        } else if (!AgentSession.compacting) {
            scope.launch {
                val err = AgentSession.compactContextNow()
                Toast.makeText(
                    ctx,
                    err ?: AppText.t("Контекст сжат"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    fun findModelForSlash(query: String): Pair<ProviderConfig, String>? {
        val providers = SettingsManager.providers()
        val active = SettingsManager.activeProvider()
        val ordered = listOf(active) + providers.filter { it.id != active.id }
        for (target in ordered) {
            val models = SettingsManager.models(target.id)
            val exact = models.firstOrNull { it.equals(query, ignoreCase = true) }
            val partial = exact ?: models.firstOrNull { it.contains(query, ignoreCase = true) }
            if (partial != null) return target to partial
        }
        return null
    }

    fun executeSlash(cmd: SlashCommand): Boolean {
        when (cmd) {
            SlashCommand.New -> {
                activeSheet = null
                if (!AgentSession.newChat()) {
                    Toast.makeText(ctx, AppText.t("Дождитесь завершения задачи"), Toast.LENGTH_SHORT).show()
                } else {
                    stickToBottom = true
                }
            }
            SlashCommand.Stop -> {
                if (AgentSession.isRunning) {
                    agentManager.stop()
                } else {
                    Toast.makeText(ctx, AppText.t("Нет активной задачи"), Toast.LENGTH_SHORT).show()
                }
            }
            is SlashCommand.Model -> {
                val wanted = cmd.modelId
                if (wanted.isNullOrBlank()) {
                    activeSheet = V4Sheet.MODEL
                } else {
                    val found = findModelForSlash(wanted)
                    if (found == null) {
                        Toast.makeText(
                            ctx,
                            AppText.f("Модель не найдена: {0}", wanted),
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        val (target, id) = found
                        SettingsManager.providerId = target.id
                        SettingsManager.setModel(target, id)
                        provider = target
                        model = id
                        reasoning = SettingsManager.normalizeReasoningLevel(target, id)
                        AgentSession.refreshContextUsage()
                        Toast.makeText(ctx, "${target.label} · $id", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            SlashCommand.Clear -> {
                if (AgentSession.clearMessages()) {
                    Toast.makeText(ctx, AppText.t("История очищена"), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, AppText.t("Дождитесь завершения задачи"), Toast.LENGTH_SHORT).show()
                }
            }
            SlashCommand.Memory -> onMemory()
            SlashCommand.Compact -> compactContextAction()
            SlashCommand.Context -> activeSheet = V4Sheet.CONTEXT
            is SlashCommand.Unknown -> Toast.makeText(
                ctx,
                AppText.f("Неизвестная команда: /{0}", cmd.name),
                Toast.LENGTH_SHORT,
            ).show()
            is SlashCommand.InvalidArguments -> Toast.makeText(
                ctx,
                AppText.f("Лишние аргументы у /{0}", cmd.command),
                Toast.LENGTH_SHORT,
            ).show()
        }
        return true
    }

    fun sendText(raw: String, clearInput: Boolean = false) {
        val text = raw.trim()
        if (text.isEmpty() && pendingAttachments.isEmpty()) return
        val slash = SlashCommands.parse(text)
        if (slash != null) {
            if (clearInput) {
                input = ""
                AgentSession.updateDraft("")
            }
            pendingAttachments = emptyList()
            executeSlash(slash)
            return
        }
        stickToBottom = true
        if (AgentSession.isRunning && pendingAttachments.isNotEmpty()) {
            Toast.makeText(
                ctx,
                AppText.t("Дождитесь завершения задачи"),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val attachments = pendingAttachments
        if (clearInput) {
            input = ""
            AgentSession.updateDraft("")
        }
        pendingAttachments = emptyList()
        when {
            AgentSession.isRunning -> {
                AgentSession.enqueue(text)
                Haptics.tick(hapticView)
            }
            AgentSession.queue.isNotEmpty() && attachments.isEmpty() -> {
                AgentSession.enqueue(text)
                agentManager.startQueue()
            }
            else -> agentManager.runTask(text, AgentSession.historyForLlm(), attachments)
        }
    }

    fun send() = sendText(input, clearInput = true)

    fun newChatAction() {
        activeSheet = null
        if (!AgentSession.newChat()) {
            Toast.makeText(
                ctx,
                AppText.t("Дождитесь завершения задачи"),
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            pendingAttachments = emptyList()
            stickToBottom = true
        }
    }

    fun queueSend() {
        val text = queueInput.trim()
        queueDialogOpen = false
        queueInput = ""
        if (text.isEmpty()) return
        val slash = SlashCommands.parse(text)
        if (slash != null) {
            executeSlash(slash)
            return
        }
        AgentSession.enqueue(text)
        Haptics.tick(hapticView)
    }

    BackHandler(enabled = activeSheet == null && (searchOpen || selectionMode)) {
        if (selectionMode) {
            selectionMode = false
            selectedIds.clear()
        } else {
            searchOpen = false
            searchQuery = ""
        }
    }

    val imeBottom = WindowInsets.ime.getBottom(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val bottomInset = with(density) { maxOf(imeBottom, navBottom).toDp() }
    val topInset = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val toolbarHeight by animateDpAsState(
        targetValue = (if (searchOpen) 60.dp else 0.dp) + (if (selectionMode) 60.dp else 0.dp),
        animationSpec = v4Tween(210, reduced),
        label = "chatToolsHeight",
    )
    val listTopPad = topInset + 86.dp + toolbarHeight + (if (!serviceReady) 82.dp else 0.dp)
    val listBottomPad = bottomInset + 104.dp
    val pendingCheckpoint = RunCheckpointStore.pending
    val activeAgent = if (isRunning) {
        visibleMessages.lastOrNull { it.role == ChatRole.AGENT && it.status == MessageStatus.RUNNING }
            ?: visibleMessages.lastOrNull { it.role == ChatRole.AGENT }
    } else {
        null
    }
    val taskHint = visibleMessages.lastOrNull { it.role == ChatRole.USER }?.plainText().orEmpty()
    val isEmpty = visibleMessages.isEmpty() && !isRunning

    val backdrop = rememberV4Backdrop()
    CompositionLocalProvider(LocalV4Backdrop provides backdrop) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Захватываемый слой: фон + лента. Стеклянные элементы рисуются
            // поверх и берут размытый backdrop из этого слоя.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .v4BackdropSource(backdrop)
                    .v4Background(),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    AnimatedContent(
                        targetState = isEmpty,
                        transitionSpec = {
                            if (reduced) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                (fadeIn(v4Tween(220, false)) + scaleInChat())
                                    .togetherWith(fadeOut(v4Tween(160, false)))
                            }
                        },
                        label = "chatEmptyState",
                    ) { empty ->
                        if (empty) {
                            V4EmptyChat(
                                serviceReady = serviceReady,
                                topPadding = topInset + 112.dp + toolbarHeight,
                                onSuggestion = { text -> sendText(text) },
                                onEnableAccessibility = onEnableAccessibility,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize()) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    state = listState,
                                    contentPadding = PaddingValues(
                                        start = 16.dp,
                                        end = 16.dp,
                                        top = listTopPad,
                                        bottom = listBottomPad,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    itemsIndexed(
                                        visibleMessages,
                                        key = { _, msg -> "${AgentSession.currentId}_${msg.id}" },
                                    ) { index, msg ->
                                        val prevId = visibleMessages.getOrNull(index - 1)?.id ?: 0L
                                        val cp = contextCheckpoint
                                        val showCheckpoint = cp != null &&
                                            msg.id > cp.coveredThroughId &&
                                            prevId <= cp.coveredThroughId
                                        val isHit = highlightedId != null && msg.id == highlightedId
                                        val isActive = isRunning && msg.id == activeAgent?.id
                                        val movement = if (reduced) Modifier else Modifier.animateItem(
                                            fadeInSpec = v4Tween(180),
                                            placementSpec = v4Tween(220),
                                            fadeOutSpec = v4Tween(120),
                                        )
                                        Column(modifier = Modifier.fillMaxWidth().then(movement)) {
                                            if (index == 0) {
                                                Text(
                                                    text = dayLabel(
                                                        msg.createdAt.takeIf { it > 0L }
                                                            ?: System.currentTimeMillis(),
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = V4Colors.OnFaint,
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(bottom = 2.dp),
                                                )
                                            }
                                            if (showCheckpoint && cp != null) {
                                                V4CheckpointCard(checkpoint = cp)
                                                Spacer(Modifier.height(10.dp))
                                            }
                                            val messageContent: @Composable () -> Unit = {
                                                if (msg.role == ChatRole.USER) {
                                                    V4UserMessage(msg, highlighted = isHit)
                                                } else {
                                                    Column(modifier = Modifier.fillMaxWidth()) {
                                                        AnimatedVisibility(
                                                            visible = isActive && activeAgent != null,
                                                            enter = expandVertically(
                                                                v4Tween(260, reduced),
                                                            ) + fadeIn(v4Tween(220, reduced)),
                                                            exit = shrinkVertically(
                                                                v4Tween(200, reduced),
                                                            ) + fadeOut(v4Tween(140, reduced)),
                                                        ) {
                                                            if (activeAgent != null) {
                                                                V4RunCard(
                                                                    activeMsg = activeAgent,
                                                                    taskHint = taskHint,
                                                                )
                                                            }
                                                        }
                                                        if (isActive && activeAgent != null) {
                                                            val hasVisibleBody = activeAgent.parts.any { part ->
                                                                when (part) {
                                                                    is ChatPart.Text -> part.text.isNotBlank()
                                                                    else -> false
                                                                }
                                                            }
                                                            if (hasVisibleBody) {
                                                                Spacer(Modifier.height(12.dp))
                                                            }
                                                        }
                                                        V4AgentMessage(
                                                            msg = msg,
                                                            hideActivity = isActive,
                                                            highlighted = isHit,
                                                        )
                                                    }
                                                }
                                            }
                                            if (selectionMode && msg.id != 0L) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.Top,
                                                ) {
                                                    V4Checkbox(
                                                        checked = selectedIds.contains(msg.id),
                                                        onCheckedChange = { checked ->
                                                            if (checked) {
                                                                if (!selectedIds.contains(msg.id)) {
                                                                    selectedIds.add(msg.id)
                                                                }
                                                            } else {
                                                                selectedIds.remove(msg.id)
                                                            }
                                                        },
                                                        modifier = Modifier.padding(top = 8.dp),
                                                    )
                                                    Box(modifier = Modifier.weight(1f)) {
                                                        messageContent()
                                                    }
                                                }
                                            } else {
                                                messageContent()
                                            }
                                        }
                                    }
                                    val stopped = !isRunning && visibleMessages
                                        .lastOrNull { it.role == ChatRole.AGENT }
                                        ?.status == MessageStatus.STOPPED
                                    if (stopped) {
                                        item(key = "stopped_note") {
                                            V4StoppedNote()
                                        }
                                    }
                                    if (pendingCheckpoint != null &&
                                        pendingCheckpoint.chatId == AgentSession.currentId &&
                                        !isRunning
                                    ) {
                                        item(key = "resume_checkpoint") {
                                            V4RunResumeCard(
                                                checkpoint = pendingCheckpoint,
                                                onDismiss = { agentManager.dismissCheckpoint() },
                                                onResume = {
                                                    agentManager.resumeCheckpoint(pendingCheckpoint)
                                                },
                                            )
                                        }
                                    }
                                    if (queued.isNotEmpty()) {
                                        item(key = "queue") {
                                            V4QueueRow(agentManager = agentManager)
                                        }
                                    }
                                }
                                if (!stickToBottom) {
                                    V4JumpToBottom(
                                        unread = unread,
                                        onClick = {
                                            stickToBottom = true
                                            scope.launch { scrollToBottom(animate = true) }
                                        },
                                        modifier = Modifier
                                            // Кнопка «вниз» — на центральной оси экрана,
                                            // над композером, чтобы не спорить с осью
                                            // кнопки отправки.
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = bottomInset + 98.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                // Затемняющие края (scroll edge effect): верх отделяет системный
                // статус-бар и капсулу от ленты, низ — композер.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val h = size.height
                            val topH = (topInset + 112.dp).toPx().coerceAtMost(h)
                            if (topH > 0f) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color(4, 6, 10).copy(alpha = 0.72f),
                                            Color(4, 6, 10).copy(alpha = 0.38f),
                                            Color.Transparent,
                                        ),
                                        startY = 0f,
                                        endY = topH,
                                    ),
                                    topLeft = Offset.Zero,
                                    size = Size(size.width, topH),
                                )
                            }
                            val bottomH = (bottomInset + 132.dp).toPx().coerceAtMost(h)
                            if (bottomH > 0f) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color(4, 6, 10).copy(alpha = 0.36f),
                                            Color(4, 6, 10).copy(alpha = 0.72f),
                                        ),
                                        startY = h - bottomH,
                                        endY = h,
                                    ),
                                    topLeft = Offset(0f, h - bottomH),
                                    size = Size(size.width, bottomH),
                                )
                            }
                        },
                )
            }

        // Стеклянные слои поверх захваченного фона.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottomInset),
        ) {
            // Шапка-капсула поверх ленты (без логотипа).
            V4Capsule(
                provider = provider,
                model = model,
                reasoning = reasoning,
                used = AgentSession.contextUsedTokens,
                limit = AgentSession.contextLimitTokens,
                onModel = { activeSheet = V4Sheet.MODEL },
                onContext = { activeSheet = V4Sheet.CONTEXT },
                onMenu = { activeSheet = V4Sheet.MENU },
                onNewChat = { newChatAction() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 72.dp),
            ) {
                AnimatedVisibility(
                    visible = searchOpen,
                    enter = expandVertically(v4Tween(210, reduced), expandFrom = Alignment.Top) +
                        fadeIn(v4Tween(165, reduced)),
                    exit = shrinkVertically(v4Tween(210, reduced), shrinkTowards = Alignment.Top) +
                        fadeOut(v4Tween(110, reduced)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        V4SearchBox(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.weight(1f),
                            placeholder = AppText.t("Поиск…"),
                            trailing = {
                                if (searchTerm.isNotEmpty()) {
                                    Text(
                                        text = if (searchHits.isEmpty()) {
                                            AppText.t("Нет совпадений")
                                        } else {
                                            "${hitPosition + 1}/${searchHits.size}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = V4Colors.OnFaint,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                }
                                SearchNavButton(
                                    label = "↑",
                                    enabled = searchHits.isNotEmpty(),
                                    description = AppText.t("Навигация по совпадениям"),
                                    onClick = { stepSearch(-1) },
                                )
                                SearchNavButton(
                                    label = "↓",
                                    enabled = searchHits.isNotEmpty(),
                                    description = AppText.t("Навигация по совпадениям"),
                                    onClick = { stepSearch(1) },
                                )
                                V4IconButton(
                                    icon = V4Icons.Close,
                                    contentDescription = AppText.t("Закрыть"),
                                    onClick = {
                                        searchOpen = false
                                        searchQuery = ""
                                    },
                                    tint = V4Colors.OnFaint,
                                    size = 36.dp,
                                    iconSize = 16.dp,
                                )
                            },
                        )
                    }
                }
                AnimatedVisibility(
                    visible = selectionMode,
                    enter = expandVertically(v4Tween(210, reduced), expandFrom = Alignment.Top) +
                        fadeIn(v4Tween(165, reduced)),
                    exit = shrinkVertically(v4Tween(210, reduced), shrinkTowards = Alignment.Top) +
                        fadeOut(v4Tween(110, reduced)),
                ) {
                    val barShape = RoundedCornerShape(20.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                            .clip(barShape)
                            .background(accent.primary.copy(alpha = 0.10f))
                            .border(1.dp, accent.primary.copy(alpha = 0.22f), barShape)
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = AppText.f("Выбрано: {0}", selectedIds.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = V4Colors.On,
                            modifier = Modifier.weight(1f),
                        )
                        SelectionAction(
                            text = AppText.t("Копировать"),
                            enabled = selectedIds.isNotEmpty(),
                            onClick = {
                                val text = AgentSession.messages
                                    .filter { it.id in selectedIds }
                                    .map { it.plainText() }
                                    .filter { it.isNotBlank() }
                                    .joinToString("\n\n---\n\n")
                                if (text.isNotBlank()) {
                                    val clipboard = ctx.getSystemService(
                                        Context.CLIPBOARD_SERVICE,
                                    ) as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText("LLDroid", text),
                                    )
                                    Toast.makeText(
                                        ctx,
                                        AppText.t("Скопировано"),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                        SelectionAction(
                            text = AppText.t("Удалить"),
                            enabled = selectedIds.isNotEmpty() && !isRunning,
                            color = V4Colors.Error,
                            onClick = { confirmDeleteSelection = true },
                        )
                        SelectionAction(
                            text = AppText.t("Отмена"),
                            enabled = true,
                            onClick = {
                                selectionMode = false
                                selectedIds.clear()
                            },
                        )
                    }
                }
                AnimatedVisibility(
                    visible = !serviceReady && !isEmpty,
                    enter = expandVertically(v4Tween(210, reduced), expandFrom = Alignment.Top) +
                        fadeIn(v4Tween(165, reduced)),
                    exit = shrinkVertically(v4Tween(210, reduced), shrinkTowards = Alignment.Top) +
                        fadeOut(v4Tween(110, reduced)),
                ) {
                    V4InlineBanner(
                        icon = V4Icons.Access,
                        title = AppText.t("Включить сервис доступности"),
                        subtitle = AppText.t("Служба специальных возможностей не запущена"),
                        onClick = onEnableAccessibility,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }
            }
            // Композер с матовым стеклом.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 22.dp),
            ) {
                if (pendingAttachments.isNotEmpty() && !isRunning) {
                    V4PendingAttachmentsRow(
                        attachments = pendingAttachments,
                        onRemove = { pendingAttachments = pendingAttachments - it },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                AnimatedContent(
                    targetState = isRunning,
                    transitionSpec = {
                        if (reduced) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            (fadeIn(v4Tween(200, false)) + slideInVerticallySmall())
                                .togetherWith(fadeOut(v4Tween(140, false)))
                        }
                    },
                    label = "composerState",
                ) { running ->
                    if (running) {
                        V4RunComposer(
                            onStop = { agentManager.stop() },
                            onQueueClick = {
                                queueInput = ""
                                queueDialogOpen = true
                            },
                        )
                    } else {
                        V4IdleComposer(
                            input = input,
                            onInputChange = {
                                input = it
                                AgentSession.updateDraft(it)
                            },
                            onAttach = { attachPicker.launch(arrayOf("*/*")) },
                            onSend = { send() },
                            canSend = input.isNotBlank() || pendingAttachments.isNotEmpty(),
                        )
                    }
                }
            }

            V4SheetHost(
                sheet = activeSheet,
                onDismiss = { activeSheet = null },
            ) { target ->
                when (target) {
                    V4Sheet.MODEL -> V4ModelSheetContent(
                        provider = provider,
                        model = model,
                        reasoning = reasoning,
                        onSelectModel = { id ->
                            SettingsManager.setModel(provider, id)
                            model = id
                            reasoning = SettingsManager.normalizeReasoningLevel(provider, id)
                            AgentSession.refreshContextUsage()
                            activeSheet = null
                        },
                        onSelectProviderModel = { nextProvider, id ->
                            SettingsManager.providerId = nextProvider.id
                            SettingsManager.setModel(nextProvider, id)
                            provider = nextProvider
                            model = id
                            reasoning = SettingsManager.normalizeReasoningLevel(nextProvider, id)
                            AgentSession.refreshContextUsage()
                            activeSheet = null
                        },
                        onReasoningChange = { level ->
                            reasoning = level
                            SettingsManager.reasoningLevel = level
                            Haptics.tick(hapticView)
                        },
                    )
                    V4Sheet.MENU -> V4MenuSheetContent(
                        onChats = {
                            activeSheet = null
                            onChats()
                        },
                        onNewChat = { newChatAction() },
                        onSettings = {
                            activeSheet = null
                            onSettings()
                        },
                        onMcp = {
                            activeSheet = null
                            onMcp()
                        },
                        onSkills = {
                            activeSheet = null
                            onSkills()
                        },
                        onContext = { activeSheet = V4Sheet.CONTEXT },
                        onShareMarkdown = {
                            activeSheet = null
                            v4SharePlainText(
                                ctx,
                                currentChatTitle(),
                                ChatExport.toMarkdown(currentChatTitle(), messages.toList()),
                            )
                        },
                        onShareJson = {
                            activeSheet = null
                            v4SharePlainText(
                                ctx,
                                currentChatTitle(),
                                ChatExport.toJson(currentChatTitle(), messages.toList()),
                            )
                        },
                        onSearch = {
                            activeSheet = null
                            searchOpen = !searchOpen
                            if (!searchOpen) searchQuery = ""
                        },
                        onSelectMessages = {
                            activeSheet = null
                            selectedIds.clear()
                            selectionMode = true
                        },
                    )
                    V4Sheet.CONTEXT -> V4ContextSheetContent()
                }
            }

            if (queueDialogOpen) {
                V4QueueDialog(
                    value = queueInput,
                    onValueChange = { queueInput = it },
                    onDismiss = {
                        queueDialogOpen = false
                        queueInput = ""
                    },
                    onSend = { queueSend() },
                )
            }
        }
    }
    }

    if (confirmDeleteSelection) {
        V4ConfirmDialog(
            title = AppText.f("Удалить сообщений: {0}?", selectedIds.size),
            text = AppText.t("Выбранные сообщения будут удалены из текущего чата."),
            confirmText = AppText.t("Удалить"),
            onConfirm = {
                confirmDeleteSelection = false
                agentManager.deleteMessages(selectedIds.toSet())
                selectedIds.clear()
                selectionMode = false
            },
            onDismiss = { confirmDeleteSelection = false },
            dangerous = true,
        )
    }
}

private fun scaleInChat(): androidx.compose.animation.EnterTransition =
    androidx.compose.animation.scaleIn(
        initialScale = 0.985f,
        animationSpec = androidx.compose.animation.core.tween<Float>(240, easing = V4Ease),
    )

private fun slideInVerticallySmall(): androidx.compose.animation.EnterTransition =
    androidx.compose.animation.slideInVertically(
        animationSpec = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(
            240,
            easing = V4Ease,
        ),
    ) { height -> height / 4 }

private fun dayLabel(ts: Long): String {
    val base = when (v4DayBucket(ts)) {
        0 -> AppText.t("Сегодня")
        1 -> AppText.t("Вчера")
        else -> java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
            .format(java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault()))
    }
    return if (ts > 0L && v4DayBucket(ts) == 0) {
        "$base, ${v4ClockTime(ts)}"
    } else {
        base
    }
}

@Composable
private fun V4Capsule(
    provider: ProviderConfig,
    model: String,
    reasoning: ReasoningLevel,
    used: Int,
    limit: Int,
    onModel: () -> Unit,
    onContext: () -> Unit,
    onMenu: () -> Unit,
    onNewChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val limitSafe = limit.coerceAtLeast(1)
    val fraction = (used.toFloat() / limitSafe).coerceIn(0f, 1f)
    val percent = ((used.toLong() * 100L) / limitSafe)
        .toInt()
        .coerceIn(0, 100)
        .let { if (used > 0 && it == 0) 1 else it }
    val supported = ModelSupport.supportsReasoning(provider, model)
    val meta = if (supported) {
        "${provider.label} · ${v4ReasoningLabel(reasoning)}"
    } else {
        provider.label
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .v4Glass(radius = V4Radius.Capsule),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(V4Radius.CapsuleInner))
                    .v4Button(onClick = onModel)
                    .padding(start = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.ifBlank { AppText.t("Выбрать модель") },
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            lineHeight = 19.5.sp,
                        ),
                        color = V4Colors.On,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = V4Colors.OnVar,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = V4Icons.ChevronDown,
                    contentDescription = null,
                    tint = V4Colors.OnFaint,
                    modifier = Modifier.size(16.dp),
                )
            }
            val clusterShape = RoundedCornerShape(V4Radius.CapsuleInner)
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .clip(clusterShape)
                    .background(accent.primary.copy(alpha = 0.10f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(48.dp)
                        .v4Button(onClick = onNewChat),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = V4Icons.NewChat,
                        contentDescription = AppText.t("Новый чат"),
                        tint = accent.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(accent.primary.copy(alpha = 0.16f)),
                )
                Row(
                    modifier = Modifier
                        .height(48.dp)
                        .v4Button(onClick = onContext)
                        .padding(start = 11.dp, end = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    V4RingProgress(
                        fraction = fraction,
                        size = 20.dp,
                        strokeWidth = 2.6.dp,
                    )
                    Text(
                        text = "$percent%",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = accent.primary,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(accent.primary.copy(alpha = 0.16f)),
                )
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(48.dp)
                        .v4Button(onClick = onMenu),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = V4Icons.Dots,
                        contentDescription = AppText.t("Меню"),
                        tint = accent.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun V4EmptyChat(
    serviceReady: Boolean,
    topPadding: androidx.compose.ui.unit.Dp,
    onSuggestion: (String) -> Unit,
    onEnableAccessibility: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(accent.primary.copy(alpha = 0.13f))
                .border(1.dp, accent.primary.copy(alpha = 0.18f), RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = V4Icons.Chat,
                contentDescription = null,
                tint = accent.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = AppText.t("Новый чат"),
            style = MaterialTheme.typography.headlineLarge,
            color = V4Colors.On,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = AppText.t(
                "Спросите что угодно — агент видит экран и умеет управлять устройством.",
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = V4Colors.OnVar,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 290.dp),
        )
        Spacer(Modifier.height(20.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            V4SuggestionChip(
                text = AppText.t("Что на экране?"),
                onClick = { onSuggestion("Что сейчас на экране?") },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            V4SuggestionChip(
                text = AppText.t("Проверь сборку"),
                onClick = { onSuggestion("Проверь сборку проекта") },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        if (!serviceReady) {
            Spacer(Modifier.height(24.dp))
            V4InlineBanner(
                icon = V4Icons.Access,
                title = AppText.t("Включить сервис доступности"),
                subtitle = AppText.t("Служба специальных возможностей не запущена"),
                onClick = onEnableAccessibility,
                modifier = Modifier.widthIn(max = 320.dp),
            )
        }
    }
}

@Composable
private fun V4SuggestionChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(V4Radius.Control)
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, V4Colors.Line, shape)
            .v4Button(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 14.5.sp,
            ),
            color = V4Colors.On,
            maxLines = 1,
        )
    }
}

@Composable
private fun V4IdleComposer(
    input: String,
    onInputChange: (String) -> Unit,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    canSend: Boolean,
) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    val readiness by animateFloatAsState(
        targetValue = if (canSend) 1f else 0f,
        animationSpec = v4Tween(180, reduced),
        label = "sendReadiness",
    )
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .v4Glass(radius = V4Radius.Composer, focused = focused),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(V4Radius.ComposerInner))
                    .v4Button(onClick = onAttach),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_attach),
                    contentDescription = AppText.t("Прикрепить файл"),
                    tint = V4Colors.OnVar,
                    modifier = Modifier.size(22.dp),
                )
            }
            BasicTextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .onFocusChanged { focused = it.isFocused },
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = V4Colors.On,
                    fontSize = 15.5.sp,
                    lineHeight = 22.sp,
                ),
                cursorBrush = SolidColor(accent.primary),
                maxLines = 4,
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (input.isEmpty()) {
                            Text(
                                text = AppText.t("Написать сообщение…"),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 15.5.sp,
                                    lineHeight = 22.sp,
                                ),
                                color = V4Colors.OnFaint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .graphicsLayer {
                        alpha = 0.45f + 0.55f * readiness
                        scaleX = 0.92f + 0.08f * readiness
                        scaleY = scaleX
                    }
                    .clip(RoundedCornerShape(V4Radius.ComposerInner))
                    .background(accent.primary)
                    .v4Button(canSend, pressedScale = 0.9f, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = V4Icons.Send,
                    contentDescription = AppText.t("Отправить"),
                    tint = accent.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun V4RunComposer(
    onStop: () -> Unit,
    onQueueClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .v4Glass(radius = V4Radius.Composer),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(V4Radius.ComposerInner))
                    .clickable(
                        onClickLabel = AppText.t("Добавить в очередь"),
                        role = Role.Button,
                        onClick = onQueueClick,
                    )
                    .padding(start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                V4PulseDot(haloSize = 16.dp, dotSize = 8.dp)
                Text(
                    text = AppText.t("Выполняется…"),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                    color = V4Colors.OnVar,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val stopShape = RoundedCornerShape(V4Radius.ComposerInner)
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .clip(stopShape)
                    .background(V4Colors.DangerBg)
                    .border(1.dp, V4Colors.DangerBorder, stopShape)
                    .v4Button(onClick = onStop)
                    .padding(start = 12.dp, end = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = V4Icons.Stop,
                    contentDescription = null,
                    tint = V4Colors.DangerText,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = AppText.t("Стоп"),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.5.sp,
                    ),
                    color = V4Colors.DangerText,
                )
            }
        }
    }
}

@Composable
private fun V4QueueDialog(
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSend: () -> Unit,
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
                    interactionSource = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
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
                        interactionSource = remember {
                            androidx.compose.foundation.interaction.MutableInteractionSource()
                        },
                        indication = null,
                        onClick = {},
                    )
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = AppText.t("Сообщение в очередь"),
                    style = MaterialTheme.typography.headlineSmall,
                    color = V4Colors.On,
                )
                V4Field(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = AppText.t("Написать сообщение…"),
                    maxLines = 4,
                    singleLine = false,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val shape = RoundedCornerShape(V4Radius.Control)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(shape)
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = AppText.t("Отмена"),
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
                            .clip(shape)
                            .background(accent.primary)
                            .clickable(
                                enabled = value.isNotBlank(),
                                role = Role.Button,
                                onClick = onSend,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = AppText.t("В очередь"),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = accent.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun V4InlineBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    val shape = RoundedCornerShape(V4Radius.Card)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(V4Colors.SurfaceStrong)
            .border(1.dp, V4Colors.LineSoft, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = V4Colors.On,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = V4Colors.OnVar,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = V4Icons.ChevronRight,
            contentDescription = null,
            tint = accent.primary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SelectionAction(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    color: Color = V4Colors.On,
) {
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun SearchNavButton(
    label: String,
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = V4Colors.On,
        )
    }
}

@Composable
private fun V4JumpToBottom(
    unread: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(accent.primary)
                .clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = V4Icons.ChevronDown,
                contentDescription = AppText.t("Вниз"),
                tint = accent.onPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        if (unread > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .clip(CircleShape)
                    .background(V4Colors.Error)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = unread.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                    ),
                    color = V4Colors.OnError,
                )
            }
        }
    }
}
