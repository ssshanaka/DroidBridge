# DroidBridge

**Turn any physical Android phone into a live, IDE-connected device cockpit, APK deployer, telemetry console, and bidirectional AI agent QA environment — completely local-first over USB or Wi-Fi.**

DroidBridge consists of two cleanly separated, production-ready components that communicate over a fast, open local protocol:

1. **DroidBridge Android Companion (`app/`)** — Native Kotlin + Jetpack Compose app embedding a WebSocket server (`:8765`), HTTP + MCP + SSE server (`:8766`), hardware-accelerated screen streamer (`DBSF`), chunked APK installer (`DBPK`), multi-window Accessibility QA & layout audit engine, real-time `AppBehaviorEventBus`, and declarative Material 3 Live Stage.
2. **DroidBridge VS Code Extension (`droidbridge-vscode/`)** — Standalone TypeScript extension providing plug-and-play USB (`adb forward`) & Wi-Fi (mDNS) discovery, multi-device switching, interactive Live Phone Mirror, Telemetry & Logcat panel, **43 VS Code Language Model & MCP tools**, and a declarative multi-step **QA Scenario Runner**.

---

## Architecture Overview

```text
┌──────────────────────────────────────────────────────────────────────────┐
│                     Workstation (VS Code / AI Agents)                    │
│                                                                          │
│  ┌──────────────────────────────┐    ┌────────────────────────────────┐  │
│  │  DroidBridge VS Code Ext     │    │  External MCP Clients          │  │
│  │  • Live Phone Mirror Webview │    │  (Cursor, Claude, Antigravity, │  │
│  │  • Device Cockpit & Telemetry│    │   OpenCode, custom scripts)    │  │
│  │  • 43 VS Code LM Tools       │    └───────────────┬────────────────┘  │
│  │  • QA Scenario Runner        │                    │ HTTP / SSE        │
│  │  • Local MCP Proxy (:8776) ◄─┼────────────────────┘                   │
│  └──────────────┬───────────────┘                                        │
└─────────────────┼────────────────────────────────────────────────────────┘
                  │ USB (`adb forward` per-serial) OR Wi-Fi (mDNS + Pairing)
                  ▼
┌──────────────────────────────────────────────────────────────────────────┐
│                 Physical Android Phone (DroidBridge App)                 │
│                                                                          │
│  • WebSocket Server (:8765)  — JSON commands, live `app_event` push,     │
│                                `DBSF` JPEG frames, `DBPK` APK chunks     │
│  • HTTP / MCP / SSE (:8766)  — 36 embedded MCP tools, 9 MCP resources,   │
│                                REST control & `/api/app-event` hook      │
│  • Accessibility QA Engine   — Multi-window UI tree (`node_id`),         │
│                                automatic `state_diff`, UI layout audit   │
│  • MediaProjection & Audio   — Live mirror, PNG screenshot, MP4 record   │
│  • Telemetry & Crash Engine  — Logcat, Crash/ANR, RAM/CPU/Jank metrics   │
│  • Custom App Hook Receiver  — `com.droidbridge.ACTION_APP_EVENT`        │
└──────────────────────────────────────────────────────────────────────────┘
```

---

## Key Capabilities

### Live Device Mirroring & Plug-and-Play Developer UX
- **Zero-Config USB Plug & Play**: Plug in an Android phone with USB debugging enabled and DroidBridge automatically configures `adb forward`, launches the companion app, and connects — with exponential-backoff auto-reconnect on USB replug.
- **Multi-Device Switching**: Connect two or more phones simultaneously via per-serial isolated USB ports or Wi-Fi IPs and switch active targets in one click or tool call.
- **Interactive Live Phone Mirror**: Click, drag/swipe, long-press, type from your desktop keyboard, rotate between Portrait/Landscape/Auto, choose adaptive FPS/Quality presets (`Crisp`, `Balanced`, `Smooth`), and sync clipboard bidirectionally.
- **One-Click ADB Permissions**: Grant `AccessibilityService` and `READ_LOGS` directly from the VS Code sidebar without manual ADB commands.
- **One-Click APK Deployment & Live Stage**: Stream local APKs over `DBPK` chunked transfer with `PackageInstaller` status tracking, or push declarative Material 3 JSON UI trees (`*.stage.json`) on save for instant preview without rebuilding.

### Bidirectional AI Agent Testing, QA & Validation
- **Automatic After-Action `state_diff`**: Every interaction (`tap_node`, `type_into_field`, `scroll_action`, `long_press_element`, `drag_and_drop`, `open_deep_link`, etc.) automatically returns what changed on screen — active Activity/package, added/removed visible text, keyboard state, new toasts/dialogs, and crash deltas.
- **UI Placement & Layout Auditor**: Inspect the live multi-window Accessibility hierarchy with `dp` bounds, normalized `0..1` coordinates, and run `droidbridge_audit_ui_layout` to catch overlapping interactive controls, off-screen clipping, `< 48dp` touch targets, and missing accessibility labels with a 0–100 layout health score.
- **Full Interaction & Form Suite**: Target elements by snapshot `node_id` (`n12`), visible text, `view_id`, `hint`, `class_name`, or `nth` match — supporting tap, double-tap, long-press, drag-and-drop, clear-and-type with submit verification, container-targeted scroll, `wait_for_idle`, `wait_until_gone`, `assert_element_state`, deep links, and custom Intent broadcasts.
- **Real-Time App Behavior Feed**: Stream sequenced `app_event` notifications (`screen_changed`, `toast`, `dialog_opened`, `view_clicked`, `scrolled`, `text_changed`, `crash`, `custom_app_event`) over WebSocket and SSE (`/mcp/sse`, `/api/events`).
- **Zero-Code for Any APK + Optional Custom App Hook**: Works out of the box on any installed Android app via Accessibility & Logcat, and lets your app under test emit rich internal state transitions in 3 lines of Kotlin with zero SDK dependency.
- **Multi-Step QA Scenario Runner**: Execute declarative JSON QA suites (launch, interact, wait, assert, layout audit, crash check) with automatic failure bundles (screenshot + UI tree + W/E Logcat + crash traces) saved to `.droidbridge/qa-reports/`.

---

## Quick Start

### 1. Build & Install the Android Companion App

**Requirements:** JDK 17+, Android SDK (`minSdk 26`), and `adb`.

```bash
# Build debug APK
./gradlew :app:assembleDebug

# Install onto a USB-connected Android phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open **DroidBridge** on your phone:
- For **USB Plug & Play**, ensure **Trust Local USB (`adb forward`)** is enabled in DroidBridge Settings (enabled by default).
- For **Wi-Fi**, connect both phone and workstation to the same LAN and note the 6-digit pairing code shown on the Dashboard.

### 2. Build & Run the VS Code Extension

**Requirements:** Node.js 20+, Visual Studio Code 1.93+, and `adb` on `PATH` (or set via `droidbridge.adbPath`).

```bash
cd droidbridge-vscode
npm install
npm run check-types
npm run build
```

- **Develop / Debug**: Open `droidbridge-vscode/` in VS Code and press **F5** to start an Extension Development Host.
- **Package & Install Locally**:
  ```bash
  cd droidbridge-vscode
  npm run package
  code --install-extension droidbridge-vscode-1.0.0.vsix
  ```

### 3. Connect Your Phone in VS Code

1. Open the **DroidBridge** icon in the VS Code Activity Bar.
2. Plug in your phone via USB (auto-connects immediately) or click **Connect USB** / **Scan Wi-Fi**.
3. Click **Grant ADB Permissions** once to enable Accessibility QA & full Logcat.
4. Click **Open Live Mirror** to interact with your phone live inside VS Code.

---

## Connecting AI Agents (MCP & VS Code LM Tools)

### Native VS Code AI Agents (Copilot / Chat)
All **43 `droidbridge_*` tools** are automatically registered via VS Code's `vscode.lm` Language Model Tools API as soon as the extension activates — no extra config needed.

### External MCP Clients (Cursor, Claude, Antigravity, OpenCode, etc.)
The VS Code extension exposes a local MCP proxy on **`http://127.0.0.1:8776`** (configurable via `droidbridge.mcpProxyPort`) that routes to whichever phone is currently active:

```json
{
  "mcpServers": {
    "droidbridge": {
      "url": "http://127.0.0.1:8776/mcp",
      "sseUrl": "http://127.0.0.1:8776/mcp/sse"
    }
  }
}
```

Or connect directly to the Android companion's embedded MCP server (over USB `adb forward tcp:8766 tcp:8766` or Wi-Fi):

```json
{
  "mcpServers": {
    "droidbridge-device": {
      "url": "http://127.0.0.1:8766/mcp",
      "headers": {
        "Authorization": "Bearer <PAIRING_TOKEN>"
      }
    }
  }
}
```

---

## Optional Zero-SDK Custom App Telemetry Hook

DroidBridge tests any installed APK with zero code changes. If you want your app under test to emit rich internal state (e.g., checkout state, feature flags, network timings, validation errors) directly into the agent's real-time event feed, send a standard Android broadcast — no dependency required:

```kotlin
context.sendBroadcast(Intent("com.droidbridge.ACTION_APP_EVENT").apply {
    putExtra("event_name", "checkout_validated")
    putExtra("screen", "CheckoutScreen")
    putExtra("summary", "Cart validated with 3 items")
    putExtra("state_json", """{"cartCount":3,"totalCents":4599,"promoApplied":true}""")
})
```

See [`docs/AGENT_QA_GUIDE.md`](docs/AGENT_QA_GUIDE.md) for HTTP hook options, agent-to-app test broadcasts, layout audit thresholds, and full QA scenario JSON recipes.

---

## Repository Structure

```text
.
├── app/                         # Android Companion App (Kotlin, Jetpack Compose, Gradle KTS)
│   └── src/main/java/com/example/
│       ├── data/                # Settings, repositories, local state
│       ├── installer/           # DBPK chunked APK receiver & PackageInstaller status
│       ├── network/             # Embedded WS (:8765), HTTP/SSE/MCP (:8766), mDNS, TLS
│       ├── protocol/            # Wire protocol models, envelopes, DBSF & DBPK framing
│       ├── service/             # BridgeCoordinator, Accessibility QA, UiLayoutAuditor,
│       │                        # AppBehaviorEventBus, MediaProjection screen capture
│       ├── telemetry/           # Logcat, Crash/ANR monitor, Perf metrics collector
│       └── ui/                  # Material 3 screens & Live Stage JSON renderer
├── droidbridge-vscode/          # Standalone VS Code Extension (TypeScript + esbuild)
│   ├── resources/               # Activity Bar icon
│   └── src/
│       ├── adb/                 # ADB auto-detect, multi-device port map, permission helper
│       ├── agent/               # 43 LM tools, LocalMcpProxy, QaScenarioRunner, DebugBundle
│       ├── client/              # BridgeClient (WS + HTTP + DBSF + DBPK + auto-reconnect)
│       ├── discovery/           # mDNS Wi-Fi discovery & VS Code SecretStorage tokens
│       └── webviews/            # Live Phone Mirror, Device Cockpit, Telemetry & Logs UI
├── docs/
│   ├── PROTOCOL.md              # Full WebSocket, Binary (DBSF/DBPK), HTTP & MCP wire spec
│   └── AGENT_QA_GUIDE.md        # Bidirectional Agent QA, layout audit & scenario guide
├── CONTRIBUTING.md              # Contributor workflow for Android & VS Code modules
├── SECURITY.md                  # Local-first security model & vulnerability reporting
└── LICENSE                      # MIT License
```

---

## Documentation

- [**VS Code Extension Guide (`droidbridge-vscode/README.md`)**](droidbridge-vscode/README.md) — Commands, settings, mirror controls, and full 43-tool reference.
- [**Wire Protocol & MCP Specification (`docs/PROTOCOL.md`)**](docs/PROTOCOL.md) — WebSocket envelopes, `DBSF` / `DBPK` binary headers, HTTP routes, 36 embedded MCP tools, and 9 MCP resources.
- [**Bidirectional Agent QA Guide (`docs/AGENT_QA_GUIDE.md`)**](docs/AGENT_QA_GUIDE.md) — `state_diff`, multi-window inspection, layout audit rules, custom app hooks, and QA scenario examples.
- [**Security Policy (`SECURITY.md`)**](SECURITY.md) — Local-only trust boundaries, pairing tokens, and responsible disclosure.
- [**Contributing (`CONTRIBUTING.md`)**](CONTRIBUTING.md) — Build commands, protocol compatibility checklist, and PR process.

---

## License

Released under the [MIT License](LICENSE).
