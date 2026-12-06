# DroidBridge

**DroidBridge** is a native Android companion bridge for AI coding agents (**Google Antigravity**, **Cursor**, **OpenCode**, and custom MCP/WebSocket IDEs). It pairs your physical Android device with your IDE over Wi-Fi or USB loopback for zero-cable APK installation, multi-channel live log streaming, and bidirectional UI control.

---

## 1. Connecting an IDE Extension

DroidBridge runs in **Dual Mode**:

### Option A: Connect IDE -> Phone (Embedded Device Server)
1. Open **DroidBridge** on your phone. The **Bridge Foreground Service** starts automatically on:
   - **WebSocket Endpoint**: `ws://<PHONE_IP>:8765/ws` (or `wss://` if Local TLS is enabled in **Settings**)
   - **Embedded MCP Endpoint**: `http://<PHONE_IP>:8766/mcp` (plus SSE stream at `GET /mcp/sse`)
   - **mDNS Advertisements**: `_droidbridge._tcp.` and `_mcp._tcp.`
2. Note the **6-digit Pairing Code** shown on the Dashboard (5-minute TTL).
3. Exchange the pairing code for a persistent Bearer token:
   - **Via HTTP**: `POST http://<PHONE_IP>:8766/api/pair` with `{"code":"123456","ide_name":"Antigravity Agent","ide_type":"ANTIGRAVITY"}` -> returns `{"ok":true,"token":"db_..."}`
   - **Via WebSocket**: send a `pair_request` message with the 6-digit code.
4. Register DroidBridge in your IDE's MCP config:
```json
{
  "mcpServers": {
    "droidbridge": {
      "url": "http://<PHONE_IP>:8766/mcp",
      "headers": {
        "Authorization": "Bearer db_your_persistent_token"
      }
    }
  }
}
```

### Option B: Phone -> IDE (Outbound Client & USB Tether Fallback)
- **Wi-Fi Discovery / Manual URL**: Tap **Connect IDE** on the Dashboard to scan local mDNS/UDP IDE beacons (`_antigravity._tcp.`, `_cursor._tcp.`, `_opencode._tcp.`, `_mcp._tcp.`) or enter any `ws://` / `wss://` endpoint manually.
- **USB Tether Fallback**: If Wi-Fi is unavailable, connect via USB and run:
  ```bash
  adb reverse tcp:8765 tcp:8765
  ```
  Then select the **USB Relay** tab in **Connect IDE** to connect to `ws://127.0.0.1:8765/ws`.

---

## 2. Bidirectional Message Protocol (JSON over WebSocket)

All JSON frames follow:
```json
{
  "type": "<message_type>",
  "request_id": "optional-uuid",
  "timestamp": 1765000000000,
  "payload": {}
}
```

### IDE -> App Messages
| `type` | Payload Fields | Purpose |
|---|---|---|
| `pair_request` | `code`, `ide_name`, `ide_type` | Exchange 6-digit code for persistent token |
| `auth` | `token` | Authenticate using a previously issued token |
| `install_apk` | `apk_data` (Base64), `splits` (optional array), `package_name`, `auto_launch` | Queue single or split APK for user confirmation |
| `launch_app` | `package_name` | Launch an installed package |
| `stop_app` | `package_name` | Kill background processes & open App Info force-stop |
| `clear_data` | `package_name` | Clear self cache or open App Info storage controls |
| `screenshot` | `format` (`jpeg` \| `png`) | Capture current display frame |
| `record_screen` | `action` (`start` \| `stop`), `duration_sec` | Record screen via `MediaProjection` |
| `inject_tap` | `x`, `y` | Dispatch touch gesture via `AccessibilityService` |
| `inject_text` | `text` | Inject text into focused input via `AccessibilityService` |
| `request_logs` | `channel`, `level`, `tag`, `limit` | Query recent buffered telemetry |
| `agent_log` | `level`, `tag`, `message`, `metadata` | Push custom IDE diagnostics into stream |

### App -> IDE Messages
| `type` | Purpose |
|---|---|
| `pair_response` | Pairing confirmation and issued `token` |
| `install_status` | `installing`, `installed`, `rejected_by_user`, or `failed` |
| `logcat_chunk` | Real-time batched log entries across channels |
| `crash_report` | Uncaught exceptions, native crashes, and ANR exit traces |
| `screenshot_data` | Base64 JPEG screenshot payload |
| `screen_record` | Recording start/completion metadata (`file_path`, `size_bytes`) |
| `perf_metrics` | RAM, JVM heap, CPU%, frame jank%, and network RX/TX KB/s |
| `connection_status` | Connection handshake and RTT latency updates |

### Binary Chunked APK Transfer (`DBPK` Frame & HTTP Upload)
- **WebSocket Binary Frame**:
  - Bytes `0..3`: Magic `DBPK` (`0x44 0x42 0x50 0x4B`)
  - Byte `4`: `0x01` (`METADATA` JSON), `0x02` (`CHUNK`), `0x03` (`FINISH`)
  - Bytes `5..6`: `transferId` UTF-8 length (`uint16`), followed by `transferId`
  - For `0x02` (`CHUNK`): `splitIndex` (`uint16`), `chunkIndex` (`uint32`), `totalChunks` (`uint32`), then raw APK bytes.
- **HTTP Upload Fallback**: `POST /api/apk` with `Authorization: Bearer <token>` and optional `X-Transfer-Id`, `X-Split-Index`, `X-Total-Splits`, `X-Package-Name`, `X-Auto-Launch` headers.
- **Local App Debug Log Ingestion**: Apps under test can `POST http://127.0.0.1:8766/api/logs/backend` with `{"level":"I","tag":"API","message":"..."}`.

---

## 3. Embedded MCP Tool & Resource Definitions

### MCP Tools (`POST /mcp` -> `tools/call`)
- `antigravity_install_app`: Install single or split Base64 APK bundle (prompts user confirmation).
- `antigravity_launch_app`: Launch an installed package by `package_name`.
- `antigravity_stop_app`: Stop/open force-stop settings for `package_name`.
- `antigravity_clear_data`: Clear cache or open storage settings for `package_name`.
- `antigravity_screenshot`: Capture live JPEG screenshot (returns MCP `image` + `text` content).
- `antigravity_record_screen`: Start/stop `MediaProjection` MP4 recording.
- `antigravity_inject_tap`: Tap `(x, y)` via `AccessibilityService`.
- `antigravity_inject_text`: Set text on focused input via `AccessibilityService`.
- `antigravity_request_logs`: Fetch filtered Logcat, Backend, Crash, Perf, or Agent logs.
- `antigravity_get_device_info`: Return hardware, OS, battery, link, and permission readiness.

### MCP Resources (`resources/read`)
- `droidbridge://logs/live`
- `droidbridge://device/status`
- `droidbridge://metrics/perf`
- `droidbridge://crashes/recent`

---

## 4. Guided Setup & Demo Walkthrough

1. **Guided Device Readiness**: On the **Dashboard**, review the 5 readiness checks (Notifications, Install Unknown Apps, Accessibility Service, Screen Capture MediaProjection, and optional `adb shell pm grant com.aistudio.droidbridge.xkmqpw android.permission.READ_LOGS` for cross-app Logcat).
2. **Deploy & Confirm**: Push an APK from your IDE (or tap **Install APK** to pick one locally). DroidBridge displays the native **Install Confirmation Sheet** with app icon, version, size, split count, and permissions before invoking Android's `PackageInstaller`.
3. **Observe & Inspect**: Switch to **Logs** to filter `Logcat`, `Backend`, `Crash/ANR`, `Perf`, and `Agent` channels, replay offline-buffered logs, or export `.jsonl`. Use **Settings -> Inspector** to execute any MCP tool directly on-device.
