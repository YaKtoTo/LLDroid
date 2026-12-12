# Незавершённое

Список того, что осознанно не доделано или не проверено до конца.
Обновляется по мере закрытия пунктов.

## Коннектор для внешних агентов

> Отложено до появления внешнего агента-клиента: коннектор open source, но сценарии с двумя клиентами пока не на чем прогнать.

- [x] NVIDIA NIM provider: Android (built-in OpenAI-compatible, `/models` + `/chat/completions`, Bearer, vision heuristic) и Python (`LLM_MODEL=nvidia`); TTL-кэш списков моделей 6 ч с автообновлением и stale при смене ключа.
- [x] P0 auth: challenge-response hello, host-issued token, hash/TTL/scopes, ACK перед коммитом, rotation/revoke, bind 127.0.0.1, TLS вне loopback, Origin allowlist, auth rate limit/lockout, secret scan. Проверено на устройстве.
- [x] Live-проверка ACK и read-only scopes: pairing, ping/snapshot, `tap` → `CAPABILITY_DISABLED`, rotation → input/shell, reconnect с новым токеном.
- [x] Approval grants: `grants` очищаются на disconnect/stop/revoke/новый hello; глобальный выключатель approval убран, shell/app launch всегда требуют подтверждения. Live: grant на точную команду, другая команда снова спрашивает, после reconnect grant очищен.
- [x] Reconnect race: `connect()` очищает `session`/`sessionSocket` и in-flight, отменяет pending reconnectJob; socket generation закрывает fast-assignment race; backoff сбрасывается только после auth. Live: 1/2/4/8/16 с, manual connect без дубля, второй клиент 4009.
- [x] Host P1: `event_handler` вынесен из reader (bounded queue 100, overflow drop), close/wait_closed не self-await'ят и отменяют заблокированный non-current handler, timeout и CancelledError отправляют `connector.cancel`, explicit request-id сдвигает counter и не переиспользуется.
- [x] Android P1: hash oracle — SHA-256 по redacted snapshot, OTP/2FA-эвристики, SystemUI/шторка исключены, latest snapshot не инвалидируется.
- [x] Live-проверка treeHash на устройстве: 64 hex, смена/стабильность, password/OTP-ввод не меняет hash.
- [x] Android P1: `DEVICE_LOCKED` для snapshot/capture/shell (allow-while-locked off), snapshot TTL 1500 мс + foreground/rotation/treeHash + инвалидация после действия, memory quotas (cache 1 MiB/64, artifacts 24 MiB/5 мин, inline 1 MiB), shell argv-allowlist + approval на каждый вызов, auth lockout 5/5 мин + device-side expiresAt.
- [x] Android P2: input per-package blocklist, pairing code encrypted + clipboard убран, responseCache `method+id`, cleanup на stop/destroy/reconnect, `event.stopped.reason`, `input.sensitive`/`tap.durationMs`, API29 `screen.capture` → `UNSUPPORTED`, POST_NOTIFICATIONS fallback, RU/EN строки. Глобальный `FLAG_SECURE` снят в 0.8: приложение снова можно скриншотить и демонстрировать.
- [ ] Остаточные P2: OkHttp 4.12 не умеет frame cap до аллокации; autofill hints недоступны в AccessibilityNodeInfo; `input.key ENTER` в части приложений не отправляет форму; при выключенных notifications approval доступен только в in-app dialog (background → TIMEOUT).
- [x] Contract: полная per-method LACP schema + 45 examples + jsonschema/contract tests в CI; CLI camelCase; artifact strictness (id/offset/nextOffset/eof/sha/size).
- [x] ACK split-brain: pending-token сохраняется до ACK; если ACK потерян, следующий hello с этим токеном принимается и promotes в current. Rotation при потере ACK требует re-pair (documented residual).
- [x] Старый example token: device token отозван, устройство перепарено 2026-12-07; историческое значение не совпадает с текущим host token и недействительно. History rewrite не делали — нужно отдельное подтверждение; в истории остаётся мёртвое значение.
- [x] Live pairing lockout: после 5 неудачных auth устройство вернуло `retryAfterMs≈180000`, закрыло 4003; реальный host с валидным токеном получил TIMEOUT.
- [x] Live shell approval: `getprop` → approval → stdout 16/exit 0; повторный вызов снова требует approval (кнопки «На 5 минут» нет); `echo '$(id)'` вернул литерал, `getprop ...; id` не выполнил `id`; `rm`/`sh -c`/`cat`/`pm uninstall`/`dumpsys notification` → FORBIDDEN без prompt, `logcat` → INVALID_PARAMS; после теста approval-запросов нет, устройство снова заблокировано.
- [ ] MCP-адаптер поверх LACP (отдельный слой, не в v1).
- [ ] Облачный pairing-сервис и вход по аккаунту (в v1 хост запускает пользователь).
- [x] Проверить `BUSY` и `connector.cancel` на устройстве: пока ждёт подтверждения shell, `ui.snapshot` получил `BUSY`, `cancel` освободил устройство, исходный запрос вернул `CANCELLED`.
- [x] Проверить подтверждение shell/app launch на устройстве: диалог «Разрешить / На 5 минут / Запретить», grant на 5 минут пропускает второй shell без вопроса, запуск Settings подтверждён. После P1 shell требует подтверждение на каждый вызов; grant остаётся только для app.launch.
- [ ] Проверить `BUSY` вторым реальным клиентом (второй hello); сейчас проверены параллельные команды одного клиента.
- [x] Проверить `DEVICE_LOCKED` после блокировки экрана: `input.tap` и `input.key HOME` вернули `DEVICE_LOCKED`, оба запроса попали в аудит.
- [ ] Проверить локальную остановку из уведомления на всех прошивках.
- [ ] Проверить `wss://` с реальным сертификатом (сейчас проверен `ws://localhost` через `adb reverse`).
- [ ] `input.key ENTER`: в части приложений не отправляет форму (нужен IME-путь).
- [x] Выпустить новые релизы: 0.3.0, 0.4.0, 0.5.0 (динамические модели и Shizuku), 0.5.1 (лицензии и коннектор), 0.5.2 (новая иконка).
- [ ] Решить, нужен ли отдельный `release`-вариант APK с подписью (сейчас debug).

## Приложение

- [x] 16 KB page size: qemu-user 11.1.4 (Termux) как runner PRoot `-q` для arm64/x86_64, 4 KB-путь без изменений; live на x86_64-эмуляторе API 36 `xbridge_api36` (apt, sudo, gcc/git/python, hello.c, `/sdcard`, `/workspace`); регрессия 4 KB на втором эмуляторе — native-путь без изменений. Ограничения режима: медленнее, apt-sandbox off, `sudo` — wrapper без смены пользователя; в `docs/DEBIAN.md` §3.3/§16.
- [ ] 16 KB arm64: live-тест на реальном устройстве (бинарники qemu-user-aarch64 уже в APK); сейчас проверен только x86_64-эмулятор.
- [x] Debian-среда: arm64/armv7/x86/x86_64 проверены live (apt, sudo, gcc/git/python, /sdcard, терминал с историей, Shizuku-мост UID 2000); armv7 — Redmi 6 LineageOS 10 / API 29, `armv7l`, release gate закрыт; подтверждений опасных host-команд нет by design. arm64 16 KB live — по возможности.
- [x] Локализация RU/EN: переключатель в настройках, перевод интерфейса, чата, ошибок и уведомлений.
- [x] Tesseract OCR: `resultIterator is null` — перед итератором вызывается `getUTF8Text()`, есть fallback на plain text.
- [x] Живой тест `file_copy`/`file_move`/`file_mkdir` на устройстве: копия, переименование и листинг папки проверены через `adb`.
- [x] Живой тест `webfetch` на устройстве: `https://example.com` вернул заголовок и текст.
- [x] Живой тест `ui_tree`: агент получил XML и определил пакет `com.lldroid.agent`.
- [x] Живой тест поисковых API: DeepSeek Search и настоящий SearXNG (Docker + `adb reverse`) проверены; реальные Exa/Tavily/Brave/Serper — без ключей.
- [x] Модели не зашиты: список грузится из `/models` провайдера и кэшируется; выбор модели для всех провайдеров.
- [x] Кастомные OpenAI-совместимые провайдеры: имя, base URL, ключ, загрузка моделей; проверено на mock API.
- [x] Ответы агента на языке пользователя: языковая директива убрана из system prompt; английский запрос → английский ответ.
- [x] Подсветка синтаксиса в блоках кода (Kotlin/Java, Python, JS/TS, JSON, Shell, SQL, YAML и др.) и встроенные изображения в Markdown.
- [x] JVM-тесты Markdown и каталога моделей: 22 теста, CI запускает `testDebugUnitTest`.
- [x] `see` на vision-модели: DeepSeek `deepseek-flash` описала экран; fallback на дерево UI тоже проверен.
- [x] `shell privilege=true` через Shizuku 13.5.4: `id -u = 2000`, backend `shizuku`. Shizuku 13.6.0 падает в UserService на MediaTek/Android 16.
- [x] Убрать накопленные пустые файлы чатов у старых установок: `ConversationStore.list()` удаляет файлы без сообщений пользователя и протухшие `.tmp`.
- [x] Проверить `ChatStore`-упоминания в старых документах (исторические ссылки) — заменены на `ConversationStore`.
- [x] Добавить скриншоты в README (чат с Markdown, таблица/код, настройки веб-поиска).
- [x] Решить вопрос лицензии репозитория: Apache-2.0 (`LICENSE` в корне).
- [x] Ручная проверка экрана «Лицензии» на устройстве: список, три документа, прокрутка, back, RU/EN.

## Инфраструктура

- [x] CI для `assembleDebug`, `ruff`, `mypy`, `pytest` (`.github/workflows/ci.yml`).
- [ ] Ротация/хранение ключей в CI, если появится автоматическая сборка.

## 0.8

### Агент

- [ ] Дерево доступности: клики/ввод/скролл по `node`/`text`/`rid`, сверка подписи и отказ при устаревшем снимке.
- [ ] Пакетные действия: несколько шагов одним ответом, `wait_for`/`wait_gone`, остановка на первой ошибке, лимит шагов.
- [ ] Память между сессиями: факты/предпочтения/пути, инструменты `memory_*`, экран «Память»; без паролей и 2FA.
- [ ] Сжатие сессии: бюджет контекста, обрезка старых UI-дампов, summary старых сообщений.
- [ ] Retry LLM: повторы на 408/429/5xx/IOException, `Retry-After`, отменяемый HTTP-вызов.

### Чат и UX

- [ ] Очередь сообщений: можно писать и отправлять, пока агент работает; сообщения копятся и уходят после завершения текущего run.
- [ ] Очередь: чипы над композером с превью, счётчиком, «отправить сейчас» и удалением; очередь переживает перезапуск.
- [ ] Отмена: стоп текущего run (очередь остаётся), удаление конкретного сообщения из очереди, «отменить и отправить это».
- [ ] Копирование: кнопка «Копировать» у сообщения (текст + Markdown, блоки кода), копирование сообщения пользователя, toast/haptic.
- [ ] Действия с сообщением: long-press/меню — копировать, повторить (агент), изменить и отправить (пользователь), удалить.
- [ ] Regenerate/retry: повтор последнего ответа и кнопка «Повторить» на ошибке сети.
- [ ] Edit and resend: изменить сообщение пользователя, обрезать историю после него и запустить заново (с подтверждением).
- [ ] Черновики: текст композера сохраняется per-chat и переживает переключение/перезапуск.
- [ ] Кнопка «вниз» и индикатор непрочитанного, когда лента прокручена вверх.
- [ ] Статусы сообщений: queued / running / done / error / stopped, время и модель.

## После 0.8

### 0.8.1

- [ ] Checkpoint/resume: сохранять состояние run (task, messages, evidence, счётчики) и предлагать «Продолжить» после смерти процесса.
- [ ] `screen_diff`: компактный дифф добавленных/удалённых элементов после действия.
- [ ] Shell background/TTY: `background`, лог в файл, `shell_logs`, `shell_kill`, `script -qec` для pty.
- [ ] Файлы: `file_read` с `offset`, `file_grep`, `file_tail`; потоковая запись до 1 МБ.
- [ ] Local web opt-in: разрешить private/local адреса только по настройке, с предупреждением.
- [ ] `ask_user`: пауза run, вопрос в чат, продолжение после ответа (логины/2FA/разрешения).
- [ ] Share/export: чат в Markdown/JSON и отдельное сообщение через Android share sheet.
- [ ] Ветки: edit-and-resend создаёт ветку, переключение между ветками.
- [ ] Модель в композере: быстрый выбор модели для следующего сообщения.
- [ ] Мультивыбор сообщений: копировать/удалить несколько подряд.
- [ ] Поиск по текущему чату с подсветкой и переходом между совпадениями.

### 0.9

- [ ] Скиллы: локальные пакеты (Markdown + manifest), индекс в system prompt,
      инструмент `skill(name)`, импорт из файла/URL, экран «Скиллы».
- [ ] MCP-клиент: Streamable HTTP/SSE, конфиг серверов, `tools/list` → инструменты агента,
      `mcp_call`, таймауты, allow-list, экран «MCP».
- [ ] Фоновые/отложенные задачи: WorkManager + foreground-уведомление, best-effort.
- [ ] Уведомления и буфер обмена: NotificationListener, `ACTION_COPY/PASTE`.
- [ ] Очередь задач: несколько задач подряд, статусы, отмена.
- [ ] OCR: upscale, psm, мелкий текст и иконки.
- [ ] Вложения: изображения/файлы, камера, голосовой ввод.
- [ ] Slash-команды: `/new`, `/stop`, `/model`, `/clear`, `/compact`, `/memory`.
- [ ] Поиск по всем чатам, pin/archive/folders.
- [ ] Уведомление о завершении фонового run.

### 1.0

- [ ] Сабагенты: дочерние сессии со своим контекстом, моделью и набором инструментов;
      родитель ставит задачу и получает результат; параллельный запуск, лимиты,
      отмена и просмотр шагов.
- [ ] SMS, звонки, камера, микрофон.
- [ ] MCP-сервер поверх LACP-коннектора.
- [ ] Видео/непрерывное наблюдение экрана.

### Не делаем автоматически

- Пароли, 2FA и платёжные данные: только `ask_user` + ручной ввод, без хранения секретов.
- Выдача runtime-разрешений за пользователя: Android не позволяет, только deep link в настройки.
- `exec`/symlink на `/sdcard`: ограничение FUSE, сборка только в `/workspace`.
