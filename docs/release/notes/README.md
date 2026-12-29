# Заметки релизов

Workflow `.github/workflows/release.yml` использует файл
`docs/release/notes/vX.Y.Z.md` (где `vX.Y.Z` — имя тега) как текст GitHub Release,
если он существует. Если файла нет, GitHub сгенерирует заметки автоматически.

Шаблон: `docs/release/RELEASE_NOTES_TEMPLATE.md`.
Для prerelease-тегов (`v1.0.0-rc1`) создаётся prerelease.

Перед релизом создайте файл для нужного тега и закоммитьте его в релизный коммит
до push тега (например `docs/release/notes/v1.0.0.md`).

> **Обязательно:** описание релиза (и файл `docs/release/notes/vX.Y.Z.md`, и тело GitHub Release) должно быть на двух языках — русский раздел и `## English` с полным переводом. Пользователи и контрибьюторы читают GitHub на разных языках.
