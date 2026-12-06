# Pairing и токен устройства

Pairing связывает конкретный телефон с конкретным хостом. Без pairing code или
host-issued токена устройство не выполнит ни одной команды.

## Схема

```text
Телефон                                  Хост
   |                                      |
   |  1. Пользователь открывает коннектор  |
   |     и нажимает «Новый код»           |
   |                                      |
   |  2. Устройство подключается по WSS ->|
   |                                      |
   |<- 3. connector.hello {nonce} --------|
   |                                      |
   |-- 4. hello result {nonce, auth} ---->|
   |        auth = pairingCode/token      |
   |                                      |
   |  5. Хост проверяет код + deviceId    |
   |     и выпускает host-issued token    |
   |                                      |
   |<- 6. connector.authenticated --------|
   |        {deviceToken, expiresAt,      |
   |         scopes}                      |
   |                                      |
   |  7. Устройство хранит токен в        |
   |     Android Keystore                 |
   |                                      |
   |  8. Хост хранит только SHA-256 hash  |
   |     в ~/.lldroid/connector.json      |
   |                                      |
   |<- 9. Следующие hello {nonce} --------|
   |-- 10. auth {deviceToken} ----------->|
```

Хост **не отправляет** pairing code или токен: любой, кто подключился к порту,
не получает секрет. Nonce одноразовый и живёт 10 секунд. Код и токен идут только
от устройства к хосту внутри TLS (или loopback).

## Пошагово

1. На телефоне: LLDroid → меню → Настройки → Коннектор.
2. Укажите адрес хоста.
3. Включите нужные разрешения:
   - «Разрешить управление» — для `input.*` и `app.launch`;
   - «Разрешить shell» — только если внешнему агенту нужен shell.
4. Нажмите «Новый код». Появится шестизначный код, действующий 5 минут.
5. На хосте:

```bash
cd connector/python
pip install -e .
lldroid-connector pair --port 8765 --pairing-code 123456 \
  --scopes read,input,shell --token-ttl-hours 24
```

По умолчанию токен read-only; `--scopes` добавляет `input`/`shell`.
`--token-ttl-hours` задаёт TTL.

6. Устройство присылает код в `auth`; хост проверяет код и `deviceId`, выпускает
   токен и отправляет `connector.authenticated` как request. Устройство
   сохраняет токен в Keystore и отвечает `{"saved": true}`; только после ACK
   хост сохраняет SHA-256 hash в `~/.lldroid/connector.json` (режим `0600`).
   Одноразовый код очищается на хосте, дальше используется токен.
7. Включите коннектор на телефоне. Статус должен стать «Подключено».
8. Проверьте:

```bash
lldroid-connector probe --port 8765
```

## Повторное подключение

При каждом новом соединении хост присылает только `nonce`. Устройство отвечает
`auth.deviceToken`; хост проверяет hash, срок действия, scopes и `deviceId`.
Pairing code больше не нужен.

Если токен истёк, отозван или хост потерял файл, нужен новый код:

1. На телефоне нажмите «Новый код» (или «Отозвать токен», затем «Новый код»).
2. На хосте запустите `pair` с новым кодом.

## Ротация и отзыв

- Ротация: хост выпускает новый токен, присылает его активной сессии в
  `connector.authenticated` и ждёт ACK. Старый hash действует до ACK.
- Отзыв на устройстве: кнопка «Отозвать токен» удаляет токен из Keystore,
  очищает pairing code, выключает коннектор и закрывает текущую сессию.
- Отзыв на хосте: удалите `~/.lldroid/connector.json` или вызовите
  `TokenStore.revoke()`; активная сессия закрывается, для доступа нужен новый
  pairing code.

## Срок жизни

- Pairing code: 5 минут, одноразовый.
- Host-issued token: TTL по умолчанию 24 часа (`--token-ttl-hours`),
  продлевается при активном использовании. Scopes по умолчанию `read`;
  `input`/`shell` включаются явно (`--scopes read,input,shell`).
- Сессия: до разрыва соединения или `connector.stop`/локальной остановки.

## Ошибки

| Симптом | Причина | Решение |
|---------|---------|---------|
| `Device did not connect before timeout` | Телефон не подключился к хосту | Проверьте URL, `adb reverse`, что коннектор включён |
| `UNAUTHORIZED` | Неверный/просроченный код или отозванный токен | Сгенерируйте новый код и повторите `pair` |
| `UNSUPPORTED` | Старый host шлёт `deviceToken`/`pairingCode` в hello | Обновите host; устройство не принимает insecure handshake |
| `CLEARTEXT communication ... not permitted` | `ws://` для не-localhost | Используйте `wss://` или localhost + `adb reverse` |
| `BUSY` | Уже есть активный клиент | Закройте другую сессию |
| Соединение рвётся каждые несколько секунд | Хост не запущен или порт занят | Проверьте, что `ConnectorHost` слушает нужный порт |

## Хранение

- Android: AES/GCM-ключ в Android Keystore, шифротекст в SharedPreferences;
  срок действия и scopes — рядом, в prefs.
- Хост: JSON с `device_id`, `token_hash`, `scopes`, `expires_at` и `url`;
  режим `0600`, каталог `~/.lldroid` — `0700`.
- Plaintext токена на хосте нет. В исходниках и APK токена нет; примеры
  используют placeholders, CI проверяет их secret scan-скриптом.
