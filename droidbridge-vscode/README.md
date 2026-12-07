# DroidBridge VS Code Extension

Plug-and-play **USB Debugging & Wi-Fi Live Android Simulator, Debugger, and AI Agent Bridge** for Microsoft Visual Studio Code.

> This directory (`droidbridge-vscode/`) is completely independent from the Android Gradle build (`app/`) so both projects remain cleanly separated in version control and can be built or published independently.

---

## Key Capabilities

- **Zero-Config USB Plug & Play**: Automatically detects USB debugging phones via `adb`, configures `adb reverse tcp:8765 tcp:8765` and `adb reverse tcp:8766 tcp:8766`, grants `READ_LOGS` where permitted, launches the DroidBridge companion app, and connects over `127.0.0.1` without pairing codes.
- **Wireless Wi-Fi Pairing**: Discovers `_droidbridge._tcp.` devices over mDNS and pairs via 6-digit code with tokens stored in VS Code `SecretStorage`.
- **Live Interactive Phone Mirror**: Renders binary `DBSF` JPEG frames inside a VS Code editor split-pane with mouse tap/swipe/long-press/wheel scrolling, keyboard text injection, hardware navigation keys, and live FPS/RTT telemetry.
- **AI Agent Testing & Debugging Hub**:
  - Registers 18 native **VS Code Language Model Tools** (`droidbridge_inspect_ui`, `droidbridge_tap`, `droidbridge_swipe`, `droidbridge_screenshot`, `droidbridge_record_screen`, `droidbridge_query_logs`, `droidbridge_get_crashes`, `droidbridge_get_perf`, `droidbridge_install_apk`, etc.).
  - Runs an embedded **Local MCP Proxy** at `http://127.0.0.1:8776/mcp` so Copilot, Cursor, Antigravity, Cline, or Claude Code can drive the connected phone automatically.
  - Automatically downloads `.jpg` screenshots and `.mp4` screen recordings into `.droidbridge/captures/` inside your workspace.
  - Flashes a visual **Agent Action Reticle** on the Live Mirror canvas whenever an agent taps or swipes.
- **Unified Telemetry & Chunked APK Deploy**: Filterable Logcat / Crash / Backend / Agent log stream, live CPU/RAM/Jank readout, and binary `DBPK` chunked APK upload.

---

## Development & Packaging

```bash
cd droidbridge-vscode
npm install
npm run check-types
npm run build
# Optional: package .vsix for installation in VS Code
npm run package
```

Press `F5` in VS Code inside `droidbridge-vscode/` (or run `code --extensionDevelopmentPath=./droidbridge-vscode`) to launch an Extension Development Host.
