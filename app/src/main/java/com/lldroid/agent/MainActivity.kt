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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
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

enum class OverlayScreen { SETTINGS, CHATS }

@Composable
fun LldroidApp(onEnableAccessibility: () -> Unit) {
    val stack = remember { mutableStateListOf<OverlayScreen>() }
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    fun push(s: OverlayScreen) {
        if (stack.size >= 2) return
        stack.add(s)
        scope.launch {
            // Въезд справа: p 1 -> 0
            progress.snapTo(1f)
            progress.animateTo(
                0f,
                tween(durationMillis = 300, easing = FastOutSlowInEasing),
            )
        }
    }

    fun pop() {
        scope.launch {
            // Выезд вправо: p 0 -> 1
            progress.animateTo(
                1f,
                tween(durationMillis = 250, easing = FastOutSlowInEasing),
            )
            stack.removeAt(stack.lastIndex)
        }
    }

    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    PredictiveBackHandler(enabled = stack.isNotEmpty()) { events ->
        try {
            events.collect { event ->
                progress.snapTo(event.progress.coerceIn(0f, 1f))
            }
            progress.animateTo(1f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
            stack.removeAt(stack.lastIndex)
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
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Смещения читаются в draw-фазе (graphicsLayer) — без recomposition на каждый кадр.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = progress.value
                        translationX = if (stack.isNotEmpty()) -size.width * 0.22f * p else 0f
                        alpha = if (stack.isNotEmpty()) 1f - 0.35f * p else 1f
                    },
            ) {
                MainScreen(
                    onChats = { push(OverlayScreen.CHATS) },
                    onEnableAccessibility = onEnableAccessibility,
                )
            }

            if (stack.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationX = size.width * progress.value },
                ) {
                    when (stack.last()) {
                        OverlayScreen.SETTINGS -> SettingsScreen(onBack = { pop() })
                        OverlayScreen.CHATS -> ChatsScreen(
                            onBack = { pop() },
                            onSettings = { push(OverlayScreen.SETTINGS) },
                        )
                    }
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
                    IconButton(
                        onClick = onChats,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Default.Menu,
                            contentDescription = "Чаты",
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            if (!AgentSession.newChat()) {
                                android.widget.Toast.makeText(
                                    ctx,
                                    "Дождитесь завершения задачи",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        enabled = !isRunning,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Новый чат",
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
fun CollapsibleGroup(
    key: Any,
    label: String,
    content: @Composable () -> Unit,
) {
    var expanded by remember(key) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
        )
        if (expanded) {
            Spacer(modifier = Modifier.height(4.dp))
            content()
        }
    }
}

private fun thoughtLabel(n: Int): String = when {
    n % 10 == 1 && n % 100 != 11 -> "мысль"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "мысли"
    else -> "мыслей"
}

private fun toolRu(title: String): String {
    val base = title.substringBefore("(").trim()
    return when (base) {
        "tap" -> "Тап"
        "swipe" -> "Свайп"
        "shell" -> "Оболочка"
        "screenshot" -> "Скриншот"
        "launch_app" -> "Запуск приложения"
        "input_text" -> "Ввод"
        "press_key" -> "Клавиша"
        "press_recents" -> "Недавние"
        "wait" -> "Пауза"
        else -> base.ifBlank { "Действие" }
    }
}

private fun toolGroupLabel(tools: List<ChatPart.Tool>): String {
    val counts = LinkedHashMap<String, Int>()
    tools.forEach { counts.merge(toolRu(it.card.title), 1, Int::plus) }
    val items = counts.entries.map { "${it.value} ${it.key}" }
    val joined = if (items.size > 1) {
        items.dropLast(1).joinToString(", ") + " и " + items.last()
    } else {
        items.first()
    }
    return "Использовано $joined"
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
            Column(modifier = Modifier.fillMaxWidth()) {
                val parts = msg.parts
                if (parts.isEmpty() && msg.streaming) {
                    Text(
                        text = "▌",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                var i = 0
                while (i < parts.size) {
                    val part = parts[i]
                    when (part) {
                        is ChatPart.Text -> {
                            SelectionContainer {
                                Text(
                                    text = if (msg.streaming && i == parts.lastIndex) {
                                        part.text + " ▌"
                                    } else {
                                        part.text
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            i++
                        }
                        is ChatPart.Thinking -> {
                            var j = i
                            val buf = StringBuilder()
                            while (j < parts.size && parts[j] is ChatPart.Thinking) {
                                buf.appendLine((parts[j] as ChatPart.Thinking).text)
                                j++
                            }
                            val n = j - i
                            CollapsibleGroup(
                                key = "th$i",
                                label = "Использовано $n ${thoughtLabel(n)}",
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = buf.toString().trim(),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontStyle = FontStyle.Italic,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            i = j
                        }
                        is ChatPart.Tool -> {
                            var j = i
                            val run = mutableListOf<ChatPart.Tool>()
                            while (j < parts.size && parts[j] is ChatPart.Tool) {
                                run.add(parts[j] as ChatPart.Tool)
                                j++
                            }
                            CollapsibleGroup(
                                key = "tool$i",
                                label = toolGroupLabel(run),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    run.forEach { ToolCardView(it.card) }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            i = j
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
    val d = java.time.Instant.ofEpochMilli(ts)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
    return when (dayBucket(ts)) {
        0 -> java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(d.atStartOfDay().plusSeconds(java.time.Instant.ofEpochMilli(ts).epochSecond % 86400))
        1 -> "Вчера"
        else -> java.time.format.DateTimeFormatter.ofPattern("dd.MM.yy").format(d)
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ChatsScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val chats = AgentSession.chats
    val currentId = AgentSession.currentId
    val isRunning = AgentSession.isRunning
    var menuFor by remember { mutableStateOf<ConvMeta?>(null) }

    LaunchedEffect(Unit) { AgentSession.init(ctx) }

    menuFor?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.title.ifBlank { "Новый чат" }) }
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text("Чат") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Название") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        AgentSession.renameChat(target.id, name)
                        menuFor = null
                    },
                ) { Text("Сохранить") }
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
                                    "Нельзя удалить во время работы",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    ) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { menuFor = null }) { Text("Отмена") }
                }
            },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Чаты") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Settings",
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
                            "Дождитесь завершения задачи",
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
                Text("Новый чат")
            }

            if (chats.isEmpty()) {
                Text(
                    "Пока нет чатов",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }

            val sorted = chats.sortedByDescending { it.updatedAt }
            var lastBucket = -1
            androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.fillMaxSize()) {
                itemsIndexed(sorted, key = { _, it -> it.id }) { _, meta ->
                    val bucket = dayBucket(meta.updatedAt)
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        Text(
                            text = when (bucket) {
                                0 -> "Сегодня"
                                1 -> "Вчера"
                                else -> "Ранее"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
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
                                            "Дождитесь завершения задачи",
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                                onLongClick = { menuFor = meta },
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = meta.title.ifBlank { "Новый чат" },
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
