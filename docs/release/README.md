# Release-документация LLDroid

- [SIGNING.md](SIGNING.md) — release keystore, GitHub Secrets, локальная подписанная сборка.
- [CHECKLIST.md](CHECKLIST.md) — полный чеклист релиза (код, сборка, сторы, после релиза).
- [R8.md](R8.md) — правила R8/ProGuard и проверка release-сборки.
- [FDROID.md](FDROID.md) — fastlane-метаданные, anti-features, reproducible build.
- [RUSTORE.md](RUSTORE.md) — метаданные и чеклист RuStore.
- [RELEASE_NOTES_TEMPLATE.md](RELEASE_NOTES_TEMPLATE.md) — шаблон релизных заметок.
- [notes/](notes/) — заметки для конкретных тегов `vX.Y.Z.md`.
- [../legal/PRIVACY_POLICY.ru.md](../legal/PRIVACY_POLICY.ru.md) — политика конфиденциальности (редакция 1.0.0).

Workflow: `.github/workflows/release.yml` (теги `v*` и `workflow_dispatch`).
Существующий CI: `.github/workflows/ci.yml` (без изменений).
