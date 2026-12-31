package com.lldroid.agent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class AppLanguage(val code: String, val nativeLabel: String) {
    RU("ru", "Русский"),
    EN("en", "English"),
    ;

    companion object {
        fun fromCode(code: String?): AppLanguage {
            val normalized = code?.trim()?.lowercase()?.replace('_', '-') ?: return RU
            entries.firstOrNull { it.code == normalized }?.let { return it }
            val base = normalized.substringBefore('-')
            return entries.firstOrNull { it.code == base } ?: RU
        }
    }
}

/**
 * Каталог строк приложения. Русский текст — ключ, английский — перевод.
 * Смена языка мгновенная: Compose перечитывает [language] и перерисовывает
 * все места, где вызывается [t]/[f].
 */
object AppText {
    var language by mutableStateOf(AppLanguage.RU)
        private set

    fun select(value: AppLanguage) {
        language = value
    }

    val isRu: Boolean get() = language == AppLanguage.RU

    fun t(ru: String): String {
        if (isRu) return ru
        catalogs[language]?.get(ru)?.let { return it }
        return EN[ru] ?: DEBIAN_EN[ru] ?: ru
    }

    fun f(ruTemplate: String, vararg args: Any): String {
        val template = t(ruTemplate)
        if (args.isEmpty()) return template
        // Один проход по плейсхолдерам: значения не подставляются друг в друга
        // (например, аргумент "{1}" не должен затем стать аргументом 1).
        return Regex("\\{(\\d+)\\}").replace(template) { m ->
            val index = m.groupValues[1].toIntOrNull()
            if (index != null && index in args.indices) args[index].toString() else m.value
        }
    }

    fun pluralRu(n: Int, one: String, few: String, many: String): String {
        val d = n % 10
        val dd = n % 100
        return when {
            d == 1 && dd != 11 -> one
            d in 2..4 && dd !in 12..14 -> few
            else -> many
        }
    }

    fun calls(n: Int): String = if (isRu) {
        "$n ${pluralRu(n, "вызов", "вызова", "вызовов")}"
    } else {
        "$n ${if (n == 1) "call" else "calls"}"
    }

    fun thoughts(n: Int): String = if (isRu) {
        "$n ${pluralRu(n, "мысль", "мысли", "мыслей")}"
    } else {
        "$n ${if (n == 1) "thought" else "thoughts"}"
    }

    fun activityHead(calls: Int, thoughts: Int): String {
        if (!isRu) {
            return listOfNotNull(
                calls.takeIf { it > 0 }?.let { calls(it) },
                thoughts.takeIf { it > 0 }?.let { thoughts(it) },
            ).joinToString(" · ")
        }
        val parts = mutableListOf<String>()
        if (calls > 0) {
            val verb = if (calls % 10 == 1 && calls % 100 != 11) "Использован" else "Использовано"
            parts += "$verb ${calls(calls)}"
        }
        if (thoughts > 0) parts += thoughts(thoughts)
        return parts.joinToString(" · ")
    }

    fun toolKind(title: String): String {
        val base = title.substringBefore("(").trim()
        return when (base) {
            "tap" -> t("Тап")
            "swipe" -> t("Свайп")
            "shell" -> t("Оболочка")
            "screenshot" -> t("Скриншот")
            "ocr" -> "OCR"
            "ui_tree" -> t("Дерево UI")
            "see" -> t("Зрение LLM")
            "file_list" -> t("Файлы")
            "file_read" -> t("Чтение")
            "file_write" -> t("Запись")
            "file_move" -> t("Перемещение")
            "file_copy" -> t("Копирование")
            "file_mkdir" -> t("Папка")
            "web_search" -> t("Веб-поиск")
            "webfetch" -> t("Страница")
            "launch_app" -> t("Запуск")
            "input_text" -> t("Ввод")
            "press_key" -> t("Клавиша")
            "press_recents" -> t("Недавние")
            "wait" -> t("Пауза")
            "done" -> t("Завершение")
            else -> t("Действие")
        }
    }

    private val EN: Map<String, String> = mapOf(
        // Main / chat
        "Чаты" to "Chats",
        "Назад" to "Back",
        "Логотип LLDroid" to "LLDroid logo",
        "Новый чат" to "New chat",
        "Дождитесь завершения задачи" to "Wait for the current task to finish",
        "Включить сервис доступности" to "Enable accessibility service",
        "Разрешить доступ к файлам" to "Allow file access",
        "Сообщение…" to "Message…",
        "Стоп" to "Stop",
        "Отправить" to "Send",
        "Запросить разрешение" to "Grant permission",
        "Свернуть" to "Collapse",
        "Показать полностью" to "Show full",
        "Копировать" to "Copy",
        "Скопировано" to "Copied",
        "Действия с сообщением" to "Message actions",
        "Ошибка" to "Error",
        "OK" to "OK",
        "Остановлено" to "Stopped",
        "Прервано" to "Interrupted",
        "Не подтверждено" to "Not verified",
        "Дерево UI пустое — добавил OCR" to "UI tree is sparse — added OCR",
        "В очередь" to "Queue",
        "В очереди: {0}" to "Queued: {0}",
        "Очистить" to "Clear",
        "Сейчас" to "Now",
        "ещё {0}" to "{0} more",
        "Интерфейс" to "Interface",
        "Плавающий индикатор" to "Floating indicator",
        "Круглая кнопка поверх приложений: тап — чат, перетаскивание — смена места, × — скрыть." to
            "Round button over other apps: tap to open chat, drag to move, × to hide.",
        "Индикатор скрыт. Включите его в настройках." to
            "Indicator hidden. Enable it in settings.",
        "Индикатор скрыт до следующего запуска." to
            "Indicator hidden until the next run.",
        "Исходный код, релизы и документация" to "Source code, releases and docs",
        "GitHub и логотип GitHub — товарные знаки GitHub, Inc." to
            "GitHub and the GitHub logo are trademarks of GitHub, Inc.",
        "Прикрепить файл" to "Attach file",
        "Не удалось прикрепить файл" to "Could not attach file",
        "Убрать" to "Remove",
        "Закрыть" to "Close",
        "думает…" to "thinking…",
        "Дождитесь завершения задачи" to "Wait for the current task to finish",
        "Список моделей пуст" to "Model list is empty",
        "Загрузить модели" to "Load models",
        "Загрузка…" to "Loading…",
        "Не удалось загрузить модели" to "Could not load models",
        "Рассуждения" to "Reasoning",
        "Включить" to "Enable",
        "Модель не поддерживает рассуждения" to "This model does not support reasoning",
        "Выкл" to "Off",
        "Низкий" to "Low",
        "Средний" to "Medium",
        "Высокий" to "High",
        "Память" to "Memory",
        "Использовать память" to "Use memory",
        "Агент подмешивает факты в начало каждой задачи." to
            "The agent adds remembered facts to every task.",
        "Факты, предпочтения и пути. Не храните пароли, токены и коды 2FA." to
            "Facts, preferences and paths. Do not store passwords, tokens or 2FA codes.",
        "Добавить факт" to "Add fact",
        "Память пуста." to "Memory is empty.",
        "Очистить всё" to "Clear all",
        "Новый факт" to "New fact",
        "Текст" to "Text",
        "Теги через запятую" to "Comma-separated tags",
        "Закрепить" to "Pin",
        "Похоже на секрет — не сохраняю." to "Looks like a secret — not saving.",
        "Пустой факт." to "Empty fact.",
        "Связь с LLM: повтор {0}/5 через {1} мс ({2})" to
            "LLM connection: retry {0}/5 in {1} ms ({2})",
        "Контекст: старые шаги сжаты" to "Context: older steps compressed",
        "Контекст: старые шаги сжаты моделью" to "Context: older steps compressed by the model",
        "Контекст: модель сжимает старые шаги…" to
            "Context: the model is compressing older steps…",
        "Контекст: ~{0}% окна ({1} из {2} токенов) — сжимаю старые шаги…" to
            "Context: ~{0}% of the window ({1} of {2} tokens) — compressing older steps…",
        "Контекст: окно модели меньше — сжимаю и повторяю…" to
            "Context: the model window is smaller — compressing and retrying…",
        "базовый кадр" to "baseline frame",
        "изменено ~{0}%" to "~{0}% changed",
        "задач: {0}" to "{0} jobs",
        "Задача была прервана" to "The task was interrupted",
        "Продолжить с места остановки" to "Resume from checkpoint",
        "Продолжаю с места остановки…" to "Resuming from checkpoint…",
        "Чекпоинт удалён" to "Checkpoint removed",
        "Снимок экрана: изменено ~{0}%" to "Screen diff: ~{0}% changed",
        "Действия с чатом" to "Chat actions",
        "Поделиться Markdown" to "Share Markdown",
        "Поделиться JSON" to "Share JSON",
        "Поделиться" to "Share",
        "Сообщение" to "Message",
        "Поиск по чату" to "Search in chat",
        "Поиск…" to "Search…",
        "Нет совпадений" to "No matches",
        "Навигация по совпадениям" to "Match navigation",
        "Изменить и отправить" to "Edit and resend",
        "Удалить сообщение?" to "Delete message?",
        "Чат LLDroid" to "LLDroid chat",
        "Удалить сообщение" to "Delete message",
        "Первое сообщение" to "First message",
        "Предыдущее" to "Previous",
        "Следующее" to "Next",
        "Показаны первые {0} из {1}" to "Showing the first {0} of {1}",
        "Очистить всю память?" to "Clear all memory?",
        "Все сохранённые факты будут удалены без возможности восстановления." to
            "All saved facts will be permanently deleted.",
        "Выбрать сообщения" to "Select messages",
        "Выбрано: {0}" to "Selected: {0}",
        "Удалить сообщений: {0}?" to "Delete {0} messages?",
        "таймаут {0} мс" to "timeout {0} ms",
        "событий: {0}" to "{0} events",
        "служба недоступна" to "service unavailable",
        "Пустой ответ модели — повторяю запрос ({0}/2)…" to
            "Empty model response — retrying the request ({0}/2)…",
        "Контекст: модель недоступна — жёсткая обрезка" to
            "Context: model unavailable — hard trim",
        "Вниз" to "Jump to latest",
        "Повторить" to "Retry",
        "Разрешить localhost и LAN" to "Allow localhost and LAN",
        "webfetch сможет открывать локальные dev-серверы (127.0.0.1, 192.168.x.x). Включайте осознанно." to
            "webfetch may open local dev servers (127.0.0.1, 192.168.x.x). Enable deliberately.",
        "Чат" to "Chat",
        "Название" to "Name",
        "Сохранить" to "Save",
        "Удалить" to "Delete",
        "Вопрос от агента" to "Question from the agent",
        "Ответ" to "Answer",
        "Отмена" to "Cancel",
        "Нельзя удалить во время работы" to "Cannot delete while the task is running",
        "Пока нет чатов" to "No chats yet",
        "Сегодня" to "Today",
        "Вчера" to "Yesterday",
        "Ранее" to "Earlier",
        "Первый чат" to "First chat",
        "LLDroid готов. Опишите задачу — буду действовать и показывать каждый шаг." to
            "LLDroid is ready. Describe a task — I will act and show every step.",

        // Settings
        "Настройки" to "Settings",
        "Язык" to "Language",
        "Веб-поиск" to "Web search",
        "Провайдер поиска для агента. Настройте локальный SearXNG или API-ключ." to
            "Search provider for the agent. Configure local SearXNG or an API key.",
        "Провайдер" to "Provider",
        "Endpoint SearXNG" to "SearXNG endpoint",
        "API-ключ поиска" to "Search API key",
        "Настроено" to "Configured",
        "Не настроено" to "Not configured",
        "Сохранено" to "Saved",
        "Без ключа: DuckDuckGo HTML → Bing. Может упираться в лимиты." to
            "No key: DuckDuckGo HTML → Bing. May be rate-limited.",
        "Локальный метапоиск. Нужен включённый JSON API." to
            "Local meta-search. JSON API must be enabled.",
        "Поиск DeepSeek по API. Используется ключ DeepSeek из раздела API." to
            "DeepSeek native search API. Uses the DeepSeek key from API settings.",
        "Поиск, оптимизированный для агентов. Нужен API-ключ." to
            "Search built for agents. Requires an API key.",
        "Нативный поиск для агентов от Exa. Нужен API-ключ." to
            "Agent-native search by Exa. Requires an API key.",
        "Brave Search API. Нужен API-ключ." to "Brave Search API. Requires an API key.",
        "Google через Serper. Нужен API-ключ." to "Google via Serper. Requires an API key.",
        "Ошибка: {0}" to "Error: {0}",
        "Ключи хранятся локально на устройстве и не попадают в APK. " +
            "Выберите провайдера и сохраните его ключ." to
            "Keys are stored locally on the device and are not included in the APK. " +
            "Choose a provider and save its key.",
        "Выбрать провайдера" to "Choose provider",
        "API-ключ {0}" to "{0} API key",
        "Модель" to "Model",
        "Другая модель" to "Custom model",
        "Другая модель…" to "Custom model…",
        "Выбрать модель" to "Choose model",
        "Модель (ID)" to "Model (ID)",
        "ID: {0}" to "ID: {0}",
        "со зрением" to "vision",
        "без зрения" to "no vision",
        "Модель поддерживает изображения — see доступен" to
            "Model supports images — see is available",
        "Модель без зрения — see будет недоступен" to
            "No vision — see is unavailable",
        "Загрузите модели или введите ID вручную" to
            "Load models or enter an ID manually",
        "Загрузить модели" to "Load models",
        "Провайдер не вернул моделей" to "The provider returned no models",
        "Не удалось загрузить модели" to "Could not load models",
        "Выбрать из загруженных ({0})" to "Choose from loaded ({0})",
        "Модель не выбрана — загрузите список или введите ID." to
            "No model selected — load the list or enter an ID.",
        "Модель не выбрана. Откройте Настройки → API и выберите модель." to
            "No model selected. Open Settings → API and choose a model.",
        "Добавить провайдера" to "Add provider",
        "Добавить провайдера…" to "Add provider…",
        "Изменить провайдера" to "Edit provider",
        "Изменить" to "Edit",
        "Удалить провайдера?" to "Delete provider?",
        "Провайдер {0} и его ключ будут удалены." to
            "Provider {0} and its key will be deleted.",
        "Любой OpenAI-совместимый API. Укажите base URL с /v1, ключ и модель." to
            "Any OpenAI-compatible API. Enter the base URL with /v1, the key and a model.",
        "Base URL" to "Base URL",
        "API-ключ" to "API key",
        "например, openai/gpt-4o-mini" to "for example, openai/gpt-4o-mini",
        "Сервер не вернул моделей" to "The server returned no models",
        "{0} моделей" to "{0} models",
        "Выбрать из загруженных" to "Choose from loaded",
        "Модель поддерживает изображения" to "Model supports images",
        "Нужно для инструмента see." to "Required for the see tool.",
        "OpenAI-совместимый" to "OpenAI-compatible",
        "Ключ не задан" to "No key set",
        "Ключ сохранён" to "Key saved",
        "Сохранено: {0}" to "Saved: {0}",
        "Лимит действий" to "Action limit",
        "Максимум шагов агента на одну задачу." to "Maximum agent steps per task.",
        "Текущий лимит: {0}" to "Current limit: {0}",
        "Безлимит" to "Unlimited",
        "Не ограничивать число шагов агента." to "Do not cap the agent's step count.",
        "Расширенный доступ" to "Advanced access",
        "Привилегированные бэкенды для shell: logcat и диагностика с полными правами." to
            "Privileged shell backends: logcat and diagnostics with full rights.",
        "проверка…" to "checking…",
        "root доступен" to "root available",
        "root не найден" to "root not found",
        "Shizuku не запущен" to "Shizuku is not running",
        "разрешено" to "allowed",
        "требуется разрешение" to "permission required",
        "Root-доступ" to "Root access",
        "Полные права (UID 0). Требует рутованного устройства." to
            "Full rights (UID 0). Requires a rooted device.",
        "Shell-права ADB без root. Нужно приложение Shizuku." to
            "ADB shell rights without root. Requires the Shizuku app.",
        "О программе" to "About",
        "Открыть память" to "Open memory",        "Факты, предпочтения и пути, которые агент подмешивает в каждый запрос." to
            "Facts, preferences and paths the agent injects into every request.",
        "Лицензии" to "Licenses",
        "Лицензия LLDroid" to "LLDroid license",
        "Сторонние библиотеки" to "Third-party libraries",
        "LLDroid распространяется по Apache License 2.0. Здесь собраны " +
            "тексты лицензий самого приложения и сторонних библиотек." to
            "LLDroid is licensed under Apache License 2.0. This screen contains " +
            "the license texts for the app and its third-party libraries.",
        "Не удалось загрузить лицензии: {0}" to "Failed to load licenses: {0}",

        // Chat activity
        "Тап" to "Tap",
        "Свайп" to "Swipe",
        "Оболочка" to "Shell",
        "Скриншот" to "Screenshot",
        "Дерево UI" to "UI tree",
        "Зрение LLM" to "Vision",
        "Файлы" to "Files",
        "Чтение" to "Read",
        "Запись" to "Write",
        "Перемещение" to "Move",
        "Копирование" to "Copy",
        "Папка" to "Folder",
        "Веб-поиск" to "Web search",
        "Страница" to "Page",
        "Запуск" to "Launch",
        "Ввод" to "Input",
        "Клавиша" to "Key",
        "Недавние" to "Recents",
        "Пауза" to "Wait",
        "Завершение" to "Done",
        "Действие" to "Action",
        "прочее ×{0}" to "{0} more",

        // Agent
        "Готово: {0}\n{1}\nДействий выполнено: {2}" to
            "Done: {0}\n{1}\nActions performed: {2}",
        "Проверка не прошла: {0} — продолжаю…" to "Verification failed: {0} — continuing…",
        "{0} мс" to "{0} ms",
        "сохранён: {0}" to "saved: {0}",
        "не удалось сохранить" to "failed to save",
        "сработало, экран изменился" to "worked, screen changed",
        "отправлено, но экран не изменился" to "sent, but the screen did not change",
        "НЕ сработало" to "did not work",
        "Не удалось подтвердить результат за {0} шагов. Проверьте экран вручную." to
            "Could not confirm the result in {0} steps. Check the screen manually.",
        "Не удалось подтвердить результат. Проверьте экран вручную." to
            "Could not confirm the result. Check the screen manually.",
        "без пояснения" to "no reason",
        "Служба доступности недоступна" to "Accessibility service is unavailable",
        "Не удалось получить скриншот" to "Failed to capture a screenshot",
        "Не удалось закодировать скриншот" to "Failed to encode the screenshot",
        "OCR не готов: {0}" to "OCR is not ready: {0}",
        "Дерево UI недоступно" to "UI tree is unavailable",
        "Зрение недоступно: {0}. Используйте OCR или дерево UI." to
            "Vision is unavailable: {0}. Use OCR or the UI tree.",
        "Провайдер {0} не поддерживает изображения. Используйте OCR или дерево UI." to
            "{0} does not support images. Use OCR or the UI tree.",
        "Модель {0} не поддерживает изображения. Выберите модель со зрением " +
            "в Настройках → API (например, deepseek-flash)." to
            "Model {0} does not support images. Choose a vision model in " +
            "Settings → API (for example, deepseek-flash).",
        "API-ключ {0} не задан. Откройте Настройки → API, выберите провайдера и " +
            "сохраните ключ." to
            "{0} API key is not set. Open Settings → API, choose a provider and save the key.",
        "Сервис недоступен" to "Service unavailable",
        "Служба доступности не запущена. Включите её в настройках." to
            "Accessibility service is not running. Enable it in Settings.",
        "Выполняется: {0}" to "Running: {0}",
        "Готово" to "Done",
        "Остановлено пользователем" to "Stopped by user",
        "Агент остановлен" to "Agent stopped",
        "Тап — чат, долгое нажатие — стоп" to "Tap — chat, long press — stop",
        "Сервис остановлен" to "Service stopped",
        "{0}: пустой ответ модели" to "{0}: empty model response",
        "Gemini: запрос заблокирован ({0})" to "Gemini: request blocked ({0})",
        "пустой ответ" to "empty response",
        "Контекст сжат" to "Context compacted",
        "предпросмотр без выполнения" to "dry-run preview (not executed)",
        "Контекст: {0}% · {1}{2} / {3}" to "Context: {0}% · {1}{2} / {3}",
        "Сжать" to "Compact",
        "Сжимаю…" to "Compacting…",
        "Нечего сжимать" to "Nothing to compact",
        "Не удалось сжать: {0}" to "Failed to compact: {0}",
        "Контекст: сжимаю по запросу…" to "Context: compacting on request…",
        "Контекст переполнен — нажмите «Сжать» и повторите" to
            "Context is full — press Compact and retry",
        "Сожму контекст на следующем шаге" to "Will compact the context on the next step",
        "Управление контекстом" to "Context management",
        "Заполнено {0}%" to "{0}% full",
        "{0} / {1} токенов{2}" to "{0} / {1} tokens{2}",
        "(оценка)" to "(estimated)",
        "Автосжатие: порог {0} ({1}% окна)" to
            "Auto-compaction: threshold {0} ({1}% of window)",
        "Автосжатие контекста" to "Auto-compact context",
        "Сжать контекст" to "Compact context",
        "Сбросить" to "Reset",
        "Чекпойнт сброшен" to "Checkpoint reset",
        "Чекпойнт" to "Checkpoint",
        "Хвост сохранён с сообщения #{0}, покрыто до #{1}" to
            "Tail kept from message #{0}, covered through #{1}",
        "Состав контекста ({0})" to "Context contents ({0})",
        "Нажмите на запись, чтобы развернуть. /compact — сжать, /context — открыть этот экран." to
            "Tap an entry to expand. /compact compacts, /context opens this screen.",
        "{0} ток." to "{0} tok.",
        "Показаны первые {0} из {1} символов" to "Showing the first {0} of {1} chars",
        "{0} симв. · нажмите, чтобы развернуть" to "{0} chars · tap to expand",
        "Системный промпт" to "System prompt",
        "Цель" to "Goal",
        "История · пользователь" to "History · user",
        "История · агент" to "History · assistant",
        "Экран / наблюдение" to "Screen / observation",
        "Ответ модели" to "Model reply",
        "Результат инструмента" to "Tool result",

        // OCR / Tesseract
        "не инициализирован" to "not initialized",
        "скачивание языковых данных…" to "downloading language data…",
        "готов" to "ready",
        "ошибка: {0}" to "error: {0}",
        "(OCR не готов: {0})" to "(OCR not ready: {0})",
        "(OCR ошибка: нет результата)" to "(OCR error: no result)",
        "(OCR не нашёл текст)" to "(OCR found no text)",
        "(OCR ошибка: {0})" to "(OCR error: {0})",

        // Connector
        "Подключение…" to "Connecting…",
        "Выключен" to "Off",
        "Подключено" to "Connected",
        "Переподключение…" to "Reconnecting…",
        "Остановить" to "Stop",
        "Удалённое управление устройством через LLDroid" to
            "Remote device control via LLDroid",
        "Коннектор" to "Connector",
        "Удалённое управление функциями LLDroid для внешних агентов. " +
            "Устройство само подключается к вашему WSS-хосту." to
            "Remote control of LLDroid for external agents. " +
            "The device connects to your WSS host.",
        "Адрес хоста" to "Host URL",
        "Включить коннектор" to "Enable connector",
        "Постоянное уведомление и локальная остановка." to
            "Persistent notification and local stop.",
        "Укажите адрес хоста" to "Enter the host URL",
        "Адрес хоста не задан" to "Host URL is not set",
        "Некорректный адрес хоста" to "Invalid host URL",
        "URL должен использовать wss:// (или ws:// для localhost/отладки)" to
            "URL must use wss:// (or ws:// for localhost/debug)",
        "Открытый ws:// разрешён только в debug-сборке или для localhost" to
            "Plain ws:// is allowed only in debug builds or for localhost",
        "Код сопряжения" to "Pairing code",
        "Код не создан" to "No code generated",
        "Новый код" to "New code",
        "Код скопирован" to "Code copied",
        "Скопировать" to "Copy",
        "Токен устройства сохранён" to "Device token saved",
        "Токен ещё не выдан" to "No device token yet",
        "Доступ отозван" to "Access revoked",
        "Отозвать токен" to "Revoke token",
        "Разрешить управление" to "Allow control",
        "Тапы, свайпы, ввод текста и запуск приложений." to
            "Taps, swipes, text input and app launches.",
        "Разрешить shell" to "Allow shell",
        "Обычный shell без root/Shizuku. Опасные команды блокируются." to
            "Plain shell without root/Shizuku. Dangerous commands are blocked.",
        "Разрешить при заблокированном экране" to "Allow while locked",
        "Чтение, скриншоты и shell при заблокированном экране. По умолчанию выключено." to
            "Reading, screenshots and shell while locked. Off by default.",
        "Пакеты без ввода (через запятую)" to "Packages without input (comma-separated)",
        "SystemUI заблокирован по умолчанию." to "SystemUI is blocked by default.",
        "Подтверждение действий коннектора" to "Connector action confirmation",
        "Запросы внешнего агента на опасные действия" to
            "External agent requests for dangerous actions",
        "Внешний агент просит выполнить shell-команду" to
            "The external agent asks to run a shell command",
        "Внешний агент просит запустить приложение" to
            "The external agent asks to launch an app",
        "Внешний агент просит выполнить действие" to
            "The external agent asks to perform an action",
        "Запуск приложения: {0}" to "Launch app: {0}",
        "Shell-команда: {0}" to "Shell command: {0}",
        "Разрешить" to "Allow",
        "На 5 минут" to "For 5 minutes",
        "Запретить" to "Deny",
        "Подтверждение необходимо для shell и запуска приложений. " +
            "Если не ответить за 20 секунд, запрос будет отклонён." to
            "Confirmation is required for shell and app launches. " +
            "If you do not answer within 20 seconds, the request is denied.",
        "Вкл" to "On",
        "Минимум" to "Minimal",
        "Очень высокий" to "Very high",
        "Максимум" to "Maximum",
        "Свернуть шаги" to "Collapse steps",
        "Развернуть шаги" to "Expand steps",
        // v4 / UI completeness
        "Apache 2.0 и сторонние компоненты" to "Apache 2.0 and third-party components",
        "ID модели" to "Model ID",
        "Root и Shizuku нужны только для shell-команд с повышенными правами." to "Root and Shizuku are only needed for privileged shell commands.",
        "Shell и права" to "Shell and permissions",
        "URL инстанса" to "Instance URL",
        "su -c для системных команд" to "su -c for system commands",
        "webfetch может открывать локальные dev-серверы (127.0.0.1, 192.168.x.x). Включайте осознанно." to "webfetch may open local dev servers (127.0.0.1, 192.168.x.x). Enable deliberately.",
        "{0} из {1} токенов{2}" to "{0} of {1} tokens{2}",
        "{0} из {1} шагов" to "{0} of {1} steps",
        "{0} строк изменений" to "{0} changed lines",
        "Автосжатие" to "Auto-compaction",
        "Адрес вашего SearXNG-инстанса." to "Your SearXNG instance URL.",
        "Акцент применяется ко всем экранам приложения и сохраняется." to "The accent applies to all app screens and is saved.",
        "Ассистент" to "Assistant",
        "Быстрые действия" to "Quick actions",
        "Версия {0}" to "Version {0}",
        "Версия {0} · лицензии" to "Version {0} · licenses",
        "Все сохранённые факты будут удалены. Это действие нельзя отменить." to "All saved facts will be deleted. This cannot be undone.",
        "Выбранные сообщения будут удалены из текущего чата." to "Selected messages will be deleted from the current chat.",
        "Выполнение остановлено" to "Execution stopped",
        "Выполняется…" to "Running…",
        "Выполняю задачу" to "Working on the task",
        "Добавить в очередь" to "Add to queue",
        "Добавить с тегами и закреплением" to "Add with tags and pin",
        "Добавить факт…" to "Add fact…",
        "Доступность" to "Accessibility",
        "Другие провайдеры" to "Other providers",
        "Жесты и клавиши через su-процесс (альтернатива Accessibility)" to "Gestures and keys via su process (Accessibility alternative)",
        "Задача выполнена" to "Task completed",
        "Задача остановлена" to "Task stopped",
        "Закреплено" to "Pinned",
        "Записей: {0} · {1}" to "Entries: {0} · {1}",
        "Запросить разрешение Shizuku" to "Request Shizuku permission",
        "Значок включён" to "Bubble enabled",
        "Идёт" to "In progress",
        "История очищена" to "History cleared",
        "Исходный код" to "Source code",
        "Ключ хранится только на устройстве." to "The key is stored on this device only.",
        "Контекст" to "Context",
        "Лишние аргументы у /{0}" to "Unexpected arguments for /{0}",
        "Локальная сеть" to "Local network",
        "Меню" to "Menu",
        "Модели {0}" to "Models {0}",
        "Модели не загружены — откройте Настройки → API" to "Models not loaded — open Settings → API",
        "Модель не найдена: {0}" to "Model not found: {0}",
        "Мысли и действия" to "Thoughts & actions",
        "Мысли и шаги" to "Thoughts & steps",
        "Написать сообщение…" to "Type a message…",
        "Начинаю задачу" to "Starting task",
        "Не подключено" to "Not connected",
        "Не подключён" to "Not connected",
        "Неизвестная команда: /{0}" to "Unknown command: /{0}",
        "Нет активной задачи" to "No active task",
        "Нет данных о составе контекста" to "No context content data",
        "Ничего не найдено" to "Nothing found",
        "О приложении" to "About",
        "Открытый Android-агент: управляет экраном, shell и окружением Debian с помощью LLM." to "Open Android agent: controls the screen, shell and Debian environment with an LLM.",
        "Открыть на GitHub" to "Open on GitHub",
        "Оформление" to "Appearance",
        "Очистить память?" to "Clear memory?",
        "Ошибка подключения" to "Connection error",
        "Память очищена" to "Memory cleared",
        "Пишу ответ" to "Writing reply",
        "Подключён" to "Connected",
        "Поиск по чатам" to "Search chats",
        "Привилегии" to "Privileges",
        "Приложение" to "App",
        "Проверка Accessibility, overlay, IME, OCR, Debian, Root, Shizuku, коннектора" to "Checks Accessibility, overlay, IME, OCR, Debian, Root, Shizuku, connector",
        "Проверь сборку" to "Check the build",
        "Размышляю" to "Thinking",
        "Сбросить чекпойнт" to "Reset checkpoint",
        "Системный акцент" to "System accent",
        "Следом: " to "Next: ",
        "Следом: {0}" to "Next: {0}",
        "Служба специальных возможностей" to "Accessibility service",
        "Служба специальных возможностей не запущена" to "Accessibility service is not running",
        "Сообщение будет удалено из текущего чата." to "The message will be deleted from the current chat.",
        "Сообщение в очередь" to "Message queued",
        "Состав контекста" to "Context contents",
        "Сохранённые факты" to "Saved facts",
        "Сохранённых фактов нет." to "No saved facts.",
        "Спросите что угодно — агент видит экран и умеет управлять устройством." to "Ask anything — the agent can see the screen and control the device.",
        "Удалить факт" to "Delete fact",
        "Удалённое управление выключено" to "Remote control is off",
        "Установка соединения…" to "Connecting…",
        "Устройство" to "Device",
        "Устройство подключено к хосту" to "Device connected to host",
        "Что на экране?" to "What's on screen?",
        "Язык интерфейса применяется сразу и сохраняется." to "The interface language is applied immediately and saved.",
        "без изменений за {0} мс" to "no change in {0} ms",
        "в пакете" to "in package",
        "вкл" to "on",
        "выкл" to "off",
        "добавлено: {0}" to "added: {0}",
        "изменилось за {0} мс" to "changed in {0} ms",
        "модели не загружены" to "models not loaded",
        "найдено за {0} мс" to "found in {0} ms",
        "найдено, свайпов: {0}" to "found, swipes: {0}",
        "не дождались за {0} мс" to "no change within {0} ms",
        "не найдено за {0} свайпов" to "not found after {0} swipes",
        "не настроен" to "not configured",
        "не стабилизировалось за {0} мс" to "did not stabilize in {0} ms",
        "не удалось получить скриншот" to "failed to capture screenshot",
        "оценка" to "estimate",
        "подключён" to "connected",
        "порог {0}%" to "threshold {0}%",
        "при {0}% окна · {1} токенов" to "at {0}% of window · {1} tokens",
        "пустой ответ модели" to "empty model response",
        "стабильно за {0} мс" to "stable in {0} ms",
        "убрано: {0}" to "removed: {0}",
        "Отключён" to "Disconnected",
        "Некорректный JSON-конфиг MCP" to "Invalid MCP JSON config",
        "Ошибка конфигурации" to "Configuration error",
        "Добавить сервер" to "Add server",
        "MCP-серверы дают агенту дополнительные инструменты (mcp_call). После подключения инструменты появятся в системном промпте." to "MCP servers give the agent extra tools (mcp_call). After connecting, the tools appear in the system prompt.",
        "MCP-серверы не настроены." to "No MCP servers configured.",
        "Добавьте Streamable HTTP/SSE MCP-сервер: имя, URL и при необходимости Bearer-токен." to "Add a Streamable HTTP/SSE MCP server: name, URL and an optional Bearer token.",
        "Подключить" to "Connect",
        "Отключить" to "Disconnect",
        "Инструментов: {0}" to "Tools: {0}",
        "Не удалось подключиться" to "Failed to connect",
        "Инструменты: {0}" to "Tools: {0}",
        "Новый MCP-сервер" to "New MCP server",
        "MCP-сервер" to "MCP server",
        "Имя (например files)" to "Name (e.g. files)",
        "Отображаемое имя (необязательно)" to "Display name (optional)",
        "Bearer-токен (необязательно)" to "Bearer token (optional)",
        "Удалить сервер" to "Delete server",
        "Имя и URL обязательны" to "Name and URL are required",
        "Сервер с таким именем уже есть" to "A server with this name already exists",
        "Скиллы" to "Skills",
        "Импортировать по URL" to "Import from URL",
        "Локальные скиллы — инструкции и файлы для агента. Он видит индекс скиллов в системном промпте и открывает нужный через skill/skill_file." to "Local skills are instructions and files for the agent. It sees the skill index in the system prompt and opens the needed one via skill/skill_file.",
        "Импортировано: {0}" to "Imported: {0}",
        "Импортировать из файла" to "Import from file",
        "Скиллов пока нет." to "No skills yet.",
        "Импортируйте zip/SKILL.md/JSON-пакет скилла или укажите URL." to "Import a skill zip/SKILL.md/JSON package or enter a URL.",
        "Удалить скилл" to "Delete skill",
        "Ошибок в скиллах: {0}" to "Skill errors: {0}",
        "Удалить скилл {0}?" to "Delete skill {0}?",
        "Скилл и его файлы будут удалены с устройства." to "The skill and its files will be removed from the device.",
        "Импортировать скилл по URL" to "Import skill from URL",
        "Поддерживаются zip, SKILL.md с front matter и JSON-манифест. Приватные/localhost адреса заблокированы." to "Supports zip, SKILL.md with front matter and JSON manifest. Private/localhost addresses are blocked.",
        "Импортировать" to "Import",
        "Расширения" to "Extensions",
        "Серверы и инструменты MCP" to "MCP servers and tools",
        "Локальные инструкции для агента" to "Local instructions for the agent",
        "Не настроены" to "Not configured",
        "Серверов: {0}" to "Servers: {0}",
        "Нет скиллов" to "No skills",
        "Скиллов: {0}" to "Skills: {0}",
        "Авто" to "Auto",
        "Авто следует системному акценту Material You (Android 12+)." to "Auto follows the system Material You accent (Android 12+).",
        "Пока LLDroid — только MCP-клиент: приложение подключается к внешним или локальным (например, в Debian/термуксе) MCP-серверам и вызывает их инструменты; собственный MCP-сервер приложение пока не поднимает." to "LLDroid is currently an MCP client only: the app connects to external or local (for example in Debian/Termux) MCP servers and calls their tools; it does not host its own MCP server yet.",
        "Использовано: {0}" to "Used: {0}",
        "Файл скилла: {0}" to "Skill file: {0}",
        "Установка скилла: {0}" to "Installing skill: {0}",
        "Удалён скилл: {0}" to "Removed skill: {0}",
        "Модель несколько раз подряд вернула некорректный ответ — задача остановлена." to "The model returned an invalid response several times in a row — task stopped.",
        "Модель несколько раз подряд не указала действие — задача остановлена." to "The model did not specify an action several times in a row — task stopped.",
        "Модель повторяет только предпросмотр — задача остановлена." to "The model keeps repeating only a preview — task stopped.",
        "Модель несколько раз подряд прислала неверные параметры — задача остановлена." to "The model sent invalid parameters several times in a row — task stopped.",
        "Не удалось подтвердить результат — задача остановлена." to "Could not verify the result — task stopped.",
        "Не сработало" to "did not work",
        "файлов: {0}" to "files: {0}",
        "Не удалось удалить скилл" to "Failed to delete skill",
        "Отключение…" to "Disconnecting…",
        "Удалено: {0}" to "Deleted: {0}",
        "Сбросить конфиг MCP" to "Reset MCP config",
        "Сначала сбросьте повреждённый конфиг MCP" to "Reset the corrupted MCP config first",
        "Сжатие уже выполняется" to "Compaction is already running",
        "Сжатие отменено: чат изменился" to "Compaction cancelled: the chat changed",
        "Не удалось расшифровать конфиг MCP (ошибка Keystore)" to "Failed to decrypt MCP config (Keystore error)",
        "Модель повторяет пропущенный batch — задача остановлена." to "The model keeps repeating a skipped batch — task stopped.",
        "Эффекты" to "Effects",
        "Жидкое стекло" to "Liquid Glass",
        "Размытие и преломление фона (Liquid Glass). Выключите, если интерфейс лагает." to "Background blur and refraction (Liquid Glass). Turn off if the interface lags.",
    )

    internal val catalogs: Map<AppLanguage, Map<String, String>> = mapOf(
        AppLanguage.EN to EN,
    )
}



private val DEBIAN_EN = mapOf(
    "Linux-среда (Debian)" to "Linux environment (Debian)",
    "Debian внутри приложения: apt, компиляторы, Python, git и работа с /sdcard. Root/Shizuku не обязательны." to "Debian inside the app: apt, compilers, Python, git and /sdcard access. Root/Shizuku are optional.",
    "Архитектура: {0}" to "Architecture: {0}",
    "не поддерживается на этом устройстве" to "not supported on this device",
    "Не установлена" to "Not installed",
    "Готово: Debian {0}, {1}" to "Ready: Debian {0}, {1}",
    "Ошибка: {0}" to "Error: {0}",
    "Подготовка…" to "Preparing…",
    "Проверка SHA-256…" to "Verifying SHA-256…",
    "Распаковка…" to "Extracting…",
    "apt-get update…" to "apt-get update…",
    "Используем скачанный образ…" to "Using the downloaded image…",
    "Установить" to "Install",
    "Диагностика" to "Diagnostics",
    "Удалить" to "Delete",
    "Открыть последний терминал" to "Open last terminal",
    "Нет доступа ко всем файлам: /sdcard будет доступен частично. Выдайте «Все файлы» в настройках Android." to "No all-files access: /sdcard will be partially available. Grant All files access in Android settings.",
    "Открыть настройки доступа" to "Open access settings",
    "Shell по умолчанию — Debian" to "Default shell: Debian",
    "Для Android-команд агент использует backend=android." to "For Android commands the agent uses backend=android.",
    "Разрешить Debian использовать root/Shizuku" to "Allow Debian to use root/Shizuku",
    "lldroid-priv и sudo для Android-команд используют те же root/Shizuku, что включены выше. Каждая команда пишется в аудит." to "lldroid-priv and sudo for Android commands use the same root/Shizuku enabled above. Every command is audited.",
    "Открыть терминал" to "Open terminal",
    "Терминал" to "Terminal",
    "Сессия терминала не найдена." to "Terminal session not found.",
    "выполняется…" to "running…",
    "таймаут" to "timed out",
    "exit {0}" to "exit {0}",
    "Стоп" to "Stop",
    "Копировать" to "Copy",
    "Показан только конец вывода." to "Showing the end of the output only.",
    "(пусто)" to "(empty)",
    "Распаковка: {0} файлов ({1})" to "Extracting: {0} files ({1})",
    "Скачивание: {0} МБ / {1} МБ" to "Downloading: {0} MB / {1} MB",
    "Удалить Debian?" to "Delete Debian?",
    "Будут удалены rootfs и установленные пакеты. /workspace сохранится." to "The rootfs and installed packages will be removed. /workspace is kept.",
    "Debian требует страницы памяти 4 КБ; на этом устройстве {0} байт." to "Debian requires 4 KB memory pages; this device uses {0} bytes.",
    "Страницы памяти {0} байт: работает qemu-фоллбэк (медленнее, чем на 4 КБ)." to "Memory pages: {0} bytes; the qemu-user fallback is active (slower than 4 KB).",
)
