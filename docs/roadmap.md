# Роадмап: LLDroid — Автономный ИИ-агент для Android

## Общая временная шкала

```
ФАЗА 0          ФАЗА I         ФАЗА II        ФАЗА III         ФАЗА IV
Подготовка     Python-ядро    Среда и UI     Безопасность     Сборка и релиз
[1 неделя]     [2–3 недели]  [2 недели]     [1–2 недели]     [2–3 недели]
                                                               └─ Native App
                                                               └─ GP + OBT
```

---

## ФАЗА 0: Подготовка и фундамент

**Срок:** 1 неделя  
**Цель:** Завершить setup, создать скелет проекта и продумать всё до написания кода.

### 0.1. Рабочее окружение разработчика (Day 1)

- [ ] **0.1.1.** Установка Python 3.11+ на ПК
- [ ] **0.1.2.** Создание виртуального окружения (`python -m venv .venv`)
- [ ] **0.1.3.** Установка Android SDK Platform Tools (ADB) на ПК
- [ ] **0.1.4.** Настройка Android-устройства:
  - Включение режима разработчика
  - Включение отладки по USB
  - Включение отладки по Wi-Fi (ADB over TCP, порт 5555)
  - Подключение устройства к ПК через ADB, проверка `adb devices`
- [ ] **0.1.5.** Установка Termux + Termux:API на устройство
  - Выдача разрешений Termux:API (SMS, геолокация, звонки и т.д.)
- [ ] **0.1.6.** Установка Python в Termux (`pkg install python`)
- [ ] **0.1.7.** Клонирование репозитория на устройство (через `git clone` в Termux)

### 0.2. Скелет проекта (Day 1–2)

- [ ] **0.2.1.** Создание итоговой структуры директорий:
  ```
  LLDroid/
  ├── src/
  │   ├── __init__.py
  │   ├── main.py              # точка входа
  │   ├── config.py            # загрузка .env, конфигурация
  │   ├── planner.py           # ядро цикла Agent Loop
  │   ├── context.py           # контекст задачи (история, экран)
  │   ├── executor.py          # исполнение команд
  │   ├── ui_parser.py         # парсинг uiautomator XML → JSON
  │   ├── screen.py            # снятие скриншотов и UI-дампов
  │   ├── llm_client.py        # клиент к LLM (Gemini/Claude/GPT/DeepSeek)
  │   ├── guard.py             # валидатор безопасности
  │   ├── tools.py             # реестр инструментов для LLM function-calling
  │   ├── environment.py       # абстрактный класс Environment
  │   ├── env_mock.py          # MockEnvironment (ПК-разработка)
  │   ├── env_termux.py        # TermuxEnvironment (устройство)
  │   └── env_native.py        # NativeAppEnvironment (будущее)
  ├── tests/
  │   ├── __init__.py
  │   ├── test_planner.py
  │   ├── test_executor.py
  │   ├── test_ui_parser.py
  │   ├── test_llm_client.py
  │   ├── test_guard.py
  │   └── fixtures/            # XML-дампы экранов для тестов
  ├── scripts/
  │   ├── setup_device.sh      # настройка устройства (ADB + разрешения)
  │   └── deploy.sh            # деплой кода на устройство
  ├── docs/
  │   └── ...
  ├── .env.example
  ├── requirements.txt
  ├── pyproject.toml           # или setup.cfg
  └── README.md
  ```
- [ ] **0.2.2.** Создание `requirements.txt` с зависимостями:
  - `google-generativeai>=0.3.0` (Gemini API)
  - `anthropic>=0.18.0` (Claude API)
  - `openai>=1.0.0` (GPT-4o API)
  - `Pillow>=10.0.0` (обработка скриншотов)
  - `python-dotenv>=1.0.0` (загрузка `.env`)
  - `pydantic>=2.0.0` (валидация JSON-ответов LLM)
  - `lxml>=4.9.0` (быстрый парсинг XML UI-дерева)
  - `httpx>=0.25.0` (асинхронные HTTP-запросы)
  - `rich>=13.0.0` (красивый вывод в CLI)
  - `pytest>=7.0.0`, `pytest-asyncio>=0.21.0` (тесты)
  - `pytest-cov>=4.0.0` (покрытие кода)
- [ ] **0.2.3.** Настройка `pyproject.toml` с метаданными и конфигурацией линтеров:
  - `ruff` для линтинга
  - `mypy` для проверки типов
- [ ] **0.2.4.** Создание `.env.example` с задокументированными переменными
- [ ] **0.2.5.** Создание `.gitignore` (`.env`, `.venv`, `__pycache__`, `*.pyc`, `.pytest_cache`)

### 0.3. Соглашения по коду (Day 1)

- [ ] **0.3.1.** Типизация: все публичные функции должны иметь аннотации типов
- [ ] **0.3.2.** Документирование: docstring (Google-style) для каждого модуля и публичной функции
- [ ] **0.3.3.** Логирование: единый логгер с уровнями DEBUG/INFO/WARNING/ERROR
- [ ] **0.3.4.** Обработка ошибок: собственные классы исключений, никаких голых `except:`
- [ ] **0.3.5.** Именование: `snake_case` для всего Python-кода

### 0.4. Подготовка Android-устройства (Day 1–2)

- [ ] **0.4.1.** Скрипт `scripts/setup_device.sh`:
  - Проверка `adb devices`
  - Включение `adb tcpip 5555` для беспроводной отладки
  - Предоставление разрешения `android.permission.WRITE_SECURE_SETTINGS`
  - Установка Termux:API
  - Выдача разрешений Termux через `adb shell pm grant`
- [ ] **0.4.2.** Документирование процесса настройки устройства в `docs/device-setup.md`

---

## ФАЗА I: Python-ядро агента

**Срок:** 2–3 недели  
**Цель:** Рабочий Agent Loop на ПК с MockEnvironment. Код пишется и тестируется на ПК, без устройства.

### I.1. Конфигурация (Day 1)

- [ ] **I.1.1.** `src/config.py` — класс `Config`:
  ```python
  @dataclass
  class Config:
      gemini_api_key: str
      claude_api_key: str
      openai_api_key: str
      llm_model: str = "gemini"          # gemini | claude | openai
      safety_mode: str = "strict"        # strict | normal | permissive
      max_steps_per_task: int = 30
      step_timeout_seconds: int = 10
      log_level: str = "INFO"
      log_file: str = "lldroid.log"
      environment: str = "auto"          # auto | mock | termux | native
  ```
- [ ] **I.1.2.** Загрузка из `.env` через `python-dotenv`
- [ ] **I.1.3.** Валидация обязательных полей (API-ключи)
- [ ] **I.1.4.** Тест: `test_config.py` — проверка загрузки из `.env`, валидации обязательных полей, значений по умолчанию

**Поставляемый результат:** Конфиг готов, API-ключи загружаются. ✅

### I.2. Абстракция Environment (Day 1–2)

- [ ] **I.2.1.** `src/environment.py` — абстрактный класс `Environment(ABC)`:
  ```python
  class Environment(ABC):
      @abstractmethod
      def run_shell(self, command: str, timeout: int = 30) -> ShellResult: ...
      @abstractmethod
      def read_file(self, path: str) -> str: ...
      @abstractmethod
      def write_file(self, path: str, content: str) -> None: ...
      @abstractmethod
      def file_exists(self, path: str) -> bool: ...
      @abstractmethod
      def exec_adb(self, command: str, timeout: int = 10) -> str: ...
      @abstractmethod
      def get_screenshot(self) -> bytes: ...
      @abstractmethod
      def get_ui_dump(self) -> str: ...       # XML от uiautomator
  ```
- [ ] **I.2.2.** `ShellResult` — dataclass: `stdout: str`, `stderr: str`, `returncode: int`
- [ ] **I.2.3.** `src/env_mock.py` — `MockEnvironment`:
  - `run_shell`: возвращает предзаписанные ответы из словаря `{команда: ответ}`
  - `get_screenshot`: возвращает тестовый PNG из `tests/fixtures/`
  - `get_ui_dump`: возвращает тестовый XML из `tests/fixtures/`
  - `exec_adb`: сахар над `run_shell("adb shell ...")`
  - Поддержка метода `MockEnvironment.mock_command(cmd, result)` для тестов
- [ ] **I.2.4.** `src/env_termux.py` — `TermuxEnvironment`:
  - `run_shell`: запускает подпроцесс в Termux через `subprocess.run`
  - `exec_adb`: запускает `adb shell <command>` (ADB должен быть доступен в Termux)
  - `get_screenshot`: вызывает `screencap -p` и читает PNG
  - `get_ui_dump`: вызывает `uiautomator dump /dev/stdout` и читает XML
- [ ] **I.2.5.** `src/env_native.py` — `NativeAppEnvironment` (заглушка, NotImplementedError)
- [ ] **I.2.6.** Фабрика `Environment.create(config: Config) -> Environment`:
  - `auto`: проверка `os.environ.get("TERMUX_VERSION")` → TermuxEnvironment, иначе MockEnvironment
  - `termux` / `mock` / `native` — принудительный выбор
- [ ] **I.2.7.** Тесты: `test_environment.py` — проверка фабрики, MockEnvironment (мокирование команд, возвраты скриншотов и XML)

**Поставляемый результат:** Агент можно запустить на ПК без устройства, окружение эмулируется. ✅

### I.3. LLM-клиент (Day 2–3)

- [ ] **I.3.1.** `src/llm_client.py` — абстрактный класс `LLMClient(ABC)`:
  ```python
  class LLMClient(ABC):
      @abstractmethod
      async def send_message(self, messages: list[dict], model: str) -> LLMResponse: ...
  ```
- [ ] **I.3.2.** `LLMResponse` — dataclass:
  ```python
  @dataclass
  class LLMResponse:
      content: str        # текстовый ответ
      json: dict | None   # распарсенный JSON, если применимо
      usage: TokenUsage   # количество использованных токенов
      model: str
  ```
- [ ] **I.3.3.** `TokenUsage` — dataclass: `prompt_tokens`, `completion_tokens`, `total_tokens`
- [ ] **I.3.4.** `src/llm_gemini.py` — `GeminiClient(LLMClient)`:
  - Использует `google-generativeai`
  - Поддержка `response_mime_type="application/json"` для JSON-mode
  - Поддержка Vision (передача изображений в base64)
  - Обработка ошибок API (retry с exponential backoff)
  - Возврат структурированного ответа
- [ ] **I.3.5.** `src/llm_claude.py` — `ClaudeClient(LLMClient)`:
  - Использует `anthropic`
  - Поддержка Vision через `content: [{"type": "image", ...}]`
  - Поддержка tool-use (function calling)
  - Retry с exponential backoff
- [ ] **I.3.6.** `src/llm_openai.py` — `OpenAIClient(LLMClient)`:
  - Использует `openai`
  - Поддержка JSON-mode
  - Поддержка function calling
  - Retry с exponential backoff
- [ ] **I.3.7.** Фабрика `LLMClient.create(config: Config) -> LLMClient`:
  - Выбор клиента по `config.llm_model`
  - Создание клиента с API-ключом из конфига
- [ ] **I.3.8.** Общий retry-декоратор/миксин для API-запросов:
  - Exponential backoff: 1s → 2s → 4s → 8s
  - Максимум 3 попытки
  - Логирование каждой попытки
- [ ] **I.3.9.** Тесты: `test_llm_client.py`:
  - Юнит-тесты с моками (без реальных API-вызовов)
  - Тест сериализации/десериализации ответов
  - Тест фабрики клиентов

**Поставляемый результат:** Агент умеет отправлять запросы к Gemini/Claude/GPT/DeepSeek и получать ответы. ✅

### I.4. UI Parser (Day 3–4)

- [ ] **I.4.1.** `src/ui_parser.py` — класс `UIParser`:
  ```python
  class UIParser:
      def parse_dump(self, xml_string: str) -> Screen: ...
      def filter_interactive(self, screen: Screen) -> Screen: ...
      def find_element(self, screen: Screen, **criteria) -> Element | None: ...
      def to_llm_context(self, screen: Screen, max_elements: int = 50) -> str: ...
  ```
- [ ] **I.4.2.** Dataclass-модели:
  ```python
  @dataclass
  class Screen:
      package: str
      activity: str
      resolution: tuple[int, int]   # (1080, 2400)
      elements: list[Element]
      raw_xml: str                  # оригинальный XML (опционально)
  
  @dataclass
  class Element:
      index: int
      class_name: str               # android.widget.Button
      text: str
      content_desc: str
      resource_id: str
      bounds: tuple[int, int, int, int]  # (x1, y1, x2, y2)
      center: tuple[int, int]       # ((x1+x2)//2, (y1+y2)//2) — предвычисленный
      clickable: bool
      focusable: bool
      enabled: bool
      scrollable: bool
      checkable: bool
      checked: bool
      is_password: bool
      children_count: int
  ```
- [ ] **I.4.3.** Парсинг XML через `lxml.etree`:
  - Извлечение всех `node` элементов
  - Рекурсивный обход дерева с подсчётом `children_count`
  - Фильтрация: исключение невидимых элементов, элементов без текста и экшена
  - Предвычисление `center` координат из `bounds`
- [ ] **I.4.4.** `filter_interactive()` — оставляет только кликабельные, фокусируемые и элементы с текстом
- [ ] **I.4.5.** `find_element()` — поиск по атрибутам:
  - `text="Войти"`, `resource_id="com.app:id/login_btn"`, `class_name="android.widget.Button"`
  - Частичное совпадение: `text_contains="Вход"`
- [ ] **I.4.6.** `to_llm_context()` — преобразование в текстовый формат для LLM:
  - Минимизация токенов: убрать поля с дефолтными значениями
  - Ограничение количества элементов (`max_elements`)
  - Приоритет: сначала кликабельные, затем фокусируемые, затем остальные
- [ ] **I.4.7.** Подготовка тестовых XML-дампов:
  - `tests/fixtures/home_screen.xml` — домашний экран
  - `tests/fixtures/chrome_browser.xml` — Chrome
  - `tests/fixtures/youtube_search.xml` — YouTube
  - `tests/fixtures/settings.xml` — Настройки
  - `tests/fixtures/empty_screen.xml` — пустой/ошибка дампа
- [ ] **I.4.8.** Тесты: `test_ui_parser.py`:
  - Парсинг всех фикстур
  - Проверка корректности `bounds`, `center`, `children_count`
  - Тест `filter_interactive` (должны остаться только кликабельные)
  - Тест `find_element` (точное и частичное совпадение)
  - Тест `to_llm_context` (проверка формата и ограничения max_elements)
  - Тест на пустой/битый XML

**Поставляемый результат:** UI-дерево парсится, находится нужный элемент, готово для передачи в LLM. ✅

### I.5. Executor — исполнение команд (Day 4–6)

- [ ] **I.5.1.** `src/executor.py` — класс `Executor`:
  ```python
  class Executor:
      def __init__(self, env: Environment): ...
      async def execute(self, action: Action, timeout: int = 10) -> ActionResult: ...
      async def tap(self, x: int, y: int) -> ActionResult: ...
      async def long_press(self, x: int, y: int, duration_ms: int = 1000) -> ActionResult: ...
      async def swipe(self, x1, y1, x2, y2, duration_ms: int = 300) -> ActionResult: ...
      async def input_text(self, text: str) -> ActionResult: ...
      async def press_key(self, key: str) -> ActionResult: ...  # BACK, HOME, ENTER, RECENT
      async def launch_app(self, package: str, activity: str | None = None) -> ActionResult: ...
      async def wait(self, ms: int) -> ActionResult: ...
      async def run_shell(self, command: str) -> ActionResult: ...
  ```
- [ ] **I.5.2.** `Action` — dataclass (валидируется через Pydantic):
  ```python
  class Action(BaseModel):
      action: Literal["tap", "swipe", "long_press", "input_text", "press_key",
                       "launch_app", "wait", "screenshot", "shell", "done", "fail"]
      params: dict = {}
  ```
- [ ] **I.5.3.** `ActionResult` — dataclass:
  ```python
  @dataclass
  class ActionResult:
      success: bool
      action: Action
      output: str          # stdout / описание результата
      error: str | None
      duration_ms: float
      screenshot_before: bytes | None
      screenshot_after: bytes | None
  ```
- [ ] **I.5.4.** Реализация `tap(x, y)`:
  - Вызов `env.exec_adb(f"input tap {x} {y}")`
  - Проверка кода возврата
  - Логирование координат и результата
- [ ] **I.5.5.** Реализация `swipe(x1, y1, x2, y2, duration)`:
  - Вызов `env.exec_adb(f"input swipe {x1} {y1} {x2} {y2} {duration}")`
  - Для прокрутки экрана (scrolling)
- [ ] **I.5.6.** Реализация `input_text(text)`:
  - Экранирование спецсимволов: пробелы → `%s`, кавычки → экранирование
  - Вызов `env.exec_adb(f"input text '{escaped_text}'")`
  - Альтернатива для сложного текста: через `am broadcast -a ADB_INPUT_TEXT --es msg '...'`
- [ ] **I.5.7.** Реализация `press_key(key)`:
  - Маппинг: `BACK=4`, `HOME=3`, `ENTER=66`, `RECENT=187`, `MENU=82`
  - Вызов `env.exec_adb(f"input keyevent {keycode}")`
- [ ] **I.5.8.** Реализация `launch_app(package, activity=None)`:
  - Если activity указан: `am start -n package/activity`
  - Если нет: `monkey -p package -c android.intent.category.LAUNCHER 1`
- [ ] **I.5.9.** Реализация `wait(ms)`:
  - `asyncio.sleep(ms / 1000)`
  - Не требует ADB
- [ ] **I.5.10.** Реализация `run_shell(command)`:
  - Прокси к `env.run_shell(command)`
  - Проверка на опасные паттерны (через Guard)
- [ ] **I.5.11.** Тесты: `test_executor.py`:
  - Каждый метод с мок-окружением
  - Тест экранирования спецсимволов в input_text
  - Тест маппинга ключей в press_key
  - Тест таймаута команд
  - Тест обработки ошибок ADB (device offline, permission denied)

**Поставляемый результат:** Executor выполняет все типы команд, мокируются и тестируются. ✅

### I.6. Guard — валидатор безопасности (Day 6–7)

- [ ] **I.6.1.** `src/guard.py` — класс `Guard`:
  ```python
  class Guard:
      def __init__(self, safety_mode: str = "strict"): ...
      def check(self, action: Action) -> GuardResult: ...
      def request_user_confirmation(self, action: Action) -> bool: ...
      def add_custom_rule(self, pattern: str, level: DangerLevel) -> None: ...
  ```
- [ ] **I.6.2.** `DangerLevel` — enum: `GREEN`, `YELLOW`, `RED`
- [ ] **I.6.3.** `GuardResult` — dataclass:
  ```python
  @dataclass
  class GuardResult:
      allowed: bool
      level: DangerLevel
      requires_confirmation: bool
      reason: str
  ```
- [ ] **I.6.4.** Классификация действий по умолчанию:

  | Действие | Уровень |
  |----------|---------|
  | `tap`, `swipe`, `long_press`, `input_text`, `wait`, `screenshot`, `done`, `fail` | GREEN |
  | `press_key`, `launch_app`, `shell` (чтение: ls, cat, ps, df, du, grep, find) | YELLOW |
  | `shell` (запись/удаление), `pm install/uninstall`, действия с финансами, SMS, звонки | RED |

- [ ] **I.6.5.** Список запрещённых shell-паттернов:
  - `rm -rf /`, `dd if=`, `mkfs.`, `:(){ :|:& };:`, `chmod 777 /`
  - `mount -o remount`, `reboot`, `poweroff`, `halt`, `shutdown`
  - `pm uninstall` (системные пакеты), `settings put secure` (критические)
- [ ] **I.6.6.** Режимы безопасности:
  - `strict` — RED требует подтверждения пользователя
  - `normal` — RED блокируется с предупреждением (подтверждение — только через CLI)
  - `permissive` — всё разрешено (только для тестов на эмуляторе!)
- [ ] **I.6.7.** Механизм подтверждения пользователем:
  - Вывод в CLI: `⚠️ Действие требует подтверждения: rm -rf /data/logs. Разрешить? [y/N]`
  - Таймаут ожидания: 30 секунд, по умолчанию — отказ
- [ ] **I.6.8.** Пользовательские правила:
  - Файл `~/.lldroid/rules.json` — пользователь может добавить свои правила
  - Формат: `[{"pattern": "rm -rf /tmp/*", "level": "YELLOW"}]`
- [ ] **I.6.9.** Тесты: `test_guard.py`:
  - Проверка классификации всех типов действий
  - Проверка запрещённых паттернов
  - Проверка режимов безопасности (strict/normal/permissive)
  - Проверка загрузки пользовательских правил
  - Интеграционный тест: Executor → Guard → блокировка RED-действия

**Поставляемый результат:** Опасные действия перехватываются, пользователь подтверждает. ✅

### I.7. Context Manager — контекст задачи (Day 7–8)

- [ ] **I.7.1.** `src/context.py` — класс `Context`:
  ```python
  class Context:
      task: str                           # исходная задача
      steps: list[StepRecord]             # история шагов
      current_screen: Screen | None       # текущий UI-дамп
      current_screenshot: bytes | None    # текущий скриншот (PNG)
      step_number: int                    # номер текущего шага
  
      def add_step(self, record: StepRecord) -> None: ...
      def update_screen(self, screen: Screen) -> None: ...
      def to_llm_messages(self) -> list[dict]: ...
      def is_task_complete(self) -> bool: ...
      def get_error_context(self) -> str: ...
  ```
- [ ] **I.7.2.** `StepRecord` — dataclass:
  ```python
  @dataclass
  class StepRecord:
      step_number: int
      action: Action
      result: ActionResult
      screen_before: Screen | None
      screen_after: Screen | None
      timestamp: float
      error: str | None
  ```
- [ ] **I.7.3.** `to_llm_messages()` — сборка сообщений для LLM:
  - System prompt с задачей
  - Контекст: текущий экран (UI-дерево текстом, скриншот как base64 если нужно)
  - История: последние N шагов (по умолчанию 10)
  - Формат JSON — для JSON-mode LLM
- [ ] **I.7.4.** `is_task_complete()` — проверка, объявил ли LLM задачу выполненной (`action: "done"`)
- [ ] **I.7.5.** `get_error_context()` — сбор информации о последней ошибке для LLM (чтобы LLM скорректировал план)
- [ ] **I.7.6.** Ограничение размера контекста:
  - Максимум 10 последних шагов в истории
  - UI-дерево: максимум 50 элементов
  - Скриншот: сжатие JPEG до ~200KB перед base64
- [ ] **I.7.7.** Тесты: `test_context.py`:
  - Добавление шагов, ограничение истории
  - `to_llm_messages` — проверка формата и содержания
  - Проверка обрезки UI-дерева до 50 элементов
  - `is_task_complete` — done vs fail vs другое действие

**Поставляемый результат:** Контекст задачи собирается и готов для отправки в LLM. ✅

### I.8. Planner — ядро цикла агента (Day 8–11)

- [ ] **I.8.1.** `src/planner.py` — класс `Planner`:
  ```python
  class Planner:
      def __init__(self, config: Config, env: Environment, llm: LLMClient,
                   executor: Executor, ui_parser: UIParser, guard: Guard): ...
      async def run(self, task: str) -> PlanResult: ...
      async def step(self, context: Context) -> Action: ...
      async def verify(self, action: Action, before: Screen, after: Screen) -> bool: ...
      def format_result(self, context: Context) -> str: ...
  ```
- [ ] **I.8.2.** Главный цикл `run(task)`:

  ```
  ┌─────────────────────────────────────────┐
  │          PLANNER.run(task)               │
  │                                          │
  │  context = Context(task=task)            │
  │                                          │
  │  FOR step_number = 1..max_steps:         │
  │    ┌─────────────────────────────────┐   │
  │    │ 1. OBSERVE                       │   │
  │    │    - screen_before = env.get_    │   │
  │    │      ui_dump()                   │   │
  │    │    - parsed = ui_parser.parse()  │   │
  │    │    - screenshot = env.get_       │   │
  │    │      screenshot() (if needed)    │   │
  │    │    - context.update_screen()     │   │
  │    ├─────────────────────────────────┤   │
  │    │ 2. DECIDE                        │   │
  │    │    - messages = context.to_llm_  │   │
  │    │      messages()                  │   │
  │    │    - response = await llm.send_  │   │
  │    │      message(messages)           │   │
  │    │    - action = parse_json_        │   │
  │    │      response()                  │   │
  │    ├─────────────────────────────────┤   │
  │    │ 3. VALIDATE                      │   │
  │    │    - guard_result = guard.       │   │
  │    │      check(action)               │   │
  │    │    - if BLOCKED → error          │   │
  │    │    - if CONFIRMATION → ask user  │   │
  │    ├─────────────────────────────────┤   │
  │    │ 4. EXECUTE                       │   │
  │    │    - result = await executor.    │   │
  │    │      execute(action)             │   │
  │    │    - if error → log + retry     │   │
  │    ├─────────────────────────────────┤   │
  │    │ 5. VERIFY                        │   │
  │    │    - screen_after = env.get_     │   │
  │    │      ui_dump()                   │   │
  │    │    - compare_screens(before,     │   │
  │    │      after)                      │   │
  │    │    - update context              │   │
  │    ├─────────────────────────────────┤   │
  │    │ 6. CHECK TERMINATION             │   │
  │    │    - if action == "done" →       │   │
  │    │      return SUCCESS              │   │
  │    │    - if action == "fail" →       │   │
  │    │      return FAILURE              │   │
  │    │    - if error_count > 3 →        │   │
  │    │      return ERROR                │   │
  │    └─────────────────────────────────┘   │
  │  END FOR                                 │
  │                                          │
  │  return TIMEOUT (достигнут max_steps)    │
  └─────────────────────────────────────────┘
  ```

- [ ] **I.8.3.** `step()` — один шаг цикла: возвращает Action от LLM
- [ ] **I.8.4.** `verify()` — сравнение экранов до и после действия:
  - Сравнение `package`/`activity` (переключились ли на другое приложение?)
  - Сравнение количества элементов (изменился ли экран?)
  - Поиск ожидаемого текста/элемента в новом экране
- [ ] **I.8.5.** Обработка ошибок LLM:
  - LLM вернул не JSON → retry с указанием "ответь строго в JSON"
  - LLM вернул JSON без поля `action` → retry
  - LLM вернул неизвестное действие → retry
  - Три неудачных retry → пропуск шага, переход к следующему
- [ ] **I.8.6.** Retry-логика выполнения:
  - Ошибка ADB (device offline, таймаут) → повтор команды до 3 раз
  - Команда выполнена, но экран не изменился → запись в лог, продолжение
- [ ] **I.8.7.** `PlanResult` — dataclass:
  ```python
  @dataclass
  class PlanResult:
      success: bool
      task: str
      steps_completed: int
      total_duration_ms: float
      final_state: str        # "done" | "fail" | "timeout" | "error"
      error: str | None
      context: Context        # полный контекст для отладки
  ```
- [ ] **I.8.8.** Тесты: `test_planner.py`:
  - Интеграционный тест с MockEnvironment + мок-LLM:
    - Сценарий "открой Chrome": launch_app → wait → done
    - Сценарий "найди и нажми кнопку": observe → tap → verify → done
    - Сценарий с ошибкой: LLM возвращает битый JSON → retry → успех
  - Тест таймаута (max_steps=3, LLM не завершает задачу)
  - Тест блокировки Guard (RED-действие в плане)
  - Тест retry при ошибке ADB (3 попытки, затем fail)

**Поставляемый результат: ПОЛНЫЙ РАБОТАЮЩИЙ ЦИКЛ АГЕНТА на ПК с MockEnvironment.** ✅🎉

### I.9. Tools Registry — Function Calling (Day 11–12)

- [ ] **I.9.1.** `src/tools.py` — класс `ToolsRegistry`:
  ```python
  class ToolsRegistry:
      def __init__(self, executor: Executor): ...
      def get_tools_schema(self) -> list[dict]: ...
          # OpenAI/Gemini function-calling schema
      def execute_tool(self, name: str, arguments: dict) -> ToolResult: ...
  ```
- [ ] **I.9.2.** Определение инструментов (tool definitions) для LLM:
  ```json
  [
    {
      "name": "tap",
      "description": "Нажать на элемент по координатам (x, y)",
      "parameters": {
        "x": {"type": "integer", "description": "X координата"},
        "y": {"type": "integer", "description": "Y координата"}
      }
    },
    {
      "name": "swipe",
      "description": "Свайп (прокрутка) от (x1,y1) до (x2,y2)",
      "parameters": {
        "x1": "int", "y1": "int", "x2": "int", "y2": "int",
        "duration_ms": "int (default 300)"
      }
    },
    {
      "name": "input_text",
      "description": "Ввести текст в текущее поле ввода",
      "parameters": {"text": {"type": "string"}}
    },
    {
      "name": "launch_app",
      "description": "Запустить приложение по package name",
      "parameters": {"package": {"type": "string"}}
    },
    {
      "name": "press_key",
      "description": "Нажать системную клавишу",
      "parameters": {"key": {"type": "string", "enum": ["BACK", "HOME", "ENTER", "RECENT"]}}
    },
    {
      "name": "wait",
      "description": "Подождать указанное количество миллисекунд",
      "parameters": {"ms": {"type": "integer"}}
    },
    {
      "name": "take_screenshot",
      "description": "Сделать скриншот для визуальной проверки",
      "parameters": {}
    },
    {
      "name": "run_shell",
      "description": "Выполнить shell-команду",
      "parameters": {"command": {"type": "string"}}
    },
    {
      "name": "done",
      "description": "Отметить задачу как выполненную",
      "parameters": {"summary": {"type": "string"}}
    },
    {
      "name": "fail",
      "description": "Сообщить о невозможности выполнить задачу",
      "parameters": {"reason": {"type": "string"}}
    }
  ]
  ```
- [ ] **I.9.3.** `execute_tool(name, args)` — маршрутизация:
  - `tap` → `executor.tap(x, y)`
  - `swipe` → `executor.swipe(x1, y1, x2, y2, duration_ms)`
  - `input_text` → `executor.input_text(text)`
  - ...и т.д.
- [ ] **I.9.4.** Интеграция с LLM:
  - Gemini: передача `tools` в конфигурации запроса → обработка `functionCall` в ответе
  - Claude: передача `tools` → обработка `tool_use` блоков
  - OpenAI: передача `tools` → обработка `tool_calls`
- [ ] **I.9.5.** Тест: `test_tools.py` — проверка схемы, вызов каждого инструмента через мок-Executor

**Поставляемый результат:** LLM вызывает инструменты в нативном формате function-calling вместо парсинга JSON. ✅

### I.10. Точка входа — CLI (Day 12–13)

- [ ] **I.10.1.** `src/main.py` — асинхронная точка входа:
  ```python
  async def main():
      config = Config.from_env()
      env = Environment.create(config)
      llm = LLMClient.create(config)
      executor = Executor(env)
      ui_parser = UIParser()
      guard = Guard(config.safety_mode)
      
      planner = Planner(config, env, llm, executor, ui_parser, guard)
      
      print("LLDroid agent ready. Type your task or /quit")
      
      while True:
          task = input("> ")
          if task.strip() == "/quit":
              break
          result = await planner.run(task)
          print(planner.format_result(result))
  ```
- [ ] **I.10.2.** Красивый вывод через `rich`:
  - Прогресс-бар шагов
  - Цветной вывод: зелёный (успех), жёлтый (предупреждение), красный (ошибка)
  - Таблица истории шагов
- [ ] **I.10.3.** Аргументы командной строки:
  - `--task "текст задачи"` — одноразовый запуск
  - `--model gemini` — выбор модели
  - `--env mock` — принудительное окружение
  - `--verbose` — DEBUG-логи в stdout
- [ ] **I.10.4.** Ctrl+C — корректное завершение с выводом текущего состояния
- [ ] **I.10.5.** Тест: интеграционный тест `main` с MockEnvironment и мок-LLM

**Поставляемый результат:** Агент запускается одной командой, принимает задачу, выполняет. ✅

---

## ФАЗА II: Среда исполнения и управление устройством

**Срок:** 2 недели  
**Цель:** Запуск агента на реальном Android-устройстве через Termux.

### II.1. TermuxEnvironment — полная реализация (Day 1–4)

- [ ] **II.1.1.** Завершить `src/env_termux.py`:
  - `run_shell` через `subprocess.run` с таймаутом
  - `exec_adb` — вызов ADB из Termux (путь к ADB или использование встроенного)
  - `get_ui_dump` — вызов `uiautomator dump /dev/stdout` и чтение stdout
  - `get_screenshot` — вызов `screencap -p` и захват PNG
  - Обработка ошибок: устройство не подключено, нет разрешений, таймаут
- [ ] **II.1.2.** Альтернативный режим без ADB (если ADB недоступен в Termux):
  - Использование Accessibility Service (через отдельное приложение-мост)
  - Использование Termux:API для симуляции нажатий (`termux-infrared-transmit`?)
  - *Фолбек:* запрос разрешения на ADB-over-TCP с другого устройства/ПК
- [ ] **II.1.3.** Тестирование на реальном устройстве:
  - Каждая команда (`input tap`, `screencap`, `uiautomator dump`) — ручная проверка
  - Замер скорости: время снятия дампа, время скриншота, время выполнения tap
  - Таблица производительности:
    | Команда | Среднее время |
    |---------|---------------|
    | `uiautomator dump` | ? ms |
    | `screencap -p` | ? ms |
    | `input tap` | ? ms |
    | `input text` | ? ms |
    | `am start` | ? ms |

### II.2. Скрипты деплоя и синхронизации (Day 4–5)

- [ ] **II.2.1.** `scripts/deploy.sh` — деплой кода на устройство:
  ```bash
  # 1. Остановить текущий процесс агента
  # 2. Синхронизировать src/ через rsync/adb push на устройство
  # 3. Установить зависимости pip
  # 4. Запустить агент
  ```
- [ ] **II.2.2.** Альтернатива: запуск агента с ПК по ADB:
  - Код на ПК, выполнение команд через `adb shell`
  - Плюсы: быстрая итерация разработки
  - Минусы: нужен USB/Wi-Fi ADB
- [ ] **II.2.3.** Автоматическое определение способа подключения:
  - Если есть `adb devices` → режим с ПК (PC-ADB Environment?)
  - Если запущено в Termux → прямое выполнение
- [ ] **II.2.4.** Создание `PCADBEnvironment` (или адаптация `TermuxEnvironment`):
  - `exec_adb` → `adb shell <command>` (с ПК)
  - `get_ui_dump` → `adb shell uiautomator dump /dev/stdout`
  - `get_screenshot` → `adb exec-out screencap -p`

### II.3. Тестирование на реальных сценариях (Day 5–10)

- [ ] **II.3.1.** Сценарий 1: «Открой Chrome и перейди на example.com»
  - launch_app(chrome) → wait → tap(url_bar) → input_text("example.com") → press_key(ENTER) → wait → done
- [ ] **II.3.2.** Сценарий 2: «Открой Настройки → О телефоне → найди версию Android»
  - launch_app(settings) → scroll → tap("О телефоне") → read_screen → done
- [ ] **II.3.3.** Сценарий 3: «Напиши в Keep заметку "Купить молоко"»
  - launch_app(keep) → tap(new_note) → input_text("Купить молоко") → press_key(BACK) → done
- [ ] **II.3.4.** Сценарий 4: «Сделай скриншот и сохрани в файл»
  - screenshot → shell("mv ... /sdcard/") → done
- [ ] **II.3.5.** Сценарий 5: «Подключись к Wi-Fi сети Guest с паролем 12345678»
  - launch_app(settings) → tap("Wi-Fi") → tap("Guest") → input_text("12345678") → tap("Подключить") → done
- [ ] **II.3.6.** Для каждого сценария:
  - Запись лога всех шагов
  - Замер общего времени выполнения
  - Запись количества токенов (prompt + completion)
  - Оценка стоимости (для платных API)
  - Запись ошибок и ретраев
- [ ] **II.3.7.** Создание бенчмарка: `scripts/benchmark.py`
  - Запуск всех сценариев
  - Таблица результатов: время, токены, стоимость, успешность
  - Повтор 3 раза для стабильности метрик

### II.4. Оптимизация производительности (Day 10–12)

- [ ] **II.4.1.** UI-дерево: исключение системных элементов (status bar, nav bar, клавиатура)
- [ ] **II.4.2.** UI-дерево: сжатие через удаление избыточных атрибутов
- [ ] **II.4.3.** Скриншоты: сжатие JPEG до ~200KB, ресайз до 720p если >1080p
- [ ] **II.4.4.** Кэширование: не отправлять UI-дерево повторно, если оно не изменилось с прошлого шага
- [ ] **II.4.5.** Асинхронность: снятие дампа И скриншота параллельно
- [ ] **II.4.6.** Батчинг: если LLM возвращает несколько действий, выполнить их пачкой с верификацией в конце
- [ ] **II.4.7.** Замер эффекта оптимизаций: таблица до/после

---

## ФАЗА III: Безопасность, надёжность и расширенные возможности

**Срок:** 1–2 недели  
**Цель:** Продакшн-реди надёжность, безопасность, мониторинг.

### III.1. Продвинутая безопасность (Day 1–3)

- [ ] **III.1.1.** Шифрование секретов:
  - API-ключи шифруются при хранении (Android Keystore / файл с правами 600)
  - Парольная фраза для расшифровки при старте (опционально)
- [ ] **III.1.2.** Песочница (sandbox):
  - Ограничение `run_shell`: разрешён только список команд и путей
  - Запрет записи вне разрешённых директорий (`/sdcard/lldroid/`, `~/`)
  - Запрет сетевых запросов на неразрешённые хосты (опционально)
- [ ] **III.1.3.** Аудит действий:
  - Каждое действие записывается в аудит-лог (`audit.log`)
  - Журнал: `[timestamp] ACTION: tap(540, 960) | LEVEL: GREEN | RESULT: OK`
  - Ротация логов (макс. 10MB, макс. 5 файлов)
- [ ] **III.1.4.** Уведомления:
  - Push-уведомление при RED-действии (требуется подтверждение)
  - Уведомление при завершении длительной задачи
  - Уведомление при ошибке/прерывании

### III.2. Надёжность и восстановление (Day 3–5)

- [ ] **III.2.1.** Сохранение состояния (checkpoint):
  - Каждые N шагов (по умолчанию 5) — сохранение Context в файл
  - При перезапуске — восстановление из checkpoint
  - Формат: JSON + скриншоты в отдельных файлах
- [ ] **III.2.2.** Watchdog:
  - Поток-наблюдатель, который проверяет, что Agent Loop не завис
  - Если шаг длится >2x `step_timeout_seconds` → принудительный переход к следующему
- [ ] **III.2.3.** Graceful degradation:
  - Если `uiautomator dump` не сработал → fallback на скриншот + Vision
  - Если скриншот не сработал → работа только с UI-деревом
  - Если ADB отвалился → попытка переподключения
- [ ] **III.2.4.** Health-check эндпоинт (для мониторинга):
  - HTTP-сервер на localhost
  - `GET /health` → `{"status": "ok", "steps_completed": 42, "current_task": "..."}`
  - `GET /status` → детальный статус

### III.3. Терминальные/Action-ориентированные сценарии (Day 5–8)

- [ ] **III.3.1.** Сценарий: «Установи APK из URL»
  - shell("curl -o /sdcard/app.apk https://example.com/app.apk")
  - shell("pm install /sdcard/app.apk")
  - ⚠️ RED-действие, требуется подтверждение
- [ ] **III.3.2.** Сценарий: «Подключись по SSH к серверу и выполни деплой»
  - shell("ssh user@host 'cd /app && git pull && docker-compose up -d'")
  - ⚠️ RED-действие (удалённый shell), требуется подтверждение
- [ ] **III.3.3.** Сценарий: «Собери логи и отправь на email»
  - shell("logcat -d > /sdcard/logs.txt")
  - launch_app(gmail) → compose → attach → input_text → send
- [ ] **III.3.4.** Сценарий: «Авто-ответ в Telegram на сообщения от Мамы»
  - launch_app(telegram) → tap("Мама") → read_last_message → type_response → send → done
- [ ] **III.3.5.** Сценарий: «Вызови скорую если на часах низкий пульс»
  - get_heart_rate() → if < threshold → make_call("103") — RED, подтверждение!
  - *Только с предварительно настроенным триггером и подтверждением*

### III.4. Логирование и мониторинг (Day 8–9)

- [ ] **III.4.1.** Структурированное логирование (JSON-lines):
  ```json
  {"ts": "2026-01-01T12:00:00", "level": "INFO", "module": "planner", "event": "step_start", "step": 5}
  {"ts": "2026-01-01T12:00:01", "level": "INFO", "module": "executor", "event": "action", "action": "tap", "x": 540, "y": 960}
  {"ts": "2026-01-01T12:00:02", "level": "INFO", "module": "planner", "event": "step_end", "step": 5, "result": "success", "duration_ms": 1500}
  ```
- [ ] **III.4.2.** Метрики:
  - Количество выполненных задач (всего / успешно / с ошибкой)
  - Среднее время выполнения задачи
  - Среднее количество шагов на задачу
  - Расход токенов (prompt / completion / total / стоимость)
  - Количество подтверждений безопасности (GREEN / YELLOW / RED)
- [ ] **III.4.3.** Экспорт метрик в Prometheus-формат (`GET /metrics`)

### III.5. Обработка Vision (Day 9–10)

- [ ] **III.5.1.** Логика включения Vision:
  - UI-дерево содержит <5 видимых элементов → скорее всего игра/видео → включить Vision
  - LLM запросил скриншот (`take_screenshot` в ответе) → включить Vision
  - Явный флаг `--vision` при запуске → всегда со скриншотом
- [ ] **III.5.2.** Подготовка изображения для Vision:
  - Сжатие до ~200KB
  - Конвертация в JPEG если PNG
  - Base64-кодирование
- [ ] **III.5.3.** Включение изображения в контекст LLM:
  - Gemini: `{"inlineData": {"mimeType": "image/jpeg", "data": "<base64>"}}`
  - Claude: `{"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": "<base64>"}}`
  - OpenAI: `{"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,<base64>"}}`
- [ ] **III.5.4.** Аннотирование скриншота:
  - Наложение bounding box'ов элементов (из UI-дерева) на скриншот
  - Нумерация элементов для ссылок LLM: "нажми на элемент #5"
  - Библиотека: Pillow (`ImageDraw`)

---

## ФАЗА IV: Сборка, пакетирование и будущее

**Срок:** 2–3 недели  
**Цель:** Превратить прототип в продукт, которым можно делиться.

### IV.1. Сборка Termux-пакета (Day 1–3)

- [ ] **IV.1.1.** Создание установочного скрипта `install.sh`:
  ```bash
  pkg install python git -y
  pip install -r requirements.txt
  cp lldroid /data/data/com.termux/files/usr/bin/lldroid
  chmod +x /data/data/com.termux/files/usr/bin/lldroid
  ```
- [ ] **IV.1.2.** Команда `lldroid` в Termux:
  - `lldroid run "открой хром"` — одноразовая задача
  - `lldroid shell` — интерактивный режим
  - `lldroid --model claude --task "..."` — выбор модели
  - `lldroid status` — статус агента
  - `lldroid config` — настройка (API-ключи, безопасность)
- [ ] **IV.1.3.** Автозапуск при старте Termux (через `.bashrc`)
- [ ] **IV.1.4.** Проверка зависимостей при старте

### IV.2. Подготовка к нативному Android-приложению (Day 3–7)

- [ ] **IV.2.1.** Проектирование архитектуры нативного приложения:
  - Kotlin + Jetpack Compose
  - Встроенный Python (Chaquopy или подобное)
  - Или: Kotlin-реализация ядра (переписывание Planner на Kotlin)
- [ ] **IV.2.2.** Компоненты Android-приложения:
  ```
  app/
  ├── MainActivity.kt          # основная активность, UI
  ├── AgentService.kt          # foreground service для фоновой работы
  ├── AccessibilityService.kt  # сервис специальных возможностей
  ├── AdbBridge.kt             # мост к ADB (беспроводная отладка)
  ├── AgentCore.kt             # ядро агента (порт Python или нативный)
  ├── PreferencesScreen.kt     # экран настроек
  └── NotificationHelper.kt    # управление уведомлениями
  ```
- [ ] **IV.2.3.** `AccessibilityService`:
  - Получение UI-дерева без `uiautomator dump` (быстрее и надёжнее)
  - Эмуляция нажатий через `dispatchGesture`
  - Чтение текста с экрана
- [ ] **IV.2.4.** `AgentService` (foreground service):
  - Постоянное уведомление "LLDroid активен"
  - Wake Lock для предотвращения сна
  - Защита от убийства системой (приоритетный сервис)
- [ ] **IV.2.5.** Решение о портировании ядра:
  - **Вариант А:** Chaquopy — встроенный Python в Android-приложении (ядро остаётся на Python)
  - **Вариант Б:** Порт ядра на Kotlin (Planner, Executor, Guard и т.д.)
  - **Рекомендация:** Chaquopy для MVP нативного приложения; позже — порт на Kotlin

### IV.3. Тестирование и стабилизация (Day 7–12)

- [ ] **IV.3.1.** CI/CD на GitHub Actions:
  ```yaml
  # .github/workflows/test.yml
  name: Tests
  on: [push, pull_request]
  jobs:
    test:
      runs-on: ubuntu-latest
      steps:
        - uses: actions/checkout@v4
        - uses: actions/setup-python@v5
          with: { python-version: '3.11' }
        - run: pip install -r requirements.txt
        - run: pytest --cov=src --cov-report=term-missing
        - run: ruff check src/
        - run: mypy src/
  ```
- [ ] **IV.3.2.** Целевое покрытие тестами: >80%
- [ ] **IV.3.3.** E2E-тесты на эмуляторе Android:
  - GitHub Actions с Android Emulator
  - Запуск агента на эмуляторе с MockEnvironment, но реальным ADB
- [ ] **IV.3.4.** Тестирование на разнообразных устройствах:
  - Samsung (One UI)
  - Xiaomi (MIUI/HyperOS)
  - Google Pixel (stock Android)
  - Разные версии Android (10, 11, 12, 13, 14, 15)
  - Разные разрешения экрана (1080p, 1440p)
- [ ] **IV.3.5.** Баг-башинг: 2–3 дня только на поиск и исправление багов

### IV.4. Документация (Day 10–12)

- [ ] **IV.4.1.** `docs/README.md` — общее описание проекта для GitHub
- [ ] **IV.4.2.** `docs/installation.md` — установка и настройка на устройстве
- [ ] **IV.4.3.** `docs/usage.md` — руководство пользователя с примерами
- [ ] **IV.4.4.** `docs/api-reference.md` — описание модулей и API агента
- [ ] **IV.4.5.** `docs/contributing.md` — как контрибьютить
- [ ] **IV.4.6.** `docs/security.md` — модель безопасности
- [ ] **IV.4.7.** `docs/architecture.md` — архитектура (из ТЗ, адаптированная)
- [ ] **IV.4.8.** Запись демо-видео (2–3 минуты):
  - Запуск агента
  - Выполнение 2–3 сценариев
  - Демонстрация подтверждения опасных действий

### IV.5. Google Play и Open Beta (Day 12–15)

- [ ] **IV.5.1.** Подготовка Android-пакета:
  - Подписание APK/AAB
  - ProGuard/R8 обфускация
  - Проверка на соответствие требованиям Google Play
- [ ] **IV.5.2.** Страница приложения в Google Play:
  - Скриншоты
  - Описание
  - Privacy Policy (обязательно для Accessibility Service!)
- [ ] **IV.5.3.** Open Beta Testing:
  - Закрытая группа тестировщиков (50–100 человек)
  - Сбор фидбека через Google Play Console + форму
  - Быстрые итерации по фидбеку
- [ ] **IV.5.4.** Формирование community:
  - Telegram-канал / Discord-сервер
  - Обсуждение фич, багов, сценариев использования

---

## ФАЗА V (в перспективе): Развитие продукта

### V.1. Мультимодальность
- [ ] Распознавание речи (голосовые задачи)
- [ ] Текстовый ответ голосом (TTS)
- [ ] Видеопоток с камеры для анализа окружения

### V.2. Интеграции
- [ ] Tasker-плагин (триггеры: время, местоположение, событие)
- [ ] IFTTT / Zapier-подобные цепочки
- [ ] API для внешних вызовов (REST/gRPC)

### V.3. Обучение и адаптация
- [ ] Запись макросов (пользователь выполняет действие → агент запоминает)
- [ ] Few-shot обучение на повторяющихся задачах
- [ ] Персонализация под стиль пользователя

### V.4. Мультиагентность
- [ ] Параллельное выполнение независимых подзадач
- [ ] Роль-специфичные агенты (браузер-агент, мессенджер-агент, файловый-агент)

---

## Сводная временная шкала

| Фаза | Название | Срок | Ключевой результат |
|------|----------|------|-------------------|
| 0 | Подготовка | Неделя 1 | Скелет проекта, окружение разработчика |
| I | Python-ядро | Недели 2–4 | Работающий Agent Loop на ПК (MockEnvironment) |
| II | Среда и UI | Недели 5–6 | Агент работает на реальном устройстве через Termux |
| III | Безопасность и надёжность | Недели 7–8 | Продакшн-реди: guard, аудит, мониторинг, Vision, E2E |
| IV | Сборка и релиз | Недели 9–11 | Termux-пакет, нативное приложение, Google Play OBT |
| V | Будущее | TBD | Мультимодальность, интеграции, мультиагентность |

---

## Ключевые метрики успеха для MVP

| Метрика | Цель |
|---------|------|
| Время от команды до первого действия | < 3 сек |
| Успешность выполнения простых сценариев (open app + tap) | > 90% |
| Среднее количество шагов на задачу | < 10 |
| Количество блокированных опасных действий | 0 false negatives |
| Покрытие кода тестами | > 80% |
| Время работы без сбоев (на устройстве) | > 1 час |
| Токенов на простую задачу | < 5000 |
