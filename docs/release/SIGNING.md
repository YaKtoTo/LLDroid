# Подписанный release APK: ключи, секреты и локальная сборка

Документ описывает подготовку release-подписи LLDroid. **Keystore, пароли и
base64-содержимое ключа никогда не коммитятся в репозиторий.** В `.gitignore`
уже добавлены `*.jks`, `*.keystore`, `*.p12`, `*.pfx`, `*.pem`, `*.key`,
`keystore.properties`, `signing.properties`, `release.properties` и `app/release/`.

## 1. Один раз: создать release keystore

Делать это нужно на доверенной машине с JDK 17. Для Android важно: **одним и тем
же ключом подписываются все обновления приложения**. Потеря ключа означает, что
пользователи не смогут обновить установленный APK без удаления приложения.

```powershell
# Пример (замените alias и пути; пароли введите интерактивно)
keytool -genkeypair -v `
  -keystore "$env:USERPROFILE\keys\lldroid-release.jks" `
  -alias lldroid-release `
  -keyalg RSA -keysize 4096 -validity 10000 `
  -storetype PKCS12
```

```bash
# Linux/macOS
keytool -genkeypair -v \
  -keystore "$HOME/keys/lldroid-release.jks" \
  -alias lldroid-release \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype PKCS12
```

Проверьте alias и срок действия:

```bash
keytool -list -v -keystore lldroid-release.jks
```

Сделайте **две резервные копии** keystore и паролей в разных защищённых местах
(менеджер паролей / офлайн-носитель). Не храните копии в репозитории, CI-артефактах
или переписке.

## 2. GitHub Secrets

В настройках репозитория: **Settings → Secrets and variables → Actions → New
repository secret**. Нужны четыре секрета:

| Секрет | Что содержит |
|--------|--------------|
| `RELEASE_KEYSTORE_BASE64` | Весь `.jks`/`.keystore` в base64 **одной строкой** |
| `RELEASE_KEYSTORE_PASSWORD` | Пароль хранилища (store password) |
| `RELEASE_KEY_ALIAS` | Alias ключа, например `lldroid-release` |
| `RELEASE_KEY_PASSWORD` | Пароль ключа (обычно совпадает с паролем хранилища) |

Получить base64:

```powershell
[Convert]::ToBase64String(
  [IO.File]::ReadAllBytes("$env:USERPROFILE\keys\lldroid-release.jks")
) | Set-Clipboard
```

```bash
base64 -w0 "$HOME/keys/lldroid-release.jks" | xclip -selection clipboard
```

Через `gh` CLI (значения не попадут в историю shell, если читать из файлов/переменных):

```bash
gh secret set RELEASE_KEYSTORE_BASE64 < release.keystore.b64
gh secret set RELEASE_KEYSTORE_PASSWORD
gh secret set RELEASE_KEY_ALIAS
gh secret set RELEASE_KEY_PASSWORD
```

Workflow `.github/workflows/release.yml`:

- запускается на push тега `v*` и вручную (`workflow_dispatch`);
- проверяет наличие всех четырёх секретов и завершается с понятной ошибкой, если
  какого-то нет;
- декодирует keystore во временный файл `$RUNNER_TEMP/release.keystore` (права
  `600`), проверяет его через `keytool`, удаляет файл в шаге `if: always()`;
- собирает `assembleRelease` (R8 + shrinkResources) на JDK 17;
- проверяет подпись `apksigner verify`, `versionCode/versionName` через `aapt2`,
  наличие legal-ассетов, tessdata и `libqemu-user.so`;
- загружает APK и `.sha256` как артефакт;
- на теге `vX.Y.Z` создаёт GitHub Release (prerelease для тегов с `-alpha`/`-beta`/`-rc`).
  Если есть `docs/release/notes/vX.Y.Z.md`, он используется как текст релиза,
  иначе GitHub генерирует заметки.

## 3. Версии в workflow

`app/build.gradle.kts` по умолчанию оставляет текущие значения (`10000000` / `1.0.0`).
Переопределение — только через переменные окружения или Gradle properties:

| Переменная | Property | Пример |
|------------|----------|--------|
| `LLDROID_VERSION_CODE` | `lldroid.versionCode` | `10000000` |
| `LLDROID_VERSION_NAME` | `lldroid.versionName` | `1.0.0` |
| `LLDROID_KEYSTORE_PATH` | `lldroid.keystore.path` | `/abs/path/release.keystore` |
| `LLDROID_KEYSTORE_PASSWORD` | `lldroid.keystore.password` | пароль |
| `LLDROID_KEY_ALIAS` | `lldroid.key.alias` | `lldroid-release` |
| `LLDROID_KEY_PASSWORD` | `lldroid.key.password` | пароль ключа |

Правила workflow:

- для тега `v1.0.0` `versionName = 1.0.0`, `versionCode = 1*10000000 + 0*100000 + 0*1000 = 10000000`;
- для pre-release тегов `vX.Y.Z-alphaN|betaN|rcN` (регистр суффикса не важен)
  `versionCode = base - 1000 + channelBase + N`, где `channelBase`: alpha `0`,
  beta `30`, rc `60`, `N = 1..29`; например `v1.0.0-rc1` → `9999061`,
  `v1.0.0-beta5` → `9999035`, `v1.0.0-alpha1` → `9999001`; `v1.0.1-rc1` → `10000061`
  (всегда выше `v1.0.0` → `10000000` и ниже `v1.0.1` → `10001000`);
- для `workflow_dispatch` можно задать `version_name` и `version_code` вручную;
- `versionCode` должен быть целым и больше `900` (текущий релиз 0.9.0 — `900`,
  1.0.0 — `10000000`).

> **Для финального релиза и F-Droid.** Значения по умолчанию в `app/build.gradle.kts`
> уже установлены в `10000000` / `1.0.0`; перед тегом `v1.0.0` убедитесь, что они не
> изменились. F-Droid собирает из исходников без env workflow и берёт эти значения.

## 4. Локальная подписанная сборка (без CI)

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.17.10-hotspot"
$env:ANDROID_HOME = "C:\Dev\android"
$env:LLDROID_VERSION_CODE = "10000000"
$env:LLDROID_VERSION_NAME = "1.0.0"
$env:LLDROID_KEYSTORE_PATH = "$env:USERPROFILE\keys\lldroid-release.jks"
$env:LLDROID_KEYSTORE_PASSWORD = "..."
$env:LLDROID_KEY_ALIAS = "lldroid-release"
$env:LLDROID_KEY_PASSWORD = "..."
.\gradlew.bat assembleRelease --no-daemon
```

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk
export LLDROID_VERSION_CODE=10000000
export LLDROID_VERSION_NAME=1.0.0
export LLDROID_KEYSTORE_PATH="$HOME/keys/lldroid-release.jks"
export LLDROID_KEYSTORE_PASSWORD=...
export LLDROID_KEY_ALIAS=lldroid-release
export LLDROID_KEY_PASSWORD=...
./gradlew assembleRelease --no-daemon
```

Результат: `app/build/outputs/apk/release/app-release.apk`.

Если не задано **ни одной** переменной подписи, `assembleRelease` собирает
**неподписанный** APK (`app-release-unsigned.apk`) — это нужно для F-Droid и
проверки R8. Если задана только часть переменных, Gradle падает с ошибкой, чтобы
не получить случайно неподписанный или неверно подписанный релиз.

Проверка:

```bash
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
aapt2 dump badging app/build/outputs/apk/release/app-release.apk | head -n 5
python3 scripts/check_legal_assets.py . app/build/outputs/apk/release/app-release.apk
```

## 5. Если секреты попали в git

1. Немедленно отзовите/перевыпустите ключ и все связанные ключи API (если в
   утечке были они).
2. Для release keystore: если ключ скомпрометирован, сменить его в рамках того же
   `applicationId` нельзя без потери обновлений; оцените необходимость смены
   package/нового приложения.
3. Удалите секрет из истории (`git filter-repo`/BFG) и запросите очистку кэшей
   GitHub, если репозиторий публичный.
4. `python scripts/check_secrets.py` запускается в CI и проверяет отслеживаемые
   файлы на ключевые паттерны и закоммиченные keystore/`.env`.
