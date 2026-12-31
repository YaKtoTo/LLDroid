<div align="center">
  <img src="docs/assets/logo.png" width="112" alt="LLDroid">
  <h1>LLDroid</h1>
  <p><b>Autonomous AI agent for Android with a built-in Debian 13 environment</b><br>
  Sees the screen, taps, types, runs commands, runs full Linux tools without root, and explains every step in chat.</p>

  <p>
    <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square" alt="Android 10+">
    <img src="https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square" alt="Kotlin 1.9.24">
    <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=flat-square" alt="Jetpack Compose">
    <img src="https://img.shields.io/badge/Python-3.11%2B-3776AB?style=flat-square" alt="Python 3.11+">
    <img src="https://img.shields.io/badge/Debian-13%20trixie-A81D33?style=flat-square" alt="Debian 13">
    <a href="https://github.com/YaKtoTo/LLDroid/actions/workflows/ci.yml"><img src="https://github.com/YaKtoTo/LLDroid/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
    <a href="https://github.com/YaKtoTo/LLDroid/releases/latest"><img src="https://img.shields.io/github/v/release/YaKtoTo/LLDroid?style=flat-square&label=release" alt="Release"></a>
  </p>

  <p>
    <a href="README.ru.md"><img src="https://img.shields.io/badge/lang-%D0%A0%D1%83%D1%81%D1%81%D0%BA%D0%B8%D0%B9-555?style=flat-square" alt="Русский"></a>
  </p>
</div>

---

**Download:** [latest APK release](https://github.com/YaKtoTo/LLDroid/releases/latest) — release APK for Android 10 and newer.

**LLDroid** is an experimental agent that controls an Android device through the Accessibility API. The model receives the UI tree (and can request OCR, the full XML tree or a screenshot), decides what to do next, and performs actions: taps, swipes, text input, app launches, and shell commands. Every step is visible in the chat.

It also ships with a **built-in Debian 13 (trixie) environment**: PRoot runs a full Linux userland on the phone without root, with `apt`, `gcc`, `git`, Python, `/workspace` and `/sdcard`; on 16 KB page-size devices a bundled qemu-user runs the 4 KB Debian userland.

The project consists of three independent parts.

| Part | Runs on | What it does |
|------|---------|--------------|
| **Android app** | Phone | Full agent loop without a PC: chat, vision, actions, conversation history |
| **Python core** | PC or Termux | CLI for the autonomous agent, phone control over ADB, pluggable LLM providers |
| **Connector SDK** | PC or server | Host adapter for external agents: outgoing WSS, JSON-RPC 2.0, typed device commands |

## Highlights

- **Built-in Debian 13 environment** — PRoot for `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`, no root required; `apt`, compilers, Python, git, `/workspace`, `/sdcard`; bundled qemu-user on 16 KB devices; privileged host commands via the root/Shizuku bridge.
- **Autonomous on-device agent** — Accessibility UI tree, OCR/vision, gestures, files, web and shell with per-step verification; multiple LLM providers and a custom OpenAI-compatible provider.
- **Extensible** — MCP client, local skills, subagent/task modules, Python core, and a secure WSS connector SDK for external agents.
- **Modern UI v4** — Jetpack Compose, Material 3, Liquid Glass header/composer, quick New chat, model picker with configured providers, RU/EN.

## Features

### Agent

- Runs the conversation itself: plan, tool calls, verification against a fresh screen.
- Per-task step limit (10-500) or unlimited, plus batched actions: several taps/swipes/waits in one model turn instead of one round-trip per click.
- Taps, text input and scrolling by accessibility node (`node`, `text`, `rid`) with a coordinate fallback; `wait_for`, `wait_gone` and `scroll_to` for animations, toasts and long lists.
- Persistent memory between chats: facts, preferences and paths; secrets are rejected by policy.
- In-run context compaction is model-driven: old steps are summarized by the model instead of being truncated; the system prompt, goal and the last 8 messages stay intact.
- Automatic LLM retries with backoff on network errors, 408/425/429/5xx and `Retry-After`.
- Reasoning levels (Off / Low / Medium / High) for supported models, with a switch in the top model menu. The harness sends the provider-specific field (`reasoning_effort`, Claude thinking, Gemini thinkingConfig, DeepSeek thinking) and falls back without it if the gateway rejects it. Native reasoning (`reasoning_content`, Claude thinking blocks, Gemini thought parts) is streamed into the chat and shown live.
- Model picker in the chat header: switch the active model without opening Settings.
- Does not control its own chat UI - the chat stays under user control.
- Provider picker: Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM or OpenCode Zen, plus any OpenAI-compatible provider (name, base URL, key). Model IDs are loaded from the provider API, not hardcoded, and refreshed when the API section is opened after the 6-hour cache TTL expires.
- Remote connector for external agents: WSS, JSON-RPC 2.0 and a typed command set, independent of the LLM chat.
- Stop from the chat, the notification, or the stop square on the floating badge. The badge is draggable, snaps to the screen edge and can be closed with ×.

### Interface

- Modern LLDroid UI v4 chat (Material 3): chronological thoughts and tool calls, Liquid Glass header/model capsule, quick "New chat" button, and a model picker that shows only configured providers.
- Markdown in agent replies: GFM headings, lists, task lists, tables, blockquotes, links, inline styles and fenced code with syntax highlighting and a copy button. Images are loaded inline; raw HTML stays text.
- Steps between two answers collapse into one line: «12 calls · 3 thoughts — Tap ×5, Shell ×2».
- Conversation history: Today / Yesterday / Earlier groups, AI-generated short titles, rename and delete.
- Message queue: type and send while the agent is running; queued messages start automatically after a **successful** run, survive a restart (they reappear in the panel but do not auto-resume after process death), and can be removed or sent immediately. After an error or Stop the queue stays parked until you tap Send/Now.
- Per-message menu: copy the full Markdown answer and user messages; retry the last answer; error/stopped labels under messages. Stop is global: composer, notification or the stop square on the badge.
- Drafts per chat, jump-to-latest button with an unread badge, rounded composer with a circular send button.
- Attachments: paperclip in the composer, images and files copied into app storage. Pending files show as square thumbnails with a remove cross; sent images render as a thumbnail grid and open full-screen on tap. Attachments are passed to the agent as paths; images are inspected with `see_file`.
- The floating indicator can be moved by the agent itself: the `bubble` tool (corner or coordinates) when the bubble covers a control it needs to see or tap.
- Memory editor: Settings → Memory lets you add, pin, delete or clear facts and toggle memory injection.
- Conversational tasks end with `reply`; device tasks end with `done` after verification against a fresh screen.
- In-app language switch: Russian and English for the interface, labels, settings and notifications. The agent replies in the user's language; existing messages keep their original language.
- Material Expressive 3, predictive back on Android 13+, smooth screen transitions.
- Floating status bubble over other apps: draggable, snaps to the edge, shows a progress arc while running, has stop and close buttons, and can be disabled in Settings. The agent can move it with the `bubble` tool when it blocks the UI.

### Observation and actions

- Default observation: a compact accessibility tree with type (BTN/EDIT/TXT/…), label, resource ID, center coordinates and toggle state (`[ON]`/`[OFF]`). The full XML tree adds classes and exact bounds.
- The agent chooses extra vision tools per step: on-device OCR (Tesseract, rus+eng), the full UI tree XML, a `screenshot` saved as a PNG, a multimodal `see` call for the current screen, `see_file` for an image file (chat attachment, Download, `/workspace`), `see_region` to crop and upscale a screen area, `see_grid` to overlay labeled coordinates, and `ocr_region` for upscaled regional OCR. Images are downscaled to 900 px before the vision request.
- File tools: list, read (with offset paging), regex grep, tail, write (up to 1M chars), move, copy and mkdir inside the app storage, `/sdcard` and Debian `/workspace`.
- Web tools: `web_search` through the provider configured in Settings - DeepSeek Search API (reuses the DeepSeek key), local SearXNG, or Exa, Tavily, Brave Search and Serper with a key; DuckDuckGo/Bing stay as a no-key fallback. `webfetch` returns page text/HTML and blocks local/private hosts by default; a Settings switch allows localhost/LAN for dev servers. A run has a budget of 12 web calls.
- Clipboard get/set, permission deep links, and `request_permission` for files/accessibility/overlay/notifications.
- Shell: `cwd` under the app dir, `/sdcard` or Debian `/workspace`; `timeout_ms` accepts 1–600 s (the prompt asks Android commands to stay within 120 s); optional `privileged` root/Shizuku; separate stdout/stderr. `show=true` opens a live terminal; the tool card reopens the last session.
- Screenshots as artifacts, taps, swipes, text input, system keys, app launches, file access.
- Shell with three backends: plain, root (`su`), and Shizuku (shell UID). Privileges escalate automatically for `logcat`.

### Debian environment

- Debian 13 (trixie) runs inside the app via PRoot for `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`; no root required.
- Settings → Linux environment downloads and SHA-verifies the rootfs (slim debuerreotype), extracts it in-process, runs `apt-get update` and installs `sudo`. `apt` and `sudo` work out of the box; `gcc`, `git` and `python3` are installed with `apt` when needed.
- The terminal is read-only with session history that survives restarts; `shell` can target `debian`, `android` or `auto`.
- User root/Shizuku is passed into Debian only through `PrivilegeBridge` (`lldroid-priv`/`sudo`), with an audit trail.
- 16 KB page-size devices use a bundled qemu-user 11.1.4 runner; 4 KB devices use native PRoot. arm64 16 KB is pending a physical device.

### Privacy

- API keys for the supported providers (Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM, OpenCode Zen) are entered in the app and stored only on the device. No keys in the APK or repository.
- Chat history is kept in local JSON files in the app's private storage.

### Providers

The app supports Gemini, Claude, OpenAI, DeepSeek, NVIDIA NIM and OpenCode Zen (plus custom OpenAI-compatible providers); the Python core supports Gemini, Claude, OpenAI, DeepSeek and NVIDIA NIM. Configure a key wherever you run the agent.

| Provider | In the app | In `.env` |
|----------|------------|-----------|
| Gemini | Settings → API → Gemini | `GEMINI_API_KEY`, `LLM_MODEL=gemini` |
| Claude | Settings → API → Claude | `CLAUDE_API_KEY`, `LLM_MODEL=claude` |
| OpenAI | Settings → API → OpenAI | `OPENAI_API_KEY`, `LLM_MODEL=openai` |
| DeepSeek | Settings → API → DeepSeek | `DEEPSEEK_API_KEY`, `LLM_MODEL=deepseek` |
| NVIDIA NIM | Settings → API → NVIDIA | `NVIDIA_API_KEY`, `LLM_MODEL=nvidia` |
| OpenCode Zen | Settings → API → OpenCode Zen | — (app only) |

Each provider has its own model field in the app, so changing one does not affect the others. Model lists are cached per provider for 6 hours; changing the saved API key invalidates the cache, and a failed or empty refresh keeps the last successful list.

Custom providers: add any OpenAI-compatible API with a name, base URL and key. The app loads model IDs from the provider's `/models` endpoint (manual ID entry is available) and keeps models, keys and the vision flag per provider.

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
    E --> DB["Debian 13: PRoot / qemu-user"]
    S --> R["Chat history in JSON"]
```

Python core:

```mermaid
flowchart LR
    CLI["CLI"] --> L["Agent Loop"]
    L --> M["LLM provider"]
    L --> ENV["Environment"]
    ENV --> MOCK["Mock"]
    ENV --> ADB["PCADB"]
    ENV --> TM["Termux"]
    L --> LOG["Audit and checkpoints"]
```

## Screenshots

<p align="center">
  <img src="docs/assets/screenshots/chat-v4.png" width="32%" alt="LLDroid UI v4 chat with Markdown and a code block">
  <img src="docs/assets/screenshots/model-picker.png" width="32%" alt="Model picker with configured providers and reasoning levels">
  <img src="docs/assets/screenshots/settings-v4.png" width="32%" alt="LLDroid UI v4 settings">
</p>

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
| `LLM_MODEL` | `deepseek` | `gemini`, `claude`, `openai`, `deepseek`, `nvidia` (OpenCode Zen is app-only) |
| `SAFETY_MODE` | `strict` | `strict`, `normal`, `permissive` |
| `ENVIRONMENT` | `auto` | `auto`, `mock`, `pcadb`, `termux`, `native` |
| `MAX_STEPS_PER_TASK` | `30` | positive integer |

Add the API key for the chosen provider to `.env`; the variable names are listed in `.env.example`.

Run a task on a phone connected over ADB:

```powershell
adb devices
python -m src.main --task "Open Chrome"
```

### Remote connector

The connector exposes LLDroid device control to external agents over the
LLDroid Agent Connector Protocol (LACP 0.1): outgoing WSS, JSON-RPC 2.0, typed
UI snapshots and opt-in input/shell permissions. One command runs at a time
(`BUSY`), long-running commands can be cancelled, and shell/app launches require
a local confirmation. It is separate from the chat agent and never uses an LLM
key.

```bash
cd connector/python
pip install -e .
lldroid-connector pair --port 8765 --pairing-code 123456
lldroid-connector probe --port 8765
```

Docs: [overview](docs/connector/README.ru.md), [protocol](docs/connector/protocol.md),
[security](docs/connector/security.md), [pairing](docs/connector/pairing.md).
SDK: [connector/README.md](connector/README.md).

Checks before committing:

```powershell
.venv\Scripts\ruff.exe check src/ tests/
.venv\Scripts\mypy.exe src/
.venv\Scripts\pytest.exe tests/ -q
```

`ruff` with `line-length=100`, `mypy` in strict mode, 174 tests.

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
│       ├── MarkdownMessage.kt        GFM renderer for agent replies
│       ├── MarkdownParser.kt         CommonMark/GFM parser to blocks
│       ├── CodeHighlighter.kt        fenced-code tokenizer
│       ├── ProviderConfig.kt         built-in and custom providers
│       ├── ProviderDialog.kt         add/edit OpenAI-compatible provider
│       ├── LicensesScreen.kt         offline license viewer
│       ├── ModelSupport.kt           vision heuristics and migration
│       ├── FileTools.kt              file list/read/grep/tail/write/move/copy
│       ├── MemoryStore.kt            long-term facts and prompt selection
│       ├── MemoryScreen.kt           memory editor
│       ├── TitleGenerator.kt         AI chat titles
│       ├── OverlayBubble.kt          draggable floating indicator
│       ├── DeviceTools.kt            clipboard and permission deep links
│       ├── WebTools.kt               web search and page fetch
│       ├── SearchProvider.kt         search provider list
│       ├── WebSearchSettingsSection.kt   search provider settings
│       ├── TesseractVisionProvider.kt       on-device OCR
│       ├── ShizukuBridge.kt          shell via Shizuku
│       └── ui/theme/                 Material Expressive 3
├── src/                              Python core: planner, executor, guard, environments
├── connector/                        external-agent host SDK, protocol schema, examples
├── tests/                            Python core tests
├── docs/                             status, specification, roadmap, connector
└── scripts/                          debug and service scripts
```

## Documentation

| Document | About |
|----------|-------|
| [docs/technical-specification.md](docs/technical-specification.md) | Technical specification and architecture |
| [docs/STATUS.md](docs/STATUS.md) | Current state and on-device verification |
| [docs/roadmap.md](docs/roadmap.md) | Roadmap |
| [docs/vision-options.md](docs/vision-options.md) | Vision tools chosen by the agent |
| [docs/ocr-handoff.md](docs/ocr-handoff.md) | OCR notes |
| [docs/connector/README.ru.md](docs/connector/README.ru.md) | Remote connector overview |
| [docs/connector/protocol.md](docs/connector/protocol.md) | LACP 0.1 method reference |
| [docs/connector/security.md](docs/connector/security.md) | Connector threat model and policy |
| [docs/connector/pairing.md](docs/connector/pairing.md) | Pairing and token lifecycle |
| [docs/TODO.md](docs/TODO.md) | Unfinished and unverified work |
| [docs/release/CHECKLIST.md](docs/release/CHECKLIST.md) | Release checklist |
| [docs/release/SIGNING.md](docs/release/SIGNING.md) | Release signing, keystore and GitHub Secrets |
| [docs/release/FDROID.md](docs/release/FDROID.md) | F-Droid metadata, anti-features and reproducible build |
| [docs/release/RUSTORE.md](docs/release/RUSTORE.md) | RuStore metadata and checklist |
| [docs/legal/PRIVACY_POLICY.ru.md](docs/legal/PRIVACY_POLICY.ru.md) | Privacy policy (Russian) |
| [AGENTS.md](AGENTS.md) | Development rules for people and AI agents |

## Limitations

- The `see` tool needs a vision model: DeepSeek V4.1 Flash accepts images, V4 Pro does not. Vision support is inferred (DeepSeek/NVIDIA heuristics; OpenAI/Claude/Gemini assumed), not verified per model.
- The default observation is the accessibility tree; OCR, the full tree, `screenshot` and `see` are tools chosen by the agent. The harness auto-adds OCR when the tree has fewer than 3 labeled elements.
- Web search follows the provider selected in Settings; a local SearXNG needs `json` in `search.formats` (html is optional). `webfetch` blocks local/private hosts unless explicitly enabled. Exa/Tavily/Brave/Serper are implemented, but live tests with real keys are still pending.
- Memory stores facts and paths, not secrets: the keyword filter rejects passwords, tokens, 2FA and card data, but it is coarse — a plain high-entropy password without keywords can still be saved. Use a password manager for credentials.
- Duolingo-style WebView/canvas screens are covered by auto-OCR, `drag` and `long_press`; audio exercises need a microphone tool and are not supported yet. Live Duolingo verification is pending.
- Run limits: 12 web calls, `wait_for` up to 30 s, `scroll_to` up to 20 swipes, queue 20 messages, memory 200 entries × 500 chars, attachments up to 25 MB each.
- "Off" for reasoning is best-effort: o-series, Gemini 2.5 Pro/3.x/4.x and Claude 5.x cannot always disable thinking, so the field is omitted and the model may still reason. The UI notes this in the model menu.
- Privileged shell needs root or Shizuku enabled in Settings; destructive commands stay blocked.
- Debian arm64 16 KB live testing is still pending a physical device; x86_64 16 KB is verified.
- The Python core and the Android app are independent control paths.
- The remote connector is opt-in; input and shell permissions are separate, shell is off by default. Shell and app launches require a local confirmation.

## Contributing

Issues and pull requests are welcome. CI runs `ruff`, `mypy`, `pytest`, the connector tests, `assembleDebug` + `testDebugUnitTest` on JDK 17, and the legal/runtime checks. You can run the same commands locally before pushing, but CI is the gate. The project is maintained in Russian.

## License

Licensed under the [Apache License 2.0](LICENSE). Copyright notice is in [NOTICE](NOTICE).

The APK also bundles the license texts and notices of its third-party dependencies in
`app/src/main/assets/legal/`; they are available offline in the app under
**Settings → About → Licenses**.
