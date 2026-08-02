# Статус проекта LLDroid

> Обновляется перед каждым коммитом. Описывает текущее состояние, что работает, что тестировалось.

---

## Последний коммит

`7f9d24e` — Phase II complete: all 5/5 scenarios pass, screenshot fix, encoding fix, vision fallback

## Что работает сейчас

| Уровень | Компонент | Файлы | Статус |
|---------|-----------|-------|--------|
| **Конфиг** | Загрузка из `.env`, 4 LLM-провайдера, 3 режима безопасности | `src/config.py` | ✅ |
| **Среды** | Mock (ПК), PCADB (adb с ПК), Termux (на устройстве), Native (заглушка) | `src/environment.py`, `env_mock.py`, `env_pcadb.py`, `env_termux.py`, `env_native.py` | ✅ |
| **LLM** | Gemini, Claude, OpenAI, DeepSeek + retry с exponential backoff | `src/llm_client.py`, `llm_gemini.py`, `llm_claude.py`, `llm_openai.py`, `llm_deepseek.py` | ✅ |
| **UI Parser** | XML uiautomator → Screen/Element, filter, search, LLM-формат | `src/ui_parser.py` | ✅ |
| **Executor** | tap, swipe, long_press, input_text, press_key, launch_app, wait, shell, screenshot, done, fail | `src/executor.py` | ✅ |
| **Guard** | GREEN/YELLOW/RED, запрещённые паттерны, 3 режима (strict/normal/permissive), пользовательские правила | `src/guard.py` | ✅ |
| **Context** | StepRecord, история (10 шагов), to_llm_messages (текст + vision) | `src/context.py` | ✅ |
| **Planner** | Agent Loop: observe→decide→validate→execute→verify→terminate | `src/planner.py` | ✅ |
| **Tools** | Function-calling схема для всех 11 экшенов | `src/tools.py` | ✅ |
| **CLI** | Аргументы --task --model --env --verbose, интерактивный режим, rich-вывод | `src/main.py` | ✅ |

## Конфигурация окружения

| Переменная | Значение | Описание |
|-----------|---------|----------|
| `LLM_MODEL` | `deepseek` | Используемый LLM |
| `DEEPSEEK_MODEL` | `deepseek-v4-pro` | Модель DeepSeek |
| `ENVIRONMENT` | `pcadb` | Среда исполнения |
| `SAFETY_MODE` | `permissive` | Режим безопасности (для тестов) |

## Доступные DeepSeek модели

| Модель | Тип |
|--------|-----|
| `deepseek-v4-flash` | Быстрая |
| `deepseek-v4-pro` | Основная |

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

## Известные ограничения

1. **DeepSeek не поддерживает Vision** — `image_url` вызывает 400 ошибку. Vision включается только для моделей с поддержкой изображений. При ошибке — fallback на text-only.
2. **uiautomator dump медленный** — 2.7с на захват. Не ускорен дальше без хуков Accessibility Service.
3. **TermuxEnvironment не протестирован** на реальном устройстве (требует ручной настройки Termux).
4. **Gemini SDK устарел** — используется `google-genai`, но API быстро меняется.

## Тесты

- **144 теста** (pytest)
- **ruff**: ошибок нет
- **mypy**: ошибок нет

## Ближайшие шаги по роадмапу

- **Фаза III**: Шифрование секретов, аудит-лог, Checkpoint/восстановление, Watchdog, Vision для совместимых моделей, структурированное логирование
