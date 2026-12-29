# DroidBridge for Visual Studio Code

**Plug-and-play live Android phone mirroring, touch/keyboard control, APK deployment, Logcat/crash telemetry, UI layout auditing, and bidirectional AI agent QA directly inside Visual Studio Code.**

This extension lives in `droidbridge-vscode/` and is cleanly decoupled from the Android Gradle project (`app/`). It connects to the **DroidBridge Android Companion App** over USB (`adb forward`, zero pairing required) or local Wi-Fi (mDNS + 6-digit pairing token).

---

## Features

- **Plug-and-Play USB & Multi-Device Management**: Detects USB-debugging phones via `adb`, manages per-serial isolated forwarded ports so multiple phones can stay connected simultaneously, auto-launches the companion app, and auto-reconnects on cable replug with exponential backoff.
- **Wi-Fi mDNS Discovery & Secure Pairing**: Scans `_droidbridge._tcp` on your local LAN, pairs with a 6-digit code, and persists Bearer tokens in VS Code `SecretStorage`.
- **Interactive Live Phone Mirror (`DBSF` Stream)**:
  - Smooth canvas rendering with click, drag/swipe, long-press, and live desktop keyboard input.
  - Portrait / Landscape / Auto orientation toggle and adaptive FPS/Quality presets (`Crisp`, `Balanced`, `Smooth`).
  - Bidirectional desktop <-> phone clipboard sync.
  - One-click PNG screenshot and MP4 screen recording download into `.droidbridge/captures/`.
- **Device Cockpit & Telemetry Panel**:
  - Live hardware/permission badges, 1-click ADB permission helper (`AccessibilityService` + `READ_LOGS`), APK deployment (`DBPK`), and Live Stage auto-push on `*.stage.json` save.
  - Filterable Logcat, Crash/ANR, Backend, Agent, and Performance telemetry panel.
- **43 Built-in AI Agent Tools (VS Code LM API + Local MCP Proxy)**:
  - Automatically registered with VS Code's `vscode.lm` tool registry.
  - Exposed to external MCP clients (Cursor, Claude, Antigravity, OpenCode, scripts) at `http://127.0.0.1:8776/mcp` (JSON-RPC), `GET /mcp/sse` (MCP SSE), and `GET /api/events` (real-time `app_event` SSE feed).
- **Multi-Step QA Scenario Runner**:
  - Execute declarative QA test suites with automatic `state_diff`, UI layout audits, crash checks, and failure debug bundles written to `.droidbridge/qa-reports/`.

---

## Quick Start

### Prerequisites
- Visual Studio Code **1.93+**
- Node.js **20+** (for building from source)
- `adb` (Android Platform Tools) on `PATH`, or configure `droidbridge.adbPath`
- **DroidBridge Android Companion App** installed on your Android device (built from `../app/`)

### Build & Run from Source

```bash
cd droidbridge-vscode
npm install
npm run check-types
npm run build
```

- Press **F5** inside VS Code (with `droidbridge-vscode/` open) to launch an Extension Development Host.
- Package a `.vsix` file for local installation:
  ```bash
  npm run package
  code --install-extension droidbridge-vscode-1.0.0.vsix
  ```

---

## Commands (18)

| Command | Description |
| :--- | :--- |
| `DroidBridge: Connect USB Device (Plug & Play)` | Configure `adb forward`, auto-launch companion, and connect over USB |
| `DroidBridge: Scan or Pair Wi-Fi Device` | Discover `_droidbridge._tcp` devices or enter IP + 6-digit pairing code |
| `DroidBridge: Switch Active Android Device` | Switch between multiple USB or Wi-Fi connected phones |
| `DroidBridge: Disconnect Active Device` | Disconnect the active bridge session |
| `DroidBridge: Open Live Phone Mirror` | Open the interactive live phone screen webview |
| `DroidBridge: Open Telemetry & Logcat Panel` | Open bottom panel with live Logcat, Crashes, Perf & Agent logs |
| `DroidBridge: One-Click ADB Permissions` | Enable Accessibility Service & grant `READ_LOGS` over ADB |
| `DroidBridge: Deploy APK to Device` | Stream a local `.apk` via `DBPK` chunked transfer |
| `DroidBridge: Install DroidBridge Companion APK via ADB` | Install the built companion APK directly via `adb install` |
| `DroidBridge: Capture Device Screenshot` | Capture PNG screenshot into `.droidbridge/captures/` |
| `DroidBridge: Start/Stop Screen Recording (MP4)` | Toggle screen recording and auto-download MP4 to `.droidbridge/captures/` |
| `DroidBridge: Rotate Device Orientation` | Toggle Portrait, Landscape, or Auto rotation |
| `DroidBridge: Send Desktop Clipboard to Phone` | Push desktop clipboard text to the phone |
| `DroidBridge: Copy Phone Clipboard to Desktop` | Pull phone clipboard text to desktop clipboard |
| `DroidBridge: Trigger Hot Reload` | Trigger React Native, Flutter, or Live Stage hot reload |
| `DroidBridge: Capture One-Call Failure & Debug Bundle` | Save screenshot + UI tree + W/E Logcat + crash traces + perf in one shot |
| `DroidBridge: Audit Live UI Placements & Layout Health` | Run automated overlap, clipping, touch-target, and accessibility audit |
| `DroidBridge: Copy AI Agent MCP Configuration` | Copy ready-to-paste MCP server JSON for `http://127.0.0.1:8776/mcp` |

---

## Configuration Settings

| Setting | Default | Description |
| :--- | :--- | :--- |
| `droidbridge.autoConnectUsb` | `true` | Auto-forward and connect when a USB debugging Android phone is plugged in |
| `droidbridge.autoReconnect` | `true` | Exponential-backoff reconnect on USB replug or brief Wi-Fi drop |
| `droidbridge.autoLaunchCompanion` | `true` | Auto-launch DroidBridge companion app via `adb` on USB connect |
| `droidbridge.adbPath` | `""` | Custom path to `adb` executable (auto-detected if blank) |
| `droidbridge.wsPort` | `8765` | Companion WebSocket port on device |
| `droidbridge.httpPort` | `8766` | Companion HTTP/MCP port on device |
| `droidbridge.mcpProxyPort` | `8776` | Local loopback port (`127.0.0.1`) for the VS Code MCP & SSE proxy |
| `droidbridge.streamFps` | `18` | Target live mirror FPS (`2..30`) |
| `droidbridge.streamQuality` | `70` | JPEG frame quality (`25..95`) |
| `droidbridge.streamMaxWidth` | `540` | Max live mirror frame width in pixels (`240..1080`) |
| `droidbridge.autoPushStageOnSave` | `true` | Automatically push `*.stage.json` files to Live Stage on save |

---

## AI Agent Tools Reference (43 Tools)

Every tool below is registered both in **VS Code Language Model Tools** and on the **Local MCP Proxy (`http://127.0.0.1:8776/mcp`)**:

### Device, Build & Lifecycle (8)
- `droidbridge_list_devices` — List USB & Wi-Fi devices and active target
- `droidbridge_switch_device` — Switch active phone by USB serial or Wi-Fi IP
- `droidbridge_device_status` — Hardware info, OS version, battery, network, and permission readiness
- `droidbridge_install_apk` — Stream workspace `.apk` via `DBPK` transfer
- `droidbridge_launch_app` / `droidbridge_stop_app` — Launch or stop target package
- `droidbridge_build_and_smoke_test` — Run Gradle task, install APK, launch, check crashes, assert text, and capture screenshot
- `droidbridge_hot_reload` / `droidbridge_render_stage_ui` — Trigger hot reload or push declarative Live Stage JSON UI

### Inspection, Layout Audit & Live App Behavior (6)
- `droidbridge_inspect_ui` — Multi-window Accessibility UI tree with `node_id`, `dp` bounds, normalized coordinates, and IME state
- `droidbridge_audit_ui_layout` — Automated overlap, off-screen clipping, `<48dp` touch target, and missing label audit (0–100 score)
- `droidbridge_get_app_state` — Foreground package/Activity, window stack, keyboard visibility/height, recent toasts, custom hook events, crash count
- `droidbridge_get_app_events` — Cursor-based (`since_seq`) real-time app behavior event feed
- `droidbridge_wait_for_app_event` — Wait for a screen transition, toast, dialog, or custom app broadcast event
- `droidbridge_clipboard` — Get or set phone clipboard text

### Semantic & Coordinate Interactions with Auto `state_diff` (13)
- `droidbridge_tap_node` — Tap by `node_id`, `query`, `view_id`, `hint`, `class_name`, or `nth` with auto `state_diff`
- `droidbridge_tap_text` — Find and tap visible text/description/view_id
- `droidbridge_double_tap_element` — Double-tap by `node_id` or selector
- `droidbridge_long_press_element` — Long-press by `node_id` or selector
- `droidbridge_drag_and_drop` — Drag between elements or normalized coordinates
- `droidbridge_type_into_field` — Focus field, optionally clear, type text, optionally submit via IME Enter, verify value
- `droidbridge_scroll_action` — Scroll a specific container `node_id` or screen with `reached_end` detection
- `droidbridge_scroll_to_text` — Scroll until matching text appears
- `droidbridge_tap` / `droidbridge_swipe` / `droidbridge_long_press` — Direct normalized coordinate gestures
- `droidbridge_type_text` / `droidbridge_press_key` — Type into focused field or trigger `BACK`/`HOME`/`RECENTS`/`ENTER`

### Waits, Assertions, Deep Links & Custom Hooks (7)
- `droidbridge_wait_for_element` — Wait for matching UI element to appear
- `droidbridge_wait_for_idle` — Wait for UI mutations/animations to settle
- `droidbridge_wait_until_gone` — Wait for spinner/dialog/element to disappear
- `droidbridge_assert_visible` — Pass/fail visibility assertion
- `droidbridge_assert_element_state` — Assert `visible`, `text`, `enabled`, `checked`, `selected`, `focused`, or `error_text`
- `droidbridge_open_deep_link` — Open `ACTION_VIEW` deep link URI with `state_diff`
- `droidbridge_send_app_broadcast` — Send custom Android Intent broadcast with JSON extras to app under test

### Media, Telemetry, Bundles & QA Scenarios (8)
- `droidbridge_screenshot` — Save PNG to `.droidbridge/captures/` and return image
- `droidbridge_record_screen` — Start/stop MP4 recording and auto-download to `.droidbridge/captures/`
- `droidbridge_query_logs` — Query `logcat`, `backend`, `crash`, `perf`, or `agent` channels
- `droidbridge_get_crashes` — Retrieve uncaught exceptions, native crashes, and ANR traces
- `droidbridge_get_perf` — Retrieve RAM, JVM heap, CPU load, jank %, and network metrics
- `droidbridge_agent_log` — Write annotated marker into DroidBridge telemetry stream
- `droidbridge_debug_bundle` — One-call failure bundle (screenshot + UI tree + W/E Logcat + crashes + perf)
- `droidbridge_run_qa_scenario` — Execute multi-step declarative QA scenario with JSON report saved to `.droidbridge/qa-reports/`

---

## Local MCP Proxy & SSE Endpoints

While VS Code is running with DroidBridge activated:
- **`POST http://127.0.0.1:8776/mcp`** — MCP JSON-RPC 2.0 endpoint (`initialize`, `tools/list`, `tools/call`, `resources/list`, `resources/read`)
- **`GET http://127.0.0.1:8776/mcp/sse`** — MCP Server-Sent Events stream (`endpoint` event + live `notifications/droidbridge/app_event` push)
- **`GET http://127.0.0.1:8776/api/events`** — Lightweight real-time `app_event` SSE stream (supports optional `?category=...&package_name=...` filters)

See [`../docs/AGENT_QA_GUIDE.md`](../docs/AGENT_QA_GUIDE.md) and [`../docs/PROTOCOL.md`](../docs/PROTOCOL.md) for complete protocol schemas and copy-pasteable QA scenario examples.
