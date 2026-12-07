package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Usb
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.example.protocol.ConnectionMode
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

private val CompactButtonPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

@Composable
fun DashboardScreen(
    isBridgeRunning: Boolean,
    tlsActive: Boolean,
    trustUsbLoopback: Boolean,
    usbSetupCommand: String,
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
    onInspectAppLogs: (String) -> Unit,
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
        mutableStateOf(
            launchableApps.firstOrNull { it.packageName == targetPackage }
                ?: launchableApps.firstOrNull()
        )
    }
    LaunchedEffect(targetPackage, launchableApps) {
        if (targetPackage.isNotBlank()) {
            launchableApps.firstOrNull { it.packageName == targetPackage }?.let { matched ->
                selectedTargetApp = matched
            }
        }
    }

    var appMenuExpanded by remember { mutableStateOf(false) }
    var endpointsExpanded by remember { mutableStateOf(false) }
    var deploymentsExpanded by remember { mutableStateOf(false) }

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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Plug-and-Play Hero Cockpit Card
        item {
            StudioCard(modifier = Modifier.testTag("bridge_status_card")) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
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
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPill(
                            label = if (isBridgeRunning) "Bridge ON" else "Bridge OFF",
                            isLive = isBridgeRunning
                        )
                        if (activeSessions.isNotEmpty()) {
                            val hasVsCode = activeSessions.any {
                                it.ideType.equals("VSCODE", ignoreCase = true) ||
                                    it.ideName.contains("VS Code", ignoreCase = true)
                            }
                            StatusPill(
                                label = if (hasVsCode) "VS Code Linked" else "${activeSessions.size} Linked",
                                isLive = true
                            )
                        } else if (trustUsbLoopback && isBridgeRunning) {
                            StatusPill(
                                label = "USB Trusted",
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
                                color = CobaltPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tourTarget(tourRegistry, TourTargetId.BRIDGE_STATUS),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DroidBridge Cockpit",
                            style = MaterialTheme.typography.headlineSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isBridgeRunning) {
                                if (trustUsbLoopback) "USB loopback auto-trusted • Wi-Fi ready" else "WS & MCP bridge listening"
                            } else {
                                "Toggle ON to accept USB or Wi-Fi IDE links"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = isBridgeRunning,
                        onCheckedChange = { onToggleBridge() },
                        modifier = Modifier.testTag("bridge_power_switch")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Plug-and-Play 2-Column Hero Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            clipboard.setText(AnnotatedString(usbSetupCommand))
                            onCopyFeedback("Copied 1-tap USB setup command")
                        },
                        contentPadding = CompactButtonPadding,
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("copy_usb_setup_btn")
                    ) {
                        Icon(Icons.Default.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "USB Setup",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onToggleScreenStream,
                        contentPadding = CompactButtonPadding,
                        colors = if (isStreamingScreen) {
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = EmeraldContainer,
                                contentColor = OnEmeraldContainer
                            )
                        } else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier
                            .weight(1f)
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
                        Text(
                            text = if (isStreamingScreen) "Mirror ${streamFps}fps" else "Live Mirror",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Compact Pairing Bar + Collapsible Endpoints Drawer
                Column(
                    modifier = Modifier.tourTarget(tourRegistry, TourTargetId.ENDPOINTS_PAIRING),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                            .clickable { endpointsExpanded = !endpointsExpanded }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Pair:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = formattedCode,
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(pairingCode.code))
                                    onCopyFeedback("Copied pairing code")
                                },
                                modifier = Modifier.testTag("copy_pairing_code_btn")
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy pairing code",
                                    tint = CobaltPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = onRotatePairingCode,
                                modifier = Modifier.testTag("rotate_pairing_code_btn")
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Rotate pairing code",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { endpointsExpanded = !endpointsExpanded },
                                modifier = Modifier.testTag("toggle_endpoints_btn")
                            ) {
                                Icon(
                                    imageVector = if (endpointsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (endpointsExpanded) "Hide endpoints" else "Show endpoints"
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = endpointsExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            if (trustUsbLoopback) {
                                Text(
                                    text = "USB Mode: 127.0.0.1 connections auto-pair without needing the 6-digit code.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1. Target App Debug Card (Elevated for 1-Tap Launch / Logs / Stop / Clear)
        if (launchableApps.isNotEmpty() || targetPackage.isNotBlank()) {
            item {
                val activePkg = selectedTargetApp?.packageName ?: targetPackage
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "App Under Test",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = frameworkPreset.shortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = CobaltPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(Modifier.height(8.dp))

                    Box {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { if (launchableApps.isNotEmpty()) appMenuExpanded = true }
                                .testTag("target_app_selector")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = selectedTargetApp?.appName ?: activePkg.substringAfterLast('.').ifBlank { "Select app" },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = activePkg.ifBlank { "No package selected" },
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (launchableApps.isNotEmpty()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Switch",
                                        color = CobaltPrimary,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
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
                                            Text(appItem.appName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                appItem.packageName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                                    onClick = {
                                        selectedTargetApp = appItem
                                        onTargetPackageChange(appItem.packageName)
                                        appMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    if (activePkg.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { onLaunchApp(activePkg) },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("quick_launch_app_btn")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Launch", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { onInspectAppLogs(activePkg) },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("quick_app_logs_btn")
                            ) {
                                Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("App Logs", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onStopApp(activePkg) },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("quick_stop_app_btn")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { onClearData(activePkg) },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("quick_clear_app_btn")
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear Data", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        // 2. Quick Studio Tools (Clean 2x2 Grid, zero wrapped labels)
        item {
            StudioCard(modifier = Modifier.tourTarget(tourRegistry, TourTargetId.QUICK_ACTIONS)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Quick Actions",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        onClick = onEmitAgentLog,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("emit_agent_log_btn")
                    ) {
                        Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Test Log", maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickLocalApk,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("pick_local_apk_btn")
                    ) {
                        Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Install APK", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = onOpenLiveStage,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("open_live_stage_btn")
                    ) {
                        Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Live Stage", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onTakeScreenshot,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("take_screenshot_btn")
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Screenshot", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onToggleRecording,
                        contentPadding = CompactButtonPadding,
                        colors = if (isRecordingScreen) {
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = CrimsonContainer,
                                contentColor = OnCrimsonContainer
                            )
                        } else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier
                            .weight(1f)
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
                        Text(
                            text = if (isRecordingScreen) "Stop Rec" else "Record",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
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

        // 3. Connected IDEs & Outbound Link
        item {
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Connected IDEs",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "USB loopback + Wi-Fi extensions",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onOpenOutboundConnect,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .tourTarget(tourRegistry, TourTargetId.CONNECT_IDE)
                            .testTag("open_outbound_connect_btn")
                    ) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Connect IDE", maxLines = 1, softWrap = false)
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
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "Plug in USB and run USB Setup, or let Antigravity / Cursor / OpenCode auto-discover over Wi-Fi.",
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
                                        Text(
                                            text = session.ideName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = session.mode.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = CobaltPrimary,
                                            maxLines = 1,
                                            softWrap = false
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
                                if (outboundState == OutboundConnectionState.CONNECTED && session.mode != ConnectionMode.INBOUND) {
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

        // 4. Collapsible Guided Setup Checklist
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

        // 5. Collapsible AI Agent Prompt & Stack Preset Card
        item {
            AgentPromptCard(
                modifier = Modifier.tourTarget(tourRegistry, TourTargetId.PROMPT_BUILDER),
                frameworkPreset = frameworkPreset,
                targetPackage = targetPackage,
                samplePrompt = samplePrompt,
                recentApps = launchableApps,
                initiallyExpanded = false,
                onSelectFramework = onSelectFramework,
                onTargetPackageChange = onTargetPackageChange,
                onOpenConnectionGuide = onOpenIdeGuide,
                onCopyPrompt = { onCopyFeedback("Copied full Sample Agent Prompt") },
                onSharePrompt = onSharePrompt
            )
        }

        // 6. Collapsible Recent APK Deployments
        item {
            StudioCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { deploymentsExpanded = !deploymentsExpanded }
                        .minimumInteractiveComponentSize(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Recent Deployments (${deployments.size})",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (deployments.isEmpty()) "No APKs pushed yet" else "Latest: ${deployments.first().appName} • ${deployments.first().status}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = if (deploymentsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (deploymentsExpanded) "Collapse deployments" else "Expand deployments"
                    )
                }

                AnimatedVisibility(visible = deploymentsExpanded) {
                    Column(modifier = Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        if (deployments.isEmpty()) {
                            Text(
                                text = "Push an APK from your IDE extension or tap Install APK above to test locally.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            deployments.take(10).forEach { rec ->
                                DeploymentHistoryRow(rec)
                            }
                        }
                    }
                }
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
            .padding(10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = record.appName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${record.packageName} • v${record.versionName} • $timeStr",
                fontFamily = JetBrainsMonoFamily,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(MaterialTheme.shapes.extraSmall)
                .background(statusBg)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = record.status,
                style = MaterialTheme.typography.labelSmall,
                color = statusFg,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
