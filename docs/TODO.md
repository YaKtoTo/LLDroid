# Незавершённое

> **31.12.2026 (1.0.2 выпущен):** ветка `fix/1.0.2` влита в `master`, тег `v1.0.2`, GitHub Release опубликован (подписанный APK, SHA-256 в ассетах); добавлен fallback Liquid Glass для Android 10–12 (API 29–32: размытый backdrop + кольцевое преломление у кромки, переключатель теперь влияет на вид); проверено на Redmi 6 (Android 10, API 29), эмуляторе Android 11 (API 30), Poco (Android 16) — обновление поверх с сохранением данных. F-Droid MR `!65240` обновлён на 1.0.2; осталось дождаться подтверждения личности GitLab и перезапустить pipeline. Актуальные задачи 1.0.x — ниже.

> **31.12.2026 (хотфикс 1.0.1 выпущен):** ветка `fix/1.0.1` влита в `master`, тег `v1.0.1`, GitHub Release опубликован (подписанный APK, SHA-256 в ассетах); исправлен краш release-сборки на Android 10–12 (`RuntimeShader` check-cast от R8); проверено на Redmi 6 (Android 10, armv7), CI/Release зелёные. F-Droid metadata в MR `!65240` обновлена на 1.0.1; осталось дождаться подтверждения личности GitLab и перезапустить pipeline. Актуальные задачи 1.0.x — ниже.

> **31.12.2026 (релиз):** LLDroid **1.0.0** опубликован: тег `v1.0.0`, GitHub Release с подписанным APK, issue #20 закрыт. Остаются задачи 1.0.x (см. ниже).

> **31.12.2026 (актуально):** ветка `feat/1.0.0-final`, `versionName=1.0.0`, `versionCode=10000000`; 725 JVM-тестов, 174 Python, 55 connector (+1 skip), lint 0 ошибок, `assembleDebug` — зелёные; Samsung Galaxy A56 5G (Android 17 / One UI 9.0) live-проверен (Settings-задача, MCP, скиллы, оверлей); 16 КБ x86_64 эмулятор — приложение запускается. Осталось: release keystore + 4 GitHub-секрета → подписанный `v1.0.0`, merge в `master`, тег, GitHub Release; Redmi armv7 и физический arm64 16 КБ live; issue #20 закрыть после 1.0.0. Старые заметки ниже — исторические.

> **28.12.2026:** полный аудит завершён (см. `BUGS.md` и `docs/STATUS.md`): 716 JVM-тестов, 174 Python, 55 connector, lint 0 ошибок, debug/release сборки, legal/secrets/debian — зелёные. HMAC-аутентификация connector реализована полностью. Следующий шаг — проверка debug APK пользователем на Poco, затем релиз 0.9.0 и подключение оставшихся `[~]`-модулей к 1.0.0.

> **29.12.2026:** 0.9.0 выпущен (debug APK, тег `v0.9.0`). После 1.0.0 обязательно вернуться к оформлению open-source: roadmap, GitHub Issues/метки/milestones, CONTRIBUTING.md, шаблоны — черновик и объяснение в `docs/ROADMAP_AFTER_1.0.md`; плюс задача по лицензии/авторству ниже.

Список того, что осознанно не доделано или не проверено до конца.
Обновляется по мере закрытия пунктов.

## Остаточные находки аудита (1.0.0)

- Критичные и высокие находки `BUGS.md` исправлены (см. `docs/STATUS.md`, циклы ревью 1–6).
- Остаточные low/medium находки из `BUGS.md` не блокируют 1.0.0 и ведутся здесь как известные ограничения; отдельный постатейный перенос — в 1.0.x.
- Аудит безопасности/приватности 1.0: выполнены проверка секретов (`.env`, keystore, b64, токены), HMAC-коннектор, approvals, шифрование ключей/токенов Keystore (с документированным локальным fallback при недоступном Keystore), `allowBackup=false`; открытый пункт — независимый внешний аудит (в 1.0.x).

## 🔥 План до 1.0.0 — 26–31 декабря 2026 (жёсткий дедлайн)

**Цель:** 31.12.2026 выложить LLDroid **1.0.0** — лучше SkyPhone по харнессу, инструментам, приватности и контролю пользователя, при этом с его лучшими UX-идеями.
**Ветка разработки:** `feat/1.0.0-final` (от `master` = v0.9.0). При релизе: merge в `master`, тег `v1.0.0`, GitHub Release с подписанным APK, отправка в F-Droid и RuStore.
**Уже готово в цикле 1.0:** `ToolProtocol` (structured errors `code/reason/hint/retryable`, валидация всех действий, JSON-batch, `dry_run` с предупреждениями); UI v4 + liquid glass на капсуле/композере; OpenCode Zen; динамические reasoning-уровни из API/models.dev; `SessionHealthGuard`, `SmartScroll`, `annotate`, `doctor`, `todo_write`, скиллы, MCP-клиент/`mcp_call`, root-input, slash-команды, очередь сообщений, контекст/чекпойнты; 725 JVM-тестов, 174 Python-теста; live-проверки на Poco. Модули `ReliableInput`, `ActionGeometry`, `AdaptiveObserver`, `ScreenRecorder`, `VoiceInput`, `NotificationTools`, `ClipboardHistory`, `ChatOrganization`, `TaskQueue`, `Subagents`, `TelephonyMediaTools` готовы и покрыты тестами, но ещё не подключены к рантайму/UI (помечены `[~]`).

### P0 — обязательно до 1.0.0

> Синхронизировано с кодом 28.12.2026 (670 JVM-тестов). Галочка `[x]` — работает в приложении и покрыто тестами; `[~]` — модуль готов и протестирован, но ещё не подключён к рантайму/UI; `[ ]` — не сделано.

**Харнесс и паритет/превосходство над SkyPhone**
- [x] `SessionHealthGuard`: grace 3 с при перепривязке Accessibility; сброс входящих батчей без «догоняющего» replay; честный `accessibility_not_connected`; детект `SecurityException`/`INJECT_EVENTS` и OEM-подсказки (Xiaomi/OPPO/vivo/Samsung).
- [x] Умный скролл: `SmartScrollPlanner` подключён к `scroll` (лимит хода 55%, обход overlay/жестовых зон, учёт клавиатуры).
- [~] Надёжный ввод: модуль `ReliableInput` готов и покрыт тестами (вставка с проверкой маркера, IME-safe Enter/scroll, Unicode/clipboard); подключить в `ActionExecutor`/`AgentCore`.
- [x] Экранные аннотации поверх чужих приложений (touch-through): инструмент `annotate` (`circle`/`highlight`/`text`/`clear`) + отрисовка в overlay.
- [~] Формальная геометрия координат: модуль `ActionGeometry` готов и покрыт тестами (Wire→View→Pixel, эпоха поворота/DPI, маппинг tap/see); подключить в `ActionExecutor`.
- [x] `doctor` в настройках: проверка Accessibility/overlay/IME/OCR/Debian/Root/Shizuku/коннектора, человеческие статусы, кнопки «исправить», JSON-статус.
- [ ] MCP-сервер поверх LACP + HTTP/JSON статус run/daemon: `ui_snapshot`, `tap`, `launch_app`, `shell_readonly`, `stop`, `doctor`. (Клиент MCP и `mcp_call` уже есть.)
- [~] Адаптивное наблюдение экрана: модуль `AdaptiveObserver` готов и покрыт тестами; подключить к действиям/наблюдению.
- [x] Root-input backend (`useRootInput` + переключатель в «Shell и права»): инжект tap/longPress/swipe/Home/Back/Recents через `su`-процесс, маршрутизация в `ActionExecutor`.
- [x] UI-редизайн по **v4**: все экраны/подэкраны/настройки в Compose, тёмная M3-тема, капсула без логотипа, liquid glass только на капсуле и композере, шторки/меню на `SurfaceStrong`, 16dp-отступы, кнопка «вниз» по центру, иконка сжатия контекста.
- [x] Todo-компонент выполнения задачи: `todo_write`, `AgentSession.taskProgress`, `AgentEvent.TodoUpdate`, карточка «Мысли и действия» (хронология мыслей/инструментов, таймер, статусы; прогресс-бар сознательно заменён хронологией по решению UX).
- [x] Анимации UI v4 в Compose: переходы экранов/шторок, fade/slide, спиннер шага, плавный стрим, `reduced-motion`.
- [x] Ветки сообщений (edit-and-resend без хранения веток), быстрый выбор модели в верхней капсуле, slash-команды `/new`, `/stop`, `/model`, `/clear`, `/memory`, `/compact`, `/context`.
- [~] Screen record и сравнение кадров N/N-1: `ScreenRecorder`/`ScreenFrameRing` готовы и покрыты тестами; подключить tool-handler и MediaProjection-разрешение.
- [~] Голосовой ввод и voice-режим: `VoiceInput` готов (push-to-talk, субтитры, mute/stop, аудиофокус); подключить UI/сервис.

**Функции 1.0.0**
- [x] Провайдер OpenCode (OpenCode Zen): встроенный OpenAI-совместимый провайдер `https://opencode.ai/zen/v1`, ключ, `/models`, окна и reasoning из models.dev, выбор в листе «Модель». Динамические уровни рассуждений из API (`ReasoningOptions`).
- [~] Сабагенты: модуль `Subagents` готов (лимиты, отмена, результат); подключить tool/UI.
- [x] MCP-клиент: `McpRuntime` + `mcp_call` + allow-list/таймауты + экран «MCP» (добавление/редактирование/удаление/вкл/подключение/инструменты/ошибки) и инструменты `mcp_install`/`mcp_remove`; LLDroid — MCP-клиент.
- [x] Скиллы: `SkillsRuntime`, `skill(name)`, `skill_file`, индекс в system prompt, локальные пакеты/импорт + экран «Скиллы» и `skill_install`/`skill_remove`.
- [ ] Фоновые/отложенные задачи: WorkManager + foreground, уведомление о завершении фонового run. (`TaskQueue` готов как модуль, но не подключён.)
- [~] NotificationListener + `ACTION_COPY/PASTE`: модули `NotificationTools` + `ClipboardHistory` готовы и покрыты тестами; подключить listener и инструменты. Вложения-файлы/изображения уже работают; камера/голос — в подключении `TelephonyMediaTools`/`VoiceInput`.
- [~] Поиск по всем чатам, pin/archive/folders: модуль `ChatOrganization` готов; подключить к UI чатов.
- [~] SMS, звонки, камера, микрофон: модуль `TelephonyMediaTools` готов; подключить инструменты и permissions matrix. MCP-сервер поверх LACP и адаптивное наблюдение — см. выше.
- [ ] Расширение локализации: RU/EN работают; es/fr/de/pt/zh/ja убраны из выбора языка как неготовые — вернуть после полного перевода (можно в 1.0.x).

**Релиз-инжиниринг и качество**
- [~] Release keystore + GitHub Secrets + подписанный release APK: `versionName=1.0.0`, `versionCode=10000000` подняты; осталось создать keystore/4 секрета и запустить тег `v1.0.0`. Workflow `.github/workflows/release.yml`, `proguard-rules.pro` и release-конфиг подготовлены.
- [x] F-Droid metadata (fastlane, anti-features, reproducible build), RuStore карточка, privacy policy, release-доки подготовлены; `check_legal_assets.py` — OK, `check_secrets.py` — `no secrets found`.
- [ ] Аудит безопасности/приватности 1.0: Keystore, approvals, коннектор, экспорт данных, отсутствие секретов в логах/памяти/отчётах.
- [~] Полный прогон: ruff/mypy/pytest Python (174), connector (55+1 skip), Android JVM (725), lint 0, `assembleDebug` — OK; подписанный `assembleRelease` и CI на теге — после секретов.
- [~] Live-проверки: Poco HyperOS 3 — проверено; Samsung Galaxy A56 5G (Android 17 / One UI 9.0: Settings-задача, MCP, скиллы, оверлей) — проверено; остаются Redmi armv7, физический arm64 16 КБ, approvals/OEM-подсказки на OneUI, BUSY/4009 на втором устройстве.
- [ ] Release notes, README/README.ru/STATUS/TODO, скриншоты, APK-артефакт, GitHub Release, F-Droid submission, RuStore upload; merge `feat/1.0.0` → `master`, тег `v1.0.0`.

### График 26–31 декабря

- **26 дек (сб):** `SessionHealthGuard`, умный скролл, надёжный ввод, формальная геометрия; старт переноса UI v4 в Compose; тесты harness-блока.
- **27 дек (вс):** аннотации, `doctor`/диагностика в настройках, OEM-подсказки, адаптивное наблюдение; MCP-сервер + Agent Skill + JSON/HTTP статус; root-input backend; завершить UI v4 и настройки.
- **28 дек (пн):** голосовой ввод/субтитры, ветки сообщений, композер-модель, slash-команды, screen record N/N-1; старт сабагентов/MCP-клиента/скиллов/фоновых задач/вложений.
- **29 дек (вт):** добить функции 1.0 (очередь/уведомления/поиск/pin/локализация/телефония-медиа по готовности); release keystore/подпись, workflow, F-Droid/RuStore, legal/security аудит; feature freeze, сборка RC1.
- **30 дек (ср):** полный QA: все тесты, legal/secrets, live Poco + доступные устройства/эмулятор 16 KB/BUSY; фиксы блокеров, RC2; release notes/README/STATUS/TODO.
- **31 дек (чт):** финальный merge `feat/1.0.0` → `master`, тег `v1.0.0`, push, GitHub Release с подписанным APK, F-Droid submission и RuStore upload; контрольная проверка ссылок/ассетов; буфер на непредвиденное.

**Правило:** P0 — блокеры релиза; если пункт не готов, он либо режется до минимально рабочей версии, либо честно переносится в 1.0.x, но релиз 1.0.0 должен выйти 31 декабря. Всё, что не влезло, фиксируем в `## После 1.0.0`.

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
- [x] Остаточные P2: OkHttp 4.12 — входящий кап 1 МиБ + read timeout 90 с, остаточная аллокация фрейма до проверки задокументирована; autofill hints закрыты `isPassword`/`inputType`/`hintText`/`viewId` (поле `autofillHints` остаётся для хостов); `input.key ENTER` переведён на IME-путь; approval при выключенных notifications — in-app dialog и TIMEOUT (осознанно, задокументировано).
- [x] Contract: полная per-method LACP schema + 45 examples + jsonschema/contract tests в CI; CLI camelCase; artifact strictness (id/offset/nextOffset/eof/sha/size).
- [x] ACK split-brain: pending-token сохраняется до ACK; если ACK потерян, следующий hello с этим токеном принимается и promotes в current. Rotation при потере ACK требует re-pair (documented residual).
- [x] Старый example token: device token отозван, устройство перепарено 2026-12-07; историческое значение не совпадает с текущим host token и недействительно. History rewrite не делали — нужно отдельное подтверждение; в истории остаётся мёртвое значение.
- [x] Live pairing lockout: после 5 неудачных auth устройство вернуло `retryAfterMs≈180000`, закрыло 4003; реальный host с валидным токеном получил TIMEOUT.
- [x] Live shell approval: `getprop` → approval → stdout 16/exit 0; повторный вызов снова требует approval (кнопки «На 5 минут» нет); `echo '$(id)'` вернул литерал, `getprop ...; id` не выполнил `id`; `rm`/`sh -c`/`cat`/`pm uninstall`/`dumpsys notification` → FORBIDDEN без prompt, `logcat` → INVALID_PARAMS; после теста approval-запросов нет, устройство снова заблокировано.
- [ ] MCP-адаптер поверх LACP — перенесено в 0.9.
- [ ] Облачный pairing-сервис и вход по аккаунту — перенесено в 0.9.
- [x] Проверить `BUSY` и `connector.cancel` на устройстве: пока ждёт подтверждения shell, `ui.snapshot` получил `BUSY`, `cancel` освободил устройство, исходный запрос вернул `CANCELLED`.
- [x] Проверить подтверждение shell/app launch на устройстве: диалог «Разрешить / На 5 минут / Запретить», grant на 5 минут пропускает второй shell без вопроса, запуск Settings подтверждён. После P1 shell требует подтверждение на каждый вызов; grant остаётся только для app.launch.
- [x] `BUSY` на одном `DeviceSession`: два параллельных `ui.snapshot` → один OK (`snapshotId=1`), второй `BUSY` (live 2026-12-14, `scripts/live_busy.py`). Второй реальный коннект/устройство (4009) — отдельно, нужен второй девайс.
- [x] Проверить `DEVICE_LOCKED` после блокировки экрана: `input.tap` и `input.key HOME` вернули `DEVICE_LOCKED`, оба запроса попали в аудит.
- [ ] Проверить локальную остановку из уведомления на всех прошивках (Poco проверено; Samsung OneUI 8/5/6, Redmi armv7 — остаются).
- [x] Проверить `wss://` с настоящим сертификатом (2026-12-14: cloudflared quick tunnel, read-only token; device connected over wss, ping + ui.snapshot OK, tap → CAPABILITY_DISABLED; tunnel/host killed, token revoked).
- [x] Identity v1: token-only + system TLS принят Tao; host 127.0.0.1 по умолчанию, TLS вне loopback, short-lived scoped token + hash at rest + rotation/revoke, one-time code + rate limit. mTLS/pinning — P2, не P1.
- Tao review 2026-12-14 (feat/0.8.3): P0 — нет, P1 — нет (identity v1 принят, WSS live подтверждён); остаются P2: BUSY вторым устройством, local stop на всех прошивках, release APK, ACK rotation re-pair.
- [x] `input.key ENTER` через IME: сначала настоящая Enter-кнопка IME (как в агенте), fallback — перевод строки в поле; live-проверка на устройстве за следующим прогоном.
- [x] Выпустить новые релизы: 0.3.0, 0.4.0, 0.5.0 (динамические модели и Shizuku), 0.5.1 (лицензии и коннектор), 0.5.2 (новая иконка).
- [x] Выпустить отдельный `release`-вариант APK с подписью: release-конфиг, `proguard-rules.pro` и `.github/workflows/release.yml` готовы; подпись включится после добавления keystore в GitHub Secrets.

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

## Jarvis-взаимодействие (влито в master, 0.8.1)

Цель: быстрый агент, сложные сценарии (Duolingo, Termux UI) и безопасные системные вызовы.

- [x] DSML/XML fallback parser: DeepSeek native tool-call больше не стоит лишнего round-trip.
- [x] `drag`, `long_press`, `paste_text`, `press_key ENTER` (IME/extra-keys fallback).
- [x] `system`: notifications/quick settings/power dialog/lock screen/split screen/settings panels/open_url/share/volume/mute/brightness.
- [x] Авто-OCR при <3 подписанных элементах; downscale vision-скриншота до 900 px и fail-fast после 2 ошибок `see`.
- [x] Сериализация run, async-сохранение, `INCOMPLETE`-статус, нормализация RUNNING→STOPPED.
- [x] Выбор модели в шапке и уровни reasoning (Off/Low/Medium/High) с провайдерскими полями и fallback.
- [x] Вложения в чат (скрепка, приватное хранение, миниатюры до/после отправки, просмотр по тапу) и `see_file` для картинок; live-проверка двух PNG → корректное описание.
- [x] Бабл скрывается в своём приложении, чтобы не перекрывать композер; агент двигает его инструментом `bubble`, verify видит координаты.
- [x] Нативные рассуждения модели: `reasoning_content`, Claude thinking, Gemini thought и think-теги в контенте; SSE-стрим и живое отображение, блок мыслей раскрыт по умолчанию.
- [x] Batch без лишнего обхода дерева на каждом шаге; `wait_stable` для анимаций.
- [x] Termux end-to-end: агент сам вводит команду в toolbar и жмёт ENTER (ACTION_IME_ENTER); live `echo hello`, `uname -a`, `echo TEST123`, `echo AGENT3` → вывод, verify yes. Без кода под Termux.
- [ ] Duolingo: агент открывает урок и смотрит на доску (`see` прикладывает скриншот к контексту), но `deepseek-flash` читает фигуры с ошибками (король как ладья, сдвиг на 1 файл/ранг) — нужна более сильная vision-модель или иной способ распознавания. Аудио — вне scope.
- [~] NotificationListener (`notifications_list/open/reply`): `NotificationTools` готов и покрыт тестами; подключить listener и инструменты.
- [ ] Профили приложений/экранов для ускорения (Duolingo, Termux, настройки).
- [ ] Аудио-упражнения Duolingo требуют микрофона — вне текущего scope.

## 0.8

### Агент

- [x] Дерево доступности: клики/ввод/скролл по `node`/`text`/`rid`; при устаревшем индексе ищется текст/id, при промахе — gesture по bounds.
- [x] Пакетные действия: несколько UI-шагов одним ответом, `wait`, `launch_app`, `drag`, `long_press`, остановка на первой ошибке, лимит 10 шагов.
- [x] `wait_for`/`wait_gone` и `scroll_to` — ожидание текста/id и свайпы до элемента.
- [x] `drag` и `long_press` для плиток/слайдеров/контекстных меню; авто-OCR, если в дереве меньше 3 подписанных элементов.
- [x] Сериализация run: новый запуск только после полного завершения старого; отменяемые delayed-старты; `INCOMPLETE` для неподтверждённых задач.
- [x] Память между сессиями: факты/предпочтения/пути, инструменты `memory_*`, экран «Память»; секреты отклоняются.
- [x] Сжатие контекста: бюджет, обрезка старых UI-дампов и длинных результатов; последние 6 сообщений не трогаются.
- [ ] Cross-chat summary старых сообщений (сейчас сжатие работает внутри run и истории 10×800).
- [ ] Duolingo live: проверить `drag`/`long_press`/auto-OCR на реальных упражнениях; аудио-упражнения требуют микрофона и пока не поддерживаются.
- [x] Retry LLM: повторы на 408/425/429/5xx/IOException, `Retry-After`, отменяемый HTTP-вызов.
- [x] Clipboard get/set, `request_permission` (files/accessibility/overlay/notifications), local web opt-in.
- [x] Файлы: `file_read` с offset, `file_grep`, `file_tail`, запись до 1M символов.

### Чат и UX

- [x] Очередь сообщений: можно писать и отправлять, пока агент работает; сообщения уходят после завершения текущего run.
- [x] Очередь: панель над композером с превью, счётчиком, «Сейчас», удалением и «Очистить»; очередь переживает перезапуск.
- [x] Отмена: стоп текущего run (очередь остаётся), удаление из очереди, «отменить и отправить это» (стоп + запуск выбранного).
- [x] Копирование: меню «Копировать» у каждого сообщения (агент и пользователь), полный Markdown-текст, toast.
- [x] Действия с сообщением: меню ⋮ — копировать и повторить последний ответ агента.
- [x] Действия с сообщением: изменить и отправить, удалить отдельное сообщение (сделано в 0.8.5).
- [x] Подтверждение «Очистить всё» в памяти и ленивый список 200 записей (сделано в 0.8.5).
- [x] Regenerate/retry: повтор последнего ответа через меню; ошибки LLM ретраятся автоматически.
- [x] Edit and resend: изменить сообщение пользователя, обрезать историю после него и запустить заново (сделано в 0.8.5; без сохранения веток).
- [x] Черновики: текст композера сохраняется per-chat и переживает переключение/перезапуск.
- [x] Кнопка «вниз» и бейдж непрочитанного, когда лента прокручена вверх.
- [x] Статусы сообщений: queued / running / done / error / stopped.
- [x] Время и модель под сообщением (сделано в 0.8.5).
- [x] AI-заголовок: генерируется после успешного run (256 токенов), fallback на первое сообщение.

## После 0.8

### 0.8.5 (релиз, `master`, 2026-12-19)

- [x] Checkpoint/resume: `run_checkpoint.json` (task, messages, evidence, счётчики) перед каждым шагом; баннер «Задача была прервана» → «Продолжить с места остановки»; live после `kill -9`.
- [x] `screen_diff`: процент изменённых ячеек и до 8 областей в пикселях по сетке 36×64; baseline первым вызовом; JVM-тесты; live 63% после quick settings.
- [x] Shell background/TTY: `shell background=true`, лог в `filesDir/shell_jobs`, `shell_logs`, `shell_kill` (дерево процессов через `/proc` + `Os.kill`), `shell_jobs`, `pty=true` на Debian через `script -qec`; live проверены.
- [x] Long-lived shell session: `shell_session_open/send/close` с сохранением cwd и окружения; `shell_parallel` 1–5 команд одновременно; live проверены.
- [x] DSML-парсер: битые границы параметров и JSON-массивы в `string="false"`.
- [x] UI чатов: время/модель под сообщением; share/export Markdown и JSON (чат и сообщение); поиск по чату (совпадения, переход, подсветка); мультивыбор копировать/удалить; edit-and-resend и удаление сообщения; память — подтверждение очистки и ленивый список 200.
- [x] Back-жест: стопка карт без прозрачности, фон внутри graphicsLayer, предыдущий экран виден при сдвиге.
- [x] Шифрование ключей: Android Keystore AES-256-GCM (`enc1:`), миграция старых плейнтекст-ключей LLM и веб-поиска.
- [x] Остановка run: `stopAgent` отменяет `agentJob`; `AgentCore` проверяет `ensureActive()` на каждой итерации и после LLM (фантомные действия после «Стоп» устранены).
- [x] События без опроса: `wait_event` и `events_recent` (окна/уведомления через AccessibilityEvent + Deferred); live `events_recent` после `launch_app`.
- [x] `input_text` fallback: при отказе `ACTION_SET_TEXT` — автоматическая вставка через буфер обмена (Unicode/спецсимволы).
- [x] Пустой ответ модели: повторы SSE даже после reasoning (muted callbacks), fallback без reasoning, до 2 продолжений run в AgentCore.
- [x] История для LLM: включает ERROR/STOPPED/INCOMPLETE-сообщения, полные tool/thinking-шаги и пометку «continue from where it stopped».
- [x] Контекст как в OpenCode: сохраняемый `ContextCheckpoint` (саммари + `recent-context` из хвоста до 15k токенов) в `ConversationStore`; история строится от последнего чекпойнта; структурированный шаблон саммари; баннер «Контекст сжат» в чате; сброс чекпойнта при правке покрытых сообщений.
- [x] Управление контекстом: возвращён продвинутый автокомпакт (порог ~85% от реального usage/окна, overflow-повторы, чекпойнт) + переключатель `autoCompact`; ручной компакт на простое и во время run; индикатор заполнения в шапке чата; экран «Управление контекстом» с составом окна (system/память/чекпойнт/цель/наблюдения/ответы/tool-результаты), токенами и разворотом записей; слэш-команды `/compact` и `/context`; live-проверка автокомпакта по порогу на NVIDIA poolside с окном 16384.
- [x] Харнесс `reply`/`done`: явные правила в system prompt, подсказка после verify fail, запрет действий с собственным UI LLDroid, уточнение batch-ошибки; live на DeepSeek «reply done» завершается одним `reply`.
- [x] Окна моделей из models.dev как в OpenCode: офлайн-снимок + обновление раз в сутки; только фолбэк — приоритет у окна, переданного провайдером (`/models`/overflow), затем models.dev, затем эвристика; исправлены NVIDIA-окна (Inkling 2 Small 1.05M, Ising 131k, Nano Omni 256k, Bolt 65k, Riva 8k).

### 0.8.4 (вошёл в релиз 0.8.5)

- [x] Дубликат ответа с reasoning: `appendThoughtPart`/`setReply`/`finishRun` больше не создают второй Text; live подтверждено.
- [x] Приветствие (`id=0`) не копируется: меню действий скрыто.
- [x] Predictive back/переходы без прозрачности: убраны `alpha`, добавлен непрозрачный фон; визуальная проверка на устройстве — pending.
- [x] Компакт по реальному окну модели: `/models` + семейные окна NVIDIA, порог 85%, фактический `usage.prompt_tokens`, аварийный компакт при переполнении окна; live DeepSeek подтверждён.
- [x] Из запроса агента: `ui_diff`, `wait_for_change`, `ui_dump`, `check_permission`, `if_exists`, размер экрана/DPI/`WxH`/`[disabled]`, `clear`/`ime_action`, `glob` и построчный `file_read`.
- [x] Лицензии: версия/дата убраны из шапки notices, добавлены недостающие runtime-артефакты, проверка в CI.

### Следующий патч (0.8.6 → вошёл в план 1.0.0; ветка `feat/1.0.0`)

- [x] Модельный автокомпакт: старая середина контекста сжимается саммари модели, system+goal и последние 8 сообщений остаются; жёсткая обрезка — только если модель недоступна.
- [x] Зрение: `see_region` (кроп + upscale), `see_grid` (сетка с реальными координатами), `ocr_region` (upscale + OCR), `hint`/`[pw]`/`[scroll]` в дереве UI.
- [x] Checkpoint/resume: сохранять состояние run (task, messages, evidence, счётчики) и предлагать «Продолжить» после смерти процесса (сделано в 0.8.5).
- [x] `screen_diff`: компактный дифф добавленных/удалённых элементов после действия (сделано в 0.8.5; плюс пиксельный дифф по скриншоту).
- [x] Shell background/TTY: `background`, лог в файл, `shell_logs`, `shell_kill`, `script -qec` для pty (сделано в 0.8.5).
- [x] Long-lived shell session: `shell_session_open/send/close` с сохранением cwd и окружения (сделано в 0.8.5).
- [x] Structured errors и dry-run (0.8.6): JSON `code/reason/hint/retryable` для ошибок инструментов, валидация параметров, JSON-результат batch, `dry_run` с preview и предупреждениями об опасных шагах без выполнения; live на Poco (DeepSeek) подтверждён dry-run `shell`.
- [x] Параллельный shell: независимые команды одним вызовом (`shell_parallel`, сделано в 0.8.5).
- [x] `input_text` для юникода/спецсимволов: `ACTION_SET_TEXT` + автоматический clipboard-fallback для WebView/кастомных полей (сделано в 0.8.5, без отдельной IME).
- [~] Screen record и сравнение кадров N/N-1: `ScreenRecorder`/`ScreenFrameRing` готовы и покрыты тестами; подключить tool-handler/UI.
- [x] События смены состояния приложения без опроса: `wait_event` и `events_recent` по окнам/уведомлениям (сделано в 0.8.5).
- [x] Файлы: `file_read` с `offset`, `file_grep`, `file_tail`; запись до 1M символов (сделано в 0.8).
- [x] Local web opt-in: private/local адреса по настройке, с предупреждением (сделано в 0.8).
- [x] `ask_user`: пауза run, диалог в приложении, варианты/свободный ввод/secret; live-проверка «любимый цвет» → ответ blue → run продолжился.
- [x] Share/export: чат в Markdown/JSON и отдельное сообщение через Android share sheet (сделано в 0.8.5).
- [ ] Ветки: edit-and-resend работает, но без сохранения/переключения веток.
- [x] Модель в композере: быстрый выбор модели для следующего сообщения (верхняя капсула + лист «Модель»).
- [x] Мультивыбор сообщений: копировать/удалить несколько подряд (сделано в 0.8.5).
- [x] Поиск по текущему чату с подсветкой и переходом между совпадениями (сделано в 0.8.5).

### 0.9 (входит в 1.0.0 — см. план выше)

- [ ] MCP-адаптер поверх LACP: выставить методы коннектора как MCP-инструменты для Claude Desktop/Cursor и других клиентов (MCP-сервер — в P0 выше).
- [ ] Облачный pairing-сервис и вход по аккаунту вместо локального хоста — отложено, нужно решение по 1.0/1.0.x.
- [x] Скиллы: локальные пакеты (Markdown + manifest), индекс в system prompt, `skill(name)`, `skill_file`, импорт из файла/URL; осталось сделать экран «Скиллы».
- [~] MCP-клиент: `McpRuntime`, Streamable HTTP, `tools/list` → инструменты агента, `mcp_call`, таймауты, allow-list работают; осталось сделать экран «MCP» и удобное редактирование конфига.
- [ ] Фоновые/отложенные задачи: WorkManager + foreground-уведомление, best-effort (модуль `TaskQueue` готов, не подключён).
- [~] Уведомления и буфер обмена: `NotificationTools`, `ClipboardHistory` готовы; подключить `NotificationListener` и `ACTION_COPY/PASTE`.
- [~] Очередь задач: `TaskQueue` готов как модуль (статусы/отмена/зависимости/retry/персист); подключить к UI/рантайму. Очередь сообщений в чате уже работает.
- [x] OCR: `ocr_region` с upscale и региональным OCR (сделано в 0.8.3).
- [x] Вложения: изображения/файлы, миниатюры, `see_file`, share; [ ] камера и голосовой ввод — подключить `VoiceInput`/`TelephonyMediaTools`.
- [x] Slash-команды: `/new`, `/stop`, `/model`, `/clear`, `/compact`, `/memory`, `/context`.
- [~] Поиск по всем чатам, pin/archive/folders: `ChatOrganization` готов; подключить к UI.
- [ ] Уведомление о завершении фонового run.

### 1.0.0 (дедлайн 31 декабря 2026; детальный план — в начале файла)

- [ ] Release keystore + GitHub-секреты + workflow подписанного release APK; 1.0.0 в F-Droid (metadata, fastlane, anti-features, reproducible build) и RuStore.
- [~] Сабагенты: `Subagents` готов (дочерние сессии, контекст/модель/инструменты, лимиты, отмена, результат); подключить tool/UI.
- [~] SMS, звонки, камера, микрофон: `TelephonyMediaTools` готов; подключить инструменты и permissions matrix.
- [ ] MCP-сервер поверх LACP-коннектора.
- [~] Видео/непрерывное наблюдение экрана: `ScreenRecorder`/`ScreenFrameRing` и `AdaptiveObserver` готовы; подключить.

### Проверки на устройствах

- [ ] Остановка из foreground-уведомления: Poco HyperOS 3, Samsung OneUI 8, Samsung OneUI 5/6, Redmi armv7 LineageOS 10.
      Шаги: установить 0.8.2, включить accessibility, запустить долгую задачу (например, «Open Settings и wait 60 секунд»),
      нажать «Стоп» в уведомлении; проверить, что run остановлен и бабл сброшен; повторить с заблокированным экраном и с выключенной оптимизацией батареи.
- [ ] Approval при выключенных уведомлениях: в foreground должен открыться in-app dialog, в background — понятный TIMEOUT; проверить на тех же устройствах.

### Не делаем автоматически

- Пароли, 2FA и платёжные данные: только `ask_user` + ручной ввод, без хранения секретов.
- Выдача runtime-разрешений за пользователя: Android не позволяет, только deep link в настройки.
- `exec`/symlink на `/sdcard`: ограничение FUSE, сборка только в `/workspace`.

## Лицензирование и авторство (после 1.0.0; записано 28.12.2026)

- [ ] Усилить юридическую определённость лицензии и явно зафиксировать авторство: полное ФИО (включая отчество), год/дата создания, контактные данные правообладателя — в `LICENSE`, `NOTICE`, `README`/`README.ru`, `docs/legal/` и метаданных приложения; убрать двусмысленные формулировки, по которым автора можно спутать с другим лицом.
- [ ] Проработать запрет использования наработок LLDroid компаниями-конкурентами (например, Anthropic, OpenAI и др. — конкретный перечень согласовать): оценить совместимость с текущей Apache-2.0 и F-Droid/RuStore, выбрать модель (source-available / dual license / дополнительные условия / CLA для контрибьюторов), проверить, что ограничения не конфликтуют с уже выпущенными версиями и зависимостями.
- [ ] Обновить `scripts/check_legal_assets.py` и релизные чек-листы под новую лицензию; отдельно проверить, не блокирует ли новая лицензия публикацию в F-Droid и RuStore. Для 1.0.0 не менять лицензию экстренно, чтобы не сорвать релиз 31.12.2026 — только зафиксировать задачу и подготовить проект текста.

