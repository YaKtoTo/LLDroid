# Чеклист релиза LLDroid (1.0.0 и далее)

Перед каждым релизом проходим по пунктам. Подготовительная часть (секреты,
workflow, R8, F-Droid/RuStore-метаданные, privacy policy) уже лежит в репозитории;
пункты со звёздочкой требуют действий владельца ключей/аккаунтов.

## 0. Ветка и версия

- [ ] Работа ведётся в релизной ветке (`feat/1.0.0-final`), `master` содержит
      только последний выпущенный релиз (см. AGENTS.md).
- [ ] Version freeze: все P0-задачи закрыты или осознанно перенесены в 1.0.x с
      записью в `docs/TODO.md`/`docs/STATUS.md`.
- [ ] Проверить, что значения по умолчанию в `app/build.gradle.kts` —
      `versionCode = 10000000`, `versionName = "1.0.0"`. Workflow дополнительно
      переопределяет версию из тега `vX.Y.Z`.
- [ ] Проверить, что `docs/STATUS.md`, `docs/TODO.md`, README/README.ru отражают
      фактическое состояние релиза и известные ограничения.

## 1. Ключи и секреты (*)

- [ ] Release keystore создан (JDK 17, RSA 4096, срок ≥ 25 лет) и проверен
      `keytool -list -v`; alias и пароли сохранены в менеджере паролей.
- [ ] Две резервные копии keystore + паролей лежат в разных защищённых местах;
      в репозиторий/облачные артефакты они не попадают.
- [ ] В GitHub Secrets заданы `RELEASE_KEYSTORE_BASE64`,
      `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`
      (инструкция: `docs/release/SIGNING.md`).
- [ ] `python scripts/check_secrets.py` проходит локально и в CI; в git нет
      `.jks`, `.keystore`, `.env`, `keystore.properties`, приватных ключей.

## 2. Проверки кода и сборки

- [ ] Python core: `ruff check src/ tests/`, `mypy src/`, `pytest tests/ -q`.
- [ ] Connector SDK: `ruff check connector/python`,
      `mypy connector/python/lldroid_connector`, `pytest connector/python/tests -q`.
- [ ] Android: `./gradlew assembleDebug testDebugUnitTest --no-daemon`.
- [ ] Android release: `./gradlew assembleRelease --no-daemon` (без секретов —
      unsigned, проверяет R8/ProGuard и shrinking).
- [ ] `python scripts/check_legal_assets.py . <apk>` для debug и release APK
      (LICENSE/NOTICE/THIRD_PARTY_NOTICES и маркеры зависимостей на месте).
- [ ] `python scripts/check_debian_runtime.py` (pinned runtime, 16 KB alignment).
- [ ] Если менялись зависимости — обновить `THIRD_PARTY_NOTICES.txt` в
      `app/src/main/assets/legal/` и проверить лицензии.
- [ ] R8: release APK запускается на устройстве/эмуляторе, проверены чат, OCR,
      Shizuku/AIDL, Debian/qemu, коннектор; правила в `app/proguard-rules.pro`
      не пришлось ослаблять без причины (см. `docs/release/R8.md`).

## 3. Подписанный артефакт и GitHub Release (*)

- [ ] Merge релизной ветки в `master`, тег `v1.0.0` (для RC — `v1.0.0-rc1`).
- [ ] Push ветки и тега; CI (`ci.yml`) зелёный на коммите релиза.
- [ ] Workflow `Release` (`release.yml`) собрал `app-release.apk` на JDK 17 с R8,
      `apksigner verify` подтвердил подпись, `aapt2` — версию, `legal/assets` —
      содержимое; артефакт `lldroid-release-apk` и `.sha256` скачаны.
- [ ] Проверить, что в артефакте есть `assets/legal/*`, `assets/tessdata/*`,
      все ABI (arm64-v8a, armeabi-v7a, x86, x86_64) и `libqemu-user.so` для
      `arm64-v8a`/`x86_64`.
- [ ] Подготовить `docs/release/notes/vX.Y.Z.md` из шаблона
      `docs/release/RELEASE_NOTES_TEMPLATE.md` (English first, затем `## Русский`;
      auto-generated notes не заменяют обязательные двуязычные заметки).
- [ ] GitHub Release создан на тег, приложены APK и `.sha256`; для RC стоит
      флаг prerelease.
- [ ] Установить APK из GitHub Release на чистое устройство (Android 10+),
      проверить Accessibility, ввод API-ключа, базовый сценарий и обновление
      поверх предыдущей версии (если она была).

## 4. F-Droid (*)

- [ ] Обновлены `fastlane/metadata/android/{ru-RU,en-US}/changelogs/10000000.txt`,
      описания, иконка и скриншоты.
- [ ] Версия по умолчанию в `app/build.gradle.kts` = `1.0.0` / `10000000`; тег
      `v1.0.0` указывает на релизный коммит.
- [ ] Сделан MR в `fdroiddata` по шаблону `docs/release/FDROID.md`
      (`AntiFeatures: NonFreeNet`, `Builds` с `gradle: - yes`, полный commit SHA,
      output `app-release-unsigned.apk`).
- [ ] Проверена воспроизводимая сборка по `docs/release/FDROID.md` (или
      зафиксированы отличия и причина).
- [ ] После сборки F-Droid APK установлен на чистое устройство, подпись и
      версия совпадают.

## 5. RuStore (*)

- [ ] Опубликована privacy policy по HTTPS-URL; указаны контакт (GitHub Issues) и
      дата вступления в силу (`docs/legal/PRIVACY_POLICY.ru.md`).
- [ ] Заполнена карточка по `docs/release/RUSTORE.md` (описание, категория,
      рейтинг, иконка, скриншоты, политика, сведения о данных).
- [ ] Загружен подписанный APK из того же keystore; release notes и SHA-256
      указаны.
- [ ] Пройдена модерация; после публикации проверена установка и обновление из
      RuStore, ссылка добавлена в README/STATUS.

## 6. После релиза

- [ ] `master` = релизный коммит с тегом `v1.0.0`; следующая ветка `feat/1.0.x`
      создана от `master`.
- [ ] Обновлены `docs/STATUS.md` (последний релиз, дата, ссылки), `docs/TODO.md`
      (что перенесено), README/README.ru (ссылки на скачивание).
- [ ] Проверены ссылки на релизные ассеты и контрольные суммы.
- [ ] Зафиксированы известные ограничения/инциденты в release notes и STATUS.

## 7. Откат и риски

- [ ] Если релиз сломан: не удалять тег/релиз до публикации фикса; выпустить
      `v1.0.1` с тем же applicationId и тем же keystore. Отозвать неудачный
      релиз как draft/pre-release, если он ещё не разошёлся.
- [ ] Не менять `applicationId` и не терять keystore: иначе обновления
      невозможны.
- [ ] При утечке ключа API/коннектора — отозвать его у провайдера/хоста и
      перевыпустить; при утечке keystore — действовать по разделу 5
      `docs/release/SIGNING.md`.
