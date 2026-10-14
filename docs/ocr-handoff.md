# OCR Handoff — состояние на конец дня 14.10.2026

## Статус
Зрение через Tesseract НЕ работает: движок инициализируется, кадры живые,
но `getResultIterator()` всегда null → «(OCR не нашёл текст)» во всех приложениях.
Фикс отложен на завтра («на свежую голову»).

## Доказательства (сохранены)
- Лог: `C:\WorkData\LLDroid\lldroid_debug.log` (412 КБ, gitignored).
  Ключевые строки: `Tesseract: кадр 1220x2712, тёмных проб=2–110/200`,
  затем всегда `Tesseract: resultIterator is null`.
- Кадр: `C:\Users\rcat8\AppData\Local\Temp\opencode\ocr_debug.png` (286 КБ, настоящий PNG).
  Проверен глазами: обычный читаемый чат LLDroid, текста много — кадр НЕ чёрный.
  Вывод: скриншот в порядке, слепой сам движок/его использование.

## Что уже установлено (цепочка)
1. `screencap` из UID приложения не имеет доступа к экрану → кадры через
   системный `AccessibilityService.takeScreenshot()` (API 30+, флаг `canTakeScreenshot`).
2. tess-two 9.1.0 внутри = Tesseract 3.05 без LSTM → молчаливый `init failed`
   на `tessdata_fast`. Заменён на **Tesseract4Android 4.9.0** (Tesseract 5.5.1)
   через JitPack, модуль `-openmp`, координаты `cz.adaptech.tesseract4android`.
   В 4.9.0 нет `end()` — освобождение через `recycle()`.
3. Модели `rus+eng` (tessdata_fast, 7.6 МБ) вшиты в `app/src/main/assets/tessdata/`,
   при init копируются в `filesDir/tessdata` (атомарно через .tmp). Скачивание — запасной путь.
4. PSM выставлен в `PSM_AUTO` (по умолчанию был SINGLE_BLOCK — не годится для полного экрана UI).
5. Диагностика: `ocr_debug.png` в cacheDir + лог `кадр WxH, тёмных проб`, `confidence`.

## Гипотеза №1 на завтра (главная)
`getResultIterator()` зовём сразу после `setImage()`, без предварительного распознавания.
В Tesseract итератор без прогона Recognize/GetUTF8Text пуст → null.
Фикс: в `TesseractVisionProvider.getUiSummary` перед `resultIterator` вызвать
`tess.getUTF8Text()` (результат можно выкинуть, важен сам прогон), затем итерировать слова.
Файл: `app/src/main/java/com/lldroid/agent/TesseractVisionProvider.kt`, ~строки 100–140.
Проверить по логу появление `Tesseract: N слов` вместо `resultIterator is null`.

## Прочее (не забыть)
- `verify()` инвалидирует OCR-кэш (`invalidateCache`) — кэш TTL 1500мс только для подряд идущих чтений.
- `saveDebugShot` за флагом `DEBUG_SHOT = true` — выключить, когда OCR заработает.
- Статус Tesseract в настройках честный (Idle/Downloading/Ready/Failed).
- `ChatStore` пишет историю в `filesDir/chat_history.json` (атомарно, на IO).
- Устройство: Xiaomi Poco X6 Pro, `MJIJJBCQYTQKT45P`, ADB по USB; VPN на телефоне должен быть ВЫКЛЮЧЕН (мёртвый туннель ронял DNS).
- Сборка только JDK 17 (`JAVA_HOME=...jdk-17.0.17.10-hotspot`), `--no-daemon`.
- Коммиты на русском, `docs/STATUS.md` обновлять перед пушем.
- HEAD на момент записи: `b8d49cd` + `61887a3` (см. git log).

## Процедура проверки завтра
1. Пересобрать/переустановить APK, режим Tesseract, дождаться Ready.
2. Один таск → `adb logcat -d -s LLDroid:D` → искать `Tesseract: N слов`.
3. Кадр: `adb shell "run-as com.lldroid.agent cat cache/ocr_debug.png > /data/local/tmp/o.png" && adb pull /data/local/tmp/o.png` (pull напрямую, НЕ через `>` в PowerShell — бьёт бинарник).
