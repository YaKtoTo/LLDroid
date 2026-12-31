<div align="center">
  <img src="docs/assets/logo.png" width="112" alt="LLDroid">
  <h1>LLDroid</h1>
  <p><b>Автономный ИИ-агент для Android со встроенной Debian 13</b><br>
  Видит экран, нажимает, вводит текст, выполняет команды, запускает полноценный Linux без root и объясняет каждый шаг в чате.</p>

  <p>
    <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square" alt="Android 10+">
    <img src="https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square" alt="Kotlin 1.9.24">
    <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=flat-square" alt="Jetpack Compose">
    <img src="https://img.shields.io/badge/Python-3.11%2B-3776AB?style=flat-square" alt="Python 3.11+">
    <img src="https://img.shields.io/badge/Debian-13%20trixie-A81D33?style=flat-square" alt="Debian 13">
    <a href="https://github.com/YaKtoTo/LLDroid/actions/workflows/ci.yml"><img src="https://github.com/YaKtoTo/LLDroid/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
    <a href="https://github.com/YaKtoTo/LLDroid/releases/latest"><img src="https://img.shields.io/github/v/release/YaKtoTo/LLDroid?style=flat-square&label=release" alt="Release"></a>
  </p>

  <p>
    <a href="README.md"><img src="https://img.shields.io/badge/lang-English-555?style=flat-square" alt="English"></a>
  </p>
</div>

---

**Скачать:** [APK последнего релиза](https://github.com/YaKtoTo/LLDroid/releases/latest) — release APK для Android 10 и выше.

**LLDroid** — экспериментальный агент, который управляет Android-устройством через Accessibility API. Модель получает дерево интерфейса (и может запросить OCR, полное XML-дерево или скриншот), решает, что делать дальше, и выполняет действия: тапы, свайпы, drag, long press, ввод текста, запуск приложений, shell-команды. Каждый шаг виден в чате.

Внутри также есть **встроенная Debian 13 (trixie)**: PRoot запускает полноценный Linux на телефоне без root — `apt`, `gcc`, `git`, Python, `/workspace` и `/sdcard`; на устройствах с 16 KB страницами 4 KB-окружение Debian запускается через встроенный qemu-user.

Проект состоит из трёх независимых частей.

| Часть | Где работает | Что делает |
|-------|--------------|------------|
| **Android-приложение** | На телефоне | Полный цикл агента без ПК: чат, зрение, действия, история разговоров |
| **Python-ядро** | На ПК или в Termux | CLI автономного агента, управление телефоном через ADB, подключаемые LLM-провайдеры |
| **Connector SDK** | На ПК или сервере | Host-адаптер для внешних агентов: исходящий WSS, JSON-RPC 2.0, типизированные команды |

## Главное

- **Встроенная Debian 13** — PRoot для `arm64-v8a`, `armeabi-v7a`, `x86` и `x86_64`, root не требуется; `apt`, компиляторы, Python, git, `/workspace`, `/sdcard`; встроенный qemu-user на 16 KB-устройствах; привилегированные host-команды через root/Shizuku-мост.
- **Автономный агент на телефоне** — Accessibility-дерево, OCR/зрение, жесты, файлы, веб и shell с проверкой результата; несколько LLM-провайдеров и свой OpenAI-совместимый провайдер.
- **Расширяемость** — MCP-клиент, локальные скиллы, модули субагентов/очереди задач, Python-ядро и защищённый WSS Connector SDK для внешних агентов.
- **Современный UI v4** — Jetpack Compose, Material 3, Liquid Glass в шапке/композере, быстрый «Новый чат», выбор только подключённых провайдеров, RU/EN.

## Возможности

### Агент

- Сам ведёт диалог: план, вызов инструментов, проверка результата по свежему экрану.
- Лимит шагов на задачу (10–500) или безлимит; пакетные действия — несколько тапов/свайпов/ожиданий одним ходом модели вместо отдельного round-trip на каждый клик.
- Тапы, ввод и скролл по узлам дерева (`node`, `text`, `rid`) с откатом на координаты; `wait_for`, `wait_gone` и `scroll_to` для анимаций, тостов и длинных списков.
- Долговременная память между чатами: факты, предпочтения и пути; секреты отклоняются по политике.
- Сжатие контекста внутри run делает модель: старые шаги суммируются в саммари, а не обрезаются; system-промпт, goal и последние 8 сообщений остаются.
- Автоповторы LLM с backoff при сетевых ошибках, 408/425/429/5xx и `Retry-After`.
- Уровни рассуждений (Выкл / Низкий / Средний / Высокий) для поддерживающих моделей, переключатель в верхнем меню модели. Харнесс отправляет провайдерское поле (`reasoning_effort`, Claude thinking, Gemini thinkingConfig, DeepSeek thinking) и откатывается без него, если шлюз его отверг. Нативные рассуждения (`reasoning_content`, thinking-блоки Claude, thought-части Gemini) стримятся в чат и показываются живьём.
- Выбор модели в шапке чата: сменить модель, не заходя в настройки.
- Не управляет собственным интерфейсом — чат остаётся под контролем пользователя.
- Выбор провайдера: Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM или OpenCode Zen, плюс любой OpenAI-совместимый провайдер (имя, base URL, ключ). ID моделей загружаются из API провайдера, а не зашиты в приложение, и обновляются при открытии раздела API после истечения 6-часового кэша.
- Коннектор для внешних агентов: WSS, JSON-RPC 2.0 и типизированные команды, независимо от LLM-чата.
- Остановка кнопкой в чате, из уведомления или квадратом «стоп» на плавающем значке. Значок перетаскивается, прилипает к краю, а крестик скрывает его до следующего запуска; навсегда отключается в настройках.

### Интерфейс

- Чат в современном интерфейсе LLDroid UI v4 (Material 3): мысли и вызовы инструментов в хронологическом порядке, Liquid Glass в шапке и композере, быстрый «Новый чат» и выбор только подключённых провайдеров.
- Markdown в ответах агента: GFM-заголовки, списки, task list, таблицы, цитаты, ссылки, инлайн-стили и блоки кода с подсветкой синтаксиса и кнопкой копирования. Изображения загружаются и показываются в чате; сырой HTML остаётся текстом.
- Шаги между двумя ответами сворачиваются в одну строку: «Использовано 12 вызовов · 3 мысли — Тап ×5, Оболочка ×2».
- История разговоров: группы «Сегодня / Вчера / Ранее», короткие заголовки от ИИ, переименование и удаление.
- Очередь сообщений: можно писать и отправлять, пока агент работает; после **успешного** run сообщения стартуют сами, после ошибки или «Стоп» очередь стоит до нажатия «Отправить»/«Сейчас». Очередь сохраняется в JSON и после перезапуска снова появляется в панели, но сама не возобновляется.
- Меню сообщения: копирование полного Markdown-ответа и сообщений пользователя, повтор последнего ответа, метки «Ошибка»/«Остановлено»/«Не подтверждено». «Стоп» глобальный — в композере, уведомлении и на значке.
- Черновики per-chat, кнопка «вниз» с бейджем непрочитанного, скруглённый композер с круглой кнопкой отправки.
- Вложения: скрепка в композере, картинки и файлы копируются в приватное хранилище. До отправки — квадратные миниатюры с крестиком, в чате — сетка миниатюр, тап открывает полноэкранный просмотр. Агент получает пути; картинки смотрит через `see_file`.
- Плавающий индикатор можно передвинуть голосом агента: инструмент `bubble` (угол или координаты), если бабл закрывает элемент, который нужно увидеть или нажать.
- Редактор памяти: Настройки → Память — добавить, закрепить, удалить, очистить и выключить подмешивание фактов.
- Диалоговые задачи завершаются `reply`; задачи с устройством — `done` после проверки по свежему экрану.
- Переключение языка RU/EN: интерфейс, лейблы, настройки и уведомления. Агент отвечает на языке пользователя; старые сообщения сохраняют исходный язык.
- Material Expressive 3, предиктивный back на Android 13+, плавные переходы между экранами.
- Плавающий статус-бабл поверх других приложений: перетаскивается, прилипает к краю, показывает дугу прогресса, имеет кнопки «стоп» и «закрыть»; крестик скрывает до следующего запуска, навсегда — выключатель в настройках.

### Наблюдение и действия

- По умолчанию — компактное Accessibility-дерево: тип (BTN/EDIT/TXT/…), подпись, ресурсный id, центральные координаты и состояние переключателей (`[ON]`/`[OFF]`). Классы и точные bounds добавляет полное XML-дерево.
- Агент сам выбирает дополнительные инструменты зрения на каждом шаге: локальный OCR (Tesseract, rus+eng), полное XML-дерево UI, `screenshot` в PNG, `see` для текущего экрана, `see_file` для файла-картинки (вложение, Download, `/workspace`), `see_region` для кропа с увеличением, `see_grid` для сетки с координатами и `ocr_region` для регионального OCR. Перед vision-запросом картинка уменьшается до 900 px. Если в дереве меньше 3 подписанных элементов, харнесс автоматически добавляет OCR-блок.
- Файловые инструменты: list/read с offset/грепом/tail, write до 1M символов, move/copy/mkdir в приватном хранилище, `/sdcard` и Debian `/workspace`.
- Веб-инструменты: `web_search` через провайдера из настроек — DeepSeek Search API (ключ DeepSeek из раздела API), локальный SearXNG или Exa, Tavily, Brave Search, Serper по API-ключу; DuckDuckGo/Bing остаются запасным вариантом без ключа. `webfetch` возвращает текст/HTML страницы и по умолчанию блокирует localhost и приватные сети; отдельный переключатель в настройках разрешает локальные dev-серверы. На один run — не больше 12 веб-вызовов.
- Буфер обмена get/set, deep link в разрешения и `request_permission` для files/accessibility/overlay/notifications.
- Shell: `cwd` в каталоге приложения, `/sdcard` или Debian `/workspace`; `timeout_ms` принимает 1–600 с (в промпте для Android-команд просят ≤120 с); опциональный `privileged` root/Shizuku; отдельные stdout/stderr. `show=true` открывает живой терминал, карточка инструмента возвращает последнюю сессию.
- Скриншоты как артефакты, тапы, свайпы, drag, long press, ввод текста, системные клавиши, запуск приложений, работа с файлами.
- Shell с тремя бэкендами: обычный, root (`su`) и Shizuku (UID shell). Для `logcat` привилегии поднимаются автоматически.

### Debian-среда

- Debian 13 (trixie) работает внутри приложения через PRoot для `arm64-v8a`, `armeabi-v7a`, `x86` и `x86_64`; root не обязателен.
- Настройки → Linux-среда скачивают rootfs (slim debuerreotype), проверяют SHA-256, распаковывают в процессе, делают `apt-get update` и ставят `sudo`. `apt` и `sudo` работают из коробки; `gcc`, `git` и `python3` ставятся через `apt` при необходимости.
- Терминал read-only с историей, которая переживает перезапуск; `shell` умеет `debian`, `android` и `auto`.
- Пользовательские root/Shizuku передаются в Debian только через `PrivilegeBridge` (`lldroid-priv`/`sudo`), с аудитом.
- На устройствах с 16 KB страниц используется встроенный qemu-user 11.1.4; на 4 KB — нативный PRoot. arm64 16 KB ждёт физического устройства.

### Приватность

- API-ключи поддерживаемых провайдеров (Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM, OpenCode Zen) вводятся в приложении и хранятся только на устройстве. В APK и репозитории ключей нет.
- История чатов — локальные JSON-файлы в приватном каталоге приложения.

### Провайдеры

Приложение поддерживает Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM и OpenCode Zen (плюс кастомные OpenAI-совместимые провайдеры); Python-ядро поддерживает Gemini, Claude, OpenAI, DeepSeek и NVIDIA NIM. Ключ настраивается там, где вы запускаете агента.

| Провайдер | В приложении | В `.env` |
|-----------|--------------|----------|
| Gemini | Настройки → API → Gemini | `GEMINI_API_KEY`, `LLM_MODEL=gemini` |
| Claude | Настройки → API → Claude | `CLAUDE_API_KEY`, `LLM_MODEL=claude` |
| OpenAI | Настройки → API → OpenAI | `OPENAI_API_KEY`, `LLM_MODEL=openai` |
| DeepSeek | Настройки → API → DeepSeek | `DEEPSEEK_API_KEY`, `LLM_MODEL=deepseek` |
| NVIDIA NIM | Настройки → API → NVIDIA | `NVIDIA_API_KEY`, `LLM_MODEL=nvidia` |
| OpenCode Zen | Настройки → API → OpenCode Zen | — (только приложение) |

У каждого провайдера своя модель в приложении: её можно менять независимо от остальных. Списки моделей кэшируются на 6 часов; смена сохранённого ключа инвалидирует кэш, а ошибка или пустой ответ не затирают последний удачный список.

## Как это работает

Android-приложение:

```mermaid
flowchart LR
    U["Задача в чате"] --> S["AgentSession"]
    S --> C["AgentCore"]
    C <--> D["LLM API"]
    C --> V["Зрение"]
    V --> T["Accessibility-дерево"]
    V --> O["Скриншот и OCR"]
    C --> E["ActionExecutor"]
    E --> G["Жесты и ввод"]
    E --> P["Приложения и клавиши"]
    E --> H["Shell: обычный, root, Shizuku"]
    E --> DB["Debian 13: PRoot / qemu-user"]
    S --> R["История чатов в JSON"]
```

Python-ядро:

```mermaid
flowchart LR
    CLI["CLI"] --> L["Agent Loop"]
    L --> M["LLM-провайдер"]
    L --> ENV["Environment"]
    ENV --> MOCK["Mock"]
    ENV --> ADB["PCADB"]
    ENV --> TM["Termux"]
    L --> LOG["Аудит и чекпоинты"]
```

## Скриншоты

<p align="center">
  <img src="docs/assets/screenshots/ru/chat-v4.png" width="32%" alt="Чат LLDroid UI v4 с Markdown и блоком кода">
  <img src="docs/assets/screenshots/ru/model-picker.png" width="32%" alt="Выбор модели: подключённые провайдеры и уровни рассуждений">
  <img src="docs/assets/screenshots/ru/settings-v4.png" width="32%" alt="Настройки LLDroid UI v4">
</p>

## Быстрый старт: Android

Требования:

| Компонент | Версия |
|-----------|--------|
| JDK | 17 |
| Gradle | 8.10 |
| Android Gradle Plugin | 8.7.0 |
| Kotlin | 1.9.24 |
| compileSdk / targetSdk | 35 |
| Минимальная версия Android | 10 (API 29) |

Сборка:

```powershell
git clone https://github.com/YaKtoTo/LLDroid.git
cd LLDroid

$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.17.10-hotspot"
$env:ANDROID_HOME = "C:\Dev\android"
.\gradlew assembleDebug

adb install -r app\build\outputs\apk\debug\app-debug.apk
```

```bash
# Linux / macOS
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk
./gradlew assembleDebug
```

После установки:

1. Включите службу доступности: Настройки Android → Специальные возможности → LLDroid → включить.
2. Откройте приложение, зайдите в меню → Настройки → API.
3. Выберите провайдера, вставьте его API-ключ и нажмите «Сохранить».
4. Напишите задачу в чат.

> Версии Gradle, AGP и Kotlin зафиксированы. JDK 17 обязателен: на более новых JDK сборка падает. В Android Studio открывайте корень репозитория, а не папку `app`.

## Быстрый старт: Python-ядро

```powershell
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
copy .env.example .env
```

Заполните `.env`:

| Переменная | По умолчанию | Значения |
|------------|--------------|----------|
| `LLM_MODEL` | `deepseek` | `gemini`, `claude`, `openai`, `deepseek`, `nvidia` (OpenCode Zen — только приложение) |
| `SAFETY_MODE` | `strict` | `strict`, `normal`, `permissive` |
| `ENVIRONMENT` | `auto` | `auto`, `mock`, `pcadb`, `termux`, `native` |
| `MAX_STEPS_PER_TASK` | `30` | целое число |

Добавьте в `.env` API-ключ выбранного провайдера — имена переменных перечислены в `.env.example`.
Запуск задачи на подключённом по ADB телефоне:

```powershell
adb devices
python -m src.main --task "Открой Chrome"
```

### Коннектор для внешних агентов

Коннектор отдаёт управление устройством внешним агентам по протоколу LACP 0.1:
исходящий WSS, JSON-RPC 2.0, типизированные снимки UI и отдельные разрешения
на ввод и shell. Одна команда выполняется за раз (`BUSY`), долгие команды можно
отменить, а shell и запуск приложений требуют локального подтверждения. Он не
зависит от чат-агента и не использует LLM-ключи.

```bash
cd connector/python
pip install -e .
lldroid-connector pair --port 8765 --pairing-code 123456
lldroid-connector probe --port 8765
```

Документация: [обзор](docs/connector/README.ru.md), [протокол](docs/connector/protocol.md),
[безопасность](docs/connector/security.md), [pairing](docs/connector/pairing.md).
SDK: [connector/README.md](connector/README.md).

Проверки перед коммитом:

```powershell
.venv\Scripts\ruff.exe check src/ tests/
.venv\Scripts\mypy.exe src/
.venv\Scripts\pytest.exe tests/ -q
```

`ruff` с `line-length=100`, `mypy` в strict-режиме, 174 теста.

## Структура репозитория

```text
LLDroid/
├── app/                              Android-приложение
│   └── src/main/java/com/lldroid/agent/
│       ├── AgentCore.kt              цикл агента и вызов LLM
│       ├── ActionExecutor.kt         жесты, shell, скриншоты
│       ├── LldroidAccessibilityService.kt   дерево UI и плавающий бабл
│       ├── AgentSession.kt           состояние чата и сохранение
│       ├── ConversationStore.kt      история разговоров в JSON
│       ├── ChatBlocks.kt             группировка шагов
│       ├── MarkdownMessage.kt        GFM-рендерер ответов агента
│       ├── MarkdownParser.kt         CommonMark/GFM-парсер в блоки
│       ├── CodeHighlighter.kt        токенайзер блоков кода
│       ├── ProviderConfig.kt         встроенные и кастомные провайдеры
│       ├── ProviderDialog.kt         добавление/редактирование провайдера
│       ├── LicensesScreen.kt         офлайн-просмотр лицензий
│       ├── ModelSupport.kt           эвристики зрения и миграция
│       ├── FileTools.kt              файлы: list/read/grep/tail/write/move/copy
│       ├── MemoryStore.kt            долговременная память и выбор фактов
│       ├── MemoryScreen.kt           редактор памяти
│       ├── TitleGenerator.kt         AI-заголовки чатов
│       ├── OverlayBubble.kt          перетаскиваемый плавающий индикатор
│       ├── DeviceTools.kt            буфер обмена и deep link в разрешения
│       ├── WebTools.kt               веб-поиск и загрузка страниц
│       ├── SearchProvider.kt         список провайдеров поиска
│       ├── WebSearchSettingsSection.kt   настройки провайдера поиска
│       ├── TesseractVisionProvider.kt       локальный OCR
│       ├── ShizukuBridge.kt          shell через Shizuku
│       └── ui/theme/                 Material Expressive 3
├── src/                              Python-ядро: planner, executor, guard, среды
├── connector/                        host SDK для внешних агентов, схема протокола, примеры
├── tests/                            тесты Python-ядра
├── docs/                             статус, спецификация, roadmap, коннектор
└── scripts/                          отладочные и сервисные скрипты
```

## Документация

| Документ | О чём |
|----------|-------|
| [docs/technical-specification.md](docs/technical-specification.md) | Техническое задание и архитектура |
| [docs/STATUS.md](docs/STATUS.md) | Текущее состояние, что проверено на устройстве |
| [docs/roadmap.md](docs/roadmap.md) | План развития |
| [docs/vision-options.md](docs/vision-options.md) | Инструменты зрения, которые выбирает агент |
| [docs/ocr-handoff.md](docs/ocr-handoff.md) | Заметки по OCR |
| [docs/connector/README.ru.md](docs/connector/README.ru.md) | Обзор коннектора для внешних агентов |
| [docs/connector/protocol.md](docs/connector/protocol.md) | Справочник методов LACP 0.1 |
| [docs/connector/security.md](docs/connector/security.md) | Модель угроз и политика коннектора |
| [docs/connector/pairing.md](docs/connector/pairing.md) | Сопряжение и жизненный цикл токена |
| [docs/TODO.md](docs/TODO.md) | Незавершённые и непроверенные задачи |
| [docs/release/CHECKLIST.md](docs/release/CHECKLIST.md) | Чеклист релиза |
| [docs/release/SIGNING.md](docs/release/SIGNING.md) | Подпись релиза, keystore и GitHub Secrets |
| [docs/release/FDROID.md](docs/release/FDROID.md) | F-Droid: метаданные, anti-features, reproducible build |
| [docs/release/RUSTORE.md](docs/release/RUSTORE.md) | RuStore: метаданные и чеклист |
| [docs/legal/PRIVACY_POLICY.ru.md](docs/legal/PRIVACY_POLICY.ru.md) | Политика конфиденциальности |
| [AGENTS.md](AGENTS.md) | Правила разработки для людей и ИИ-агентов |

## Ограничения

- `see` требует модель со зрением: DeepSeek V4.1 Flash принимает изображения, V4 Pro — нет. Поддержка зрения определяется эвристикой (DeepSeek/NVIDIA по имени; OpenAI/Claude/Gemini считаются зрячими), а не проверяется для каждой модели.
- База наблюдения — Accessibility-дерево; OCR, полное дерево, `screenshot` и `see` — инструменты, которые агент вызывает сам. Если в дереве меньше 3 подписанных элементов, харнесс автоматически добавляет OCR.
- Веб-поиск идёт через провайдера из настроек; локальному SearXNG нужен `json` в `search.formats` (html не обязателен). `webfetch` блокирует localhost и приватные сети, пока это не разрешено в настройках. Exa/Tavily/Brave/Serper реализованы, но live-тесты с реальными ключами ещё не пройдены.
- Память хранит факты и пути, а не секреты: keyword-фильтр отклоняет пароли, токены, 2FA и карты, но он грубый — простой высокоэнтропийный пароль без ключевых слов может сохраниться. Для паролей используйте менеджер паролей.
- Экраны вроде Duolingo (WebView/canvas) закрываются auto-OCR, `drag` и `long_press`; аудио-упражнениям нужен инструмент микрофона, его пока нет. Live-проверка Duolingo ещё впереди.
- Лимиты run: 12 веб-вызовов, `wait_for` до 30 с, `scroll_to` до 20 свайпов, очередь 20 сообщений, память 200 записей × 500 символов, вложения до 25 МБ каждое.
- «Выкл» для рассуждений — best-effort: o-series, Gemini 2.5 Pro/3.x/4.x и Claude 5.x не всегда позволяют отключить thinking, поэтому поле просто не отправляется, и модель может всё равно рассуждать. В меню модели есть пометка.
- Привилегированный shell требует включённых root/Shizuku; деструктивные команды по-прежнему блокируются.
- Debian arm64 16 KB ещё ждёт live-теста на физическом устройстве; x86_64 16 KB проверен.
- Python-ядро и Android-приложение не связаны напрямую: это два независимых пути управления.
- Коннектор включается отдельно; ввод и shell — раздельные разрешения, shell по умолчанию выключен. Shell и запуск приложений требуют локального подтверждения.

## Участие

Issues и pull request'ы приветствуются. CI сам прогоняет `ruff`, `mypy`, `pytest`, тесты коннектора, `assembleDebug` + `testDebugUnitTest` на JDK 17 и проверки legal/runtime. Локально можно прогнать те же команды до push, но финальный гейт — CI. Проект ведётся на русском языке.

## Лицензия

Проект распространяется по [Apache License 2.0](LICENSE). Сведения об авторских правах — в [NOTICE](NOTICE).

В APK также включены тексты лицензий и уведомления сторонних библиотек из
`app/src/main/assets/legal/`; их можно открыть офлайн в приложении:
**Настройки → О программе → Лицензии**.
