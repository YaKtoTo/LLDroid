# Список багов LLDroid

> **Итог 28.12.2026:** аудит завершён, все critical/high исправлены и перепроверены (включая BUG-CON-001 — HMAC challenge-response для pairing code и device token, BUG-INF-002 — сверка legal-ассетов и версий, BUG-INF-004 — пиннинг runtime-пакетов). Остаточные low/medium и сознательные компромиссы (например, `AnnotationModel` сохраняет центр circle на границе экрана по контрактному тесту) отслеживаются в `docs/TODO.md`. Финальный гейт: 716 JVM-тестов, 174 Python, 55 connector, `lintDebug` 0 ошибок, `assembleDebug`/`assembleRelease`, legal/secrets/debian OK.

> Аудит 2026-12-28: проход сабагентами по всему коду (Python core, Android app, connector SDK, скрипты/CI).
> Формат: severity · файл:строка · суть · триггер · фикс.
> Статус «проверено» = строка сверена с кодом вручную; остальные — находки сабагентов, ждущие верификации на втором круге.

## Сводка

- **Всего находок круга 1: 200** (11 разделов): Python environment/guard/executor — 18; Python LLM/planner/config — 13; MCP-клиент — 16; Android-ядро — 22; LLM/провайдеры — 23; UI v4 — 14; Debian/PRoot/shell — 22; accessibility/ввод/голос — 11; connector host+device — 13; tools/MCP-сервер/Doctor — 20; AgentCore/очередь/контекст/сабагенты — 17; инфра/CI/legal — 11. (200 ID-записей, дублей нет: McpRuntime-пункты сведены в BUG-AND-004/005.)
- **Круг 2 (верификация critical+high):** опровергнутых нет; 9 находок сужены до PARTIAL (BUG-PY-003, BUG-PY-020, BUG-CON-001, BUG-INF-002, BUG-LLM-003, BUG-A11Y-003, BUG-TOOL-001, BUG-TOOL-003; плюс уточнения по BUG-PY-004, BUG-CON-003, BUG-DEB-001/002). Критические факты:
  - BUG-PY-001: `run_shell` в PCADB выполняет команды на ПК оператора.
  - BUG-PY-002: Guard пропускает `ls; <evil>` / `find -delete` в strict.
  - BUG-CORE-001: при лимите «безлимит» невалидные ответы модели дают бесконечный цикл платных запросов.
  - BUG-CORE-002: секрет из `ask_user(secret=true)` пишется в `run_checkpoint.json` открытым текстом.
  - BUG-UI-001: краш `NoClassDefFoundError` на Android 10–12 (API 29–32) при открытии чата (`RuntimeShader`).
  - BUG-DEB-002: обход deny-list привилегированного моста через `sh -c`/`${IFS}`.
  - BUG-CON-001: нет криптографической аутентификации хоста; `input.key` сломан на устройстве (BUG-CON-002).
- **Круг 3:** в работе — кросс-контрактный проход (2 сабагента), свежий поиск в непокрытых файлах/тестах, верификация medium/low батча.

---

## Python core: environment / guard / executor / tools

### Critical

#### BUG-PY-001 · PCADB `run_shell` выполняется на хост-ПК, а не на устройстве · проверено
- **Где:** `src/env_pcadb.py:36-44`
- **Суть:** `subprocess.run(command, shell=True)` без `adb`/`self._adb`. В режиме `pcadb` действие LLM «shell on the device» (`src/tools.py:131-132`) исполняет команду на ПК оператора с его правами.
- **Фикс:** выполнять через `adb shell`, либо переименовать в host-shell и жёстко ограничить.

#### BUG-PY-002 · Guard: read-only префикс пропускает цепочки команд · проверено
- **Где:** `src/guard.py:61-69,176-183` + `82-83`
- **Суть:** `re.match(pattern, command.strip())` → YELLOW, а YELLOW всегда `allowed=True`. Метасимволы `; | & > $()` не проверяются.
- **Триггер:** `find /sdcard -delete` и `ls /; evilcmd` → `allowed=True, YELLOW` даже в `strict`.
- **Фикс:** классифицировать каждую часть цепочки отдельно, отклонять metachars в read-only командах.

#### BUG-PY-003 · Guard: custom rules проверяются раньше forbidden и могут их перекрыть; битый regex роняет check · проверено
- **Где:** `src/guard.py:164-170,121-122,124-139`
- **Суть:** custom-правила идут раньше forbidden; `add_custom_rule` не компилирует/не валидирует pattern.
- **Триггер:** custom `.* -> GREEN` разрешает `rm -rf /`; pattern `[` → необработанный `re.PatternError` в `check()`.
- **Фикс:** forbidden проверять первыми, custom — только повышать уровень; валидировать regex при загрузке.

### High

#### BUG-PY-004 · Несанитизированные координаты/пакеты идут в shell-интерполяцию
- **Где:** `src/executor.py:46-48,89,111-114,128-131,177-184`; `src/env_pcadb.py:81`
- **Суть:** `params: dict[str, object]`, далее f-strings вида `f"input tap {x} {y}"`, `f"am start -n {package}/{activity}"`, `test -f {path}`. Аннотации `x: int` в runtime не проверяются.
- **Триггер:** строка от LLM `"1; reboot"` как `x` → инжекция в device shell (в Termux — ещё и в host `shell=True`).
- **Фикс:** строгие per-action модели (int с диапазоном, regex для package/activity).

#### BUG-PY-005 · Async-executor блокирует event loop синхронными subprocess
- **Где:** `src/executor.py:66-76,89,111,128,144,162,178,219`
- **Суть:** `async def tap/swipe/...` вызывают блокирующие `exec_adb`/`run_shell` без `to_thread`.
- **Триггер:** команда на 10–30 c останавливает loop: watchdog не работает, отмена невозможна.
- **Фикс:** `await asyncio.to_thread(...)` во всех хендлерах.

### Medium

#### BUG-PY-006 · `with_watchdog` сам пингует watchdog и никогда не таймаутит
- **Где:** `src/watchdog.py:48-59` · Параметр `timeout_exception` не используется; зависшая задача бесконечно держит watchdog живым. **Фикс:** `asyncio.wait_for(..., timeout)`, не пинговать от имени задачи.

#### BUG-PY-007 · ToolsRegistry: любая атрибутика как handler, исключения не ловятся
- **Где:** `src/tools.py:180-191` · `getattr(self._executor, method_name)` без allowlist и try. `execute_tool("_env", {})` → `TypeError` в обход catch в `Executor.execute:75-83`. **Фикс:** allowlist по `TOOLS_SCHEMA`, маршрутизация через `Executor.execute`.

#### BUG-PY-008 · Termux: `_ensure_adb_connected` никогда не подключается
- **Где:** `src/env_termux.py:163-173` · `"device" not in result.stdout` — заголовок `List of devices attached` уже содержит подстроку. Ветка `adb connect localhost:5555` недостижима. **Фикс:** парсить строки по `\tdevice`, как в `env_pcadb.py:126-129`.

#### BUG-PY-009 · Termux UI dump: результат игнорируется, возвращается устаревший файл
- **Где:** `src/env_termux.py:109-138` · Первая команда не проверяется, файл перед dump не удаляется; строка 135 ищет несуществующий `"UI hierchary dumped to:"` (правильно *hierarchy*). Dump упал → `cat` отдаёт предыдущий XML, агент действует по старому экрану. **Фикс:** `rm -f` перед dump, проверка returncode.

#### BUG-PY-010 · PCADB `write_file` молча игнорирует ошибку push
- **Где:** `src/env_pcadb.py:64-78` (+ `read_file:55-62`) · push без проверки returncode/stderr; `read_file` на любую ошибку возвращает `""` — пустой файл неотличим от ошибки. **Фикс:** проверять returncode, бросать `RuntimeError`.

#### BUG-PY-011 · PCADB: проверка соединения не перепроверяется и игнорирует serial
- **Где:** `src/env_pcadb.py:18-23,117-142` · Учитывается любое устройство с `\tdevice`; после `adb connect` повторной проверки нет. Задан `device="emulator-5554"` (offline), подключён другой телефон → команды уходят не туда. **Фикс:** фильтровать по serial, верифицировать после connect.

#### BUG-PY-012 · UI parser: отрицательные bounds превращаются в `(0,0)[0,0]`
- **Где:** `src/ui_parser.py:165-169,139-140` · Regex `\[(\d+),(\d+)\]...` не матчит минус, fallback `(0,0,0,0)`. Элемент `[-50,10][200,100]` → `center=(0,0)`, LLM тапает в левый верхний угол. **Фикс:** `-?\d+` в regex.

#### BUG-PY-013 · Checkpoint: неатомарная запись, коллизии по секунде, path traversal в task_id
- **Где:** `src/checkpoint.py:24-26,42,46-47` · `tid = str(int(time.time()))`; `write_text` прямо в финальный файл; `f"checkpoint_{task_id}.json"` без санитизации (`task_id="../../x"` выходит за каталог). **Фикс:** uuid, запись во временный файл + `os.replace`, allowlist для task_id.

#### BUG-PY-014 · `launch_app` рапортует успех при упавшем запуске
- **Где:** `src/executor.py:170-184` · Успех = отсутствие исключения, но `am start`/`monkey` для несуществующих package/activity печатают ошибку с кодом 0. Агент тапает по чужому экрану. **Фикс:** проверять stdout на `Error` / `No activities found`.

### Low

#### BUG-PY-015 · Audit: частичная запись при ошибке дублируется, буфер растёт без лимита
- **Где:** `src/audit.py:54-69` · При `OSError` во `flush()` записи не очищаются (дубли при retry); постоянный отказ → неограниченный рост памяти.

#### BUG-PY-016 · Скриншоты: ошибки маскируются, битые PNG уходят в vision
- **Где:** `src/env_pcadb.py:96-97`; `src/env_termux.py:85,99` · `proc.stderr.decode()` без `errors=` → `UnicodeDecodeError` вместо `RuntimeError`; обрезанный PNG → краш `Image.open` в `vision.py:39`.

#### BUG-PY-017 · Checkpoint cleanup при `max_keep=0` ничего не удаляет
- **Где:** `src/checkpoint.py:66-70` · `files[:-max_keep]` при `max_keep=0` даёт `files[:0] == []`.

#### BUG-PY-018 · StructuredLogger молча теряет метрики
- **Где:** `src/metrics.py:99-105` · `except OSError: pass` при записи `structured.log` — вся структурированная логика теряется без предупреждения.

---

## Android: MCP client (`mcp/client/*`, `McpHttpServer`)

### High

#### BUG-MCP-001 · Повторные попытки дублируют неидемпотентные `tools/call`
- **Где:** `mcp/client/McpHttpTransport.kt:65-68,152-159,170-175,236-240`
- **Суть:** пустое тело, обрыв SSE без ответа и HTTP 5xx помечены `retryable=true` → клиент повторяет вызов до `maxRetries` (по умолчанию 2, итого до 3 выполнений).
- **Триггер:** сервер выполнил `tap`/`shell`, ответ потерян → действие выполняется повторно.
- **Фикс:** не ретраить `tools/call` (только идемпотентные `initialize`/`tools/list`).

#### BUG-MCP-002 · Кастомные auth-заголовки утекают при редиректе на другой хост
- **Где:** `mcp/client/McpHttpTransport.kt:259-271,333-338`
- **Суть:** все `config.headers` добавляются безусловно, `defaultHttpClient()` не отключает `followRedirects`. OkHttp на чужом хосте снимает только `Authorization`, но `X-Api-Key`/`Cookie`/`X-LLDroid-Token` уходят; при https→http downgrade на том же хосте уходит и Bearer.
- **Фикс:** `followRedirects(false)` для MCP-транспорта или интерцептор, снимающий чувствительные заголовки.

#### BUG-MCP-003 · Поддерживаемые версии протокола объявлены, но никогда не проверяются
- **Где:** `mcp/client/McpClient.kt:68,76-83`, `mcp/client/McpProtocol.kt:13-17`
- **Суть:** `SUPPORTED_VERSIONS` нигде не используется; `protocolVersion` от сервера без проверки сохраняется и шлётся дальше в `MCP-Protocol-Version`.
- **Триггер:** сервер возвращает `protocolVersion: "1999-01-01"` → клиент слепо продолжает работу.
- **Фикс:** отклонять версию вне `SUPPORTED_VERSIONS` после `initialize`.

#### BUG-MCP-004 · Серверные JSON-RPC запросы и уведомления в SSE молча теряются
- **Где:** `mcp/client/McpHttpTransport.kt:215-226`; вызовы без `onNotification` в `mcp/client/McpClient.kt:60-66,79-85,174-180`
- **Суть:** распознаются только ответы с совпадающим id и сообщения с `id == null`; `method` с ненулевым id игнорируется, `onNotification` никогда не передаётся.
- **Триггер:** сервер шлёт `ping`/`sampling/createMessage` → клиент не отвечает никогда, сервер висит до `callTimeout`.
- **Фикс:** отвечать на серверные запросы (pong / `METHOD_NOT_FOUND`), пробрасывать `onNotification`.

### Medium

#### BUG-MCP-005 · Незавершённая инициализация оставляет полуживую сессию
- **Где:** `mcp/client/McpClient.kt:76-86` · `sessionId`/`negotiatedVersion` присваиваются до `notifications/initialized`; при его падении повторный `initialize()` шлёт запрос с уже существующим `Mcp-Session-Id` → сервер отклоняет как дублирующий. **Фикс:** присваивать после успешной нотификации или очищать в catch.

#### BUG-MCP-006 · `close()` гоняется с `initialize()` и текущим запросом
- **Где:** `mcp/client/McpClient.kt:43-88,160-169,171-178` · `close()` не берёт `initMutex(net)`; идущий `initialize()` «воскрешает» закрытый клиент (`closed=true`, но `isInitialized==true`), сессия на сервере не удаляется DELETE. **Фикс:** тот же мьютекс + перепроверка `closed`.

#### BUG-MCP-007 · Ленивая инициализация в `callTool` не загружает инструменты
- **Где:** `mcp/client/McpManager.kt:172-183,192-200` · При `!isInitialized` вызывается только `initialize()`, статус `READY`, но `tools` не заполняется. `agentTools()`/`promptSection()` навсегда пусты до reconnect. **Фикс:** в ленивой ветке делать как `connect()`.

#### BUG-MCP-008 · `disconnect()`/`closeAll()` не синхронизированы с `connect()`
- **Где:** `mcp/client/McpManager.kt:69-95,99-115,117-126` · `connect()` держит `connectMutex`, disconnect — нет; конкурентный `callTool` после снапшота в `closeAll()` не закрывается вообще. **Фикс:** disconnect/closeAll под тем же мьютексом + generation-счётчик.

#### BUG-MCP-009 · Серверный `error.data` (строковый код, hint, retryable) отбрасывается
- **Где:** `mcp/client/McpProtocol.kt:223-227` vs сервер `mcp/McpProtocol.kt:151-157` · Клиент читает только числовой `code`/`message`, всегда `retryable=false`; собственный сервер кладёт `{code, reason, hint, retryable}` → клиент превращает `TIMEOUT retryable=true` в `RPC_ERROR` без hint и с запретом повтора. **Фикс:** разбирать `error.data`.

#### BUG-MCP-010 · Тело HTTP-ошибки сервера попадает в исключение, UI и контекст LLM
- **Где:** `mcp/client/McpHttpTransport.kt:152-157` (при обещании на `:42` «секреты никогда не попадают в тексты исключений») · `peekBody` snippet уходит в structured error агента и статус UI. **Фикс:** не включать тело в сообщение.

#### BUG-MCP-011 · Тела ответов и SSE-строки читаются без лимита размера
- **Где:** `mcp/client/McpHttpTransport.kt:166,193-233`; `mcp/client/McpSseParser.kt:40-59` · `body.string()` целиком, SSE-строка без上限 → вредоносный сервер шлёт 200 МБ / бесконечную строку → OOM до `callTimeout`. **Фикс:** лимитирующий reader с cap.

#### BUG-MCP-012 · HTTP-сервер: неограниченные worker-потоки, `stop()` не останавливает обработку
- **Где:** `mcp/McpHttpServer.kt:192-204,206-258,171-188` · `Thread` на каждое соединение без реестра; `stop()` джойнит только accept-поток, после рестарта на том же порту старые воркеры продолжают выполнять команды. **Фикс:** ограниченный executor + трекинг сокетов.

### Low

#### BUG-MCP-013 · SSE-парсер не обрабатывает BOM в начале потока
- **Где:** `mcp/client/McpSseParser.kt:26,88-115` · Флаг `started` объявлен, но не читается; первая строка `\uFEFFdata: ...` не матчится ни в один branch → первое событие теряется.

#### BUG-MCP-014 · `feedLine()` молча выбрасывает недописанную строку от `feed()`
- **Где:** `mcp/client/McpSseParser.kt:62-69` · `lineBuffer.setLength(0)` без обработки; смешанное использование API искажает событие.

#### BUG-MCP-015 · Неэкранированные имя сервера/инструмента в JSON-примере промпта
- **Где:** `mcp/client/McpToolMapper.kt:19-23` · Прямая интерполяция в `"{\"server\":\"$server\",...}"` — кавычка/перевод строки от недоверенного сервера ломает пример и является вектором prompt injection. **Фикс:** собирать через `JSONObject`.

#### BUG-MCP-016 · Серверный HTTP отклоняет `Transfer-Encoding: chunked`
- **Где:** `mcp/McpHttpServer.kt:280-283` · Стандартный клиент/прокси с chunked POST `/mcp` получает 400.

---

## Python core: LLM-клиенты / planner / config

### High

#### BUG-PY-019 · Planner обнуляет скриншот перед решением — vision никогда не используется
- **Где:** `src/planner.py:90` (скриншот пишется `:142-143`, `use_vision` вычисляется `:240`)
- **Суть:** `ctx.update_screen(screen)` → `ctx.current_screenshot = None` → `_decide(ctx)`. `use_vision` всегда False, модель никогда не получает изображение, хотя промпт (`src/context.py:51`) обещает обратное.
- **Фикс:** не очищать `current_screenshot` в начале шага; очищать после использования в `_decide`.

#### BUG-PY-020 · Ни одному LLM-клиенту не передаётся timeout
- **Где:** `src/llm_openai.py:18`, `src/llm_claude.py:18`, `src/llm_deepseek.py:19`, `src/llm_nvidia.py:19`, `src/llm_gemini.py:18`
- **Суть:** `AsyncOpenAI(api_key=api_key)` без `timeout` ни в одном клиенте. Зависшее соединение висит минутами (SDK-дефолт ~600 с × ретраи в клиенте × ретраи в planner = до 9 попыток на шаг), watchdog прерывать нечем.
- **Фикс:** явный `timeout=` (httpx.Timeout) в конструкторы + `asyncio.wait_for` в planner.

### Medium

#### BUG-PY-021 · `with_retry` ретраит все исключения, включая нефатальные 4xx; вложенные ретраи умножают вызовы до 9
- **Где:** `src/llm_client.py:61` + `src/planner.py:238` · `except Exception` без классификации, `_decide` независимо крутит 3 попытки. Неверное имя модели / 401 → до 9 одинаковых вызовов, жжёт квоту и маскирует первопричину. **Фикс:** ретраить только 429/5xx/сеть/таймауты; убрать дублирование ретраев.

#### BUG-PY-022 · `parse_json_safe` возвращает не-dict при валидном JSON-массиве/числе
- **Где:** `src/llm_client.py:43-46` · Проверено исполнением: `parse_json_safe('[1,2]')` → `[1, 2]`, `'123'` → `123`. Далее `Action(**response.json)` (`src/planner.py:254`) → TypeError ×3 повтора. **Фикс:** проверка `isinstance(result, dict)`.

#### BUG-PY-023 · `STEP_TIMEOUT_SECONDS` из конфига нигде не используется
- **Где:** `src/planner.py:273-274`, `src/config.py:20,45` · Конфиг задаётся, но grep: встречается только в config.py. Пользовательская настройка игнорируется, всегда дефолтные 10 с executor'а. **Фикс:** пробросить в `executor.execute`.

#### BUG-PY-024 · `_observe` глотает все ошибки окружения и подменяет их пустым экраном
- **Где:** `src/planner.py:228-235` · Любой сбой дампа/парсинга → `Screen()`. LLM получает пустой экран вместо сигнала ошибки, может заявить ложный `done`; шаг не засчитывается в `consecutive_errors`. **Фикс:** считать ошибкой observe шагом с ошибкой.

#### BUG-PY-025 · `_decide` ретраит один и тот же промпт без коррекции при невалидном ответе
- **Где:** `src/planner.py:238-267` · 3 попытки на неизменённом `ctx`; при не-JSON только warning. Детерминированно падающая модель даст тот же результат ×3; при vision каждая попытка повторно аннотирует уже аннотированный скриншот. **Фикс:** добавлять текст ошибки в повторный промпт; аннотировать копию.

#### BUG-PY-026 · Конвертеры Claude/Gemini не поддерживают vision-формат контекста
- **Где:** `src/llm_claude.py:70`, `src/llm_gemini.py:66` (формат — `src/context.py:118-124`) · Claude пробрасывает OpenAI-блоки `image_url` как есть → 400; Gemini делает `str(content)` — картинка превращается в repr с полным base64 как текст. Проявится сразу после фикса BUG-PY-019. **Фикс:** провайдер-специфичная конверсия или явный отказ vision.

#### BUG-PY-027 · `Config.from_env` падает с traceback на пустом/нечисловом `MAX_STEPS_PER_TASK`
- **Где:** `src/config.py:44-45` · `int(os.getenv("MAX_STEPS_PER_TASK", "30"))` — пустая строка или `30s` в `.env` → `ValueError` при старте в `main.py:123` до `setup_logging`. **Фикс:** helper-парсер с strip/фолбэком/внятной ошибкой.

### Low

#### BUG-PY-028 · В промпте жёстко зашит лимит шагов `+5` вместо конфига
- **Где:** `src/context.py:96` · `f"Step {n}/{n+5}"` при дефолтном лимите 30 (`src/config.py:19`) — модель с первого шага видит «Step 1/6» и спешит.

#### BUG-PY-029 · Строковые настройки не нормализуются
- **Где:** `src/config.py:40,46`, `src/llm_client.py:80-104`, `src/main.py:110-119` · `LLM_MODEL=DeepSeek` / пусто / `ENVIRONMENT=PCADB` → «Unknown …» traceback'ом в рантайме; `SAFETY_MODE=PERMISSIVE` молча трактуется как строгий режим. **Фикс:** `.strip().lower()` + `choices=` в argparse.

#### BUG-PY-030 · `fail` проигрывает проверке consecutive-errors; ранние возвраты не учитываются в метриках
- **Где:** `src/planner.py:163-175` (done/fail — `:177-202`) · После двух провальных шагов корректный `fail` превращается в `error` «Too many consecutive errors»; `metrics.record_task(False, ...)` пропущен на путях `:96-104,120-125,208-213` — метрики недосчитывают провалы.

#### BUG-PY-031 · LLM-клиенты нигде не закрываются
- **Где:** `src/llm_client.py:36-40`, `src/main.py:39-40,65-66` · У `LLMClient` нет close/aclose; httpx-пулы остаются открыты до смерти процесса (ResourceWarning при встраивании в долгоживущий процесс/тестах).

---

## Android: ядро (ActionExecutor / AgentSession / observer / чат)

### High

#### BUG-AND-001 · Обход deny-list shell: `rm -rf /storage/...` не блокируется
- **Где:** `ActionExecutor.kt:692` (+ `isBlocked` `:708-712`)
- **Суть:** regex `\brm\s+(?:-[^\s]*\s+)*/(?:\s|$|;)` требует после `/` пробел/конец/`;` — блокируется только «голая» `/`. `rm -rf /storage/emulated/0/DCIM` и `chmod 777 /data/local/tmp/x` не матчатся и выполняются; доп. обход `rm${IFS}-rf${IFS}/`.
- **Фикс:** блокировать rm с любым абсолютным путём; в идеале — allowlist для привилегированного бэкенда вместо blacklist по тексту.

#### BUG-AND-002 · Ручное сжатие контекста применяет чекпойнт чужого чата
- **Где:** `AgentSession.kt:277-287`
- **Суть:** `compactContextNow()` → await → `checkpoint = result.checkpoint; saveNow()` без проверки `currentId`. Пользователь открывает другой чат во время сетевого запроса (`openChat/newChat` блокируются только при `isRunning`, флаг `compacting` не останавливает) → саммари старого чата пишется в новый чат. Утечка содержимого между чатами.
- **Фикс:** захватить `conversationId` до await, применять только при совпадении (как в `maybeGenerateTitle`, `:791-805`).

### Medium

#### BUG-AND-003 · Одна бесконечная строка вывода не ограничена `maxChars` → OOM
- **Где:** `ActionExecutor.kt:864-874` (+ drain в `shellPlain:1182-1196`) · Лимит проверяется после полного чтения строки; `head -c 200000000 /dev/zero` материализуется целиком в памяти несмотря на `maxChars=4000`.

#### BUG-AND-004 · MCP: `connectedOnce` выставляется до подключения
- **Где:** `McpRuntime.kt:39-41` · Транзиентный сбой при первом вызове → флаг уже true, повторных попыток нет до смены конфига; два параллельных вызова запускают `connectAll()` дважды. **Фикс:** флаг только после успеха + CAS/мьютекс.

#### BUG-AND-005 · MCP: `reload()` бросает старый `McpManager`, не закрывая соединения
- **Где:** `McpRuntime.kt:21-24` · Старый менеджер с живыми клиентами теряется — утечка сокетов/процессов, «призрачные» серверы со старым конфигом. **Фикс:** `closeAll()` перед заменой.

#### BUG-AND-006 · AdaptiveObserver: после исчерпания бюджета машина мёртва навсегда
- **Где:** `AdaptiveObserver.kt:558-561` (и `start` `:499`) · При BUDGET расписание обнуляется, но state остаётся `SCHEDULED`, а `start()` для `SCHEDULED` — no-op. Наблюдатель не возобновит работу без ручного stop+start.

#### BUG-AND-007 · AdaptiveObserver/ScreenChangeSampler: полное отсутствие синхронизации
- **Где:** `AdaptiveObserver.kt:474-493,662`; сэмплер `:250` · Поля — обычные `var`, `snapshot()` мутирует на «чтении». Параллельные `add/removeAll` → `ConcurrentModificationException`, гонки на baseline. **Фикс:** один lock на всю машину состояний.

#### BUG-AND-008 · `appendAgent` и не-дельта thinking молча теряют новые шаги после порога
- **Где:** `AgentSession.kt:467,515` · `.take(4000)`/`.take(3000)` сохраняют начало строки; после превышения порога все новые шаги срезаются — агент «замолкает», хотя работает. Соседние дельты используют `takeLast` — поведение противоречиво.

#### BUG-AND-009 · LlmReasoning: несовпадающие теги think вырезают текст из обоих полей
- **Где:** `LlmReasoning.kt:33-42` · При `<think>анализ</thinking>` body не попадает ни в reasoning, ни в контент, но диапазон исключается из контента. Обратно: незакрытый `<think>` в код-блоке уводит весь остаток ответа в reasoning.

#### BUG-AND-010 · MarkdownParser: рекурсия по глубине AST → StackOverflow
- **Где:** `MarkdownParser.kt:84,169-183,192-204` · Глубокая вложенность (`>>>>>…` на тысячи уровней) → рекурсивный спуск роняет `StackOverflowError` (Error не ловится обычными catch) при рендере стримящегося ответа. **Фикс:** лимит глубины с плоским fallback.

#### BUG-AND-011 · ClipboardHistory: при всех закреплённых записях новая запись вытесняет сама себя
- **Где:** `ClipboardHistory.kt:87-89,152-160` · Все 50 pinned + новая 51-я unpinned на индексе 0 → `trimToLimit` удаляет именно её; `add()` при этом отчитывается как «сохранено». **Фикс:** не удалять только что добавленную.

### Low

#### BUG-AND-012 · ChatExport: Markdown теряет все Tool-вызовы (и thinking при наличии текста)
- **Где:** `ChatExport.kt:25-37` · Экспорт чата, где агент только дёргал инструменты, даёт пустые секции без единого действия.

#### BUG-AND-013 · ChatExport: Markdown-инъекция заголовков через сырой текст
- **Где:** `ChatExport.kt:10-11,19,21` · `\n## Пользователь\nподделано` в тексте разваливает структуру документа (JSON-экспорт экранируется корректно).

#### BUG-AND-014 · AnnotationModel: круг не клампится к экрану вопреки контракту
- **Где:** `AnnotationModel.kt:319-324` (контракт `:14-17`) · Центр прижат, rect не обрезан (в отличие от highlight `:361`) — круг у края даёт отрицательные координаты.

#### BUG-AND-015 · `FrameSample.cells` — публичный мутабельный массив, портит baseline
- **Где:** `AdaptiveObserver.kt:29` · Геттер отдаёт сам массив; случайная запись в `cells[i]` молча меняет baseline сэмплера, все последующие diff врут, equals «плывёт».

#### BUG-AND-016 · ActionExecutor: гонка в `captureScreenshotBitmap` течёт битмапом
- **Где:** `ActionExecutor.kt:1233-1243` · Колбэк проходит проверку `timedOut` ровно перед `set(true)` → битмап присваивается, но вызывающий уже вернул null и не рециклит. Утечка на каждый такой скриншот.

#### BUG-AND-017 · ActionExecutor: неверные флаги усечения при таймауте shell
- **Где:** `ActionExecutor.kt:894-900,1210` · В `shell()` таймаут всегда `stdoutTruncated=false`; в `shellPlain` наоборот stderr всегда усечён. Ложные сигналы ровно в случае таймаута.

#### BUG-AND-018 · LlmReasoning: Claude/Gemini склеивают соседние блоки без разделителя
- **Где:** `LlmReasoning.kt:130,164` · «Hello»+«World» → «HelloWorld» в истории и UI.

#### BUG-AND-019 · AgentManager.retry: вложения исходного сообщения теряются
- **Где:** `AgentManager.kt:93-96` · Retry шлёт только `plainText()` — скриншот/файл вложения пропадают без предупреждения.

#### BUG-AND-020 · ActionExecutor.pressEnter: утечка предков в `findClickableByLabel`
- **Где:** `ActionExecutor.kt:344-350` · На пути успеха промежуточные узлы не рециклятся (N-1 на дерево) — при частых вызовах binder-пул нод истощается.

#### BUG-AND-021 · ClipboardHistory: `take(maxEntryLength)` может разрезать суррогатную пару
- **Где:** `ClipboardHistory.kt:61` · Рез по Char; 20000-й Char = старший суррогат эмодзи → одинокий high-surrogate в истории/JSON.

#### BUG-AND-022 · AgentSession.deleteMessages возвращает число запрошенных, а не удалённых
- **Где:** `AgentSession.kt:731-741` · `return if (removed) targets.size else 0` — мультивыбор {существующее, уже удалённое} обещает «2 удалено» при фактическом 1.

---

## Android: LLM-API / провайдеры / секреты

### High

#### BUG-LLM-001 · Gemini: синтетические реплики вставляются в чужом формате
- **Где:** `LlmApi.kt:967,1049-1061` · `ensureUserEdges(contents)` кладёт `{"role":"user","content":"Continue."}`, но Gemini-contents строятся с `parts` (`:951-956`). История, начинающаяся/заканчивающаяся сообщением модели (после компакции) → 400 от API. **Фикс:** формат вызывающего провайдера (`parts:[{text}]` для Gemini).

#### BUG-LLM-002 · Не-JSON тело при HTTP 200 роняет парсинг мимо retry-цикла
- **Где:** `LlmApi.kt:422-431,461-473` · Парсинг вне try; captive-portal HTML / обрезанный JSON / SSE с `Content-Type: application/json` → `JSONException` сразу, без ретраев, сырая ошибка org.json в UI.

#### BUG-LLM-003 · SSE: обрыв потока без `[DONE]` принимается как успешный полный ответ
- **Где:** `LlmApi.kt:560-610` · `readUtf8Line() ?: break` → безусловно `StreamOutcome.Done`. Агент может исполнить неполное/обрезанное действие вместо повтора.

### Medium

#### BUG-LLM-004 · Ключ Gemini передаётся в query-параметре URL (`?key=`)
- **Где:** `LlmApi.kt:330-332` · Любая утечка URL раскрывает ключ; остальные Gemini-вызовы уже используют заголовок `x-goog-api-key` (`:787,1038`). **Фикс:** заголовок и для `modelsGemini`.

#### BUG-LLM-005 · Кастомный провайдер по `http://` молча шлёт Bearer-ключ открытым текстом
- **Где:** `LlmApi.kt:359-361,844-848`, `ProviderDialog.kt:93-100,215` · http разрешён для любого хоста без предупреждения. **Фикс:** http только loopback/private или явный warning.

#### BUG-LLM-006 · ProviderDialog позволяет сохранить сломанного провайдера и делает его активным
- **Где:** `ProviderDialog.kt:213-238` · Валидируется только непустота; baseUrl без схемы / пустая модель → сохраняется активным, дальше IllegalArgumentException/400, рабочий провайдер уже заменён. **Фикс:** валидация схемы/хоста/модели до сохранения.

#### BUG-LLM-007 · Редактирование провайдера сохраняет старый список моделей для нового baseUrl и помечает свежим
- **Где:** `ProviderDialog.kt:58,218-232`; `SettingsManager.kt:471-482` · Смена только URL → модели старого эндпоинта пересохраняются с новым `models_fetched`, пикер 6 часов показывает чужие модели.

#### BUG-LLM-008 · Смена модели на не-reasoning permanently сбрасывает глобальный уровень рассуждения в OFF
- **Где:** `SettingsManager.kt:182-193` · Нормализация персистится в общую настройку (`reasoningLevel = normalized`); возврат к reasoning-модели HIGH не восстанавливает.

#### BUG-LLM-009 · SecretCipher.key() без синхронизации: гонка при первом шифровании
- **Где:** `SecretCipher.kt:85-106,74-83` · Проверка и `generateKey()` не атомарны; параллельный первый запуск → второй `generateKey` по тому же alias сиротит записанные значения или бросает → `storeSecret` молча пишет plaintext.

#### BUG-LLM-010 · ModelsDevCatalog: проверка `refreshing` неатомарна, параллельные обновления в один tmp
- **Где:** `ModelsDevCatalog.kt:256-324` · `if (refreshing) return; refreshing = true` без synchronized; оба потока пишут один `CACHE_FILE.tmp` → повреждённый кэш до следующего TTL.

#### BUG-LLM-011 · SSE-ретрай дублирует уже показанный контент
- **Где:** `LlmApi.kt:588-603,612-620` · `emitted = true` выставляется только для reasoning-дельт; content-дельты без reasoning → retry не глушится, текст стримится в UI повторно.

#### BUG-LLM-012 · SSE: многострочные `data:`-события молча теряются
- **Где:** `LlmApi.kt:565-574` · Каждая строка парсится независимо; шлюз по спеке SSE разбивает событие на несколько `data:` → фрагменты не парсятся, пустой ответ и лишние ретраи.

#### BUG-LLM-013 · Стрим теряет структурированный `content` (массив parts)
- **Где:** `LlmApi.kt:596` (+ reasoning `:585-587`) · `delta.opt("content") as? String ?: ""` отбрасывает JSONArray; не-стримовый путь это поддерживает → лишние ретраи и `EmptyResponseException`.

### Low

#### BUG-LLM-014 · Нет общего таймаута вызова (`callTimeout`) — drip-feed сервер держит запрос бессрочно
- **Где:** `LlmApi.kt:40-43,366,230-232` · Только connect 30s / read 120s; корутинный `withTimeoutOrNull(6000)` не прерывает блокирующий `execute()`.

#### BUG-LLM-015 · Сеттер `actionLimit` обращается к lateinit `prefs` без проверки
- **Где:** `SettingsManager.kt:228-237` · Все соседние сеттеры проверяют `isInitialized`, этот — нет → `UninitializedPropertyAccessException` до `init()`.

#### BUG-LLM-016 · Тело ответа модели пишется в лог (до 1200 символов); TitleGenerator логирует сырой ответ
- **Где:** `LlmApi.kt:432-433`; `TitleGenerator.kt:41-46` · Пустой content часто = весь ответ в reasoning/эхе контекста → содержимое задачи попадает в logcat/багрепорты.

#### BUG-LLM-017 · Списки моделей Claude/Gemini обрезаются без пагинации
- **Где:** `LlmApi.kt:307-314,330-350` · Claude `?limit=100` без `has_more/after_id`; Gemini cap 200 без `nextPageToken` — новые модели никогда не появятся в пикере.

#### BUG-LLM-018 · Сохранённый `UNSUPPORTED` от провайдера навсегда перекрывает каталог и эвристики
- **Где:** `LlmApi.kt:274-283`; `SettingsManager.kt:171-180` · Временный кривой `/models` с `supported=false` навсегда отбирает управление reasoning до следующего успешного рефреша.

#### BUG-LLM-019 · Устаревший кэш models.dev перекрывает более новый встроенный каталог после обновления APK
- **Где:** `ModelsDevCatalog.kt:51-81` · Кэш просто заменяет bundled целиком без проверки возраста — до 24 ч новые модели берутся из старого снимка.

#### BUG-LLM-020 · TitleGenerator читает активного провайдера в момент генерации — гонка с переключением
- **Где:** `TitleGenerator.kt:13-18` · Ответ получен → пользователь переключает провайдера → название генерируется/тарифицируется уже другим или падает без ключа.

#### BUG-LLM-021 · Один общий слот `search_api_key` на всех поисковых провайдеров
- **Где:** `SettingsManager.kt:354-374`; `WebSearchSettingsSection.kt:38-42,131-138` · Tavily→Brave перезаписывает ключ; возврат показывает чужой ключ. **Фикс:** `search_api_key_<id>`.

#### BUG-LLM-022 · Битый/усечённый `enc1:`-секрет молча превращается в «ключ не задан»
- **Где:** `SecretCipher.kt:67-72` · Ошибка расшифровки неотличима от пустого значения — все провайдеры выглядят ненастроенными без подсказки.

#### BUG-LLM-023 · Нормализация custom URL ломается на суффиксах кроме `/v1`
- **Где:** `LlmApi.kt:383-400` · baseUrl `https://host/v2` → `.../v2/v1/chat/completions` → 404. **Фикс:** трактовать baseUrl как готовый префикс.

---

## Android: UI v4

### High

#### BUG-UI-001 · Краш на Android 10–12 (API 29–32) при открытии чата из-за `RuntimeShader`
- **Где:** `ui/v4/V4Theme.kt:406,631,649` (minSdk 29 — `app/build.gradle.kts:55`)
- **Суть:** `var shader: RuntimeShader?` в `V4GlassSlot`, `slot.shader = lensShader` в `DisposableEffect` безусловен. Создание шейдера защищено (`SDK_INT >= 33`, `:634`), а присваивание в поле типа API 33 — нет. API 29–32 → вход в чат (капсула/композер используют `v4Glass`) → `NoClassDefFoundError`/краш.
- **Фикс:** слот с шейдером — отдельный класс только для API 33+, либо хранить как `Any?` и присваивать под `SDK_INT >= 33`.

#### BUG-UI-002 · Навигационный стек не сохраняется: поворот сбрасывает экран и теряет несохранённые правки
- **Где:** `ui/v4/V4App.kt:57-58` · `remember { mutableStateListOf<V4Screen>() }` и direction — не `rememberSaveable`; в манифесте нет `configChanges`. Настройки → API, напечатать ключ, повернуть → возврат в CHAT, поля очищены (в `V4ApiScreen` всё состояние — `remember`, `:308-322`).

### Medium

#### BUG-UI-003 · Поиск по чату: первая кнопка «вниз» пропускает первое совпадение
- **Где:** `ui/v4/V4ChatScreen.kt:201,228-233` · `LaunchedEffect(searchTerm) { searchIdx = 0 }`, а `stepSearch(1)` делает `(searchIdx + delta + size) % size` — из 0 сразу в 1. **Фикс:** `searchIdx = -1` при смене запроса.

#### BUG-UI-004 · Вложения остаются после создания нового чата и могут уйти не в тот разговор
- **Где:** `ui/v4/V4ChatScreen.kt:159,453-464` · `pendingAttachments` без ключа `currentId`; `newChatAction()` не очищает (в слэш-командах очистка есть, `:419`). Прикрепить в чате A → «Новый чат» → отправить: файл из A уезжает в чат B.

#### BUG-UI-005 · Английский интерфейс показывает русские формы множественного числа и префиксы
- **Где:** `ui/v4/V4Screens.kt:211-216,1110`; `ui/v4/V4Sheets.kt:64-67` · `AppText.pluralRu(count, "модель", …)` без проверки `isRu`; рядом захардкожено `"Shell-права ADB без root · "`. EN → «3 факт…», «2 модели», смешанная строка.

#### BUG-UI-006 · Копирование вложений и декодирование картинок на главном потоке
- **Где:** `ui/v4/V4ChatScreen.kt:164`; `ui/v4/V4Util.kt:122-124`; `ui/v4/V4Messages.kt:678,749,832-834` · Синхронный `copyTo` (лимит 25 МБ) в колбэке пикера и декод bitmap в композиции → фриз/ANR. **Фикс:** `produceState`/IO — как уже сделано для markdown-картинок.

#### BUG-UI-007 · Превью чатов грузятся для первых 60 в порядке хранилища, а не по дате обновления
- **Где:** `ui/v4/V4Screens.kt:1659-1661,1770` · `chats.take(60)` (порядок хранилища), отображение сортирует по `updatedAt`. >60 чатов → свежий чат вне первых 60 не получает превью и не находится поиском по тексту.

#### BUG-UI-008 · Экран терминала: нет прокрутки к концу у завершённых сессий, во время выполнения нельзя отмотать вверх
- **Где:** `ui/v4/V4Screens.kt:1526-1530` · Автоскролл только при `running`, но при каждом поступлении текста насильно тянет вниз. **Фикс:** флаг «у низа» как в чате + однократная прокрутка при открытии.

### Low

#### BUG-UI-009 · Поворот/пересоздание чата насильно прокручивает ленту в конец
- **Где:** `ui/v4/V4ChatScreen.kt:264-269` · `LaunchedEffect(currentId) { stickToBottom = true; scrollToBottom }` перекрывает saver `rememberLazyListState`.

#### BUG-UI-010 · Тексты лицензий читаются синхронно в главном потоке при первой композиции
- **Где:** `ui/v4/V4Screens.kt:1419-1427` · `remember { context.readV4LegalAsset(...) }` — фриз первого кадра на больших RTT.

#### BUG-UI-011 · `AppText.f` подставляет аргументы последовательно и «съедает» плейсхолдеры внутри значений
- **Где:** `Localization.kt:43-48` · Цикл `replace("{$index}", arg)` по очереди: значение {0}, содержащее литерал `{1}`, при следующей итерации подставится аргументом {1}. **Фикс:** один проход regex по `\{(\d+)\}`.

#### BUG-UI-012 · Стрим с той же длиной, но другим содержимым не обновляется
- **Где:** `ui/v4/V4Messages.kt:208-212` · `if (next.length != rendered.length) rendered = next` — сравнение только по длине.

#### BUG-UI-013 · Таймер run-карточки сбрасывается при уходе карточки за пределы ленивого списка
- **Где:** `ui/v4/V4RunCard.kt:172-180` · `remember(runKey) { System.currentTimeMillis() }` внутри `LazyColumn`-айтима: отмотал вверх и вернулся → elapsed с нуля, раскрытый шаг свёрнут.

#### BUG-UI-014 · Блоки Markdown рендерятся без ключей — состояние переезжает между соседними блоками при стриме
- **Где:** `MarkdownMessage.kt:79,126,162,217` · `forEach` без `key(...)`; внутри `rememberScrollState()` и `remember(block.code)` — при вставке нового блока перед кодом скролл/«Скопировано» оказываются у другого блока.

---

## Android: Debian / PRoot / привилегии / shell

### High

#### BUG-DEB-001 · Таймаут bridge для root фактически не работает
- **Где:** `PrivilegeBridge.kt:168-194` · Чтение `stream.read()` идёт до EOF, `process.waitFor(MAX_TIMEOUT_MS)` — только после цикла. `lldroid-priv sleep 3600` выполняется час вместо 10 минут; bridge однопоточен (`:39-41,91-104`) — все остальные привилегированные запросы висят. **Фикс:** чтение в отдельном потоке, `waitFor(timeout)` сразу в основном.

#### BUG-DEB-002 · Обход deny-list привилегированного моста через shell-расширение
- **Где:** `PrivilegeBridge.kt:142-146,168-172` · Политика проверяется по `argv.joinToString(" ")`, выполнение — через `su -c`. `lldroid-priv sh -c 'rm${IFS}-rf${IFS}/'` не матчится regex `\brm\s+.../`, но host shell раскрывает `${IFS}` и удаляет `/`. **Фикс:** запретить интерпретаторы (`sh -c`, `xargs`, `eval`) через bridge или выполнять argv без shell.

#### BUG-DEB-003 · Таймаут/отмена Debian убивает только PRoot, оставляя гостевые процессы
- **Где:** `DebianRuntime.kt:68-80,98-100` · Только `process.destroyForcibly()` для PRoot. `apt-get install` после SIGKILL остаётся сиротой, держит dpkg lock и меняет rootfs параллельно с новыми запусками (в `ShellJobs.kt:300-301` это уже осознано — `killTree`). **Фикс:** `ProcessTree.killTree(pid)` перед destroy.

#### BUG-DEB-004 · Переустановка Debian сначала уничтожает рабочую среду, потом качает новую
- **Где:** `DebianManager.kt:197-209,257-262` · При `force` сначала `deleteRecursively()`, потом `download`; старая rootfs удаляется до проверки `renameTo`. Сетевая ошибка/несовпадение SHA-256 → пользователь вообще без Debian. **Фикс:** staging + атомарный обмен каталогов.

#### BUG-DEB-005 · Hardlink в tar теряет исполняемый режим
- **Где:** `TarExtractor.kt:28,60-64,87-99` · `DeferredHardlink` хранит только file/source; после `copyTo` режим из tar не восстанавливается. Hardlink на perl создаётся 0644 → `Permission denied` при вызове `/usr/bin/perl`. **Фикс:** сохранять `entry.mode`, применять chmod.

#### BUG-DEB-006 · Обновление APK может сломать staging библиотек PRoot
- **Где:** `ProotCommand.kt:187-198` · `copyLibrary` решает копировать ли только по длине, целевой файл read-only. Новая `libtalloc.so` той же длины молча не устанавливается; другой длины — `copyTo` падает по правам на 0500-файл, все Debian-запуски мертвы до очистки данных. **Фикс:** версионирование staging (stamp/хэш), удалять старый read-only файл перед копированием.

### Medium

#### BUG-DEB-007 · Гонка захвата PID сессий и фоновых задач
- **Где:** `ShellSessions.kt:84-87`; `ShellJobs.kt:110-113` · PID = `(after - before).firstOrNull()` по снимкам `/proc`. Между снимками стартует другая задача → её PID убьют при закрытии чужой сессии, реальный процесс останется жить.

#### BUG-DEB-008 · Неавторизованный локальный клиент может повесить bridge до проверки токена
- **Где:** `PrivilegeBridge.kt:39-41,91-104,111-129` · Однониточный executor; все поля запроса читаются до сравнения токена (`:126`). Любое приложение на устройстве подключается к loopback и держит соединение → легитимные запросы блокируются по 30 с.

#### BUG-DEB-009 · Отмена одной сессии убивает чужую Shizuku-команду
- **Где:** `PrivilegeBridge.kt:86-89`; `ShellService.kt:136-138` · `cancel(sessionId)` безусловно вызывает глобальный `ShizukuBridge.cancel()`. Отмена одного Debian-терминала прерывает независимую foreground-команду агента.

#### BUG-DEB-010 · `DebianOutputFilter` неограниченно накапливает строку без перевода строки
- **Где:** `DebianOutputFilter.kt:20,23-38` · Вывод наружу только после `\n`/`\r`, лимита нет. Один непрерывный вывод на сотни МБ (base64 одной строкой) → OOM приложения.

#### BUG-DEB-011 · Таймаут диагностики qemu/PRoot не срабатывает при зависшем процессе
- **Где:** `QemuRuntime.kt:125-142`; `DebianRuntime.kt:103-122` · `readText()` до `waitFor(15/10 с)` — зависший процесс с открытым stdout блокирует чтение навсегда; экран диагностики не завершается.

#### BUG-DEB-012 · Потоки чтения Debian остаются жить после завершения команды и читают буфер без синхронизации
- **Где:** `DebianRuntime.kt:63-90` · После `join(2000)` результат собирается из StringBuilder без `synchronized`, хотя drain-потоки могли не завершиться (`sleep 300 & echo hi` — внук наследует pipe). Гонка + утечка не-daemon потоков.

#### BUG-DEB-013 · Каждый Debian-запуск перезаписывает гостевые helpers и DNS-конфиг на месте
- **Где:** `ProotCommand.kt:200-216,236-254,283-304` · Безусловное усечение `sudo`/`lldroid-priv`, перезапись hosts/resolv при каждом запуске. Два параллельных запуска — второй усекает `sudo.sh` в момент исполнения первого.

#### BUG-DEB-014 · Лог установки Debian пишется через read-modify-write из двух потоков
- **Где:** `DebianManager.kt:245-247,354-361` · На каждый чанк читается весь файл (до 512 КБ) и переписывается целиком; stdout/stderr конкурируют → чанки теряются, работа квадратична.

#### BUG-DEB-015 · CRLF-вывод теряет содержимое строк в терминале
- **Где:** `TerminalBuffer.kt:25,69-76` · `\r` как carriage-return обрезает строку до последнего `\n`: вывод `hello\r\nworld` отображается как пустая строка + `world` — `hello` стирается до `\n`. **Фикс:** пара `\r\n` = перевод строки.

### Low

#### BUG-DEB-016 · Финальный вывод без новой строки может молча пропасть в фильтре шума
- **Где:** `DebianOutputFilter.kt:41-49` · `flush()` отбрасывает хвост-префикс шумовой строки: команда без `\n`, напечатавшая просто `failed`, не попадает в результат.

#### BUG-DEB-017 · Одна длинная строка в терминале очищает весь буфер
- **Где:** `TerminalBuffer.kt:84-95` · В `trim()` при отсутствии `\n` — `out.setLength(0)`. Строка >256 000 символов → пустой экран вместо хвоста.

#### BUG-DEB-018 · Протокол shell-сессий ломается на heredoc и командах, читающих stdin
- **Где:** `ShellSessions.kt:168-174,202-210` · Маркер завершения пишется в stdin; незакрытый heredoc или интерактивная `python` потребляют маркер как ввод → таймаут и закрытие сессии.

#### BUG-DEB-019 · Открытие сессии отчитывается об успехе для уже мёртвого процесса
- **Где:** `ShellSessions.kt:83-107` · Нет проверки `process.isAlive` после `start()`; Debian-сессия с несуществующим cwd возвращает `ok=true`, первый `send` получает ошибку.

#### BUG-DEB-020 · Парсинг результата Shizuku ломается на маркере внутри stdout
- **Где:** `ShizukuBridge.kt:97-108`; `ShellService.kt:66` · Split по первому `\n<<<ERR>>>\n`: легитимно напечатанная строка `<<<ERR>>>` в stdout разрезает вывод не по границе.

#### BUG-DEB-021 · При полной таблице терминалов удаляется работающая сессия
- **Где:** `TerminalStore.kt:131-137` · Если все 20 сессий запущены — `sessions.removeAt(0)`: живой процесс теряется из UI и становится неуправляемым.

#### BUG-DEB-022 · `killTree` подвержен переиспользованию PID
- **Где:** `ProcessTree.kt:42-54` · Дерево строится снимком `/proc`, затем SIGKILL без повторной проверки; PID, переиспользованный между снимком и kill, будет убит невиновно.

> Проверено отдельно и **не** является багом: коды транзакций `IShellService.aidl` (exit=16777113, destroy=16777114, exec=16777112) соответствуют AGENTS.md; Zip Slip в TarExtractor закрыт canonical-проверкой (`:108-118`).

---

## Android: accessibility / ввод / экран / голос

### High

#### BUG-A11Y-001 · Индексы summary расходятся с поиском узла из-за `hintText`
- **Где:** `LldroidAccessibilityService.kt:183-188,362-376` · В summary узел значим при `hint.isNotEmpty()`, а в `findUiElementRec` strict-предикат без hint, `nodeLabel` в поиске hint не включает. Узел только с hintText получает индекс `[n]`, но поиск его не считает → все последующие индексы сдвинуты, `tap_node(n)` нажимает соседний (возможно, деструктивный) элемент. **Фикс:** общий helper предиката значимости и label для `collectLabeled` и `findUiElementRec`.

#### BUG-A11Y-002 · Tesseract: `close()` не останавливает init-корутину, она «воскрешает» провайдер
- **Где:** `TesseractVisionProvider.kt:71-88,223-231` · `close()` лишь `initJob?.cancel()`; блокирующие `download/copyTo/tess.init()` отмену не проверяют. После `close()` корутина присваивает `api` и `Ready` — `TessBaseAPI` утекает и никогда не рециклируется.

#### BUG-A11Y-003 · SpeechRecognizer: устаревшие колбэки старого распознавателя попадают в новую сессию
- **Где:** `VoiceInput.kt:872,897-924,990-1002` · Листенер читает общее поле `callback`, а не захваченный callback сессии; `releaseRecognizerLocked()` делает `cancel()` старого recognizer перед новым `start`. Быстрый перезапуск push-to-talk → отложенный `onError` от отменённого распознавателя завершает новую сессию.

### Medium

#### BUG-A11Y-004 · MediaRecorder сам останавливается по лимитам, а `stop()` помечает валидный файл как FAILED
- **Где:** `ScreenRecorder.kt:525-528,553-562,365-393` · Выставлены `setMaxDuration/setMaxFileSize`, но нет `OnInfoListener`; `stop()` пробрасывает исключение уже остановленного recorder → файл (целый и пригодный) помечается FAILED.

#### BUG-A11Y-005 · AnnotationOverlay: таймаут `onMain` не отменяет уже поставленный блок
- **Где:** `ScreenAnnotationOverlay.kt:366-387` · `latch.await(3, SECONDS)` падает, но `handler.post { block() }` остаётся в очереди main: блок позже выполняется и добавляет аннотации, о которых агент не знает; повторный вызов даёт дубли.

#### BUG-A11Y-006 · `RootInputRuntime.close()` гоняется с очередью команд и может воскресить su-процесс
- **Где:** `RootInputRuntime.kt:14-16,22-31,57-59`; `RootInputBackend.kt:338-341,581-615` · `close()` минуя single-thread executor; executor никогда не завершается, `start()` сбрасывает `closed=false` — следующая queued-команда запускает новый su-шелл, который никто не закроет.

#### BUG-A11Y-007 · Fallback на `windows[0]` берёт произвольное окно; при исключении узел не рециклируется
- **Где:** `LldroidAccessibilityService.kt:65-84,100-122` · При `rootInActiveWindow == null` берётся первый элемент `srv.windows` (может оказаться bubble/статус-бар/чужое окно → модель действует по неверным координатам); `root.recycle()` после `dumpTree` без try/finally.

### Low

#### BUG-A11Y-008 · SmartScroll не детектит цикл при прокрутке BACKWARD
- **Где:** `SmartScroll.kt:457-463` · `reversedBySignature` требует `direction == FORWARD`; цикл при прокрутке назад даёт `STABILIZED` вместо `REVERSED`.

#### BUG-A11Y-009 · Битый/короткий `.traineddata` принимается навсегда
- **Где:** `TesseractVisionProvider.kt:77,115-118,138` · Существующий файл пропускается при `length() > 0`; `MIN_TRAINEDDATA_BYTES` проверяется только для assets. Короткое тело от CDN → `TessBaseAPI.init` вечно падает до ручной очистки данных.

#### BUG-A11Y-010 · `ScreenDiffTracker.reset()` не синхронизирован при синхронизированном `compare()`
- **Где:** `ScreenDiff.kt:112-119` · `compare()` — `@Synchronized`, `reset()` — нет: параллельный reset теряется, первый diff нового run сравнивается с кадром прошлого запуска.

#### BUG-A11Y-011 · XML-дерево: у всех узлов `index="0"`, rotation захардкожена
- **Где:** `LldroidAccessibilityService.kt:1188,1208` · Ландшафтная ориентация и uiautomator-совместимые потребители получают неверные rotation/index у всех узлов.

---

## Connector: хост (Python) + устройство (Android)

### High

#### BUG-CON-001 · Мнимый challenge-response: секреты открытым текстом уходят неподтверждённому хосту
- **Где:** `ConnectorSession.kt:73-85`, `ConnectorService.kt:408-482`, `connector/python/lldroid_connector/client.py:410-426,469-481`
- **Суть:** `buildAuth(pairingCode, token)` кладёт оба секрета в `auth` открытым текстом; nonce лишь эхом возвращается, HMAC нет. В `handleAuthenticated`: пустой `deviceId` пропускается (`isNotBlank() && !=`); без токена при `hadToken` вызывается `updateTokenMeta(expiresAt, scopes)` с произвольными скоупами от хоста; в `connector.authenticated` от Python нет ни nonce, ни доказательства знания секрета.
- **Триггер:** фейковый/MITM хост по сконфигурированному URL принимает соединение → получает pairing code и действующий device token из hello → отвечает `authenticated` с пустым/чужим `deviceId`, без токена и произвольными `scopes=["read","input","shell"]` → устройство помечает сессию authorized и само выдаёт себе скоупы.
- **Фикс:** отдавать `HMAC(nonce, secret)` вместо plaintext; в `authenticated` требовать эхо nonce + HMAC и жёстко проверять непустой `deviceId`.

#### BUG-CON-002 · `input.key` сломан на реальном устройстве: Python не шлёт обязательный `snapshotId`
- **Где:** `client.py:929-931` vs `ConnectorSession.kt:372-375`, `lacp-0.1.methods.json:219-221` · Python: `{"key": key}`; Android: `requireSnapshot` → `INVALID_PARAMS`; схема требует оба поля.
- **Триггер:** любой `session.press_key("BACK")` и REPL-команда `key` (`cli.py:304-308`) всегда завершаются ошибкой на устройстве.
- **Фикс:** сигнатура `press_key(snapshot_id, key)`, передавать snapshotId как в остальных input-методах.

#### BUG-CON-003 · Cancel/timeout/revoke не убивают shell-процесс, а BUSY-гейт освобождается сразу
- **Где:** `ConnectorService.kt:563-592`, `ConnectorSession.kt:442-464`, `ConnectorShell.kt:147-193` · `handleCancel` обнуляет `inFlight` и отменяет Job, но `shellExec` блокируется в `proc.waitFor()` в `Dispatchers.IO` — отмена корутины ProcessBuilder не завершает.
- **Триггер:** хост отменяет долгий `logcat -d` → устройство отвечает `cancelled=true`, гейт свободен, а отменённый процесс продолжает выполняться до `timeoutMs` (до 25 с) с возможными побочными эффектами уже после отзыва.
- **Фикс:** держать ссылку на `Process`, `destroyForcibly()` при отмене; освобождать гейт после фактического завершения.

### Medium

#### BUG-CON-004 · `getprop` без аргументов полностью обходит denylist свойств
- **Где:** `ConnectorShell.kt:128-133` · Проверки `GETPROP_DENIED_PREFIXES` срабатывают только при непустом argv[1]; пустой `getprop` печатает все свойства, включая серийник/GSМ-идентификаторы. **Фикс:** требовать ровно один аргумент (как для `dumpsys`).

#### BUG-CON-005 · Пробелы `DEVICE_LOCKED` (и скоупа): часть методов работает на заблокированном устройстве
- **Где:** `ConnectorSession.kt:176,185,187,223-232,434-440,477-478,535-545` · `appCurrent()` — только `requireRead()`, `artifactRead()` — только `requireRead()`, `accessibilityStatus()` не проверяет ни скоуп, ни лок. При `allowWhileLocked=false` хост всё ещё узнаёт foreground-package и скачивает ранее сделанный скриншот. Плюс лок в `shellExec`/`appLaunch` проверяется до `approve()` и не повторяется после (окно до 20 с).

#### BUG-CON-006 · Потеря ACK при ротации токена навсегда разрывает пару хост↔устройство
- **Где:** `client.py:1105-1138` vs `:460-491`, `ConnectorService.kt:464-481` · В `rotate_token` новый токен на хосте сохраняется только после `ack.saved` (в пейринге есть `save_pending` до ACK); устройство делает `storeToken()` немедленно. Сокет рвётся между → устройство с новым токеном, хост со старым хэшем → вечный `UNAUTHORIZED`, лечится только репейрингом.

#### BUG-CON-007 · `TokenStore.verify` продвигает pending-токен до проверки `device_id`
- **Где:** `client.py:231-261` · При совпадении с pending запись переписывается на диск и только потом проверяется `device_id`. Неудачная попытка с чужим id «отравляет» стор: старый токен вытеснен, знающий pending становится текущим при следующем предъявлении. **Фикс:** все проверки до любых записей.

#### BUG-CON-008 · `runAction` глотает отмену и возвращает `ok=false` вместо `CANCELLED`
- **Где:** `ConnectorSession.kt:660-692` · Общий `catch (Exception)` ловит `CancellationException` и возвращает `false`; вызывающие упаковывают в `{"ok": false}`. Хост отменяет tap → устройство отвечает обычным результатом (и кэширует его), а жест при этом может реально выполниться. **Фикс:** `catch (CancellationException) { throw e }` перед общим.

#### BUG-CON-009 · Подтверждение shell показывает команду, обрезанную до 200 символов
- **Где:** `ConnectorSession.kt:455-459`, показ в `ConnectorApprovals.kt:87-96` · `validate()` смотрит всю команду, пользователь видит только первые 200 символов: `logcat -d` + длинный комментарий + скрытый `-f <path>` уходит мимо проверки.

### Low

#### BUG-CON-010 · Тихий дроп `connector.authenticated` без сессии/при несовпадении сокета вешает хост до таймаута
- **Где:** `ConnectorService.kt:408-415` · `session ?: return` / `sessionSocket !== socket` return — ни ответа, ни закрытия сокета; candidate-сессия затем отвечает BUSY, Python ждёт ACK 5 с вместо быстрого `UNAUTHORIZED`.

#### BUG-CON-011 · Python-reader умирает на нетипизированных `result`/`error` вместо игнорирования фрейма
- **Где:** `client.py:659-677,706-718` · Битый JSON пропускается, но `dict(message.get("result") or {})` при не-dict и `int(error.get("code"))` строкой бросают необработанные → задача reader'а завершается, живая сессия целиком умирает с `CONNECTION_CLOSED` из-за одного кривого фрейма.

#### BUG-CON-012 · Расхождение `maxFrameBytes`: устройство анонсирует 1 МиБ, но шлёт ответы до 4 МиБ
- **Где:** `ConnectorSession.kt:148-155`, `ConnectorService.kt:609-613`, `ConnectorModels.kt:8,16` · Сторонний хост, доверяющий анонсированному лимиту 1 МиБ, отрежет соединение на большом `ui.snapshot`, который устройство считает валидным.

#### BUG-CON-013 · Legacy-миграция pairing code мгновенно себя очищает
- **Где:** `ConnectorSettings.kt:119-133` · При миграции в `KEY_PAIRING_ENC` не выставляется `KEY_PAIRING_UNTIL`; сразу ниже `until <= now` (0 у legacy) → `clearPairingCode(); return ""` в том же вызове. Старый pairing code никогда не возвращается и молча стирается.

---

## Android: инструменты (Web/Vision/File/Device/System/Telephony/Doctor/MCP-сервер)

### High

#### BUG-TOOL-001 · SSRF-фильтр обходится по DNS-имени и IPv6, редиректы проверяются только в конце
- **Где:** `WebTools.kt:311-328,458-471` · `isPrivateHost()` смотрит только на строку хоста и не разрешает имена; проверка редиректа — только финальный `response.request.url.host`. `http://[fd00::1]/` или домен, резолвящийся в `192.168.1.1`, проходит проверку при выключенном `allowLocalWeb`; публичный URL с редиректом на приватный хост сначала выполняется запросом. **Фикс:** запретить авторедиректы, валидировать каждый hop, резолвить имя и блокировать приватные A/AAAA (CGNAT, ULA, link-local).

#### BUG-TOOL-002 · `see_file` декодирует картинку в полном разрешении → OOM процесса
- **Где:** `VisionTools.kt:51-55,22-42` · `BitmapFactory.decodeFile` без `inJustDecodeBounds`/семплинга; уменьшение до 900px происходит уже после загрузки. Панорама на 100+ МП → `OutOfMemoryError` (Error не ловится `catch (Exception)`) → падение приложения.

#### BUG-TOOL-003 · Телефония всегда получает `NO_HANDLER` на Android 11+
- **Где:** `TelephonyMediaTools.kt:1209-1217,1224-1227,1266-1272` · `execute()` требует `resolveActivity() != null` перед `startActivity()`, а в манифесте `<queries>` только `MAIN/LAUNCHER` — пакетная видимость скрывает SMS/звонилку. `openSmsComposer`/`openDialer` возвращают `NO_HANDLER`, хотя startActivity сработал бы.

### Medium

#### BUG-TOOL-004 · Ответы поисковых провайдеров читаются в память без лимита
- **Где:** `WebTools.kt:298-302` · `response.body?.string()` без `contentLength`/`readLimited` (в отличие от fetch) → тело на сотни МБ → OOM вместо структурированной ошибки.

#### BUG-TOOL-005 · Рекурсивный `file_list` уходит в цикл по симлинкам и в чужие каталоги
- **Где:** `FileTools.kt:39-59` · Без canonical-проверки и visited-набора; симлинк на родителя + glob без совпадений → бесконечный обход; симлинк наружу → листинг вне разрешённых корней в обход `resolve()`.

#### BUG-TOOL-006 · `file_copy` каталога молча создаёт пустой каталог и сообщает об успехе
- **Где:** `FileTools.kt:238-258` · NIO `Files.copy` для директорий копирует только саму запись. `file_copy(from="data", to="backup")` → «Copied», а backup пуст.

#### BUG-TOOL-007 · Яркость отчитывается об успехе при включённом авторежиме
- **Где:** `SystemTools.kt:153-165` · Пишется только `SCREEN_BRIGHTNESS`, режим не трогается/не проверяется; значение 0 → «brightness 0%» при фактической `raw=1`. Автояркость включена → «OK», экран не меняется.

#### BUG-TOOL-008 · MCP-вызов с `ok=false` отдаётся клиенту как успешный
- **Где:** `mcp/McpServer.kt:278-280` · `ok` используется только для статистики, ответ всегда `isError=false`. `doctor` с недоступной accessibility возвращает `{"ok":false}` в structuredContent, но MCP-клиент видит успех.

#### BUG-TOOL-009 · `stop` всегда сообщает `stopped=true`, даже если ничего не остановилось
- **Где:** `mcp/McpTools.kt:154-165` · Итоговые `ok/stopped` не зависят от фактических `runStopped`/`connectorStopped`. `stop(target="run")` при отсутствии активного run → клиент получает «stopped», хотя ран продолжается.

#### BUG-TOOL-010 · Doctor говорит «OK» при невыбранной модели
- **Где:** `DoctorAndroid.kt:684-702` · Вердикт строится только по `hasKey`; ключ сохранён, модель не выбрана → «OK», хотя агент не выполнит ни одного запроса. **Фикс:** пустая модель → WARN/ERROR.

#### BUG-TOOL-011 · Файлы >4 МБ: `file_read` советует `file_grep`/`file_tail`, но они отклоняют тот же файл
- **Где:** `FileTools.kt:106-109,154-156,188-190` · Большой лог >4 МБ невозможно ни прочитать, ни поискать, ни посмотреть хвост — агент зацикливается на советах. **Фикс:** потоковое чтение в tail/grep без лимита на размер файла.

### Low

#### BUG-TOOL-012 · Неизвестная панель настроек молча открывается как корневые настройки с «OK»
- **Где:** `SystemTools.kt:75-92` · Ветка `else -> ACTION_SETTINGS` с ответом «OK: opened settings \<panel\>» — опечатка в панели даёт агенту ложную уверенность.

#### BUG-TOOL-013 · Пустой `clipboard_set` очищает буфер обмена и рапортует успех
- **Где:** `DeviceTools.kt:28-37` · Текст не валидируется, `"Copied 0 chars"` даже при пустом входе (в отличие от `shareText`).

#### BUG-TOOL-014 · Кодировка страницы игнорируется: windows-1251/KOI8-R приходят модели кашей
- **Где:** `WebTools.kt:329-340` · Байты всегда UTF-8, charset из Content-Type не читается, Jsoup получает уже испорченную строку.

#### BUG-TOOL-015 · Флаг `redacted` уведомления не учитывает редакцию в заголовках действий
- **Где:** `NotificationTools.kt:174-184` · Секрет только в кнопке действия → в буфере уже `[redacted]`, но `redacted=false` для LLM (условие не включает действия).

#### BUG-TOOL-016 · Проверка включённой доступности в Doctor даёт ложные срабатывания подстрокой
- **Где:** `DoctorAndroid.kt:50-55` · `it.contains(ctx.packageName)` вместо точного разбора ComponentName (`com.lldroid.agent2/...` → ложный `enabledInSettings=true`).

#### BUG-TOOL-017 · Пустой фильтр проверок Doctor даёт общий OK без единого чека
- **Где:** `Doctor.kt:329-342,391-398` · Пустой `only` → пустой список → `overallOf` = OK → «Всё готово к работе» при невыполненных проверках. **Фикс:** пустой → UNKNOWN.

#### BUG-TOOL-018 · Валидатор MCP-схемы отвергает целочисленные `Double` (`100.0`)
- **Где:** `mcp/McpSchema.kt:147-158` · `isIntegerValue` принимает только Int/Long/Short/Byte; `snapshotId: 1.0` от JS/Python-клиента → `INVALID_PARAMS` при валидных по спеке аргументах.

#### BUG-TOOL-019 · MCP-сервер не требует `initialize` перед вызовами инструментов
- **Где:** `mcp/McpServer.kt:94-101,119-131` · После проверки notification сразу `dispatch(...)` без флага сессии; клиент без handshake управляет устройством вопреки жизненному циклу MCP.

#### BUG-TOOL-020 · `/status` отдаёт run вложенным на уровень глубже, чем `/run`
- **Где:** `mcp/McpRuntimeState.kt:111-133,166-175` · `status.run` = весь `{ok,running,run:{...}}` → потребитель читает `status.run.id` и не видит активный ран (фактически `status.run.run.id`).

> Дубли с разделом ядра: `McpRuntime.kt` (`connectedOnce` до подключения, `reload()` без closeAll) записаны как BUG-AND-004/005; `McpTools.stop` — BUG-TOOL-009.

---

## Инфраструктура: скрипты / CI / Gradle / legal

### High

#### BUG-INF-001 · В THIRD_PARTY_NOTICES отсутствуют две поставляемые qemu-библиотеки (argp, pcre2)
- **Где:** `app/src/main/assets/legal/THIRD_PARTY_NOTICES.txt:1052-1072`; `tools/debian-runtime.json` · В манифесте есть ассеты `libargp.so` (argp 1.5.0-1) и `libpcre2-8.so` (pcre2 10.49), в notices их нет (поиск `argp`/`pcre` пуст). APK распространяется без атрибуции; CI зелёный (BUG-INF-002).

#### BUG-INF-002 · `check_legal_assets.py` — ложно-зелёная проверка
- **Где:** `scripts/check_legal_assets.py:16-41,84-94` · Проверяются только вхождения маркеров в текст notices; версии из `build.gradle.kts` не сверяются, байты LICENSE/NOTICE внутри APK с исходниками не сравниваются. Бамп OkHttp без обновления notices (или вырезание раздела при сохранении общих текстов «Apache License») → «legal assets OK». Именно поэтому пропуск argp/pcre2 не ловится.

### Medium

#### BUG-INF-003 · `check_debian_runtime.py` не проверяет выравнивание/архитектуру PRoot-библиотеок
- **Где:** `scripts/check_debian_runtime.py:120-147,150-201` · `check_proot` — только SHA-256 и размер; alignment/machine проверяются только для qemu. AGENTS.md при этом утверждает, что скрипт «enforces p_align ≥ 0x4000» для bundled ELFs. Пересборка Termux с 4 KB-aligned `libproot.so` проходит CI и ломается на 16 KB-устройствах.

#### BUG-INF-004 · qemu в `fetch_debian_runtime.py` не запинен: берётся «latest» из живого индекса
- **Где:** `tools/fetch_debian_runtime.py:173-180,445,304-308` · PRoot/talloc/shmem запинены по SHA-256, qemu — нет. Перезапуск через месяцы молча привозит другую версию, чем заявленные в notices «qemu-user 11.1.4».

#### BUG-INF-005 · `check_secrets.py` молча пропускает большие и не-UTF-8 файлы
- **Где:** `scripts/check_secrets.py:92-104` · `_read_text` возвращает None при >2 МБ, `\0` в начале, ошибке UTF-8; вызывающий трактует None как «чисто». Секрет в файле >2 МБ или в cp1251 проходит CI с «no secrets found».

#### BUG-INF-006 · `debug_console.py`: сломаны swipe/text и двойное выполнение home/back
- **Где:** `scripts/debug_console.py:41,64-71,79-85` · `split(maxsplit=2)` → условие `len(parts) >= 5` для swipe невыполнимо никогда; `text hello world` печатает только `hello`; home/back исполняются дважды (press_key + execute).

### Low

#### BUG-INF-007 · Расхождение `requirements.txt` и `pyproject.toml`
- **Где:** `requirements.txt:8`, `pyproject.toml:7-26` · `lxml-stubs` есть только в requirements; dev-наборы разные (mypy в проекте strict, `src/ui_parser.py` импортирует lxml) → установка через `pip install -e .[dev]` даёт другую среду, чем CI.

#### BUG-INF-008 · Все Python-пины `>=` без верхних границ и хэшей; нет sha256 у Gradle-дистрибутива
- **Где:** `requirements.txt:1-15`, `connector/python/pyproject.toml:12,17-21`, `gradle/wrapper/gradle-wrapper.properties:3-5` · `websockets>=13.0` без `<` и lockfile; в wrapper нет `distributionSha256Sum` → свежий мажорный релиз/уязвимость молча попадает в сборку.

#### BUG-INF-009 · Парсеры ELF падают трейсбеком на битых/коротких файлах
- **Где:** `scripts/check_debian_runtime.py:43-48,81-92`; `tools/fetch_debian_runtime.py:226-239,282` · `except ValueError` не ловит `struct.error` и `IndexError` при файле <6 байт → непонятный трейсбек вместо `FAIL: <файл>`.

#### BUG-INF-010 · Release-workflow падает невнятно на версии с точечным суффиксом
- **Где:** `.github/workflows/release.yml:81,89-91` · Regex разрешает суффикс через `[.-]`, но `BASE="${VERSION_NAME%%-*}"` режет только `-…`; для `1.0.0.rc1` → `PATCH=0.rc1` → `syntax error: invalid arithmetic operator`.

#### BUG-INF-011 · Ручные «тестовые» скрипты всегда завершаются с кодом 0
- **Где:** `scripts/scenarios.py:81`, `scripts/e2e_test.py:47-48`, `scripts/real_test.py:42-43` · Результат только печатается, без `sys.exit(1)`/assert → зелёный exit при полном провале.

> Проверено и **не** является багом: манифест (экспортируемые компоненты защищены разрешениями, ConnectorService/Receiver не экспортируются, включая незакоммиченный `tools:ignore="ProtectedPermissions"`); версионные локи AGENTS.md соблюдены (Kotlin 1.9.24, AGP 8.7.0, Gradle 8.10, Compose compiler 1.5.14, compileSdk/targetSdk 35, JDK 17 в workflow).

---

## Android: AgentCore / очередь задач / контекст / сабагенты

### Critical

#### BUG-CORE-001 · Бесконечный цикл при лимите `UNLIMITED` на невалидных ответах модели
- **Где:** `AgentCore.kt:391,670-704,747-764,791-794` · `for (iter in startIter..maxIters)` при `maxIters == Int.MAX_VALUE`; ветки `INVALID_JSON`, пустого action, ошибки валидации, dry-run и `verify == null` делают `continue` без счётчика восстановлений (`repeatCount` `:2653` используется только как подсказка в тексте ошибки).
- **Триггер:** «безлимит» + модель стабильно отвечает не-JSON / `verify` возвращает null / повторяет один вызов → бесконечные платные запросы к LLM до ручной остановки.
- **Фикс:** счётчики подряд неудачных восстановлений (как `emptyRecoveries`) с пределом 3–5 и принудительным завершением run.

### High

#### BUG-CORE-002 · Секрет из `ask_user(secret=true)` пишется в чекпойнт на диск в открытом виде
- **Где:** `AgentCore.kt:1724-1731,509-520`; `RunCheckpoint.kt:117-119` · `messages.put(msg("user", "Secret value: $answer"))`, а `RunCheckpointStore.save` пишет messages в `run_checkpoint.json`. Процесс убит до штатного завершения → секрет остаётся в `filesDir`, хотя вся логика `secret` строится на том, что он не попадает в логи.
- **Фикс:** вырезать/маскировать секретные сообщения перед сериализацией чекпойнта, либо не хранить в `messages` (подмешивать только в запрос LLM).

#### BUG-CORE-003 · AgentCore никогда не проверяет `SessionHealthGuard` — run не прерывается при потере Accessibility
- **Где:** `AgentCore.kt:391-395` · В начале итерации только `ensureActive()`; обращений к `shouldAbortRun()/canAct()` в цикле нет. Accessibility отключена на ходу → `"(no service)"`, действия падают по таймауту, модель продолжает вызываться; при UNLIMITED — вечный цикл (BUG-CORE-001).

#### BUG-CORE-004 · `SubagentOrchestrator.run()` после `close()` зависает навсегда
- **Где:** `Subagents.kt:579-589,598-607,1028-1031` · `started = true` до `schedule/execute`; `RejectedExecutionException` после `shutdownNow()` не ловится, повторный `run()` видит `started == true` и уходит в `finishedLatch.await()` по латчу, который никто не опустит. **Фикс:** ловить REE → `finish(FAILED, RUNNER_ERROR)`; проверять `closed` до установки `started`.

### Medium

#### BUG-CORE-005 · `ui_diff` сравнивает строки с разной нормализацией — всегда «всё изменилось»
- **Где:** `AgentCore.kt:414,902-904,3023-3028` · `lastUiSnapshot` хранит сырые строки с `[i]` и `App: …`, текущее состояние строится через `snapshotLines`, срезающий индексы и строку App → diff из фейковых 40+40 строк, ложные выводы модели.

#### BUG-CORE-006 · Recent-context чекпойнта не ограничивает пользовательский текст
- **Где:** `ContextHistory.kt:34-44,102-124` · USER-текст без обрезки (ассистент — 4000, tool-вывод — 1250); `selectKeepFromId` при первом же сообщении дороже бюджета делает break, оставляя его целиком. Большой текст последним сообщением → сам чекпойнт не влезает в окно.

#### BUG-CORE-007 · Лимит источника для саммаризации не зависит от окна модели снизу
- **Где:** `ContextCompactor.kt:111-113,145-146`; `AgentCore.kt:2758` · `sourceLimit = maxOf(80_000, …)` — минимум ~20k токенов даже при окне 8192 → саммаризация всегда падает в overflow, вечный fallback в жёсткую обрезку.

#### BUG-CORE-008 · Обход запрета приватных хостов в `SkillUrlPolicy` через неканонические IP-формы
- **Где:** `Skills.kt:911-948,957` · Распознаются только канонический dotted-decimal, `localhost` и буквальный IPv6; формы `2130706433`, `0x7f000001`, `0177.0.0.1` проходят, а `HttpURLConnection` резолвит их в loopback/link-local. DNS-ребиндинг тоже не проверяется. **Фикс:** резолв через `InetAddress.getAllByName` + отклонение нечисловых неканонических форм.

#### BUG-CORE-009 · `TaskQueue.cancel/stop` запускает следующую задачу раньше, чем отменяет предыдущую
- **Где:** `TaskQueue.kt:448-473` · Внутри lock состояние → CANCELLED, затем `pumpLocked`, и только после lock — `safeCancelRunner`. При `maxParallel=1` новая задача стартует, пока старая не получила cancel — две shell-команды одновременно.

#### BUG-CORE-010 · Глобальное состояние `AgentCore` (object) не защищено от перекрывающихся run
- **Где:** `AgentCore.kt:252,522-525,2695-2697,2901-2919` · `eventSink`, `pendingImage`, `contextLimitTokens`, `lastUiSnapshot` — поля object; второй `execute()` перезаписывает их, `finally` первого зануляет sink живого run, pending-картинка уходит в запрос отменённого.

#### BUG-CORE-011 · `spawn` сабагента с несуществующим/завершённым родителем обходит проверку глубины
- **Где:** `Subagents.kt:448-471` · Родитель не найден → `depth = 0`, сессия регистрируется с фантомным parentId; терминальный родитель не проверяется. `spawn(spec, parentId="nope")` → глубина 0 при любом maxDepth.

#### BUG-CORE-012 · `CancellationException` глотается в `compactContext`, `verify` и `shell_parallel`
- **Где:** `AgentCore.kt:2798-2803,3078-3083,2399-2408`; `ContextCompactor.kt:169-181` · Везде `catch (Exception)` без проброса CancellationException (в главном вызове LLM он корректно перебрасывается, `:547`); в `shell_parallel` runCatching оборачивает отмену в «результат» для модели. «Стоп» во время сжатия игнорируется.

### Low

#### BUG-CORE-013 · `TaskQueue.pruneTerminal` ломает цепочки зависимостей
- **Где:** `TaskQueue.kt:569-582,740-743` · `referenced` считается только от нетерминальных задач: цепочка A(done) ← B(done) ← C(queued) — A удаляется; затем `requeue(B)` мгновенно валится с `DEPENDENCY_FAILED`, хотя A была выполнена.

#### BUG-CORE-014 · Исключение из listener `TaskQueue` под lock оставляет задачу вечно в RUNNING
- **Где:** `TaskQueue.kt:686-707` · `emit(TaskStarted)` до `runner.start(...)`; бросок в UI-слушателе → задача в RUNNING с инкрементом попыток, runner не запущен, слот параллелизма занят навсегда.

#### BUG-CORE-015 · `ConversationStore` молча обрезает длинные ответы при сохранении
- **Где:** `ConversationStore.kt:20,172-174` · `MAX_TEXT = 4000`, `part.text.take(MAX_TEXT)` без маркера: финальный ответ на 6000 символов после перезапуска обрезан посреди слова.

#### BUG-CORE-016 · `ui_dump` сообщает об успехе при неудачной записи и может уронить run
- **Где:** `AgentCore.kt:1254-1296` · `ok = xml.isNotBlank()` не зависит от `written`; fallback-запись не обёрнута в try — исключение завершает run ошибкой вместо tool-ошибки; в ветке `srv == null` модель получает «written to …» при фактически не записанном файле (читает stale-дамп прошлого раза).

#### BUG-CORE-017 · Парсеры хрупки к обрамляющему тексту и спецсимволам
- **Где:** `ToolCallParser.kt:17-24,38-40,126-137`; `ToolProtocol.kt:104-115` · JSON берётся от первого `{` до последнего `}` (преамбула с примером ломает парс); DSML-значение режется на первом `<` (`test a < b` усекается); `decodeScalar` превращает `"0123"` в число 123; `validate` для tap/swipe не проверяет числовой тип — `{"x":"abc"}` проходит и превращается в тап по `(0,10)`.

---

## Верификация, круг 2: Python / connector / infra (critical+high)

Адверсариальный перепроверяющий сабагент перечитал код и вызывающих; вердикты:

- **BUG-PY-001 — CONFIRMED.** `run_shell` в PCADB идёт мимо adb (`src/env_pcadb.py:36-44`), схема инструмента обещает «on the device» (`src/tools.py:131-132`), вызывающий — `Executor.shell` (`src/executor.py:219`). В Termux хост = устройство, там семантика соблюдается.
- **BUG-PY-002 — CONFIRMED** (исполнением: `ls /; echo pwned`, `find /sdcard -delete` → allowed в strict). Сужение: вторая часть цепочки ловится, только если сама попадает в forbidden-списки (`guard.py:168-174`).
- **BUG-PY-003 — PARTIAL.** Дефект API guard'а реален (нет валидации regex, custom раньше forbidden), но в штатном CLI недостижим: `load_rules_file`/`add_custom_rule` в проде не вызываются (только тесты), LLM их вызвать не может, понижение уровня — осознанная семантика, закреплённая тестами; `PatternError` ловится в planner (`planner.py:204-213`) и превращается в consecutive_errors, процесс не падает. Не LLM-уязвимость, а API-дефект.
- **BUG-PY-004 — CONFIRMED с сужением.** Атакуемы tap/swipe/long_press/launch_app (`executor.py:89,111,128,177-184`); `press_key` безопасен (KEYCODE_MAP), `input_text` экранируется, `env_pcadb.py:81` (`file_exists`) из LLM-пути не вызывается. Тест `test_execute_invalid_type` — не защита: MockEnvironment просто не знает команду.
- **BUG-PY-005 — CONFIRMED, усилен.** Плюс `_observe` в planner синхронинен (dump до 30 с); watchdog в штатном CLI вообще не подключён (`main.py:49,76` передают None).
- **BUG-PY-019 — CONFIRMED.** Других вызывающих `update_screenshot` в репозитории нет, vision-ветки мертвы полностью.
- **BUG-PY-020 — PARTIAL.** Ядро верно (нет timeout нигде, ретраи 3×3=9), но цифра «SDK-дефолт ~600 с» из кода не следует и не одинакова для всех пяти клиентов (Gemini сконфигурирован иначе).
- **BUG-CON-001 — PARTIAL.** Криптографической аутентификации хоста нет (plaintext-секреты, нет HMAC, пустой deviceId пропускается, скоупы/expiresAt от хоста) — противоречит AGENTS.md, но триггер уже́: соединение исходящее на сконфигурированный URL, `validatedUrl` требует wss (ws — только loopback в release, `ConnectorService.kt:869-910`), нужна живая candidate-сессия и тот же сокет, а `shell.exec`/`app.launch` дополнительно гейтятся локальным approve и тогглами allowShell/allowInput.
- **BUG-CON-002 — CONFIRMED.** Гарантированно падает на устройстве; REPL-ветка `key` даже не делает snapshot.
- **BUG-CON-003 — CONFIRMED.** Смягчение по составу: shell в connector — allowlist read-only команд, произвольных нет.
- **BUG-INF-001 — CONFIRMED.** Ассеты argp/pcre2 поставляются для обеих ABI, в notices отсутствуют полностью.
- **BUG-INF-002 — PARTIAL.** «Только маркеры» — преувеличение (скрипт сравнивает LICENSE/NOTICE с корневыми, ловит BOM/пустоту, `:58-71`), но для THIRD_PARTY_NOTICES проверка сводится к маркерам без argp/pcre2 и без сверки версий — пропуск BUG-INF-001 и бамп зависимости проходят зелёно.

---

## Верификация, круг 2: Android (critical+high)

- **BUG-AND-001 — CONFIRMED.** Второй фильтр отсутствует: все вызывающие (`ActionExecutor.kt:792,1004,1161`) используют только этот `isBlocked`; `normCmd` снимает кавычки/бэкслеш, но не `${IFS}`.
- **BUG-AND-002 — CONFIRMED, усилен.** `openInternal/createNewInternal` даже сбрасывают `compacting=false` — флаг вообще не защищает от смены чата во время компакции.
- **BUG-LLM-001 — CONFIRMED.** Пустой случай закрыт отдельно (`LlmApi.kt:959-966`); триггер — первый/последний ход `model` после компакции.
- **BUG-LLM-002 — CONFIRMED.** Тот же паттерн в стриме (`:523-525`); внешний catch ловит только stream/reasoning/empty-отказы.
- **BUG-LLM-003 — PARTIAL.** Пустой контент ретраится (`:624-638`), поэтому баг уже́: обрыв с **непустым** усечённым контентом принимается как полный ответ.
- **BUG-UI-001 — CONFIRMED.** Чтение поля защищено (`V4Theme.kt:468,690`), создание — тоже (`:634-635`), но поле и безусловное присваивание (`:406,649`) — нет; `V4GlassSlot` создаётся безусловно (`:631`).
- **BUG-UI-002 — CONFIRMED.** `configChanges` в манифесте отсутствует (grep по проекту пуст).
- **BUG-DEB-001 — CONFIRMED (только root-ветка).** Shizuku-ветка таймаут передаёт корректно (`PrivilegeBridge.kt:197-199`), root — нет.
- **BUG-DEB-002 — CONFIRMED.** Интерпретаторы (`sh -c`, `eval`, `xargs`) в deny-list отсутствуют; требует включённых привилегий — это штатный guest-путь, а не недостижимость.
- **BUG-DEB-003 — CONFIRMED.** `killTree` существует и используется в ShellJobs/ShellSessions, но в DebianRuntime не вызывается ни разу.
- **BUG-DEB-004 — CONFIRMED.** Смягчение: кэшированный валидный тарбол переиспользуется (`DebianManager.kt:266-275`); без него триггер полный.
- **BUG-DEB-005 — CONFIRMED.** Скоуп: только hardlink-исполняемые файлы.
- **BUG-DEB-006 — CONFIRMED.** Копирование только при разной длине (`ProotCommand.kt:192`); при равной — молча пропускается.
- **BUG-A11Y-001 — CONFIRMED.** Прямое чтение обоих предикатов: summary включает hint (`:185-186`), поиск — нет (`:362-363,367`).
- **BUG-A11Y-002 — CONFIRMED.** Проверки `isActive` перед `api=tess`/`Ready` нет; `close()` рециклит текущий (null) api.
- **BUG-A11Y-003 — PARTIAL.** `VoiceSession` один переиспользуемый, в новой сессии состояние снова LISTENING — устаревший колбэк убьёт новую, но нужна доставка колбэка после cancel старого распознавателя (зависит от платформы).
- **BUG-TOOL-001 — PARTIAL.** Финальная проверка редиректа есть (`WebTools.kt:325-328`), но запрос уже выполнен, а финальный хост-имя/`fd00::1` она тоже не ловит. Литеральный приватный IP в конце редиректа контент не отдаёт (но хоп к нему уже сделан).
- **BUG-TOOL-002 — CONFIRMED, усилен.** Два места полного декодирования: `VisionTools.kt:51-55` и `AgentCore.kt:1405-1413`.
- **BUG-TOOL-003 — PARTIAL.** «Всегда NO_HANDLER» неверно: звонилки/SMS с MAIN/LAUNCHER видимы пакетной видимостью и resolve может сработать. Уже: обработчики без launcher-активности ложно получают NO_HANDLER.
- **BUG-MCP-001 — CONFIRMED.** Повтор в общем `post()` без различения метода; внешней retry-обёртки в `McpManager.callTool` нет.
- **BUG-MCP-002 — CONFIRMED.** `followRedirects` не отключается ни в `defaultHttpClient()`, ни в `clientFor()`.
- **BUG-MCP-003 — CONFIRMED.** `SUPPORTED_VERSIONS` — только объявление (grep).
- **BUG-MCP-004 — CONFIRMED.** Пути ответа на серверные запросы не существует как такового.

Итог по high/critical обоих верификаторов: **опровергнутых нет**; часть сужена до PARTIAL (9 из 34), остальные подтверждены полностью.

---

## Верификация, круг 3: батч medium/low

- **CONFIRMED (полностью):** BUG-AND-003, BUG-AND-004, BUG-AND-005, BUG-AND-008, BUG-AND-011, BUG-LLM-004, BUG-LLM-008, BUG-LLM-009, BUG-LLM-012, BUG-LLM-013, BUG-CORE-001, BUG-CORE-002, BUG-CORE-005, BUG-CORE-008, BUG-CORE-009, BUG-DEB-007, BUG-DEB-008, BUG-DEB-010, BUG-DEB-015, BUG-TOOL-004, BUG-TOOL-005, BUG-TOOL-006, BUG-CON-005, BUG-CON-006, BUG-CON-007.
- **PARTIAL:**
  - BUG-AND-006, BUG-AND-007 — логика подтверждена, но модуль `AdaptiveObserver`/`ScreenChangeSampler` пока не подключён в прод (только JVM-тесты; `docs/TODO.md:10,24`) → нулевой runtime-эффект сейчас.
  - BUG-LLM-010 — неатомарный `refreshing` и общий `.tmp` реальны, но единственный вызывающий `init()` идёт из `LldroidApp.onCreate` однократно в одном потоке.
  - BUG-CORE-012 — отмена подавляется с побочными эффектами, но следующий `ensureActive()`/suspend вернёт отмену; `ContextCompactor.summarize` возвращает null; `runCatching` в `shell_parallel` оборачивает не-suspend вызов.

Итого по верификации: из 50 проверенных critical/high/medium/low опровергнутых нет; сужены до PARTIAL — 13 (в т.ч. 2 с нулевым runtime-эффектом).

---

## Круг 3: кросс-контрактные находки (протоколы / настройки)

### Medium

#### BUG-XC-001 · Экран API меняет активного провайдера сразу при выборе, без «Сохранить»
- **Где:** `ui/v4/V4Screens.kt:324-326` vs `399-415` (и `ProviderDialog.kt:233-237`)
- **Суть:** `selectProvider()` пишет `SettingsManager.providerId = next.id` немедленно; кнопка «Сохранить» сохраняет только ключ/модель. В `ProviderDialog` активный провайдер меняется только после валидации и сохранения.
- **Триггер:** Настройки → API → тапнуть другого провайдера → «Назад» без сохранения → `llm_provider` уже переписан, ключ/модель не введены → чат падает с «ключ не задан»/пустой моделью.
- **Фикс:** персистить `providerId` только в обработчике «Сохранить» (или откатывать при уходе), как в `ProviderDialog`.

### Low

#### BUG-XC-002 · Ошибочные фреймы `-32700`/`-32600` в коннекторе нарушают схему LACP (`error.data` отсутствует)
- **Где:** `connector/ConnectorService.kt:130-134,155-160` vs `connector/protocol/lacp-0.1.schema.json:44-62`; `client.py:709-711`
- **Суть:** Android шлёт `error:{code,message}` без обязательного `data:{code,retryable}`; Python классифицирует как `INTERNAL` вместо `PARSE_ERROR`/`INVALID_REQUEST`. **Фикс:** через `ConnectorErrors.toJson(...)` + контрактный тест реальных ответов.

#### BUG-XC-003 · Android не проверяет `required`/лимиты LACP-схемы для ряда параметров
- **Где:** `ConnectorSession.kt:59-65,237-239,286-288,350` vs `lacp-0.1.methods.json:99-109,194-204`, `lacp-0.1.schema.json:93-103`
- **Суть:** `helloResult` не проверяет `nonce` length 16..256 и `clientVersion`; `inputText` без обязательного `text` вводит пустую строку и отвечает `ok`; `uiSnapshot.maxNodes` 0/5000 молча `coerceIn`; `inputTap/Swipe` без координат дают `INVALID_COORDINATES` вместо `INVALID_PARAMS`. **Фикс:** явные проверки `has(...)`, длины и диапазонов (или общий валидатор по JSON Schema).

#### BUG-XC-004 · `removeCustomProvider` не удаляет слот `token_ratio_<id>`
- **Где:** `SettingsManager.kt:19,511-520` vs `431-452` · Осиротевшая запись `token_ratio_<id>` остаётся; при импорте/восстановлении того же id старый коэффициент применится к новому провайдеру. **Фикс:** `.remove(KEY_TOKEN_RATIO_PREFIX + id)`.

> Чистые области проверки: остальной протокол LACP (методы/поля/enum/коды ошибок/формы Result совпадают на обеих сторонах), MCP client↔server (новых несоответствий нет), остальные ключи `SettingsManager` и миграции согласованы.

## Круг 3: кросс-контрактные находки (инструменты / локализация / манифест)

### Medium

#### BUG-XC-005 · `request_permission(kind="write_settings")` отклоняется валидатором, хотя brightness сам требует этот kind
- **Где:** `SystemTools.kt:153-157` и `DeviceTools.kt:61-64` (поддерживают `write_settings`) vs `ToolProtocol.kt:226-229` (allowlist без `write_settings`) и `AgentCore.kt:146` (промпт без него); при этом `AgentCore.kt:1306` сообщает агенту `write_settings: ...`.
- **Триггер:** `system(kind=brightness)` без разрешения → агент просит `request_permission(kind=write_settings)` → `INVALID_PARAMS` до обработчика.
- **Фикс:** добавить `write_settings` в валидатор и описание инструмента (или убрать требование `WRITE_SETTINGS`).

#### BUG-XC-006 · Android 10 (API 29): `check_permission` всегда рапортует `files: true`, хотя runtime-разрешение никогда не запрашивается
- **Где:** `AgentCore.kt:1309-1314` (`if (SDK_INT >= 30) isExternalStorageManager() else true`) vs `AndroidManifest.xml:11-12` (`WRITE_EXTERNAL_STORAGE maxSdkVersion=32`) и `MainActivity.kt:31-36` (запрашивается только `POST_NOTIFICATIONS`); `DeviceTools.kt:43-54` на API <30 открывает детали настроек, не runtime-диалог.
- **Триггер:** Android 10, чистая установка → `files: true`, агент считает доступ выданным → `file_write/file_list` падают с `EACCES`. **Фикс:** `checkSelfPermission(WRITE_EXTERNAL_STORAGE)` для API <30 и реальный запрос/честное «не выдано».

### Low

#### BUG-XC-007 · В английском UI остаются русские подписи уровней рассуждения и кнопок сворачивания шагов
- **Где:** `ReasoningLevel.kt:41-47,70` (`"Вкл"`, `"Минимум"`, `"Очень высокий"`, `"Максимум"`) через `V4Sheets.kt:356` и `V4ChatScreen.kt:1094`; `TaskProgressCard.kt:214-216` (`"Свернуть шаги"/"Развернуть шаги"`); в `Localization.kt` EN-map (`:117-651`) эти 6 ключей отсутствуют, `AppText.t` возвращает RU-fallback. **Фикс:** добавить 6 пар в EN. (Не дубль BUG-UI-005 — там pluralRu/«Shell-права».) Плейсхолдеры `{n}` между RU/EN в остальном совпадают.

#### BUG-XC-008 · `overlay` в `check_permission/request_permission` ссылается на неиспользуемое `SYSTEM_ALERT_WINDOW`
- **Где:** `AgentCore.kt:1305`, `DeviceTools.kt:57-60`, `AgentCore.kt:146` — проверяют/просят `Settings.canDrawOverlays()`, но в `AndroidManifest.xml:5-17` нет `SYSTEM_ALERT_WINDOW` и он не нужен: оба оверлея идут через `TYPE_ACCESSIBILITY_OVERLAY` (`ScreenAnnotationOverlay.kt:303`, `LldroidAccessibilityService.kt:869`).
- **Триггер:** accessibility включена, пузырь/аннотации работают, но `overlay: false` → агент просит бесполезное разрешение. **Фикс:** проверять реальное состояние (`LldroidAccessibilityService.instance != null`/isShowing) и убрать `overlay` из permission-grant.

> Чистые области: описания/ключи параметров всех tool-схем (`tap/swipe/drag/long_press/input_text/scroll/press_key/file_*/web_*/see_*/shell_*/MCP`) совпадают с разбором; `.env.example` ↔ `config.py` ↔ README совпадают (14 ключей); `pytest tests/ -q` → 147 passed, как заявлено в README.

---

## Круг 3: свежий поиск (новые находки вне круга 1)

### Medium

#### BUG-R3-001 · Кэш ответов коннектора сохраняет retryable-ошибки (`TIMEOUT`/`CANCELLED`)
- **Где:** `connector/ConnectorService.kt:521-527,675-707` · `failRequest` → `cacheAndSend` → `responseCache.put`. Хост шлёт `input.tap id=7`, падает по `TIMEOUT`/отменён — ответ с `retryable=true` в кэше под `input.tap:7`; повтор того же id мгновенно возвращает закэшированный `TIMEOUT`/`CANCELLED`, действие никогда не выполняется до переподключения. **Фикс:** не кэшировать retryable-ошибки, удалять ключ при ошибке.

#### BUG-R3-002 · Гонка `connect()`: старый сокет инвалидируется после `cancel`, но до смены generation
- **Где:** `connector/ConnectorService.kt:314-321,733-766` · `previous?.cancel()` до `socketGeneration.incrementAndGet()`; `onDisconnected` проверяет только generation и обнуляет `webSocket`/`session`, планирует reconnect. Старый колбэк успевает пройти проверку → обнуляет уже новое соединение и позже рвёт здоровое. **Фикс:** увеличивать generation до `cancel()`, проверять идентичность `disconnected === webSocket`, сбрасывать `reconnectJob`.

#### BUG-R3-003 · Гонка ротации токена с event-polling: события пропадают или сокет закрывается `4003`
- **Где:** `connector/ConnectorService.kt:464-486,785-843` · В `handleAuthenticated` при ротации `storeToken(...)` (увеличивает `tokenVersion`) идёт до `markAuthorized()`/`onTokenUpdated()`. Polling-цикл в окне видит `isCurrent()==false` и выходит; затем сокет закрывается как unauthorized, либо eventJob завершается навсегда — `event.foregroundAppChanged/screenChanged/permissionChanged` больше не отправляются. **Фикс:** обновлять версию сессии до публикации токена/атомарно, не рвать polling при ротации.

#### BUG-R3-004 · Redaction не ловит camelCase viewId → OTP/2FA-значения утекают в `ui.snapshot`
- **Где:** `connector/ConnectorRedaction.kt:70-101` · `normalize` даёт `com bank id otpedittext`; `matches` требует границы слова → фраза `otp` не выделена; numeric-ветка не находит OTP-фразу, `maxTextLength=-1` → `isSensitive=false`, значение уходит хосту. Тест `ConnectorRedactionTest` проверяет только snake_case. **Фикс:** разбивать camelCase/PascalCase на токены, добавить тесты на `otpEditText`/`etPassword`.

#### BUG-R3-005 · Benign-фраза перекрывает явную OTP-фразу в числовом поле
- **Где:** `connector/ConnectorRedaction.kt:84-87` · `BENIGN_NUMERIC_PHRASES` (`phone`, `number`) проверяется раньше OTP: поле `hintText="Enter phone verification code"` → `false`, хотя есть `verification`/`code`; значение не редактируется. **Фикс:** сначала явные OTP-фразы, benign — только если их нет.

#### BUG-R3-006 · `ConnectorShell` разрешает `logcat -f` — запись файлов в «read-only» allowlist
- **Где:** `connector/ConnectorShell.kt:134-137,141-150` · Проверяется только наличие `-d/-t`, флаг `-f <path>` не запрещён: `logcat -d -t 1 -f shared_prefs/lldroid_prefs.xml` проходит validate и выполняется с UID приложения, перезаписывая приватный файл. Отличается от BUG-CON-009 (там обрезанный показ). **Фикс:** запретить `-f/-r/-n` и другие пишущие опции, валидировать аргументы по белому списку.

#### BUG-R3-010 · `TaskProgressReducer` теряет `failed=true` без ACTIVE-шага — проваленный run выглядит успешным
- **Где:** `TaskProgress.kt:398-426`; `TaskProgressCard.kt:106-111`; `TaskProgressTest.kt:303-330` · В `RunFinished` при `!hasActive` `steps` не меняются, `failed` не сохраняется; карточка показывает «Задача выполнена» при `allDone` или «Выполняю задачу» при pending, крестик скрыт. Тест не покрывает failed без ACTIVE. **Фикс:** хранить флаг failed/stopped в `TaskProgress`, использовать в заголовке/цвете.

### Low

#### BUG-R3-007 · `ConnectorBackoff`: жёсткий предел экспоненты 5 не даёт расти до `maxMs`
- **Где:** `connector/ConnectorBackoff.kt:13-16` · `min(maxMs, baseMs shl attempt.coerceAtMost(5))` — при base=1000/max=120000 потолок 32000. **Фикс:** считать attempt от `maxMs/baseMs` с защитой от переполнения.

#### BUG-R3-008 · `ConnectorResponseCache`: LRU не реализован + `put` при oversize оставляет старую запись
- **Где:** `connector/ConnectorResponseCache.kt:3,19,22-30`; `ConnectorResponseCacheTest.kt:8-17` · `LinkedHashMap` без `accessOrder=true`, `get` не обновляет порядок; `put` при `bytes > maxBytes` не делает `remove(key)` — старый меньший ответ остаётся и отдаётся. Тест закрепляет не-LRU порядок. **Фикс:** `LinkedHashMap(accessOrder=true)`, удалять ключ до проверки размера.

#### BUG-R3-009 · `ConnectorAudit`: ошибка ротации игнорируется → безграничный рост лог-файла
- **Где:** `connector/ConnectorAudit.kt:85-90` · `delete()/renameTo()` без проверки результата; при неудаче файл >1 МБ растёт неограниченно. **Фикс:** проверять результат, усекать/создавать новый файл, логировать ошибку.

#### BUG-R3-011 · `ChatOrganization.deserialize`: переполнение `version` принимает чужую версию как `STATE_VERSION`
- **Где:** `ChatOrganization.kt:1024-1035` · `{"version":4294967297}` → `toLong().toInt() == 1` → документ чужой версии молча принимается. **Фикс:** сравнивать Long до приведения к Int.

#### BUG-R3-012 · `OverlayBubble`: `ACTION_CANCEL` не завершает drag — позиция не снапится/не сохраняется
- **Где:** `OverlayBubble.kt:238-243`; `LldroidAccessibilityService.kt:920-947` · В `ACTION_CANCEL` только `pressed=false; dragging=false`; `onDragEnd()` не вызывается — пузырь остаётся в произвольной точке, `bubbleX/Y` не обновляются. **Фикс:** вызывать `onDragEnd()` при отмене drag.

#### BUG-R3-013 · `LlmReasoning`: OpenAI `content`-массив и `summary`-части склеиваются без разделителя
- **Где:** `LlmReasoning.kt:71-89,102-112` · `"Hello"+"World"` → `"HelloWorld"`; summary `firstsecond`. Отличается от BUG-AND-018 (строки `:130,164` Claude/Gemini). Тест проверяет `contains`, не точное значение. **Фикс:** разделитель между частями.

#### BUG-R3-014 · `CodeHighlighter`: `lowercase()` без `Locale.ROOT` ломает подсветку в турецкой локали
- **Где:** `CodeHighlighter.kt:227,330` · `KOTLIN`→`kotlın`, `IF/IN/IS` не находятся в keywords при `tr-TR`. **Фикс:** `lowercase(Locale.ROOT)` + тест с откатом локали.

#### BUG-R3-015 · `ConnectorShell.exec`: неверные флаги усечения при таймауте
- **Где:** `connector/ConnectorShell.kt:179-202` · При таймауте stdout обрезан `.take(maxChars)`, но `stdoutTruncated` может быть false; stderr всегда `true`, даже пустой. Аналогично BUG-AND-017. **Фикс:** фактическое усечение по длине.

#### BUG-R3-016 · Мёртвая политика `ConnectorPolicy.validateShellCommand` + тест создаёт ложную уверенность
- **Где:** `connector/ConnectorPolicy.kt:5-19,23-36`; `ConnectorPolicyTest.kt:10-25`; реальный путь `ConnectorSession.kt:451-463` · Метод вызывается только из теста; `ConnectorSession.shellExec` использует `ConnectorShell.*`. При этом сам `SHELL_DENY` содержит тот же дефект, что BUG-AND-001 (`rm -rf /storage/...` не блокируется). **Фикс:** подключить (с исправленным regex) или удалить мёртвый метод и тест.

#### BUG-R3-017 · Python-тест `test_guard_blocks_red_action` зависит от stdin pytest и проходит не по назначению
- **Где:** `tests/test_planner.py:226-249`; `src/guard.py:107-119`; `src/planner.py:204-213` · Под pytest `input()` бросает `OSError` — `request_user_confirmation` ловит только `EOFError/KeyboardInterrupt`; исключение уходит в общий catch planner → тест зелёный даже без проверки блокировки. С `pytest -s` (EOF) тест падает (`denied`). Тест не проверяет, что `reboot` не попал в `Executor`. **Фикс:** ловить `OSError` в guard как отказ; в тесте мокать `request_user_confirmation` и явно проверять `denied`.

#### BUG-R3-018 · MCP UI: после ошибки переподключения показываются старые `tools`/`init`
- **Где:** `mcp/client/McpManager.kt:69-95`; `mcp/client/McpUiModels.kt:61-91` · При ошибке `connect()` обновляются статус/error, но `init`/`tools` не очищаются → UI показывает старые инструменты, счётчики `allowedTools/totalTools` и `serverInstructions` от прошлой сессии. **Фикс:** очищать при CONNECTING/ERROR, отдавать tools только при READY.

---

## Итог аудита

- **200 находок круга 1** + **4 кросс-контрактные (BUG-XC-001..004, 005..008 = 8)** + **18 находок круга 3 (BUG-R3-001..018)** = **226 записей**.
- **Верифицировано адверсариально:** все critical/high (34 шт.) и 30 medium/low. Опровергнутых нет; 13 сужены до PARTIAL (указаны в разделах верификации).
- **Самые критичные к исправлению в первую очередь:**
  1. `BUG-CORE-001` — бесконечный цикл платных LLM-запросов при «безлимите».
  2. `BUG-UI-001` — краш на Android 10–12 при входе в чат.
  3. `BUG-PY-001` — `run_shell` в PCADB исполняет команды на ПК оператора.
  4. `BUG-PY-002` / `BUG-DEB-002` / `BUG-AND-001` — обходы safety/deny-list.
  5. `BUG-CORE-002` — секрет `ask_user(secret=true)` в открытом виде в `run_checkpoint.json`.
  6. `BUG-AND-002` — компакция контекста портит другой чат.
  7. `BUG-CON-001`/`BUG-CON-002` — нет аутентификации хоста и сломан `input.key`.
  8. `BUG-CORE-003` — run не прерывается при потере Accessibility.
  9. `BUG-DEB-003`/`BUG-DEB-004` — осиротевшие процессы Debian и потеря среды при переустановке.
  10. `BUG-CON-003` — отмена shell не убивает процесс.

> Замечание: рабочее дерево на момент аудита грязное (незакоммиченные `AgentCore.kt`, `ConversationStore.kt`, `Localization.kt`, `V4Theme.kt`, `AndroidManifest.xml`); аудит проведён по текущему on-disk содержимому, файлы не изменялись.
