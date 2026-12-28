package com.lldroid.agent

import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.lldroid.agent.connector.ConnectorService
import com.lldroid.agent.connector.ConnectorState
import com.lldroid.agent.connector.ConnectorSettings
import com.lldroid.agent.debian.DebianManager
import com.lldroid.agent.debian.DebianStatus
import com.lldroid.agent.debian.QemuRuntime
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Android-пробы для doctor. Всё состояние читается из существующих синглтонов
 * (SettingsManager, ShizukuBridge, DebianManager, ConnectorService и т.д.);
 * ядро [DoctorEngine] при этом остаётся чистым Kotlin.
 */
object DoctorAndroid {
    private const val MIN_TRAINEDDATA_BYTES = 1_000_000L

    /** Готовый движок с пробами реального устройства. */
    fun engine(
        context: Context,
        version: String = BuildConfig.VERSION_NAME,
        probeTimeoutMs: Long = DoctorEngine.DEFAULT_PROBE_TIMEOUT_MS,
    ): DoctorEngine = DoctorEngine(
        probes = probes(context.applicationContext),
        appVersion = version,
        probeTimeoutMs = probeTimeoutMs,
    )

    fun probes(context: Context): Map<DoctorCheckId, DoctorProbe> {
        val ctx = context.applicationContext
        return mapOf(
            DoctorCheckId.ACCESSIBILITY to DoctorProbe { accessibility(ctx) },
            DoctorCheckId.OVERLAY to DoctorProbe { overlay(ctx) },
            DoctorCheckId.IME to DoctorProbe { ime(ctx) },
            DoctorCheckId.OCR to DoctorProbe { ocr(ctx) },
            DoctorCheckId.DEBIAN to DoctorProbe { debian() },
            DoctorCheckId.ROOT to DoctorProbe { root() },
            DoctorCheckId.SHIZUKU to DoctorProbe { shizuku() },
            DoctorCheckId.CONNECTOR to DoctorProbe { connector(ctx) },
            DoctorCheckId.MEMORY to DoctorProbe { memory(ctx) },
            DoctorCheckId.KEYS to DoctorProbe { keys() },
        )
    }

    private fun accessibilityEnabled(ctx: Context): Boolean = try {
        val enabled = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: ""
        enabled.split(':').any { entry ->
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) return@any false
            val pkg = trimmed.substringBefore('/')
            pkg == ctx.packageName ||
                trimmed == android.content.ComponentName(
                    ctx,
                    LldroidAccessibilityService::class.java,
                ).flattenToString()
        }
    } catch (_: Throwable) {
        false
    }

    private fun accessibility(ctx: Context): DoctorOutcome {
        val running = LldroidAccessibilityService.instance != null
        val enabled = accessibilityEnabled(ctx)
        return when {
            running -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Служба специальных возможностей активна",
                    "Accessibility service is running",
                ),
                details = mapOf("running" to "true", "enabledInSettings" to enabled.toString()),
            )
            enabled -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Служба включена в настройках, но не отвечает",
                    "Accessibility is enabled in settings but the service is not responding",
                ),
                hint = Localized(
                    "Выключите и снова включите LLDroid в специальных возможностях.",
                    "Toggle LLDroid off and on in accessibility settings.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS)),
                details = mapOf("running" to "false", "enabledInSettings" to "true"),
            )
            else -> DoctorOutcome(
                status = DoctorStatus.ERROR,
                summary = Localized(
                    "Служба специальных возможностей выключена",
                    "Accessibility service is disabled",
                ),
                hint = Localized(
                    "Без неё агент не видит экран и не может нажимать. " +
                        "Настройки → Специальные возможности → LLDroid → Вкл.",
                    "Without it the agent cannot read the screen or tap. " +
                        "Settings → Accessibility → LLDroid → On.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS)),
                details = mapOf("running" to "false", "enabledInSettings" to "false"),
            )
        }
    }

    private fun overlay(ctx: Context): DoctorOutcome {
        val bubbleEnabled = SettingsManager.bubbleEnabled
        val serviceRunning = LldroidAccessibilityService.instance != null
        val componentEnabled = accessibilityEnabled(ctx)
        return when {
            bubbleEnabled && serviceRunning -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Плавающий значок включён и может отображаться",
                    "Overlay bubble is enabled and available",
                ),
                details = mapOf(
                    "bubbleEnabled" to "true",
                    "accessibilityRunning" to "true",
                ),
            )
            !bubbleEnabled -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Плавающий значок выключен",
                    "Overlay bubble is disabled",
                ),
                hint = Localized(
                    "Значок показывает статус агента и позволяет остановить задачу. " +
                        "Ему не нужно разрешение поверх других окон — он рисуется " +
                        "через службу специальных возможностей.",
                    "The bubble shows agent status and lets you stop a task. " +
                        "It needs no overlay permission — it is drawn via the accessibility service.",
                ),
                fixes = listOf(
                    DoctorFixAction(DoctorFixes.TOGGLE_OVERLAY),
                    DoctorFixAction(DoctorFixes.OPEN_OVERLAY_SETTINGS),
                ),
                details = mapOf(
                    "bubbleEnabled" to "false",
                    "accessibilityRunning" to serviceRunning.toString(),
                ),
            )
            else -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Значок включён, но служба специальных возможностей не активна",
                    "Bubble is enabled but the accessibility service is not running",
                ),
                hint = Localized(
                    "Включите службу специальных возможностей LLDroid.",
                    "Enable the LLDroid accessibility service.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS)),
                details = mapOf(
                    "bubbleEnabled" to "true",
                    "accessibilityRunning" to "false",
                    "enabledInSettings" to componentEnabled.toString(),
                ),
            )
        }
    }

    private fun ime(ctx: Context): DoctorOutcome {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = try {
            imm?.enabledInputMethodList.orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        val defaultId = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?: ""
        } catch (_: Throwable) {
            ""
        }
        if (enabled.isEmpty() || defaultId.isBlank()) {
            return DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Клавиатура (IME) не выбрана",
                    "No keyboard (IME) is selected",
                ),
                hint = Localized(
                    "Ввод текста в некоторые поля и работа IME-действий могут не сработать. " +
                        "Выберите клавиатуру в настройках языка и ввода.",
                    "Text input into some fields and IME actions may fail. " +
                        "Pick a keyboard in language & input settings.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_IME_SETTINGS)),
                details = mapOf(
                    "enabledCount" to enabled.size.toString(),
                    "default" to defaultId,
                ),
            )
        }
        val label = try {
            val pkg = defaultId.substringBefore('/')
            val info = ctx.packageManager.getApplicationInfo(pkg, 0)
            ctx.packageManager.getApplicationLabel(info).toString()
        } catch (_: Throwable) {
            defaultId
        }
        return DoctorOutcome(
            status = DoctorStatus.OK,
            summary = Localized(
                "Клавиатура: $label",
                "Keyboard: $label",
            ),
            hint = Localized(
                "Агент вводит текст через ACTION_SET_TEXT/буфер обмена, " +
                    "клавиатура нужна для IME-действий и полей, которым нужен настоящий ввод.",
                "The agent types via ACTION_SET_TEXT/clipboard; the keyboard is needed " +
                    "for IME actions and fields that require real input.",
            ),
            details = mapOf(
                "enabledCount" to enabled.size.toString(),
                "default" to defaultId,
            ),
        )
    }

    private fun ocr(ctx: Context): DoctorOutcome {
        val dir = File(ctx.filesDir, "tessdata")
        val rus = File(dir, "rus.traineddata")
        val eng = File(dir, "eng.traineddata")
        val rusOk = rus.isFile && rus.length() >= MIN_TRAINEDDATA_BYTES
        val engOk = eng.isFile && eng.length() >= MIN_TRAINEDDATA_BYTES
        val status = TesseractVisionProvider.statusState.value
        val details = mapOf(
            "rusBytes" to if (rus.isFile) rus.length().toString() else "missing",
            "engBytes" to if (eng.isFile) eng.length().toString() else "missing",
            "state" to when (status) {
                TesseractVisionProvider.Status.Idle -> "idle"
                TesseractVisionProvider.Status.Downloading -> "downloading"
                TesseractVisionProvider.Status.Ready -> "ready"
                is TesseractVisionProvider.Status.Failed -> "failed"
            },
        )
        return when {
            status is TesseractVisionProvider.Status.Failed || (!rusOk && rus.isFile && rus.length() > 0) -> {
                val reason = (status as? TesseractVisionProvider.Status.Failed)?.msg ?: "rus.traineddata"
                DoctorOutcome(
                    status = DoctorStatus.ERROR,
                    summary = Localized(
                        "OCR не инициализировался: $reason",
                        "OCR failed to initialize: $reason",
                    ),
                    hint = Localized(
                        "Повторите подготовку OCR: языковые данные перекачаются при необходимости.",
                        "Retry OCR setup: language data will be re-downloaded if needed.",
                    ),
                    fixes = listOf(DoctorFixAction(DoctorFixes.RETRY_OCR)),
                    details = details,
                )
            }
            rusOk && engOk -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Языковые данные OCR готовы (rus+eng)",
                    "OCR language data is ready (rus+eng)",
                ),
                details = details,
            )
            status == TesseractVisionProvider.Status.Downloading -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "OCR скачивает языковые данные…",
                    "OCR is downloading language data…",
                ),
                hint = Localized(
                    "Дождитесь окончания или нажмите «Проверить снова».",
                    "Wait for completion or press “Run again”.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
                details = details,
            )
            else -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Языковые данные OCR не загружены (rus+eng)",
                    "OCR language data is not downloaded (rus+eng)",
                ),
                hint = Localized(
                    "Они скачаются при первом распознавании или по кнопке «Подготовить OCR».",
                    "They are downloaded on first recognition or via “Prepare OCR”.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.RETRY_OCR)),
                details = details,
            )
        }
    }

    private fun debian(): DoctorOutcome {
        val mode = DebianManager.pageSizeMode()
        val modeLabel = when (mode) {
            QemuRuntime.Mode.NATIVE -> "native"
            QemuRuntime.Mode.QEMU -> "qemu-user"
            QemuRuntime.Mode.UNSUPPORTED -> "unsupported"
        }
        val pageSize = DebianManager.pageSize()
        val abi = DebianManager.abi()?.androidAbi ?: "none"
        val details = mapOf(
            "pageSize" to pageSize.toString(),
            "mode" to modeLabel,
            "abi" to abi,
        )
        return when (val state = DebianManager.state.value) {
            is DebianStatus.Ready -> when (mode) {
                QemuRuntime.Mode.UNSUPPORTED -> DoctorOutcome(
                    status = DoctorStatus.ERROR,
                    summary = Localized(
                        "Debian установлен, но среда не поддерживается устройством",
                        "Debian is installed but unsupported on this device",
                    ),
                    hint = Localized(
                        "Нужны страницы 4 КБ или встроенный qemu-user для 16 КБ страниц.",
                        "Requires 4 KB pages or a bundled qemu-user for 16 KB pages.",
                    ),
                    fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_DEBIAN_SETTINGS)),
                    details = details + ("debianVersion" to state.debianVersion),
                )
                else -> DoctorOutcome(
                    status = DoctorStatus.OK,
                    summary = Localized(
                        "Debian ${state.debianVersion} готов (${state.abi.label}, ${modeLabel})",
                        "Debian ${state.debianVersion} is ready (${state.abi.label}, ${modeLabel})",
                    ),
                    details = details + mapOf(
                        "debianVersion" to state.debianVersion,
                        "rootfsBytes" to state.rootfsBytes.toString(),
                    ),
                )
            }
            is DebianStatus.Installing -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Debian устанавливается: ${state.stage.name.lowercase()}",
                    "Debian is installing: ${state.stage.name.lowercase()}",
                ),
                hint = Localized(
                    if (state.message.isNotBlank()) state.message else "Дождитесь завершения установки.",
                    if (state.message.isNotBlank()) state.message else "Wait for installation to finish.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_DEBIAN_SETTINGS)),
                details = details,
            )
            is DebianStatus.Failed -> DoctorOutcome(
                status = DoctorStatus.ERROR,
                summary = Localized(
                    "Установка Debian завершилась ошибкой: ${state.message}",
                    "Debian installation failed: ${state.message}",
                ),
                hint = Localized(
                    "Откройте настройки Debian и повторите установку.",
                    "Open Debian settings and retry the installation.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_DEBIAN_SETTINGS)),
                details = details,
            )
            DebianStatus.NotInstalled -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Debian не установлен",
                    "Debian is not installed",
                ),
                hint = Localized(
                    "Это необязательно: Debian нужен для shell-команд Linux. " +
                        "Устанавливается в настройках Debian.",
                    "Optional: Debian provides a Linux shell. Install it in Debian settings.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_DEBIAN_SETTINGS)),
                details = details,
            )
        }
    }

    private fun root(): DoctorOutcome {
        if (!SettingsManager.isInitialized) {
            return DoctorOutcome(
                status = DoctorStatus.UNKNOWN,
                summary = Localized("Настройки ещё не загружены", "Settings are not loaded yet"),
                fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
            )
        }
        val enabled = SettingsManager.useRoot
        if (!enabled) {
            return DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Root не используется",
                    "Root is not used",
                ),
                hint = Localized(
                    "Обычный shell работает от UID приложения. Root можно включить в настройках.",
                    "The plain shell runs as the app UID. Root can be enabled in settings.",
                ),
                details = mapOf("useRoot" to "false"),
            )
        }
        val result = probeRoot()
        return when {
            result == true -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Root-доступ работает (su -c id → uid=0)",
                    "Root access works (su -c id → uid=0)",
                ),
                details = mapOf("useRoot" to "true", "su" to "ok"),
            )
            result == false -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Root включён в настройках, но su не отвечает",
                    "Root is enabled in settings but su is not responding",
                ),
                hint = Localized(
                    "Проверьте менеджер root-доступа или выключите Root в настройках.",
                    "Check your root manager or disable Root in settings.",
                ),
                fixes = listOf(
                    DoctorFixAction(DoctorFixes.REQUEST_ROOT),
                    DoctorFixAction(DoctorFixes.OPEN_ROOT_SETTINGS),
                ),
                details = mapOf("useRoot" to "true", "su" to "denied-or-missing"),
            )
            else -> DoctorOutcome(
                status = DoctorStatus.UNKNOWN,
                summary = Localized(
                    "Проверка Root не завершилась вовремя",
                    "Root check timed out",
                ),
                hint = Localized(
                    "Возможно, менеджер root-доступа ждёт подтверждения.",
                    "Your root manager may be waiting for confirmation.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
                details = mapOf("useRoot" to "true", "su" to "timeout"),
            )
        }
    }

    /** true — uid=0, false — su недоступен/отказал, null — таймаут. */
    private fun probeRoot(): Boolean? {
        val process = try {
            ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
        } catch (_: Throwable) {
            return false
        }
        return try {
            val finished = process.waitFor(2_500L, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.exitValue() == 0 && output.contains("uid=0")
        } catch (_: Throwable) {
            process.destroyForcibly()
            false
        }
    }

    private fun shizuku(): DoctorOutcome {
        if (!SettingsManager.isInitialized) {
            return DoctorOutcome(
                status = DoctorStatus.UNKNOWN,
                summary = Localized("Настройки ещё не загружены", "Settings are not loaded yet"),
                fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
            )
        }
        val use = SettingsManager.useShizuku
        val available = ShizukuBridge.available()
        val granted = ShizukuBridge.granted()
        val details = mapOf(
            "useShizuku" to use.toString(),
            "available" to available.toString(),
            "granted" to granted.toString(),
        )
        return when {
            !available && use -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Shizuku включён, но сервис Shizuku не запущен",
                    "Shizuku is enabled but the Shizuku service is not running",
                ),
                hint = Localized(
                    "Запустите приложение Shizuku (через ADB или беспроводную отладку).",
                    "Start the Shizuku app (via ADB or wireless debugging).",
                ),
                fixes = listOf(
                    DoctorFixAction(DoctorFixes.OPEN_SHIZUKU_SETTINGS),
                    DoctorFixAction(DoctorFixes.RERUN),
                ),
                details = details,
            )
            !available -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Shizuku не запущен (не используется)",
                    "Shizuku is not running (not used)",
                ),
                hint = Localized(
                    "Необязательно: Shizuku даёт shell-права (UID 2000) без root.",
                    "Optional: Shizuku provides shell privileges (UID 2000) without root.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_SHIZUKU_SETTINGS)),
                details = details,
            )
            !granted -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Shizuku запущен, но LLDroid не получил разрешение",
                    "Shizuku is running but LLDroid has no permission",
                ),
                hint = Localized(
                    "Нажмите «Запросить доступ Shizuku» и подтвердите запрос.",
                    "Press “Request Shizuku access” and approve the prompt.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.REQUEST_SHIZUKU)),
                details = details,
            )
            !use -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Shizuku доступен, но выключен в настройках",
                    "Shizuku is available but disabled in settings",
                ),
                hint = Localized(
                    "Включите Shizuku в настройках привилегий, чтобы использовать его для shell.",
                    "Enable Shizuku in privileged access settings to use it for shell.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_PRIVILEGED_SETTINGS)),
                details = details,
            )
            else -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Shizuku доступен (UID shell)",
                    "Shizuku is available (UID shell)",
                ),
                details = details,
            )
        }
    }

    private fun sanitizeHost(url: String): String =
        url.substringBefore('?').substringBefore('#').take(160)

    private fun connector(ctx: Context): DoctorOutcome {
        if (!ConnectorSettings.isInitialized) {
            return DoctorOutcome(
                status = DoctorStatus.UNKNOWN,
                summary = Localized(
                    "Настройки коннектора не инициализированы",
                    "Connector settings are not initialized",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_CONNECTOR_SETTINGS)),
            )
        }
        val enabled = ConnectorSettings.enabled
        val state = ConnectorService.state
        val host = sanitizeHost(ConnectorSettings.hostUrl)
        val hasToken = ConnectorSettings.hasToken
        val details = mapOf(
            "protocol" to "LACP 0.1",
            "enabled" to enabled.toString(),
            "state" to state.name,
            "host" to host,
            "paired" to hasToken.toString(),
        )
        if (!enabled) {
            return DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Коннектор выключен",
                    "Connector is disabled",
                ),
                hint = Localized(
                    "Необязательно: внешние агенты могут управлять устройством по LACP 0.1.",
                    "Optional: external agents can control the device over LACP 0.1.",
                ),
                details = details,
            )
        }
        return when (state) {
            ConnectorState.CONNECTED -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Подключён к хосту по LACP 0.1",
                    "Connected to host over LACP 0.1",
                ),
                details = details,
            )
            ConnectorState.CONNECTING -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Подключение к хосту…",
                    "Connecting to host…",
                ),
                hint = Localized(
                    "Если зависло — проверьте адрес хоста и сеть.",
                    "If it hangs, check the host URL and network.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_CONNECTOR_SETTINGS)),
                details = details,
            )
            ConnectorState.ERROR -> DoctorOutcome(
                status = DoctorStatus.ERROR,
                summary = Localized(
                    "Ошибка подключения: ${ConnectorService.statusText}",
                    "Connection error: ${ConnectorService.statusText}",
                ),
                hint = Localized(
                    "Проверьте адрес хоста, токен устройства и доступность сервера.",
                    "Check the host URL, device token and server availability.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_CONNECTOR_SETTINGS)),
                details = details,
            )
            ConnectorState.OFF -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Коннектор включён, но сервис не запущен",
                    "Connector is enabled but the service is not running",
                ),
                hint = Localized(
                    "Откройте настройки коннектора и перезапустите его.",
                    "Open connector settings and restart it.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_CONNECTOR_SETTINGS)),
                details = details,
            )
        }
    }

    private fun memory(ctx: Context): DoctorOutcome {
        MemoryStore.init(ctx)
        val count = MemoryStore.all().size
        val details = mapOf(
            "count" to count.toString(),
            "memoryEnabled" to SettingsManager.memoryEnabled.toString(),
        )
        return when {
            count >= 200 -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Память заполнена (200 фактов)",
                    "Memory is full (200 facts)",
                ),
                hint = Localized(
                    "Удалите лишние факты, чтобы агенту было проще искать нужное.",
                    "Remove stale facts so the agent can find relevant ones faster.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_MEMORY)),
                details = details,
            )
            count == 0 -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Сохранённых фактов нет",
                    "No saved facts",
                ),
                details = details,
            )
            else -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Сохранено фактов: $count",
                    "Saved facts: $count",
                ),
                details = details,
            )
        }
    }

    private fun keys(): DoctorOutcome {
        if (!SettingsManager.isInitialized) {
            return DoctorOutcome(
                status = DoctorStatus.UNKNOWN,
                summary = Localized("Настройки ещё не загружены", "Settings are not loaded yet"),
                fixes = listOf(DoctorFixAction(DoctorFixes.RERUN)),
            )
        }
        val active = SettingsManager.activeProvider()
        val hasKey = SettingsManager.hasApiKey(active)
        val selectedModel = SettingsManager.model(active.id).trim()
        val model = selectedModel.ifBlank { "не выбрана" }
        val configured = SettingsManager.providers().count { SettingsManager.hasApiKey(it) }
        val details = mapOf(
            "provider" to active.id,
            "hasKey" to hasKey.toString(),
            "model" to model,
            "configuredProviders" to configured.toString(),
        )
        return when {
            !hasKey -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "API-ключ для ${active.label} не задан",
                    "API key for ${active.label} is not set",
                ),
                hint = Localized(
                    "Агент не сможет отвечать без ключа. Настройки → API → ключ провайдера.",
                    "The agent cannot reply without a key. Settings → API → provider key.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_API_SETTINGS)),
                details = details,
            )
            selectedModel.isBlank() -> DoctorOutcome(
                status = DoctorStatus.WARN,
                summary = Localized(
                    "Ключ для ${active.label} сохранён, но модель не выбрана",
                    "Key for ${active.label} is saved but no model is selected",
                ),
                hint = Localized(
                    "Выберите модель в Настройки → API, иначе агент не сможет выполнить ни одного запроса.",
                    "Select a model in Settings → API, otherwise the agent cannot send requests.",
                ),
                fixes = listOf(DoctorFixAction(DoctorFixes.OPEN_API_SETTINGS)),
                details = details,
            )
            else -> DoctorOutcome(
                status = DoctorStatus.OK,
                summary = Localized(
                    "Ключ для ${active.label} сохранён",
                    "Key for ${active.label} is saved",
                ),
                details = details,
            )
        }
    }
}
