package com.example.service

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import androidx.core.content.ContextCompat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.Surface
import com.example.data.local.DeploymentRecordEntity
import com.example.data.repository.BridgeRepository
import com.example.installer.ApkInstallerManager
import com.example.network.BridgeCommandDispatcher
import com.example.network.EmbeddedBridgeServer
import com.example.network.McpServerHandler
import com.example.network.MdnsDiscoveryManager
import com.example.network.OutboundConnectionState
import com.example.network.OutboundIdeClient
import com.example.protocol.ActiveSessionInfo
import com.example.protocol.ConnectionMode
import com.example.protocol.IdeFlavor
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.PendingApkInstall
import com.example.protocol.PerfSnapshot
import com.example.protocol.ProtocolTypes
import com.example.protocol.StageRenderState
import com.example.protocol.UnifiedLogEvent
import com.example.telemetry.TelemetryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

data class InstalledAppSummary(
    val packageName: String,
    val appName: String,
    val versionName: String
)

class BridgeCoordinator(
    private val context: Context,
    val repository: BridgeRepository
) : BridgeCommandDispatcher {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val mdnsManager = MdnsDiscoveryManager(context)
    val apkInstaller = ApkInstallerManager(context)
    val mcpHandler = McpServerHandler(this)

    val embeddedServer = EmbeddedBridgeServer(
        context = context,
        repository = repository,
        mcpHandler = mcpHandler,
        dispatcher = this,
        onApkBundleReady = { transferId, files, pkgHint, autoLaunch, sourceIde ->
            handleIncomingApkFiles(transferId, files, pkgHint, autoLaunch, sourceIde)
        },
        onExternalLogIngested = { event ->
            telemetryEngine.recordExternalLog(event, hasAnyActiveConnection())
        }
    )

    val outboundClient = OutboundIdeClient(
        repository = repository,
        embeddedServer = embeddedServer
    )

    val telemetryEngine = TelemetryEngine(
        context = context,
        repository = repository,
        onEmitLogToBridge = { event -> emitLogEvent(event) },
        onEmitPerfToBridge = { snapshot -> emitPerfEvent(snapshot) },
        onEmitCrashToBridge = { event -> emitCrashEvent(event) }
    )

    private val _pendingApkInstall = MutableStateFlow<PendingApkInstall?>(null)
    val pendingApkInstall: StateFlow<PendingApkInstall?> = _pendingApkInstall.asStateFlow()

    private val _lastScreenshotBase64 = MutableStateFlow<String?>(null)
    val lastScreenshotBase64: StateFlow<String?> = _lastScreenshotBase64.asStateFlow()

    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.asStateFlow()

    private val _stageRenderState = MutableStateFlow(StageRenderState())
    val stageRenderState: StateFlow<StageRenderState> = _stageRenderState.asStateFlow()

    private val _stageFocusTrigger = MutableStateFlow(0)
    val stageFocusTrigger: StateFlow<Int> = _stageFocusTrigger.asStateFlow()

    private val reloadHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    val allActiveSessions: StateFlow<List<ActiveSessionInfo>> = combine(
        embeddedServer.inboundSessions,
        outboundClient.activeSession
    ) { inbound, outbound ->
        val list = inbound.toMutableList()
        if (outbound != null) list.add(0, outbound)
        list
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private var heartbeatJob: Job? = null
    private var appEventStreamJob: Job? = null
    private var recordingTimerJob: Job? = null
    private var appEventReceiverRegistered = false
    private var started = false

    private val customAppEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            val eventName = intent.getStringExtra("event_name")
                ?: intent.getStringExtra("name")
                ?: "custom_event"
            val pkg = intent.getStringExtra("package_name")
                ?: intent.getStringExtra("package")
                ?: AppBehaviorEventBus.activePackageName
            val screen = intent.getStringExtra("screen").orEmpty()
            val summary = intent.getStringExtra("summary")
                ?: intent.getStringExtra("message")
                ?: "$eventName${if (screen.isNotBlank()) " @ $screen" else ""}"
            val stateRaw = intent.getStringExtra("state_json") ?: intent.getStringExtra("data_json")
            val details = JSONObject().apply {
                put("event_name", eventName)
                if (screen.isNotBlank()) put("screen", screen)
                intent.getStringExtra("correlation_id")?.takeIf { it.isNotBlank() }?.let { put("correlation_id", it) }
                intent.getStringExtra("severity")?.takeIf { it.isNotBlank() }?.let { put("severity", it) }
                if (!stateRaw.isNullOrBlank()) {
                    val parsed = runCatching { JSONObject(stateRaw) }.getOrNull()
                    if (parsed != null) put("state", parsed) else put("state_raw", stateRaw.take(1024))
                }
            }
            AppBehaviorEventBus.record(
                category = "custom_app_event",
                packageName = pkg,
                className = screen,
                summary = summary.take(240),
                details = details
            )
        }
    }

    fun initializeOnAppLaunch() {
        scope.launch {
            val settings = repository.settings.first()
            if (settings.autoStartBridge && !started) {
                BridgeForegroundService.start(context)
            }
        }
    }

    fun startBridgeInternal() {
        if (started) return
        started = true
        registerCustomAppEventHook()
        startAppEventStreaming()
        scope.launch {
            val settings = repository.settings.first()
            embeddedServer.start(settings.wsPort, settings.httpMcpPort, settings.tlsEnabled, settings.trustUsbLoopback)
            mdnsManager.registerLocalServices(settings.wsPort, settings.httpMcpPort)
            telemetryEngine.start { hasAnyActiveConnection() }
            startServerHeartbeat()
        }
    }

    private fun registerCustomAppEventHook() {
        if (appEventReceiverRegistered) return
        runCatching {
            val filter = IntentFilter(ACTION_CUSTOM_APP_EVENT)
            ContextCompat.registerReceiver(context, customAppEventReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            appEventReceiverRegistered = true
        }
    }

    private fun unregisterCustomAppEventHook() {
        if (!appEventReceiverRegistered) return
        runCatching { context.unregisterReceiver(customAppEventReceiver) }
        appEventReceiverRegistered = false
    }

    private fun startAppEventStreaming() {
        appEventStreamJob?.cancel()
        appEventStreamJob = scope.launch {
            AppBehaviorEventBus.events.collect { evt ->
                if (hasAnyActiveConnection()) {
                    broadcastBoth(ProtocolTypes.APP_EVENT, evt.toJson())
                }
            }
        }
    }

    fun restartBridgeWithNewSettings() {
        scope.launch {
            val settings = repository.settings.first()
            embeddedServer.start(settings.wsPort, settings.httpMcpPort, settings.tlsEnabled, settings.trustUsbLoopback)
            mdnsManager.registerLocalServices(settings.wsPort, settings.httpMcpPort)
            _statusBannerMessage.value = "Bridge restarted on WS:${settings.wsPort} / MCP:${settings.httpMcpPort}"
        }
    }

    fun updateTrustUsbLoopback(enabled: Boolean) {
        embeddedServer.setTrustUsbLoopback(enabled)
    }

    fun stopBridge() {
        started = false
        heartbeatJob?.cancel()
        heartbeatJob = null
        appEventStreamJob?.cancel()
        appEventStreamJob = null
        unregisterCustomAppEventHook()
        mdnsManager.stopDiscovery()
        mdnsManager.unregisterLocalServices()
        outboundClient.disconnect()
        embeddedServer.stop()
        telemetryEngine.stop()
    }

    private fun startServerHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && started) {
                delay(5000L)
                embeddedServer.pingAllClients()
            }
        }
    }

    fun hasAnyActiveConnection(): Boolean {
        return embeddedServer.inboundSessions.value.any { it.isAuthenticated } ||
            outboundClient.connectionState.value == OutboundConnectionState.CONNECTED
    }

    fun startIdeDiscovery() = mdnsManager.startDiscovery(scope)
    fun stopIdeDiscovery() = mdnsManager.stopDiscovery()

    fun connectOutbound(
        endpointUrl: String,
        ideName: String,
        ideFlavor: IdeFlavor,
        mode: ConnectionMode,
        pairingCredential: String?
    ) {
        scope.launch {
            if (mode == ConnectionMode.OUTBOUND) {
                repository.setLastManualEndpoint(endpointUrl)
            }
            outboundClient.connect(endpointUrl, ideName, ideFlavor, mode, pairingCredential)
        }
    }

    fun disconnectOutbound() = outboundClient.disconnect()

    fun importLocalApk(uri: Uri) {
        scope.launch {
            val files = apkInstaller.importApkFromUri(uri)
            if (files == null) {
                _statusBannerMessage.value = "Could not read selected APK file."
                return@launch
            }
            val transferId = UUID.randomUUID().toString()
            val autoLaunch = repository.settings.first().autoLaunchAfterInstall
            handleIncomingApkFiles(transferId, files, null, autoLaunch, "Local File Picker")
        }
    }

    private fun handleIncomingApkFiles(
        transferId: String,
        files: List<File>,
        packageNameHint: String?,
        autoLaunch: Boolean,
        sourceIde: String
    ) {
        val pending = apkInstaller.inspectApkBundle(
            transferId = transferId,
            apkFiles = files,
            packageNameHint = packageNameHint,
            autoLaunch = autoLaunch,
            sourceIde = sourceIde
        )
        if (pending != null) {
            _pendingApkInstall.value = pending
            telemetryEngine.recordExternalLog(
                UnifiedLogEvent(
                    channel = LogChannel.AGENT,
                    level = LogLevel.INFO,
                    tag = "ApkDeploy",
                    processName = sourceIde,
                    message = "Received ${pending.appName} (${pending.packageName}) • ${pending.apkPaths.size} APK part(s), awaiting user confirmation."
                ),
                hasAnyActiveConnection()
            )
        } else {
            broadcastBoth(
                ProtocolTypes.INSTALL_STATUS,
                JSONObject().apply {
                    put("transfer_id", transferId)
                    put("status", "failed")
                    put("error", "Invalid or corrupted APK archive")
                }
            )
        }
    }

    fun confirmPendingInstall(autoLaunch: Boolean) {
        val pending = _pendingApkInstall.value ?: return
        _pendingApkInstall.value = null
        scope.launch {
            val deploymentId = repository.recordDeployment(
                DeploymentRecordEntity(
                    packageName = pending.packageName,
                    appName = pending.appName,
                    versionName = pending.versionName,
                    sizeBytes = pending.totalSizeBytes,
                    splitCount = pending.apkPaths.size,
                    isUpdate = pending.isUpdate,
                    status = "INSTALLING",
                    statusMessage = "Waiting for Android package installer"
                )
            )
            broadcastBoth(
                ProtocolTypes.INSTALL_STATUS,
                JSONObject().apply {
                    put("transfer_id", pending.transferId)
                    put("package_name", pending.packageName)
                    put("status", "installing")
                }
            )
            val result = apkInstaller.commitInstallSession(pending, deploymentId, autoLaunch)
            if (result.isFailure) {
                val msg = result.exceptionOrNull()?.message ?: "Install session failed"
                repository.updateDeploymentStatus(deploymentId, "FAILED", msg)
                broadcastBoth(
                    ProtocolTypes.INSTALL_STATUS,
                    JSONObject().apply {
                        put("transfer_id", pending.transferId)
                        put("package_name", pending.packageName)
                        put("status", "failed")
                        put("error", msg)
                    }
                )
                _statusBannerMessage.value = msg
            }
        }
    }

    fun dismissPendingInstall() {
        val pending = _pendingApkInstall.value ?: return
        _pendingApkInstall.value = null
        scope.launch {
            repository.recordDeployment(
                DeploymentRecordEntity(
                    packageName = pending.packageName,
                    appName = pending.appName,
                    versionName = pending.versionName,
                    sizeBytes = pending.totalSizeBytes,
                    splitCount = pending.apkPaths.size,
                    isUpdate = pending.isUpdate,
                    status = "REJECTED",
                    statusMessage = "Declined by user"
                )
            )
            broadcastBoth(
                ProtocolTypes.INSTALL_STATUS,
                JSONObject().apply {
                    put("transfer_id", pending.transferId)
                    put("package_name", pending.packageName)
                    put("status", "rejected_by_user")
                }
            )
        }
    }

    suspend fun onInstallCompleted(
        deploymentId: Long,
        packageName: String,
        success: Boolean,
        message: String,
        autoLaunch: Boolean
    ) {
        if (deploymentId > 0) {
            repository.updateDeploymentStatus(
                deploymentId,
                if (success) "INSTALLED" else "FAILED",
                message
            )
        }
        if (success && packageName.isNotBlank() && packageName != "unknown") {
            repository.setMonitoredTargetPackage(packageName)
        }
        broadcastBoth(
            ProtocolTypes.INSTALL_STATUS,
            JSONObject().apply {
                put("package_name", packageName)
                put("status", if (success) "installed" else "failed")
                put("message", message)
            }
        )
        _statusBannerMessage.value = if (success) "$packageName installed" else "$packageName: $message"
        if (success && autoLaunch) {
            handleLaunchApp(packageName)
        }
    }

    fun clearBannerMessage() {
        _statusBannerMessage.value = null
    }

    fun replayBufferedLogsNow(): Int {
        val count = telemetryEngine.replayBufferedLogs()
        _statusBannerMessage.value = if (count > 0) "Replayed $count buffered logs" else "No buffered logs pending"
        return count
    }

    fun queryLaunchableApps(): List<InstalledAppSummary> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
        return activities.mapNotNull { resolveInfo ->
            val pkg = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val label = resolveInfo.loadLabel(pm)?.toString() ?: pkg
            val ver = runCatching { pm.getPackageInfo(pkg, 0).versionName ?: "1.0" }.getOrDefault("1.0")
            InstalledAppSummary(pkg, label, ver)
        }.distinctBy { it.packageName }.sortedBy { it.appName.lowercase() }
    }

    // --- BridgeCommandDispatcher Implementation ---

    override suspend fun handleInstallApkBase64(
        base64Data: String?,
        splitsBase64: List<String>?,
        packageName: String?,
        autoLaunch: Boolean,
        sourceIde: String
    ): JSONObject {
        val allB64 = mutableListOf<String>()
        if (!base64Data.isNullOrBlank()) allB64.add(base64Data)
        if (!splitsBase64.isNullOrEmpty()) allB64.addAll(splitsBase64)

        if (allB64.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Missing apk_data or splits payload")
        }

        val transferId = UUID.randomUUID().toString()
        val dir = File(context.cacheDir, "apks/$transferId").apply { mkdirs() }
        val files = allB64.mapIndexedNotNull { idx, b64 ->
            runCatching {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                File(dir, "split_$idx.apk").also { FileOutputStream(it).use { out -> out.write(bytes) } }
            }.getOrNull()
        }
        if (files.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Failed to decode Base64 APK bytes")
        }

        handleIncomingApkFiles(transferId, files, packageName, autoLaunch, sourceIde)
        return JSONObject().apply {
            put("ok", true)
            put("transfer_id", transferId)
            put("status", "awaiting_user_confirmation")
            put("splits", files.size)
        }
    }

    private fun currentCrashCount(): Int {
        return telemetryEngine.logs.value.count { it.channel == LogChannel.CRASH }
    }

    private suspend fun withActionDiff(
        includeDiff: Boolean = true,
        settleMs: Long = 350L,
        block: suspend () -> JSONObject
    ): JSONObject {
        if (!includeDiff) return block()
        val acc = DroidBridgeAccessibilityService.instance.value
        val preSeq = AppBehaviorEventBus.currentSeq()
        val preCrashes = currentCrashCount()
        val before = acc?.captureUiFingerprint(preCrashes)

        val result = block()
        if (!result.optBoolean("ok", true)) return result

        val clampedSettle = settleMs.coerceIn(120L, 1200L)
        val waitStart = System.currentTimeMillis()
        delay(minOf(200L, clampedSettle))
        while (System.currentTimeMillis() - waitStart < clampedSettle) {
            if (System.currentTimeMillis() - AppBehaviorEventBus.lastUiMutationMs >= 160L) break
            delay(60L)
        }
        val actualSettle = System.currentTimeMillis() - waitStart
        val postCrashes = currentCrashCount()
        val after = acc?.captureUiFingerprint(postCrashes)
        val events = AppBehaviorEventBus.query(sinceSeq = preSeq, limit = 16)
        val diff = UiLayoutAuditor.computeStateDiff(
            before = before,
            after = after,
            eventsTriggered = events,
            newCrashCount = (postCrashes - preCrashes).coerceAtLeast(0),
            settleMs = actualSettle
        )
        result.put("state_diff", diff)
        return result
    }

    override suspend fun handleLaunchApp(packageName: String): JSONObject {
        if (packageName.isBlank()) return JSONObject().put("ok", false).put("error", "package_name required")
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return JSONObject().put("ok", false).put("error", "No launchable activity for $packageName")
        return withActionDiff(includeDiff = true, settleMs = 650L) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            JSONObject().put("ok", true).put("package_name", packageName).put("action", "launched")
        }
    }

    override suspend fun handleStopApp(packageName: String): JSONObject {
        if (packageName.isBlank()) return JSONObject().put("ok", false).put("error", "package_name required")
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        runCatching { am.killBackgroundProcesses(packageName) }
        val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(settingsIntent) }
        return JSONObject().apply {
            put("ok", true)
            put("package_name", packageName)
            put("action", "killed_background_and_opened_app_info")
            put("note", "Android restricts non-root force-stop; App Info opened for immediate stop confirmation.")
        }
    }

    override suspend fun handleClearData(packageName: String): JSONObject {
        if (packageName.isBlank()) return JSONObject().put("ok", false).put("error", "package_name required")
        if (packageName == context.packageName) {
            context.cacheDir.deleteRecursively()
            return JSONObject().put("ok", true).put("package_name", packageName).put("action", "cleared_cache")
        }
        val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(settingsIntent) }
        return JSONObject().apply {
            put("ok", true)
            put("package_name", packageName)
            put("action", "opened_storage_settings")
            put("note", "Android isolates third-party app storage; App Info opened for storage clear.")
        }
    }

    override suspend fun handleScreenshot(): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
        val b64 = acc?.takeAccessibilityScreenshotBase64()
            ?: ScreenCaptureService.instance?.captureSingleScreenshotBase64()

        return if (b64 != null) {
            _lastScreenshotBase64.value = b64
            val obj = JSONObject().apply {
                put("ok", true)
                put("format", "jpeg")
                put("image_base64", b64)
            }
            broadcastBoth(ProtocolTypes.SCREENSHOT_DATA, obj)
            obj
        } else {
            JSONObject().apply {
                put("ok", false)
                put("error", "Enable AccessibilityService or Screen Capture in Guided Setup to capture screenshots.")
            }
        }
    }

    override suspend fun handleRecordScreen(action: String, durationSec: Int): JSONObject {
        val captureService = ScreenCaptureService.instance
            ?: return JSONObject().put("ok", false).put("error", "Grant Screen Capture permission in Guided Setup first.")

        return if (action.equals("stop", ignoreCase = true)) {
            recordingTimerJob?.cancel()
            val file = captureService.stopRecording()
            val result = JSONObject().apply {
                put("ok", file != null)
                put("status", "stopped")
                put("file_path", file?.absolutePath ?: "")
                put("size_bytes", file?.length() ?: 0L)
            }
            broadcastBoth(ProtocolTypes.SCREEN_RECORD, result)
            result
        } else {
            val res = captureService.startRecording()
            if (res.isSuccess) {
                val clampedSec = durationSec.coerceIn(3, 120)
                recordingTimerJob?.cancel()
                recordingTimerJob = scope.launch {
                    delay(clampedSec * 1000L)
                    if (MediaProjectionHolder.isRecording.value) {
                        handleRecordScreen("stop", 0)
                    }
                }
                val startedObj = JSONObject().apply {
                    put("ok", true)
                    put("status", "recording")
                    put("duration_sec", clampedSec)
                    put("file_path", res.getOrNull()?.absolutePath ?: "")
                }
                broadcastBoth(ProtocolTypes.SCREEN_RECORD, startedObj)
                startedObj
            } else {
                JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Could not start recording")
            }
        }
    }

    override suspend fun handleStreamScreen(
        action: String,
        fps: Int,
        quality: Int,
        maxWidth: Int
    ): JSONObject {
        val captureService = ScreenCaptureService.instance
            ?: return JSONObject().put("ok", false).put("error", "Grant Screen Capture permission in Guided Setup first.")

        return if (action.equals("stop", ignoreCase = true)) {
            captureService.stopScreenStream()
            val obj = JSONObject().apply {
                put("ok", true)
                put("streaming", false)
            }
            broadcastBoth(ProtocolTypes.STREAM_STATUS, obj)
            obj
        } else {
            val res = captureService.startScreenStream(
                fps = fps,
                quality = quality,
                maxWidth = maxWidth
            ) { dbsfFrame ->
                embeddedServer.broadcastBinary(dbsfFrame)
                if (outboundClient.connectionState.value == OutboundConnectionState.CONNECTED) {
                    outboundClient.sendBinary(dbsfFrame)
                }
            }
            if (res.isSuccess) {
                val (w, h) = res.getOrThrow()
                val obj = JSONObject().apply {
                    put("ok", true)
                    put("streaming", true)
                    put("format", "dbsf_jpeg")
                    put("width", w)
                    put("height", h)
                    put("fps", fps.coerceIn(2, 30))
                }
                broadcastBoth(ProtocolTypes.STREAM_STATUS, obj)
                obj
            } else {
                JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Failed to start stream")
            }
        }
    }

    override suspend fun handleInjectTap(x: Float, y: Float, normalized: Boolean): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = true, settleMs = 320L) {
            val ok = acc.injectTap(x, y, normalized)
            JSONObject().put("ok", ok).put("x", x).put("y", y).put("normalized", normalized)
        }
    }

    override suspend fun handleInjectSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        normalized: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = true, settleMs = 320L) {
            val ok = acc.injectSwipe(x1, y1, x2, y2, durationMs, normalized)
            JSONObject().apply {
                put("ok", ok)
                put("x1", x1)
                put("y1", y1)
                put("x2", x2)
                put("y2", y2)
                put("duration_ms", durationMs)
                put("normalized", normalized)
            }
        }
    }

    override suspend fun handleInjectLongPress(
        x: Float,
        y: Float,
        durationMs: Long,
        normalized: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = true, settleMs = 350L) {
            val ok = acc.injectLongPress(x, y, durationMs, normalized)
            JSONObject().put("ok", ok).put("x", x).put("y", y).put("normalized", normalized)
        }
    }

    override suspend fun handleInjectText(text: String): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = true, settleMs = 260L) {
            val ok = acc.injectText(text)
            JSONObject().put("ok", ok).put("length", text.length)
        }
    }

    override suspend fun handlePressKey(key: String): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = true, settleMs = 340L) {
            val ok = acc.pressGlobalKey(key)
            JSONObject().put("ok", ok).put("key", key.uppercase())
        }
    }

    override suspend fun handleHotUiPatch(payload: JSONObject, sourceIde: String): JSONObject {
        val startNs = System.nanoTime()
        val treeObj = payload.optJSONObject("tree")
            ?: payload.optString("tree").takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return JSONObject().put("ok", false).put("error", "Missing or invalid declarative 'tree' JSON")

        val stateObj = payload.optJSONObject("state")
            ?: payload.optString("state").takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
        val themeObj = payload.optJSONObject("theme")
            ?: payload.optString("theme").takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }

        val prev = _stageRenderState.value
        val nextRev = prev.revision + 1
        val title = payload.optString("title").takeIf { it.isNotBlank() } ?: prev.title
        val framework = payload.optString("framework").takeIf { it.isNotBlank() } ?: "compose_json"
        val mergedStateJson = stateObj?.toString() ?: prev.stateJson
        val mergedThemeJson = themeObj?.toString() ?: prev.themeJson
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

        _stageRenderState.value = StageRenderState(
            revision = nextRev,
            title = title,
            treeJson = treeObj.toString(),
            stateJson = mergedStateJson,
            themeJson = mergedThemeJson,
            renderTimeMs = elapsedMs,
            sourceIde = sourceIde,
            framework = framework,
            updatedAtMs = System.currentTimeMillis(),
            lastEventSummary = "Rendered rev #$nextRev from $sourceIde (${elapsedMs}ms)"
        )

        if (payload.optBoolean("focus_stage", false)) {
            _stageFocusTrigger.value = _stageFocusTrigger.value + 1
        }

        telemetryEngine.recordExternalLog(
            UnifiedLogEvent(
                channel = LogChannel.AGENT,
                level = LogLevel.INFO,
                tag = "LiveStage",
                processName = sourceIde,
                message = "Patched Live Stage rev #$nextRev '$title' in ${elapsedMs}ms"
            ),
            hasAnyActiveConnection()
        )

        return JSONObject().apply {
            put("ok", true)
            put("revision", nextRev)
            put("title", title)
            put("render_time_ms", elapsedMs)
        }
    }

    override suspend fun handleHotReload(framework: String, devServerUrl: String?): JSONObject {
        val normFw = framework.trim().lowercase()
        val settings = repository.settings.first()
        val targetUrl = devServerUrl?.takeIf { it.isNotBlank() } ?: when {
            normFw.contains("react") || normFw == "metro" -> "http://127.0.0.1:8081/reload"
            settings.backendDebugUrl.isNotBlank() -> settings.backendDebugUrl
            else -> ""
        }

        var httpCode = -1
        var httpNote = "Dispatched reload notification to connected listeners"

        if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
            val callRes = runCatching {
                val req = Request.Builder()
                    .url(targetUrl)
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
                reloadHttpClient.newCall(req).execute().use { resp ->
                    httpCode = resp.code
                    httpNote = "HTTP ${resp.code} from $targetUrl"
                }
            }
            if (callRes.isFailure) {
                httpNote = "Dev server unreachable at $targetUrl (${callRes.exceptionOrNull()?.message}); emitted WS reload signal"
            }
        }

        val eventPayload = JSONObject().apply {
            put("framework", framework)
            put("dev_server_url", targetUrl)
            put("http_status", httpCode)
            put("timestamp", System.currentTimeMillis())
        }
        broadcastBoth(ProtocolTypes.HOT_RELOAD_TRIGGER, eventPayload)

        telemetryEngine.recordExternalLog(
            UnifiedLogEvent(
                channel = LogChannel.BACKEND,
                level = if (httpCode in 200..299 || targetUrl.isBlank()) LogLevel.INFO else LogLevel.WARN,
                tag = "HotReload",
                processName = framework,
                message = "$framework reload -> $httpNote"
            ),
            hasAnyActiveConnection()
        )

        return JSONObject().apply {
            put("ok", true)
            put("framework", framework)
            put("target_url", targetUrl)
            put("http_status", httpCode)
            put("note", httpNote)
        }
    }

    override suspend fun handleGetStageState(): JSONObject {
        val st = _stageRenderState.value
        return JSONObject().apply {
            put("ok", true)
            put("revision", st.revision)
            put("title", st.title)
            put("framework", st.framework)
            put("render_time_ms", st.renderTimeMs)
            put("source_ide", st.sourceIde)
            put("updated_at_ms", st.updatedAtMs)
            put("tree", runCatching { JSONObject(st.treeJson) }.getOrNull() ?: JSONObject.NULL)
            put("state", runCatching { JSONObject(st.stateJson) }.getOrDefault(JSONObject()))
            put("theme", runCatching { JSONObject(st.themeJson) }.getOrDefault(JSONObject()))
        }
    }

    fun onStageWidgetInteraction(
        componentId: String,
        action: String,
        stateKey: String? = null,
        value: Any? = null
    ) {
        val cur = _stageRenderState.value
        val updatedStateJson = if (!stateKey.isNullOrBlank()) {
            val stateObj = runCatching { JSONObject(cur.stateJson) }.getOrDefault(JSONObject())
            stateObj.put(stateKey, value ?: JSONObject.NULL)
            stateObj.toString()
        } else {
            cur.stateJson
        }

        val summary = "$action on '$componentId'" + if (value != null) " -> $value" else ""
        _stageRenderState.value = cur.copy(
            stateJson = updatedStateJson,
            lastEventSummary = summary
        )

        val payload = JSONObject().apply {
            put("component_id", componentId)
            put("action", action)
            if (stateKey != null) put("state_key", stateKey)
            if (value != null) put("value", value)
            put("revision", cur.revision)
            put("state", runCatching { JSONObject(updatedStateJson) }.getOrDefault(JSONObject()))
            put("timestamp", System.currentTimeMillis())
        }
        broadcastBoth(ProtocolTypes.STAGE_INTERACTION, payload)

        telemetryEngine.recordExternalLog(
            UnifiedLogEvent(
                channel = LogChannel.AGENT,
                level = LogLevel.INFO,
                tag = "StageEvent",
                processName = "LiveStage",
                message = summary
            ),
            hasAnyActiveConnection()
        )
    }

    fun applyLocalStageState(state: StageRenderState) {
        _stageRenderState.value = state
    }

    fun clearStage() {
        _stageRenderState.value = StageRenderState()
    }

    override suspend fun handleRequestLogs(
        channel: String?,
        level: String?,
        tag: String?,
        limit: Int
    ): JSONObject {
        val minPriority = level?.let { LogLevel.fromCode(it).priority } ?: 0
        val filtered = telemetryEngine.logs.value.filter { evt ->
            (channel == null || evt.channel.wireName.equals(channel, ignoreCase = true)) &&
                evt.level.priority >= minPriority &&
                (tag == null || evt.tag.contains(tag, ignoreCase = true))
        }.take(limit.coerceIn(1, 500))

        val arr = JSONArray()
        filtered.forEach { evt ->
            arr.put(JSONObject().apply {
                put("timestamp", evt.timestampMs)
                put("channel", evt.channel.wireName)
                put("level", evt.level.code)
                put("tag", evt.tag)
                put("process", evt.processName)
                put("message", evt.message)
            })
        }
        return JSONObject().apply {
            put("ok", true)
            put("count", filtered.size)
            put("logs", arr)
        }
    }

    override suspend fun handleGetDeviceInfo(): JSONObject {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val transport = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet/USB"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Cellular"
            else -> "Offline"
        }

        val dm = context.resources.displayMetrics
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val orientation = if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) "landscape" else "portrait"
        val rotationDeg = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return JSONObject().apply {
            put("ok", true)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android_version", Build.VERSION.RELEASE)
            put("api_level", Build.VERSION.SDK_INT)
            put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            put("resolution", "${dm.widthPixels}x${dm.heightPixels}")
            put("orientation", orientation)
            put("rotation_deg", rotationDeg)
            put("density_dpi", dm.densityDpi)
            put("ip_address", mdnsManager.getLocalIpAddress())
            put("network_transport", transport)
            put("battery_percent", batteryPct)
            put("is_charging", isCharging)
            put("battery_temp_c", tempC)
            put("accessibility_enabled", DroidBridgeAccessibilityService.instance.value != null)
            put("screen_capture_granted", MediaProjectionHolder.isGranted.value)
            put("system_logcat_granted", telemetryEngine.hasSystemLogcatPermission.value)
            put("can_install_packages", apkInstaller.canRequestPackageInstalls())
        }
    }

    override suspend fun handleGetRecentCrashes(): JSONObject {
        return handleRequestLogs(LogChannel.CRASH.wireName, null, null, 50)
    }

    override suspend fun handleGetPerfMetrics(): JSONObject {
        val snap = telemetryEngine.perfSnapshot.value
        return JSONObject().apply {
            put("ok", true)
            put("used_memory_mb", snap.usedMemoryMb)
            put("total_memory_mb", snap.totalMemoryMb)
            put("jvm_heap_mb", snap.jvmHeapMb)
            put("cpu_load_percent", snap.cpuLoadPercent)
            put("dropped_frame_percent", snap.droppedFramePercent)
            put("avg_frame_time_ms", snap.avgFrameTimeMs)
            put("network_rx_kbps", snap.networkRxKbPerSec)
            put("network_tx_kbps", snap.networkTxKbPerSec)
        }
    }

    override suspend fun handleInspectUiTree(
        maxNodes: Int,
        includeAllWindows: Boolean,
        includeNonInteractive: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.inspectUiTree(maxNodes.coerceIn(20, 350), includeAllWindows, includeNonInteractive)
    }

    override suspend fun handleAuditUiLayout(includeAllWindows: Boolean): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.auditUiLayout(includeAllWindows)
    }

    override suspend fun handleGetAppState(): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
        val crashCount = currentCrashCount()
        return acc?.getAppStateSummary(crashCount) ?: JSONObject().apply {
            put("ok", true)
            put("accessibility_enabled", false)
            put("package_name", AppBehaviorEventBus.activePackageName)
            put("active_window", AppBehaviorEventBus.activeWindowClass)
            put("latest_event_seq", AppBehaviorEventBus.currentSeq())
            put("crash_count", crashCount)
            put("recent_custom_events", AppBehaviorEventBus.toJsonArray(AppBehaviorEventBus.recentByCategory("custom_app_event", 8)))
        }
    }

    override suspend fun handleGetAppEvents(
        sinceSeq: Long,
        category: String?,
        packageName: String?,
        limit: Int
    ): JSONObject {
        val events = AppBehaviorEventBus.query(sinceSeq, category, packageName, limit)
        return JSONObject().apply {
            put("ok", true)
            put("latest_seq", AppBehaviorEventBus.currentSeq())
            put("count", events.size)
            put("events", AppBehaviorEventBus.toJsonArray(events))
        }
    }

    override suspend fun handleWaitForAppEvent(
        category: String?,
        queryText: String?,
        packageName: String?,
        sinceSeq: Long?,
        timeoutMs: Long
    ): JSONObject {
        return AppBehaviorEventBus.waitForEvent(
            category = category,
            queryText = queryText,
            packageName = packageName,
            sinceSeq = sinceSeq ?: AppBehaviorEventBus.currentSeq(),
            timeoutMs = timeoutMs
        )
    }

    override suspend fun handleGetStatusSnapshot(): JSONObject {
        val settings = repository.settings.first()
        val deviceInfo = handleGetDeviceInfo()
        val latestRec = ScreenCaptureService.instance?.getLatestRecordingFile()
        return deviceInfo.apply {
            put("app_package", context.packageName)
            put("ws_port", embeddedServer.boundWsPort.value)
            put("http_mcp_port", embeddedServer.boundHttpPort.value)
            put("tls_active", embeddedServer.tlsActive.value)
            put("usb_loopback_trusted", settings.trustUsbLoopback)
            put("is_streaming", MediaProjectionHolder.isStreaming.value)
            put("stream_fps", MediaProjectionHolder.streamFps.value)
            put("is_recording", MediaProjectionHolder.isRecording.value)
            put("last_recording_available", latestRec != null)
            put("last_recording_name", latestRec?.name ?: "")
            put("last_recording_size_bytes", latestRec?.length() ?: 0L)
            put("active_sessions", embeddedServer.inboundSessions.value.size)
            put("active_app_package", AppBehaviorEventBus.activePackageName)
            put("active_window_class", AppBehaviorEventBus.activeWindowClass)
            put("latest_event_seq", AppBehaviorEventBus.currentSeq())
            put("custom_event_broadcast_action", ACTION_CUSTOM_APP_EVENT)
        }
    }

    override suspend fun handleGetClipboard(): JSONObject = withContext(Dispatchers.Main) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@withContext JSONObject().put("ok", false).put("error", "ClipboardManager unavailable")
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        JSONObject().apply {
            put("ok", true)
            put("text", text)
            put("length", text.length)
        }
    }

    override suspend fun handleSetClipboard(text: String): JSONObject = withContext(Dispatchers.Main) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@withContext JSONObject().put("ok", false).put("error", "ClipboardManager unavailable")
        cm.setPrimaryClip(ClipData.newPlainText("DroidBridge", text))
        JSONObject().apply {
            put("ok", true)
            put("length", text.length)
        }
    }

    override suspend fun handleTapText(
        query: String?,
        viewId: String?,
        exact: Boolean,
        timeoutMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff) {
            acc.tapByText(query, viewId, exact, timeoutMs)
        }
    }

    override suspend fun handleTapNode(
        nodeId: String?,
        query: String?,
        viewId: String?,
        hint: String?,
        className: String?,
        exact: Boolean,
        nth: Int,
        timeoutMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff) {
            acc.tapElement(nodeId, query, viewId, hint, className, exact, nth, timeoutMs)
        }
    }

    override suspend fun handleDoubleTapElement(
        nodeId: String?,
        query: String?,
        viewId: String?,
        exact: Boolean,
        nth: Int,
        timeoutMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff) {
            acc.doubleTapElement(nodeId, query, viewId, exact, nth, timeoutMs)
        }
    }

    override suspend fun handleLongPressElement(
        nodeId: String?,
        query: String?,
        viewId: String?,
        exact: Boolean,
        nth: Int,
        durationMs: Long,
        timeoutMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff) {
            acc.longPressElement(nodeId, query, viewId, exact, nth, durationMs, timeoutMs)
        }
    }

    override suspend fun handleDragAndDrop(
        fromNodeId: String?,
        fromQuery: String?,
        toNodeId: String?,
        toQuery: String?,
        x1: Float?,
        y1: Float?,
        x2: Float?,
        y2: Float?,
        durationMs: Long,
        normalized: Boolean,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff) {
            acc.dragAndDrop(fromNodeId, fromQuery, toNodeId, toQuery, x1, y1, x2, y2, durationMs, normalized)
        }
    }

    override suspend fun handleTypeIntoField(
        nodeId: String?,
        query: String?,
        viewId: String?,
        hint: String?,
        text: String,
        clearFirst: Boolean,
        submit: Boolean,
        exact: Boolean,
        timeoutMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff, settleMs = if (submit) 450L else 280L) {
            acc.typeIntoField(nodeId, query, viewId, hint, text, clearFirst, submit, exact, timeoutMs)
        }
    }

    override suspend fun handleScrollAction(
        direction: String,
        nodeId: String?,
        distanceRatio: Float,
        durationMs: Long,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff, settleMs = 240L) {
            acc.scrollAction(direction, nodeId, distanceRatio, durationMs)
        }
    }

    override suspend fun handleWaitForElement(
        query: String?,
        viewId: String?,
        exact: Boolean,
        timeoutMs: Long
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.waitForElement(query, viewId, exact, timeoutMs)
    }

    override suspend fun handleWaitForIdle(quietMs: Long, timeoutMs: Long): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.waitForIdle(quietMs, timeoutMs)
    }

    override suspend fun handleWaitUntilGone(
        query: String?,
        viewId: String?,
        exact: Boolean,
        timeoutMs: Long
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.waitUntilGone(query, viewId, exact, timeoutMs)
    }

    override suspend fun handleScrollToText(
        query: String,
        direction: String,
        maxSwipes: Int,
        includeDiff: Boolean
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return withActionDiff(includeDiff = includeDiff, settleMs = 220L) {
            acc.scrollToText(query, direction, maxSwipes)
        }
    }

    override suspend fun handleAssertElementState(
        nodeId: String?,
        query: String?,
        viewId: String?,
        hint: String?,
        exact: Boolean,
        expectedVisible: Boolean,
        expectedText: String?,
        expectedEnabled: Boolean?,
        expectedChecked: Boolean?,
        expectedSelected: Boolean?,
        expectedFocused: Boolean?,
        expectedError: String?,
        timeoutMs: Long
    ): JSONObject {
        val acc = DroidBridgeAccessibilityService.instance.value
            ?: return JSONObject().put("ok", false).put("error", "AccessibilityService not enabled")
        return acc.assertElementState(
            nodeId = nodeId,
            query = query,
            viewId = viewId,
            hint = hint,
            exact = exact,
            expectedVisible = expectedVisible,
            expectedText = expectedText,
            expectedEnabled = expectedEnabled,
            expectedChecked = expectedChecked,
            expectedSelected = expectedSelected,
            expectedFocused = expectedFocused,
            expectedError = expectedError,
            timeoutMs = timeoutMs
        )
    }

    override suspend fun handleOpenDeepLink(
        uri: String,
        packageName: String?,
        includeDiff: Boolean
    ): JSONObject {
        val trimmed = uri.trim()
        if (trimmed.isEmpty()) return JSONObject().put("ok", false).put("error", "uri is required")
        return withActionDiff(includeDiff = includeDiff, settleMs = 600L) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!packageName.isNullOrBlank()) setPackage(packageName)
            }
            val startedOk = runCatching { context.startActivity(intent); true }.getOrElse { false }
            if (startedOk) {
                JSONObject().put("ok", true).put("uri", trimmed).put("package_name", packageName.orEmpty())
            } else {
                JSONObject().put("ok", false).put("error", "No activity found to handle deep link '$trimmed'")
            }
        }
    }

    override suspend fun handleSendAppBroadcast(
        action: String,
        packageName: String?,
        extras: JSONObject?
    ): JSONObject {
        val trimmed = action.trim()
        if (trimmed.isEmpty()) return JSONObject().put("ok", false).put("error", "action is required")
        val intent = Intent(trimmed).apply {
            if (!packageName.isNullOrBlank()) setPackage(packageName)
            extras?.keys()?.forEach { key ->
                when (val v = extras.opt(key)) {
                    is Boolean -> putExtra(key, v)
                    is Int -> putExtra(key, v)
                    is Long -> putExtra(key, v)
                    is Double -> putExtra(key, v)
                    is String -> putExtra(key, v)
                    else -> if (v != null && v != JSONObject.NULL) putExtra(key, v.toString())
                }
            }
        }
        val sent = runCatching { context.sendBroadcast(intent); true }.getOrElse { false }
        return JSONObject().apply {
            put("ok", sent)
            put("action", trimmed)
            if (!packageName.isNullOrBlank()) put("package_name", packageName)
        }
    }

    override suspend fun handleIngestCustomAppEvent(payload: JSONObject, source: String): JSONObject {
        val eventName = payload.optString("event_name").ifBlank { payload.optString("name", "custom_event") }
        val pkg = payload.optString("package_name").ifBlank { AppBehaviorEventBus.activePackageName }
        val screen = payload.optString("screen", "")
        val summary = payload.optString("summary").ifBlank {
            payload.optString("message").ifBlank { "$eventName ($source)" }
        }
        val details = JSONObject().apply {
            put("event_name", eventName)
            put("source", source)
            if (screen.isNotBlank()) put("screen", screen)
            payload.optString("correlation_id").takeIf { it.isNotBlank() }?.let { put("correlation_id", it) }
            payload.optJSONObject("state")?.let { put("state", it) }
            payload.optJSONObject("data")?.let { put("data", it) }
        }
        val recorded = AppBehaviorEventBus.record(
            category = "custom_app_event",
            packageName = pkg,
            className = screen,
            summary = summary.take(240),
            details = details
        )
        return JSONObject().apply {
            put("ok", true)
            put("seq", recorded?.seq ?: AppBehaviorEventBus.currentSeq())
        }
    }

    suspend fun runInspectorTool(toolName: String, argumentsJson: String): String {
        val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        val req = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            put("params", JSONObject().apply {
                put("name", toolName)
                put("arguments", args)
            })
        }
        return mcpHandler.handleJsonRpc(req.toString())
    }

    private fun emitLogEvent(event: UnifiedLogEvent) {
        val payload = JSONObject().apply {
            put("lines", JSONArray().put(JSONObject().apply {
                put("timestamp", event.timestampMs)
                put("channel", event.channel.wireName)
                put("level", event.level.code)
                put("tag", event.tag)
                put("process", event.processName)
                put("message", event.message)
            }))
        }
        broadcastBoth(ProtocolTypes.LOGCAT_CHUNK, payload)
    }

    private fun emitCrashEvent(event: UnifiedLogEvent) {
        val payload = JSONObject().apply {
            put("timestamp", event.timestampMs)
            put("tag", event.tag)
            put("process", event.processName)
            put("trace", event.message)
        }
        AppBehaviorEventBus.record(
            category = "crash",
            packageName = event.processName,
            className = event.tag,
            summary = "Crash in ${event.processName}: ${event.message.take(180)}",
            details = payload
        )
        broadcastBoth(ProtocolTypes.CRASH_REPORT, payload)
    }

    private fun emitPerfEvent(snapshot: PerfSnapshot) {
        val payload = JSONObject().apply {
            put("used_memory_mb", snapshot.usedMemoryMb)
            put("total_memory_mb", snapshot.totalMemoryMb)
            put("jvm_heap_mb", snapshot.jvmHeapMb)
            put("cpu_load_percent", snapshot.cpuLoadPercent)
            put("dropped_frame_percent", snapshot.droppedFramePercent)
            put("avg_frame_time_ms", snapshot.avgFrameTimeMs)
            put("network_rx_kbps", snapshot.networkRxKbPerSec)
            put("network_tx_kbps", snapshot.networkTxKbPerSec)
        }
        broadcastBoth(ProtocolTypes.PERF_METRICS, payload)
    }

    private fun broadcastBoth(type: String, payload: JSONObject) {
        embeddedServer.broadcastMessage(type, payload)
        if (outboundClient.connectionState.value == OutboundConnectionState.CONNECTED) {
            outboundClient.sendEnvelope(type, null, payload)
        }
    }

    companion object {
        const val ACTION_CUSTOM_APP_EVENT = "com.droidbridge.ACTION_APP_EVENT"
    }
}
