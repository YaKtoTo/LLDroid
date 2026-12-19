# AGENTS.md — LLDroid project guide for AI agents

## Three separate codebases

| Stack | Language | Entry | Build | Tests |
|-------|----------|-------|-------|-------|
| **Python core** | Python 3.11+ | `src/main.py` | `pip install -r requirements.txt` | `pytest tests/` |
| **Android app** | Kotlin 1.9.24 | `app/src/main/java/.../AgentCore.kt` | Android Studio or `./gradlew assembleDebug` | `./gradlew testDebugUnitTest` |
| **Connector SDK** | Python 3.11+ | `connector/python/lldroid_connector/` | `pip install -e connector/python` | `pytest connector/python/tests -q` |

These are **independent**. The Android app has its own agent loop in Kotlin (`AgentCore.kt`) that calls DeepSeek API directly — it does NOT depend on the Python core. The Python core has a CLI for PC-based control. The connector SDK is a separate host adapter for external agents; it talks to the Android connector over WSS/JSON-RPC and never uses an LLM key.

## Python core commands

```bash
# Always in this order
.venv\Scripts\ruff.exe check src/ tests/     # lint (must pass first)
.venv\Scripts\mypy.exe src/                   # typecheck (strict mode)
.venv\Scripts\pytest.exe tests/ -q            # 144 tests

# Run on PC with ADB-connected phone
python -m src.main --task "Open Chrome"
```

**Connector checks and usage:**

```bash
ruff check connector/python
mypy connector/python/lldroid_connector
pytest connector/python/tests -q

# Host adapter: pair once, then probe
cd connector/python
pip install -e .
lldroid-connector pair --port 8765 --pairing-code 123456
lldroid-connector probe --port 8765
```

**Strict config:** `mypy` strict mode ON, `ruff` with `line-length=100`. Do NOT skip linting.

## Android app constraints (DO NOT BLINDLY BUMP)

| Component | Version | Why locked |
|-----------|---------|-----------|
| Kotlin | 1.9.24 | 2.0+ requires Compose Compiler plugin (conflicts) |
| Gradle | 8.10 | 9.5.1 works too. 9.6.1 breaks AGP 8.7.0 |
| AGP | 8.7.0 | Must stay in sync with Gradle |
| Compose compiler | 1.5.14 | Must match Kotlin 1.9.x |
| compileSdk | 35 | `android-35` and `android-36` are installed. `37` needs `android-37.0` directory |

**Critical:** Open `C:\WorkData\LLDroid` (root, not `app/`) in Android Studio. The `settings.gradle.kts` in root includes the `:app` module.

**Build:** `./gradlew assembleDebug` from root. Or use Android Studio GUI. Build strictly with **JDK 17** (`JAVA_HOME=C:\Program Files\Microsoft\jdk-17.0.17.10-hotspot`) — Gradle 8.10 + Kotlin 1.9 crash on newer JDKs (`IllegalArgumentException` in `JavaVersion.parse`). Local SDK is `C:\Dev\android` (see `local.properties`, not committed); licenses are accepted there.

**API key:** not in sources and not baked into the APK. The key is entered at runtime in the app: Chats → ⚙ → API → «DeepSeek API key» → «Сохранить» (stored in SharedPreferences).

**Installing:** CLI-built `app-debug.apk` is not test-only. Android Studio's **Run** injects `android.injected.testOnly=true`, and Samsung (and some other vendors) rejects such APKs with `INSTALL_FAILED_TEST_ONLY`. Install the CLI APK via `adb install -r`, or add `-t`, or enable "Always install with package manager" in the run configuration's Installation Options.

**Before running on device:** Enable Accessibility Service for LLDroid (Settings → Accessibility → LLDroid → ON).

## .env configuration

```
LLM_MODEL=deepseek              # gemini|claude|openai|deepseek
DEEPSEEK_MODEL=deepseek-v4-pro  # deepseek-v4-flash|deepseek-v4-pro
ENVIRONMENT=pcadb               # auto|mock|pcadb|termux|native
SAFETY_MODE=permissive
```

PCADB mode requires `adb devices` showing a connected phone.

## Key architecture notes

- **Python Environment layer** (`src/environment.py`): abstract interface with 4 backends — `MockEnvironment` (PC testing), `PCADBEnvironment` (PC→ADB→phone), `TermuxEnvironment` (on-device), `NativeAppEnvironment` (stub)
- **Android AgentCore** (`app/.../AgentCore.kt`): full agent loop in Kotlin — UI tree via `AccessibilityService` → LLM via OkHttp → actions via `dispatchGesture`/`performAction`/`startActivity`. No Python runtime needed.
- **Providers and models** (`ProviderConfig.kt`, `ModelSupport.kt`, `SettingsManager.kt`): four built-ins plus custom OpenAI-compatible providers (name, base URL, key, vision flag). Model IDs are never hardcoded: the app loads them from the provider's `/models` endpoint and caches per provider. `ProviderDialog` adds/edits custom providers.
- **Connector runtime** (`app/.../connector/`): challenge-response hello (nonce; host never sends pairing code/token), host-issued scoped token (hash on host, Keystore on device), one command at a time (`BUSY`), `connector.cancel`, local approval for `shell.exec`/`app.launch` (notification + in-app dialog), `DEVICE_LOCKED` guard, token-version revocation and `event.permissionChanged`. New dangerous methods must go through `ConnectorApprovals` and the request gate in `ConnectorService`.
- **Legal assets:** `app/src/main/assets/legal/` contains the Apache-2.0 `LICENSE`, `NOTICE`, and `THIRD_PARTY_NOTICES.txt`. Keep it in sync with runtime dependencies; CI runs `scripts/check_legal_assets.py` after `assembleDebug`. Do not remove the OkHttp public-suffix NOTICE.
- **Reply language** is not forced: the `AgentCore` system prompt has no language directive; the model mirrors the user's language. UI localization (`AppText`) is separate.
- **AccessibilityService** (`LldroidAccessibilityService.kt`): provides UI tree as XML string and `dispatchGesture` for taps/swipes. Singleton accessor: `LldroidAccessibilityService.instance`.
- **STATUS.md** must be updated before every commit.

## Files that break things if touched wrong

- `gradle/wrapper/gradle-wrapper.properties` — Gradle version. Never use 9.6+ with AGP 8.7.
- `app/build.gradle.kts` — if adding Compose plugin separately (Kotlin 2.0+), it conflicts with `kotlin-android`.
- `.env` — gitignored. `.env.example` is the template.
- `settings.gradle.kts` — must be at root, includes `:app`.

## Repository conventions

- All commits in Russian (project language)
- `docs/STATUS.md` updated before each push
- Python: `ruff` → `mypy` → `pytest` before commit
- Android: compile and run `testDebugUnitTest` before commit (JVM tests for Markdown parser and code highlighter live in `app/src/test`).
- **Git/release flow:** `master` holds only the latest released version (tagged `vX.Y.Z`, GitHub Release with APK). Never commit work-in-progress directly to `master`; develop in a separate branch (`feat/<version>`), merge it into `master` at release, then branch the next work from the updated `master`.

## Design conventions (Android app)

- **UI framework:** Material Expressive 3 (dynamic color on Android 12+, expressive shapes with large rounded corners — `LldroidTheme` in `app/src/main/java/com/lldroid/agent/ui/theme/Theme.kt`).
- **Motion:** flexible paths — screen transitions use `AnimatedContent` with slide+fade; avoid abrupt state switches.
- **Icons:** only `material-icons-core` (small). Do NOT add `material-icons-extended` — it is ~5000 icons and causes Gradle `OutOfMemoryError` with default heap.
- **Markdown:** agent replies render through `MarkdownMessage.kt` (commonmark-java with GFM extensions: headings, lists, task lists, tables, quotes, links, code with syntax highlighting and copy, inline images). User messages stay plain text. Do not add another Markdown/Compose renderer dependency.
- **Navigation:** simple in-memory state toggle between `MainScreen` and `SettingsScreen` in `MainActivity.kt` (no Navigation Compose dependency).
- **Overlay:** status bubble via `TYPE_ACCESSIBILITY_OVERLAY` from the service (no `SYSTEM_ALERT_WINDOW` needed). No big panels — bubble only; its rect is cut from trees fed to the model (`overlayRect`), screenshots keep a 56dp icon. Chat state lives in `AgentSession` singleton (service writes, UI reads).
- **Shell backends:** plain (app UID) by default; `logcat*` auto-escalates to root (`su -c`) or Shizuku (UserService with UID shell) when enabled in Settings (`useRoot`/`useShizuku`). Shizuku integration is custom (`ShizukuBridge` + `ShellService` + `IShellService.aidl`) because `Shizuku.newProcess` is private and the api-AAR does not export its aidl — our aidl declares local transaction codes (exit=16777113, destroy=16777114, exec=16777112). Do not "fix" these codes back to 16777114/15: new aidl caps ids at 16777114 and the server never calls destroy/exit unless we unbind (we don't). **Shizuku 13.6.0 UserService crashes on MediaTek/Android 16 (`LoadedApk.makeApplicationInner` NPE); 13.5.4 works and was verified with `privileged=true` (UID 2000).**
- **Debian environment:** PRoot 5.1.107.104 + loader/talloc/shmem from Termux live in `jniLibs/<abi>/` and must be extracted (`useLegacyPackaging=true`, `extractNativeLibs=true`). Guest rootfs is in `filesDir/linux/debian/rootfs`, owned by the app UID; PRoot fakes root. Do not run the whole distro as root/Shizuku: files become root-owned and the app cannot manage them. Host privileges go through `PrivilegeBridge` + `lldroid-priv`/`sudo` helpers.
  - Never set `PROOT_NO_SECCOMP` (any value disables seccomp and breaks apt `rename`).
  - Keep `-b <rootfs>/.l2s:<rootfs>/.l2s`; without the self-bind perl/dpkg hardlinks fail.
  - Extract the rootfs in-process (commons-compress); Android blocks raw `fork`, and external tar under PRoot is fragile.
  - **16 KB page size:** the Debian rootfs is 4 KB-only, so 16 KB devices run PRoot with `-q <nativeLibraryDir>/libqemu-user.so` (qemu-user 11.1.4 from Termux) and `PROOT_FORCE_FOREIGN_BINARY=1`. qemu is bundled for `arm64-v8a`/`x86_64` only; 4 KB devices never use it. Its bionic libraries are assets under `assets/debian/qemu/<abi>/` and are staged to `filesDir/linux/lib` under SONAME names. Do not add `-q` on 4 KB, do not drop the force-foreign flag, and keep the bundled ELFs 16 KB aligned (`scripts/check_debian_runtime.py` enforces p_align ≥ 0x4000).
  - qemu mode cannot change ids (`setgroups`/`setresuid` are not emulated for the emulator process): apt sandbox is disabled via `/etc/apt/apt.conf.d/99lldroid-qemu` (`APT::Sandbox::User "root"`) and the `sudo` wrapper runs guest commands directly when `LLDROID_SUDO_DIRECT=1`. Keep both; real `sudo` fails with `PERM_SUDOERS` under qemu.
  - bionic inside the guest prints `failed to find generated linker configuration` on every qemu exec; `DebianOutputFilter` removes it. Do not treat it as an error.
  - The bridge uses loopback TCP + per-process token and the same deny-list as `privileged=true`; there are no dangerous-command confirmations by project decision (audit only). Terminal logs persist in `filesDir/terminal`.
  - Licenses: PRoot GPL-2.0, qemu-user GPL-2.0 plus its LGPL/GPL/MIT/BSD libraries, talloc LGPL-3.0, libandroid-shmem BSD-3-Clause, commons-compress Apache-2.0; `scripts/check_debian_runtime.py` verifies pinned binaries and 16 KB alignment.
- **Settings persistence:** `SettingsManager` (SharedPreferences). Language, active provider, per-provider key/model, cached model lists, custom providers, action limit, root/Shizuku flags.
