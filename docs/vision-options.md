# Vision modes — альтернативные способы реализации зрения

Проблема: на Xiaomi HyperOS AccessibilityService отдаёт деградированное дерево
(только корневой элемент, `children: 1`) — текст/desc/clickable пустые, агент «слепой».

Текущее состояние: работает `dumpCoords`-фоллбек (классы + координаты элементов),
но без текста агент не понимает содержимое экрана.

В приложении уже есть выбор режима в Settings (настройка `VisionMode` в
`SettingsManager`), сейчас все альтернативные режимы — заглушки.

## Сравнение вариантов

| Способ | Плюсы | Минусы | Шанс на Xiaomi |
|--------|-------|--------|----------------|
| 1. **`uiautomator dump` через Shizuku** | Полное дерево (99+ элементов), текст+кликабельность — идеал | Нужно установить Shizuku, дать права через ADB, усложнение кода | ★★★★★ лучший |
| 2. **Screenshot + локальный OCR (Google ML Kit)** | Работает без интернета, ~200ms, даёт текст+позиции | Нужно добавить ML Kit зависимость, текст только без clickable/editable | ★★★★ |
| 3. **Screenshot + Vision LLM (DeepSeek/Gemini/GPT-4V)** | Понимает контекст UI, может описать элементы и координаты | 1-3s за кадр, тратит токены, нужен интернет | ★★★ |
| 4. **MediaProjection + ImageReader** | Быстрее чем screencap, поток кадров | Сложный код, диалог разрешения, не решает проблему понимания UI | ★★ |
| 5. **ADB-туннель с ПК** | Python-ядро уже работает через ADB | Требует USB/ADB подключения | ★★ |

## Рекомендация

Самый надёжный — **Shizuku + uiautomator dump**.
Shizuku даёт ADB-уровень shell из приложения, `uiautomator dump` выдаст
полное дерево как на эмуляторе.

Минус — пользователю нужно установить Shizuku и один раз через ADB запустить:

```
adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
```

## Реализация в приложении

`VisionMode` (enum в `app/src/main/java/com/lldroid/agent/VisionMode.kt`):

- `A11Y` — дерево AccessibilityService (на части прошивок урезано, компенсируется outlines + OCR-фолбеком)
- `SHIZUKU` — заглушка → реализовать через uiautomator dump
- `TESSERACT` — **реализовано** через Tesseract tess-two (`TesseractVisionProvider.kt`, rus+eng, кадры через системный `AccessibilityService.takeScreenshot`)
- `VISION_LLM` — заглушка → реализовать через vision-модель DeepSeek/Gemini/GPT-4V

ML Kit выпилен: latin-модель не читает кириллицу, а `screencap` из процесса
приложения не имеет доступа к экрану на API 29–36.

Каждый режим должен отдавать единый интерфейс `UiSnapshot` (список элементов
с координатами и текстом) для `AgentCore`.