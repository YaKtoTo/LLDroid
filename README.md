<div align="center">
  <img src="docs/assets/logo.png" width="112" alt="LLDroid">
  <h1>LLDroid</h1>
  <p><b>Autonomous AI agent for Android</b><br>
  Sees the screen, taps, types, runs commands, and explains every step in chat.</p>

  <p>
    <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square" alt="Android 10+">
    <img src="https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square" alt="Kotlin 1.9.24">
    <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=flat-square" alt="Jetpack Compose">
    <img src="https://img.shields.io/badge/Python-3.11%2B-3776AB?style=flat-square" alt="Python 3.11+">
    <a href="https://github.com/YaKtoTo/LLDroid/releases/latest"><img src="https://img.shields.io/github/v/release/YaKtoTo/LLDroid?style=flat-square&label=release" alt="Release"></a>
  </p>

  <p>
    <a href="README.ru.md"><img src="https://img.shields.io/badge/lang-%D0%A0%D1%83%D1%81%D1%81%D0%BA%D0%B8%D0%B9-555?style=flat-square" alt="Русский"></a>
  </p>
</div>

---

**Download:** [latest APK release](https://github.com/YaKtoTo/LLDroid/releases/latest) — debug build for Android 10 and newer.

**LLDroid** is an experimental agent that controls an Android device through the Accessibility API. The model receives the UI tree and screenshots, decides what to do next, and performs actions: taps, swipes, text input, app launches, and shell commands. Every step is visible in the chat.

The project consists of two independent parts.

| Part | Runs on | What it does |
|------|---------|--------------|
| **Android app** | Phone | Full agent loop without a PC: chat, vision, actions, conversation history |
| **Python core** | PC or Termux | CLI and HTTP server, phone control over ADB, pluggable LLM providers |

## Features

### Agent

- Runs the conversation itself: plan, tool calls, verification against a fresh screen.
- Per-task step limit (10–500) and a deny-list of dangerous shell commands.
- Does not control its own chat UI — the chat stays under user control.
- Provider picker: Gemini, Claude, OpenAI, or DeepSeek, each with its own API key and editable model.
- Stop from the chat, the notification, or a long press on the floating badge.

### Interface

- OpenCode-style chat: thoughts and tool calls in chronological order.
- Steps between two answers collapse into one line: «12 calls · 3 thoughts — Tap ×5, Shell ×2».
- Conversation history: Today / Yesterday / Earlier groups, auto titles, rename and delete.
- Material Expressive 3, predictive back, smooth screen transitions.
- Floating status bubble over other apps: spinner while running, done when finished.

### Vision and actions

- Accessibility tree: text, classes, resource IDs, bounds.
- Screenshots and on-device OCR (Tesseract, rus+eng).
- Taps, swipes, text input, system keys, app launches, file access.
- Shell with three backends: plain, root (`su`), and Shizuku (shell UID). Privileges escalate automatically for `logcat`.

### Privacy

- API keys for the supported providers (Gemini, Claude, OpenAI, DeepSeek) are entered in the app and stored only on the device. No keys in the APK or repository.
- Chat history is kept in local JSON files in the app's private storage.

### Providers

The app and the Python core support the same providers. Configure a key wherever you run the agent.

| Provider | In the app | In `.env` |
|----------|------------|-----------|
| Gemini | Settings → API → Gemini | `GEMINI_API_KEY`, `LLM_MODEL=gemini` |
| Claude | Settings → API → Claude | `CLAUDE_API_KEY`, `LLM_MODEL=claude` |
| OpenAI | Settings → API → OpenAI | `OPENAI_API_KEY`, `LLM_MODEL=openai` |
| DeepSeek | Settings → API → DeepSeek | `DEEPSEEK_API_KEY`, `LLM_MODEL=deepseek` |

Each provider has its own model field in the app, so changing one does not affect the others.

## How it works

Android app:

```mermaid
flowchart LR
    U["Task in chat"] --> S["AgentSession"]
    S --> C["AgentCore"]
    C <--> D["LLM API"]
    C --> V["Vision"]
    V --> T["Accessibility tree"]
    V --> O["Screenshots and OCR"]
    C --> E["ActionExecutor"]
    E --> G["Gestures and input"]
    E --> P["Apps and keys"]
    E --> H["Shell: plain, root, Shizuku"]
    S --> R["Chat history in JSON"]
```

Python core:

```mermaid
flowchart LR
    CLI["CLI or HTTP server"] --> L["Agent Loop"]
    L --> M["LLM provider"]
    L --> ENV["Environment"]
    ENV --> MOCK["Mock"]
    ENV --> ADB["PCADB"]
    ENV --> TM["Termux"]
    L --> LOG["Audit and checkpoints"]
```

## Quick start: Android

Requirements:

| Component | Version |
|-----------|---------|
| JDK | 17 |
| Gradle | 8.10 |
| Android Gradle Plugin | 8.7.0 |
| Kotlin | 1.9.24 |
| compileSdk / targetSdk | 35 |
| Minimum Android version | 10 (API 29) |

Build:

```powershell
git clone https://github.com/YaKtoTo/LLDroid.git
cd LLDroid

$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.17.10-hotspot"
$env:ANDROID_HOME = "C:\Dev\android"
.\gradlew assembleDebug

adb install -r app\build\outputs\apk\debug\app-debug.apk
```

```bash
# Linux / macOS
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk
./gradlew assembleDebug
```

After installation:

1. Enable the accessibility service: Android Settings → Accessibility → LLDroid.
2. Open the app and go to menu → Settings → API.
3. Choose a provider, paste its API key, and tap Save.
4. Type a task in the chat.

> Gradle, AGP, and Kotlin versions are pinned. JDK 17 is required: newer JDKs break the build. In Android Studio, open the repository root, not the `app` folder.

## Quick start: Python core

```powershell
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
copy .env.example .env
```

Fill in `.env`:

| Variable | Default | Values |
|----------|---------|--------|
| `LLM_MODEL` | `deepseek` | `gemini`, `claude`, `openai`, `deepseek` |
| `SAFETY_MODE` | `strict` | `strict`, `normal`, `permissive` |
| `ENVIRONMENT` | `auto` | `auto`, `mock`, `pcadb`, `termux`, `native` |
| `MAX_STEPS_PER_TASK` | `30` | positive integer |

Add the API key for the chosen provider to `.env`; the variable names are listed in `.env.example`.

Run a task on a phone connected over ADB:

```powershell
adb devices
python -m src.main --task "Open Chrome"
```

HTTP server for app integration:

```powershell
python -m src.main --server --port 8765
```

Checks before committing:

```powershell
.venv\Scripts\ruff.exe check src/ tests/
.venv\Scripts\mypy.exe src/
.venv\Scripts\pytest.exe tests/ -q
```

`ruff` with `line-length=100`, `mypy` in strict mode, 144 tests.

## Repository layout

```text
LLDroid/
├── app/                              Android app
│   └── src/main/java/com/lldroid/agent/
│       ├── AgentCore.kt              agent loop and LLM calls
│       ├── ActionExecutor.kt         gestures, shell, screenshots
│       ├── LldroidAccessibilityService.kt   UI tree and floating badge
│       ├── AgentSession.kt           chat state and persistence
│       ├── ConversationStore.kt      conversation history in JSON
│       ├── ChatBlocks.kt             step grouping
│       ├── TesseractVisionProvider.kt       on-device OCR
│       ├── ShizukuBridge.kt          shell via Shizuku
│       └── ui/theme/                 Material Expressive 3
├── src/                              Python core: planner, executor, guard, environments
├── tests/                            Python core tests
├── docs/                             status, specification, roadmap
└── scripts/                          debug and service scripts
```

## Documentation

| Document | About |
|----------|-------|
| [docs/technical-specification.md](docs/technical-specification.md) | Technical specification and architecture |
| [docs/STATUS.md](docs/STATUS.md) | Current state and on-device verification |
| [docs/roadmap.md](docs/roadmap.md) | Roadmap |
| [docs/vision-options.md](docs/vision-options.md) | Vision options |
| [docs/ocr-handoff.md](docs/ocr-handoff.md) | OCR notes |
| [AGENTS.md](AGENTS.md) | Development rules for people and AI agents |

## Limitations

- Some LLM APIs do not accept images, so OCR runs on-device.
- Tesseract OCR is experimental; Accessibility is the primary vision mode.
- Shizuku and Vision LLM modes are disabled in settings until implemented.
- The Python core and the Android app are independent control paths.

## Contributing

Issues and pull requests are welcome. Before opening a PR, run `ruff`, `mypy`, and `pytest`; for the Android part, make sure the project builds with JDK 17. The project is maintained in Russian.
