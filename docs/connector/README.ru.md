# Коннектор LLDroid для внешних агентов

Коннектор превращает LLDroid в исполнителя команд для любого внешнего агента:
оркестратор подключается к устройству по WebSocket, получает структурированный
снимок экрана и управляет им через JSON-RPC 2.0. Планирование, LLM и API-ключи
остаются на стороне внешнего агента.

```text
Внешний агент
      |
      | Python SDK / CLI
      v
ConnectorHost (reference SDK)  <--- исходящий WSS ---  LLDroid на телефоне
      |                                                   |
      +--- ui.snapshot / screen.capture                   +--- AccessibilityService
      +--- input.* / app.*                                +--- ActionExecutor
      +--- shell.exec (по разрешению)                     +--- локальная политика и аудит
```

Устройство само открывает исходящее соединение на адрес, указанный пользователем,
поэтому коннектор работает за NAT и не требует входящих портов на телефоне.

## Что входит в v1

- Foreground-сервис на Android с постоянным уведомлением и локальной остановкой.
- Pairing по одноразовому коду: хост проверяет код и `deviceId`, выпускает
  scoped-токен; устройство хранит его в Android Keystore, хост — только hash.
- JSON-RPC 2.0 поверх WSS, обработка ошибок и событий.
- Структурированный `ui.snapshot` с редактированием password/OTP/2FA полей и
  исключением SystemUI/шторки уведомлений.
- Скриншоты как артефакты с SHA-256 и чтением по чанкам (TTL 5 минут, 24 MiB).
- Tap, long press, swipe, ввод текста, системные клавиши.
- Запуск приложений и текущий foreground package.
- `shell.exec` с отдельным разрешением, без root/Shizuku: argv-allowlist
  read-only команд, без `sh -c`, подтверждение на каждый вызов.
- Аудит действий с редактированием секретных параметров.
- Python SDK (host adapter), CLI и тесты с mock-устройством.

## Быстрый старт

### 1. Android

1. Соберите и установите APK (см. корневой README).
2. Включите службу доступности LLDroid.
3. Откройте меню → Настройки → Коннектор.
4. Укажите адрес хоста:
   - `wss://host.example/connector` для TLS-хоста;
   - `ws://127.0.0.1:8765` для локальной отладки через `adb reverse`.
5. Включите «Разрешить управление» (для `input.*` и `app.launch`).
6. При необходимости включите «Разрешить shell».
7. Нажмите «Новый код» и включите коннектор.

### 2. Хост

```bash
cd connector/python
python -m venv .venv
.venv/Scripts/activate            # Windows
# source .venv/bin/activate       # Linux / macOS
pip install -e .

# Сопряжение (код с телефона)
lldroid-connector pair --port 8765 --pairing-code 123456 \
  --scopes read,input,shell --token-ttl-hours 24

# Проверка
lldroid-connector probe --port 8765
```

По умолчанию токен read-only; `--scopes` добавляет `input`/`shell`,
`--token-ttl-hours` задаёт TTL.

Токен сохраняется в `~/.lldroid/connector.json` с правами `0600`.
Дальше код не нужен: хост предъявляет токен при каждом подключении.

### 3. Локальная отладка по USB

```bash
adb reverse tcp:8765 tcp:8765
lldroid-connector serve --bind 127.0.0.1 --port 8765
```

В настройках телефона укажите `ws://127.0.0.1:8765`. Cleartext разрешён только
для localhost; для удалённого хоста используйте `wss://`.

## Методы

| Метод | Назначение |
|-------|------------|
| `connector.hello` | Handshake, pairing или проверка токена |
| `connector.ping` | Проверка соединения и uptime |
| `connector.getCapabilities` | Повторный запрос возможностей |
| `connector.cancel` | Отменить выполняющуюся команду по `requestId` |
| `connector.stop` | Завершить сессию |
| `device.info` | Модель, Android, экран, блокировка, версия приложения |
| `accessibility.status` | Доступность службы и разрешений |
| `ui.snapshot` | Структурированное дерево интерфейса |
| `screen.capture` | PNG-скриншот как артефакт |
| `input.tap` | Тап по координатам |
| `input.longPress` | Долгое нажатие |
| `input.swipe` | Свайп |
| `input.text` | Ввод текста |
| `input.key` | BACK / HOME / ENTER / RECENTS |
| `app.launch` | Запуск приложения по package name |
| `app.current` | Текущий foreground package |
| `shell.exec` | Shell без root (по разрешению) |
| `artifact.read` | Чтение артефакта по чанкам |

Подробные параметры, результаты и коды ошибок —
[protocol.md](protocol.md).

## Безопасность

- Pairing-код одноразовый, действует 5 минут; хост проверяет код и `deviceId`
  до выдачи токена.
- Токен выпускает хост: TTL 24 часа (настраивается), scope по умолчанию `read`;
  `input`/`shell` включаются явно. Устройство хранит токен в Android Keystore,
  хост — только SHA-256 hash и коммитит его после ACK от устройства.
- Хост присылает только `nonce`; pairing code и токен идут от устройства.
  Неудачные handshake rate-limited и закрываются сразу.
- По умолчанию хост слушает `127.0.0.1`; вне loopback обязателен TLS.
  `Origin` проверяется по allowlist.
- TLS-сертификат хоста проверяется системным trust store.
- `input.*` и `shell.exec` включаются отдельно; shell по умолчанию выключен.
- `shell.exec` и `app.launch` требуют локального подтверждения в уведомлении
  или диалоге: «Разрешить», «На 5 минут», «Запретить». Для shell кнопки
  «На 5 минут» нет — подтверждение на каждый вызов.
- Shell всегда работает от UID приложения: без `su`, Shizuku и записи в систему;
  argv-allowlist read-only команд, без `sh -c`, quotes/IFS/`$()` не исполняются.
- `ui.snapshot`, `screen.capture` и `shell.exec` при заблокированном экране
  возвращают `DEVICE_LOCKED`, если не включено «Разрешить при заблокированном
  экране» (по умолчанию выключено).
- Снимок живёт 1500 мс; после input/shell нужен новый `ui.snapshot`.
- Password/OTP/2FA поля редактируются; SystemUI/шторка не попадают в снимок.
- 5 неудачных hello/auth за 5 минут — lockout на 5 минут; истёкший токен
  закрывает соединение.
- Одна команда выполняется за раз; параллельные получают `BUSY` и могут быть
  отменены через `connector.cancel`.
- Все действия пишутся в аудит; текст, команды, токены и решения по
  подтверждениям не раскрывают секретов.
- Локальная остановка в уведомлении немедленно закрывает сессию и отменяет
  текущую команду.

Подробнее — [security.md](security.md). Pairing — [pairing.md](pairing.md).

## Ограничения v1

- Нет MCP-адаптера (планируется отдельным слоем).
- Нет облачного pairing-сервиса: хост запускает пользователь.
- Один активный агент на устройство.
- Нет root/Shizuku shell через коннектор.
- Нет автоматической установки APK и полного file manager.
- `input.key ENTER` реализован через дописывание перевода строки в focused
  editable-узел; в некоторых приложениях он не отправляет форму.

## Тесты

```bash
pytest connector/python/tests -q
ruff check connector/python
mypy connector/python/lldroid_connector
```

52 integration/contract-теста с mock-устройством: no-secret first frame,
неверный pairing, token poisoning, expiry, rotation, ACK durability и
pending-token grace, read-only scopes, concurrent handshake, Origin/TLS,
CLI redaction, host-issued token round-trip, event-handler
reentrancy/self-close/blocked-handler cancellation, timeout/cancelled-request
cancel, request-id collision/reuse, `BUSY`, отмена, устаревший snapshot,
превышение размера артефакта, reconnect, per-method jsonschema и artifact
id/offset/eof/sha strictness.
