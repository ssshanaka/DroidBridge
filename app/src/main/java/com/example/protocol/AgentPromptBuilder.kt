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
                |1. Compile debug APK in the project root:
                |   `./gradlew assembleDebug`
                |2. Locate `app/build/outputs/apk/debug/app-debug.apk` and upload it to DroidBridge via:
                |   - MCP tool `antigravity_install_app` (with base64 `apk_data`, `package_name: "$pkgLine"`, `auto_launch: true`), OR
                |   - HTTP `POST $apkUploadUrl` with `Authorization: Bearer <TOKEN>` and headers `X-Package-Name: $pkgLine`, `X-Auto-Launch: true`.
                |3. Wait for `install_status` (`installed`) after I tap Confirm on the phone, then stream `logcat_chunk`, `crash_report`, and `perf_metrics` (focus tags: `AndroidRuntime`, `System.err`, `PerfMonitor`, `$pkgLine`).
            """.trimMargin()

            TargetFrameworkPreset.REACT_NATIVE -> """
                |### Framework Workflow: React Native
                |1. Ensure Metro bundler is reachable (`adb reverse tcp:8081 tcp:8081` if USB, or LAN Metro host) and compile Android debug APK:
                |   `cd android && ./gradlew assembleDebug`
                |2. Push `android/app/build/outputs/apk/debug/app-debug.apk` using MCP `antigravity_install_app` (or `POST $apkUploadUrl`) with `package_name: "$pkgLine"`, `auto_launch: true`.
                |3. After I confirm installation on the device, monitor `logcat_chunk` & `crash_report` focusing on JS/native bridge tags (`ReactNativeJS`, `ReactNative`, `Metro`, `SoLoader`, `OkHttp`).
                |4. Optional: forward app/backend debug events directly to `POST $backendLogUrl`.
            """.trimMargin()

            TargetFrameworkPreset.FLUTTER -> """
                |### Framework Workflow: Flutter
                |1. Build the debug or profile APK:
                |   `flutter build apk --debug`
                |2. Upload `build/app/outputs/apk/flutter-apk/app-debug.apk` (or ABI splits) using MCP `antigravity_install_app` (or `POST $apkUploadUrl`) with `package_name: "$pkgLine"`, `auto_launch: true`.
                |3. After I tap Confirm on the device, observe `logcat_chunk`, `crash_report`, and `perf_metrics` filtering for `flutter`, `DartVM`, `FlutterJNI`, and `AndroidRuntime` frame/jank metrics.
            """.trimMargin()

            TargetFrameworkPreset.ALL -> """
                |### Framework Workflow: Android Build & Test Loop
                |1. Compile your Android `.apk` (Gradle, React Native, Flutter, or Capacitor/Unity).
                |2. Push the `.apk` (or split bundle) via MCP `antigravity_install_app`, WebSocket `install_apk` / `DBPK` binary frames, or `POST $apkUploadUrl`.
                |3. Wait for my on-device install confirmation, then inspect `logcat_chunk`, `crash_report`, `perf_metrics`, and take screenshots (`antigravity_screenshot`) to verify UI state.
            """.trimMargin()
        }

        return """
            |Connect to my physical Android device via **DroidBridge** and act as my live build, deploy, and test companion.
            |
            |### Target Device & Live Bridge Endpoints
            |- **Device**: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")})
            |- **Health Check**: `$healthUrl`
            |- **Embedded MCP (JSON-RPC 2.0)**: `$mcpUrl`
            |- **MCP SSE Event Stream**: `$sseUrl`
            |- **WebSocket Bridge**: `$wsUrl`
            |- **Binary/HTTP APK Upload**: `$apkUploadUrl`
            |- **One-Time 6-Digit Pairing Code**: `$pairingCode`
            |- **Target App Package**: `$pkgLine`
            |
            |### Step 1: Pair & Authenticate (Run First)
            |Exchange the pairing code `$pairingCode` for a persistent Bearer token:
            |- **HTTP**: `POST $pairUrl` with JSON `{"code":"$pairingCode","ide_name":"IDE Agent","ide_type":"ANTIGRAVITY"}` -> use the returned `token` in `Authorization: Bearer <token>`.
            |- **WebSocket**: Connect to `$wsUrl` and send `{"type":"pair_request","payload":{"code":"$pairingCode","ide_name":"IDE Agent","ide_type":"ANTIGRAVITY"}}`.
            |- **USB Tether Fallback** (if Wi-Fi is unreachable): run `adb reverse tcp:$wsPort tcp:$wsPort && adb reverse tcp:$httpMcpPort tcp:$httpMcpPort` and connect to `127.0.0.1` on ports `$wsPort` / `$httpMcpPort`.
            |
            |### Step 2: Available MCP Tools & Control Commands
            |- `antigravity_get_device_info` — Inspect OS, battery, link, and permission readiness
            |- `antigravity_install_app` — Push Base64/split APK (triggers user confirm sheet)
            |- `antigravity_launch_app` / `antigravity_stop_app` / `antigravity_clear_data`
            |- `antigravity_screenshot` / `antigravity_record_screen`
            |- `antigravity_inject_tap` / `antigravity_inject_text` (via AccessibilityService)
            |- `antigravity_request_logs` — Query `logcat`, `backend`, `crash`, `perf`, or `agent` channels
            |
            |$frameworkSection
            |
            |Start now by verifying `$healthUrl` (or pairing with `$pairingCode`), calling `antigravity_get_device_info`, and confirming you are connected to DroidBridge before building `$pkgLine`.
        """.trimMargin()
    }
}
