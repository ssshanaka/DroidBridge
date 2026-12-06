package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DeploymentRecordEntity
import com.example.data.preferences.TargetFrameworkPreset
import com.example.data.repository.PairingCodeState
import com.example.network.OutboundConnectionState
import com.example.protocol.ActiveSessionInfo
import com.example.service.InstalledAppSummary
import com.example.ui.components.AgentPromptCard
import com.example.ui.components.GuidedSetupCard
import com.example.ui.components.MonospaceEndpointRow
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.components.TourBoundsRegistry
import com.example.ui.components.TourTargetId
import com.example.ui.components.tourTarget
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OnCrimsonContainer
import com.example.ui.theme.OnEmeraldContainer
import com.example.ui.viewmodel.SetupReadiness
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    isBridgeRunning: Boolean,
    tlsActive: Boolean,
    localIp: String,
    wsPort: Int,
    httpMcpPort: Int,
    pairingCode: PairingCodeState,
    activeSessions: List<ActiveSessionInfo>,
    outboundState: OutboundConnectionState,
    outboundError: String?,
    readiness: SetupReadiness,
    packageName: String,
    deployments: List<DeploymentRecordEntity>,
    launchableApps: List<InstalledAppSummary>,
    lastScreenshotBase64: String?,
    isRecordingScreen: Boolean,
    isStreamingScreen: Boolean,
    streamFps: Int,
    frameworkPreset: TargetFrameworkPreset,
    targetPackage: String,
    samplePrompt: String,
    listState: LazyListState = rememberLazyListState(),
    tourRegistry: TourBoundsRegistry = remember { TourBoundsRegistry() },
    onToggleBridge: () -> Unit,
    onRotatePairingCode: () -> Unit,
    onOpenOutboundConnect: () -> Unit,
    onDisconnectOutbound: () -> Unit,
    onPickLocalApk: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleRecording: () -> Unit,
    onToggleScreenStream: () -> Unit,
    onOpenLiveStage: () -> Unit,
    onEmitAgentLog: () -> Unit,
    onLaunchApp: (String) -> Unit,
    onStopApp: (String) -> Unit,
    onClearData: (String) -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenUnknownApps: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestMediaProjection: () -> Unit,
    onSelectFramework: (TargetFrameworkPreset) -> Unit,
    onTargetPackageChange: (String) -> Unit,
    onOpenIdeGuide: () -> Unit,
    onReplayTour: () -> Unit,
    onSharePrompt: (String) -> Unit,
    onCopyFeedback: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var selectedTargetApp by remember(launchableApps) {
        mutableStateOf(launchableApps.firstOrNull())
    }
    var appMenuExpanded by remember { mutableStateOf(false) }

    val wsScheme = if (tlsActive) "wss" else "ws"
    val wsEndpoint = "$wsScheme://$localIp:$wsPort/ws"
    val mcpEndpoint = "http://$localIp:$httpMcpPort/mcp"
    val formattedCode = if (pairingCode.code.length == 6) {
        "${pairingCode.code.substring(0, 3)}-${pairingCode.code.substring(3)}"
    } else pairingCode.code

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 0. Hero Dual-Mode Cockpit Card
        item {
            StudioCard(modifier = Modifier.testTag("bridge_status_card")) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .clip(MaterialTheme.shapes.small)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_studio_bridge_1796498445935),
                        contentDescription = "DroidBridge wireless studio workspace",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            label = if (isBridgeRunning) "Bridge Active" else "Bridge Stopped",
                            isLive = isBridgeRunning
                        )
                        if (activeSessions.isNotEmpty()) {
                            StatusPill(
                                label = "${activeSessions.size} IDE Linked",
                                isLive = true
                            )
                        }
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clickable { onReplayTour() }
                            .testTag("replay_tour_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                contentDescription = "Replay App Guide Tour",
                                tint = CobaltPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Tour",
                                style = MaterialTheme.typography.labelMedium,
                                color = CobaltPrimary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tourTarget(tourRegistry, TourTargetId.BRIDGE_STATUS),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("DroidBridge Cockpit", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            text = if (isBridgeRunning) "Dual-mode WS & MCP bridge listening" else "Start bridge to accept IDE connections",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isBridgeRunning,
                        onCheckedChange = { onToggleBridge() },
                        modifier = Modifier.testTag("bridge_power_switch")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Column(
                    modifier = Modifier.tourTarget(tourRegistry, TourTargetId.ENDPOINTS_PAIRING),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MonospaceEndpointRow(
                        label = "WebSocket Endpoint${if (tlsActive) " (TLS)" else ""}",
                        value = wsEndpoint,
                        onCopied = { onCopyFeedback("Copied WebSocket URL") }
                    )
                    MonospaceEndpointRow(
                        label = "Embedded MCP JSON-RPC Endpoint",
                        value = mcpEndpoint,
                        onCopied = { onCopyFeedback("Copied MCP URL") }
                    )

                    // Pairing Code Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "One-Time Pairing Code (5 min TTL)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = formattedCode,
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row {
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(pairingCode.code))
                                    onCopyFeedback("Copied pairing code")
                                },
                                modifier = Modifier.testTag("copy_pairing_code_btn")
                            ) {
                                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(0.dp))
                                Text("Copy", style = MaterialTheme.typography.labelLarge, color = CobaltPrimary)
                            }
                            IconButton(
                                onClick = onRotatePairingCode,
                                modifier = Modifier.testTag("rotate_pairing_code_btn")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Rotate pairing code")
                            }
                        }
                    }
                }
            }
        }

        // 1. Sample Agent Prompt & Multi-Framework Preset Card
        item {
            AgentPromptCard(
                modifier = Modifier.tourTarget(tourRegistry, TourTargetId.PROMPT_BUILDER),
                frameworkPreset = frameworkPreset,
                targetPackage = targetPackage,
                samplePrompt = samplePrompt,
                recentApps = launchableApps,
                onSelectFramework = onSelectFramework,
                onTargetPackageChange = onTargetPackageChange,
                onOpenConnectionGuide = onOpenIdeGuide,
                onCopyPrompt = { onCopyFeedback("Copied full Sample Agent Prompt") },
                onSharePrompt = onSharePrompt
            )
        }

        // 2. Dual Mode Active IDE Sessions & Outbound Link
        item {
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Connected IDEs", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Inbound IDE clients + outbound bridge",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenOutboundConnect,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .tourTarget(tourRegistry, TourTargetId.CONNECT_IDE)
                            .testTag("open_outbound_connect_btn")
                    ) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Connect IDE")
                    }
                }

                if (outboundError != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = outboundError,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonError
                    )
                }

                if (activeSessions.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(14.dp)
                    ) {
                        Text(
                            text = "Waiting for Antigravity, Cursor, or OpenCode to connect via Wi-Fi mDNS, or tap Connect IDE for manual/USB pairing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        activeSessions.forEach { session ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(session.ideName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = session.mode.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = CobaltPrimary
                                        )
                                    }
                                    Text(
                                        text = "${session.endpoint} • ${session.latencyMs} ms RTT",
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (outboundState == OutboundConnectionState.CONNECTED && session.mode != com.example.protocol.ConnectionMode.INBOUND) {
                                    IconButton(onClick = onDisconnectOutbound) {
                                        Icon(Icons.Default.LinkOff, contentDescription = "Disconnect outbound IDE", tint = CrimsonError)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Guided Setup Checklist
        item {
            Box(modifier = Modifier.tourTarget(tourRegistry, TourTargetId.GUIDED_READINESS)) {
                GuidedSetupCard(
                    readiness = readiness,
                    packageName = packageName,
                    onRequestNotifications = onRequestNotifications,
                    onOpenUnknownApps = onOpenUnknownApps,
                    onOpenAccessibility = onOpenAccessibility,
                    onRequestMediaProjection = onRequestMediaProjection,
                    onCopyAdbCommand = { cmd ->
                        clipboard.setText(AnnotatedString(cmd))
                        onCopyFeedback("Copied ADB READ_LOGS command")
                    }
                )
            }
        }

        // 4. Quick Actions & App Control
        item {
            StudioCard(modifier = Modifier.tourTarget(tourRegistry, TourTargetId.QUICK_ACTIONS)) {
                Text("Quick Actions", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickLocalApk,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("pick_local_apk_btn")
                    ) {
                        Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Install APK")
                    }
                    OutlinedButton(
                        onClick = onTakeScreenshot,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("take_screenshot_btn")
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Screenshot")
                    }
                    OutlinedButton(
                        onClick = onToggleRecording,
                        colors = if (isRecordingScreen) {
                            ButtonDefaults.outlinedButtonColors(containerColor = CrimsonContainer, contentColor = OnCrimsonContainer)
                        } else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("toggle_record_btn")
                    ) {
                        Icon(
                            imageVector = if (isRecordingScreen) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                            contentDescription = null,
                            tint = if (isRecordingScreen) CrimsonError else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isRecordingScreen) "Stop Rec" else "Record")
                    }
                    OutlinedButton(
                        onClick = onToggleScreenStream,
                        colors = if (isStreamingScreen) {
                            ButtonDefaults.outlinedButtonColors(containerColor = EmeraldContainer, contentColor = OnEmeraldContainer)
                        } else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("toggle_screen_stream_btn")
                    ) {
                        Icon(
                            imageVector = if (isStreamingScreen) Icons.Default.Stop else Icons.Default.Cast,
                            contentDescription = null,
                            tint = if (isStreamingScreen) EmeraldLive else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isStreamingScreen) "Mirror ${streamFps}fps" else "Live Mirror")
                    }
                    FilledTonalButton(
                        onClick = onOpenLiveStage,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("open_live_stage_btn")
                    ) {
                        Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Live Stage")
                    }
                    OutlinedButton(
                        onClick = onEmitAgentLog,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("emit_agent_log_btn")
                    ) {
                        Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Test Log")
                    }
                }

                // Target App Control Bar
                if (launchableApps.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    Text("Target App Controls", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))

                    Box {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { appMenuExpanded = true }
                                .testTag("target_app_selector")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        selectedTargetApp?.appName ?: "Select app",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        selectedTargetApp?.packageName ?: "",
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text("Change", color = CobaltPrimary, style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        DropdownMenu(
                            expanded = appMenuExpanded,
                            onDismissRequest = { appMenuExpanded = false }
                        ) {
                            launchableApps.take(20).forEach { appItem ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(appItem.appName, style = MaterialTheme.typography.bodyMedium)
                                            Text(appItem.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = {
                                        selectedTargetApp = appItem
                                        appMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    selectedTargetApp?.let { target ->
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { onLaunchApp(target.packageName) },
                                modifier = Modifier.weight(1f).testTag("quick_launch_app_btn")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Launch")
                            }
                            OutlinedButton(
                                onClick = { onStopApp(target.packageName) },
                                modifier = Modifier.weight(1f).testTag("quick_stop_app_btn")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                            OutlinedButton(
                                onClick = { onClearData(target.packageName) },
                                modifier = Modifier.weight(1f).testTag("quick_clear_app_btn")
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear")
                            }
                        }
                    }
                }

                // Latest Screenshot Preview if captured
                val previewBitmap: Bitmap? = remember(lastScreenshotBase64) {
                    lastScreenshotBase64?.let { b64 ->
                        runCatching {
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    }
                }
                if (previewBitmap != null) {
                    Spacer(Modifier.height(14.dp))
                    Text("Latest Captured Frame", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = "Latest captured screenshot",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(MaterialTheme.shapes.small)
                            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small),
                        contentScale = ContentScale.Fit
                    )
                }
            }
        }

        // 5. Recent APK Deployments
        item {
            Text("Recent APK Deployments", style = MaterialTheme.typography.titleMedium)
        }

        if (deployments.isEmpty()) {
            item {
                StudioCard {
                    Text(
                        text = "No APKs deployed yet. Push a build from Antigravity, Cursor, or OpenCode, or tap Install APK above to test locally.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(deployments.take(10), key = { it.id }) { rec ->
                DeploymentHistoryRow(rec)
            }
        }
    }
}

@Composable
private fun DeploymentHistoryRow(record: DeploymentRecordEntity) {
    val timeStr = remember(record.deployedAt) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(record.deployedAt))
    }
    val statusBg = when (record.status) {
        "INSTALLED" -> EmeraldContainer
        "FAILED", "REJECTED" -> CrimsonContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val statusFg = when (record.status) {
        "INSTALLED" -> OnEmeraldContainer
        "FAILED", "REJECTED" -> OnCrimsonContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(record.appName, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${record.packageName} • v${record.versionName} • $timeStr",
                    fontFamily = JetBrainsMonoFamily,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(statusBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = record.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusFg
                )
            }
        }
    }
}
