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
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.lldroid.agent.ui.theme.LldroidTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
        AgentSession.init(applicationContext)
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
}

@Composable
fun LldroidApp(onEnableAccessibility: () -> Unit) {
    var showSettings by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    fun openSettings() {
        if (showSettings) return
        showSettings = true
        scope.launch { progress.animateTo(1f, tween(durationMillis = 260)) }
    }

    fun closeSettings() {
        scope.launch {
            progress.animateTo(0f, tween(durationMillis = 220))
            showSettings = false
        }
    }

    BackHandler(enabled = showSettings) { closeSettings() }

    PredictiveBackHandler(enabled = showSettings) { events ->
        try {
            events.collect { event ->
                progress.snapTo((1f - event.progress).coerceIn(0f, 1f))
            }
            progress.animateTo(0f, tween(durationMillis = 160))
            showSettings = false
        } catch (e: CancellationException) {
            // Жест отменён → корутина уже cancelled, поэтому возвращаем в независимом scope.
            scope.launch { progress.animateTo(1f, tween(durationMillis = 160)) }
            throw e
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val width = maxWidth
            val p = progress.value.coerceIn(0f, 1f)
            val mainShift = if (showSettings) -width * 0.22f * p else 0.dp
            val mainAlpha = if (showSettings) 1f - 0.35f * p else 1f

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .offset(x = mainShift)
                    .alpha(mainAlpha),
            ) {
                MainScreen(
                    onSettings = { openSettings() },
                    onEnableAccessibility = onEnableAccessibility,
                )
            }

            if (showSettings) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset(x = width * (1f - p)),
                ) {
                    SettingsScreen(onBack = { closeSettings() })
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
fun MainScreen(onSettings: () -> Unit, onEnableAccessibility: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AgentSession.init(ctx) }
    val messages = AgentSession.messages
    val isRunning = AgentSession.isRunning
    var input by remember { mutableStateOf("") }
    val agentManager = remember(ctx) { AgentManager(ctx) }
    val mode = SettingsManager.visionMode
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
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
                        contentDescription = "LLDroid logo",
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Text("LLDroid Agent", style = MaterialTheme.typography.headlineMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { AgentSession.clear() },
                        enabled = !isRunning,
                    ) {
                        Text("New chat")
                    }
                    IconButton(
                        onClick = onSettings,
                        modifier = Modifier.size(56.dp),
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Settings",
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    "Vision: ${mode.label}",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            if (!LldroidAccessibilityService.isReady()) {
                Button(onClick = onEnableAccessibility) {
                    Text("Enable Accessibility Service")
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
                    Text("Разрешить доступ к файлам")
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
                items(messages, key = { it.id }) { msg ->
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
                    label = { Text("Сообщение…") },
                    enabled = !isRunning,
                    singleLine = true,
                )
                if (isRunning) {
                    Button(
                        onClick = { agentManager.stop() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        onClick = { send() },
                        enabled = input.isNotBlank(),
                    ) {
                        Text("Send")
                    }
                }
            }
        }
    }
}

@Composable
fun ToolCardView(card: ToolCard) {
    var expanded by remember { mutableStateOf(false) }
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
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        status,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(checked = use, onCheckedChange = onUse)
                }
            }
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onRequest != null) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(onClick = onRequest) {
                    Text("Запросить разрешение")
                }
            }
        }
    }
}

@Composable
fun ThinkingView(thinking: String, streaming: Boolean) {
    var expanded by remember { mutableStateOf(true) }
    LaunchedEffect(streaming) {
        expanded = streaming
    }
    Column {
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = PaddingValues(0.dp),
        ) {
            Text(
                text = if (expanded) "💭 Ход мыслей ▴" else "💭 Ход мыслей ▾",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            SelectionContainer {
                Text(
                    text = thinking.trimStart('\n'),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontStyle = FontStyle.Italic,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                    modifier = Modifier.fillMaxWidth(0.85f),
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(0.95f),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (msg.streaming) "Агент · работает…" else "Агент",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            if (msg.createdAt > 0) {
                                val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(msg.createdAt))
                                Text(
                                    text = time,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        if (msg.parts.isEmpty() && msg.streaming) {
                            Text(
                                text = "▌",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        msg.parts.forEachIndexed { index, part ->
                            val isLast = index == msg.parts.lastIndex
                            when (part) {
                                is ChatPart.Text -> {
                                    SelectionContainer {
                                        Text(
                                            text = if (msg.streaming && isLast) part.text + " ▌" else part.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                                is ChatPart.Tool -> {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    ToolCardView(part.card)
                                    Spacer(modifier = Modifier.height(2.dp))
                                }
                                is ChatPart.Thinking -> {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    ThinkingView(
                                        thinking = part.text,
                                        streaming = msg.streaming && isLast,
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        ChatRole.SYSTEM -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = msg.plainText(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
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
                "Vision Mode",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "How the agent sees the screen. Change if UI elements are not detected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))

            val context = LocalContext.current
            Column(modifier = Modifier.selectableGroup()) {
                VisionMode.entries.forEach { mode ->
                    val status = when (mode) {
                        VisionMode.A11Y -> "Active"
                        VisionMode.SHIZUKU -> "Not implemented"
                        VisionMode.TESSERACT -> when (val s = TesseractVisionProvider.statusState.value) {
                            TesseractVisionProvider.Status.Idle -> "Not started"
                            TesseractVisionProvider.Status.Downloading -> "Downloading data…"
                            TesseractVisionProvider.Status.Ready -> "Ready"
                            is TesseractVisionProvider.Status.Failed -> "Error: ${s.msg.take(60)}"
                        }
                        VisionMode.VISION_LLM -> "Not implemented"
                    }
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .selectable(
                                selected = selected == mode,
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
                                )
                                RadioButton(
                                    selected = selected == mode,
                                    onClick = null,
                                )
                            }
                            Text(
                                mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            AssistChip(
                                onClick = {},
                                label = { Text(status, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "Лимит действий",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "Максимум шагов агента на одну задачу.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var limit by remember { mutableStateOf(SettingsManager.actionLimit) }
            Text(
                "Текущий лимит: $limit",
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = limit.toFloat(),
                onValueChange = {
                    limit = it.roundToInt()
                        .coerceIn(SettingsManager.MIN_ACTION_LIMIT, SettingsManager.MAX_ACTION_LIMIT)
                    SettingsManager.actionLimit = limit
                },
                valueRange = SettingsManager.MIN_ACTION_LIMIT.toFloat()..
                        SettingsManager.MAX_ACTION_LIMIT.toFloat(),
                steps = (SettingsManager.MAX_ACTION_LIMIT - SettingsManager.MIN_ACTION_LIMIT) / 10 - 1,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "Расширенный доступ",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "Привилегированные бэкенды для shell: logcat и диагностика с полными правами.",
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
            LaunchedEffect(accessTick) {
                withContext(Dispatchers.IO) {
                    rootStatus = if (ActionExecutor.rootAvailable()) "root доступен" else "root не найден"
                    shizukuStatus = when {
                        !ShizukuBridge.available() -> "Shizuku не запущен"
                        ShizukuBridge.granted() -> "разрешено"
                        else -> "требуется разрешение"
                    }
                }
            }
            PrivilegedToggleCard(
                title = "Root-доступ",
                description = "Полные права (UID 0). Требует рутованного устройства.",
                use = SettingsManager.useRoot,
                onUse = { SettingsManager.useRoot = it },
                status = rootStatus,
            )
            PrivilegedToggleCard(
                title = "Shizuku",
                description = "Shell-права ADB без root. Нужно приложение Shizuku.",
                use = SettingsManager.useShizuku,
                onUse = { SettingsManager.useShizuku = it },
                status = shizukuStatus,
                onRequest = if (!ShizukuBridge.granted()) {
                    { ShizukuBridge.request() }
                } else null,
            )

            Spacer(modifier = Modifier.height(16.dp))

            HorizontalDivider()

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "About",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "LLDroid Agent v0.1.0\nDeepSeek API · Kotlin+Compose",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
