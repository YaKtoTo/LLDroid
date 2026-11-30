package com.lldroid.agent

import android.content.Context
import android.net.Uri
import android.os.Build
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
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.lldroid.agent.ui.theme.LldroidTheme
import com.lldroid.agent.connector.ConnectorSettingsSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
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
    }

    override fun onStop() {
        AgentSession.flush()
        super.onStop()
    }
}

enum class OverlayScreen { SETTINGS, CHATS }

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
            // Смещения читаются в draw-фазе (graphicsLayer) — без recomposition на каждый кадр.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = progress.value
                        translationX = if (stack.isNotEmpty()) -size.width * 0.22f * (1f - p) else 0f
                        alpha = if (stack.isNotEmpty()) 1f - 0.35f * (1f - p) else 1f
                    },
            ) {
                MainScreen(
                    onChats = { push(OverlayScreen.CHATS) },
                    onEnableAccessibility = onEnableAccessibility,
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

            // Рендерим весь стек: нижний экран виден при драге верхнего.
            stack.forEachIndexed { index, screen ->
                val isTop = index == stack.lastIndex
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = if (isTop) {
                                size.width * progress.value
                            } else {
                                -size.width * 0.22f * (1f - progress.value)
                            }
                            alpha = if (isTop) 1f else 1f - 0.35f * (1f - progress.value)
                        },
                ) {
                    when (screen) {
                        OverlayScreen.SETTINGS -> SettingsScreen(onBack = { pop() })
                        OverlayScreen.CHATS -> ChatsScreen(
                            onBack = { pop() },
                            onSettings = { push(OverlayScreen.SETTINGS) },
                        )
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
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AgentSession.init(ctx) }
    val messages = AgentSession.messages
    val isRunning = AgentSession.isRunning
    var input by remember { mutableStateOf("") }
    val agentManager = remember(ctx) { AgentManager(ctx) }
    val mode = SettingsManager.visionMode
    val listState = rememberLazyListState()
    var stickToBottom by remember { mutableStateOf(true) }

    suspend fun scrollToBottom(animate: Boolean) {
        if (messages.isEmpty()) return
        if (animate) {
            listState.animateScrollToItem(messages.lastIndex)
            listState.animateScrollBy(100_000f)
        } else {
            listState.scrollToItem(messages.lastIndex)
            listState.scrollBy(100_000f)
        }
    }

    LaunchedEffect(AgentSession.currentId) {
        // Новый чат — сразу вниз, затем следим за стримингом.
        stickToBottom = true
        scrollToBottom(animate = false)
        coroutineScope {
            launch {
                snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                    if (!scrolling) stickToBottom = !listState.canScrollForward
                }
            }
            launch {
                snapshotFlow {
                    val last = messages.lastOrNull()?.parts?.lastOrNull()
                    val tailLen = when (last) {
                        is ChatPart.Text -> last.text.length
                        is ChatPart.Thinking -> last.text.length
                        else -> 0
                    }
                    Triple(messages.size, messages.lastOrNull()?.parts?.size ?: 0, tailLen)
                }.collect {
                    if (stickToBottom) scrollToBottom(animate = true)
                }
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || AgentSession.isRunning) return
        input = ""
        agentManager.runTask(text, AgentSession.historyForLlm())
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
                    Text("LLDroid Agent", style = MaterialTheme.typography.headlineMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onChats,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Default.Menu,
                            contentDescription = AppText.t("Чаты"),
                            modifier = Modifier.size(30.dp),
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
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = AppText.t("Новый чат"),
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    AppText.visionChip(mode.label),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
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

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(messages, key = { "${AgentSession.currentId}_${it.id}" }) { msg ->
                    ChatBubble(msg)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    label = { Text(AppText.t("Сообщение…")) },
                    enabled = !isRunning,
                    singleLine = false,
                    minLines = 1,
                    maxLines = 6,
                )
                if (isRunning) {
                    Button(
                        onClick = { agentManager.stop() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(AppText.t("Стоп"))
                    }
                } else {
                    Button(
                        onClick = { send() },
                        enabled = input.isNotBlank(),
                    ) {
                        Text(AppText.t("Отправить"))
                    }
                }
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
                Switch(checked = use && available, onCheckedChange = onUse, enabled = available)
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
    content: @Composable () -> Unit,
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(key = "cg:$key") {
        mutableStateOf(false)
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
        androidx.compose.animation.AnimatedVisibility(
            visible = expanded,
            enter = androidx.compose.animation.expandVertically() +
                    androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically() +
                    androidx.compose.animation.fadeOut(),
        ) {
            Column(modifier = Modifier.padding(top = 4.dp)) { content() }
        }
    }
}

@Composable
fun ThoughtView(text: String, stateKey: String) {
    var full by androidx.compose.runtime.saveable.rememberSaveable(key = "thought:$stateKey") {
        mutableStateOf(false)
    }
    var overflow by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(
                text = text,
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
fun ActivityBlockView(block: ActivityBlock) {
    val label = remember(block, AppText.language) { activityLabel(block) }
    CollapsibleGroup(key = block.key, label = label) {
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
                    )
                    is ChatPart.Tool -> ToolCardView(
                        card = part.card,
                        stateKey = "${block.key}:p$idx",
                    )
                    is ChatPart.Text -> Unit
                }
            }
        }
    }
}

@Composable
fun ChatBubble(msg: ChatMessage) {
    when (msg.role) {
        ChatRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .padding(start = 24.dp),
                ) {
                    Text(
                        text = msg.plainText(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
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
                blocks.forEachIndexed { idx, block ->
                    androidx.compose.runtime.key(block.key) {
                        when (block) {
                            is TextBlock -> {
                                val caret = msg.streaming && block === lastTextBlock
                                SelectionContainer {
                                    Text(
                                        text = if (caret) block.text + " ▌" else block.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                            is ActivityBlock -> ActivityBlockView(block)
                        }
                    }
                    if (idx != blocks.lastIndex) {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
                if (msg.streaming && lastTextBlock == null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "▌",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    var selected by remember { mutableStateOf(SettingsManager.visionMode) }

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

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                AppText.t("Режим зрения"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                AppText.t("Как агент видит экран. Меняй, если элементы не находятся."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))

            val context = LocalContext.current
            Column(modifier = Modifier.selectableGroup()) {
                VisionMode.entries.forEach { mode ->
                    val implemented = mode == VisionMode.A11Y || mode == VisionMode.TESSERACT
                    val status = when (mode) {
                        VisionMode.A11Y -> AppText.t("Активен")
                        VisionMode.SHIZUKU -> AppText.t("Не реализовано")
                        VisionMode.TESSERACT -> when (val s = TesseractVisionProvider.statusState.value) {
                            TesseractVisionProvider.Status.Idle -> AppText.t("Не запущен")
                            TesseractVisionProvider.Status.Downloading ->
                                AppText.t("Скачивание данных…")
                            TesseractVisionProvider.Status.Ready -> AppText.t("Готов")
                            is TesseractVisionProvider.Status.Failed ->
                                AppText.f("Ошибка: {0}", s.msg.take(60))
                        }
                        VisionMode.VISION_LLM -> AppText.t("Не реализовано")
                    }
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .selectable(
                                selected = selected == mode,
                                enabled = implemented,
                                onClick = {
                                    selected = mode
                                    SettingsManager.visionMode = mode
                                    if (mode == VisionMode.TESSERACT) {
                                        TesseractVisionProvider.init(context)
                                    }
                                },
                                role = Role.RadioButton,
                            ),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected == mode)
                                MaterialTheme.colorScheme.primaryContainer
                            else
                                MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    mode.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                RadioButton(
                                    selected = selected == mode,
                                    onClick = null,
                                    enabled = implemented,
                                )
                            }
                            Text(
                                mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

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

            var provider by remember { mutableStateOf(SettingsManager.llmProvider) }
            var providerMenu by remember { mutableStateOf(false) }
            var keyInput by remember(provider) { mutableStateOf(SettingsManager.apiKey(provider)) }
            var modelInput by remember(provider) { mutableStateOf(SettingsManager.model(provider)) }
            var savedKey by remember(provider) { mutableStateOf(SettingsManager.apiKey(provider)) }
            var savedModel by remember(provider) { mutableStateOf(SettingsManager.model(provider)) }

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
                    LlmProvider.entries.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.label) },
                            onClick = {
                                provider = p
                                SettingsManager.llmProvider = p
                                providerMenu = false
                            },
                        )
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
            OutlinedTextField(
                value = modelInput,
                onValueChange = { modelInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(AppText.t("Модель")) },
                placeholder = { Text(provider.defaultModel) },
                singleLine = true,
            )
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
            Text(
                AppText.f("Текущий лимит: {0}", limit),
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = limit.toFloat(),
                onValueChange = {
                    limit = it.roundToInt()
                        .coerceIn(SettingsManager.MIN_ACTION_LIMIT, SettingsManager.MAX_ACTION_LIMIT)
                },
                onValueChangeFinished = {
                    SettingsManager.actionLimit = limit
                },
                valueRange = SettingsManager.MIN_ACTION_LIMIT.toFloat()..
                        SettingsManager.MAX_ACTION_LIMIT.toFloat(),
                steps = (SettingsManager.MAX_ACTION_LIMIT - SettingsManager.MIN_ACTION_LIMIT) / 10 - 1,
                modifier = Modifier.fillMaxWidth(),
            )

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
                AppText.t("О программе"),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "LLDroid Agent v${BuildConfig.VERSION_NAME}\nLLM API · Kotlin+Compose",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
