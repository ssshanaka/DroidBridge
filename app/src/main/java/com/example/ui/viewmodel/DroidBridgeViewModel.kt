package com.example.ui.viewmodel

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DroidBridgeApp
import com.example.data.local.DeploymentRecordEntity
import com.example.data.local.PairedIdeEntity
import com.example.data.preferences.BridgeSettings
import com.example.data.preferences.TargetFrameworkPreset
import com.example.data.preferences.ThemeMode
import com.example.data.repository.PairingCodeState
import com.example.network.OutboundConnectionState
import com.example.protocol.ActiveSessionInfo
import com.example.protocol.AgentPromptBuilder
import com.example.protocol.ConnectionMode
import com.example.protocol.DiscoveredIdePeer
import com.example.protocol.IdeFlavor
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.PendingApkInstall
import com.example.protocol.PerfSnapshot
import com.example.protocol.StageRenderState
import com.example.protocol.UnifiedLogEvent
import com.example.service.BridgeForegroundService
import com.example.service.DroidBridgeAccessibilityService
import com.example.service.InstalledAppSummary
import com.example.service.MediaProjectionHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class SetupReadiness(
    val notificationsGranted: Boolean = false,
    val unknownAppsGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val screenCaptureGranted: Boolean = false,
    val systemLogcatGranted: Boolean = false
) {
    val coreReady: Boolean get() = unknownAppsGranted && accessibilityEnabled
    val completedSteps: Int
        get() = listOf(
            notificationsGranted,
            unknownAppsGranted,
            accessibilityEnabled,
            screenCaptureGranted,
            systemLogcatGranted
        ).count { it }
}

data class DeviceTelemetryUi(
    val model: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = Build.VERSION.RELEASE,
    val apiLevel: Int = Build.VERSION.SDK_INT,
    val abis: String = Build.SUPPORTED_ABIS.joinToString(", "),
    val resolution: String = "",
    val densityDpi: Int = 0,
    val localIp: String = "127.0.0.1",
    val networkTransport: String = "Checking...",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempC: Float = 0f
)

class DroidBridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DroidBridgeApp
    private val coordinator = app.coordinator
    private val repository = app.repository

    val settings: StateFlow<BridgeSettings> = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        BridgeSettings()
    )

    val pairingCode: StateFlow<PairingCodeState> = repository.pairingCode
    val activeSessions: StateFlow<List<ActiveSessionInfo>> = coordinator.allActiveSessions
    val pairedIdes: StateFlow<List<PairedIdeEntity>> = repository.activePairedIdes.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )
    val deployments: StateFlow<List<DeploymentRecordEntity>> = repository.deployments.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val isBridgeRunning: StateFlow<Boolean> = coordinator.embeddedServer.isRunning
    val boundWsPort: StateFlow<Int> = coordinator.embeddedServer.boundWsPort
    val boundHttpPort: StateFlow<Int> = coordinator.embeddedServer.boundHttpPort
    val tlsActive: StateFlow<Boolean> = coordinator.embeddedServer.tlsActive
    val serverError: StateFlow<String?> = coordinator.embeddedServer.serverError

    val outboundState: StateFlow<OutboundConnectionState> = coordinator.outboundClient.connectionState
    val outboundError: StateFlow<String?> = coordinator.outboundClient.lastError
    val discoveredPeers: StateFlow<List<DiscoveredIdePeer>> = coordinator.mdnsManager.discoveredPeers
    val isScanningPeers: StateFlow<Boolean> = coordinator.mdnsManager.isScanning

    val pendingApkInstall: StateFlow<PendingApkInstall?> = coordinator.pendingApkInstall
    val lastScreenshotBase64: StateFlow<String?> = coordinator.lastScreenshotBase64
    val isRecordingScreen: StateFlow<Boolean> = MediaProjectionHolder.isRecording
    val isStreamingScreen: StateFlow<Boolean> = MediaProjectionHolder.isStreaming
    val streamFps: StateFlow<Int> = MediaProjectionHolder.streamFps
    val stageState: StateFlow<StageRenderState> = coordinator.stageRenderState
    val stageFocusTrigger: StateFlow<Int> = coordinator.stageFocusTrigger
    val statusBannerMessage: StateFlow<String?> = coordinator.statusBannerMessage

    val logs: StateFlow<List<UnifiedLogEvent>> = coordinator.telemetryEngine.logs
    val bufferedOfflineCount: StateFlow<Int> = coordinator.telemetryEngine.bufferedOfflineCount
    val perfSnapshot: StateFlow<PerfSnapshot> = coordinator.telemetryEngine.perfSnapshot

    private val _readiness = MutableStateFlow(SetupReadiness())
    val readiness: StateFlow<SetupReadiness> = _readiness.asStateFlow()

    private val _deviceTelemetry = MutableStateFlow(DeviceTelemetryUi())
    val deviceTelemetry: StateFlow<DeviceTelemetryUi> = _deviceTelemetry.asStateFlow()

    private val _launchableApps = MutableStateFlow<List<InstalledAppSummary>>(emptyList())
    val launchableApps: StateFlow<List<InstalledAppSummary>> = _launchableApps.asStateFlow()

    private val _inspectorOutput = MutableStateFlow<String>("")
    val inspectorOutput: StateFlow<String> = _inspectorOutput.asStateFlow()

    private val _isTourVisible = MutableStateFlow(false)
    val isTourVisible: StateFlow<Boolean> = _isTourVisible.asStateFlow()

    private val _selfCheckOutput = MutableStateFlow<String?>(null)
    val selfCheckOutput: StateFlow<String?> = _selfCheckOutput.asStateFlow()

    private val _logsFocusTrigger = MutableStateFlow(0)
    val logsFocusTrigger: StateFlow<Int> = _logsFocusTrigger.asStateFlow()

    init {
        refreshReadinessAndDevice()
        viewModelScope.launch {
            val loaded = repository.settings.first()
            if (!loaded.hasCompletedTour) {
                _isTourVisible.value = true
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                refreshDeviceSnapshot()
                delay(4000L)
            }
        }
    }

    fun refreshReadinessAndDevice() {
        coordinator.telemetryEngine.refreshPermissions()
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true

        _readiness.value = SetupReadiness(
            notificationsGranted = notifGranted,
            unknownAppsGranted = coordinator.apkInstaller.canRequestPackageInstalls(),
            accessibilityEnabled = DroidBridgeAccessibilityService.instance.value != null,
            screenCaptureGranted = MediaProjectionHolder.isGranted.value,
            systemLogcatGranted = coordinator.telemetryEngine.hasSystemLogcatPermission.value
        )

        viewModelScope.launch(Dispatchers.IO) {
            _launchableApps.value = coordinator.queryLaunchableApps()
            refreshDeviceSnapshot()
        }
    }

    private suspend fun refreshDeviceSnapshot() {
        val info = coordinator.handleGetDeviceInfo()
        _deviceTelemetry.value = DeviceTelemetryUi(
            model = info.optString("model", Build.MODEL),
            androidVersion = info.optString("android_version", Build.VERSION.RELEASE),
            apiLevel = info.optInt("api_level", Build.VERSION.SDK_INT),
            abis = Build.SUPPORTED_ABIS.joinToString(", "),
            resolution = info.optString("resolution", ""),
            densityDpi = info.optInt("density_dpi", 0),
            localIp = info.optString("ip_address", "127.0.0.1"),
            networkTransport = info.optString("network_transport", "Wi-Fi"),
            batteryPercent = info.optInt("battery_percent", 100),
            isCharging = info.optBoolean("is_charging", false),
            batteryTempC = info.optDouble("battery_temp_c", 0.0).toFloat()
        )
    }

    fun toggleBridgeServer() {
        if (isBridgeRunning.value) {
            BridgeForegroundService.stop(app)
        } else {
            BridgeForegroundService.start(app)
        }
    }

    fun rotatePairingCode() {
        repository.rotatePairingCode()
    }

    fun startDiscovery() = coordinator.startIdeDiscovery()
    fun stopDiscovery() = coordinator.stopIdeDiscovery()

    fun connectOutbound(
        endpointUrl: String,
        ideName: String,
        ideFlavor: IdeFlavor,
        mode: ConnectionMode,
        credential: String?
    ) = coordinator.connectOutbound(endpointUrl, ideName, ideFlavor, mode, credential)

    fun disconnectOutbound() = coordinator.disconnectOutbound()

    fun importLocalApk(uri: Uri) = coordinator.importLocalApk(uri)

    fun getPendingApkIcon(transferId: String): Bitmap? =
        coordinator.apkInstaller.getCachedAppIcon(transferId)

    fun confirmPendingInstall(autoLaunch: Boolean) =
        coordinator.confirmPendingInstall(autoLaunch)

    fun dismissPendingInstall() = coordinator.dismissPendingInstall()

    fun launchApp(packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            coordinator.handleLaunchApp(packageName)
        }
    }

    fun stopApp(packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            coordinator.handleStopApp(packageName)
        }
    }

    fun clearAppData(packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            coordinator.handleClearData(packageName)
        }
    }

    fun takeScreenshotNow() {
        viewModelScope.launch(Dispatchers.IO) {
            val res = coordinator.handleScreenshot()
            if (!res.optBoolean("ok", false)) {
                coordinator.telemetryEngine.recordExternalLog(
                    UnifiedLogEvent(
                        channel = LogChannel.AGENT,
                        level = LogLevel.WARN,
                        tag = "Screenshot",
                        processName = app.packageName,
                        message = res.optString("error", "Screenshot unavailable")
                    ),
                    coordinator.hasAnyActiveConnection()
                )
            }
        }
    }

    fun toggleScreenRecording() {
        viewModelScope.launch(Dispatchers.IO) {
            val action = if (MediaProjectionHolder.isRecording.value) "stop" else "start"
            coordinator.handleRecordScreen(action, 15)
        }
    }

    fun toggleScreenStream(fps: Int = 15) {
        viewModelScope.launch(Dispatchers.IO) {
            val action = if (MediaProjectionHolder.isStreaming.value) "stop" else "start"
            val res = coordinator.handleStreamScreen(action, fps = fps, quality = 65, maxWidth = 540)
            if (!res.optBoolean("ok", false)) {
                coordinator.telemetryEngine.recordExternalLog(
                    UnifiedLogEvent(
                        channel = LogChannel.AGENT,
                        level = LogLevel.WARN,
                        tag = "LiveMirror",
                        processName = app.packageName,
                        message = res.optString("error", "Live screen stream unavailable")
                    ),
                    coordinator.hasAnyActiveConnection()
                )
            }
        }
    }

    fun onStageInteraction(componentId: String, action: String, stateKey: String?, value: Any?) {
        coordinator.onStageWidgetInteraction(componentId, action, stateKey, value)
    }

    fun triggerHotReload() {
        viewModelScope.launch(Dispatchers.IO) {
            val preset = settings.value.frameworkPreset
            val fw = when (preset) {
                TargetFrameworkPreset.REACT_NATIVE -> "react_native"
                TargetFrameworkPreset.FLUTTER -> "flutter"
                else -> "compose_stage"
            }
            val res = coordinator.handleHotReload(fw, null)
            coordinator.telemetryEngine.recordExternalLog(
                UnifiedLogEvent(
                    channel = LogChannel.AGENT,
                    level = LogLevel.INFO,
                    tag = "HotReload",
                    processName = "LiveStage",
                    message = res.optString("note", "Reload signal sent")
                ),
                coordinator.hasAnyActiveConnection()
            )
        }
    }

    fun clearStage() = coordinator.clearStage()

    fun loadStageTemplate(templateId: String) {
        val startNs = System.nanoTime()
        val (title, framework, tree, state) = when (templateId) {
            "rn_profile" -> listOf(
                "RN Profile Card",
                "react_native",
                """{"type":"column","spacing":12,"children":[{"type":"card","spacing":10,"children":[{"type":"row","spacing":10,"children":[{"type":"icon","name":"star","size":26,"color":"#2563EB"},{"type":"column","weight":1,"spacing":2,"children":[{"type":"text","text":"{{username}}","style":"title","bold":true},{"type":"text","text":"Metro Hot-Reload Preview","style":"label","color":"#64748B"}]}]},{"type":"divider"},{"type":"switch","id":"live_sync_switch","state_key":"liveSync","label":"Auto-Push IDE Save Patches"},{"type":"switch","id":"verbose_js_switch","state_key":"verboseJs","label":"Stream ReactNativeJS Verbose Logs"},{"type":"row","spacing":8,"children":[{"type":"button","id":"save_profile_btn","text":"Emit Interaction Event","weight":1},{"type":"outlined_button","id":"reset_btn","text":"Reset","state_key":"liveSync","set_value":true}]}]}]}""",
                """{"username":"Alex • React Native Dev","liveSync":true,"verboseJs":false}"""
            )
            "flutter_checkout" -> listOf(
                "Flutter Checkout Preview",
                "flutter",
                """{"type":"column","spacing":12,"children":[{"type":"card","spacing":10,"children":[{"type":"row","spacing":8,"children":[{"type":"icon","name":"bolt","size":24,"color":"#059669"},{"type":"text","text":"Instant Order Card ({{qty}} items)","style":"title","bold":true}]},{"type":"slider","id":"qty_slider","state_key":"qty","label":"Quantity","min":1,"max":10},{"type":"progress","value":0.75},{"type":"text","text":"Coupon Code: {{coupon}}","style":"mono","color":"#2563EB"},{"type":"text_field","id":"coupon_input","state_key":"coupon","label":"Promo Code","placeholder":"STUDIO25"},{"type":"button","id":"checkout_btn","text":"Test Checkout Tap"}]}]}""",
                """{"qty":3,"coupon":"STUDIO25"}"""
            )
            else -> listOf(
                "Compose Instant Stage",
                "compose_json",
                """{"type":"column","spacing":12,"children":[{"type":"card","spacing":10,"children":[{"type":"row","spacing":10,"children":[{"type":"icon","name":"code","size":26,"color":"#2563EB"},{"type":"column","weight":1,"spacing":2,"children":[{"type":"text","text":"Live Compose Counter: {{count}}","style":"headline","bold":true},{"type":"text","text":"Hello, {{greeting}}! Zero-APK instant UI.","style":"body","color":"#64748B"}]}]},{"type":"text_field","id":"greeting_input","state_key":"greeting","label":"Live State Binding","placeholder":"Type a name..."},{"type":"row","spacing":8,"children":[{"type":"button","id":"inc_btn","text":"Increment (+1)","state_key":"count","increment_by":1,"weight":1},{"type":"outlined_button","id":"reset_counter_btn","text":"Reset","state_key":"count","set_value":0}]},{"type":"flow_row","spacing":8,"children":[{"type":"chip","id":"chip_fast","state_key":"fastMode","label":"60fps Preview"},{"type":"chip","id":"chip_logs","state_key":"echoLogs","label":"Echo Stage Events"}]}]}]}""",
                """{"count":1,"greeting":"Developer","fastMode":true,"echoLogs":true}"""
            )
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        coordinator.applyLocalStageState(
            StageRenderState(
                revision = coordinator.stageRenderState.value.revision + 1,
                title = title,
                treeJson = tree,
                stateJson = state,
                themeJson = """{"primary":"#2563EB"}""",
                renderTimeMs = elapsedMs,
                sourceIde = "Local Sample",
                framework = framework,
                updatedAtMs = System.currentTimeMillis(),
                lastEventSummary = "Loaded '$title' in ${elapsedMs}ms"
            )
        )
    }

    fun emitTestAgentLog() {
        coordinator.telemetryEngine.recordExternalLog(
            UnifiedLogEvent(
                channel = LogChannel.AGENT,
                level = LogLevel.INFO,
                tag = "AgentProbe",
                processName = "DroidBridge",
                message = "Diagnostic ping emitted from device cockpit at ${System.currentTimeMillis()}"
            ),
            coordinator.hasAnyActiveConnection()
        )
    }

    fun replayBufferedLogs() = coordinator.replayBufferedLogsNow()

    fun clearAllLogs() {
        coordinator.telemetryEngine.clearLogs()
        viewModelScope.launch { repository.clearPersistedLogs() }
    }

    fun exportLogsToUri(uri: Uri, filteredLogs: List<UnifiedLogEvent>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
                    filteredLogs.forEach { evt ->
                        val obj = JSONObject().apply {
                            put("timestamp", evt.timestampMs)
                            put("channel", evt.channel.wireName)
                            put("level", evt.level.code)
                            put("tag", evt.tag)
                            put("process", evt.processName)
                            put("message", evt.message)
                        }
                        writer.appendLine(obj.toString())
                    }
                }
            }
        }
    }

    fun revokePairedIde(id: Long) {
        viewModelScope.launch { repository.revokeIde(id) }
    }

    fun updatePortsAndRestart(wsPort: Int, httpMcpPort: Int) {
        viewModelScope.launch {
            repository.updatePorts(wsPort, httpMcpPort)
            coordinator.restartBridgeWithNewSettings()
        }
    }

    fun setTlsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setTlsEnabled(enabled)
            coordinator.restartBridgeWithNewSettings()
        }
    }

    fun setTrustUsbLoopback(enabled: Boolean) {
        coordinator.updateTrustUsbLoopback(enabled)
        viewModelScope.launch {
            repository.setTrustUsbLoopback(enabled)
        }
    }

    fun buildUsbQuickSetupCommand(): String {
        val ws = boundWsPort.value
        val http = boundHttpPort.value
        return "adb reverse tcp:$ws tcp:$ws && adb reverse tcp:$http tcp:$http && adb shell pm grant ${app.packageName} android.permission.READ_LOGS"
    }

    fun inspectTargetAppLogs(packageName: String) {
        if (packageName.isNotBlank()) {
            setMonitoredTargetPackage(packageName)
        }
        _logsFocusTrigger.value = _logsFocusTrigger.value + 1
    }

    fun setAutoStartBridge(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoStartBridge(enabled) }
    }

    fun setAutoLaunchAfterInstall(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoLaunchAfterInstall(enabled) }
    }

    fun setPersistLogsToDatabase(enabled: Boolean) {
        viewModelScope.launch { repository.setPersistLogsToDatabase(enabled) }
    }

    fun setMaxLogBufferSize(size: Int) {
        viewModelScope.launch { repository.setMaxLogBufferSize(size) }
    }

    fun setBackendDebugUrl(url: String) {
        viewModelScope.launch { repository.setBackendDebugUrl(url) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { repository.setDynamicColor(enabled) }
    }

    fun setFrameworkPreset(preset: TargetFrameworkPreset) {
        viewModelScope.launch { repository.setFrameworkPreset(preset) }
    }

    fun setMonitoredTargetPackage(packageName: String) {
        viewModelScope.launch { repository.setMonitoredTargetPackage(packageName) }
    }

    fun dismissTour() {
        _isTourVisible.value = false
        viewModelScope.launch { repository.setHasCompletedTour(true) }
    }

    fun replayTour() {
        _isTourVisible.value = true
    }

    fun buildLiveAgentPrompt(): String {
        val currentSettings = settings.value
        val device = deviceTelemetry.value
        return AgentPromptBuilder.buildSamplePrompt(
            localIp = device.localIp,
            wsPort = boundWsPort.value,
            httpMcpPort = boundHttpPort.value,
            tlsEnabled = tlsActive.value,
            pairingCode = pairingCode.value.code,
            frameworkPreset = currentSettings.frameworkPreset,
            targetPackage = currentSettings.monitoredTargetPackage
        )
    }

    fun runLocalSelfCheck() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!isBridgeRunning.value) {
                _selfCheckOutput.value = "Bridge is stopped. Toggle Bridge ON first."
                return@launch
            }
            val port = boundHttpPort.value
            val client = OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
            val startMs = System.currentTimeMillis()
            val result = runCatching {
                val healthReq = Request.Builder().url("http://127.0.0.1:$port/health").get().build()
                val healthOk = client.newCall(healthReq).execute().use { it.isSuccessful }
                val mcpBody = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
                    .toRequestBody("application/json".toMediaType())
                val mcpReq = Request.Builder().url("http://127.0.0.1:$port/mcp").post(mcpBody).build()
                val mcpResp = client.newCall(mcpReq).execute().use { it.body?.string() ?: "" }
                val serverName = JSONObject(mcpResp).optJSONObject("result")
                    ?.optJSONObject("serverInfo")?.optString("name", "DroidBridge") ?: "DroidBridge"
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                "Health=$healthOk • MCP '$serverName' OK (${elapsed}ms)"
            }
            _selfCheckOutput.value = result.getOrElse { "Self-check failed: ${it.message}" }
        }
    }

    fun getMcpToolsCatalog(): List<Pair<String, String>> {
        val arr: JSONArray = coordinator.mcpHandler.buildToolsCatalog()
        return (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            obj.getString("name") to obj.getString("description")
        }
    }

    fun executeInspectorTool(toolName: String, argsJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = coordinator.runInspectorTool(toolName, argsJson)
            _inspectorOutput.value = runCatching { JSONObject(result).toString(2) }.getOrDefault(result)
        }
    }

    fun onMediaProjectionResult(resultCode: Int, data: Intent?) {
        MediaProjectionHolder.setProjectionGrant(resultCode, data)
        if (resultCode == android.app.Activity.RESULT_OK && data != null) {
            val intent = Intent(app, com.example.service.ScreenCaptureService::class.java)
            app.startForegroundService(intent)
        }
        refreshReadinessAndDevice()
    }

    fun clearBannerMessage() = coordinator.clearBannerMessage()
}
