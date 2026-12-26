# LLDroid Android MCP

Agent Skill для подключения к LLDroid Android через MCP (JSON-RPC 2.0 поверх LACP 0.1).

## Подключение

- MCP endpoint: `http://127.0.0.1:8765/mcp` (POST JSON-RPC 2.0; `initialize`, `tools/list`, `tools/call`).
- HTTP/JSON статус: `http://127.0.0.1:8765` (`/health`, `/run`, `/daemon`, `/status`, `/doctor`).
- Авторизация: `Authorization: Bearer <token>` или `X-LLDroid-Token: <token>` (кроме `/health`).
- Ошибки всегда структурированы: `{"ok":false,"error":{"code":"...","reason":"...","hint":"...","retryable":false}}`.
- Сервер слушает только loopback `127.0.0.1`; не публикуйте порт наружу.

## Инструменты

- `ui_snapshot` — снять текущее дерево доступности (LACP `ui.snapshot`). Параметры: `includeInvisible` (bool), `maxNodes` (1–1000), `focusedPackage` (string). Возвращает свежий `snapshotId`.
- `tap` — тап по координатам (LACP `input.tap`). Обязательные: `snapshotId`, `x`, `y`; опционально `durationMs` (0–5000).
- `launch_app` — запуск приложения (LACP `app.launch`). Обязательные: `snapshotId`, `package` (валидный Android package).
- `shell_readonly` — одна allow-list read-only команда (LACP `shell.exec`): `getprop`, `dumpsys`, `pm list/path`, `settings get/list`, `logcat -d` и т.п. Обязательные: `snapshotId`, `command`; опционально `timeoutMs` (1000–25000).
- `stop` — остановить активный агент/коннектор. Опционально: `target` (`all`|`run`|`connector`), `reason`.
- `doctor` — диагностика: `connector.ping`, `accessibility.status`, `device.info`, `app.current`.

## Сценарий работы

1. При сомнениях в подключении — `doctor`.
2. `ui_snapshot` → получите свежий `snapshotId` и дерево UI.
3. `tap` / `launch_app` / `shell_readonly` с этим `snapshotId`.
4. После каждого изменения UI снова вызывайте `ui_snapshot`; устаревший id даёт `SNAPSHOT_STALE`.
5. Для остановки — `stop`.

## Безопасность

- Доступны только инструменты из allow-list; остальные вернут `FORBIDDEN` / `TOOL_NOT_ALLOWED`.
- `shell_readonly` принимает только одну read-only команду из allow-list, без операторов оболочки и без root.
- Чувствительные действия на устройстве могут требовать подтверждения пользователя (уведомление/диалог).
- Таймаут инструмента возвращает структурированную ошибку `TIMEOUT` (`retryable: true`).
