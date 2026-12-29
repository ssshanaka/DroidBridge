# DroidBridge Wire Protocol & MCP Specification

DroidBridge communicates between desktop clients (such as `droidbridge-vscode`, CLI scripts, or MCP agents) and the **DroidBridge Android Companion App** over two local ports:

- **WebSocket Control, Events & Binary Streams**: `:8765` (configurable)
- **HTTP REST, Embedded MCP & SSE**: `:8766` (configurable)
- **mDNS Service Discovery**: `_droidbridge._tcp` on the local LAN

---

## 1. Authentication & Transport

### USB Loopback (`adb forward`)
```bash
adb -s <SERIAL> forward tcp:8765 tcp:8765
adb -s <SERIAL> forward tcp:8766 tcp:8766
```
When **Trust Local USB (`adb forward`)** is enabled in the Android companion app settings, connections arriving from `127.0.0.1` / `::1` are automatically trusted without exchanging a pairing code.

### Wi-Fi LAN Pairing
1. Call `POST /api/pair` with `{"code":"<6_DIGIT_CODE>","client_name":"VS Code"}` (or send WS `pair_request`).
2. Receive `{"token":"<BEARER_TOKEN>"}`.
3. Pass `Authorization: Bearer <BEARER_TOKEN>` on HTTP/MCP requests, or send a WS `auth` message immediately after connecting:
   ```json
   {
     "type": "auth",
     "id": "auth-1",
     "timestamp": 1735460000000,
     "payload": { "token": "<BEARER_TOKEN>" }
   }
   ```

---

## 2. WebSocket JSON Envelope (`:8765`)

All JSON text frames follow a uniform envelope:

```json
{
  "type": "tap_node",
  "id": "req-42",
  "timestamp": 1735460000000,
  "payload": {
    "query": "Continue",
    "include_diff": true
  }
}
```

Command responses are returned as `command_ack` referencing the request `id`:

```json
{
  "type": "command_ack",
  "id": "req-42",
  "timestamp": 1735460000310,
  "payload": {
    "command": "tap_node",
    "ok": true,
    "message": "Tapped 'Continue' (n14)",
    "state_diff": {
      "changed": true,
      "screen_changed": true,
      "before_package": "com.example.shop",
      "after_package": "com.example.shop",
      "after_window": "com.example.shop.CheckoutActivity",
      "added_texts": ["Order Summary", "Pay Now"],
      "removed_texts": ["Continue"],
      "keyboard_visible": false,
      "new_events_count": 2,
      "new_crashes_count": 0
    }
  }
}
```

### IDE -> Android Commands (`type`)

| Category | Message Types |
| :--- | :--- |
| **Session & Auth** | `pair_request`, `auth`, `ping` |
| **App Lifecycle** | `install_apk`, `launch_app`, `stop_app`, `clear_data`, `open_deep_link`, `send_app_broadcast` |
| **Screen & Media** | `screenshot`, `record_screen`, `stream_screen` |
| **UI Inspection & Layout QA** | `inspect_ui_tree`, `audit_ui_layout`, `get_app_state`, `get_app_events`, `wait_for_app_event` |
| **Semantic & Form Interactions** | `tap_text`, `tap_node`, `double_tap_element`, `long_press_element`, `drag_and_drop`, `type_into_field`, `scroll_action`, `scroll_to_text` |
| **Waits & Assertions** | `wait_for_element`, `wait_for_idle`, `wait_until_gone`, `assert_element_state` |
| **Low-Level Input & Clipboard** | `inject_tap`, `inject_swipe`, `inject_long_press`, `inject_text`, `press_key`, `get_clipboard`, `set_clipboard` |
| **Live Stage & Hot Reload** | `hot_ui_patch`, `hot_reload_trigger` |
| **Telemetry** | `request_logs`, `agent_log` |

### Android -> IDE Push Events (`type`)

| Message Type | Description |
| :--- | :--- |
| `command_ack` | Correlated response for any IDE command (includes `ok`, result payload, and optional `state_diff`) |
| `app_event` | Real-time sequenced behavior event (`screen_changed`, `toast`, `dialog_opened`, `view_clicked`, `view_long_clicked`, `scrolled`, `text_changed`, `focus_changed`, `window_changed`, `crash`, `custom_app_event`) |
| `logcat_chunk` | Batched Logcat, backend, agent, or crash log entries |
| `crash_report` | Uncaught exception, native crash, or ANR report |
| `perf_metrics` | Periodic RAM, JVM heap, CPU load, dropped-frame jank %, and network I/O snapshot |
| `screenshot_data` | Base64 PNG screenshot payload |
| `screen_record` | Screen recording state update and download URL (`/api/recording/latest`) |
| `stream_status` | Live mirror stream state (FPS, dimensions, active flag) |
| `install_status` | Chunked APK upload and `PackageInstaller` session progress |
| `stage_interaction` | User tap/input events emitted from DroidBridge's Live Stage declarative UI |
| `connection_status` | Connected client/session status update |
| `pair_response` | Pairing result and Bearer token |
| `pong` | Keep-alive response to `ping` |

---

## 3. Binary WebSocket Frames

### `DBSF` — Live Screen Frame Stream (Android -> IDE)

Each binary WebSocket frame carries a 16-byte big-endian header followed by raw JPEG bytes:

| Offset | Size | Type | Field |
| :--- | :--- | :--- | :--- |
| `0` | 4 bytes | ASCII | Magic `"DBSF"` (`0x44 0x42 0x53 0x46`) |
| `4` | 4 bytes | `uint32` | Sequence number |
| `8` | 2 bytes | `uint16` | Frame width (px) |
| `10` | 2 bytes | `uint16` | Frame height (px) |
| `12` | 4 bytes | `uint32` | JPEG payload length (bytes) |
| `16` | `N` bytes | bytes | Raw JPEG image data |

### `DBPK` — Chunked APK Transfer (IDE -> Android)

Used for streaming `.apk` files over WebSocket without base64 bloat:

- Frame type `0x01` (`TYPE_METADATA`): JSON metadata (`deployment_id`, `package_name`, `total_bytes`, `sha256`, `auto_launch`)
- Frame type `0x02` (`TYPE_CHUNK`): Raw binary APK chunk payload
- Frame type `0x03` (`TYPE_FINISH`): Finalizes SHA-256 verification and triggers Android `PackageInstaller`

---

## 4. HTTP REST, Embedded MCP & SSE Routes (`:8766`)

| Method | Path | Auth | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/health` | Public | Health check & bridge uptime |
| `GET` | `/device` | Public | Device model, Android version, bridge ports |
| `POST` | `/api/pair` | Pairing Code | Exchange 6-digit pairing code for Bearer token |
| `GET` | `/api/status` | Token / USB | Full device hardware, permissions, link & service status |
| `GET` | `/api/recording/latest` | Token / USB | Download most recent MP4 screen recording |
| `POST` | `/api/apk` | Token / USB | Direct HTTP binary APK upload |
| `POST` | `/api/logs/backend` | Token / USB | Ingest backend log entries into DroidBridge telemetry |
| `POST` | `/api/logs/agent` | Token / USB | Ingest AI agent step logs into DroidBridge telemetry |
| `POST` | `/api/app-event` | Token / USB | Zero-SDK HTTP telemetry hook for target apps under test |
| `GET` | `/api/app-state` | Token / USB | Current foreground app, window stack, IME keyboard, recent toasts & custom events |
| `GET` | `/api/app-events` | Token / USB | Query sequenced `app_event` buffer (`?since_seq=0&category=&package_name=&limit=50`) |
| `GET` | `/api/stage/state` | Token / USB | Inspect current Live Stage UI tree & state |
| `POST` | `/api/stage/render` | Token / USB | Push declarative Material 3 JSON UI tree to Live Stage |
| `POST` | `/api/stage/reload` | Token / USB | Trigger Live Stage / RN / Flutter hot reload |
| `POST` | `/mcp` | Token / USB | Embedded Android MCP JSON-RPC 2.0 endpoint |
| `GET` | `/mcp/sse` | Token / USB | Embedded Android MCP SSE stream (`endpoint` + real-time `app_event` notifications) |

---

## 5. Embedded Android MCP Server (`:8766/mcp`)

The Android companion embeds a standalone MCP JSON-RPC 2.0 server exposing **36 tools** and **9 resources** directly on the phone (in addition to the VS Code extension's **43-tool** local proxy at `127.0.0.1:8776/mcp`).

### Embedded MCP Tools (36)
- **Lifecycle & Media**: `antigravity_install_app`, `antigravity_launch_app`, `antigravity_stop_app`, `antigravity_clear_data`, `antigravity_screenshot`, `antigravity_record_screen`, `antigravity_stream_screen`, `antigravity_open_deep_link`, `antigravity_send_app_broadcast`
- **Inspection & Layout QA**: `antigravity_get_device_info`, `antigravity_inspect_ui`, `antigravity_audit_ui_layout`, `antigravity_get_app_state`, `antigravity_get_app_events`, `antigravity_wait_for_app_event`, `antigravity_request_logs`
- **Interaction & Waits**: `antigravity_tap_text`, `antigravity_tap_node`, `antigravity_double_tap_element`, `antigravity_long_press_element`, `antigravity_drag_and_drop`, `antigravity_type_into_field`, `antigravity_scroll_action`, `antigravity_scroll_to_text`, `antigravity_wait_for_element`, `antigravity_wait_for_idle`, `antigravity_wait_until_gone`, `antigravity_assert_element_state`
- **Low-Level Input, Clipboard & Stage**: `antigravity_inject_tap`, `antigravity_inject_swipe`, `antigravity_press_key`, `antigravity_inject_text`, `antigravity_get_clipboard`, `antigravity_set_clipboard`, `antigravity_render_stage_ui`, `antigravity_hot_reload`

### Embedded MCP Resources (9)
- `droidbridge://logs/live` — Recent multi-channel logs
- `droidbridge://device/status` — Hardware, OS, network, and permission readiness
- `droidbridge://metrics/perf` — Live RAM, heap, CPU, jank %, and network I/O
- `droidbridge://crashes/recent` — Recent crashes and ANR traces
- `droidbridge://stage/tree` — Current Live Stage declarative JSON tree
- `droidbridge://ui/tree` — Multi-window Accessibility UI hierarchy with `node_id` and `dp` bounds
- `droidbridge://ui/audit` — Automated UI placement, overlap, clipping, and touch-target audit
- `droidbridge://app/state` — Foreground package/Activity, overlays/dialogs, IME state, toasts, custom hook events
- `droidbridge://events/recent` — Sequenced live app behavior event buffer
