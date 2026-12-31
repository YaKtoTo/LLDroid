package com.lldroid.agent.ui.v4

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lldroid.agent.R
import com.lldroid.agent.ActionExecutor
import com.lldroid.agent.ActionLimitScale
import com.lldroid.agent.AgentSession
import com.lldroid.agent.AppLanguage
import com.lldroid.agent.AppText
import com.lldroid.agent.BuildConfig
import com.lldroid.agent.ConvMeta
import com.lldroid.agent.ConversationStore
import com.lldroid.agent.DebianSettingsSection
import com.lldroid.agent.Haptics
import com.lldroid.agent.LlmApi
import com.lldroid.agent.LlmProvider
import com.lldroid.agent.LldroidAccessibilityService
import com.lldroid.agent.MemoryStore
import com.lldroid.agent.ModelSupport
import com.lldroid.agent.ProviderConfig
import com.lldroid.agent.ProviderDialog
import com.lldroid.agent.SearchProvider
import com.lldroid.agent.SettingsManager
import com.lldroid.agent.ShizukuBridge
import com.lldroid.agent.TerminalStore
import com.lldroid.agent.connector.ConnectorService
import com.lldroid.agent.connector.ConnectorSettingsSection
import com.lldroid.agent.connector.ConnectorState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

@Composable
internal fun V4TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
) {
    val tint = color ?: LocalV4Accent.current.primary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) tint else V4Colors.OnFaint.copy(alpha = 0.6f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun V4SettingsScreen(
    onBack: () -> Unit,
    onOpen: (V4Screen) -> Unit,
    onEnableAccessibility: () -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    var memoryCount by remember { mutableIntStateOf(-1) }
    var mcpCount by remember { mutableIntStateOf(-1) }
    var skillCount by remember { mutableIntStateOf(-1) }
    LaunchedEffect(tick) {
        MemoryStore.init(ctx)
        val counts = withContext(Dispatchers.IO) {
            Triple(MemoryStore.all().size, v4McpServerCount(), v4SkillCount(ctx))
        }
        memoryCount = counts.first
        mcpCount = counts.second
        skillCount = counts.third
    }
    val serviceReady = remember(tick) { LldroidAccessibilityService.instance != null }
    val provider = SettingsManager.activeProvider()
    val model = SettingsManager.model(provider)
    val searchProvider = SettingsManager.searchProvider
    val searchConfigured = SettingsManager.isSearchConfigured(searchProvider)
    val connectorState = ConnectorService.state
    val connectorSub = when (connectorState) {
        ConnectorState.CONNECTED -> AppText.t("Подключён")
        ConnectorState.CONNECTING -> AppText.t("Подключение…")
        ConnectorState.ERROR -> AppText.t("Ошибка")
        ConnectorState.OFF -> AppText.t("Не подключён")
    }
    val useRoot = SettingsManager.useRoot
    val useShizuku = SettingsManager.useShizuku
    val accent = V4Appearance.accent
    val hapticView = LocalView.current
    var bubbleEnabled by remember(tick) { mutableStateOf(SettingsManager.bubbleEnabled) }

    V4Page(
        title = AppText.t("Настройки"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            // Язык — первым и всегда с заголовком "Language", чтобы его было
            // легко найти независимо от текущего языка интерфейса.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4Group {
                    V4Row(
                        icon = V4Icons.Language,
                        title = "Language",
                        subtitle = AppText.language.nativeLabel,
                        onClick = { onOpen(V4Screen.LANGUAGE) },
                        chevron = true,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Ассистент"))
                V4Group {
                    V4Row(
                        icon = V4Icons.Key,
                        title = "API",
                        subtitle = "${provider.label} · ${model.ifBlank { "—" }}",
                        onClick = { onOpen(V4Screen.API) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Globe,
                        title = AppText.t("Веб-поиск"),
                        subtitle = "${searchProvider.label} · " + if (searchConfigured) {
                            AppText.t("подключён")
                        } else {
                            AppText.t("не настроен")
                        },
                        onClick = { onOpen(V4Screen.WEBSEARCH) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Layers,
                        title = AppText.t("Память"),
                        subtitle = if (memoryCount < 0) {
                            "…"
                        } else {
                            v4CountLabel(
                                memoryCount,
                                ruOne = "факт",
                                ruFew = "факта",
                                ruMany = "фактов",
                                enOne = "fact",
                                enMany = "facts",
                            )
                        },
                        onClick = { onOpen(V4Screen.MEMORY) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Link,
                        title = AppText.t("Коннектор"),
                        subtitle = connectorSub,
                        onClick = { onOpen(V4Screen.CONNECTOR) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Mcp,
                        title = "MCP",
                        subtitle = when {
                            mcpCount < 0 -> "…"
                            mcpCount == 0 -> AppText.t("Не настроены")
                            else -> AppText.f("Серверов: {0}", mcpCount)
                        },
                        onClick = { onOpen(V4Screen.MCP) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Skill,
                        title = AppText.t("Скиллы"),
                        subtitle = when {
                            skillCount < 0 -> "…"
                            skillCount == 0 -> AppText.t("Нет скиллов")
                            else -> AppText.f("Скиллов: {0}", skillCount)
                        },
                        onClick = { onOpen(V4Screen.SKILLS) },
                        chevron = true,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Устройство"))
                V4Group {
                    V4Row(
                        icon = V4Icons.Terminal,
                        title = AppText.t("Shell и права"),
                        subtitle = "Root ${onOffLabel(useRoot)} · Shizuku ${onOffLabel(useShizuku)}",
                        onClick = { onOpen(V4Screen.SHELL) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Access,
                        title = AppText.t("Доступность"),
                        subtitle = AppText.t("Служба специальных возможностей"),
                        onClick = onEnableAccessibility,
                        trailing = {
                            if (serviceReady) {
                                V4OkValue(AppText.t("Подключено"))
                            } else {
                                Text(
                                    text = AppText.t("Не подключено"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = V4Colors.OnVar,
                                    maxLines = 1,
                                )
                            }
                        },
                    )
                    V4Row(
                        icon = V4Icons.Palette,
                        title = AppText.t("Оформление"),
                        subtitle = "${AppText.t("Системный акцент")} · ${if (accent == V4Accent.AUTO) AppText.t("Авто") else accent.label}",
                        onClick = { onOpen(V4Screen.APPEARANCE) },
                        chevron = true,
                    )
                    V4Row(
                        icon = V4Icons.Info,
                        title = AppText.t("Диагностика"),
                        subtitle = AppText.t("Проверка Accessibility, overlay, IME, OCR, Debian, Root, Shizuku, коннектора"),
                        onClick = { onOpen(V4Screen.DOCTOR) },
                        chevron = true,
                    )
                    V4SwitchRow(
                        title = AppText.t("Плавающий индикатор"),
                        subtitle = AppText.t("Круглая кнопка поверх приложений: тап — чат, перетаскивание — смена места, × — скрыть."),
                        checked = bubbleEnabled,
                        onCheckedChange = { checked ->
                            bubbleEnabled = checked
                            SettingsManager.bubbleEnabled = checked
                            LldroidAccessibilityService.instance?.refreshBubbleVisibility()
                            Haptics.tick(hapticView)
                        },
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Приложение"))
                V4Group {
                    V4Row(
                        icon = V4Icons.Info,
                        title = AppText.t("О приложении"),
                        subtitle = AppText.f("Версия {0} · лицензии", BuildConfig.VERSION_NAME),
                        onClick = { onOpen(V4Screen.ABOUT) },
                        chevron = true,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

private fun onOffLabel(value: Boolean): String =
    if (value) AppText.t("вкл") else AppText.t("выкл")

@Composable
fun V4ApiScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf(SettingsManager.providers()) }
    var selectedId by rememberSaveable {
        mutableStateOf(SettingsManager.activeProvider().id)
    }
    val provider = providers.firstOrNull { it.id == selectedId }
        ?: providers.firstOrNull()
        ?: SettingsManager.activeProvider()
    var savedProviderId by remember { mutableStateOf(SettingsManager.providerId) }
    var keyInput by remember(provider.id) {
        mutableStateOf(SettingsManager.apiKey(provider))
    }
    var modelInput by rememberSaveable(provider.id) {
        mutableStateOf(SettingsManager.model(provider))
    }
    var savedKey by remember(provider.id) { mutableStateOf(SettingsManager.apiKey(provider)) }
    var savedModel by remember(provider.id) { mutableStateOf(SettingsManager.model(provider)) }
    var modelOptions by remember(provider.id) {
        mutableStateOf(SettingsManager.models(provider.id))
    }
    var modelsLoading by remember(provider.id) { mutableStateOf(false) }
    var modelsError by remember(provider.id) { mutableStateOf<String?>(null) }
    var providerDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderConfig?>(null) }
    var deleteProvider by remember { mutableStateOf<ProviderConfig?>(null) }
    var modelMenu by remember { mutableStateOf(false) }

    fun selectProvider(next: ProviderConfig) {
        // Только локальный выбор: активный провайдер в prefs меняется
        // лишь по кнопке «Сохранить» (BUG-XC-001).
        selectedId = next.id
        keyInput = SettingsManager.apiKey(next)
        modelInput = SettingsManager.model(next)
        savedKey = SettingsManager.apiKey(next)
        savedModel = SettingsManager.model(next)
        modelOptions = SettingsManager.models(next.id)
        modelsError = null
        modelMenu = false
    }

    var modelLoadSeq by remember { mutableLongStateOf(0L) }
    LaunchedEffect(provider.id, provider.baseUrl, savedKey) {
        if (provider.builtIn && savedKey.isBlank()) return@LaunchedEffect
        if (!SettingsManager.shouldRefreshModels(provider.id)) return@LaunchedEffect
        val seq = ++modelLoadSeq
        modelsLoading = true
        modelsError = null
        try {
            val ids = LlmApi.listModels(provider, savedKey)
            if (seq != modelLoadSeq) return@LaunchedEffect
            if (ids.isEmpty()) {
                modelsError = AppText.t("Провайдер не вернул моделей")
            } else {
                SettingsManager.setModels(provider.id, ids)
                modelOptions = ids
                if (modelInput.isBlank()) {
                    modelInput = ids.firstOrNull().orEmpty()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (seq == modelLoadSeq) {
                modelsError = e.message ?: AppText.t("Не удалось загрузить модели")
            }
        } finally {
            if (seq == modelLoadSeq) modelsLoading = false
        }
    }

    fun fetchModels() {
        if (modelsLoading) return
        val target = provider
        val seq = ++modelLoadSeq
        modelsLoading = true
        modelsError = null
        scope.launch {
            try {
                val ids = LlmApi.listModels(target, keyInput)
                if (seq != modelLoadSeq || provider.id != target.id) return@launch
                if (ids.isEmpty()) {
                    modelsError = AppText.t("Провайдер не вернул моделей")
                } else {
                    SettingsManager.setModels(target.id, ids)
                    modelOptions = ids
                    if (modelInput.isBlank()) {
                        modelInput = ids.firstOrNull().orEmpty()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (seq == modelLoadSeq && provider.id == target.id) {
                    modelsError = e.message ?: AppText.t("Не удалось загрузить модели")
                }
            } finally {
                if (seq == modelLoadSeq && provider.id == target.id) modelsLoading = false
            }
        }
    }

    val effectiveModel = modelInput.trim()
    val changed = provider.id != savedProviderId ||
        keyInput.trim() != savedKey ||
        effectiveModel != savedModel
    val keyCorrupted = remember(provider.id, savedKey) {
        SettingsManager.isApiKeyCorrupted(provider.id)
    }
    val hapticView = LocalView.current

    V4Page(
        title = "API",
        onBack = onBack,
        footer = {
            V4PrimaryButton(
                text = AppText.t("Сохранить"),
                enabled = changed,
                onClick = {
                    SettingsManager.providerId = provider.id
                    SettingsManager.setApiKey(provider, keyInput)
                    SettingsManager.setModel(provider, modelInput)
                    savedProviderId = SettingsManager.providerId
                    savedKey = SettingsManager.apiKey(provider)
                    savedModel = SettingsManager.model(provider)
                    keyInput = savedKey
                    modelInput = savedModel
                    Toast.makeText(
                        context,
                        AppText.f("Сохранено: {0}", provider.label),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Провайдер"))
                V4Group {
                    providers.forEach { p ->
                        V4RadioRow(
                            title = p.label,
                            subtitle = if (!p.builtIn) AppText.t("OpenAI-совместимый") else null,
                            selected = provider.id == p.id,
                            onClick = {
                                Haptics.tick(hapticView)
                                selectProvider(p)
                            },
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    V4TextAction(
                        text = AppText.t("Добавить провайдера"),
                        onClick = {
                            editingProvider = null
                            providerDialog = true
                        },
                    )
                    if (!provider.builtIn) {
                        V4TextAction(
                            text = AppText.t("Изменить"),
                            onClick = {
                                editingProvider = provider
                                providerDialog = true
                            },
                        )
                        V4TextAction(
                            text = AppText.t("Удалить"),
                            color = V4Colors.Error,
                            onClick = { deleteProvider = provider },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Модель"))
                V4Field(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = AppText.t("ID модели"),
                    mono = true,
                    singleLine = true,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    V4TextAction(
                        text = if (modelsLoading) {
                            AppText.t("Загрузка…")
                        } else {
                            AppText.t("Загрузить модели")
                        },
                        enabled = !modelsLoading && (keyInput.isNotBlank() || !provider.builtIn),
                        onClick = { fetchModels() },
                    )
                    if (modelOptions.isNotEmpty()) {
                        Box {
                            V4TextAction(
                                text = AppText.f(
                                    "Выбрать из загруженных ({0})",
                                    modelOptions.size,
                                ),
                                onClick = { modelMenu = true },
                            )
                            V4BottomMenu(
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
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                if (effectiveModel.isBlank()) {
                    V4Caption(
                        AppText.t("Модель не выбрана — загрузите список или введите ID."),
                    )
                } else {
                    Text(
                        text = AppText.f("ID: {0}", effectiveModel),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = V4Colors.OnVar,
                        modifier = Modifier.padding(horizontal = 4.dp),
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
                            color = if (vision) V4Colors.OnFaint else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("API-ключ"))
                V4Field(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = AppText.f("API-ключ {0}", provider.label),
                    password = true,
                    singleLine = true,
                )
                V4Caption(AppText.t("Ключ хранится только на устройстве."))
                V4Caption(
                    when {
                        keyCorrupted -> if (AppText.isRu) {
                            "Сохранённый ключ повреждён — введите ключ заново"
                        } else {
                            "Stored key is damaged — enter it again"
                        }
                        savedKey.isBlank() -> AppText.t("Ключ не задан")
                        else -> AppText.t("Ключ сохранён")
                    },
                )
            }
        }
    }

    if (providerDialog) {
        ProviderDialog(
            initial = editingProvider,
            onDismiss = { providerDialog = false },
            onSaved = { config ->
                providers = SettingsManager.providers()
                SettingsManager.markModelsStale(config.id)
                savedProviderId = SettingsManager.providerId
                selectProvider(config)
                modelOptions = SettingsManager.models(config.id)
                providerDialog = false
            },
        )
    }
    deleteProvider?.let { target ->
        V4ConfirmDialog(
            title = AppText.t("Удалить провайдера?"),
            text = AppText.f(
                "Провайдер {0} и его ключ будут удалены.",
                target.label,
            ),
            confirmText = AppText.t("Удалить"),
            dangerous = true,
            onConfirm = {
                SettingsManager.removeCustomProvider(target.id)
                providers = SettingsManager.providers()
                savedProviderId = SettingsManager.providerId
                selectProvider(SettingsManager.activeProvider())
                deleteProvider = null
            },
            onDismiss = { deleteProvider = null },
        )
    }
}

private fun searchProviderDescription(provider: SearchProvider): String = when (provider) {
    SearchProvider.DUCKDUCKGO ->
        AppText.t("Без ключа: DuckDuckGo HTML → Bing. Может упираться в лимиты.")
    SearchProvider.SEARXNG ->
        AppText.t("Локальный метапоиск. Нужен включённый JSON API.")
    SearchProvider.DEEPSEEK ->
        AppText.t("Поиск DeepSeek по API. Используется ключ DeepSeek из раздела API.")
    SearchProvider.TAVILY ->
        AppText.t("Поиск, оптимизированный для агентов. Нужен API-ключ.")
    SearchProvider.EXA ->
        AppText.t("Нативный поиск для агентов от Exa. Нужен API-ключ.")
    SearchProvider.BRAVE ->
        AppText.t("Brave Search API. Нужен API-ключ.")
    SearchProvider.SERPER ->
        AppText.t("Google через Serper. Нужен API-ключ.")
}

@Composable
fun V4WebSearchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var provider by remember { mutableStateOf(SettingsManager.searchProvider) }
    var endpoint by remember(provider) { mutableStateOf(SettingsManager.searchEndpoint) }
    var apiKey by remember(provider) { mutableStateOf(SettingsManager.searchApiKey(provider)) }
    var savedProvider by remember { mutableStateOf(SettingsManager.searchProvider) }
    var savedEndpoint by remember { mutableStateOf(SettingsManager.searchEndpoint) }
    var savedKey by remember { mutableStateOf(SettingsManager.searchApiKey(savedProvider)) }
    val view = LocalView.current
    var allowLocalWeb by remember { mutableStateOf(SettingsManager.allowLocalWeb) }

    val configured = when {
        provider == SearchProvider.DUCKDUCKGO -> true
        provider == SearchProvider.DEEPSEEK -> SettingsManager.hasApiKey(LlmProvider.DEEPSEEK)
        provider.needsEndpoint && endpoint.isBlank() -> false
        provider.needsKey && apiKey.isBlank() -> false
        else -> true
    }
    val changed = provider != savedProvider || endpoint != savedEndpoint || apiKey != savedKey
    val canSave = configured && changed

    V4Page(
        title = AppText.t("Веб-поиск"),
        onBack = onBack,
        footer = {
            V4PrimaryButton(
                text = AppText.t("Сохранить"),
                enabled = canSave,
                onClick = {
                    SettingsManager.searchProvider = provider
                    SettingsManager.searchEndpoint = endpoint
                    SettingsManager.setSearchApiKey(provider, apiKey)
                    savedProvider = SettingsManager.searchProvider
                    savedEndpoint = SettingsManager.searchEndpoint
                    savedKey = SettingsManager.searchApiKey(provider)
                    Toast.makeText(context, AppText.t("Сохранено"), Toast.LENGTH_SHORT).show()
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Провайдер"))
                V4Group {
                    SearchProvider.entries.forEach { item ->
                        V4RadioRow(
                            title = item.label,
                            selected = provider == item,
                            onClick = { provider = item },
                        )
                    }
                }
                V4Caption(searchProviderDescription(provider))
            }
            if (provider.needsEndpoint) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4SectionLabel(AppText.t("URL инстанса"))
                    V4Field(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "https://searx.example.com",
                        mono = true,
                        singleLine = true,
                    )
                    V4Caption(AppText.t("Адрес вашего SearXNG-инстанса."))
                    Text(
                        text = "search.formats: [html, json]",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = V4Colors.OnFaint,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            if (provider.needsKey) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V4SectionLabel(AppText.t("API-ключ"))
                    V4Field(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = AppText.t("API-ключ поиска"),
                        password = true,
                        singleLine = true,
                    )
                    V4Caption(AppText.t("Ключ хранится только на устройстве."))
                }
            }
            V4Caption(
                if (configured) AppText.t("Настроено") else AppText.t("Не настроено"),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Локальная сеть"))
                V4Group {
                    V4SwitchRow(
                        title = AppText.t("Разрешить localhost и LAN"),
                        subtitle = AppText.t(
                            "webfetch может открывать локальные dev-серверы (127.0.0.1, 192.168.x.x). Включайте осознанно.",
                        ),
                        checked = allowLocalWeb,
                        onCheckedChange = { checked ->
                            allowLocalWeb = checked
                            SettingsManager.allowLocalWeb = checked
                            Haptics.tick(view)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun V4MemoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var entries by remember { mutableStateOf<List<MemoryStore.Entry>>(emptyList()) }
    var totalEntries by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(SettingsManager.memoryEnabled) }
    var quickInput by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf("") }
    var addOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun refresh() {
        val all = MemoryStore.all()
        totalEntries = all.size
        entries = all.take(200)
    }

    LaunchedEffect(Unit) {
        MemoryStore.init(ctx)
        refresh()
    }

    fun addQuick() {
        val text = quickInput.trim()
        if (text.isEmpty()) return
        if (MemoryStore.isSecret(text)) {
            addError = AppText.t("Похоже на секрет — не сохраняю.")
            return
        }
        val saved = MemoryStore.save(text)
        if (saved == null) {
            addError = AppText.t("Пустой факт.")
        } else {
            quickInput = ""
            addError = ""
            refresh()
            Haptics.tick(view)
        }
    }

    V4Page(
        title = AppText.t("Память"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            V4Group {
                V4SwitchRow(
                    title = AppText.t("Использовать память"),
                    subtitle = AppText.t("Агент подмешивает факты в начало каждой задачи."),
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        SettingsManager.memoryEnabled = it
                    },
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Сохранённые факты"))
                V4Group {
                    if (entries.isEmpty()) {
                        Text(
                            text = AppText.t("Сохранённых фактов нет."),
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnFaint,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                        )
                    } else {
                        entries.forEach { entry ->
                            val accent = LocalV4Accent.current
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.text,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = 14.5.sp,
                                            lineHeight = 21.sp,
                                        ),
                                        color = V4Colors.On,
                                    )
                                    val meta = buildList {
                                        if (entry.pinned) add(AppText.t("Закреплено"))
                                        if (entry.tags.isNotEmpty()) {
                                            add(entry.tags.joinToString(", "))
                                        }
                                    }.joinToString(" · ")
                                    if (meta.isNotBlank()) {
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accent.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                V4IconButton(
                                    icon = V4Icons.Close,
                                    contentDescription = AppText.t("Удалить факт"),
                                    onClick = {
                                        MemoryStore.delete(entry.id)
                                        refresh()
                                        Haptics.tick(view)
                                    },
                                    tint = V4Colors.OnFaint,
                                    size = 48.dp,
                                    iconSize = 17.dp,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    V4Field(
                        value = quickInput,
                        onValueChange = {
                            quickInput = it
                            addError = ""
                        },
                        modifier = Modifier.weight(1f),
                        placeholder = AppText.t("Добавить факт…"),
                        singleLine = true,
                        keyboardActions = KeyboardActions(onDone = { addQuick() }),
                    )
                    val addShape = RoundedCornerShape(V4Radius.Control)
                    val accent = LocalV4Accent.current
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(addShape)
                            .background(accent.primary.copy(alpha = 0.16f))
                            .border(1.dp, accent.primary.copy(alpha = 0.24f), addShape)
                            .clickable(onClick = { addQuick() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = V4Icons.Plus,
                            contentDescription = AppText.t("Добавить факт"),
                            tint = accent.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                if (addError.isNotBlank()) {
                    Text(
                        text = addError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                V4TextAction(
                    text = AppText.t("Добавить с тегами и закреплением"),
                    onClick = { addOpen = true },
                )
            }
            V4Caption(
                AppText.t(
                    "Факты, предпочтения и пути. Не храните пароли, токены и коды 2FA.",
                ),
            )
            V4DangerButton(
                text = AppText.t("Очистить всё"),
                enabled = entries.isNotEmpty(),
                onClick = { confirmClear = true },
            )
            if (totalEntries > entries.size) {
                V4Caption(
                    AppText.f("Показаны первые {0} из {1}", entries.size, totalEntries),
                )
            }
        }
    }

    if (confirmClear) {
        V4ConfirmDialog(
            title = AppText.t("Очистить память?"),
            text = AppText.t(
                "Все сохранённые факты будут удалены. Это действие нельзя отменить.",
            ),
            confirmText = AppText.t("Очистить"),
            dangerous = true,
            onConfirm = {
                confirmClear = false
                MemoryStore.clear()
                refresh()
                Haptics.tick(view)
                Toast.makeText(ctx, AppText.t("Память очищена"), Toast.LENGTH_SHORT).show()
            },
            onDismiss = { confirmClear = false },
        )
    }

    if (addOpen) {
        var text by remember { mutableStateOf("") }
        var tags by remember { mutableStateOf("") }
        var pinned by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addOpen = false },
            title = { Text(AppText.t("Новый факт")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; error = "" },
                        label = { Text(AppText.t("Текст")) },
                        minLines = 2,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tags,
                        onValueChange = { tags = it },
                        label = { Text(AppText.t("Теги через запятую")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            AppText.t("Закрепить"),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(checked = pinned, onCheckedChange = { pinned = it })
                    }
                    if (error.isNotBlank()) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (MemoryStore.isSecret(text)) {
                            error = AppText.t("Похоже на секрет — не сохраняю.")
                        } else {
                            val saved = MemoryStore.save(
                                text,
                                tags.split(',').map { it.trim() }.filter { it.isNotBlank() },
                                pinned,
                            )
                            if (saved == null) {
                                error = AppText.t("Пустой факт.")
                            } else {
                                addOpen = false
                                refresh()
                            }
                        }
                    },
                ) {
                    Text(AppText.t("Сохранить"))
                }
            },
            dismissButton = {
                TextButton(onClick = { addOpen = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun V4ShellRightsScreen(onBack: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val hapticView = LocalView.current
    var accessTick by remember { mutableIntStateOf(0) }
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
    var useRootInput by remember(accessTick) { mutableStateOf(SettingsManager.useRootInput) }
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
        useRootInput = SettingsManager.useRootInput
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

    var limit by remember { mutableStateOf(SettingsManager.actionLimit) }
    var unlimited by remember {
        mutableStateOf(limit == SettingsManager.UNLIMITED_ACTION_LIMIT)
    }
    var index by remember {
        mutableStateOf(ActionLimitScale.indexForLimit(limit))
    }

    V4Page(
        title = AppText.t("Shell и права"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Привилегии"))
                V4Group {
                    V4SwitchRow(
                        icon = V4Icons.Terminal,
                        title = "Root",
                        subtitle = AppText.t("su -c для системных команд") + " · " +
                            AppText.t(rootStatus),
                        checked = useRoot && rootOk,
                        enabled = rootOk,
                        onCheckedChange = {
                            SettingsManager.useRoot = it
                            useRoot = it
                        },
                    )
                    V4SwitchRow(
                        icon = V4Icons.Access,
                        title = "Root input",
                        subtitle = AppText.t("Жесты и клавиши через su-процесс (альтернатива Accessibility)"),
                        checked = useRootInput && useRoot && rootOk,
                        enabled = rootOk && useRoot,
                        onCheckedChange = {
                            SettingsManager.useRootInput = it
                            useRootInput = it
                        },
                    )
                    V4SwitchRow(
                        icon = V4Icons.Shield,
                        title = "Shizuku",
                        subtitle = (if (AppText.isRu) {
                            "Shell-права ADB без root"
                        } else {
                            "ADB shell privileges without root"
                        }) + " · " + AppText.t(shizukuStatus),
                        checked = useShizuku && shizukuOk,
                        enabled = shizukuOk,
                        onCheckedChange = {
                            SettingsManager.useShizuku = it
                            useShizuku = it
                        },
                    )
                }
                if (shizukuNeedsPermission) {
                    V4SecondaryButton(
                        text = AppText.t("Запросить разрешение Shizuku"),
                        onClick = { ShizukuBridge.request() },
                    )
                }
                V4Caption(
                    AppText.t("Root и Shizuku нужны только для shell-команд с повышенными правами."),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Лимит действий"))
                V4Group {
                    V4SwitchRow(
                        title = AppText.t("Безлимит"),
                        subtitle = AppText.t("Не ограничивать число шагов агента."),
                        checked = unlimited,
                        onCheckedChange = { checked ->
                            unlimited = checked
                            limit = if (checked) {
                                SettingsManager.UNLIMITED_ACTION_LIMIT
                            } else {
                                ActionLimitScale.limitForIndex(index)
                            }
                            SettingsManager.actionLimit = limit
                        },
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = AppText.f(
                                "Текущий лимит: {0}",
                                if (unlimited) AppText.t("Безлимит") else limit.toString(),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = V4Colors.OnVar,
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
                                        Haptics.tick(hapticView)
                                    }
                                },
                                onValueChangeFinished = {
                                    SettingsManager.actionLimit = limit
                                },
                                valueRange = 0f..ActionLimitScale.MAX_INDEX.toFloat(),
                                steps = 0,
                                colors = sliderColors,
                                track = { sliderState ->
                                    SliderDefaults.Track(
                                        sliderState = sliderState,
                                        colors = sliderColors,
                                        enabled = true,
                                        drawStopIndicator = null,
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
                                    color = V4Colors.OnFaint,
                                )
                                Text(
                                    ActionLimitScale.limitForIndex(ActionLimitScale.MAX_INDEX)
                                        .toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = V4Colors.OnFaint,
                                )
                            }
                        }
                    }
                }
            }

            DebianSettingsSection()
        }
    }
}

@Composable
fun V4ConnectorScreen(onBack: () -> Unit) {
    val state = ConnectorService.state
    val status = ConnectorService.statusText
    val accent = LocalV4Accent.current
    val sub = when (state) {
        ConnectorState.CONNECTED -> AppText.t("Устройство подключено к хосту")
        ConnectorState.CONNECTING -> AppText.t("Установка соединения…")
        ConnectorState.ERROR -> AppText.t("Ошибка подключения")
        ConnectorState.OFF -> AppText.t("Удалённое управление выключено")
    }
    V4Page(
        title = AppText.t("Коннектор"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            V4Card {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state == ConnectorState.CONNECTED) {
                        V4PulseDot(haloSize = 18.dp, dotSize = 10.dp)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF6B7686)),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = AppText.t(status),
                            style = MaterialTheme.typography.titleMedium,
                            color = V4Colors.On,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = V4Colors.OnVar,
                        )
                    }
                }
            }
            ConnectorSettingsSection(showHeader = false)
        }
    }
}

@Composable
fun V4AppearanceScreen(onBack: () -> Unit) {
    val view = LocalView.current
    V4Page(
        title = AppText.t("Оформление"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Системный акцент"))
                V4Group {
                    val activeAccent = LocalV4Accent.current
                    val autoCtx = LocalContext.current
                    val autoConfig = androidx.compose.ui.platform.LocalConfiguration.current
                    val autoPreview = remember(autoCtx, autoConfig) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching { dynamicDarkColorScheme(autoCtx).primary }.getOrNull()
                        } else {
                            null
                        }
                    }
                    V4Accent.entries.forEach { accent ->
                        val preview = if (accent == V4Accent.AUTO) {
                            autoPreview ?: V4Accent.AUTO.primary
                        } else {
                            accent.primary
                        }
                        V4RadioRow(
                            title = if (accent == V4Accent.AUTO) AppText.t("Авто") else accent.label,
                            selected = V4Appearance.accent == accent,
                            onClick = {
                                Haptics.tick(view)
                                V4Appearance.select(accent)
                            },
                            leading = {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(preview)
                                        .border(
                                            1.dp,
                                            Color.White.copy(alpha = 0.22f),
                                            CircleShape,
                                        ),
                                )
                            },
                            trailing = {
                                if (V4Appearance.accent == accent) {
                                    Icon(
                                        imageVector = V4Icons.Check,
                                        contentDescription = null,
                                        tint = preview,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            },
                        )
                    }
                }
                V4Caption(
                    AppText.t("Акцент применяется ко всем экранам приложения и сохраняется."),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                V4SectionLabel(AppText.t("Эффекты"))
                V4Group {
                    V4SwitchRow(
                        title = AppText.t("Жидкое стекло"),
                        subtitle = AppText.t(
                            "Размытие и преломление фона (Liquid Glass). Выключите, если интерфейс лагает.",
                        ),
                        checked = V4Appearance.liquidGlassEnabled,
                        onCheckedChange = { enabled ->
                            Haptics.tick(view)
                            V4Appearance.setLiquidGlass(enabled)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun V4LanguageScreen(onBack: () -> Unit) {
    val view = LocalView.current
    V4Page(
        title = "Language",
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            V4Group {
                AppLanguage.entries.forEach { lang ->
                    V4RadioRow(
                        title = lang.nativeLabel,
                        selected = AppText.language == lang,
                        onClick = {
                            SettingsManager.language = lang
                            AppText.select(lang)
                            Haptics.tick(view)
                        },
                    )
                }
            }
            V4Caption(
                AppText.t("Язык интерфейса применяется сразу и сохраняется."),
            )
        }
    }
}

@Composable
fun V4AboutScreen(onBack: () -> Unit, onLicenses: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    V4Page(
        title = AppText.t("О приложении"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            V4Card {
                Text(
                    text = "LLDroid",
                    style = MaterialTheme.typography.headlineLarge,
                    color = V4Colors.On,
                )
                Text(
                    text = AppText.f("Версия {0}", BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                    color = V4Colors.OnVar,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = AppText.t(
                        "Открытый Android-агент: управляет экраном, shell и окружением Debian с помощью LLM.",
                    ),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                    ),
                    color = V4Colors.OnVar,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            V4Group {
                V4Row(
                    icon = V4Icons.Shield,
                    title = AppText.t("Лицензии"),
                    subtitle = AppText.t("Apache 2.0 и сторонние компоненты"),
                    onClick = onLicenses,
                    chevron = true,
                )
                V4Row(
                    icon = V4Icons.External,
                    title = AppText.t("Исходный код"),
                    subtitle = AppText.t("Открыть на GitHub"),
                    onClick = { uriHandler.openUri("https://github.com/YaKtoTo/LLDroid") },
                    chevron = true,
                )
            }
        }
    }
}

private data class V4LegalDocument(
    val title: String,
    val subtitle: String,
    val text: String,
)

private fun android.content.Context.readV4LegalAsset(name: String): String =
    assets.open("legal/$name")
        .bufferedReader(StandardCharsets.UTF_8)
        .use { it.readText() }

@Composable
fun V4LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var texts by remember {
        mutableStateOf<Result<Triple<String, String, String>>?>(null)
    }
    LaunchedEffect(Unit) {
        texts = withContext(Dispatchers.IO) {
            runCatching {
                Triple(
                    context.readV4LegalAsset("LICENSE"),
                    context.readV4LegalAsset("NOTICE"),
                    context.readV4LegalAsset("THIRD_PARTY_NOTICES.txt"),
                )
            }
        }
    }
    var opened by remember { mutableStateOf<V4LegalDocument?>(null) }
    BackHandler(enabled = opened != null) { opened = null }

    val document = opened
    if (document != null) {
        V4Page(
            title = document.title,
            onBack = { opened = null },
        ) {
            SelectionContainer {
                Text(
                    text = document.text,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = V4Colors.OnVar,
                )
            }
        }
        return
    }

    V4Page(
        title = AppText.t("Лицензии"),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            V4Group {
                V4Row(
                    painter = painterResource(R.drawable.ic_github),
                    title = "GitHub",
                    subtitle = AppText.t("Исходный код, релизы и документация"),
                    onClick = { uriHandler.openUri("https://github.com/YaKtoTo/LLDroid") },
                    chevron = true,
                )
            }
            V4Caption(
                AppText.t("GitHub и логотип GitHub — товарные знаки GitHub, Inc."),
            )
            Text(
                text = AppText.t(
                    "LLDroid распространяется по Apache License 2.0. Здесь собраны " +
                        "тексты лицензий самого приложения и сторонних библиотек.",
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = V4Colors.OnVar,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            val loaded = texts
            if (loaded == null) {
                V4Caption(AppText.t("Загрузка…"))
                return@Column
            }
            loaded.onSuccess { value ->
                val documents = listOf(
                    V4LegalDocument(
                        title = AppText.t("Лицензия LLDroid"),
                        subtitle = "Apache-2.0",
                        text = value.first,
                    ),
                    V4LegalDocument(
                        title = "NOTICE",
                        subtitle = "LLDroid",
                        text = value.second,
                    ),
                    V4LegalDocument(
                        title = AppText.t("Сторонние библиотеки"),
                        subtitle = "Apache-2.0 · MIT · BSD-2-Clause · JSON",
                        text = value.third,
                    ),
                )
                V4Group {
                    documents.forEach { doc ->
                        V4Row(
                            title = doc.title,
                            subtitle = doc.subtitle,
                            onClick = { opened = doc },
                            chevron = true,
                        )
                    }
                }
            }.onFailure { error ->
                Text(
                    text = AppText.f(
                        "Не удалось загрузить лицензии: {0}",
                        error.message ?: error.javaClass.simpleName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
fun V4TerminalScreen(onBack: () -> Unit) {
    val session = TerminalStore.find(TerminalStore.selectedId)
    val clipboard = LocalClipboardManager.current
    val scroll = rememberScrollState()
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    var stickToBottom by remember(session?.id) { mutableStateOf(true) }
    var programmaticScroll by remember { mutableStateOf(false) }

    LaunchedEffect(session?.id) {
        stickToBottom = true
        androidx.compose.runtime.withFrameNanos { }
        programmaticScroll = true
        try {
            scroll.scrollTo(scroll.maxValue)
        } finally {
            programmaticScroll = false
        }
    }
    LaunchedEffect(session?.text, session?.running) {
        if (!stickToBottom) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        programmaticScroll = true
        try {
            scroll.scrollTo(scroll.maxValue)
        } finally {
            programmaticScroll = false
        }
    }
    LaunchedEffect(session?.id) {
        snapshotFlow { Triple(scroll.isScrollInProgress, scroll.value, scroll.maxValue) }
            .collect { (scrolling, value, max) ->
                if (scrolling && !programmaticScroll) {
                    stickToBottom = max == 0 || max - value <= 16
                }
            }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .v4Background(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(start = 8.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                V4IconButton(
                    icon = V4Icons.Back,
                    contentDescription = AppText.t("Назад"),
                    onClick = onBack,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.title ?: AppText.t("Терминал"),
                        style = MaterialTheme.typography.headlineMedium,
                        color = V4Colors.On,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (session != null) {
                        Text(
                            text = "${session.backend} · ${session.command.take(120)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = V4Colors.OnVar,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (session == null) {
                V4Caption(
                    AppText.t("Сессия терминала не найдена."),
                    modifier = Modifier.padding(20.dp),
                )
                return@Column
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val status = when {
                    session.running -> AppText.t("выполняется…")
                    session.timedOut -> AppText.t("таймаут")
                    else -> AppText.f("exit {0}", session.exitCode ?: -1)
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        session.running -> LocalV4Accent.current.primary
                        session.timedOut || (session.exitCode ?: 0) != 0 ->
                            MaterialTheme.colorScheme.error
                        else -> V4Colors.OnVar
                    },
                )
                Spacer(modifier = Modifier.weight(1f))
                if (session.running) {
                    V4TextAction(
                        text = AppText.t("Стоп"),
                        color = V4Colors.Error,
                        onClick = { session.cancelRun() },
                    )
                }
                V4TextAction(
                    text = AppText.t("Копировать"),
                    enabled = session.text.isNotBlank(),
                    onClick = { clipboard.setText(AnnotatedString(session.text)) },
                )
            }
            if (session.truncated) {
                Text(
                    text = AppText.t("Показан только конец вывода."),
                    style = MaterialTheme.typography.labelSmall,
                    color = V4Colors.OnFaint,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.text.ifBlank { AppText.t("(пусто)") },
                    style = mono,
                    color = V4Colors.On,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun V4ChatsScreen(
    onBack: () -> Unit,
    onOpenedChat: () -> Unit,
) {
    val ctx = LocalContext.current
    val chats = AgentSession.chats
    val currentId = AgentSession.currentId
    var query by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<ConvMeta?>(null) }
    var previews by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    LaunchedEffect(Unit) {
        AgentSession.init(ctx)
        AgentSession.refreshChatsNow()
    }
    val searching = query.trim().isNotEmpty()
    LaunchedEffect(chats, searching) {
        val sorted = chats.sortedByDescending { it.updatedAt }
        // В обычном списке достаточно последних 60; при поиске по тексту
        // подгружаем превью всех чатов, чтобы старые тоже находились.
        val snapshot = if (searching) sorted else sorted.take(60)
        previews = withContext(Dispatchers.IO) {
            snapshot.associate { meta ->
                val preview = runCatching {
                    ConversationStore.load(ctx, meta.id)
                        ?.messages
                        ?.filter { it.id != 0L }
                        ?.lastOrNull()
                        ?.plainText()
                        ?.replace('\n', ' ')
                        ?.take(120)
                        .orEmpty()
                }.getOrDefault("")
                meta.id to preview
            }
        }
    }

    fun newChat() {
        if (AgentSession.newChat()) {
            onOpenedChat()
        } else {
            Toast.makeText(
                ctx,
                AppText.t("Дождитесь завершения задачи"),
                Toast.LENGTH_SHORT,
            ).show()
        }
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
                                Toast.makeText(
                                    ctx,
                                    AppText.t("Нельзя удалить во время работы"),
                                    Toast.LENGTH_SHORT,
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

    V4Page(
        title = AppText.t("Чаты"),
        onBack = onBack,
        actions = {
            V4IconButton(
                icon = V4Icons.NewChat,
                contentDescription = AppText.t("Новый чат"),
                onClick = { newChat() },
            )
        },
        footer = {
            V4PrimaryButton(
                text = AppText.t("Новый чат"),
                icon = V4Icons.Plus,
                onClick = { newChat() },
            )
        },
    ) {
        val accent = LocalV4Accent.current
        V4SearchBox(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.padding(bottom = 12.dp),
            placeholder = AppText.t("Поиск по чатам"),
        )
        if (chats.isEmpty()) {
            V4Caption(AppText.t("Пока нет чатов"))
        } else {
            val term = query.trim().lowercase()
            val sorted = chats.sortedByDescending { it.updatedAt }
            val buckets = listOf(
                0 to AppText.t("Сегодня"),
                1 to AppText.t("Вчера"),
                2 to AppText.t("Ранее"),
            )
            var anyShown = false
            buckets.forEach { (bucket, label) ->
                val items = sorted.filter { meta ->
                    v4DayBucket(meta.updatedAt) == bucket && (
                        term.isEmpty() ||
                            meta.title.lowercase().contains(term) ||
                            previews[meta.id].orEmpty().lowercase().contains(term)
                        )
                }
                if (items.isNotEmpty()) {
                    anyShown = true
                    Column(
                        modifier = Modifier.padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        V4SectionLabel(label)
                        V4Group {
                            items.forEach { meta ->
                                val active = meta.id == currentId
                                val rowShape = RoundedCornerShape(V4Radius.GroupRow)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(rowShape)
                                        .background(
                                            if (active) {
                                                accent.primary.copy(alpha = 0.11f)
                                            } else {
                                                Color.Transparent
                                            },
                                        )
                                        .then(
                                            if (active) {
                                                Modifier.border(
                                                    1.dp,
                                                    accent.primary.copy(alpha = 0.24f),
                                                    rowShape,
                                                )
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .combinedClickable(
                                            onClick = {
                                                if (AgentSession.openChat(meta.id)) {
                                                    onOpenedChat()
                                                } else {
                                                    Toast.makeText(
                                                        ctx,
                                                        AppText.t("Дождитесь завершения задачи"),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            },
                                            onLongClick = { menuFor = meta },
                                        )
                                        .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = meta.title.ifBlank { AppText.t("Новый чат") },
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (active) {
                                                    FontWeight.SemiBold
                                                } else {
                                                    FontWeight.Medium
                                                },
                                                fontSize = 15.sp,
                                            ),
                                            color = V4Colors.On,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = v4ChatTimeLabel(meta.updatedAt),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = V4Colors.OnFaint,
                                            maxLines = 1,
                                        )
                                    }
                                    val preview = previews[meta.id].orEmpty()
                                    if (preview.isNotBlank()) {
                                        Text(
                                            text = preview,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 13.5.sp,
                                            ),
                                            color = V4Colors.OnVar,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!anyShown) {
                V4Caption(AppText.t("Ничего не найдено"))
            }
        }
    }
}
