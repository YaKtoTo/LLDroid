# Статус проекта LLDroid

> Обновляется перед каждым коммитом. Описывает текущее состояние, что работает, что тестировалось.

---

## Последний коммит

Версия 0.8.5 (ветка `feat/0.8.5`, в работе): фоновый shell и PTY, `shell_parallel`, долгоживущие shell-сессии (`shell_session_open/send/close`), чекпоинт и «Продолжить» после смерти процесса, `screen_diff` по скриншоту, устойчивый DSML-парсер.

## 0.8.5 (ветка `feat/0.8.5`)

- **Shell background/TTY**: `shell` с `background=true` запускает задачу через `ShellJobs`, пишет stdout+stderr в `filesDir/shell_jobs/<id>.log`, возвращает job id и путь; `shell_logs` читает хвост лога и статус, `shell_kill` убивает всё дерево процессов (PRoot + bash + дочерние через `/proc` и `Os.kill`), `shell_jobs` показывает список. `pty=true` на Debian оборачивает команду в `script -qec` (на Android честная ошибка — `script` нет). Live: фоновая `sleep 60` + `shell_kill` → `exit=137` за ~20 мс, дерево процессов пустое; `pty=true` + `tty` → `/dev/pts/0`; фоновая печать `tick1..3` читается через `shell_logs`.
- **Checkpoint/resume**: `RunCheckpointStore` сохраняет `run_checkpoint.json` (chatId, agentId, task, goal, messages, evidence, actionsDone, iterations) перед каждым запросом к LLM; при штатном завершении/остановке файл удаляется. После смерти процесса в чате появляется баннер «Задача была прервана» с «Продолжить с места остановки»/«Удалить»; resume продолжает цикл в том же чате с восстановленными messages/evidence/счётчиками и новым сообщением агента, не добавляя user-сообщение. Live: `kill -9` во время batch-ожидания → баннер → resume (`resume=true`, iter=1) → `OK`, чекпоинт удалён.
- **screen_diff**: сравнение скриншотов по сетке 36×64 (порог яркости), процент изменённых ячеек и до 8 связных областей в пикселях экрана; первый вызов — baseline. Live: после `system quick_settings` — `~63% changed`; JVM-тесты `ScreenDiffCoreTest`.
- **Долгоживущие shell-сессии**: `shell_session_open` (Debian `bash --noprofile --norc` под PRoot / Android `sh` / root `sh`, без Shizuku), `shell_session_send` (stdout+stderr merged, маркер с `$?`, timeout закрывает сессию), `shell_session_close` (kill дерева). `cd`/`export` сохраняются между вызовами. Live: 4 команды (`cd ..`, `pwd`, `export MYVAR=hello`, `echo $MYVAR`) → `exit=0`, вывод `hello`, закрытие → `exit=137`.
- **Параллельный shell**: `shell_parallel` 1–5 независимых команд (строки или объекты с cwd/backend/privileged/timeout), одновременный запуск через `async`, общий вывод с exit-кодами. Live: 2 команды → `2 ok` за 211 мс.
- **DSML-парсер**: терпим к потерянному `>`/`<` на границе параметров (раньше id втягивал следующий параметр) и парсит JSON-массивы/объекты в `string="false"` (`shell_parallel.commands`); JVM-тесты `ToolCallParserTest`.
- **UI чатов**: время и модель под сообщением (`ChatMessage.model`, сохраняется в JSON; старые сообщения без модели); меню чата: «Поделиться Markdown/JSON» через Android share sheet, «Поиск по чату» (счётчик совпадений, ↑/↓, подсветка сообщения), «Выбрать сообщения» (мультивыбор: копировать/удалить выбранные с подтверждением); действия сообщения: «Поделиться», «Изменить и отправить» (обрезка истории и новый запуск), «Удалить» с подтверждением; в памяти — подтверждение «Очистить всё» и ленивый список первых 200 записей с подписью «Показаны первые N из M». JVM-тесты `ChatExportTest`.
- **Back-жест (стопка карт)**: причина серого экрана — `.background()` стоял до `.graphicsLayer`, поэтому неподвижная непрозрачная подложка верхнего слоя перекрывала предыдущий экран во время сдвига. Теперь фон внутри `graphicsLayer` (едет вместе с верхним экраном), нижние слои неподвижны и непрозрачны, без `alpha`; верхний экран едет за пальцем, снизу виден именно предыдущий экран.
- **Шифрование ключей**: `SecretCipher` — Android Keystore AES-256-GCM (случайный IV, AAD, префикс `enc1:`); применяется к ключам всех LLM-провайдеров (`api_key_*`) и веб-поиска (`search_api_key`). При старте `SettingsManager.init` старые плейнтекст-ключи автоматически мигрируют в шифрованные. Live: в `lldroid_settings.xml` все непустые ключи с префиксом `enc1:`, после миграции DeepSeek-запрос выполнился (`REPLY: hi`). JVM-тесты `SecretCipherTest`.
- **Проверено**: 163 JVM-теста, `assembleDebug`, `legal assets OK`, live на Poco (`versionName=0.8.5`).

## 0.8.4 (ветка `fix/0.8.4`, не выпущена)

- **Баги**: дубликат ответа вместе с reasoning (JSON-план больше не встаёт после стримового текста, `setReply`/`finishRun` заменяют черновик); у приветствия (`id=0`) нет меню копирования; при predictive back и переходах убраны `alpha`-слои и добавлен непрозрачный фон.
- **Компакт по окну модели**: размер окна берётся из `/models` (`context_window`/`max_input_tokens`/`inputTokenLimit`) и кэшируется; для NVIDIA (API не отдаёт окно) — семейные значения (Nemotron 3/3.5, Kimi K3, MiniMax M3, GLM-5). Порог — 85% окна с резервом под ответ. Триггер считается от фактического `usage.prompt_tokens` последнего запроса + локальная оценка добавленного; калибровка коэффициента по usage. Live: DeepSeek `1048576`, оценка 3708 → факт 4156; DeepSeek-прогон `used 5017 → 5227` при `actual 4669`.
- **Ошибки переполнения окна**: парсинг лимита из текста ошибки, сохранение реального окна, принудительный компакт и повтор (до 3 раз).
- **Инструменты из запроса агента**: `ui_diff` (live проверен), `wait_for_change`, `ui_dump` в файл, `check_permission`, `if_exists` в батче; размер экрана/DPI и `WxH`/`[disabled]` в снапшоте; `input_text` с `clear` и `ime_action`; `file_list` с `glob`/size/mtime и `file_read` с `start_line`/`max_lines`.
- **Лицензии**: `THIRD_PARTY_NOTICES.txt` без версии/даты в шапке, добавлены `kotlin-stdlib-common`, `commons-codec`, `commons-io`, `commons-lang3`; `check_legal_assets.py` не даёт вернуть `Version:` в шапку.
- **Проверено**: 148 JVM-тестов, `assembleDebug`, `legal assets OK`; live на Poco (0.8.4): дубликата нет, `ui_diff` через DSML tool-call, компакт по окну.

## Jarvis-взаимодействие (влито в master, PR #16)

- **DSML parser**: DeepSeek native `<｜｜DSML｜｜ invoke>` превращается в обычный action; один вызов вместо повторного JSON-запроса. JVM-тесты `ToolCallParserTest`.
- **Скорость**: batch не считает `screenChanged` на каждом шаге, `getCurrentPackage` без полного XML, `wait_stable`, downscale vision до 900 px.
- **Взаимодействие**: `drag`, `long_press`, `paste_text`, `press_key ENTER` (IME/extra-keys/низ IME-окна), `system` (панели, громкость, яркость, lock screen, split screen, open_url, share).
- **Duolingo**: агент сам открывает урок и смотрит на доску — `see` прикладывает настоящий скриншот к контексту модели. Live: сетка от `deepseek-flash` читается с ошибками (король h8 назван ладьёй, файлы/ранги местами на 1 в сторону), поэтому шахматная задача пока не решена. Нужна модель посильнее в vision; app-специфичного кода нет.
- **Termux**: агент проходит задачу сам, без кода под Termux: `input_text` в toolbar → `press_key ENTER` (ACTION_IME_ENTER) → команда выполняется. Live: `echo AGENT3` → `AGENT3`, verify `yes`; `echo hello`, `uname -a`, `echo TEST123` тоже выполнены.
- **Зрение**: для OpenAI-совместимых провайдеров `see`/`see_file` прикладывают картинку прямо к следующему запросу (base64 image_url), а не просят отдельное текстовое описание; vision-запросы идут с `thinking: disabled` и бюджетом 4096, чтобы reasoning не съедал ответ. Главный цикл — 4096 токенов.
- **Модели и reasoning**: выбор модели в шапке, уровни Off/Low/Medium/High для поддерживающих моделей, провайдерские поля (OpenAI `reasoning_effort`/`max_completion_tokens`, Claude thinking/adaptive, Gemini thinkingConfig, DeepSeek thinking); fallback без reasoning при 400.
- **Рассуждения в чате**: нативные `reasoning_content`, Claude thinking-блоки, Gemini `thought`-части и think-теги в контенте разбираются в отдельный текст. Для OpenAI-совместимых провайдеров включён SSE-стрим: мысли появляются в ленте по мере генерации, блок с ними раскрыт по умолчанию, в заголовке — «думает…». JSON-план дописывается к нативным рассуждениям.
- **Вложения и зрение по файлам**: скрепка, копирование в `filesDir/attachments`. До отправки — квадратные миниатюры с крестиком, в чате — сетка миниатюр, тап открывает полноэкранный просмотр с кнопкой закрытия. Агент получает пути; картинки смотрит через `see_file`. Live: два PNG → `see_file` → корректное описание обоих.
- **Зрение 0.8.3**: `see_region` (кроп + upscale 2–4x), `see_grid` (сетка с реальными координатами), `ocr_region` (upscale + OCR); в дереве UI — hint, `[pw]`, `[scroll]`. Live: `see_region` прочитал баннер Duolingo «Защита от мата».
- **Автокомпакт 0.8.3**: старая середина контекста сжимается саммари модели; system-промпт, goal и последние 8 сообщений остаются; жёсткая обрезка — только если модель недоступна.
- **Коннектор WSS (2026-12-14)**: cloudflared quick tunnel + свежий read-only token; устройство подключилось по `wss://`, `connector.ping` и `ui.snapshot` — OK (`snapshotId=2`, `com.lldroid.agent`, 44 узла), `input.tap` → `CAPABILITY_DISABLED`. Tunnel/host остановлены, токен отозван, URL не сохранялся. Identity v1: token-only + system TLS; mTLS/pinning — P2.
- **ask_user 0.8.3**: run встаёт на паузу, в приложении открывается диалог (варианты ответа, свободный ввод, secret-поле); ответ уходит в run, но не сохраняется в чате. Live: агент спросил любимый цвет, ответ «blue», run продолжился.
- **Бабл**: скрывается, когда LLDroid на переднем плане (не перекрывает композер), возвращается поверх других приложений и запоминает позицию. Агент может сам передвинуть его инструментом `bubble` (угол или координаты), если бабл закрывает элемент; verify получает координаты бабла. Live: Settings → `bubble(top_left)` → verify yes.
- **Надёжность**: run сериализован, delayed-старты отменяемы, async-сохранение чата, `INCOMPLETE` вместо ложного «Готово», RUNNING→STOPPED при загрузке.

## Что работает сейчас

| Уровень | Компонент | Файлы | Статус |
|---------|-----------|-------|--------|
| **Конфиг** | Загрузка из `.env`, 5 LLM-провайдеров, 3 режима безопасности | `src/config.py` | ✅ |
| **Среды** | Mock, PCADB (adb с ПК), Termux (на устройстве), Native (заглушка) | `src/environment.py`, `env_mock.py`, `env_pcadb.py`, `env_termux.py`, `env_native.py` | ✅ |
| **LLM** | Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM + retry (exponential backoff) | `src/llm_client.py`, `llm_gemini.py`, `llm_claude.py`, `llm_openai.py`, `llm_deepseek.py`, `llm_nvidia.py` | ✅ |
| **UI Parser** | XML uiautomator → Screen/Element, filter, search, LLM-формат | `src/ui_parser.py` | ✅ |
| **Executor** | 11 экшенов: tap/swipe/long_press/input_text/press_key/launch_app/wait/shell/screenshot/done/fail | `src/executor.py` | ✅ |
| **Guard** | GREEN/YELLOW/RED, запрещённые паттерны, strict/normal/permissive, пользовательские правила из JSON | `src/guard.py` | ✅ |
| **Context** | StepRecord, история (10 шагов), to_llm_messages (текст + vision), скриншот-метаданные | `src/context.py` | ✅ |
| **Planner** | Agent Loop: observe→decide→validate→execute→verify→terminate, Vision fallback | `src/planner.py` | ✅ |
| **Tools** | Function-calling схема (11 инструментов) | `src/tools.py` | ✅ |
| **CLI** | --task --model --env --verbose, интерактивный режим, rich | `src/main.py` | ✅ |
| **Аудит** | JSON-lines лог каждого действия, ротация (10MB, 5 файлов) | `src/audit.py` | ✅ |
| **Checkpoint** | Сохранение/восстановление контекста каждые 5 шагов | `src/checkpoint.py` | ✅ |
| **Watchdog** | Мониторинг зависаний Agent Loop (таймаут 60с) | `src/watchdog.py` | ✅ |
| **Метрики** | Счётчики задач/шагов/экшенов, Prometheus-экспорт | `src/metrics.py` | ✅ |
| **Vision** | Аннотирование скриншотов: bounding boxes + нумерация элементов | `src/vision.py` | ✅ |
| **Android App** | Чат-UI (OpenCode-стиль): история диалога, стриминг шагов агента, автопрокрутка; история диалога передаётся в промпты planner/executor | `app/.../MainActivity.kt`, `ChatModels.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Markdown в ответах агента: CommonMark + GFM (commonmark-java: tables, strikethrough, task list, autolink) — заголовки, списки, task list, таблицы (адаптивные колонки + скролл), цитаты, ссылки (открываются в браузере), инлайн-стили и код, блоки кода с языком, подсветкой синтаксиса и копированием, встроенные изображения; HTML — текстом | `MarkdownMessage.kt`, `MarkdownParser.kt`, `CodeHighlighter.kt`, `MainActivity.kt`, `app/build.gradle.kts` | ✅ |
| **Android App** | JVM-тесты Markdown: 17 тестов на парсер (заголовки, списки, таблицы, task list, код, картинки, reference-ссылки) и токенайзер подсветки; CI запускает `testDebugUnitTest` | `app/src/test/java/com/lldroid/agent/` | ✅ |
| **Android App** | Legal: Apache-2.0 `LICENSE` и `NOTICE` в `assets/legal/`, `THIRD_PARTY_NOTICES.txt` со всеми runtime-зависимостями и текстами Apache/MIT/BSD/JSON/IJG/libpng, экран «Лицензии» из настроек, офлайн-просмотр | `LicensesScreen.kt`, `assets/legal/`, `scripts/check_legal_assets.py`, `.github/workflows/ci.yml` | ✅ |
| **Android App** | Новая иконка 0.5.2: финальный 2D-знак (скоба + орб), legacy PNG 48–192 в `mipmap-*`, PNG для шапки чата/оверлея и `docs/assets/logo.png` для README; adaptive не используется, чтобы сохранить скруглённую плитку | `mipmap-*`, `drawable-nodpi/logo.png`, `docs/assets/branding/final-2d/`, `docs/assets/logo.png` | ✅ |
| **Android App** | Чистый вывод агента: типизированные `AgentEvent` (план/шаги/✓/✗) вместо дампа внутреннего лога; короткий итог `✅/⚠️` | `AgentCore.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Композер: круглая кнопка Send/Stop с анимацией, скруглённое поле, кнопка прижата к низу; меню сообщения (⋮ → «Копировать») у каждого сообщения копирует полный текст в clipboard; «Лимит действий»: 50 позиций 10..500 без точек, «Безлимит» отдельным переключателем, край шкалы не пропадает у ползунка; глобальный `FLAG_SECURE` снят — скриншоты приложения работают | `MainActivity.kt`, `SettingsManager.kt`, `Localization.kt`, `ActionLimitScaleTest.kt` | ✅ |
| **Android App** | Очередь сообщений: отправка во время run, панель с превью/счётчиком/«Сейчас»/удалением/очисткой, автозапуск после успешного завершения, очередь сохраняется в JSON и переживает перезапуск | `AgentSession.kt`, `ConversationStore.kt`, `MainActivity.kt`, `AgentManager.kt`, `LldroidAccessibilityService.kt` | ✅ |
| **Android App** | AI-заголовки чатов (256 токенов, fallback на первое сообщение), черновики per-chat, статусы queued/running/done/error/stopped, кнопка «вниз» с бейджем непрочитанного, «Повторить» для последнего ответа | `TitleGenerator.kt`, `AgentSession.kt`, `MainActivity.kt`, `ChatModels.kt` | ✅ |
| **Android App** | Действия по дереву: `tap`/`input_text`/`scroll` по `node`/`text`/`rid`, `wait_for`/`wait_gone`, `scroll_to`, состояние переключателей `[ON]/[OFF]` | `LldroidAccessibilityService.kt`, `ActionExecutor.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Пакетные действия: 2–10 UI-шагов одним ответом (`actions`), `wait`, `launch_app`, остановка на первой ошибке; live-проверка «Настройки → Back» | `AgentCore.kt` | ✅ |
| **Android App** | Память между чатами: JSON в filesDir, `memory_save/search/list/delete`, экран «Память», секреты отклоняются по regex; подмешивание релевантных фактов в system prompt | `MemoryStore.kt`, `MemoryScreen.kt`, `AgentCore.kt`, `SettingsManager.kt` | ✅ |
| **Android App** | Retry LLM: 5 попыток с backoff/jitter и `Retry-After` на 408/425/429/5xx/IOException, отменяемый HTTP-вызов; сжатие контекста внутри run (старые UI-дампы схлопываются) | `LlmApi.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Плавающий индикатор переработан: круглый, перетаскивается, прилипает к краю, дуга прогресса, кнопки «стоп» и «закрыть», зелёная точка завершения, позиция сохраняется, выключатель в настройках | `OverlayBubble.kt`, `LldroidAccessibilityService.kt`, `SettingsManager.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Файлы: `file_read` с offset, `file_grep`, `file_tail`, запись до 1M; буфер обмена get/set, `request_permission`, local web opt-in | `FileTools.kt`, `DeviceTools.kt`, `WebTools.kt`, `AgentCore.kt` | ✅ |
| **Android App** | GitHub-ссылка с логотипом в «Лицензиях» и кнопка GitHub в «О программе»; открывает репозиторий, добавлена trademark-подпись | `LicensesScreen.kt`, `MainActivity.kt`, `res/drawable/ic_github.xml`, `Localization.kt` | ✅ |
| **Android App** | Архитектура OpenCode: модель ведёт (сообщения system/user/assistant), инструменты исполняют; `done` только после verify по свежему экрану; tool-карточки в чате | `AgentCore.kt`, `ChatModels.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Инструменты зрения вместо режимов: по умолчанию компактное A11Y-дерево; агент сам вызывает `ocr` (Tesseract rus+eng), `ui_tree` (полное XML-дерево) или `see` (скриншот → мультимодальная LLM; DeepSeek Flash принимает изображения, V4 Pro — нет); `screenshot` остаётся артефактом | `AgentCore.kt`, `LldroidAccessibilityService.kt`, `TesseractVisionProvider.kt`, `LlmApi.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Файловые инструменты: `file_list` (с recursive), `file_read`, `file_write`, `file_move`, `file_copy`, `file_mkdir`; только app filesDir и `/sdcard`/`/storage/emulated/0` | `FileTools.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Веб-поиск: `web_search` через провайдера из настроек — DeepSeek Search API (ключ DeepSeek из раздела API), SearXNG (локальный JSON API), Exa, Tavily, Brave, Serper; DuckDuckGo/Bing — fallback без ключа. `webfetch` (text/HTML, лимиты, блок localhost/private). Выбор провайдера, endpoint и ключ — в Settings | `WebTools.kt`, `SearchProvider.kt`, `WebSearchSettingsSection.kt`, `AgentCore.kt`, `app/build.gradle.kts` | ✅ |
| **Android App** | Shell: `cwd` в app dir или `/sdcard`, `timeout_ms` до 120 с, `privileged` root/Shizuku при включении, раздельные stdout/stderr и truncated-флаги; verify получает tool evidence, а не только экран | `ActionExecutor.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Debian-среда: PRoot 5.1.107.104 + loader/talloc/shmem из Termux в `jniLibs` для arm64/armv7/x86/x86_64, `extractNativeLibs`, скачивание и SHA-256 rootfs Debian 13 trixie slim (debuerreotype), in-process распаковка, `apt-get update`, установка `sudo`, fake-root, `/sdcard` и `/workspace`; shell-бэкенд `backend=debian/android/auto`, `show=true`, read-only терминал с историей в `filesDir/terminal` (последние 20 сессий переживают перезапуск), карточка tool-вызова, root/Shizuku-мост `lldroid-priv`/`sudo` (loopback+token, AIDL streaming, аудит, отмена, без диалогов подтверждения by design). Live: Xiaomi 2311DRK48G (Android 16, 4 KB) — Debian 13.7, `sudo -n id` → uid 0, Shizuku 13.5.4 → uid 2000; x86_64 и x86 — Debian 13.8; **armv7 Redmi 6 LineageOS 10 / API 29 — Debian 13.8, `armv7l`, apt, sudo, gcc/git/python, hello.c, `/sdcard`, dpkg audit пуст**; история терминала после перезапуска. 16 KB — qemu-user x86_64 live, arm64 live pending | `debian/`, `DebianSettingsSection.kt`, `TerminalStore.kt`, `TerminalScreen.kt`, `PrivilegeBridge.kt`, `IExecCallback.aidl`, `ShellService.kt`, `ShizukuBridge.kt`, `assets/debian/`, `tools/fetch_debian_runtime.py`, `jniLibs/` | ✅ |
| **Android App** | 16 KB page size: qemu-user 11.1.4 (Termux, GPL-2.0) как runner PRoot `-q` для `arm64-v8a`/`x86_64`; 4 KB-устройства идут прежним путём без qemu. `libqemu-user.so` в `jniLibs`, bionic-библиотеки — в `assets/debian/qemu/<abi>/` (SONAME, распаковка в `filesDir/linux/lib`), `PROOT_FORCE_FOREIGN_BINARY=1`, фильтр bionic-linker warning, apt-sandbox off + `sudo`-wrapper в direct-режиме (`LLDROID_SUDO_DIRECT=1`). Live: emulator API 36 `xbridge_api36` (x86_64, PAGE_SIZE 16384) — чистая установка Debian 13.8, `uname`, `id`, `sudo -n id` → 0, `apt-get update`, git/gcc/python3/libc6-dev, gcc hello.c, `/sdcard`, python3, терминал с историей; гость видит PAGE_SIZE 4096. qemu-файлы: 48 шт., 30.0 МБ raw / 13.1 МБ в APK; APK 59.8 МБ. Регрессия 4 KB на втором эмуляторе (PAGE_SIZE 4096): native-режим без `-q`, qemu-библиотеки не распаковываются, shell/sudo/`/sdcard` работают. arm64-бинарники в APK, live-теста на 16 KB arm64 нет. Медленнее 4 KB-режима | `QemuRuntime.kt`, `ProotCommand.kt`, `DebianManager.kt`, `DebianOutputFilter.kt`, `DebianAbi.kt`, `assets/debian/qemu/`, `jniLibs/*/libqemu-user.so`, `tools/debian-runtime.json`, `scripts/check_debian_runtime.py`, `assets/legal/THIRD_PARTY_NOTICES.txt` | ✅ (arm64 16 KB live pending) |
| **Android App** | tessdata (rus+eng, 7.6 МБ) вшиты в APK (`assets/tessdata`), скачивание — только запасной путь | `assets/tessdata/`, `TesseractVisionProvider.kt` | ✅ |
| **Android App** | Движок Tesseract4Android 4.9.0 (Tesseract 5.5.1 LSTM) через JitPack: tess-two 9.1.0 содержал Tesseract 3.05 без LSTM и молча не грузил fast-модели | `app/build.gradle.kts`, `settings.gradle.kts`, `TesseractVisionProvider.kt` | ✅ |
| **Android App** | Разделение thinking/ответа (схлопывающийся «Ход мыслей»); действие `reply` для диалога; запрет трогать свой UI (без указаний про HOME — модель решает сама); короткие заголовки tool-карточек | `AgentCore.kt`, `ChatModels.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Фирменный логотип: adaptive-иконка лаунчера (mipmap + anydpi-v26) и лого в шапке чата | `res/mipmap-*/`, `drawable/`, `AndroidManifest.xml`, `MainActivity.kt` | ✅ |
| **Android App** | Настройки: лимит действий 10–500 (по умолчанию 100) плюс последнее деление слайдера «Безлимит» (`Int.MAX_VALUE`, агент без ограничения шагов); системный тактильный тик на каждом делении (`SEGMENT_TICK` на API 34+, `CLOCK_TICK` ниже); секция Root/Shizuku (заглушки) | `SettingsManager.kt`, `AgentCore.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Инструмент `shell` (джейл, таймаут 15с, кап вывода) + `MANAGE_EXTERNAL_STORAGE` с баннером; поле ввода поднимается с клавиатурой (`imePadding`) | `ActionExecutor.kt`, `AgentCore.kt`, `AndroidManifest.xml`, `MainActivity.kt` | ✅ |
| **Android App** | История чата переживает сворачивание и убийство процесса (`ConversationStore`, JSON в filesDir) | `ConversationStore.kt`, `AgentSession.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Бабл-оверлей (`TYPE_ACCESSIBILITY_OVERLAY`, без лишних разрешений): спиннер/готово, тап — чат, лонгпресс — стоп; из дерева для модели вырезан; Стоп в уведомлении, тост+вибрация | `LldroidAccessibilityService.kt`, `AgentSession.kt`, `AgentManager.kt` | ✅ |
| **Android App** | Shell-бэкенды: root (`su -c`) и Shizuku (UserService с UID shell) с авточейнингом для `logcat`; честные тоглы в настройках; `privileged=true` проверен на Shizuku 13.5.4 (UID 2000). Shizuku 13.6.0 падает в UserService на MediaTek/Android 16 — использовать 13.5.4 или патч | `ShizukuBridge.kt`, `ShellService.kt`, `IShellService.aidl`, `ActionExecutor.kt`, `AgentCore.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Shizuku-фолбек на plain при сбое биндинга (logcat не «отваливается»); из промпта убрана подсказка про самодиагностику и добавлен запрет чинить/дебажить само приложение | `ActionExecutor.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Навигация: системный «назад» на настройках возвращает в чат (`BackHandler`), убрана белая вспышка перехода (тёмная тема окна + `Surface`-фон) | `MainActivity.kt`, `themes.xml` | ✅ |
| **Android App** | Предиктивный back: настройки едут за пальцем (`PredictiveBackHandler` + `Animatable`), отмена плавно возвращает, чат остаётся смонтированным (не теряет скролл) | `MainActivity.kt`, `AndroidManifest.xml` | ✅ |
| **Android App** | Хронология как в OpenCode: сообщение = список частей (`ChatPart.Text/Thinking/Tool`) в порядке появления; сериализация с миграцией старого формата | `ChatModels.kt`, `AgentSession.kt`, `ConversationStore.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Фикс «Path bounds must not be negative»: кламп координат жестов в границы экрана, try/catch вокруг действий, сброс хэша экрана на старте задачи | `ActionExecutor.kt`, `AgentCore.kt` | ✅ |
| **Android App** | История чатов (ChatGPT/Gemini-style): список разговоров с группами Сегодня/Вчера/Ранее, авто-заголовок из первого сообщения, переименование/удаление (долгий тап), миграция легаси | `ConversationStore.kt`, `AgentSession.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Группировка шагов между текстами: `ActivityBlock` со счётчиком («Использовано 36 вызовов · 5 мыслей — Тап ×12…»), rememberSaveable-раскрытие, скролл-лимит 360dp | `ChatBlocks.kt`, `MainActivity.kt` | ✅ |
| **Android App** | Аудит-фиксы: стек оверлеев (настройки поверх чатов), направления анимаций, navJob, graphicsLayer (draw-only), автоскролл по near-bottom, consumeWindowInsets, бейджи вместо фейк-чипов, RU-унификация, эмодзи из итогов, values-night | `MainActivity.kt`, `AgentCore.kt`, `themes.xml`, `values-night/` | ✅ |
| **Инфра** | SDK переехал на C:\Dev\android (local.properties + buildToolsVersion 35), лицензии приняты | `local.properties`, `app/build.gradle.kts` | ✅ |
| **Android App** | Фиксы по аудиту 30.11: снимок при debounce-сохранении и flush (не теряем хвост/чужой чат), hasUser-флаг и атомарные записи с уникальным tmp, сила стека (snapTo(0) после pop, скрим между слоями), автоскролл к низу по stickToBottom, ToolCard/группы на rememberSaveable, фиксы inputText/Shizuku workDir/root-кэш, POST_NOTIFICATIONS, ключ API вне исходников | `AgentSession.kt`, `ConversationStore.kt`, `MainActivity.kt`, `ActionExecutor.kt`, `ShizukuBridge.kt`, `LldroidAccessibilityService.kt`, `app/build.gradle.kts` | ✅ |
| **Android App** | Мультипровайдерный API: 5 встроенных (Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM) + кастомные OpenAI-совместимые (имя, base URL, ключ, флаг зрения); ID моделей грузятся из `/models` провайдера, кэшируются в prefs на 6 ч и автообновляются при открытии настроек/смене провайдера/ключа; ошибка или пустой ответ не затирают последний удачный список; vision-предупреждение пересчитывается по выбранной модели (NVIDIA: vision/vl/vlm/llava/vila/multimodal/nvclip/paligemma/fuyu/kosmos/cosmos/omni/video) | `LlmProvider.kt`, `ProviderConfig.kt`, `ProviderDialog.kt`, `ModelSupport.kt`, `ModelCachePolicy.kt`, `LlmApi.kt`, `AgentCore.kt`, `SettingsManager.kt`, `MainActivity.kt` | ✅ |
| **Инфра** | GitHub Actions CI: Python core (ruff/mypy/pytest), connector SDK (ruff/mypy/pytest), Android `assembleDebug` на JDK 17 + artifact APK; badge в README | `.github/workflows/ci.yml` | ✅ |
| **Android App** | Локализация RU/EN: переключатель в настройках, строковый каталог `AppText`, перевод всего UI, чат-лейблов, ошибок, тостов и уведомлений; ответы агента больше не привязаны к языку интерфейса — модель отвечает на языке пользователя; выбор сохраняется в prefs | `Localization.kt`, `MainActivity.kt`, `AgentCore.kt`, `ChatBlocks.kt`, `LldroidAccessibilityService.kt`, `TesseractVisionProvider.kt`, `connector/` | ✅ |
| **Android App** | Коннектор LACP 0.1: foreground-сервис, исходящий WSS, JSON-RPC 2.0, pairing-код 5 мин, device token в Android Keystore, `ui.snapshot` с redaction, screenshot-артефакты с SHA-256, tap/longPress/swipe/text/key/launch, read-only shell по разрешению, локальное подтверждение shell/app launch (уведомление + диалог), одна команда за раз (`BUSY`) и `connector.cancel`, `DEVICE_LOCKED`, события (включая `permissionChanged`), rate limit, аудит (включая решения approval), локальный стоп. На устройстве проверены: `BUSY` → `cancel` → `CANCELLED`, подтверждение shell/app launch, grant «на 5 минут», `DEVICE_LOCKED` для tap и key | `connector/ConnectorService.kt`, `ConnectorSession.kt`, `ConnectorApprovals.kt`, `ConnectorApprovalReceiver.kt`, `ConnectorApprovalDialog.kt`, `ConnectorSnapshot.kt`, `ConnectorSettings.kt`, `ConnectorPolicy.kt`, `ConnectorArtifacts.kt`, `ConnectorAudit.kt`, `ConnectorModels.kt`, `ConnectorSettingsSection.kt`, `AndroidManifest.xml` | ✅ |
| **Connector SDK** | Python host adapter: WebSocket-сервер, typed models, host-issued token (SHA-256 hash, TTL 24 ч, scopes read по умолчанию, ACK перед коммитом, pending-token grace при потере ACK, rotation/revoke), bind 127.0.0.1, TLS вне loopback, Origin allowlist, auth rate limit/lockout, `DeviceSession.cancel`, 52 integration/contract-теста с mock-устройством (no-secret first frame, wrong pairing, token poisoning, expiry, rotation, ACK durability, read-only scopes, concurrent handshake, Origin/TLS, CLI redaction, host-issued token round-trip, `BUSY`, отмена, stale snapshot, oversized artifact, reconnect, события, per-method jsonschema, artifact id/offset/eof/sha); проверено на телефоне через adb reverse | `connector/python/`, `connector/protocol/` | ✅ |
| **Connector SDK P1** | `event_handler` вынесен в отдельный dispatcher (не блокирует reader; bounded queue 100, overflow drop для handler; close/wait_closed не self-await и отменяют заблокированный non-current handler), timeout и CancelledError отправляют `connector.cancel` best-effort, explicit `l-N` request-id сдвигает счётчик и не переиспользуется | `client.py`, `test_connector_host.py` | ✅ |
| **Android P1** | Hash oracle: `event.screenChanged.treeHash` — SHA-256 по redacted snapshot JSON, без изменения latest snapshot; redaction покрывает password/OTP/2FA (id/hint/desc, короткий numeric; autofill hints недоступны в a11y-дереве), SystemUI/шторка исключены; live: 64 hex, стабилен, меняется на смену экрана, не меняется при вводе в password/OTP | `ConnectorSnapshot.kt`, `ConnectorService.kt`, `LldroidAccessibilityService.kt`, `ConnectorRedaction.kt`, `ConnectorSnapshotPolicy.kt` | ✅ |
| **Android P1** | Lock/freshness: `ui.snapshot`, `screen.capture`, `shell.exec` и input требуют разблокированного экрана (allow-while-locked off по умолчанию); snapshot TTL 1500 мс, сверка foreground/rotation/treeHash, инвалидация после input/shell, `input.key` требует snapshotId | `ConnectorSession.kt`, `ConnectorSnapshot.kt`, `ConnectorSettings.kt`, `ConnectorSettingsSection.kt` | ✅ |
| **Android P1** | Memory quotas: response cache 1 MiB/64 ключа `method+id`, artifacts 24 MiB/5 минут/20 штук, inline screenshot 1 MiB, screenshot 8 MiB; frame cap 4 MiB до JSON-парсинга (OkHttp 4.12 — после аллокации) | `ConnectorResponseCache.kt`, `ConnectorArtifacts.kt`, `ConnectorService.kt`, `ConnectorModels.kt` | ✅ |
| **Android P1** | Shell/auth: argv-allowlist read-only команд без `sh -c` (quotes/IFS/`$()` не исполняются), approval на каждый shell-вызов; auth lockout 5/5 минут, очистка pairing code, device-side `expiresAt` enforcement, pairing code зашифрован, clipboard-копирование убрано; глобальный `FLAG_SECURE` снят в 0.8 — приложение можно скриншотить и демонстрировать | `ConnectorShell.kt`, `ConnectorAuthLimiter.kt`, `ConnectorAuthPayload.kt`, `ConnectorService.kt`, `ConnectorSettings.kt`, `MainActivity.kt` | ✅ |
| **Android P2** | Input per-package blocklist (SystemUI по умолчанию), cleanup artifacts/snapshot/cache/grants на stop/destroy/reconnect, `event.stopped.reason` (host/local), `input.sensitive`, `input.tap.durationMs`, API29 `screen.capture` → `UNSUPPORTED`, POST_NOTIFICATIONS fallback (in-app dialog), shell dialog скрывает «На 5 минут», RU/EN строки | `ConnectorInputPolicy.kt`, `ConnectorSession.kt`, `ConnectorService.kt`, `ConnectorSettingsSection.kt`, `ConnectorApprovals.kt`, `ConnectorApprovalDialog.kt`, `Localization.kt` | ✅ |
| **Contract** | Per-method LACP schemas (`lacp-0.1.methods.json`), 45 examples, jsonschema-тесты в CI, CLI camelCase, artifact strictness (id/offset/nextOffset/eof/sha/size) | `connector/protocol/`, `connector/python/tests/test_protocol_contract.py`, `client.py` | ✅ |
| **Live smoke** | Xiaomi 2311DRK48G, Android 16: redaction password/OTP, snapshot TTL 1500 мс, инвалидация после key, cache `method+id`, inline 85 606 B, artifact size/SHA, `DEVICE_LOCKED` для snapshot/capture/shell; pairing lockout: 5 неудач → `retryAfterMs≈180000`, close 4003, реальный host получил TIMEOUT; shell approval: `getprop` → 16/exit 0, повторный вызов снова approval, кнопки «На 5 минут» нет, `echo '$(id)'` вернул литерал, `getprop ...; id` не выполнил `id`, `rm`/`sh -c`/`cat`/`pm uninstall`/`dumpsys notification` → FORBIDDEN без prompt, `logcat` → INVALID_PARAMS; после теста активен только foreground id=43, approval-запросов нет, устройство снова заблокировано | `docs/TODO.md` | ✅ |
| **Connector runtime** | Approval grants очищаются на disconnect/stop/revoke/новый hello; глобальный выключатель approval убран; grant привязан к точной команде/пакету. Reconnect: `connect()` отменяет pending reconnectJob, сбрасывает session/sessionSocket и in-flight; socket generation закрывает fast-assignment race; backoff сбрасывается только после auth. Rotation обновляет host capabilities; token-auth renewal отправляет новый `expiresAt`. Live: A grant → A_REPEAT/A_AFTER_B без вопроса, B → FORBIDDEN, после reconnect снова approval; auth-failure backoff 1/2/4/8/16 с; manual connect во время pending reconnect без дубля; параллельные команды одного `DeviceSession` → один OK, второй `BUSY` (live 2026-12-14, `scripts/live_busy.py`); два устройства → TODO | `ConnectorApprovals.kt`, `ConnectorApprovalGrants.kt`, `ConnectorService.kt`, `ConnectorBackoff.kt`, `ConnectorReconnectGate.kt`, `client.py` | ✅ |
| **Connector security** | P0 auth: challenge-response hello (nonce), хост не отправляет pairing code/token, pairing code проверяется вместе с `deviceId`, host-issued token, hash вместо plaintext, TTL/scopes, rotation/revoke, secret scan примеров в CI; на устройстве проверены pairing, hash в token store, rotation и reconnect с новым токеном | `ConnectorService.kt`, `ConnectorSession.kt`, `ConnectorSettings.kt`, `ConnectorAuthPayload.kt`, `client.py`, `scripts/check_secrets.py` | ✅ |
| **Инфра** | Старый HTTP-сервер (`src/main.py --server`) и `scripts/start_server.sh` удалены; коннектор заменяет его как единственный удалённый интерфейс | `src/main.py`, `scripts/` | ✅ |
| **Инфра** | Публичный репозиторий: README на английском (основной) и `README.ru.md` с кнопкой переключения языка, релиз 0.5.2 с debug APK и двуязычными заметками, скриншоты чата и настроек, лицензия Apache-2.0 | `README.md`, `README.ru.md`, `LICENSE`, `docs/assets/screenshots/` | ✅ |
| **Android App** | Настройки доступа: Root/Shizuku-тоглы активны только при реально доступном бэкенде (иначе выключены и показывают статус); API-ключ вводится в приложении (Настройки → API, SharedPreferences) и не хранится в коде/APK; поле ввода многострочное — Enter переносит строку, отправка только кнопкой; баннер службы доступности реактивный | `SettingsManager.kt`, `MainActivity.kt`, `AgentCore.kt`, `LldroidAccessibilityService.kt` | ✅ |
| **Android App** | Аудит субагентов: FGS-subtype в манифесте, выкинут `input`-фолбек, `press_key RECENTS`, честный `hb.close()`, атомарные записи, инвалидация OCR-кэша в verify, `ConversationStore` на IO | все `app/` | ✅ |
| **Android App** | Починка запуска приложений: `<queries>` в манифесте, живой только intent-путь (мёртвые monkey/am выкинуты), правило «только launch_app»; shell: оба потока, маркеры обрезки, exit 126, эхо команды | `AndroidManifest.xml`, `ActionExecutor.kt`, `AgentCore.kt` | ✅ |
| **Android App** | Material Expressive 3, AnimatedContent-переходы | `ui/theme/Theme.kt`, `MainActivity.kt` | ✅ |

## Конфигурация окружения

| Переменная | Значение | Описание |
|-----------|---------|----------|
| `LLM_MODEL` | `deepseek` | Используемый LLM |
| `DEEPSEEK_MODEL` | `deepseek-v4-pro` | Модель DeepSeek |
| `ENVIRONMENT` | `pcadb` | Среда исполнения |
| `SAFETY_MODE` | `permissive` | Режим безопасности (для тестов) |

## Доступные DeepSeek модели

Модели не зашиты в приложение: список загружается из `GET https://api.deepseek.com/models`.

| Модель | Версия | Зрение |
|--------|--------|--------|
| `deepseek-flash` | DeepSeek-V4.1-Flash-1017 | ✅ |
| `deepseek-v4-pro` | DeepSeek-V4-Pro-0813 | ❌ |

## Производительность (Xiaomi, PCADB)

| Команда | Время (мс) |
|---------|-----------|
| `uiautomator dump` | 2 670 |
| `screencap -p` | 1 512 |
| `input tap` | 79 |
| `input text` | 85 |
| `am start` | 76 |
| `press HOME` | 243 |

## Результаты сценариев (5/5 пройдено)

| Сценарий | Шагов | Время |
|----------|-------|-------|
| Press HOME | 2 | 25.1s |
| Open Settings | 2 | 17.4s |
| Take screenshot | 2 | 23.3s |
| HOME button | 2 | 16.6s |
| Open Chrome | 2 | 20.9s |
| **Всего** | **10** | **103s** |

## Файлы, генерируемые при работе

| Файл | Назначение |
|------|-----------|
| `lldroid.log` | Основной лог |
| `lldroid_audit.log` | Аудит-лог (JSON-lines, каждое действие) |
| `checkpoints/checkpoint_*.json` | Чекпоинты состояния |
| `structured.log` | Структурированный лог событий |

## Известные ограничения

1. **DeepSeek не поддерживает Vision** — `image_url` вызывает 400 ошибку. При ошибке — fallback на text-only.
2. **uiautomator dump медленный** — 2.7с на захват.
3. **TermuxEnvironment не протестирован** на устройстве.
4. **Gemini SDK** — используется `google-genai` (API быстро меняется).
5. **Коннектор v1** — нет MCP, облачного pairing и root-shell; `input.key ENTER` не во всех приложениях отправляет форму.

## Тесты

- **147 тестов Python-ядра**
- **52 integration/contract-теста коннектора** (`pytest connector/python/tests -q`; 1 POSIX-only тест пропускается на Windows)
- **Legal**: `check_legal_assets.py` — `legal assets OK`; экран «Лицензии» проверен на устройстве — три документа, прокрутка, back, RU/EN; в APK лежат `LICENSE`, `NOTICE` и `THIRD_PARTY_NOTICES.txt`.
- **ruff**: ошибок нет (ядро и коннектор)
- **mypy**: ошибок нет (ядро и коннектор)
- **Android**: `assembleDebug` проходит; 109 JVM-тестов (Markdown, шкала лимита действий, модели, политика коннектора, auth payload/scopes/expiry, approval grants, backoff, reconnect gate, redaction, OTP/2FA, SystemUI, shell allowlist, auth limiter, input policy, response cache, artifacts, NVIDIA vision, TTL-кэш моделей, TerminalBuffer/ANSI, ABI Debian, qemu-план PRoot и фильтр linker-warning); коннектор проверен на устройстве: challenge-response pairing, host-issued token, hash в token store, ACK, read-only scopes (`TAP_ERROR CAPABILITY_DISABLED`), rotation с выдачей input/shell, reconnect с новым токеном, snapshot, tap, screenshot, shell, подтверждение shell/app launch в диалоге, grant «на 5 минут» для app.launch (A_REPEAT/A_AFTER_B без вопроса, B → FORBIDDEN, после reconnect снова approval), shell требует approval каждый раз, auth-failure backoff 1/2/4/8/16 с, manual connect во время pending reconnect без дубля, parallel: `BUSY` на одном `DeviceSession` (live 2026-12-14, один OK + один BUSY); второй реальный клиент/устройство → 4009 не проверен, `connector.cancel` → `CANCELLED`, `DEVICE_LOCKED` для tap/key/snapshot/capture/shell; в аудите есть записи `approval` с `allow`/`allow_session` и редактированием команд; RU/EN UI проверен, английский запрос → английский ответ (языковая директива убрана из промпта); `ocr` вызван агентом и вернул текст; `ui_tree` вернул XML и пакет `com.lldroid.agent`; `web_search` вернул погоду с источником; SearXNG-провайдер проверен через mock JSON-сервер и настоящий SearXNG в Docker; DeepSeek Search API проверен вживую; `/models` DeepSeek вернул `deepseek-flash` и `deepseek-v4-pro`, загрузка и выбор модели проверены; `see` на `deepseek-flash` описала экран, `see` на V4 Pro даёт понятный отказ; кастомный OpenAI-совместимый провайдер добавлен и проверен на mock API (`mock-model` → `pong from custom provider`); Markdown проверен на устройстве: H1–H3, списки, task list, таблица, вложенная цитата, код с подсветкой и копированием, ссылки, инлайн-стили и встроенная картинка; `file_mkdir`/`file_copy`/`file_move`/`file_list` проверены через `adb`; `webfetch` вернул заголовок и текст `example.com`; shell `cwd=/sdcard` и `timeout_ms=60000` проверены; `privileged=true` через Shizuku 13.5.4 вернул UID 2000.
- **16 KB (qemu)**: `xbridge_api36` (x86_64, Android 16, PAGE_SIZE 16384) — чистая установка Debian из preloaded rootfs (~80 с), диагностика `Pages: 16384 bytes (qemu-user fallback)`, `qemu-x86_64 version 11.1.4`, PRoot exit=0; в гостевом окружении `uname`, `getconf PAGE_SIZE` → 4096, `id`/`sudo -n id` → uid 0, `apt-get update`, git/gcc/python3/libc6-dev, gcc hello.c и запуск, `/sdcard`, python3, терминал с историей; linker-warning в выводе отсутствует. `apt-get install` упёрся в 10-минутный лимит debug-интента, но dpkg завершил настройку: `dpkg --audit` пуст, все пакеты сконфигурированы. Регрессия на `emulator-5556` (x86_64, PAGE_SIZE 4096): `Pages: 4096 bytes (native)`, qemu-libs не распаковываются, apt-conf qemu отсутствует, shell/sudo/`/sdcard` работают.

## Ближайшие шаги по роадмапу

- **Фаза IV (в процессе)**: Открыть `app/` в Android Studio → Gradle Sync → собрать APK → протестировать на устройстве
- После сборки: заменить `AgentCore.kt` на вызов Python-ядра через Termux/Chaquopy
