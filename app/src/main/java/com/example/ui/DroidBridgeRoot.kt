package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.data.preferences.ThemeMode
import com.example.protocol.UnifiedLogEvent
import com.example.ui.components.ApkInstallConfirmationSheet
import com.example.ui.components.GuidedTourOverlay
import com.example.ui.components.IdeConnectGuideSheet
import com.example.ui.components.OutboundConnectSheet
import com.example.ui.components.TourBoundsRegistry
import com.example.ui.components.TourTargetId
import com.example.ui.components.defaultTourSteps
import com.example.ui.components.tourTarget
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.DeviceInfoScreen
import com.example.ui.screens.LiveStageScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.DroidBridgeTheme
import com.example.ui.viewmodel.DroidBridgeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object BridgeRoutes {
    const val ROUTE_DASHBOARD = "dashboard"
    const val ROUTE_STAGE = "live_stage"
    const val ROUTE_LOGS = "logs"
    const val ROUTE_DEVICE = "device_info"
    const val ROUTE_SETTINGS = "settings"
}

private data class NavDestinationItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
fun DroidBridgeRoot(viewModel: DroidBridgeViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pairingCode by viewModel.pairingCode.collectAsStateWithLifecycle()
    val activeSessions by viewModel.activeSessions.collectAsStateWithLifecycle()
    val pairedIdes by viewModel.pairedIdes.collectAsStateWithLifecycle()
    val deployments by viewModel.deployments.collectAsStateWithLifecycle()
    val isBridgeRunning by viewModel.isBridgeRunning.collectAsStateWithLifecycle()
    val boundWsPort by viewModel.boundWsPort.collectAsStateWithLifecycle()
    val boundHttpPort by viewModel.boundHttpPort.collectAsStateWithLifecycle()
    val tlsActive by viewModel.tlsActive.collectAsStateWithLifecycle()
    val outboundState by viewModel.outboundState.collectAsStateWithLifecycle()
    val outboundError by viewModel.outboundError.collectAsStateWithLifecycle()
    val discoveredPeers by viewModel.discoveredPeers.collectAsStateWithLifecycle()
    val isScanningPeers by viewModel.isScanningPeers.collectAsStateWithLifecycle()
    val pendingApkInstall by viewModel.pendingApkInstall.collectAsStateWithLifecycle()
    val lastScreenshotBase64 by viewModel.lastScreenshotBase64.collectAsStateWithLifecycle()
    val isRecordingScreen by viewModel.isRecordingScreen.collectAsStateWithLifecycle()
    val isStreamingScreen by viewModel.isStreamingScreen.collectAsStateWithLifecycle()
    val streamFps by viewModel.streamFps.collectAsStateWithLifecycle()
    val stageState by viewModel.stageState.collectAsStateWithLifecycle()
    val stageFocusTrigger by viewModel.stageFocusTrigger.collectAsStateWithLifecycle()
    val readiness by viewModel.readiness.collectAsStateWithLifecycle()
    val deviceTelemetry by viewModel.deviceTelemetry.collectAsStateWithLifecycle()
    val launchableApps by viewModel.launchableApps.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val bufferedOfflineCount by viewModel.bufferedOfflineCount.collectAsStateWithLifecycle()
    val perfSnapshot by viewModel.perfSnapshot.collectAsStateWithLifecycle()
    val inspectorOutput by viewModel.inspectorOutput.collectAsStateWithLifecycle()
    val bannerMessage by viewModel.statusBannerMessage.collectAsStateWithLifecycle()
    val isTourVisible by viewModel.isTourVisible.collectAsStateWithLifecycle()
    val selfCheckOutput by viewModel.selfCheckOutput.collectAsStateWithLifecycle()
    val logsFocusTrigger by viewModel.logsFocusTrigger.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val dashboardListState = rememberLazyListState()
    val tourRegistry = remember { TourBoundsRegistry() }
    var tourStepIndex by remember { mutableIntStateOf(0) }
    var showOutboundSheet by remember { mutableStateOf(false) }
    var showIdeGuideSheet by remember { mutableStateOf(false) }
    var pendingExportLogs by remember { mutableStateOf<List<UnifiedLogEvent>>(emptyList()) }

    val samplePrompt = remember(
        deviceTelemetry.localIp,
        boundWsPort,
        boundHttpPort,
        tlsActive,
        pairingCode.code,
        settings.frameworkPreset,
        settings.monitoredTargetPackage
    ) {
        viewModel.buildLiveAgentPrompt()
    }
    val usbSetupCommand = remember(boundWsPort, boundHttpPort) {
        viewModel.buildUsbQuickSetupCommand()
    }

    val useDarkTheme = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    // Re-evaluate permissions/services whenever user returns from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshReadinessAndDevice()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(bannerMessage) {
        bannerMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBannerMessage()
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshReadinessAndDevice()
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onMediaProjectionResult(result.resultCode, result.data)
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importLocalApk(it) }
    }

    val exportLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-ndjson")
    ) { uri ->
        uri?.let {
            viewModel.exportLogsToUri(it, pendingExportLogs)
            coroutineScope.launch { snackbarHostState.showSnackbar("Logs exported") }
        }
    }

    val requestNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val openUnknownApps: () -> Unit = {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        runCatching { context.startActivity(intent) }
    }

    val openAccessibility: () -> Unit = {
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    val requestMediaProjection: () -> Unit = {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    val showToast: (String) -> Unit = { msg ->
        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val navItems = remember {
        listOf(
            NavDestinationItem(
                BridgeRoutes.ROUTE_DASHBOARD,
                R.string.nav_dashboard,
                Icons.Filled.Dashboard,
                Icons.Outlined.Dashboard,
                "nav_dashboard_tab"
            ),
            NavDestinationItem(
                BridgeRoutes.ROUTE_STAGE,
                R.string.nav_stage,
                Icons.Filled.Layers,
                Icons.Outlined.Layers,
                "nav_stage_tab"
            ),
            NavDestinationItem(
                BridgeRoutes.ROUTE_LOGS,
                R.string.nav_logs,
                Icons.Filled.Terminal,
                Icons.Outlined.Terminal,
                "nav_logs_tab"
            ),
            NavDestinationItem(
                BridgeRoutes.ROUTE_DEVICE,
                R.string.nav_device,
                Icons.Filled.Devices,
                Icons.Outlined.Devices,
                "nav_device_tab"
            ),
            NavDestinationItem(
                BridgeRoutes.ROUTE_SETTINGS,
                R.string.nav_settings,
                Icons.Filled.Settings,
                Icons.Outlined.Settings,
                "nav_settings_tab"
            )
        )
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: BridgeRoutes.ROUTE_DASHBOARD

    val sharePrompt: (String) -> Unit = { promptText ->
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "DroidBridge IDE Agent Connection Prompt")
            putExtra(Intent.EXTRA_TEXT, promptText)
        }
        runCatching {
            context.startActivity(Intent.createChooser(sendIntent, "Send Prompt to IDE / Notes"))
        }
    }

    // Keep Dashboard visible & auto-scroll target into view during interactive spotlight tour
    LaunchedEffect(isTourVisible, tourStepIndex) {
        if (isTourVisible) {
            if (currentRoute != BridgeRoutes.ROUTE_DASHBOARD) {
                navController.navigate(BridgeRoutes.ROUTE_DASHBOARD) {
                    launchSingleTop = true
                }
                delay(120L)
            }
            val listIdx = defaultTourSteps.getOrNull(tourStepIndex)?.dashboardListIndex
            if (listIdx != null) {
                runCatching { dashboardListState.animateScrollToItem(listIdx) }
            }
        }
    }

    // Automatically jump to Live Stage when an IDE patch sets focus_stage=true
    LaunchedEffect(stageFocusTrigger) {
        if (stageFocusTrigger > 0 && currentRoute != BridgeRoutes.ROUTE_STAGE) {
            navController.navigate(BridgeRoutes.ROUTE_STAGE) {
                popUpTo(navController.graph.startDestinationId) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    // Automatically jump to Logs when user taps App Logs on the Home cockpit
    LaunchedEffect(logsFocusTrigger) {
        if (logsFocusTrigger > 0 && currentRoute != BridgeRoutes.ROUTE_LOGS) {
            navController.navigate(BridgeRoutes.ROUTE_LOGS) {
                popUpTo(navController.graph.startDestinationId) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    DroidBridgeTheme(
        darkTheme = useDarkTheme,
        dynamicColor = settings.dynamicColor
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.tourTarget(tourRegistry, TourTargetId.NAV_TABS)
                        ) {
                            navItems.forEach { item ->
                                val selected = currentRoute == item.route
                                val label = stringResource(item.labelRes)
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(item.route) {
                                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag(item.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(
                            modifier = Modifier
                                .fillMaxHeight()
                                .tourTarget(tourRegistry, TourTargetId.NAV_TABS),
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            navItems.forEach { item ->
                                val selected = currentRoute == item.route
                                val label = stringResource(item.labelRes)
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(item.route) {
                                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag(item.testTag)
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = BridgeRoutes.ROUTE_DASHBOARD,
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = 840.dp)
                        ) {
                            composable(BridgeRoutes.ROUTE_DASHBOARD) {
                                DashboardScreen(
                                    isBridgeRunning = isBridgeRunning,
                                    tlsActive = tlsActive,
                                    trustUsbLoopback = settings.trustUsbLoopback,
                                    usbSetupCommand = usbSetupCommand,
                                    localIp = deviceTelemetry.localIp,
                                    wsPort = boundWsPort,
                                    httpMcpPort = boundHttpPort,
                                    pairingCode = pairingCode,
                                    activeSessions = activeSessions,
                                    outboundState = outboundState,
                                    outboundError = outboundError,
                                    readiness = readiness,
                                    packageName = context.packageName,
                                    deployments = deployments,
                                    launchableApps = launchableApps,
                                    lastScreenshotBase64 = lastScreenshotBase64,
                                    isRecordingScreen = isRecordingScreen,
                                    isStreamingScreen = isStreamingScreen,
                                    streamFps = streamFps,
                                    frameworkPreset = settings.frameworkPreset,
                                    targetPackage = settings.monitoredTargetPackage,
                                    samplePrompt = samplePrompt,
                                    listState = dashboardListState,
                                    tourRegistry = tourRegistry,
                                    onToggleBridge = { viewModel.toggleBridgeServer() },
                                    onRotatePairingCode = { viewModel.rotatePairingCode() },
                                    onOpenOutboundConnect = {
                                        viewModel.startDiscovery()
                                        showOutboundSheet = true
                                    },
                                    onDisconnectOutbound = { viewModel.disconnectOutbound() },
                                    onPickLocalApk = {
                                        apkPickerLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                                    },
                                    onTakeScreenshot = { viewModel.takeScreenshotNow() },
                                    onToggleRecording = { viewModel.toggleScreenRecording() },
                                    onToggleScreenStream = {
                                        if (readiness.screenCaptureGranted) {
                                            viewModel.toggleScreenStream()
                                        } else {
                                            requestMediaProjection()
                                        }
                                    },
                                    onOpenLiveStage = {
                                        navController.navigate(BridgeRoutes.ROUTE_STAGE) {
                                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    onEmitAgentLog = { viewModel.emitTestAgentLog() },
                                    onLaunchApp = { viewModel.launchApp(it) },
                                    onStopApp = { viewModel.stopApp(it) },
                                    onClearData = { viewModel.clearAppData(it) },
                                    onInspectAppLogs = { viewModel.inspectTargetAppLogs(it) },
                                    onRequestNotifications = requestNotifications,
                                    onOpenUnknownApps = openUnknownApps,
                                    onOpenAccessibility = openAccessibility,
                                    onRequestMediaProjection = requestMediaProjection,
                                    onSelectFramework = { viewModel.setFrameworkPreset(it) },
                                    onTargetPackageChange = { viewModel.setMonitoredTargetPackage(it) },
                                    onOpenIdeGuide = { showIdeGuideSheet = true },
                                    onReplayTour = {
                                        tourStepIndex = 0
                                        viewModel.replayTour()
                                    },
                                    onSharePrompt = sharePrompt,
                                    onCopyFeedback = showToast
                                )
                            }

                            composable(BridgeRoutes.ROUTE_STAGE) {
                                LiveStageScreen(
                                    stageState = stageState,
                                    frameworkPreset = settings.frameworkPreset,
                                    localIp = deviceTelemetry.localIp,
                                    httpMcpPort = boundHttpPort,
                                    isStreamingScreen = isStreamingScreen,
                                    streamFps = streamFps,
                                    screenCaptureGranted = readiness.screenCaptureGranted,
                                    onToggleScreenStream = { viewModel.toggleScreenStream() },
                                    onRequestMediaProjection = requestMediaProjection,
                                    onTriggerHotReload = { viewModel.triggerHotReload() },
                                    onLoadSampleTemplate = { viewModel.loadStageTemplate(it) },
                                    onClearStage = { viewModel.clearStage() },
                                    onStageInteraction = { id, act, key, valObj ->
                                        viewModel.onStageInteraction(id, act, key, valObj)
                                    },
                                    onCopyFeedback = showToast
                                )
                            }

                            composable(BridgeRoutes.ROUTE_LOGS) {
                                LogsScreen(
                                    logs = logs,
                                    bufferedOfflineCount = bufferedOfflineCount,
                                    frameworkPreset = settings.frameworkPreset,
                                    targetPackage = settings.monitoredTargetPackage,
                                    logsFocusTrigger = logsFocusTrigger,
                                    onSelectFramework = { viewModel.setFrameworkPreset(it) },
                                    onReplayBuffered = { viewModel.replayBufferedLogs() },
                                    onExportLogs = { filtered ->
                                        pendingExportLogs = filtered
                                        exportLogsLauncher.launch("droidbridge_logs_${System.currentTimeMillis()}.jsonl")
                                    },
                                    onClearLogs = { viewModel.clearAllLogs() },
                                    onCopiedFeedback = showToast
                                )
                            }

                            composable(BridgeRoutes.ROUTE_DEVICE) {
                                DeviceInfoScreen(
                                    device = deviceTelemetry,
                                    perf = perfSnapshot,
                                    launchableApps = launchableApps,
                                    onLaunchApp = { viewModel.launchApp(it) },
                                    onStopApp = { viewModel.stopApp(it) },
                                    onClearData = { viewModel.clearAppData(it) }
                                )
                            }

                            composable(BridgeRoutes.ROUTE_SETTINGS) {
                                SettingsScreen(
                                    settings = settings,
                                    localIp = deviceTelemetry.localIp,
                                    pairedIdes = pairedIdes,
                                    mcpTools = remember { viewModel.getMcpToolsCatalog() },
                                    inspectorOutput = inspectorOutput,
                                    onUpdatePorts = { ws, mcp -> viewModel.updatePortsAndRestart(ws, mcp) },
                                    onSetTls = { viewModel.setTlsEnabled(it) },
                                    onSetTrustUsbLoopback = { viewModel.setTrustUsbLoopback(it) },
                                    onSetAutoStart = { viewModel.setAutoStartBridge(it) },
                                    onSetAutoLaunch = { viewModel.setAutoLaunchAfterInstall(it) },
                                    onSetPersistLogs = { viewModel.setPersistLogsToDatabase(it) },
                                    onSetMaxLogBuffer = { viewModel.setMaxLogBufferSize(it) },
                                    onSetBackendDebugUrl = { viewModel.setBackendDebugUrl(it) },
                                    onSetThemeMode = { viewModel.setThemeMode(it) },
                                    onSetDynamicColor = { viewModel.setDynamicColor(it) },
                                    onRevokePairedIde = { viewModel.revokePairedIde(it) },
                                    onExecuteMcpTool = { tool, args -> viewModel.executeInspectorTool(tool, args) },
                                    onCopyFeedback = showToast
                                )
                            }
                        }
                    }
                }
            }
        }

        pendingApkInstall?.let { pending ->
            ApkInstallConfirmationSheet(
                pending = pending,
                appIcon = viewModel.getPendingApkIcon(pending.transferId),
                defaultAutoLaunch = settings.autoLaunchAfterInstall,
                onConfirm = { autoLaunch -> viewModel.confirmPendingInstall(autoLaunch) },
                onDecline = { viewModel.dismissPendingInstall() }
            )
        }

        if (showOutboundSheet) {
            OutboundConnectSheet(
                defaultManualUrl = settings.lastManualEndpoint,
                defaultWsPort = settings.wsPort,
                discoveredPeers = discoveredPeers,
                isScanning = isScanningPeers,
                onStartScan = { viewModel.startDiscovery() },
                onStopScan = { viewModel.stopDiscovery() },
                onConnect = { url, name, flavor, mode, cred ->
                    viewModel.connectOutbound(url, name, flavor, mode, cred)
                },
                onCopyText = showToast,
                onDismiss = { showOutboundSheet = false }
            )
        }

        if (showIdeGuideSheet) {
            IdeConnectGuideSheet(
                localIp = deviceTelemetry.localIp,
                wsPort = boundWsPort,
                httpMcpPort = boundHttpPort,
                tlsEnabled = tlsActive,
                pairingCode = pairingCode.code,
                frameworkPreset = settings.frameworkPreset,
                samplePrompt = samplePrompt,
                selfCheckOutput = selfCheckOutput,
                onRunSelfCheck = { viewModel.runLocalSelfCheck() },
                onCopyPrompt = { showToast("Copied full Sample Agent Prompt") },
                onCopyFeedback = showToast,
                onDismiss = { showIdeGuideSheet = false }
            )
        }

        if (isTourVisible) {
            GuidedTourOverlay(
                steps = defaultTourSteps,
                currentStepIndex = tourStepIndex,
                registry = tourRegistry,
                onNext = {
                    if (tourStepIndex < defaultTourSteps.lastIndex) {
                        tourStepIndex++
                    } else {
                        viewModel.dismissTour()
                    }
                },
                onPrevious = {
                    if (tourStepIndex > 0) tourStepIndex--
                },
                onDismiss = {
                    viewModel.dismissTour()
                }
            )
        }
    }
}
