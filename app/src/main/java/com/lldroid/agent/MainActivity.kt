package com.lldroid.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import com.lldroid.agent.ui.theme.LldroidTheme
import com.lldroid.agent.connector.ConnectorApprovalDialog
import com.lldroid.agent.connector.ConnectorSettingsSection
import com.lldroid.agent.debian.DebianManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
        MemoryStore.init(applicationContext)
        AgentSession.init(applicationContext)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        enableEdgeToEdge()
        setContent {
            LldroidTheme {
                LldroidApp(
                    onEnableAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
            }
        }
        handleDebugIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Индикатор не должен висеть поверх собственного чата.
        LldroidAccessibilityService.instance?.onHostForegroundChanged()
    }

    /** Debug-only hook for on-device Debian smoke tests via `am start --es debian_cmd ...`. */
    private fun handleDebugIntent(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.getBooleanExtra("debian_install", false)) {
            DebianManager.install()
            Thread {
                var last = ""
                repeat(180) {
                    val state = DebianManager.state.value.toString()
                    if (state != last) {
                        last = state
                        android.util.Log.d("LLDroid", "DEBIAN_STATE $state")
                    }
                    if (DebianManager.isReady()) {
                        android.util.Log.d("LLDroid", "DEBIAN_READY")
                        return@Thread
                    }
                    Thread.sleep(2_000)
                }
            }.start()
        }
        if (intent.getBooleanExtra("debian_diag", false)) {
            Thread {
                val report = kotlinx.coroutines.runBlocking { DebianManager.diagnostics() }
                android.util.Log.d("LLDroid", "DEBIAN_DIAG\n$report")
            }.start()
        }
        val cmd = intent.getStringExtra("debian_cmd")?.trim().orEmpty()
        if (cmd.isEmpty()) return
        Thread {
            val result = ActionExecutor.shell(
                command = cmd,
                timeoutMs = 600_000L,
                maxChars = 64_000,
                requestedBackend = "debian",
                show = true,
            )
            android.util.Log.d(
                "LLDroid",
                "DEBIAN_CMD exit=${result.exitCode} backend=${result.backend} " +
                    "terminal=${result.terminalId}\nSTDOUT:\n${result.stdout}\nSTDERR:\n${result.stderr}",
            )
        }.start()
    }

    override fun onStop() {
        AgentSession.flush()
        super.onStop()
    }
}

enum class OverlayScreen { SETTINGS, CHATS, LICENSES, TERMINAL, MEMORY, CONTEXT }

@Composable
fun LldroidApp(onEnableAccessibility: () -> Unit) {
    val stack = remember { mutableStateListOf<OverlayScreen>() }
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var navJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun push(s: OverlayScreen) {
        if (stack.isNotEmpty() && stack.last() == s) return
        focus.clearFocus()
        navJob?.cancel()
        stack.add(s)
        navJob = scope.launch {
            // Въезд справа: p 1 -> 0
            progress.snapTo(1f)
            progress.animateTo(
                0f,
                tween(durationMillis = 300, easing = FastOutSlowInEasing),
            )
        }
    }

    fun pop() {
        if (stack.isEmpty()) return
        navJob?.cancel()
        navJob = scope.launch {
            // Выезд вправо: p 0 -> 1
            progress.animateTo(
                1f,
                tween(durationMillis = 250, easing = FastOutSlowInEasing),
            )
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            progress.snapTo(0f)
        }
    }

    val canGoBack = stack.isNotEmpty()

    val terminalRequest = TerminalStore.openRequest
    LaunchedEffect(terminalRequest) {
        if (terminalRequest != null) {
            TerminalStore.selectedId = terminalRequest
            push(OverlayScreen.TERMINAL)
            TerminalStore.consumeOpenRequest()
        }
    }

    // BackHandler только для API < 33 (там нет предиктивного back).
    BackHandler(enabled = canGoBack && Build.VERSION.SDK_INT < 33) { pop() }

    PredictiveBackHandler(enabled = canGoBack && Build.VERSION.SDK_INT >= 33) { events ->
        try {
            events.collect { event ->
                progress.snapTo(event.progress.coerceIn(0f, 1f))
            }
            progress.animateTo(1f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            progress.snapTo(0f)
        } catch (e: CancellationException) {
            scope.launch {
                progress.animateTo(0f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
            }
            throw e
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.fillMaxSize(),
            ) {
                MainScreen(
                    onChats = { push(OverlayScreen.CHATS) },
                    onEnableAccessibility = onEnableAccessibility,
                    onContext = { push(OverlayScreen.CONTEXT) },
                )
                // Перехват ввода, пока открыт оверлей: главный экран не кликабелен.
                if (stack.isNotEmpty()) {
                    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                            ) {},
                    )
                }
            }

            // Стопка карт: нижний экран неподвижен и непрозрачен, верхний едет
            // за пальцем/анимацией. Фон рисуется внутри graphicsLayer, чтобы
            // непрозрачная подложка двигалась вместе с экраном, а не закрывала
            // предыдущий экран серым прямоугольником.
            stack.forEachIndexed { index, screen ->
                val isTop = index == stack.lastIndex
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = if (isTop) size.width * progress.value else 0f
                        }
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    when (screen) {
                        OverlayScreen.SETTINGS -> SettingsScreen(
                            onBack = { pop() },
                            onLicenses = { push(OverlayScreen.LICENSES) },
                            onMemory = { push(OverlayScreen.MEMORY) },
                        )
                        OverlayScreen.CHATS -> ChatsScreen(
                            onBack = { pop() },
                            onSettings = { push(OverlayScreen.SETTINGS) },
                        )
                        OverlayScreen.LICENSES -> LicensesScreen(onBack = { pop() })
                        OverlayScreen.TERMINAL -> TerminalScreen(onBack = { pop() })
                        OverlayScreen.MEMORY -> MemoryScreen(onBack = { pop() })
                        OverlayScreen.CONTEXT -> ContextScreen(onBack = { pop() })
                    }
                }
                if (!isTop) {
                    // Блокируем нижний экран стека и во время анимации.
                    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                            ) {},
                    )
                }
            }

            // Подтверждение shell/app launch поверх любого экрана.
            ConnectorApprovalDialog()
        }
    }
}

fun hasAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

fun openAllFilesSettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${ctx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {}
    }
}

@Composable
fun MainScreen(
    onChats: () -> Unit,
    onEnableAccessibility: () -> Unit,
    onContext: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val hapticView = LocalView.current
    LaunchedEffect(Unit) { AgentSession.init(ctx) }
    val messages = AgentSession.messages
    val contextCheckpoint = AgentSession.checkpoint
    val isRunning = AgentSession.isRunning
    val queued = AgentSession.queue
    var input by remember(AgentSession.currentId) { mutableStateOf(AgentSession.draft) }
    val provider = SettingsManager.activeProvider()
    var model by remember { mutableStateOf(SettingsManager.model(provider)) }
    var reasoning by remember { mutableStateOf(SettingsManager.reasoningLevel) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf(SettingsManager.models(provider.id)) }
    var modelError by remember { mutableStateOf("") }
    var loadingModels by remember { mutableStateOf(false) }
    var chatMenuOpen by remember { mutableStateOf(false) }
    var searchOpen by remember(AgentSession.currentId) { mutableStateOf(false) }
    var searchQuery by remember(AgentSession.currentId) { mutableStateOf("") }
    var searchIdx by remember(AgentSession.currentId) { mutableIntStateOf(0) }
    var selectionMode by remember(AgentSession.currentId) { mutableStateOf(false) }
    val selectedIds = remember(AgentSession.currentId) { mutableStateListOf<Long>() }
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    var pendingAttachments by remember { mutableStateOf<List<Attachment>>(emptyList()) }
    val attachPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val attachment = copyAttachment(ctx, uri)
            if (attachment != null) {
                pendingAttachments = pendingAttachments + attachment
            } else {
                android.widget.Toast.makeText(
                    ctx,
                    AppText.t("Не удалось прикрепить файл"),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    LaunchedEffect(provider.id) {
        model = SettingsManager.model(provider)
        modelList = SettingsManager.models(provider.id)
        reasoning = SettingsManager.reasoningLevel
    }
    val agentManager = remember(ctx) { AgentManager(ctx) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var stickToBottom by remember { mutableStateOf(true) }
    var unread by remember { mutableIntStateOf(0) }
    var lastSeen by remember { mutableIntStateOf(messages.size) }

    val searchTerm = searchQuery.trim()
    val searchHits = if (searchOpen && searchTerm.isNotEmpty()) {
        messages.mapIndexedNotNull { index, m ->
            if (m.id != 0L && m.plainText().contains(searchTerm, ignoreCase = true)) {
                index
            } else {
                null
            }
        }
    } else {
        emptyList()
    }
    LaunchedEffect(searchTerm) { searchIdx = 0 }
    LaunchedEffect(AgentSession.currentId) {
        searchOpen = false
        searchQuery = ""
        searchIdx = 0
        selectionMode = false
        selectedIds.clear()
        confirmDeleteSelection = false
    }
    val hitPosition = if (searchHits.isEmpty()) -1 else searchIdx.coerceIn(0, searchHits.size - 1)
    val highlightedId = if (hitPosition >= 0) {
        messages.getOrNull(searchHits[hitPosition])?.id
    } else {
        null
    }
    fun stepSearch(delta: Int) {
        if (searchHits.isEmpty()) return
        searchIdx = (searchIdx + delta + searchHits.size) % searchHits.size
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
        if (messages.isEmpty()) return
        if (animate) {
            listState.animateScrollToItem(messages.lastIndex)
            listState.animateScrollBy(100_000f)
        } else {
            // Во время стрима не запускаем анимацию на каждый дельта-пакет:
            // мгновенно встаём в конец после layout-прохода (без дёрганья).
            listState.scrollToItem(messages.lastIndex)
            withFrameNanos { }
            listState.scrollBy(100_000f)
        }
    }

    LaunchedEffect(AgentSession.currentId) {
        // Новый чат — сразу вниз, затем следим за стримингом.
        stickToBottom = true
        unread = 0
        lastSeen = messages.size
        scrollToBottom(animate = false)
        coroutineScope {
            launch {
                snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                    if (!scrolling) stickToBottom = !listState.canScrollForward
                }
            }
            launch {
                snapshotFlow {
                    val last = messages.lastOrNull()
                    val tailLen = last?.parts?.sumOf { part ->
                        when (part) {
                            is ChatPart.Text -> part.text.length
                            is ChatPart.Thinking -> part.text.length
                            is ChatPart.Tool -> part.card.title.length + part.card.detail.length
                            is ChatPart.AttachmentPart -> 1
                        }
                    } ?: 0
                    Triple(messages.size, last?.parts?.size ?: 0, tailLen)
                }.conflate().collect {
                    if (stickToBottom) {
                        lastSeen = messages.size
                        unread = 0
                        scrollToBottom(animate = false)
                    } else {
                        unread = (messages.size - lastSeen).coerceAtLeast(0)
                    }
                }
            }
        }
    }

    fun compactContextAction() {
        if (AgentSession.isRunning) {
            AgentSession.requestCompactDuringRun()
            android.widget.Toast.makeText(
                ctx,
                AppText.t("Сожму контекст на следующем шаге"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        } else if (!AgentSession.compacting) {
            scope.launch {
                val err = AgentSession.compactContextNow()
                android.widget.Toast.makeText(
                    ctx,
                    err ?: AppText.t("Контекст сжат"),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() && pendingAttachments.isEmpty()) return
        when (text.lowercase()) {
            "/compact", "/сжать" -> {
                input = ""
                AgentSession.updateDraft("")
                pendingAttachments = emptyList()
                compactContextAction()
                return
            }
            "/context", "/контекст" -> {
                input = ""
                AgentSession.updateDraft("")
                pendingAttachments = emptyList()
                onContext()
                return
            }
        }
        if (AgentSession.isRunning && pendingAttachments.isNotEmpty()) {
            android.widget.Toast.makeText(
                ctx,
                AppText.t("Дождитесь завершения задачи"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val attachments = pendingAttachments
        input = ""
        AgentSession.updateDraft("")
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

    Scaffold(
        modifier = Modifier.fillMaxSize(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.logo),
                        contentDescription = AppText.t("Логотип LLDroid"),
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Box {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 170.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { modelMenuOpen = true }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = model.ifBlank { AppText.t("Выбрать модель") },
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = AppText.t("Выбрать модель"),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Text(
                                text = if (ModelSupport.supportsReasoning(provider, model)) {
                                    "${provider.label} · R: ${AppText.t(reasoning.label)}"
                                } else {
                                    provider.label
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        DropdownMenu(
                            expanded = modelMenuOpen,
                            onDismissRequest = { modelMenuOpen = false },
                        ) {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 440.dp)
                                    .widthIn(min = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(4.dp),
                            ) {
                                Text(
                                    AppText.t("Модель"),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (modelList.isEmpty()) {
                                    Text(
                                        AppText.t("Список моделей пуст"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(
                                        onClick = {
                                            loadingModels = true
                                            modelError = ""
                                            scope.launch {
                                                try {
                                                    val key = SettingsManager.apiKey(provider)
                                                    if (key.isBlank() && provider.builtIn) {
                                                        modelError = AppText.t("Ключ не задан")
                                                    } else {
                                                        val list = LlmApi.listModels(provider, key)
                                                        if (list.isNotEmpty()) {
                                                            SettingsManager.setModels(
                                                                provider.id,
                                                                list,
                                                            )
                                                            modelList = list
                                                        } else {
                                                            modelError = AppText.t(
                                                                "Не удалось загрузить модели",
                                                            )
                                                        }
                                                    }
                                                } catch (e: Exception) {
                                                    modelError = e.message ?: "?"
                                                } finally {
                                                    loadingModels = false
                                                }
                                            }
                                        },
                                        enabled = !loadingModels,
                                    ) {
                                        Text(
                                            if (loadingModels) {
                                                AppText.t("Загрузка…")
                                            } else {
                                                AppText.t("Загрузить модели")
                                            },
                                        )
                                    }
                                } else {
                                    modelList.forEach { id ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    id,
                                                    maxLines = 1,
                                                    overflow =
                                                        androidx.compose.ui.text.style
                                                            .TextOverflow.Ellipsis,
                                                )
                                            },
                                            onClick = {
                                                SettingsManager.setModel(provider, id)
                                                model = id
                                                AgentSession.refreshContextUsage()
                                                modelMenuOpen = false
                                            },
                                        )
                                    }
                                }
                                if (modelError.isNotBlank()) {
                                    Text(
                                        modelError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                HorizontalDivider()
                                Text(
                                    AppText.t("Рассуждения"),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (ModelSupport.supportsReasoning(provider, model)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            AppText.t("Включить"),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Switch(
                                            checked = reasoning != ReasoningLevel.OFF,
                                            onCheckedChange = { on ->
                                                reasoning = if (on) {
                                                    ReasoningLevel.MEDIUM
                                                } else {
                                                    ReasoningLevel.OFF
                                                }
                                                SettingsManager.reasoningLevel = reasoning
                                                Haptics.tick(hapticView)
                                            },
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        listOf(
                                            ReasoningLevel.LOW,
                                            ReasoningLevel.MEDIUM,
                                            ReasoningLevel.HIGH,
                                        ).forEach { level ->
                                            FilterChip(
                                                selected = reasoning == level,
                                                onClick = {
                                                    reasoning = level
                                                    SettingsManager.reasoningLevel = level
                                                },
                                                label = {
                                                    Text(
                                                        AppText.t(level.label),
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        AppText.t("Модель не поддерживает рассуждения"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        IconButton(
                            onClick = { chatMenuOpen = true },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = AppText.t("Действия с чатом"),
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = chatMenuOpen,
                            onDismissRequest = { chatMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(AppText.t("Поделиться Markdown")) },
                                onClick = {
                                    chatMenuOpen = false
                                    sharePlainText(
                                        ctx,
                                        currentChatTitle(),
                                        ChatExport.toMarkdown(
                                            currentChatTitle(),
                                            messages.toList(),
                                        ),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(AppText.t("Поделиться JSON")) },
                                onClick = {
                                    chatMenuOpen = false
                                    sharePlainText(
                                        ctx,
                                        currentChatTitle(),
                                        ChatExport.toJson(
                                            currentChatTitle(),
                                            messages.toList(),
                                        ),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(AppText.t("Поиск по чату")) },
                                onClick = {
                                    chatMenuOpen = false
                                    searchOpen = !searchOpen
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(AppText.t("Выбрать сообщения")) },
                                onClick = {
                                    chatMenuOpen = false
                                    selectedIds.clear()
                                    selectionMode = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(AppText.t("Управление контекстом")) },
                                onClick = {
                                    chatMenuOpen = false
                                    onContext()
                                },
                            )
                        }
                    }
                    IconButton(
                        onClick = onChats,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            Icons.Default.Menu,
                            contentDescription = AppText.t("Чаты"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            if (!AgentSession.newChat()) {
                                android.widget.Toast.makeText(
                                    ctx,
                                    AppText.t("Дождитесь завершения задачи"),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        enabled = !isRunning,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = AppText.t("Новый чат"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }

            ContextUsageBar(
                used = AgentSession.contextUsedTokens,
                limit = AgentSession.contextLimitTokens,
                exact = AgentSession.contextExact,
                compacting = AgentSession.compacting,
                onOpen = onContext,
                onCompact = { compactContextAction() },
            )

            if (searchOpen) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                Box {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            AppText.t("Поиск…"),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        if (searchTerm.isNotEmpty()) {
                            Text(
                                if (searchHits.isEmpty()) {
                                    AppText.t("Нет совпадений")
                                } else {
                                    "${hitPosition + 1}/${searchHits.size}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val navMod = Modifier.semantics {
                            contentDescription = AppText.t("Навигация по совпадениям")
                        }
                        IconButton(
                            onClick = { stepSearch(-1) },
                            enabled = searchHits.isNotEmpty(),
                            modifier = Modifier.size(36.dp).then(navMod),
                        ) {
                            Text("↑", style = MaterialTheme.typography.titleMedium)
                        }
                        IconButton(
                            onClick = { stepSearch(1) },
                            enabled = searchHits.isNotEmpty(),
                            modifier = Modifier.size(36.dp).then(navMod),
                        ) {
                            Text("↓", style = MaterialTheme.typography.titleMedium)
                        }
                        IconButton(
                            onClick = {
                                searchOpen = false
                                searchQuery = ""
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = AppText.t("Закрыть"),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            if (selectionMode) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            AppText.f("Выбрано: {0}", selectedIds.size),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 4.dp),
                        )
                        TextButton(
                            onClick = {
                                val text = messages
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
                                    android.widget.Toast.makeText(
                                        ctx,
                                        AppText.t("Скопировано"),
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            enabled = selectedIds.isNotEmpty(),
                        ) {
                            Text(AppText.t("Копировать"))
                        }
                        TextButton(
                            onClick = { confirmDeleteSelection = true },
                            enabled = selectedIds.isNotEmpty() && !isRunning,
                        ) {
                            Text(
                                AppText.t("Удалить"),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        TextButton(
                            onClick = {
                                selectionMode = false
                                selectedIds.clear()
                            },
                        ) {
                            Text(AppText.t("Отмена"))
                        }
                    }
                }
            }
            if (confirmDeleteSelection) {
                AlertDialog(
                    onDismissRequest = { confirmDeleteSelection = false },
                    title = {
                        Text(AppText.f("Удалить сообщений: {0}?", selectedIds.size))
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                confirmDeleteSelection = false
                                agentManager.deleteMessages(selectedIds.toSet())
                                selectedIds.clear()
                                selectionMode = false
                            },
                        ) {
                            Text(
                                AppText.t("Удалить"),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDeleteSelection = false }) {
                            Text(AppText.t("Отмена"))
                        }
                    },
                )
            }

            val serviceReady = LldroidAccessibilityService.instance != null
            if (!serviceReady) {
                Button(onClick = onEnableAccessibility) {
                    Text(AppText.t("Включить сервис доступности"))
                }
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            var hasFiles by remember { mutableStateOf(hasAllFilesAccess()) }
            DisposableEffect(lifecycleOwner) {
                val obs = LifecycleEventObserver { _, e ->
                    if (e == Lifecycle.Event.ON_RESUME) hasFiles = hasAllFilesAccess()
                }
                lifecycleOwner.lifecycle.addObserver(obs)
                onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
            }
            if (!hasFiles) {
                OutlinedButton(onClick = { openAllFilesSettings(ctx) }) {
                    Text(AppText.t("Разрешить доступ к файлам"))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    itemsIndexed(
                        messages,
                        key = { _, msg -> "${AgentSession.currentId}_${msg.id}" },
                    ) { index, msg ->
                        val isHit = highlightedId != null && msg.id == highlightedId
                        val prevId = messages.getOrNull(index - 1)?.id ?: 0L
                        val cp = contextCheckpoint
                        val showCheckpoint = cp != null &&
                            msg.id > cp.coveredThroughId &&
                            prevId <= cp.coveredThroughId
                        val bubble: @Composable () -> Unit = {
                            Box(
                                modifier = if (isHit) {
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.tertiaryContainer
                                                .copy(alpha = 0.35f),
                                            RoundedCornerShape(12.dp),
                                        )
                                        .padding(4.dp)
                                } else {
                                    Modifier.fillMaxWidth()
                                },
                            ) {
                                ChatBubble(msg)
                            }
                        }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (showCheckpoint && cp != null) {
                                ContextCheckpointBanner(cp)
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                            if (selectionMode && msg.id != 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Checkbox(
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
                                        bubble()
                                    }
                                }
                            } else {
                                bubble()
                            }
                        }
                    }
                }
                if (!stickToBottom) {
                    BadgedBox(
                        badge = {
                            if (unread > 0) {
                                Badge { Text(unread.toString()) }
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp),
                    ) {
                        SmallFloatingActionButton(
                            onClick = {
                                stickToBottom = true
                                scope.launch { scrollToBottom(animate = true) }
                            },
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = AppText.t("Вниз"),
                            )
                        }
                    }
                }
            }

            val pendingCheckpoint = RunCheckpointStore.pending
            if (pendingCheckpoint != null &&
                pendingCheckpoint.chatId == AgentSession.currentId &&
                !isRunning
            ) {
                CheckpointBanner(pendingCheckpoint, agentManager)
            }

            if (queued.isNotEmpty()) {
                QueuePanel(agentManager)
            }

            if (pendingAttachments.isNotEmpty()) {
                PendingAttachmentsRow(
                    attachments = pendingAttachments,
                    onRemove = { pendingAttachments = pendingAttachments - it },
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    IconButton(
                        onClick = { attachPicker.launch(arrayOf("*/*")) },
                        enabled = !isRunning,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_attach),
                            contentDescription = AppText.t("Прикрепить файл"),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            AgentSession.updateDraft(it)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp, vertical = 12.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 6,
                        decorationBox = { inner ->
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (input.isEmpty()) {
                                    Text(
                                        text = AppText.t("Сообщение…"),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style
                                            .TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    if (isRunning) {
                        FilledIconButton(
                            onClick = { agentManager.stop() },
                            shape = CircleShape,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = AppText.t("Остановить")
                                },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(MaterialTheme.colorScheme.onErrorContainer),
                            )
                        }
                    }
                    if (!isRunning || input.isNotBlank()) {
                        FilledIconButton(
                            onClick = { send() },
                            enabled = input.isNotBlank() || pendingAttachments.isNotEmpty(),
                            shape = CircleShape,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (isRunning) {
                                    AppText.t("В очередь")
                                } else {
                                    AppText.t("Отправить")
                                },
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    AgentSession.pendingAsk?.let { ask -> AskUserDialog(ask) }
}

@Composable
private fun CheckpointBanner(checkpoint: RunCheckpoint, agentManager: AgentManager) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                AppText.t("Задача была прервана"),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Text(
                text = checkpoint.task.replace('\n', ' ').take(140),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { agentManager.dismissCheckpoint() }) {
                    Text(AppText.t("Удалить"))
                }
                TextButton(onClick = { agentManager.resumeCheckpoint(checkpoint) }) {
                    Text(AppText.t("Продолжить с места остановки"))
                }
            }
        }
    }
}

@Composable
private fun QueuePanel(agentManager: AgentManager) {
    val queue = AgentSession.queue
    if (queue.isEmpty()) return
    val isRunning = AgentSession.isRunning
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    AppText.f("В очереди: {0}", queue.size),
                    style = MaterialTheme.typography.labelLarge,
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
            queue.take(4).forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.text.replace('\n', ' ').take(90),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = { agentManager.sendQueuedNow(item.id) },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Text(
                            AppText.t("Сейчас"),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    TextButton(
                        onClick = { AgentSession.removeQueued(item.id) },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Text("×", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (queue.size > 4) {
                Text(
                    AppText.f("ещё {0}", queue.size - 4),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun ToolCardView(card: ToolCard, stateKey: String = "") {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(key = "tc:$stateKey") {
        mutableStateOf(false)
    }
    val mark = if (card.ok) "✓" else "✗"
    val markColor = if (card.ok) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Surface(
        onClick = { expanded = !expanded },
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(text = mark, color = markColor, style = mono)
                Text(
                    text = card.title,
                    style = mono,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (expanded) "▴" else "▾",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(6.dp))
                SelectionContainer {
                    Text(
                        text = card.detail,
                        style = mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                }
                if (card.terminalId != null) {
                    androidx.compose.material3.TextButton(
                        onClick = { TerminalStore.requestOpen(card.terminalId) },
                    ) {
                        Text(AppText.t("Открыть терминал"))
                    }
                }
            }
        }
    }
}

@Composable
fun PrivilegedToggleCard(
    title: String,
    description: String,
    use: Boolean,
    onUse: (Boolean) -> Unit,
    status: String,
    available: Boolean,
    onRequest: (() -> Unit)? = null,
) {
    val view = LocalView.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (use) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Switch(
                    checked = use && available,
                    onCheckedChange = {
                        Haptics.tick(view)
                        onUse(it)
                    },
                    enabled = available,
                )
            }
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onRequest != null) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(onClick = onRequest) {
                    Text(AppText.t("Запросить разрешение"))
                }
            }
        }
    }
}

@Composable
fun CollapsibleGroup(
    key: String,
    label: String,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(key = "cg:$key") {
        mutableStateOf(initiallyExpanded)
    }
    val arrow by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "cgArrow",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "▾",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.graphicsLayer { rotationZ = arrow },
            )
        }
        if (expanded) {
            Column(modifier = Modifier.padding(top = 4.dp)) { content() }
        }
    }
}

@Composable
fun ThoughtView(text: String, stateKey: String, live: Boolean = false) {
    var full by androidx.compose.runtime.saveable.rememberSaveable(key = "thought:$stateKey") {
        mutableStateOf(false)
    }
    var overflow by remember { mutableStateOf(false) }
    // Во время стрима в свёрнутом по высоте блоке показываем хвост мыслей,
    // а не только начало: новые рассуждения всегда остаются видимыми.
    val visible = if (live && !full && text.length > 1400) {
        "…" + text.takeLast(1400)
    } else {
        text
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(
                text = visible,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontStyle = FontStyle.Italic,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (full) Int.MAX_VALUE else 8,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                onTextLayout = { overflow = it.hasVisualOverflow },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (overflow || full) {
            TextButton(
                onClick = { full = !full },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(
                    text = if (full) {
                        AppText.t("Свернуть")
                    } else {
                        AppText.t("Показать полностью")
                    },
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
fun ActivityBlockView(block: ActivityBlock, live: Boolean = false) {
    val label = remember(block, AppText.language, live) {
        val base = activityLabel(block)
        if (live && block.thoughtCount > 0) {
            "$base · ${AppText.t("думает…")}"
        } else {
            base
        }
    }
    CollapsibleGroup(
        key = block.key,
        label = label,
        // Мысли и шаги по умолчанию свёрнуты, в том числе во время генерации:
        // пользователь раскрывает их сам, если нужно.
        initiallyExpanded = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            block.entries.forEachIndexed { idx, part ->
                when (part) {
                    is ChatPart.Thinking -> ThoughtView(
                        text = part.text,
                        stateKey = "${block.key}:p$idx",
                        live = live,
                    )
                    is ChatPart.Tool -> ToolCardView(
                        card = part.card,
                        stateKey = "${block.key}:p$idx",
                    )
                    is ChatPart.AttachmentPart -> Unit
                    is ChatPart.Text -> Unit
                }
            }
        }
    }
}

@Composable
private fun AskUserDialog(ask: AgentSession.AskRequest) {
    var value by remember(ask.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { AgentSession.cancelAsk() },
        title = { Text(AppText.t("Вопрос от агента")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.question)
                ask.options.forEach { option ->
                    AssistChip(
                        onClick = { AgentSession.answerAsk(option) },
                        label = { Text(option) },
                    )
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(AppText.t("Ответ")) },
                    singleLine = true,
                    visualTransformation = if (ask.secret) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { AgentSession.answerAsk(value) },
                enabled = value.isNotBlank(),
            ) {
                Text(AppText.t("Отправить"))
            }
        },
        dismissButton = {
            TextButton(onClick = { AgentSession.cancelAsk() }) {
                Text(AppText.t("Отмена"))
            }
        },
    )
}

@Composable
private fun StreamingMarkdown(text: String) {
    val latest by rememberUpdatedState(text)
    var rendered by remember { mutableStateOf(text) }
    // Не перерисовываем Markdown на каждый токен: обновляем кадр ~10 раз/с.
    // Длинный стрим показываем простым текстом, финальный Markdown — после завершения.
    LaunchedEffect(Unit) {
        while (true) {
            val interval = if (rendered.length > 8000) 220L else 90L
            kotlinx.coroutines.delay(interval)
            val next = latest
            if (next.length != rendered.length) rendered = next
        }
    }
    val caughtUp = rendered.length >= text.length
    val body = if (caughtUp) "$rendered ▌" else rendered
    if (rendered.length > 4000) {
        SelectionContainer {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    } else {
        MarkdownMessage(text = body)
    }
}

@Composable
private fun ContextUsageBar(
    used: Int,
    limit: Int,
    exact: Boolean,
    compacting: Boolean,
    onOpen: () -> Unit,
    onCompact: () -> Unit,
) {
    val safeLimit = limit.coerceAtLeast(1)
    val fraction = (used.toFloat() / safeLimit).coerceIn(0f, 1f)
    val percent = ((used.toLong() * 100L) / safeLimit).toInt().coerceAtLeast(if (used > 0) 1 else 0)
    val color = when {
        percent >= 85 -> MaterialTheme.colorScheme.error
        percent >= 60 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onOpen() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val fill = if (used > 0) fraction.coerceAtLeast(0.01f) else 0f
                if (fill > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fill)
                            .fillMaxHeight()
                            .background(color),
                    )
                }
            }
            Text(
                text = AppText.f(
                    "Контекст: {0}% · {1}{2} / {3}",
                    percent,
                    if (exact) "" else "~",
                    formatTokens(used),
                    formatTokens(safeLimit),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (percent >= 85) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
        TextButton(
            onClick = onCompact,
            enabled = !compacting,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.heightIn(min = 28.dp),
        ) {
            Text(
                text = if (compacting) AppText.t("Сжимаю…") else AppText.t("Сжать"),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isRunning = AgentSession.isRunning
    val compacting = AgentSession.compacting
    val checkpoint = AgentSession.checkpoint
    val live = AgentSession.liveContextOverview
    val usedState = AgentSession.contextUsedTokens
    val limitState = AgentSession.contextLimitTokens
    val exactState = AgentSession.contextExact
    var autoCompact by remember { mutableStateOf(SettingsManager.autoCompact) }
    var expandedIndex by remember { mutableStateOf(-1) }
    val fallback = remember(isRunning, checkpoint, compacting, usedState, limitState, exactState) {
        AgentSession.buildContextOverview()
    }
    val ov = if (isRunning) (live ?: fallback) else fallback
    val triggerPercent = ((ov.autoTriggerTokens.toLong() * 100L) / ov.limitTokens.coerceAtLeast(1))
        .toInt()
        .coerceIn(1, 100)
    val fraction = (ov.usedTokens.toFloat() / ov.limitTokens.coerceAtLeast(1)).coerceIn(0f, 1f)
    val color = when {
        ov.percent >= 85 -> MaterialTheme.colorScheme.error
        ov.percent >= 60 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(AppText.t("Управление контекстом")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = AppText.t("Назад"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            AppText.f("Заполнено {0}%", ov.percent),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            val fill = if (ov.usedTokens > 0) {
                                fraction.coerceAtLeast(0.01f)
                            } else {
                                0f
                            }
                            if (fill > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fill)
                                        .fillMaxHeight()
                                        .background(color),
                                )
                            }
                        }
                        Text(
                            AppText.f(
                                "{0} / {1} токенов{2}",
                                formatTokens(ov.usedTokens),
                                formatTokens(ov.limitTokens),
                                if (ov.exact) "" else " " + AppText.t("(оценка)"),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            AppText.f(
                                "Автосжатие: порог {0} ({1}% окна)",
                                formatTokens(ov.autoTriggerTokens),
                                triggerPercent,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                AppText.t("Автосжатие контекста"),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = autoCompact,
                                onCheckedChange = {
                                    autoCompact = it
                                    SettingsManager.autoCompact = it
                                },
                            )
                        }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            if (isRunning) {
                                AgentSession.requestCompactDuringRun()
                                android.widget.Toast.makeText(
                                    ctx,
                                    AppText.t("Сожму контекст на следующем шаге"),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            } else if (!AgentSession.compacting) {
                                scope.launch {
                                    val err = AgentSession.compactContextNow()
                                    android.widget.Toast.makeText(
                                        ctx,
                                        err ?: AppText.t("Контекст сжат"),
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                        enabled = !compacting,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (compacting) {
                                AppText.t("Сжимаю…")
                            } else {
                                AppText.t("Сжать контекст")
                            },
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            AgentSession.clearCheckpoint()
                            android.widget.Toast.makeText(
                                ctx,
                                AppText.t("Чекпойнт сброшен"),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                        enabled = checkpoint != null && !isRunning && !compacting,
                    ) {
                        Text(AppText.t("Сбросить"))
                    }
                }
            }
            if (checkpoint != null) {
                item(key = "checkpoint") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                AppText.t("Чекпойнт"),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                AppText.f(
                                    "Хвост сохранён с сообщения #{0}, покрыто до #{1}",
                                    checkpoint.keepFromId,
                                    checkpoint.coveredThroughId,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                checkpoint.summary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        AppText.f("Состав контекста ({0})", ov.entries.size),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        AppText.t(
                            "Нажмите на запись, чтобы развернуть. /compact — сжать, /context — открыть этот экран.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            itemsIndexed(ov.entries, key = { _, e -> e.index }) { _, entry ->
                val expanded = expandedIndex == entry.index
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            expandedIndex = if (expanded) -1 else entry.index
                        },
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                contextKindLabel(entry.kind),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                AppText.f("{0} ток.", entry.tokens),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            entry.preview,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        if (entry.chars > entry.preview.length) {
                            Text(
                                if (expanded) {
                                    AppText.f(
                                        "Показаны первые {0} из {1} символов",
                                        entry.preview.length,
                                        entry.chars,
                                    )
                                } else {
                                    AppText.f(
                                        "{0} симв. · нажмите, чтобы развернуть",
                                        entry.chars,
                                    )
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun contextKindLabel(kind: String): String = when (kind) {
    "system" -> AppText.t("Системный промпт")
    "memory" -> AppText.t("Память")
    "checkpoint" -> AppText.t("Чекпойнт")
    "goal" -> AppText.t("Цель")
    "history_user" -> AppText.t("История · пользователь")
    "history_assistant" -> AppText.t("История · агент")
    "observation" -> AppText.t("Экран / наблюдение")
    "assistant" -> AppText.t("Ответ модели")
    "tool" -> AppText.t("Результат инструмента")
    else -> AppText.t("Сообщение")
}

private fun formatTokens(n: Int): String = when {
    n >= 1_000_000 -> {
        if (n % 1_000_000 == 0) {
            "${n / 1_000_000}M"
        } else {
            val m = String.format(java.util.Locale.US, "%.2f", n / 1_000_000.0)
                .trimEnd('0')
                .trimEnd('.')
            "${m}M"
        }
    }
    n >= 10_000 -> "${n / 1000}k"
    n >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", n / 1000f)
    else -> n.toString()
}

@Composable
private fun ContextCheckpointBanner(cp: ContextCheckpoint) {
    var expanded by remember(cp) { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = AppText.t("Контекст сжат"),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (expanded) "▲" else "▼",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (expanded) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.padding(12.dp)) {
                    MarkdownMessage(text = cp.summary)
                }
            }
        }
    }
}

@Composable
fun ChatBubble(msg: ChatMessage) {
    when (msg.role) {
        ChatRole.USER -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .padding(start = 24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (msg.plainText().isNotBlank()) {
                            Text(
                                text = msg.plainText(),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        UserAttachmentGrid(
                            msg.parts.filterIsInstance<ChatPart.AttachmentPart>(),
                        )
                    }
                }
                MessageFooter(msg)
            }
        }
        ChatRole.AGENT -> {
            Column(modifier = Modifier.fillMaxWidth()) {
                val parts = msg.parts
                if (parts.isEmpty() && msg.streaming) {
                    Text(
                        text = "▌",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    return@Column
                }
                val blocks = remember(msg.parts, msg.streaming) { buildChatBlocks(msg) }
                val lastTextBlock = blocks.lastOrNull() as? TextBlock
                val liveActivity = if (msg.streaming) blocks.lastOrNull { it is ActivityBlock } else null
                blocks.forEachIndexed { idx, block ->
                    androidx.compose.runtime.key(block.key) {
                        when (block) {
                            is TextBlock -> {
                                val caret = msg.streaming && block === lastTextBlock
                                if (caret) {
                                    StreamingMarkdown(block.text)
                                } else {
                                    MarkdownMessage(block.text)
                                }
                            }
                            is ActivityBlock -> ActivityBlockView(
                                block,
                                live = block === liveActivity,
                            )
                        }
                    }
                    if (idx != blocks.lastIndex) {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
                val lastPart = msg.parts.lastOrNull()
                if (msg.streaming && lastTextBlock == null && lastPart !is ChatPart.Thinking) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "▌",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                MessageFooter(msg)
            }
        }
    }
}

@Composable
private fun PendingAttachmentsRow(
    attachments: List<Attachment>,
    onRemove: (Attachment) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attachments.forEach { attachment ->
            AttachmentTile(
                attachment = attachment,
                modifier = Modifier.size(64.dp),
                onRemove = { onRemove(attachment) },
            )
        }
    }
}

@Composable
private fun AttachmentTile(
    attachment: Attachment,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val isImage = attachment.mime.startsWith("image/")
    val bitmap = if (isImage) {
        remember(attachment.path) { decodeAttachment(attachment.path, 512) }
    } else {
        null
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = attachment.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(6.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_attach),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    attachment.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Clear,
                    contentDescription = AppText.t("Убрать"),
                    tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun UserAttachmentGrid(parts: List<ChatPart.AttachmentPart>) {
    if (parts.isEmpty()) return
    val attachments = parts.map { it.attachment }
    val images = attachments.filter { it.mime.startsWith("image/") }
    val files = attachments.filterNot { it.mime.startsWith("image/") }
    var preview by remember { mutableStateOf<Attachment?>(null) }

    if (images.size == 1) {
        val bitmap = remember(images[0].path) { decodeAttachment(images[0].path, 1024) }
        val ratio = if (bitmap != null && bitmap.height > 0) {
            (bitmap.width.toFloat() / bitmap.height).coerceIn(0.7f, 1.8f)
        } else {
            4f / 3f
        }
        AttachmentTile(
            attachment = images[0],
            modifier = Modifier
                .width(220.dp)
                .aspectRatio(ratio),
            onClick = { preview = images[0] },
        )
    } else if (images.size > 1) {
        images.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { attachment ->
                    AttachmentTile(
                        attachment = attachment,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                        onClick = { preview = attachment },
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    files.forEach { attachment ->
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_attach),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        attachment.name,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text(
                        formatBytes(attachment.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    preview?.let { attachment ->
        AttachmentPreviewDialog(attachment) { preview = null }
    }
}

@Composable
private fun AttachmentPreviewDialog(attachment: Attachment, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Box(contentAlignment = Alignment.TopEnd) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                val bitmap = remember(attachment.path) {
                    decodeAttachment(attachment.path, 2048)
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = attachment.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        attachment.name,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .padding(12.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Clear,
                    contentDescription = AppText.t("Закрыть"),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun decodeAttachment(path: String, maxDimension: Int = 1024): android.graphics.Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    } catch (_: Exception) {
        null
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

@Composable
private fun MessageFooter(msg: ChatMessage) {
    if (msg.streaming) return
    val status = when (msg.status) {
        MessageStatus.ERROR -> AppText.t("Ошибка")
        MessageStatus.STOPPED -> AppText.t("Остановлено")
        MessageStatus.INCOMPLETE -> AppText.t("Не подтверждено")
        else -> null
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val time = if (msg.createdAt > 0L) {
            java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(msg.createdAt))
        } else {
            ""
        }
        val meta = buildList {
            if (time.isNotBlank()) add(time)
            if (msg.role == ChatRole.AGENT && msg.model.isNotBlank()) add(msg.model)
        }.joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 2.dp),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (status != null) {
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = when (msg.status) {
                    MessageStatus.ERROR -> MaterialTheme.colorScheme.error
                    MessageStatus.INCOMPLETE -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (msg.plainText().isNotBlank() && msg.id != 0L) {
            MessageActions(msg)
        }
    }
}

@Composable
private fun MessageActions(msg: ChatMessage) {
    var expanded by remember { mutableStateOf(false) }
    var editOpen by remember { mutableStateOf(false) }
    var editText by remember(msg.id) { mutableStateOf(msg.plainText()) }
    var deleteOpen by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val view = LocalView.current
    val agentManager = remember(ctx) { AgentManager(ctx) }
    val isRunning = AgentSession.isRunning
    val isUser = msg.role == ChatRole.USER && msg.id != 0L
    val isLastAgent = msg.role == ChatRole.AGENT && msg.id != 0L &&
        AgentSession.messages.lastOrNull { it.role == ChatRole.AGENT }?.id == msg.id
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = AppText.t("Действия с сообщением"),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(AppText.t("Копировать")) },
                onClick = {
                    expanded = false
                    copyMessage(ctx, msg)
                    Haptics.tick(view)
                },
            )
            DropdownMenuItem(
                text = { Text(AppText.t("Поделиться")) },
                onClick = {
                    expanded = false
                    sharePlainText(
                        ctx,
                        AppText.t("Сообщение"),
                        ChatExport.singleMessageText(msg),
                    )
                },
            )
            if (isLastAgent) {
                DropdownMenuItem(
                    text = { Text(AppText.t("Повторить")) },
                    onClick = {
                        expanded = false
                        Haptics.tick(view)
                        agentManager.retry(msg.id)
                    },
                )
            }
            if (isUser && !isRunning) {
                DropdownMenuItem(
                    text = { Text(AppText.t("Изменить и отправить")) },
                    onClick = {
                        expanded = false
                        editText = msg.plainText()
                        editOpen = true
                    },
                )
            }
            if (!isRunning) {
                DropdownMenuItem(
                    text = {
                        Text(
                            AppText.t("Удалить"),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        expanded = false
                        deleteOpen = true
                    },
                )
            }
        }
    }
    if (editOpen) {
        AlertDialog(
            onDismissRequest = { editOpen = false },
            title = { Text(AppText.t("Изменить и отправить")) },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 8,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val text = editText.trim()
                        if (text.isNotEmpty()) {
                            editOpen = false
                            agentManager.editAndResend(msg.id, text)
                        }
                    },
                    enabled = editText.isNotBlank(),
                ) {
                    Text(AppText.t("Отправить"))
                }
            },
            dismissButton = {
                TextButton(onClick = { editOpen = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
    if (deleteOpen) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text(AppText.t("Удалить сообщение?")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteOpen = false
                        agentManager.deleteMessage(msg.id)
                    },
                ) {
                    Text(
                        AppText.t("Удалить"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteOpen = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
}

private fun sharePlainText(context: Context, subject: String, text: String) {
    if (text.isBlank()) return
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, AppText.t("Поделиться")))
}

private fun copyMessage(context: Context, msg: ChatMessage) {
    val text = msg.plainText()
    if (text.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("LLDroid", text))
    android.widget.Toast.makeText(
        context,
        AppText.t("Скопировано"),
        android.widget.Toast.LENGTH_SHORT,
    ).show()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onLicenses: () -> Unit,
    onMemory: () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(AppText.t("Настройки")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = AppText.t("Назад"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                AppText.t("Язык"),
                style = MaterialTheme.typography.titleMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { lang ->
                    FilterChip(
                        selected = AppText.language == lang,
                        onClick = {
                            SettingsManager.language = lang
                            AppText.select(lang)
                        },
                        label = { Text(lang.nativeLabel) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val context = LocalContext.current

            Text(
                "API",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                AppText.t(
                    "Ключи хранятся локально на устройстве и не попадают в APK. " +
                        "Выберите провайдера и сохраните его ключ.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            var providers by remember { mutableStateOf(SettingsManager.providers()) }
            var provider by remember { mutableStateOf(SettingsManager.activeProvider()) }
            var providerMenu by remember { mutableStateOf(false) }
            var keyInput by remember(provider.id) { mutableStateOf(SettingsManager.apiKey(provider)) }
            var modelInput by remember(provider.id) { mutableStateOf(SettingsManager.model(provider)) }
            var savedKey by remember(provider.id) { mutableStateOf(SettingsManager.apiKey(provider)) }
            var savedModel by remember(provider.id) { mutableStateOf(SettingsManager.model(provider)) }
            var modelMenu by remember { mutableStateOf(false) }
            var modelOptions by remember(provider.id) {
                mutableStateOf(SettingsManager.models(provider.id))
            }
            var modelsLoading by remember(provider.id) { mutableStateOf(false) }
            var modelsError by remember(provider.id) { mutableStateOf<String?>(null) }
            var providerDialog by remember { mutableStateOf(false) }
            var editingProvider by remember { mutableStateOf<ProviderConfig?>(null) }
            var deleteProvider by remember { mutableStateOf<ProviderConfig?>(null) }

            fun selectProvider(next: ProviderConfig) {
                provider = next
                SettingsManager.providerId = next.id
                keyInput = SettingsManager.apiKey(next)
                modelInput = SettingsManager.model(next)
                savedKey = keyInput
                savedModel = modelInput
                modelMenu = false
            }

            val settingsScope = rememberCoroutineScope()

            LaunchedEffect(provider.id, provider.baseUrl, savedKey) {
                if (modelsLoading) return@LaunchedEffect
                if (provider.builtIn && savedKey.isBlank()) return@LaunchedEffect
                if (!SettingsManager.shouldRefreshModels(provider.id)) return@LaunchedEffect
                modelsLoading = true
                modelsError = null
                try {
                    val ids = LlmApi.listModels(provider, savedKey)
                    if (ids.isEmpty()) {
                        modelsError = AppText.t("Провайдер не вернул моделей")
                    } else {
                        SettingsManager.setModels(provider.id, ids)
                        modelOptions = ids
                        if (modelInput.isBlank()) {
                            modelInput = ids.firstOrNull().orEmpty()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    modelsError = e.message
                        ?: AppText.t("Не удалось загрузить модели")
                } finally {
                    modelsLoading = false
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { providerMenu = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(provider.label)
                    Spacer(modifier = Modifier.weight(1f))
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = AppText.t("Выбрать провайдера"),
                    )
                }
                DropdownMenu(
                    expanded = providerMenu,
                    onDismissRequest = { providerMenu = false },
                ) {
                    providers.forEach { p ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(p.label)
                                    if (!p.builtIn) {
                                        Text(
                                            AppText.t("OpenAI-совместимый"),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            onClick = {
                                selectProvider(p)
                                providerMenu = false
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(AppText.t("Добавить провайдера…")) },
                        onClick = {
                            editingProvider = null
                            providerDialog = true
                            providerMenu = false
                        },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        editingProvider = null
                        providerDialog = true
                    },
                ) {
                    Text(AppText.t("Добавить провайдера"))
                }
                if (!provider.builtIn) {
                    TextButton(
                        onClick = {
                            editingProvider = provider
                            providerDialog = true
                        },
                    ) {
                        Text(AppText.t("Изменить"))
                    }
                    TextButton(onClick = { deleteProvider = provider }) {
                        Text(AppText.t("Удалить"))
                    }
                }
            }

            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(AppText.f("API-ключ {0}", provider.label)) },
                singleLine = true,
                visualTransformation =
                    androidx.compose.ui.text.input.PasswordVisualTransformation(),
            )
            val effectiveModel = modelInput.trim()
            OutlinedTextField(
                value = modelInput,
                onValueChange = { modelInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(AppText.t("Модель (ID)")) },
                placeholder = {
                    Text(AppText.t("Загрузите модели или введите ID вручную"))
                },
                singleLine = true,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        val target = provider
                        settingsScope.launch {
                            modelsLoading = true
                            modelsError = null
                            try {
                                val ids = LlmApi.listModels(target, keyInput)
                                if (provider.id != target.id) return@launch
                                if (ids.isEmpty()) {
                                    modelsError = AppText.t("Провайдер не вернул моделей")
                                } else {
                                    SettingsManager.setModels(target.id, ids)
                                    modelOptions = ids
                                    if (modelInput.isBlank()) {
                                        modelInput = ids.firstOrNull().orEmpty()
                                    }
                                }
                            } catch (e: Exception) {
                                if (provider.id != target.id) return@launch
                                modelsError = e.message
                                    ?: AppText.t("Не удалось загрузить модели")
                            } finally {
                                if (provider.id == target.id) modelsLoading = false
                            }
                        }
                    },
                    enabled = !modelsLoading && (keyInput.isNotBlank() || !provider.builtIn),
                ) {
                    if (modelsLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(AppText.t("Загрузить модели"))
                    }
                }
                if (modelOptions.isNotEmpty()) {
                    Box {
                        TextButton(onClick = { modelMenu = true }) {
                            Text(
                                AppText.f(
                                    "Выбрать из загруженных ({0})",
                                    modelOptions.size,
                                ),
                            )
                        }
                        DropdownMenu(
                            expanded = modelMenu,
                            onDismissRequest = { modelMenu = false },
                        ) {
                            modelOptions.forEach { id ->
                                DropdownMenuItem(
                                    text = { Text(id) },
                                    onClick = {
                                        modelInput = id
                                        modelMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
            modelsError?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (effectiveModel.isBlank()) {
                Text(
                    text = AppText.t("Модель не выбрана — загрузите список или введите ID."),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = AppText.f("ID: {0}", effectiveModel),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val vision = ModelSupport.supportsVision(provider, effectiveModel)
                key(effectiveModel, vision) {
                    Text(
                        text = AppText.t(
                            if (vision) {
                                "Модель поддерживает изображения — see доступен"
                            } else {
                                "Модель без зрения — see будет недоступен"
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (vision) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (savedKey.isBlank()) {
                        AppText.t("Ключ не задан")
                    } else {
                        AppText.t("Ключ сохранён")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        SettingsManager.setApiKey(provider, keyInput)
                        SettingsManager.setModel(provider, modelInput)
                        savedKey = SettingsManager.apiKey(provider)
                        savedModel = SettingsManager.model(provider)
                        keyInput = savedKey
                        modelInput = savedModel
                        android.widget.Toast.makeText(
                            context,
                            AppText.f("Сохранено: {0}", provider.label),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    },
                    enabled = keyInput.trim() != savedKey || modelInput.trim() != savedModel,
                ) {
                    Text(AppText.t("Сохранить"))
                }
            }

            if (providerDialog) {
                ProviderDialog(
                    initial = editingProvider,
                    onDismiss = { providerDialog = false },
                    onSaved = { config ->
                        providers = SettingsManager.providers()
                        SettingsManager.markModelsStale(config.id)
                        selectProvider(config)
                        modelOptions = SettingsManager.models(config.id)
                        providerDialog = false
                    },
                )
            }
            deleteProvider?.let { target ->
                AlertDialog(
                    onDismissRequest = { deleteProvider = null },
                    title = { Text(AppText.t("Удалить провайдера?")) },
                    text = {
                        Text(
                            AppText.f(
                                "Провайдер {0} и его ключ будут удалены.",
                                target.label,
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                SettingsManager.removeCustomProvider(target.id)
                                providers = SettingsManager.providers()
                                selectProvider(SettingsManager.activeProvider())
                                deleteProvider = null
                            },
                        ) {
                            Text(AppText.t("Удалить"))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { deleteProvider = null }) {
                            Text(AppText.t("Отмена"))
                        }
                    },
                )
            }

            WebSearchSettingsSection()
            ConnectorSettingsSection()

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                AppText.t("Лимит действий"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                AppText.t("Максимум шагов агента на одну задачу."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var limit by remember { mutableStateOf(SettingsManager.actionLimit) }
            var unlimited by remember {
                mutableStateOf(limit == SettingsManager.UNLIMITED_ACTION_LIMIT)
            }
            var index by remember {
                mutableStateOf(ActionLimitScale.indexForLimit(limit))
            }
            val hapticView = LocalView.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        AppText.t("Безлимит"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        AppText.t("Не ограничивать число шагов агента."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = unlimited,
                    onCheckedChange = { checked ->
                        unlimited = checked
                        limit = if (checked) {
                            SettingsManager.UNLIMITED_ACTION_LIMIT
                        } else {
                            ActionLimitScale.limitForIndex(index)
                        }
                        SettingsManager.actionLimit = limit
                        Haptics.tick(hapticView)
                    },
                )
            }
            Text(
                AppText.f(
                    "Текущий лимит: {0}",
                    if (unlimited) AppText.t("Безлимит") else limit.toString(),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!unlimited) {
                val sliderColors = SliderDefaults.colors()
                Slider(
                    value = index.toFloat(),
                    onValueChange = { raw ->
                        val newIndex = raw.roundToInt()
                            .coerceIn(0, ActionLimitScale.MAX_INDEX)
                        if (newIndex != index) {
                            index = newIndex
                            limit = ActionLimitScale.limitForIndex(newIndex)
                            // Системный тактильный отклик на каждое деление шкалы.
                            Haptics.tick(hapticView)
                        }
                    },
                    onValueChangeFinished = {
                        SettingsManager.actionLimit = limit
                    },
                    valueRange = 0f..ActionLimitScale.MAX_INDEX.toFloat(),
                    // Без точек: 50 делений на телефоне всё равно не читаются.
                    steps = 0,
                    colors = sliderColors,
                    track = { sliderState ->
                        SliderDefaults.Track(
                            sliderState = sliderState,
                            colors = sliderColors,
                            enabled = true,
                            drawStopIndicator = null,
                            // Без зазора у ползунка: иначе короткий край шкалы
                            // рядом с началом/концом просто не рисуется.
                            thumbTrackGapSize = 0.dp,
                            trackInsideCornerSize = 0.dp,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        ActionLimitScale.limitForIndex(0).toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        ActionLimitScale.limitForIndex(ActionLimitScale.MAX_INDEX).toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                AppText.t("Расширенный доступ"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                AppText.t(
                    "Привилегированные бэкенды для shell: logcat и диагностика с полными правами.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val lifecycleOwner = LocalLifecycleOwner.current
            var accessTick by remember { mutableStateOf(0) }
            DisposableEffect(lifecycleOwner) {
                val obs = LifecycleEventObserver { _, e ->
                    if (e == Lifecycle.Event.ON_RESUME) accessTick++
                }
                lifecycleOwner.lifecycle.addObserver(obs)
                onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
            }
            var rootStatus by remember(accessTick) { mutableStateOf("проверка…") }
            var shizukuStatus by remember(accessTick) { mutableStateOf("проверка…") }
            var rootOk by remember(accessTick) { mutableStateOf(false) }
            var shizukuOk by remember(accessTick) { mutableStateOf(false) }
            var shizukuNeedsPermission by remember(accessTick) { mutableStateOf(false) }
            var useRoot by remember(accessTick) { mutableStateOf(SettingsManager.useRoot) }
            var useShizuku by remember(accessTick) { mutableStateOf(SettingsManager.useShizuku) }
            LaunchedEffect(accessTick) {
                val r: Boolean
                val shAvailable: Boolean
                val shGranted: Boolean
                withContext(Dispatchers.IO) {
                    r = ActionExecutor.rootAvailable()
                    shAvailable = ShizukuBridge.available()
                    shGranted = ShizukuBridge.granted()
                }
                // Присваиваем уже на main-контексте LaunchedEffect.
                rootOk = r
                shizukuOk = shAvailable && shGranted
                shizukuNeedsPermission = shAvailable && !shGranted
                rootStatus = if (r) "root доступен" else "root не найден"
                shizukuStatus = when {
                    !shAvailable -> "Shizuku не запущен"
                    shGranted -> "разрешено"
                    else -> "требуется разрешение"
                }
                useRoot = SettingsManager.useRoot
                useShizuku = SettingsManager.useShizuku
                if (!r && SettingsManager.useRoot) {
                    SettingsManager.useRoot = false
                    useRoot = false
                }
                if (!shGranted && SettingsManager.useShizuku) {
                    SettingsManager.useShizuku = false
                    useShizuku = false
                }
            }
            PrivilegedToggleCard(
                title = AppText.t("Root-доступ"),
                description = AppText.t(
                    "Полные права (UID 0). Требует рутованного устройства.",
                ),
                use = useRoot,
                onUse = {
                    SettingsManager.useRoot = it
                    useRoot = it
                },
                status = AppText.t(rootStatus),
                available = rootOk,
            )
            PrivilegedToggleCard(
                title = "Shizuku",
                description = AppText.t(
                    "Shell-права ADB без root. Нужно приложение Shizuku.",
                ),
                use = useShizuku,
                onUse = {
                    SettingsManager.useShizuku = it
                    useShizuku = it
                },
                status = AppText.t(shizukuStatus),
                available = shizukuOk,
                onRequest = if (shizukuNeedsPermission) {
                    { ShizukuBridge.request() }
                } else null,
            )

            Spacer(modifier = Modifier.height(16.dp))

            HorizontalDivider()

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                AppText.t("Интерфейс"),
                style = MaterialTheme.typography.titleMedium,
            )
            var bubbleEnabled by remember {
                mutableStateOf(SettingsManager.bubbleEnabled)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        AppText.t("Плавающий индикатор"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        AppText.t(
                            "Круглая кнопка поверх приложений: тап — чат, " +
                                "перетаскивание — смена места, × — скрыть.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = bubbleEnabled,
                    onCheckedChange = {
                        bubbleEnabled = it
                        SettingsManager.bubbleEnabled = it
                        LldroidAccessibilityService.instance?.refreshBubbleVisibility()
                        Haptics.tick(hapticView)
                    },
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            var allowLocalWeb by remember {
                mutableStateOf(SettingsManager.allowLocalWeb)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        AppText.t("Разрешить localhost и LAN"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        AppText.t(
                            "webfetch сможет открывать локальные dev-серверы " +
                                "(127.0.0.1, 192.168.x.x). Включайте осознанно.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = allowLocalWeb,
                    onCheckedChange = {
                        allowLocalWeb = it
                        SettingsManager.allowLocalWeb = it
                        Haptics.tick(hapticView)
                    },
                )
            }

            DebianSettingsSection()

            Spacer(modifier = Modifier.height(8.dp))

            HorizontalDivider()

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                AppText.t("Память"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                AppText.t(
                    "Факты, предпочтения и пути, которые агент подмешивает в каждый запрос.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onMemory,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(AppText.t("Открыть память"))
            }

            Spacer(modifier = Modifier.height(8.dp))

            HorizontalDivider()

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                AppText.t("О программе"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "LLDroid Agent v${BuildConfig.VERSION_NAME}\nLLM API · Kotlin+Compose",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val uriHandler = LocalUriHandler.current
                OutlinedButton(
                    onClick = {
                        uriHandler.openUri("https://github.com/YaKtoTo/LLDroid")
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("GitHub", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onLicenses,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(AppText.t("Лицензии"), maxLines = 1)
                }
            }
        }
    }
}

private fun copyAttachment(context: Context, uri: Uri): Attachment? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    var name = "file"
    try {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0) ?: name
            }
        }
    } catch (_: Exception) {
    }
    val safe = name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(80).ifBlank { "file" }
    val dir = File(context.filesDir, "attachments").apply { mkdirs() }
    val dest = File(dir, "${UUID.randomUUID()}_$safe")
    return try {
        resolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        if (dest.length() > 25_000_000L) {
            dest.delete()
            null
        } else {
            Attachment(dest.absolutePath, name, mime, dest.length())
        }
    } catch (_: Exception) {
        dest.delete()
        null
    }
}

private fun dayBucket(ts: Long): Int {
    if (ts <= 0L) return 2
    val d = java.time.Instant.ofEpochMilli(ts)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
    val today = java.time.LocalDate.now()
    return when (d) {
        today -> 0
        today.minusDays(1) -> 1
        else -> 2
    }
}

private fun chatTimeLabel(ts: Long): String {
    if (ts <= 0L) return ""
    val zdt = java.time.Instant.ofEpochMilli(ts)
        .atZone(java.time.ZoneId.systemDefault())
    return when (dayBucket(ts)) {
        0 -> java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(zdt)
        1 -> AppText.t("Вчера")
        else -> java.time.format.DateTimeFormatter.ofPattern("dd.MM.yy").format(zdt)
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ChatsScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val chats = AgentSession.chats
    val currentId = AgentSession.currentId
    var menuFor by remember { mutableStateOf<ConvMeta?>(null) }

    LaunchedEffect(Unit) {
        AgentSession.init(ctx)
        AgentSession.refreshChatsNow()
    }

    menuFor?.let { target ->
        var name by remember(target.id) {
            mutableStateOf(target.title.ifBlank { AppText.t("Новый чат") })
        }
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(AppText.t("Чат")) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(AppText.t("Название")) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        AgentSession.renameChat(target.id, name)
                        menuFor = null
                    },
                ) { Text(AppText.t("Сохранить")) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            if (AgentSession.deleteChat(target.id)) {
                                menuFor = null
                            } else {
                                android.widget.Toast.makeText(
                                    ctx,
                                    AppText.t("Нельзя удалить во время работы"),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    ) {
                        Text(
                            AppText.t("Удалить"),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    TextButton(onClick = { menuFor = null }) {
                        Text(AppText.t("Отмена"))
                    }
                }
            },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(AppText.t("Чаты")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = AppText.t("Назад"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = AppText.t("Настройки"),
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedButton(
                onClick = {
                    if (!AgentSession.newChat()) {
                        android.widget.Toast.makeText(
                            ctx,
                            AppText.t("Дождитесь завершения задачи"),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        onBack()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(AppText.t("Новый чат"))
            }

            if (chats.isEmpty()) {
                Text(
                    AppText.t("Пока нет чатов"),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }

            val sorted = chats.sortedByDescending { it.updatedAt }

            // Плоский список строк (заголовок/чат) — без мутабельного состояния в айтемах.
            data class ChatRow(val key: String, val header: String?, val meta: ConvMeta?)

            val rows = mutableListOf<ChatRow>()
            var lastBucket = -1
            sorted.forEach { meta ->
                val bucket = dayBucket(meta.updatedAt)
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    rows.add(
                        ChatRow(
                            key = "h_${meta.id}",
                            header = when (bucket) {
                                0 -> AppText.t("Сегодня")
                                1 -> AppText.t("Вчера")
                                else -> AppText.t("Ранее")
                            },
                            meta = null,
                        ),
                    )
                }
                rows.add(ChatRow(key = meta.id, header = null, meta = meta))
            }

            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(rows, key = { _, r -> r.key }) { _, row ->
                    val meta = row.meta
                    if (meta == null) {
                        Text(
                            text = row.header.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        if (AgentSession.openChat(meta.id)) {
                                            onBack()
                                        } else {
                                            android.widget.Toast.makeText(
                                                ctx,
                                                AppText.t("Дождитесь завершения задачи"),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                    onLongClick = { menuFor = meta },
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = meta.title.ifBlank { AppText.t("Новый чат") },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (meta.id == currentId) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                                ),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                text = chatTimeLabel(meta.updatedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

