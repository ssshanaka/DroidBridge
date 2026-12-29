# Bidirectional AI Agent QA & Testing Guide

DroidBridge turns a connected Android phone into a closed-loop testing and validation environment for AI agents (VS Code Copilot, Cursor, Claude, Antigravity, OpenCode, or custom MCP clients). Agents don't just tap blindly — they inspect exact UI placements, audit layout defects, interact with forms and scrollable containers, verify automatic after-action `state_diff` feedback, receive real-time app behavior events, and run reproducible multi-step QA suites.

---

## 1. Recommended Agent QA Loop

For reliable end-to-end validation of any Android app:

1. **Check Device & Readiness**: Call `droidbridge_device_status` (ensure Accessibility is enabled; use the VS Code command **One-Click ADB Permissions** if needed).
2. **Launch or Deep-Link**: Call `droidbridge_build_and_smoke_test`, `droidbridge_launch_app`, or `droidbridge_open_deep_link`.
3. **Inspect Live Placements**: Call `droidbridge_inspect_ui` to retrieve every visible node across application windows, dialogs, and IME keyboards — each tagged with a stable snapshot `node_id` (`n0`, `n1`, ...), `bounds_dp`, `size_dp`, `center_normalized`, and `clipped_offscreen`.
4. **Audit Layout Quality**: Call `droidbridge_audit_ui_layout` on each key screen to catch overlapping interactive controls, off-screen clipping, small (`< 48dp`) touch targets, and unlabeled interactive elements.
5. **Interact & Inspect Auto `state_diff`**: Use `droidbridge_tap_node`, `droidbridge_type_into_field`, `droidbridge_scroll_action`, `droidbridge_long_press_element`, or `droidbridge_drag_and_drop`. Every call automatically settles briefly and returns a `state_diff` summarizing:
   - `screen_changed`, `before_package` -> `after_package`, `after_window`
   - `added_texts` / `removed_texts`
   - `state_changes` (checked, enabled, focused, selected, error text)
   - `keyboard_visible`, `window_count_delta`
   - `new_events` (toasts, dialogs, clicks, custom app events) and `new_crashes_count`
6. **Wait Deterministically**: Use `droidbridge_wait_for_idle`, `droidbridge_wait_for_element`, `droidbridge_wait_until_gone`, or `droidbridge_wait_for_app_event` instead of blind sleeps.
7. **Capture Evidence on Failure**: Call `droidbridge_debug_bundle` to save a timestamped screenshot, full UI tree, W/E Logcat, crash/ANR traces, and perf snapshot into `.droidbridge/captures/`.

---

## 2. UI Placement & Layout Auditor (`droidbridge_audit_ui_layout`)

The layout auditor analyzes all visible Accessibility nodes in the active window (or across all windows when `include_all_windows: true`) and reports:

| Finding Code | Severity | What It Detects |
| :--- | :--- | :--- |
| `interactive_overlap` | Error / Warning | Two interactive controls overlap significantly (sibling/non-ancestor bounds intersection) |
| `offscreen_clipping` | Warning | Visible text or interactive node extends outside the physical display viewport |
| `small_touch_target` | Warning | Clickable/editable control measures `< 48dp` in width or height |
| `missing_a11y_label` | Info / Warning | Interactive control has no text, `content_description`, `hint_text`, or labeled descendant |

The response includes a `health_score` (`0..100`), summary counts by category, screen metrics (`width_dp`, `height_dp`, `density`), and exact offending `node_id`s with `bounds_dp` so an agent can pinpoint and fix layout bugs in source code immediately.

---

## 3. Live App Behavior Feed (`app_event`)

DroidBridge continuously observes Accessibility events, crashes, and custom app hooks via `AppBehaviorEventBus` (a thread-safe, monotonically sequenced ring buffer):

- **Automatic Categories (Zero Code Required)**:
  - `screen_changed` — Foreground package or Activity/window class transition
  - `toast` — Android Toast or Snackbar notification text
  - `dialog_opened` — Modal dialog or popup window appearance
  - `view_clicked` / `view_long_clicked` — User or agent control activation
  - `scrolled` — Scroll event (intelligently debounced)
  - `text_changed` — Form field edit (intelligently debounced)
  - `focus_changed` / `window_changed` — Focus and multi-window transitions
  - `crash` — Uncaught exception or ANR detected
- **Opt-In Category**:
  - `custom_app_event` — Structured internal state emitted by your app under test

### Consuming Events
- **Cursor Polling**: Call `droidbridge_get_app_events(since_seq = lastSeq)` to fetch only new events since your last check.
- **Event Waiting**: Call `droidbridge_wait_for_app_event(category = "toast", query = "Saved", timeout_ms = 5000)`.
- **Real-Time SSE Stream**: Subscribe to `GET http://127.0.0.1:8776/api/events` (or `GET http://127.0.0.1:8776/mcp/sse`) for push delivery.

---

## 4. Optional Zero-SDK Custom App Telemetry Hook

DroidBridge works out of the box on **any installed APK**. For your own debug builds, you can optionally emit rich internal state directly into DroidBridge's event stream without adding any library dependency.

### Option A: Android Broadcast Intent (Kotlin)
```kotlin
fun emitDroidBridgeEvent(
    context: Context,
    eventName: String,
    screen: String,
    summary: String,
    stateJson: String? = null
) {
    val intent = Intent("com.droidbridge.ACTION_APP_EVENT").apply {
        putExtra("event_name", eventName)
        putExtra("package_name", context.packageName)
        putExtra("screen", screen)
        putExtra("summary", summary)
        if (stateJson != null) putExtra("state_json", stateJson)
    }
    context.sendBroadcast(intent)
}
```

Supported extras on `com.droidbridge.ACTION_APP_EVENT`:
- `event_name` (or `name`) — Short machine-readable event key (e.g. `"payment_succeeded"`)
- `package_name` (or `package`) — App package name
- `screen` — Logical route or screen name
- `summary` (or `message`) — Human-readable one-line summary
- `state_json` (or `data_json`) — Optional JSON object string with structured state
- `correlation_id` — Optional trace/test ID
- `severity` — Optional `"info" | "warn" | "error"`

### Option B: Local HTTP POST (Debug Builds with Loopback)
```bash
curl -X POST http://127.0.0.1:8766/api/app-event \
  -H "Content-Type: application/json" \
  -d '{
    "event_name": "cart_updated",
    "package_name": "com.example.shop",
    "screen": "CartScreen",
    "summary": "Added 2 items to cart",
    "state": { "items": 2, "subtotalCents": 3400 }
  }'
```

### Agent -> App Custom Test Broadcasts
Agents can also trigger debug-only hooks inside your app (such as seeding test state, toggling feature flags, or resetting caches) using `droidbridge_send_app_broadcast`:

```json
{
  "action": "com.example.shop.ACTION_QA_SEED_CART",
  "package_name": "com.example.shop",
  "extras": {
    "item_count": 3,
    "apply_discount": true
  }
}
```

---

## 5. Multi-Step QA Scenario Runner (`droidbridge_run_qa_scenario`)

Run complete, reproducible QA suites in a single tool call. On any step failure, DroidBridge can automatically capture a full debug bundle (screenshot + UI tree + W/E Logcat + crash traces) and writes a structured JSON report to `.droidbridge/qa-reports/`.

### Supported Step Actions
- `launch_app`, `stop_app`, `open_deep_link`, `send_app_broadcast`
- `tap_node`, `tap_text`, `double_tap_element`, `long_press_element`, `drag_and_drop`
- `type_into_field`, `press_key`, `scroll_action`, `scroll_to_text`
- `wait_for_element`, `wait_for_idle`, `wait_until_gone`, `wait_for_app_event`
- `assert_visible`, `assert_element_state`, `audit_ui_layout`, `assert_no_crashes`
- `screenshot`, `agent_log`

### Example QA Scenario Payload

```json
{
  "name": "login_and_checkout_smoke",
  "stop_on_failure": true,
  "default_timeout_ms": 6000,
  "capture_failure_bundle": true,
  "steps": [
    {
      "label": "Launch target app",
      "action": "launch_app",
      "params": { "package_name": "com.example.shop" }
    },
    {
      "label": "Wait for UI idle",
      "action": "wait_for_idle",
      "params": { "quiet_ms": 400 }
    },
    {
      "label": "Audit Login screen layout",
      "action": "audit_ui_layout",
      "params": { "min_health_score": 85 }
    },
    {
      "label": "Enter email",
      "action": "type_into_field",
      "params": { "hint": "Email", "text": "qa@example.com", "clear_first": true }
    },
    {
      "label": "Tap Sign In",
      "action": "tap_node",
      "params": { "query": "Sign In" }
    },
    {
      "label": "Verify Home screen loaded",
      "action": "wait_for_element",
      "params": { "query": "Featured" }
    },
    {
      "label": "Scroll to Checkout CTA",
      "action": "scroll_to_text",
      "params": { "query": "Checkout", "direction": "down", "max_swipes": 5 }
    },
    {
      "label": "Assert Checkout button enabled",
      "action": "assert_element_state",
      "params": { "query": "Checkout", "expected_visible": true, "expected_enabled": true }
    },
    {
      "label": "Verify zero crashes during flow",
      "action": "assert_no_crashes",
      "params": {}
    },
    {
      "label": "Capture final visual proof",
      "action": "screenshot",
      "params": { "label": "checkout_ready" }
    }
  ]
}
```
