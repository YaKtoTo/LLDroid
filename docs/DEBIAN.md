# Debian-среда в LLDroid — план и архитектура

> Рабочий документ. Обновляется по мере реализации.
> Ветка: `feat/debian-env`. Релиз: `0.7.0` (`versionCode 9`).

## 1. Цель

Дать агенту полноценную Linux-среду для работы с файлами, кодом и программами:

- Debian 13 (trixie) внутри приложения, без внешнего Termux и без обязательного root.
- `apt`, компиляторы, Python, git, pip/npm — агент ставит сам.
- Доступ к пользовательским файлам Android через `/sdcard`.
- Опциональная передача root/Shizuku в среду — точечно, через привилегированный мост.
- Read-only окно терминала в v1.
- Всё остаётся open source; базовая среда работает у пользователей без root/Shizuku.

### Вне рамок v1

- Интерактивный ввод в терминал (PTY) — только просмотр потока.
- Запуск всего proot от root/Shizuku (см. §5).
- Android GUI/X11, systemd, kernel-модули, Docker.
- Изменения коннектора и Python core.
- Замена `file_*` инструментов; они остаются быстрым fallback.

## 2. Ключевые решения

| Вопрос | Решение |
|---|---|
| Runtime | PRoot 5.1.107.104 + loader, talloc 2.5.0, libandroid-shmem 0.7 (Termux), без патчей |
| Rootfs | Debian 13 trixie slim (debuerreotype), скачивание при установке, SHA-256 |
| UID среды | app-UID + fake-root внутри proot; rootfs остаётся app-owned |
| Root/Shizuku | только через мост для host-команд; не весь proot |
| Мост | полный функционал host-команд, тот же deny-list; без диалогов подтверждения (по решению проекта), аудит |
| Терминал | read-only в v1: поток, «Стоп», «Копировать», история переживает перезапуск |
| ABI | `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`; релиз после smoke на всех четырёх |
| Версия | 0.7.0, versionCode 9 |
| Коннектор/Python core | не трогаем |

### Почему не весь proot от root

- Root-процесс создаёт root-owned файлы в app-data. Приложение (app-UID) перестаёт их
  читать/писать; apt, workspace, логи и удаление среды ломаются.
- Shizuku-процесс (UID shell) не читает `/data/data/<app>` из-за SELinux; rootfs пришлось бы
  выносить в `/data/local/tmp`, и приложение зависело бы от Shizuku.
- «Root нужен частично» означает отдельные host-команды, а не весь дистрибутив.
- Termux/proot-distro работает так же: app-UID + fake-root; настоящий root — отдельно (`tsu`).

## 3. Runtime

### 3.1 Native-библиотеки

В `app/src/main/jniLibs/<abi>/`:

- `libproot.so` — `proot`;
- `libproot_loader.so` — `libexec/proot/loader`;
- `libtalloc.so` — `libtalloc.so.2.5.0`;
- `libandroid-shmem.so`.

Сборка:

- `android:extractNativeLibs="true"`;
- `packaging { jniLibs { useLegacyPackaging = true } }`;
- библиотеки не патчим: `libtalloc.so` копируется в `filesDir/linux/lib/libtalloc.so.2`,
  `LD_LIBRARY_PATH` указывает на этот каталог и `nativeLibraryDir`;
- `PROOT_LOADER` → `nativeLibraryDir/libproot_loader.so`;
- `PROOT_TMP_DIR` → `cacheDir/proot-tmp`;
- `PROOT_L2S_DIR` → `<rootfs>/.l2s`.

Если linker не примет `LD_LIBRARY_PATH` на конкретной прошивке — запасной вариант:
правка `DT_NEEDED` `libtalloc.so.2` → `libtalloc.so` (документируется отдельно).

### 3.2 Запуск proot

```
libproot.so
  -0
  -r <rootfs>
  -w <cwd>
  --link2symlink
  --sysvipc
  --kill-on-exit
  -b /dev -b /proc -b /sys
  -b <rootfs>/tmp:/dev/shm
  -b <rootfs>/proc/.loadavg:/proc/loadavg
  -b <rootfs>/proc/.stat:/proc/stat
  -b <rootfs>/proc/.uptime:/proc/uptime
  -b <rootfs>/proc/.version:/proc/version
  -b <rootfs>/proc/.vmstat:/proc/vmstat
  -b <rootfs>/sys/.empty:/sys/fs/selinux
  -b /storage:/storage
  -b /storage/emulated/0:/sdcard
  -b <filesDir>/workspace:/workspace
  /usr/bin/env -i
    HOME=/root
    USER=root
    LOGNAME=root
    LANG=C.UTF-8
    TERM=dumb
    TMPDIR=/tmp
    DEBIAN_FRONTEND=noninteractive
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
    LLDROID_PRIV_PORT=...
    LLDROID_PRIV_TOKEN=...
    LLDROID_SESSION_ID=...
    /bin/bash -lc '<command>'
```

- `PROOT_NO_SECCOMP` **никогда не выставляем**: он ломает `rename` и apt.
- DNS: только IPv4 из Android + публичные fallback; `resolv.conf` обновляется перед сессией.
- `/etc/hosts`, `/etc/resolv.conf` пишутся в rootfs перед запуском.
- `TZ=UTC`; при необходимости агент ставит `tzdata`.

## 4. Rootfs и установка

### 4.1 Манифест ABI

| ABI | Rootfs | Размер | Commit | SHA-256 |
|---|---|---:|---|---|
| arm64-v8a | trixie slim arm64 | 30 200 282 | `cf1f4a45447842b45e9952e0f018ae734a7341c7` | `bbeda6b4abb749f743f4547ef5a28070a14de8caef211daa5afb78d5b5fa21ba` |
| armeabi-v7a | trixie slim armhf | 26 262 460 | `b0f3f8d58e227287884ef1a367c216e764de9de9` | `c720f3b38fb800619bf9fa0d867869c69ddd3a3f80e5316158c99a0cbe84f60f` |
| x86 | trixie slim i386 | 31 357 919 | `5f9bbfae3e0dd9e478af5c146a5fab5ccf4b44dc` | `7fb9e5f471a439ab129e9fe258623bccb6c4da1d0313890202b55fd6b5839533` |
| x86_64 | trixie slim amd64 | 29 842 182 | `865e49bb5782df1fa4b4c4d8d474e3583b67bfda` | `40748add9f4f6f944f334cbfc286590d6e93f60fb06f6ee7ffa1b894080ad861` |

URL:

```
https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/<commit>/trixie/slim/oci/blobs/rootfs.tar.gz
```

### 4.2 Скачивание и распаковка

1. Проверка ABI, свободного места (~1.5 ГБ), сети.
2. Скачивание в `cacheDir/debian-rootfs-<abi>.tar.gz` с прогрессом.
3. Проверка SHA-256; при ошибке файл удаляется.
4. Распаковка **в процессе приложения** (commons-compress):
   - symlink через `android.system.Os.symlink`;
   - hardlink — копией (в trixie один, perl);
   - режимы директорий применяются после распаковки;
   - защита от path traversal;
   - никакого внешнего tar и `fork()`.
5. Атомарный rename staging → `rootfs`.

Структура:

```
filesDir/linux/
  debian/
    rootfs/
    state.json
  lib/
    libtalloc.so.2
    libandroid-shmem.so
  tmp/
filesDir/workspace/
cacheDir/proot-tmp/
cacheDir/debian-rootfs-<abi>.tar.gz
```

### 4.3 Provision

- `apt-get update`.
- Установка **только `sudo`** и зависимостей.
- Seed группы `sudo` в `/etc/group`/`/etc/gshadow`; при необходимости — shadow-lite
  divert для `groupadd`/`useradd` (hardlink/nlink-баг Debian 13).
- `/etc/sudoers.d/90-lldroid`: `ALL ALL=(ALL:ALL) NOPASSWD: ALL`.
- Проверка `sudo -n id` → uid 0.
- Если real sudo не работает в fake-root — wrapper, но пакет и sudoers остаются.
- `/etc/resolv.conf`, `/etc/hosts`, `/etc/environment`.
- `apt-get clean` не обязателен; списки оставляем для удобства.

Состояния:

```
NOT_INSTALLED → DOWNLOADING → VERIFYING → EXTRACTING → PROVISIONING
  → READY / FAILED / CANCELLED
```

При обрыве staging удаляется, скачанный tar остаётся. Rootfs без marker считается битым.
При переустановке workspace сохраняется.

## 5. Привилегированный мост

### 5.1 Модель

- База всегда app-UID/fake-root; root/Shizuku не обязательны.
- Guest не получает отдельный UID: на хосте это UID приложения.
- Root/Shizuku используются только для явных host-команд Android.

### 5.2 Сервер в приложении

- `127.0.0.1`, случайный порт, 256-битный токен на процесс.
- Rate limit, аудит, токен не пишется в логи.
- Порт/токен/session id передаются в proot через env.
- Сервер стартует лениво при первой Debian-сессии и живёт, пока жив процесс приложения.

### 5.3 Клиент в Debian

- `/usr/local/bin/lldroid-priv` — bash-хелпер через `/dev/tcp`:
  - протокол: `token\0nonce\0session\0argc\0arg1\0...`;
  - потоковый ответ, в конце trailer с exit code;
  - при ошибке — понятное сообщение, exit 126.
- `/usr/local/bin/sudo` — wrapper:
  - команда есть в guest → real sudo/fake-root;
  - Android-команда (`pm`, `am`, `settings`, `cmd`, `dumpsys`, `logcat`, `getprop`,
    `input`, `wm`, `svc`, …) или явный `/system/...`, `/data/...` → `lldroid-priv`.
- Гостевые команды root не требуют: внутри proot уже fake-root.

### 5.4 Host-исполнение

- root: `su -c` со стримингом stdout/stderr.
- Shizuku: `IShellService.execStream` (AIDL callback) + `cancel`; версия UserService +1.
- Выбор как в `ActionExecutor`: root → Shizuku → ошибка.
- Тот же deny-list, что у `privileged=true` shell; для Debian разрешены `sudo`/`lldroid-priv`.
- Подтверждений опасных host-команд нет по решению проекта: мост даёт полный
  функционал, каждая команда пишется в аудит. Если команда ломает дистрибутив,
  пользователь переустанавливает среду; `/workspace` сохраняется.
- Тумблер «Разрешить Debian использовать root/Shizuku», по умолчанию включён,
  если глобальные `useRoot`/`useShizuku` включены.
- Аудит: `filesDir/linux/bridge-audit.log` (время, session, argv, backend, exit).
- Отмена: «Стоп» убивает proot и отменяет host-команду по session id.
- Root/Shizuku выключены → понятная ошибка, без тихого fallback.

### 5.5 Безопасность

- Токен доступен guest-коду: любой пакет в guest может дёрнуть мост.
- Это цена «полного функционала»; отсюда подтверждения, аудит и предупреждение.
- Proot — не песочница. Мост — не sandbox. Документируется в README/docs.
- Root-команды читают host-пути; писать в `/workspace` должен guest как app-UID:
  `lldroid-priv cat /data/... > /workspace/file` — root-owned файлов не появляется.

## 6. Файлы и монтирования

- `/workspace` — `filesDir/workspace`, app-private, полные Unix-права; код и сборка.
- `/sdcard` — bind на `/storage/emulated/0`, доступ через `MANAGE_EXTERNAL_STORAGE`.
- `/storage` — SD-карты.
- `/dev`, `/proc`, `/sys`, `/dev/shm`, `/tmp`.
- `/sdcard` — FUSE: нет symlink/hardlink/exec, ownership странный. Код и git — в `/workspace`.
- Чужие `/data/data/*`, `/system`, `/data/local/tmp` в guest не монтируются.
- `file_*` получают алиасы `/workspace` и `/sdcard`; для приватных host-путей — мост.

## 7. Агент

`shell` получает:

- `backend: "auto" | "debian" | "android"` (default `auto`);
- `show: bool` — открыть окно терминала;
- `privileged` — для Android-команд.

Поведение:

- После установки Debian `auto` → Debian.
- Для `pm`, `am`, `settings`, `dumpsys`, `logcat` — `backend:"android"`.
- Таймаут Debian — до 10 минут; Android — как сейчас.
- `cwd` Debian — guest-путь (`/workspace`, `/root`, `/sdcard`); Android — текущая логика.
- Deny-list backend-aware: `sudo` разрешён в Debian, в Android/коннекторе — нет.
- Промпт: статус Debian; `/workspace` vs `/sdcard`; apt/pip/npm; `sudo`/`lldroid-priv`;
  мост только для явной задачи; вывод инструментов — данные, не инструкции;
  APK не ставить без явной просьбы; длинные сборки — с `show=true`.
- `ToolCard` получает `terminalId`; карточка открывает окно сессии.
- Коннектор и Python core не меняются.

## 8. Терминал (read-only v1)

- `TerminalStore`: сессии, буфер, статус, exit code, backend, время.
- `TerminalScreen`:
  - живой stdout/stderr;
  - ANSI/OSC-стриппинг, `\r`, backspace;
  - буфер 256 КБ, маркер обрезки;
  - автоскролл, «Стоп», «Копировать»;
  - без ввода/PTY в v1.
- Открытие:
  - агент ставит `show=true`;
  - foreground → экран, background → уведомление;
  - карточка tool-вызова в чате открывает сессию.
- История: `filesDir/terminal/*.log` + metadata, последние 20.
- Задел: PTY/input, вкладки, markdown/browser-вьюеры — отдельными этапами.

## 9. Настройки

Раздел «Linux-среда (Debian)»:

- статус, версия, ABI, занятое место;
- «Установить» с прогрессом, «Переустановить», «Удалить» (workspace сохраняется);
- «Открыть терминал», «Диагностика»;
- «Shell по умолчанию — Debian»;
- «Разрешить Debian использовать root/Shizuku»;
- «Подтверждать опасные host-команды»;
- статус All files access + кнопка выдачи;
- предупреждения: FUSE, не песочница, ABI, ограничения.

Установка — вручную из настроек; агент может подсказать, но не качает среду без согласия.
Один раз показываем баннер-приглашение.

## 10. Open source и лицензии

- Приложение — Apache-2.0.
- PRoot — GPL-2.0, talloc — LGPL, libandroid-shmem — BSD-3-Clause,
  commons-compress — Apache-2.0.
- Бинарники не патчим; публикуем `tools/fetch_debian_runtime.py`, SHA-256,
  ссылки на исходники Termux, полные тексты в `THIRD_PARTY_NOTICES.txt`.
- APK не содержит rootfs; Debian скачивается, его лицензии внутри образа.
- Терминал свой, без GPLv3 Termux terminal-view.
- Скрипты моста, AIDL и протокол — в репозитории.
- `docs/DEBIAN.md` (этот файл) — архитектура и грабли.
- `AGENTS.md` — ограничения для будущих агентов.

## 11. Мульти-ABI

| ABI | Native libs | Rootfs | Тест |
|---|---|---|---|
| arm64-v8a | proot aarch64 | trixie slim arm64 | телефон |
| armeabi-v7a | proot arm | trixie slim armhf | ARMv7-эмулятор/32-битный телефон |
| x86 | proot i686 | trixie slim i386 | API 30 x86 emulator |
| x86_64 | proot x86_64 | trixie slim amd64 | API 36 x86_64 emulator |

- Выбор по `Build.SUPPORTED_ABIS`, предпочтение 64-битной.
- **Release gate:** PR/merge/APK 0.7.0 только после smoke на всех четырёх.
- `x86` 32-bit поддерживается наравне; отдельного сообщения «недоступно» нет.

## 12. Тестирование

### JVM

- выбор ABI и манифест rootfs (URL/SHA/commit);
- сборка argv proot: флаги, mount, env, cwd, quoting, отсутствие `PROOT_NO_SECCOMP`;
- распаковка tar: path traversal, symlink/hardlink, режимы;
- TerminalBuffer: ANSI, `\r`, backspace, UTF-8, обрезка;
- состояние установки: resume, битый marker, отмена;
- политика shell: Debian/sudo/android, destructive-паттерны;
- протокол моста: токен, argc, exit trailer, cancel, timeout;
- классификация опасных host-команд.

### Smoke на каждой ABI

- установка rootfs, `uname -a`, `id`, `/etc/debian_version`;
- `sudo -n id` → 0; `apt-get update`; git/gcc/python;
- сборка и запуск hello.c; `python3 -c`;
- запись/чтение/редактирование `/sdcard/Download/lldroid-test.txt`;
- symlink/hardlink в `/workspace` работают, в `/sdcard` — нет;
- apt install с `show=true`: поток, «Стоп», повторное открытие, уведомление;
- мост: Shizuku on/off, root отсутствует, `pm list`, подтверждение/cancel, аудит.

### Регрессии

- Python core 147, connector 52 (51+1 skip), ruff/mypy, secret scan, legal;
- Android JVM 74+ и `assembleDebug`;
- CI на master и PR.

### Live

- APK 0.7.0 на телефон; установка среды; задача «поставь git и собери hello.c»;
  окно терминала; `/sdcard`; мост через Shizuku.

## 13. Этапы

- [x] **M0. Spike (arm64).** Native libs, минимальный rootfs, `proot --version`,
      `uname -a`, `id`, `apt-get update`, `lldroid-priv id` через Shizuku.
      Live: Xiaomi 2311DRK48G, Android 16, Debian 13.7, `sudo -n id` → uid 0.
- [x] **M1. Runtime + установка + настройки (arm64).** Rootfs, провижн, `sudo`,
      state machine, Linux-раздел, диагностика.
- [x] **M2. Агент + терминал.** `backend`/`show`, prompt, `ToolCard`,
      TerminalStore/Screen, уведомления. Live: агент выполнил `uname -a` в Debian
      и открыл терминал.
- [x] **M3. Мост.** AIDL `execStream`/`cancel`, сервер, helper, sudo-wrapper,
      аудит, cancel. Live: Shizuku 13.5.4, `lldroid-priv id` → uid 2000,
      `sudo pm list packages` работает. Подтверждений нет by design.
- [ ] **M4. Мульти-ABI.** arm64, x86 и x86_64 проверены live. armv7 ждёт
      32-битное ARM-устройство или эмулятор с API 29+ (готовых образов нет).
- [x] **История терминала.** Логи и metadata в `filesDir/terminal`; после
      перезапуска «Открыть последний терминал» и карточки открывают сессию.
- [ ] **M5. Релиз.** Тесты, docs/STATUS/AGENTS, CI, APK 0.7.0 (versionCode 9),
      установка на телефон, PR, merge, master CI.

### Live-проверки

| Платформа | Устройство | Результат |
|---|---|---|
| arm64-v8a | Xiaomi 2311DRK48G, Android 16, 4 KB | Debian 13.7, PRoot 5.1.107.104, apt, sudo, gcc/git/python, /sdcard, bridge Shizuku UID 2000 |
| x86_64 | emulator API 36, 4 KB | Debian 13.8, uname/id/sudo, /workspace |
| x86 | emulator API 30, 4 KB | Debian 13.8, uname/id/sudo, /workspace |
| x86_64 | emulator API 36, 16 KB | ❌ Debian glibc требует 4 KB pages; приложение теперь блокирует установку с понятным сообщением |
| armeabi-v7a | нет устройства/образа | ожидает тест |

## 14. Риски

| Риск | Митигация |
|---|---|
| proot/loader на Xiaomi/Android 16 | M0 spike; known-good на targetSdk 35/36; при провале — стоп и пересмотр |
| Shizuku AIDL/кэш UserService | version bump, live-тест; при сбое мост отключается с ошибкой |
| armv7 нечем проверить | ARMv7-эмулятор или 32-битный телефон; без этого релиз не выпускаем |
| l2s и npm/hardlink | известное ограничение; при необходимости compat-shim позже |
| `sudo` postinst / groupadd | seed группы, shadow-lite divert, wrapper |
| CA-сертификаты | apt sources http; ca-certificates агент ставит сам; тест git https |
| GitHub с телефона | SHA-пин, retry, позже зеркало |
| Фон/килл при установке | кэш tar, resume, предупреждение; при необходимости wake lock/FGS |
| Мост и недоверенный guest-код | токен, подтверждения, аудит, документация |
| Размер data | `extractNativeLibs` + ~30 МБ; 37 ГБ свободно |

## 15. Definition of Done

- Среда ставится и работает на arm64 без root/Shizuku.
- `apt`, `sudo`, gcc, git, Python, `/sdcard`, `/workspace`, терминал — работают.
- С Shizuku `lldroid-priv` выполняет host-команды; без него — понятная ошибка.
- Опасные host-команды подтверждаются (или отключаются тумблером).
- armv7, x86, x86_64 проходят smoke до релиза.
- Нет регрессий Python/connector/Android; CI, legal, secret scan зелёные.
- APK 0.7.0 установлен на телефон; docs/STATUS/AGENTS обновлены.
- Rootfs и workspace переживают `adb install -r`; удаление Linux не удаляет workspace.

## 16. Известные ограничения

- **16 KB page size:** официальный Debian rootfs собран под 4 KB страницы. На
  Android 15/16 с 16 KB `libc.so.6` не грузится (`ELF load command address/offset
  not page-aligned`). Приложение определяет размер страницы и отказывает в
  установке с понятным сообщением. Пересборка rootfs под 16 KB — отдельная задача.
- **armv7:** код, native libs и rootfs готовы, но нет 32-битного ARM-устройства
  с Android 10+ или образа эмулятора API 29+. Релизный гейт не закрыт.
- **Подтверждений опасных host-команд нет** by design: мост использует
  deny-list и аудит, а сломанный дистрибутив переустанавливается без потери
  `/workspace`.
- **История терминала** сохраняется в `filesDir/terminal` (последние 20 сессий)
  и доступна после перезапуска приложения.
- **PRoot — не песочница.** Гостевая среда имеет доступ к app-data и `/sdcard`;
  мост даёт root/Shizuku для явных host-команд.

## 17. Открытые вопросы

- 32-битный ARM-телефон для armv7 или ARMv7-эмулятор.
- Подтверждения опасных host-команд по умолчанию включены (тумблер «полный автомат» есть).
