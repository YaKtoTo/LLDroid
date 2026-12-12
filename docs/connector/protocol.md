# LACP 0.1 — протокол коннектора LLDroid

Транспорт — WebSocket Secure и JSON-RPC 2.0. Один JSON-объект на текстовый
frame. Бинарные frame не используются. Максимальный размер frame — 4 MiB.

Схема сообщений: [`connector/protocol/lacp-0.1.schema.json`](../../connector/protocol/lacp-0.1.schema.json).
Per-method params/result: [`connector/protocol/lacp-0.1.methods.json`](../../connector/protocol/lacp-0.1.methods.json).
Примеры: [`connector/protocol/examples/`](../../connector/protocol/examples/).
Контрактные тесты (`jsonschema`) гоняются в CI:
`connector/python/tests/test_protocol_contract.py`.

## Направление соединения

Android-устройство открывает исходящее соединение на адрес хоста. Хост является
WebSocket-сервером и JSON-RPC-клиентом: он отправляет `connector.hello` и
команды, устройство отвечает. События устройство отправляет как JSON-RPC
notifications.

## Handshake

Handshake — challenge-response. Хост **не отправляет** pairing code или device
token: любой, кто подключился к порту, не должен получить секрет.

1. Хост отправляет одноразовый `nonce` (живёт 10 секунд):

```json
{
  "jsonrpc": "2.0",
  "id": "hello-1",
  "method": "connector.hello",
  "params": {
    "protocolVersion": "0.1",
    "clientName": "example-agent",
    "clientVersion": "1.0.0",
    "nonce": "<handshake-nonce>"
  }
}
```

2. Устройство отвечает своим `nonce` и `auth`:

```json
{
  "jsonrpc": "2.0",
  "id": "hello-1",
  "result": {
    "protocolVersion": "0.1",
    "deviceId": "00000000-0000-4000-8000-000000000000",
    "deviceName": "Example device",
    "capabilities": ["ui.snapshot", "screen.capture", "input.tap"],
    "permissions": ["accessibility.read", "accessibility.actions"],
    "limits": {
      "maxFrameBytes": 4194304,
      "maxScreenshotBytes": 8388608,
      "requestTimeoutMs": 60000
    },
    "nonce": "<handshake-nonce>",
    "auth": {
      "pairingCode": "<pairing-code>"
    }
  }
}
```

На первом подключении в `auth` передаётся `pairingCode`. На следующих —
`deviceToken`, выданный хостом. Если у устройства есть и код, и токен, оно
может передать оба; хост сначала проверяет код.

3. Хост проверяет `nonce`, `protocolVersion`, `deviceId` и `auth`. Только после
   успешной проверки он выдаёт **host-issued** токен и отправляет
   `connector.authenticated` как JSON-RPC **request**:

```json
{
  "jsonrpc": "2.0",
  "id": "auth-1",
  "method": "connector.authenticated",
  "params": {
    "deviceId": "00000000-0000-4000-8000-000000000000",
    "deviceToken": "<device-token>",
    "expiresAt": "2027-01-05T00:00:00Z",
    "scopes": ["read"]
  }
}
```

4. Устройство сохраняет токен и отвечает ACK:

```json
{"jsonrpc": "2.0", "id": "auth-1", "result": {"saved": true}}
```

Только после ACK хост сохраняет hash нового токена и считает pairing успешным.
Если ACK не пришёл, старый токен остаётся действующим, а новый hash не
коммитится. На повторном подключении по токену `deviceToken` в запросе может
отсутствовать; приходит только `expiresAt` и `scopes`. При ротации токена
хост присылает новый `deviceToken` и тоже ждёт ACK.

Свойства:

- токен генерирует хост; устройство хранит его в Android Keystore;
- на хосте хранится только SHA-256 hash токена, не plaintext;
- TTL по умолчанию 24 часа, настраивается; продлевается при активном
  использовании. Scopes по умолчанию `read`; `input`/`shell` включаются явно.
  `read` проверяется на `ui.snapshot`, `screen.capture`, `device.info`,
  `app.current`, `artifact.read`;
- pairing code одноразовый, 5 минут; после успешного pairing хост его очищает;
  на устройстве код хранится зашифрованным (Android Keystore), кнопки копирования
  в clipboard нет; глобальный `FLAG_SECURE` не ставится, чтобы приложение можно
  было скриншотить и демонстрировать;
- хост сохраняет выданный токен как pending до ACK; если ACK потерян, следующий
  hello с этим токеном принимается и pending становится current. При потере ACK
  во время rotation нужен re-pair (documented residual);
- устройство проверяет `expiresAt` на каждом запросе; истёкший/невалидный токен
  даёт `UNAUTHORIZED`, соединение закрывается;
- 5 неудачных hello/auth за 5 минут включают lockout на 5 минут: pairing code
  очищается, соединение закрывается сразу, событие пишется в аудит;
- ошибки аутентификации всегда `UNAUTHORIZED` и не раскрывают, существует ли
  устройство, токен или код; после неудачи соединение закрывается сразу;
- старый hello с `deviceToken`/`pairingCode` в параметрах хоста отклоняется
  с `UNSUPPORTED` — это защита от downgrade.

TLS аутентифицирует хост для устройства. Pairing code/token доказывают хосту,
что устройство — то самое. Хост не считается доверенным только потому, что
устройство к нему подключилось.

Вне loopback хост обязан использовать TLS; по умолчанию bind — `127.0.0.1`.
Origin проверяется по allowlist, если браузер прислал заголовок `Origin`.

## Методы

### connector.ping

Параметры не нужны.

```json
{"time": "2026-11-30T04:27:59Z", "uptimeMs": 123456}
```

### connector.getCapabilities

Повторно возвращает `capabilities`, `permissions` и `limits`.

### connector.stop

Завершает сессию и останавливает коннектор на устройстве. Служба доступности
не отключается.

```json
{"stopped": true}
```

### connector.cancel

Отменяет команду, которая ещё выполняется. `requestId` — JSON-RPC `id`
исходного запроса.

```json
{"requestId": "l-7"}
```

```json
{"cancelled": true, "requestId": "l-7"}
```

Если команда уже завершилась, возвращается `{"cancelled": false}`. Отмена
освобождает устройство: следующая команда может выполняться сразу. Reference
SDK при локальном timeout отправляет `connector.cancel` best-effort, чтобы
устройство не продолжало выполнение после того, как хост уже сдался.
Одновременно на устройстве выполняется только одна команда; остальные
получают `BUSY`. Исключения — `connector.ping`, `connector.getCapabilities`,
`connector.stop` и `connector.cancel`: они доступны во время выполнения
другой команды.

### device.info

```json
{
  "manufacturer": "Xiaomi",
  "model": "2311DRK48G",
  "androidVersion": "16",
  "sdkInt": 36,
  "screenWidth": 1220,
  "screenHeight": 2712,
  "densityDpi": 480,
  "locked": false,
  "deviceName": "Xiaomi 2311DRK48G",
  "appVersion": "0.5.2"
}
```

IMEI, серийный номер, номер телефона и SIM-идентификаторы не возвращаются.

### accessibility.status

```json
{
  "available": true,
  "canRead": true,
  "canAct": true,
  "inputEnabled": true,
  "shellEnabled": false
}
```

### ui.snapshot

Параметры:

| Поле | Тип | По умолчанию | Описание |
|------|-----|--------------|----------|
| `includeInvisible` | bool | false | Включать невидимые узлы |
| `maxNodes` | int | 200 | Лимит узлов (1–1000) |
| `focusedPackage` | string | — | Вернуть дерево только если foreground package совпадает |

Результат:

```json
{
  "snapshotId": 7,
  "capturedAt": "2026-11-30T04:33:15Z",
  "foregroundPackage": "com.android.settings",
  "screen": {"width": 1220, "height": 2712, "rotation": 0, "densityDpi": 480},
  "nodes": [
    {
      "nodeId": "n0",
      "parentId": null,
      "className": "android.widget.FrameLayout",
      "packageName": "com.android.settings",
      "text": "",
      "contentDescription": "",
      "hintText": "",
      "bounds": {"left": 0, "top": 0, "right": 1220, "bottom": 2712},
      "clickable": false,
      "editable": false,
      "focused": false,
      "enabled": true,
      "visible": true,
      "protected": false,
      "depth": 0
    }
  ],
  "treeHash": "9f2c...",
  "truncated": false
}
```

Для узлов с `isPassword=true`, OTP/2FA-полей (autofill hint, id/подсказка,
короткий numeric/phone) поля `text`, `contentDescription` и `hintText`
заменяются на `[redacted]`, а `protected` равно `true`.

Окна `com.android.systemui` (шторка уведомлений) в `nodes` не попадают:
`foregroundPackage` остаётся, `nodes` пустой. `treeHash` считается по redacted
дереву с параметрами по умолчанию и является change indicator; при
`maxNodes`/`includeInvisible`/`focusedPackage`, отличных от умолчаний, он может
не совпадать с hash снимка.

`snapshotId` монотонно растёт. Команды ввода обязаны ссылаться на последний
снимок; иначе возвращается `SNAPSHOT_STALE`. Снимок живёт 1500 мс; перед
действием устройство также сверяет foreground package, rotation и `treeHash`.
После любого input-действия (tap/swipe/text/key/app.launch) и `shell.exec`
снимок инвалидируется — для следующего действия нужен новый `ui.snapshot`.

При заблокированном экране `ui.snapshot` возвращает `DEVICE_LOCKED`, если в
настройках коннектора не включено «Разрешить при заблокированном экране»
(по умолчанию выключено).

### screen.capture

Параметры:

| Поле | Тип | По умолчанию | Описание |
|------|-----|--------------|----------|
| `inline` | bool | false | Добавить PNG в `dataBase64` |

Результат:

```json
{
  "artifactId": "art_...",
  "mimeType": "image/png",
  "sizeBytes": 345678,
  "sha256": "…",
  "capturedAt": "2026-11-30T04:33:15Z",
  "foregroundPackage": "com.android.settings"
}
```

Лимит PNG — 8 MiB. Если запрошен `inline` и PNG больше 1 MiB, устройство
возвращает `ARTIFACT_TOO_LARGE` с `inlineLimitBytes`; используйте
`artifact.read`. `screen.capture` требует Android 11 (API 30) или новее; на
API 29 возвращается `UNSUPPORTED`. При заблокированном экране — `DEVICE_LOCKED`
(кроме allow-while-locked).

### input.tap / input.longPress / input.swipe

Обязательный `snapshotId` (TTL 1500 мс, foreground/rotation/treeHash). Координаты
проверяются по размеру экрана. Если устройство заблокировано, возвращается
`DEVICE_LOCKED`. `input.tap` принимает необязательный `durationMs` (0–5000):
значение больше нуля выполняется как удержание в точке. Input запрещён для
пакетов из списка «Пакеты без ввода» (SystemUI заблокирован по умолчанию).

```json
{"snapshotId": 7, "x": 540, "y": 1200}
```

```json
{"snapshotId": 7, "x": 540, "y": 1200, "durationMs": 700}
```

```json
{
  "snapshotId": 7,
  "fromX": 540,
  "fromY": 1800,
  "toX": 540,
  "toY": 600,
  "durationMs": 300
}
```

Ответ: `{"ok": true}`.

### input.text

```json
{"snapshotId": 7, "text": "hello", "sensitive": false}
```

При `sensitive=true` текст не попадает в аудит; в лог пишется только длина.
Ответ содержит `sensitive` и `length`. Требуется свежий `snapshotId`; после
ввода снимок инвалидируется.

### input.key

`key`: `BACK`, `HOME`, `ENTER`, `RECENTS`. `snapshotId` обязателен (TTL 1500 мс);
после действия снимок инвалидируется.
`ENTER` дописывает перевод строки в focused editable-узел; в приложениях,
которые требуют отдельного IME-действия, он может не отправить форму.

### app.launch

```json
{"snapshotId": 7, "package": "com.android.settings"}
```

Проверяется наличие launcher intent. Shell-команды `am start`/`monkey` не
используются. Запуск приложения требует локального подтверждения (см.
[Подтверждения](#подтверждения)).

### app.current

```json
{"package": "com.android.settings", "activity": null}
```

### shell.exec

Требует включённого разрешения shell на устройстве. Всегда app UID, без root и
Shizuku. Команда **не** передаётся в `sh -c`: устройство парсит argv и запускает
только allowlist read-only команд (`id`, `getprop`, `dumpsys`, `logcat`,
`date`, `uptime`, `df`, `du`, `ps`, `uname`, `which`, `pwd`, `whoami`, `echo`,
`printf`, `pm list/path`, `settings get/list`). Pipes, redirects, `;`, `$()`,
backticks и IFS не исполняются. `dumpsys notification/statusbar/account` и
`getprop` серийников запрещены. Каждый вызов требует локального подтверждения;
«На 5 минут» для shell не выдаётся.

```json
{
  "snapshotId": 7,
  "command": "getprop ro.build.version.release",
  "timeoutMs": 15000,
  "reason": "diagnostics"
}
```

```json
{
  "stdout": "16\n",
  "stderr": "",
  "exitCode": 0,
  "stdoutTruncated": false,
  "stderrTruncated": false
}
```

Таймаут ограничен 25 секундами; при превышении `exitCode=124`.

### artifact.read

```json
{"id": "art_...", "offset": 0, "limit": 262144}
```

```json
{
  "id": "art_...",
  "offset": 0,
  "nextOffset": 262144,
  "eof": false,
  "dataBase64": "…"
}
```

Максимальный chunk — 1 MiB. Читать произвольные пути по artifact ID нельзя.
Каждый chunk обязан вернуть тот же `id`, запрошенный `offset`, корректный
`nextOffset > offset` и `eof`; хост проверяет `sizeBytes` и SHA-256. Артефакты
живут 5 минут, общий бюджет — 24 MiB, максимум 20 штук.

## Подтверждения

`shell.exec` и `app.launch` по умолчанию требуют локального подтверждения.
Устройство показывает high-priority уведомление с кнопками «Разрешить»,
«На 5 минут» и «Запретить»; если приложение открыто, тот же выбор доступен в
диалоге. Решение «на 5 минут» действует только для этой точной команды или
пакета (для `shell.exec` — hash команды, для `app.launch` — пакет).

- «Разрешить» — выполнить один запрос.
- «На 5 минут» — выполнять эту команду/пакет без повторных вопросов 5 минут.
  Для `shell.exec` эта кнопка не показывается: подтверждение требуется на каждый
  вызов.
- «Запретить» — вернуть `FORBIDDEN`.
- Нет ответа за 20 секунд — вернуть `TIMEOUT` (общий таймаут запроса — 60 секунд).
- Команда отменена через `connector.cancel` — вернуть `CANCELLED`.

Подтверждение обязательно для `shell.exec` и `app.launch`; глобального
выключателя нет. Grant «на 5 минут» очищается на disconnect/stop/revoke/новый
hello. Каждое решение пишется в аудит отдельной записью `approval`.

## События

События — JSON-RPC notifications без `id`.

| Событие | Параметры |
|---------|-----------|
| `event.connection` | `status`: connected |
| `event.screenChanged` | `foregroundPackage`, `treeHash` (SHA-256 по redacted snapshot; change indicator, SystemUI исключён) |
| `event.foregroundAppChanged` | `package`, `activity` |
| `event.accessibilityChanged` | `available` |
| `event.permissionChanged` | `permissions` |
| `event.stopped` | `reason` |

События не содержат паролей и содержимого protected-полей. Разрыв соединения
не отправляет `disconnected`: сокет уже закрыт; хост определяет разрыв сам.

## Ошибки

Стандартные JSON-RPC коды используются для parse/invalid request/method not
found/invalid params. Прикладной код находится в `error.data.code`:

| Код | Значение |
|-----|----------|
| `UNAUTHORIZED` | Нет токена или неверный код |
| `FORBIDDEN` | Действие запрещено локальной политикой |
| `CAPABILITY_DISABLED` | Возможность выключена в настройках |
| `ACCESSIBILITY_UNAVAILABLE` | Служба доступности не подключена |
| `DEVICE_LOCKED` | Устройство заблокировано |
| `BUSY` | Уже есть активный клиент |
| `SNAPSHOT_STALE` | Снимок устарел |
| `INVALID_COORDINATES` | Координаты вне экрана |
| `TIMEOUT` | Операция не успела |
| `CANCELLED` | Операция отменена |
| `RATE_LIMITED` | Превышен лимит запросов |
| `ARTIFACT_TOO_LARGE` | Артефакт больше лимита |
| `UNSUPPORTED` | Операция не поддерживается |
| `INTERNAL` | Внутренняя ошибка |
| `INVALID_PARAMS` | Неверные параметры |
| `METHOD_NOT_FOUND` | Неизвестный метод |

Пример:

```json
{
  "jsonrpc": "2.0",
  "id": "l-2",
  "error": {
    "code": -32007,
    "message": "Snapshot 6 is stale; take a new ui.snapshot",
    "data": {
      "code": "SNAPSHOT_STALE",
      "retryable": true,
      "details": {"latestSnapshotId": 7}
    }
  }
}
```

## Лимиты

- 30 запросов в секунду на соединение.
- 4 MiB на frame.
- 8 MiB на screenshot artifact; 1 MiB на inline `dataBase64`;
- 1 MiB на chunk `artifact.read`; 24 MiB и 5 минут на все артефакты;
- 4 MiB на frame (OkHttp 4.12 проверяет после аллокации; устройство закрывает
  соединение до JSON-парсинга);
- 60 секунд на запрос (подтверждение — до 20 секунд, shell — до 25 секунд).
- Один активный авторизованный клиент на устройство.
- Одна выполняющаяся команда на устройство; параллельная команда получает
  `BUSY`, пока текущая не завершится или не будет отменена.

## Идемпотентность

Повтор запроса с тем же `id` возвращает закэшированный ответ и не повторяет
действие. Кэш очищается при каждом новом handshake. Если повтор пришёл, пока
первый запрос ещё выполняется, возвращается `BUSY`, а действие не запускается
второй раз. Reference SDK не переиспользует явно заданные `id`; generated `l-N`
монотонны. Кэш устройства остаётся idempotency-кэшем, а не границей безопасности. После разрыва соединения команды не буферизуются и не исполняются
при reconnect. Отзыв токена немедленно делает текущую сессию недействительной:
следующая команда получает `UNAUTHORIZED`.
