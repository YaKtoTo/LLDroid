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
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.lldroid.agent.ui.theme.LldroidTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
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

    AnimatedContent(
        targetState = showSettings,
        transitionSpec = {
            val enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn()
            val exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut()
            val backEnter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn()
            val backExit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
            if (targetState) {
                (enter togetherWith exit).using(SizeTransform(clip = false))
            } else {
                (backEnter togetherWith backExit).using(SizeTransform(clip = false))
            }
        },
        label = "settingsNav",
    ) { settings ->
        if (settings) {
            SettingsScreen(onBack = { showSettings = false })
        } else {
            MainScreen(
                onSettings = { showSettings = true },
                onEnableAccessibility = onEnableAccessibility,
            )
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
    val messages = remember {
        val loaded = ChatStore.load(ctx)
        if (loaded.isEmpty()) {
            mutableStateListOf(
                ChatMessage(
                    id = 0L,
                    role = ChatRole.AGENT,
                    text = "LLDroid готов. Опишите задачу — буду действовать и показывать каждый шаг.",
                ),
            )
        } else {
            loaded.toMutableStateList()
        }
    }
    var input by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }
    var nextId by remember { mutableStateOf((messages.maxOfOrNull { it.id } ?: 0L) + 1) }
    val agentManager = remember { AgentManager() }
    val mode = SettingsManager.visionMode
    val listState = rememberLazyListState()

    fun persist() = ChatStore.save(ctx, messages)

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    fun appendAgent(agentId: Long, step: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            text = (cur.text + "\n" + step).take(6000),
            streaming = true,
        )
        persist()
    }

    fun appendCard(agentId: Long, card: ToolCard) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            cards = (cur.cards + card).takeLast(60),
            streaming = true,
        )
        persist()
    }

    fun appendThinking(agentId: Long, line: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(
            thinking = (cur.thinking + "\n" + line).take(4000),
            streaming = true,
        )
        persist()
    }

    fun setReply(agentId: Long, reply: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        messages[idx] = cur.copy(text = reply, streaming = true)
        persist()
    }

    fun finishAgent(agentId: Long, result: String) {
        val idx = messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        val cur = messages[idx]
        val base = cur.text.removePrefix("…").trimStart('\n')
        val finalText = when {
            result.isBlank() || base.trim() == result.trim() -> base.ifBlank { result }
            base.isBlank() -> result
            else -> "$base\n\n$result"
        }
        messages[idx] = cur.copy(text = finalText, streaming = false)
        persist()
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || isRunning) return
        val history = messages
            .filter { it.role != ChatRole.SYSTEM && !it.streaming }
            .takeLast(10)
            .map { msg ->
                val parts = listOf(
                    msg.text,
                    msg.thinking.take(200).ifBlank { null },
                    msg.cards.joinToString("\n") { card ->
                        "[${card.title}] ${card.detail} (${if (card.ok) "OK" else "FAIL"})"
                    }.ifBlank { null },
                ).filterNotNull()
                AgentCore.ChatTurn(
                    if (msg.role == ChatRole.USER) "user" else "assistant",
                    parts.joinToString("\n").take(800),
                )
            }
        messages.add(ChatMessage(id = nextId++, role = ChatRole.USER, text = text))
        val agentId = nextId++
        messages.add(ChatMessage(id = agentId, role = ChatRole.AGENT, text = "…", streaming = true))
        input = ""
        isRunning = true
        persist()
        agentManager.runTask(
            task = text,
            history = history,
            onEvent = { event ->
                when (event) {
                    is AgentCore.AgentEvent.Thinking ->
                        appendThinking(agentId, event.text.take(300))
                    is AgentCore.AgentEvent.ToolCall ->
                        appendCard(agentId, ToolCard(event.title, event.detail, event.ok))
                    is AgentCore.AgentEvent.Note ->
                        appendAgent(agentId, event.text)
                    is AgentCore.AgentEvent.Reply ->
                        setReply(agentId, event.text)
                    AgentCore.AgentEvent.Verifying ->
                        appendAgent(agentId, "🔍 Проверяю результат…")
                }
            },
            onResult = { result ->
                finishAgent(agentId, result)
                isRunning = false
            },
        )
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
                        onClick = {
                            if (!isRunning) {
                                messages.clear()
                                messages.add(
                                    ChatMessage(
                                        id = nextId++,
                                        role = ChatRole.AGENT,
                                        text = "Новый чат. Опишите задачу.",
                                    ),
                                )
                                persist()
                            }
                        },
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
                        onClick = {
                            agentManager.stop()
                            val idx = messages.indexOfLast { it.streaming }
                            if (idx >= 0) {
                                val cur = messages[idx]
                                messages[idx] = cur.copy(
                                    text = cur.text + "\n\nSTOPPED by user",
                                    streaming = false,
                                )
                                persist()
                            }
                            isRunning = false
                        },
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
    val mark = if (card.ok) "✓" else "✗"
    val markColor = if (card.ok) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = mark,
                color = markColor,
                style = MaterialTheme.typography.bodyMedium,
            )
            Column {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Text(
                    text = card.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun PrivilegedAccessCard(title: String, description: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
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
                AssistChip(
                    onClick = {},
                    label = { Text("Не реализовано", style = MaterialTheme.typography.labelSmall) },
                )
            }
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                        text = msg.text,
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
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(0.95f),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (msg.text.isNotBlank()) {
                            SelectionContainer {
                                Text(
                                    text = if (msg.streaming) msg.text + " ▌" else msg.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        msg.cards.forEach { card ->
                            Spacer(modifier = Modifier.height(6.dp))
                            ToolCardView(card)
                        }
                        if (msg.thinking.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            ThinkingView(thinking = msg.thinking, streaming = msg.streaming)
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
                    text = msg.text,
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
                "Привилегированные мосты для файлов и системы. Пока не реализованы.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivilegedAccessCard(
                title = "Root-доступ",
                description = "Полный доступ (UID 0): система, чужие данные. Требует рутованного устройства.",
            )
            PrivilegedAccessCard(
                title = "Shizuku",
                description = "Shell-привилегии: файлы, uiautomator, настройки. Требует приложение Shizuku и спаривание.",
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
