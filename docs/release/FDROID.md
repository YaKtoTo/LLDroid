# F-Droid: fastlane-метаданные, anti-features и reproducible build

## 1. Где лежат метаданные

Fastlane-структура для F-Droid уже в репозитории:

```text
fastlane/metadata/android/
├── en-US/
│   ├── title.txt
│   ├── short_description.txt
│   ├── full_description.txt
│   ├── changelogs/
│   │   ├── 16.txt
│   │   ├── 10000000.txt
│   │   ├── 10001000.txt
│   │   └── 10002000.txt
│   └── images/
│       ├── icon.png
│       └── phoneScreenshots/
└── ru-RU/
    ├── title.txt
    ├── short_description.txt
    ├── full_description.txt
    ├── changelogs/
    │   ├── 16.txt
    │   ├── 10000000.txt
    │   ├── 10001000.txt
    │   └── 10002000.txt
    └── images/
        ├── icon.png
        └── phoneScreenshots/
```

- `title.txt` — до 30 символов; `short_description.txt` — до 80; `full_description.txt` — до 4000;
- `changelogs/<versionCode>.txt` — заметки для конкретного `versionCode`;
- `images/icon.png` — 512×512 PNG; `phoneScreenshots/` — en из `docs/assets/screenshots/`, ru из `docs/assets/screenshots/ru/`.
- `changelogs/10000000.txt` — 1.0.0 (versionCode 10000000), `10001000.txt` — 1.0.1 (хотфикс Android 10–12), `10002000.txt` — 1.0.2 (Liquid Glass fallback на Android 10–12).
  Перед релизом обновите соответствующий файл под фактический состав изменений.

## 2. Anti-features

Для `com.lldroid.agent` в `fdroiddata` следует заявить:

| Anti-feature | Почему |
|--------------|--------|
| `NonFreeNet` | Основной сценарий — работа через проприетарные облачные LLM API (OpenAI, Anthropic Claude, Google Gemini, DeepSeek, NVIDIA NIM). Приложение поддерживает OpenAI-совместимые и локальные эндпоинты, но по умолчанию зависит от несвободных сетевых сервисов. |

Не заявляются:

- `Tracking` — в приложении нет аналитики, рекламы, crash-репортинга и собственных
  серверов; данные уходят только выбранному пользователем провайдеру/хосту.
- `NonFreeDeps`, `NonFreeAssets` — зависимости и ассеты под свободными лицензиями
  (Apache-2.0, MIT, BSD, LGPL/GPL; см. `THIRD_PARTY_NOTICES.txt`).
- `Ads` — рекламы нет.
- `KnownVulnerabilities` — известных неустранённых уязвимостей на момент релиза нет.

Дополнительно для ревью F-Droid:

- `AccessibilityService` — ключевая функция (управление устройством по задаче
  пользователя), а не скрытый сбор данных; сервис включается вручную в настройках
  Android, в манифесте есть `BIND_ACCESSIBILITY_SERVICE`.
- `MANAGE_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` — файловые инструменты
  агента и вложения в `/sdcard`; доступ запрашивается пользователем явно.
- `WRITE_SETTINGS`, `MODIFY_AUDIO_SETTINGS`, `VIBRATE`, `FOREGROUND_SERVICE`,
  `POST_NOTIFICATIONS` — системные действия агента, фоновый run и индикатор.

## 3. Metadata для fdroiddata (MR)

Готовый файл: [`docs/release/fdroiddata/com.lldroid.agent.yml`](fdroiddata/com.lldroid.agent.yml)
(в MR в `fdroiddata` он кладётся как `metadata/com.lldroid.agent.yml`).

Ключевые моменты:
- `commit` — полный SHA коммита тега `v1.0.2` (`44cac2e1acb6168c7baea80afa743fa5c5187d27`, versionName 1.0.2 / versionCode 10002000);
- `gradle: - yes` — у проекта нет flavor, fdroidserver сам запускает `assembleRelease`;
- `prebuild`: `chmod +x gradlew` (в git-е у `gradlew` режим 100644) и `local.properties`;
- `output`: `app/build/outputs/apk/release/app-release-unsigned.apk`;
- `AntiFeatures: NonFreeNet`; без переменных подписи `app/build.gradle.kts` собирает unsigned APK, подпись добавляет F-Droid;
- `scanignore` исключает крупные бинарные ассеты Debian/qemu/tessdata/legal из сканера исходников; лицензии описаны в `THIRD_PARTY_NOTICES.txt`;
- `UpdateCheckMode: Tags ^v\d+\.\d+\.\d+$` — только стабильные теги.

## 4. Reproducible build

Цель: из одного тега и одинакового окружения получается побайтно одинаковый
**неподписанный** APK (подпись отличается всегда — её сравнивают отдельно,
например через `apksigcopier`/`diffoscope`).

Каноническое окружение:

- JDK 17 (Temurin 17, как в CI);
- Android SDK: `platforms;android-35`, `build-tools;35.0.0`;
- Gradle 8.10 из wrapper, AGP 8.7.0, Kotlin 1.9.24 (не менять);
- чистая копия тега `v1.0.2`, без локальных изменений и без env подписи.

Сборка:

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk
git clone https://github.com/YaKtoTo/LLDroid.git
cd LLDroid
git checkout v1.0.2
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew clean assembleRelease --no-daemon --console=plain
cp app/build/outputs/apk/release/app-release-unsigned.apk lldroid-unsigned.apk
sha256sum lldroid-unsigned.apk
```

Повторите сборку во втором чистом каталоге/окружении (или сравните с результатом
сборки F-Droid до подписи):

```bash
diffoscope --text diffoscope.txt lldroid-unsigned-1.apk lldroid-unsigned-2.apk
# или для подписанного upstream APK:
apksigcopier compare --unsigned lldroid-unsigned.apk app-release.apk
```

Если diff показывает отличия:

- проверьте, что совпадают JDK, build-tools, Gradle wrapper и `local.properties`
  (путь SDK не должен попадать в APK; он попадает только в debug-символы, проверьте);
- запускайте с `--no-daemon` и без `~/.gradle/init.d`-скриптов;
- убедитесь, что не заданы `LLDROID_KEYSTORE_*` (подпись меняет `META-INF`);
- при отличиях метаданных AGP можно добавить в release-конфигурацию
  `dependenciesInfo { includeInApk = false }` (не сделано по умолчанию, чтобы не
  менять debug-сборку и текущее поведение).

## 5. Отправка

1. Обновите `changelogs/10002000.txt` и `full_description.txt` под фактический релиз.
2. Убедитесь, что `python scripts/check_legal_assets.py . <path-to-apk>`,
   `python scripts/check_debian_runtime.py` и `python scripts/check_secrets.py`
   проходят на теге.
3. Сделайте merge релизной ветки в `master`, тег `v1.0.2`, push.
4. GitHub Release (signed APK) уже создан (`v1.0.2`). Отправьте MR в `fdroiddata`
   с `metadata/com.lldroid.agent.yml` из `docs/release/fdroiddata/`. После сборки
   F-Droid проверьте подпись и установите APK из F-Droid на чистое устройство.
