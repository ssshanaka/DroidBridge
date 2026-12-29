# Contributing to DroidBridge

Thank you for your interest in contributing to **DroidBridge**! This repository is intentionally organized as two cleanly decoupled projects that share a single open protocol:

- **`app/`** — The Android Companion App (Kotlin, Jetpack Compose, Material 3, Gradle Kotlin DSL)
- **`droidbridge-vscode/`** — The Standalone Microsoft VS Code Extension (TypeScript, esbuild, VS Code LM Tools + Local MCP Proxy)

Keeping both modules independent means Android contributors never need Node.js to build the APK, and VS Code extension contributors never need Gradle to build or package the extension.

---

## Development Setup

### 1. Android Companion App (`app/`)

**Prerequisites:**
- JDK 17+
- Android SDK (compileSdk 35+, minSdk 26)
- `adb` (Android Platform Tools)

**Build & Test:**
```bash
# Build debug APK
./gradlew :app:assembleDebug

# Run local JVM / Robolectric unit tests
./gradlew :app:testDebugUnitTest
```

### 2. VS Code Extension (`droidbridge-vscode/`)

**Prerequisites:**
- Node.js 20+
- Visual Studio Code 1.93+
- `adb` in `PATH` (or configured via `droidbridge.adbPath`)

**Build & Develop:**
```bash
cd droidbridge-vscode
npm install
npm run check-types
npm run build
```

To run the extension in an Extension Development Host:
1. Open the `droidbridge-vscode/` folder in VS Code.
2. Press **F5** to launch a debug VS Code window with DroidBridge loaded.
3. Use `npm run watch` for incremental esbuild rebuilds.

To package a `.vsix` archive locally:
```bash
cd droidbridge-vscode
npm run package
```

---

## Protocol Compatibility Checklist

When adding or modifying commands, events, or MCP tools:

1. **Android Protocol (`app/src/main/java/com/example/protocol/ProtocolModels.kt`)**: Keep message type constants and JSON envelopes backward-compatible.
2. **Android Dispatcher & MCP (`BridgeCoordinator.kt`, `McpServerHandler.kt`, `EmbeddedBridgeServer.kt`)**: Keep WebSocket commands, HTTP endpoints, and embedded MCP tools aligned.
3. **VS Code Client & Tools (`droidbridge-vscode/src/client/BridgeClient.ts`, `DeviceActionService.ts`, `AgentToolManager.ts`, `LocalMcpProxy.ts`, `package.json`)**: Mirror new capabilities in `languageModelTools` and the Local MCP Proxy.
4. **Documentation**: Update `docs/PROTOCOL.md`, `docs/AGENT_QA_GUIDE.md`, and the relevant `README.md` whenever protocol schemas or tools change.

---

## Code Style & Guidelines

- **Android**: Kotlin idiomatic style, Coroutines + `StateFlow`/`SharedFlow`, Jetpack Compose with Material 3 (`MaterialTheme.colorScheme`), `48.dp` minimum touch targets, and explicit `contentDescription` on interactive icons.
- **VS Code Extension**: Strict TypeScript (`tsc --noEmit` must pass cleanly), zero runtime bloat (keep dependencies minimal and bundled via `esbuild`).
- **Security & Privacy**: Never hardcode tokens, API keys, or external telemetry endpoints. All traffic must remain local-first.
- **Clean Commits**: Keep Android and VS Code changes cleanly scoped, and avoid committing generated artifacts (`.droidbridge/`, `dist/`, `build/`, `*.apk`, `*.vsix`).

---

## Submitting a Pull Request

1. Fork the repository and create a feature branch (`git checkout -b feat/my-improvement`).
2. Run verification checks for whichever component(s) you modified:
   - Android: `./gradlew :app:assembleDebug`
   - VS Code: `npm --prefix droidbridge-vscode run check-types && npm --prefix droidbridge-vscode run build`
3. Open a Pull Request describing the motivation, changes, and how you tested them on a device or emulator.
