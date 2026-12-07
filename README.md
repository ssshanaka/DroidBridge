# DroidBridge

**DroidBridge** is a native Android companion bridge for AI coding agents (**Google Antigravity**, **Cursor**, **OpenCode**, and custom MCP/WebSocket IDEs). It pairs your physical Android device with your IDE over Wi-Fi or USB loopback for zero-cable APK installation, multi-channel live log streaming, and bidirectional UI control.

---

## 1. Connecting an IDE Extension

DroidBridge runs in **Dual Mode**:

### Option A: USB Plug & Play (Zero-Pairing Recommended)
1. Plug your Android phone into your computer with **USB Debugging** enabled.
2. Open **DroidBridge** and tap **USB Setup** on the Home cockpit (or run):
   ```bash
   adb reverse tcp:8765 tcp:8765 && adb reverse tcp:8766 tcp:8766 && adb shell pm grant com.aistudio.droidbridge.xkmqpw android.permission.READ_LOGS
   ```
3. When **Auto-Trust USB Loopback** is enabled (default ON in **Settings**), local IDE/extension connections over `127.0.0.1` / `::1` (`ws://127.0.0.1:8765/ws` and `http://127.0.0.1:8766/mcp` + `/api/*`) are **automatically authenticated without a 6-digit pairing code or Bearer token**.

### Option B: Connect IDE -> Phone over Wi-Fi (Embedded Device Server)
1. Open **DroidBridge** on your phone. The **Bridge Foreground Service** starts automatically on:
   - **WebSocket Endpoint**: `ws://<PHONE_IP>:8765/ws` (or `wss://` if Local TLS is enabled in **Settings**)
   - **Embedded MCP Endpoint**: `http://<PHONE_IP>:8766/mcp` (plus SSE stream at `GET /mcp/sse`)
   - **mDNS Advertisements**: `_droidbridge._tcp.` and `_mcp._tcp.`
2. Note the **6-digit Pairing Code** shown on the Home cockpit (5-minute TTL).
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

### Option C: Phone -> IDE (Outbound Client)
- **Wi-Fi Discovery / Manual URL**: Tap **Connect IDE** on the Home cockpit to scan local mDNS/UDP IDE beacons (`_antigravity._tcp.`, `_cursor._tcp.`, `_opencode._tcp.`, `_mcp._tcp.`) or enter any `ws://` / `wss://` endpoint manually.
- **USB Tether Outbound**: Run `adb reverse tcp:8765 tcp:8765` and select the **USB** tab in **Connect IDE** to connect outbound to `ws://127.0.0.1:8765/ws`.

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
| `stream_screen` | `action` (`start` \| `stop`), `fps`, `quality`, `max_width` | Start/stop continuous `DBSF` binary JPEG screen stream |
| `inject_tap` | `x`, `y`, `normalized` (`true` for `0..1`) | Dispatch touch gesture via `AccessibilityService` |
| `inject_swipe` | `x1`, `y1`, `x2`, `y2`, `duration_ms`, `normalized` | Dispatch swipe gesture via `AccessibilityService` |
| `inject_long_press` | `x`, `y`, `duration_ms`, `normalized` | Dispatch long-press gesture |
| `inject_text` | `text` | Inject text into focused input via `AccessibilityService` |
| `press_key` | `key` (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`, `ENTER`) | Trigger system navigation / IME key |
| `hot_ui_patch` | `title`, `tree`, `state`, `theme`, `framework`, `focus_stage` | Render declarative JSON UI instantly on **Live Stage** |
| `hot_reload_trigger` | `framework`, `dev_server_url` | Trigger Metro (`:8081/reload`), Flutter, or Stage reload |
| `request_logs` | `channel`, `level`, `tag`, `limit` | Query recent buffered telemetry |
| `agent_log` | `level`, `tag`, `message`, `metadata` | Push custom IDE diagnostics into stream |

### App -> IDE Messages
| `type` | Purpose |
|---|---|
| `pair_response` | Pairing confirmation and issued `token` |
| `install_status` | `installing`, `installed`, `rejected_by_user`, or `failed` |
| `stream_status` | Live mirror stream start/stop, width, height, FPS |
| `stage_interaction` | Widget clicks, text edits, switches, chips, sliders from **Live Stage** |
| `logcat_chunk` | Real-time batched log entries across channels |
| `crash_report` | Uncaught exceptions, native crashes, and ANR exit traces |
| `screenshot_data` | Base64 JPEG screenshot payload |
| `screen_record` | Recording start/completion metadata (`file_path`, `size_bytes`) |
| `perf_metrics` | RAM, JVM heap, CPU%, frame jank%, and network RX/TX KB/s |
| `connection_status` | Connection handshake and RTT latency updates |

### Binary Protocols (`DBPK` APK Upload & `DBSF` Live Screen Stream)
- **Live Screen Frame (`DBSF`, Device -> IDE WebSocket Binary Frame)**:
  - Bytes `0..3`: Magic `DBSF` (`0x44 0x42 0x53 0x46`)
  - Bytes `4..5`: Frame width (`uint16` big-endian)
  - Bytes `6..7`: Frame height (`uint16` big-endian)
  - Bytes `8..15`: Capture timestamp in ms (`int64` big-endian)
  - Bytes `16..N`: Raw JPEG image payload ready to draw directly onto an IDE WebView `<canvas>`
- **Chunked APK Upload (`DBPK`, IDE -> Device WebSocket Binary Frame)**:
  - Bytes `0..3`: Magic `DBPK` (`0x44 0x42 0x50 0x4B`)
  - Byte `4`: `0x01` (`METADATA` JSON), `0x02` (`CHUNK`), `0x03` (`FINISH`)
  - Bytes `5..6`: `transferId` UTF-8 length (`uint16`), followed by `transferId`
  - For `0x02` (`CHUNK`): `splitIndex` (`uint16`), `chunkIndex` (`uint32`), `totalChunks` (`uint32`), then raw APK bytes.
- **HTTP Endpoints**:
  - `POST /api/apk` — HTTP/multipart APK upload (`Authorization: Bearer <token>`)
  - `POST /api/stage/render` — Push declarative Material 3 JSON UI (`hot_ui_patch`) to **Live Stage**
  - `POST /api/stage/reload` — Trigger RN Metro (`:8081/reload`) or Flutter reload signal
  - `GET /api/stage/state` — Inspect current **Live Stage** tree, state map, and revision
  - `POST /api/logs/backend` — Apps under test can forward backend/API logs directly

---

## 3. Embedded MCP Tool & Resource Definitions

### MCP Tools (`POST /mcp` -> `tools/call`)
- `antigravity_stream_screen`: Start/stop continuous `DBSF` binary JPEG screen stream over WebSocket.
- `antigravity_render_stage_ui`: Push declarative Material 3 JSON UI (`tree`, `state`, `theme`, `focus_stage`) to **Live Stage** in <50ms.
- `antigravity_hot_reload`: Trigger React Native Metro / Flutter / Stage reload.
- `antigravity_install_app`: Install single or split Base64 APK bundle (prompts user confirmation).
- `antigravity_launch_app` / `antigravity_stop_app` / `antigravity_clear_data`
- `antigravity_screenshot` / `antigravity_record_screen`
- `antigravity_inject_tap` / `antigravity_inject_swipe` / `antigravity_inject_text` / `antigravity_press_key` (supports `normalized: true`)
- `antigravity_request_logs`: Fetch filtered Logcat, Backend, Crash, Perf, or Agent logs.
- `antigravity_get_device_info`: Return hardware, OS, battery, link, and permission readiness.

### MCP Resources (`resources/read`)
- `droidbridge://logs/live`
- `droidbridge://device/status`
- `droidbridge://metrics/perf`
- `droidbridge://crashes/recent`
- `droidbridge://stage/tree`

---

## 4. Building an IDE Runtime Extension (Instant Simulator Recipe)

1. **Connect Wired or Wireless**: Pair via `POST /api/pair` or WebSocket `pair_request` (for USB wired mode, run `adb reverse tcp:8765 tcp:8765 && adb reverse tcp:8766 tcp:8766`).
2. **Render Live Phone Screen**: Send `{"type":"stream_screen","payload":{"action":"start","fps":15,"quality":65,"max_width":540}}` over WebSocket. Decode incoming binary frames starting with `DBSF` and paint bytes `16..N` (JPEG) onto your IDE `<canvas>`.
3. **Send Mouse & Keyboard Input**: Translate pointer clicks/drags on the IDE canvas to normalized `0.0..1.0` coordinates and emit `inject_tap`, `inject_swipe`, `inject_text`, and `press_key`.
4. **Zero-Rebuild UI Previews (`Live Stage`)**: On file save in your IDE, send a declarative JSON tree (`column`, `row`, `flow_row`, `card`, `box`, `text`, `icon`, `image_base64`, `progress`, `divider`, `spacer`, `button`, `outlined_button`, `text_field`, `switch`, `chip`, `slider`) with `{{stateKey}}` interpolation to `POST /api/stage/render` (with `"focus_stage": true`).
5. **View Unified Logs**: Subscribe to WebSocket `logcat_chunk`, `crash_report`, `perf_metrics`, and `stage_interaction` events (or `GET /mcp/sse`) directly inside your IDE output panel.

