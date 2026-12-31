package com.lldroid.agent.ui.v4

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lldroid.agent.AppText
import com.lldroid.agent.Haptics
import com.lldroid.agent.McpRuntime
import com.lldroid.agent.SettingsManager
import com.lldroid.agent.Skill
import com.lldroid.agent.SkillImportResult
import com.lldroid.agent.SkillLimits
import com.lldroid.agent.SkillScanIssue
import com.lldroid.agent.SkillsRuntime
import com.lldroid.agent.mcp.client.McpConfigCodec
import com.lldroid.agent.mcp.client.McpProtocol
import com.lldroid.agent.mcp.client.McpRedaction
import com.lldroid.agent.mcp.client.McpServerConfig
import com.lldroid.agent.mcp.client.McpServerStatus
import com.lldroid.agent.mcp.client.McpUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun v4McpServerCount(): Int = runCatching {
    McpConfigCodec.decode(SettingsManager.mcpServersJson).size
}.getOrDefault(0)

internal fun v4SkillCount(ctx: android.content.Context): Int = runCatching {
    SkillsRuntime.ensure(ctx).list().size
}.getOrDefault(0)

@Composable
private fun mcpStatusLabel(status: McpServerStatus): String = when (status) {
    McpServerStatus.READY -> AppText.t("Подключён")
    McpServerStatus.CONNECTING -> AppText.t("Подключение…")
    McpServerStatus.ERROR -> AppText.t("Ошибка")
    McpServerStatus.DISABLED -> AppText.t("Выключен")
    McpServerStatus.CLOSED -> AppText.t("Отключён")
    McpServerStatus.IDLE -> AppText.t("Не подключён")
}

@Composable
fun V4McpScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var servers by remember { mutableStateOf<List<McpServerConfig>>(emptyList()) }
    var configError by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf(McpUiState.empty()) }
    var busyName by remember { mutableStateOf<String?>(null) }
    var busyDisconnect by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var dialogOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }

    fun refresh() {
        val raw = SettingsManager.mcpServersJson
        if (SettingsManager.mcpConfigCorrupted) {
            servers = emptyList()
            configError = AppText.t("Не удалось расшифровать конфиг MCP (ошибка Keystore)")
            McpRuntime.reload()
            snapshot = runCatching { McpRuntime.manager()?.snapshot() }.getOrNull()
                ?: McpUiState.empty()
            return
        }
        McpConfigCodec.decodeSafe(raw).fold(
            onSuccess = {
                servers = it
                configError = ""
            },
            onFailure = {
                servers = emptyList()
                configError = it.message ?: AppText.t("Некорректный JSON-конфиг MCP")
            },
        )
        McpRuntime.reload()
        snapshot = runCatching { McpRuntime.manager()?.snapshot() }.getOrNull()
            ?: McpUiState.empty()
    }

    fun save(next: List<McpServerConfig>): Boolean {
        if (configError.isNotBlank()) {
            message = AppText.t("Сначала сбросьте повреждённый конфиг MCP")
            return false
        }
        val encoded = McpConfigCodec.encode(next)
        val decoded = McpConfigCodec.decodeSafe(encoded)
        if (decoded.isFailure) {
            message = decoded.exceptionOrNull()?.message ?: AppText.t("Ошибка конфигурации")
            return false
        }
        SettingsManager.mcpServersJson = encoded
        refresh()
        message = ""
        return true
    }

    LaunchedEffect(Unit) { refresh() }

    V4Page(
        title = "MCP",
        onBack = onBack,
        actions = {
            V4IconButton(
                icon = V4Icons.Plus,
                contentDescription = AppText.t("Добавить сервер"),
                onClick = {
                    editing = null
                    message = ""
                    dialogOpen = true
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            V4Caption(
                AppText.t(
                    "MCP-серверы дают агенту дополнительные инструменты (mcp_call). " +
                        "После подключения инструменты появятся в системном промпте.",
                ),
            )
            V4Caption(
                AppText.t(
                    "Пока LLDroid — только MCP-клиент: приложение подключается к внешним или локальным " +
                        "(например, в Debian/термуксе) MCP-серверам и вызывает их инструменты; " +
                        "собственный MCP-сервер приложение пока не поднимает.",
                ),
            )
            if (configError.isNotBlank()) {
                Text(
                    text = configError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                V4SecondaryButton(
                    text = AppText.t("Сбросить конфиг MCP"),
                    onClick = {
                        SettingsManager.mcpServersJson = ""
                        message = ""
                        refresh()
                    },
                )
            }
            if (message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (servers.isEmpty() && configError.isBlank()) {
                V4Group {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = AppText.t("MCP-серверы не настроены."),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                        Text(
                            text = AppText.t(
                                "Добавьте Streamable HTTP/SSE MCP-сервер: имя, URL и при необходимости Bearer-токен.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnVar,
                        )
                        V4SecondaryButton(
                            text = AppText.t("Добавить сервер"),
                            icon = V4Icons.Plus,
                            onClick = {
                                editing = null
                                dialogOpen = true
                            },
                        )
                    }
                }
            } else {
                servers.forEach { server ->
                    val ui = snapshot.server(server.name)
                    val status = ui?.status ?: if (server.enabled) {
                        McpServerStatus.IDLE
                    } else {
                        McpServerStatus.DISABLED
                    }
                    val busy = busyName == server.name
                    val tools = ui?.tools.orEmpty()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        V4Group {
                            V4SwitchRow(
                                title = server.displayName.ifBlank { server.name },
                                subtitle = "${McpRedaction.redactUrl(server.url)} · ${mcpStatusLabel(status)}",
                                checked = server.enabled,
                                enabled = busyName == null,
                                onCheckedChange = { enabled ->
                                    if (busyName == null && save(
                                            servers.map {
                                                if (it.name == server.name) it.copy(enabled = enabled) else it
                                            },
                                        )
                                    ) {
                                        Haptics.tick(view)
                                    }
                                },
                            )
                            V4Row(
                                title = if (status == McpServerStatus.READY) {
                                    AppText.t("Отключить")
                                } else {
                                    AppText.t("Подключить")
                                },
                                subtitle = when {
                                    busy -> if (busyDisconnect) {
                                        AppText.t("Отключение…")
                                    } else {
                                        AppText.t("Подключение…")
                                    }
                                    ui?.errorMessage?.isNotBlank() == true ->
                                        "${ui.errorCode ?: "ERROR"}: ${ui.errorMessage}"
                                    tools.isNotEmpty() -> AppText.f(
                                        "Инструментов: {0}",
                                        tools.size,
                                    )
                                    else -> mcpStatusLabel(status)
                                },
                                icon = V4Icons.Mcp,
                                enabled = server.enabled && busyName == null,
                                onClick = {
                                    busyName = server.name
                                    busyDisconnect = status == McpServerStatus.READY
                                    message = ""
                                    scope.launch {
                                        try {
                                            val mgr = McpRuntime.manager()
                                            if (status == McpServerStatus.READY) {
                                                mgr?.disconnect(server.name)
                                                McpRuntime.markDisconnected()
                                            } else {
                                                mgr?.connect(server.name)
                                            }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            message = e.message ?: AppText.t("Не удалось подключиться")
                                        } finally {
                                            busyName = null
                                            busyDisconnect = false
                                            refresh()
                                        }
                                    }
                                },
                            )
                            V4Row(
                                title = AppText.t("Изменить"),
                                icon = V4Icons.Settings,
                                enabled = busyName == null,
                                onClick = {
                                    editing = server
                                    message = ""
                                    dialogOpen = true
                                },
                                chevron = true,
                            )
                        }
                        if (tools.isNotEmpty()) {
                            V4Caption(
                                AppText.f(
                                    "Инструменты: {0}",
                                    tools.joinToString(", ") { it.displayName }.take(300),
                                ),
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }
                }
                V4SecondaryButton(
                    text = AppText.t("Добавить сервер"),
                    icon = V4Icons.Plus,
                    onClick = {
                        editing = null
                        dialogOpen = true
                    },
                )
            }
        }
    }

    if (dialogOpen) {
        val initial = editing
        var name by remember(initial?.name, dialogOpen) {
            mutableStateOf(initial?.name.orEmpty())
        }
        var url by remember(initial?.name, dialogOpen) {
            mutableStateOf(initial?.url.orEmpty())
        }
        var token by remember(initial?.name, dialogOpen) {
            mutableStateOf(initial?.authToken.orEmpty())
        }
        var displayName by remember(initial?.name, dialogOpen) {
            mutableStateOf(initial?.displayName.orEmpty())
        }
        var error by remember(dialogOpen) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                dialogOpen = false
                message = ""
            },
            title = {
                Text(
                    if (initial == null) AppText.t("Новый MCP-сервер") else AppText.t("MCP-сервер"),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4Field(
                        value = name,
                        onValueChange = { name = it; error = "" },
                        placeholder = AppText.t("Имя (например files)"),
                        singleLine = true,
                    )
                    V4Field(
                        value = displayName,
                        onValueChange = { displayName = it },
                        placeholder = AppText.t("Отображаемое имя (необязательно)"),
                        singleLine = true,
                    )
                    V4Field(
                        value = url,
                        onValueChange = { url = it; error = "" },
                        placeholder = "https://example.com/mcp",
                        singleLine = true,
                    )
                    V4Field(
                        value = token,
                        onValueChange = { token = it },
                        placeholder = AppText.t("Bearer-токен (необязательно)"),
                        password = true,
                        singleLine = true,
                    )
                    if (error.isNotBlank()) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (initial != null) {
                        Row {
                            V4TextAction(
                                text = AppText.t("Удалить сервер"),
                                color = MaterialTheme.colorScheme.error,
                                onClick = {
                                    if (save(servers.filter { it.name != initial.name })) {
                                        dialogOpen = false
                                    }
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleanName = name.trim()
                        val cleanUrl = url.trim()
                        if (cleanName.isEmpty() || cleanUrl.isEmpty()) {
                            error = AppText.t("Имя и URL обязательны")
                            return@TextButton
                        }
                        if (servers.any { it.name == cleanName && it.name != initial?.name }) {
                            error = AppText.t("Сервер с таким именем уже есть")
                            return@TextButton
                        }
                        val updated = McpServerConfig(
                            name = cleanName,
                            url = cleanUrl,
                            displayName = displayName.trim().ifBlank { cleanName },
                            authToken = if (initial != null && initial.url != cleanUrl) {
                                null
                            } else {
                                token.trim().ifBlank { null }
                            },
                            enabled = initial?.enabled ?: true,
                            headers = if (initial != null && initial.url == cleanUrl) {
                                initial.headers
                            } else {
                                emptyMap()
                            },
                            allowedTools = initial?.allowedTools ?: emptyList(),
                            timeoutMs = initial?.timeoutMs ?: McpServerConfig.DEFAULT_TIMEOUT_MS,
                            maxRetries = initial?.maxRetries ?: McpServerConfig.DEFAULT_MAX_RETRIES,
                            protocolVersion = initial?.protocolVersion
                                ?: McpProtocol.VERSION_2025_06_18,
                        )
                        val next = if (initial == null) {
                            servers + updated
                        } else {
                            servers.map { if (it.name == initial.name) updated else it }
                        }
                        if (save(next)) dialogOpen = false else error = message
                    },
                ) { Text(AppText.t("Сохранить")) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        dialogOpen = false
                        message = ""
                    },
                ) { Text(AppText.t("Отмена")) }
            },
        )
    }
}

@Composable
fun V4SkillsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val repo = remember(ctx) { SkillsRuntime.ensure(ctx) }
    var skills by remember { mutableStateOf<List<Skill>>(emptyList()) }
    var errors by remember { mutableStateOf<List<SkillScanIssue>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var importUrlOpen by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Skill?>(null) }
    var deleteTarget by remember { mutableStateOf<Skill?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val refreshGen = remember { java.util.concurrent.atomic.AtomicInteger(0) }

    fun refresh() {
        val gen = refreshGen.incrementAndGet()
        scope.launch {
            val scan = withContext(Dispatchers.IO) { repo.scan() }
            if (refreshGen.get() == gen) {
                skills = scan.skills
                errors = scan.errors
                loaded = true
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    fun handleImport(result: SkillImportResult) {
        message = if (result.ok) {
            AppText.f("Импортировано: {0}", result.skill?.name ?: "")
        } else {
            "${result.error?.code ?: "ERROR"}: ${result.error?.reason.orEmpty()}"
        }
        refresh()
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !busy) {
            scope.launch {
                busy = true
                message = ""
                val result = withContext(Dispatchers.IO) {
                    try {
                        val stream = ctx.contentResolver.openInputStream(uri)
                        if (stream == null) {
                            SkillImportResult(
                                error = com.lldroid.agent.SkillError(
                                    "IO_ERROR",
                                    "failed to open file",
                                ),
                            )
                        } else {
                            var tooLarge = false
                            val bytes = stream.use { input ->
                                val out = java.io.ByteArrayOutputStream()
                                val chunk = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val n = input.read(chunk)
                                    if (n < 0) break
                                    total += n
                                    if (total > SkillLimits.MAX_PACKAGE_BYTES) {
                                        tooLarge = true
                                        break
                                    }
                                    out.write(chunk, 0, n)
                                }
                                out.toByteArray()
                            }
                            when {
                                tooLarge -> SkillImportResult(
                                    error = com.lldroid.agent.SkillError(
                                        "LIMIT_EXCEEDED",
                                        "file is too large",
                                    ),
                                )
                                bytes.isEmpty() -> SkillImportResult(
                                    error = com.lldroid.agent.SkillError(
                                        "INVALID_MANIFEST",
                                        "file is empty",
                                    ),
                                )
                                else -> {
                                    val filename = uri.lastPathSegment
                                        ?.substringAfterLast('/')
                                        ?.take(120)
                                    repo.importPackage(bytes, filename, overwrite = false)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        SkillImportResult(
                            error = com.lldroid.agent.SkillError(
                                "IO_ERROR",
                                e.message ?: "failed to read file",
                            ),
                        )
                    }
                }
                handleImport(result)
                busy = false
                Haptics.tick(view)
            }
        }
    }

    V4Page(
        title = AppText.t("Скиллы"),
        onBack = onBack,
        actions = {
            V4IconButton(
                icon = V4Icons.Plus,
                contentDescription = AppText.t("Импортировать по URL"),
                onClick = {
                    urlInput = ""
                    importUrlOpen = true
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            V4Caption(
                AppText.t(
                    "Локальные скиллы — инструкции и файлы для агента. " +
                        "Он видит индекс скиллов в системном промпте и открывает нужный через skill/skill_file.",
                ),
            )
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SpinnerRing(size = 16.dp, strokeWidth = 2.dp)
                    Text(
                        text = AppText.t("Загрузка…"),
                        style = MaterialTheme.typography.labelSmall,
                        color = V4Colors.OnVar,
                    )
                }
            }
            if (message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (
                        message.startsWith("Импортировано") ||
                        message.startsWith("Imported") ||
                        message.startsWith("Удалено") ||
                        message.startsWith("Deleted")
                    ) {
                        V4Colors.OnVar
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SecondaryButton(
                    text = AppText.t("Импортировать из файла"),
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    icon = V4Icons.Plus,
                    modifier = Modifier.weight(1f),
                )
                V4SecondaryButton(
                    text = AppText.t("Импортировать по URL"),
                    onClick = {
                        urlInput = ""
                        importUrlOpen = true
                    },
                    enabled = !busy,
                    icon = V4Icons.External,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!loaded) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SpinnerRing(size = 16.dp, strokeWidth = 2.dp)
                    Text(
                        text = AppText.t("Загрузка…"),
                        style = MaterialTheme.typography.labelSmall,
                        color = V4Colors.OnVar,
                    )
                }
            } else if (skills.isEmpty() && errors.isEmpty()) {
                V4Group {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = AppText.t("Скиллов пока нет."),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                        Text(
                            text = AppText.t(
                                "Импортируйте zip/SKILL.md/JSON-пакет скилла или укажите URL.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnVar,
                        )
                    }
                }
            } else if (skills.isNotEmpty()) {
                V4Group {
                    skills.forEach { skill ->
                        V4Row(
                            title = skill.name,
                            subtitle = buildString {
                                append(skill.description.take(180))
                                if (skill.triggers.isNotEmpty()) {
                                    append(" · ")
                                    append(skill.triggers.take(4).joinToString(", "))
                                }
                            },
                            icon = V4Icons.Skill,
                            onClick = { selected = skill },
                            chevron = true,
                            trailing = {
                                V4IconButton(
                                    icon = V4Icons.Close,
                                    contentDescription = AppText.t("Удалить скилл"),
                                    onClick = { if (!busy) deleteTarget = skill },
                                    tint = V4Colors.OnFaint,
                                    size = 44.dp,
                                    iconSize = 17.dp,
                                )
                            },
                        )
                    }
                }
            }
            if (errors.isNotEmpty()) {
                V4Caption(
                    AppText.f("Ошибок в скиллах: {0}", errors.size),
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                V4Group {
                    errors.forEach { issue ->
                        V4Row(
                            title = issue.name,
                            subtitle = "${issue.error.code}: ${issue.error.reason}",
                            icon = V4Icons.Info,
                        )
                    }
                }
            }
        }
    }

    selected?.let { skill ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(skill.name) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (skill.description.isNotBlank()) {
                        Text(skill.description, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        text = "v${skill.version}" + if (skill.resources.isNotEmpty()) {
                            " · " + AppText.f("файлов: {0}", skill.resources.size)
                        } else {
                            ""
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = V4Colors.OnVar,
                    )
                    if (skill.whenToUse.isNotBlank()) {
                        Text(
                            text = skill.whenToUse,
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnVar,
                        )
                    }
                    SelectionContainer {
                        Text(
                            text = skill.instructions.take(6000),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                lineHeight = 19.sp,
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text(AppText.t("Закрыть")) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        selected = null
                        if (!busy) deleteTarget = skill
                    },
                ) {
                    Text(
                        AppText.t("Удалить"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
    }

    deleteTarget?.let { skill ->
        V4ConfirmDialog(
            title = AppText.f("Удалить скилл {0}?", skill.name),
            text = AppText.t("Скилл и его файлы будут удалены с устройства."),
            confirmText = AppText.t("Удалить"),
            dangerous = true,
            onConfirm = {
                if (busy) {
                    deleteTarget = null
                    return@V4ConfirmDialog
                }
                deleteTarget = null
                Haptics.tick(view)
                message = ""
                busy = true
                scope.launch {
                    try {
                        val deleted = withContext(Dispatchers.IO) { repo.delete(skill.name) }
                        message = if (deleted) {
                            AppText.f("Удалено: {0}", skill.name)
                        } else {
                            AppText.t("Не удалось удалить скилл")
                        }
                        refresh()
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = { deleteTarget = null },
        )
    }

    if (importUrlOpen) {
        AlertDialog(
            onDismissRequest = { importUrlOpen = false },
            title = { Text(AppText.t("Импортировать скилл по URL")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4Field(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = "https://example.com/skill.zip",
                        singleLine = true,
                    )
                    Text(
                        text = AppText.t(
                            "Поддерживаются zip, SKILL.md с front matter и JSON-манифест. Приватные/localhost адреса заблокированы.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = V4Colors.OnVar,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && urlInput.isNotBlank(),
                    onClick = {
                        val url = urlInput.trim()
                        importUrlOpen = false
                        scope.launch {
                            busy = true
                            message = ""
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    repo.importFromUrl(url)
                                }
                                handleImport(result)
                                Haptics.tick(view)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = "${e.javaClass.simpleName}: ${e.message ?: ""}".take(300)
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(AppText.t("Импортировать")) }
            },
            dismissButton = {
                TextButton(onClick = { importUrlOpen = false }) { Text(AppText.t("Отмена")) }
            },
        )
    }
}
