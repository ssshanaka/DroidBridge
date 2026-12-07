package com.example.protocol

import android.os.Build
import com.example.data.preferences.TargetFrameworkPreset

object AgentPromptBuilder {

    fun buildSamplePrompt(
        localIp: String,
        wsPort: Int,
        httpMcpPort: Int,
        tlsEnabled: Boolean,
        pairingCode: String,
        frameworkPreset: TargetFrameworkPreset,
        targetPackage: String
    ): String {
        val wsScheme = if (tlsEnabled) "wss" else "ws"
        val wsUrl = "$wsScheme://$localIp:$wsPort/ws"
        val mcpUrl = "http://$localIp:$httpMcpPort/mcp"
        val sseUrl = "http://$localIp:$httpMcpPort/mcp/sse"
        val apkUploadUrl = "http://$localIp:$httpMcpPort/api/apk"
        val stageRenderUrl = "http://$localIp:$httpMcpPort/api/stage/render"
        val stageReloadUrl = "http://$localIp:$httpMcpPort/api/stage/reload"
        val pairUrl = "http://$localIp:$httpMcpPort/api/pair"
        val backendLogUrl = "http://$localIp:$httpMcpPort/api/logs/backend"
        val healthUrl = "http://$localIp:$httpMcpPort/health"

        val pkgLine = if (targetPackage.isNotBlank()) {
            targetPackage.trim()
        } else {
            "<your.app.package.name>"
        }

        val frameworkSection = when (frameworkPreset) {
            TargetFrameworkPreset.KOTLIN -> """
                |### Framework Workflow: Kotlin / Jetpack Compose
                |1. **Instant UI Preview (No APK Rebuild)**: Push declarative Compose Material 3 JSON UI trees on save to `POST $stageRenderUrl` (or MCP `antigravity_render_stage_ui` / WS `hot_ui_patch`) to update the on-device **Live Stage** tab in <50ms. Receive widget events via `stage_interaction`.
                |2. **Full APK Deploy (When Native Code Changes)**: Compile debug APK (`./gradlew assembleDebug`) and upload `app/build/outputs/apk/debug/app-debug.apk` via `antigravity_install_app` or `POST $apkUploadUrl` with `X-Package-Name: $pkgLine`, `X-Auto-Launch: true`.
                |3. Stream `logcat_chunk`, `crash_report`, and `perf_metrics` (focus tags: `AndroidRuntime`, `System.err`, `PerfMonitor`, `$pkgLine`).
            """.trimMargin()

            TargetFrameworkPreset.REACT_NATIVE -> """
                |### Framework Workflow: React Native
                |1. Ensure Metro bundler is reachable (`adb reverse tcp:8081 tcp:8081` if USB, or LAN Metro host) and push your debug APK once (`cd android && ./gradlew assembleDebug` -> `antigravity_install_app`).
                |2. **Fast Edit Loop (No APK Rebuild)**: Trigger instant JS reload via MCP `antigravity_hot_reload` (or `POST $stageReloadUrl` with `{"framework":"react_native","dev_server_url":"http://127.0.0.1:8081"}`) or push quick UI mocks to **Live Stage** (`$stageRenderUrl`).
                |3. Monitor `logcat_chunk` & `crash_report` focusing on `ReactNativeJS`, `ReactNative`, `Metro`, `SoLoader`, and `OkHttp`, or forward backend logs to `POST $backendLogUrl`.
            """.trimMargin()

            TargetFrameworkPreset.FLUTTER -> """
                |### Framework Workflow: Flutter
                |1. Build & deploy the debug APK once (`flutter build apk --debug` -> `antigravity_install_app` or `POST $apkUploadUrl` with `package_name: "$pkgLine"`).
                |2. **Fast Edit Loop (No APK Rebuild)**: Trigger reload via MCP `antigravity_hot_reload` / `POST $stageReloadUrl` (`{"framework":"flutter"}`) or push instant declarative UI previews to **Live Stage** (`$stageRenderUrl`).
                |3. Observe `logcat_chunk`, `crash_report`, and `perf_metrics` filtering for `flutter`, `DartVM`, `FlutterJNI`, and `AndroidRuntime` frame/jank metrics.
            """.trimMargin()

            TargetFrameworkPreset.ALL -> """
                |### Framework Workflow: Real-Time IDE Simulator & Test Loop
                |1. **Instant UI Preview (No Rebuild)**: Push declarative JSON UI trees to `POST $stageRenderUrl` / `hot_ui_patch` to render natively on DroidBridge's **Live Stage** tab, or trigger RN/Flutter reload via `POST $stageReloadUrl`.
                |2. **Live Phone Mirroring**: Start `stream_screen` (`action: "start"`, `fps: 15`) to receive `DBSF` JPEG binary frames over WebSocket (`16B header: "DBSF" + uint16 w + uint16 h + int64 ts + JPEG`) and send normalized (`0.0..1.0`) tap/swipe/key events back.
                |3. **Full APK Deploy**: Push `.apk` / split bundles via `antigravity_install_app` or `POST $apkUploadUrl`, then inspect `logcat_chunk`, `backend`, `crash_report`, and `perf_metrics`.
            """.trimMargin()
        }

        return """
            |Connect to my physical Android device via **DroidBridge** and act as my live build, simulator, and test companion.
            |
            |### Target Device & Live Bridge Endpoints
            |- **Device**: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")})
            |- **Health Check**: `$healthUrl`
            |- **Embedded MCP (JSON-RPC 2.0)**: `$mcpUrl`
            |- **MCP SSE Event Stream**: `$sseUrl`
            |- **WebSocket Bridge (JSON + DBSF/DBPK Binary)**: `$wsUrl`
            |- **Instant Live Stage Render / Hot Reload**: `$stageRenderUrl` | `$stageReloadUrl`
            |- **Binary/HTTP APK Upload**: `$apkUploadUrl`
            |- **One-Time 6-Digit Pairing Code**: `$pairingCode`
            |- **Target App Package**: `$pkgLine`
            |
            |### Step 1: Pair & Authenticate (Run First)
            |Exchange the pairing code `$pairingCode` for a persistent Bearer token:
            |- **HTTP**: `POST $pairUrl` with JSON `{"code":"$pairingCode","ide_name":"IDE Agent","ide_type":"ANTIGRAVITY"}` -> use the returned `token` in `Authorization: Bearer <token>`.
            |- **WebSocket**: Connect to `$wsUrl` and send `{"type":"pair_request","payload":{"code":"$pairingCode","ide_name":"IDE Agent","ide_type":"ANTIGRAVITY"}}`.
            |- **USB Plug & Play (Zero-Pairing Loopback)**: Run `adb reverse tcp:$wsPort tcp:$wsPort && adb reverse tcp:$httpMcpPort tcp:$httpMcpPort` and connect directly to `ws://127.0.0.1:$wsPort/ws` / `http://127.0.0.1:$httpMcpPort/mcp` (loopback USB connections are auto-trusted).
            |
            |### Step 2: Available MCP Tools & Simulator Commands
            |- `antigravity_stream_screen` — Start/stop continuous `DBSF` binary JPEG screen stream over WS
            |- `antigravity_inject_tap` / `antigravity_inject_swipe` / `antigravity_inject_text` / `antigravity_press_key` (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`) — Supports normalized `[0.0..1.0]` coords
            |- `antigravity_render_stage_ui` — Push declarative Material 3 JSON UI (`tree`, `state`, `theme`, `focus_stage`) to **Live Stage** in <50ms without APK rebuilds
            |- `antigravity_hot_reload` — Trigger Metro / Flutter / Stage hot reload
            |- `antigravity_get_device_info` / `antigravity_inspect_ui` / `antigravity_install_app` / `antigravity_launch_app` / `antigravity_stop_app` / `antigravity_clear_data`
            |- `antigravity_screenshot` / `antigravity_record_screen` (`GET /api/recording/latest`) / `antigravity_request_logs` (`logcat`, `backend`, `crash`, `perf`, `agent`)
            |
            |$frameworkSection
            |
            |Start now by verifying `$healthUrl` (or pairing with `$pairingCode`), calling `antigravity_get_device_info`, and confirming you are connected to DroidBridge before pushing Live Stage previews or building `$pkgLine`.
        """.trimMargin()
    }
}
