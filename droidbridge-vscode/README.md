# DroidBridge VS Code Extension

Plug-and-play **USB Debugging & Wi-Fi Live Android Simulator, Multi-Device Debugger, and AI Agent Bridge** for Microsoft Visual Studio Code.

> This directory (`droidbridge-vscode/`) is completely independent from the Android Gradle build (`app/`) so both projects remain cleanly separated in version control and can be built or published independently.

---

## Key Capabilities

- **Multi-Device Plug & Play + Auto-Reconnect**: Automatically allocates distinct `adb forward` host ports per USB serial so 2+ phones can stay plugged in simultaneously, auto-reconnects with exponential backoff after USB replugs or Wi-Fi drops, and includes a 1-click **ADB Permissions Helper** (enables AccessibilityService, grants `READ_LOGS`, and wakes the screen).
- **Live Interactive Phone Mirror**:
  - Dynamic **Portrait & Landscape** bezel scaling (responds automatically to Android display rotation + 1-click Rotate toggle via ADB).
  - **Adaptive FPS & Quality Presets** (`Eco 10fps`, `Balanced 18fps`, `Smooth 28fps`) with automatic step-down under congestion.
  - **Bidirectional Clipboard Sync** (`📋→Phone`, `Phone→📋`, and `Ctrl/Cmd+V` paste right into the mirror).
- **27 AI Agent Tools (VS Code LM Tools + Local MCP Proxy at `http://127.0.0.1:8776/mcp`)**:
  - **Semantic UI Testing**: `droidbridge_tap_text`, `droidbridge_wait_for_element`, `droidbridge_assert_visible`, `droidbridge_scroll_to_text`, `droidbridge_inspect_ui`, `droidbridge_clipboard`.
  - **One-Call Debug Bundle**: `droidbridge_debug_bundle` captures screenshot + Accessibility UI tree + recent W/E Logcat + crash/ANR traces + live perf metrics into `.droidbridge/captures/`.
  - **Automated Build & Smoke Test**: `droidbridge_build_and_smoke_test` runs Gradle, installs the APK, launches the package, verifies zero crashes + optional UI text assertion, and captures a screenshot.
  - **Multi-Device Control**: `droidbridge_list_devices` and `droidbridge_switch_device`.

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
