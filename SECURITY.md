# Security Policy

## Local-First Security Architecture

DroidBridge is designed to run **strictly on your local workstation and local LAN/USB link**. It does not phone home, collect analytics, or send screenshots, UI trees, logs, or APKs to any external cloud service.

### Key Protections Built In

1. **USB Loopback Transport (`adb forward`)**:
   - When connected over USB, traffic stays on host-to-device loopback (`127.0.0.1`).
   - Loopback requests can bypass pairing codes only when **"Trust Local USB (`adb forward`)"** is enabled in the DroidBridge Android app settings. Disable it if you want pairing enforced even over USB.
2. **Wi-Fi Pairing & Bearer Tokens**:
   - LAN/Wi-Fi connections require a rotating 6-digit pairing code (short TTL, single-use) exchanged via `POST /api/pair` or WebSocket `pair_request`.
   - Issued Bearer tokens are persisted in VS Code `SecretStorage` (`context.secrets`) on the desktop and checked on protected HTTP/MCP/WebSocket requests.
   - Pairing codes can be rotated or active tokens revoked at any time from the DroidBridge Android app.
3. **Optional Local TLS**:
   - Self-signed local TLS (`wss://` / `https://`) can be toggled in the Android app settings for encrypted LAN sessions.
4. **Local-Only VS Code MCP Proxy**:
   - The VS Code extension binds its MCP proxy strictly to `127.0.0.1` (default port `8776`) so external network hosts cannot reach your device through your workstation.
5. **Android Permission Boundaries**:
   - **Accessibility Service**: Opt-in by the user (or explicitly enabled via ADB during development) for UI inspection and input injection.
   - **MediaProjection**: Requires explicit per-session OS consent for live screen mirroring, screenshots, and MP4 recordings.
   - **`READ_LOGS`**: Never requested via private APIs; requires explicit developer grant via `adb shell pm grant <package> android.permission.READ_LOGS` for system-wide Logcat.

## Recommendations for Public & Team Use

- **Do not expose ports `8765`, `8766`, or `8776` to untrusted networks or public internet tunnels.**
- **Revoke pairing tokens** when disconnecting from shared or untrusted Wi-Fi networks.
- **Avoid running DroidBridge against production accounts containing sensitive personal data** while third-party AI agents are connected.
- **Never commit `.env`, `.droidbridge/` captures, or release keystores** to version control (already ignored in `.gitignore`).

## Reporting a Vulnerability

If you discover a security vulnerability in DroidBridge (Android app or VS Code extension):

1. **Do not open a public GitHub issue** with exploit details.
2. Use GitHub's **Private Vulnerability Reporting** ("Security" tab -> "Report a vulnerability") on this repository, or contact the repository maintainers directly.
3. Include affected component (`app/` or `droidbridge-vscode/`), reproduction steps, and potential impact.

We will acknowledge reports promptly and coordinate a fix before public disclosure.
