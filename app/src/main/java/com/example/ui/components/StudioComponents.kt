package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.protocol.ConnectionMode
import com.example.protocol.DiscoveredIdePeer
import com.example.protocol.IdeFlavor
import com.example.protocol.PendingApkInstall
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CobaltContainer
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OnAmberContainer
import com.example.ui.theme.OnCobaltContainer
import com.example.ui.theme.OnEmeraldContainer
import com.example.ui.viewmodel.SetupReadiness

@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content
        )
    }
}

@Composable
fun StatusPill(
    label: String,
    isLive: Boolean,
    modifier: Modifier = Modifier,
    isWarning: Boolean = false
) {
    val bgColor = when {
        isLive -> EmeraldContainer
        isWarning -> AmberContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val fgColor = when {
        isLive -> OnEmeraldContainer
        isWarning -> OnAmberContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dotColor = when {
        isLive -> EmeraldLive
        isWarning -> AmberWarn
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val pulseTransition = rememberInfiniteTransition(label = "pulse")
    val alpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isLive) 0.35f else 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse_alpha"
    )

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .alpha(alpha)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = fgColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun MonospaceEndpointRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onCopied: (() -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
            .clickable {
                clipboard.setText(AnnotatedString(value))
                onCopied?.invoke()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                fontFamily = JetBrainsMonoFamily,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Default.ContentCopy,
            contentDescription = "Copy $label",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun GuidedSetupCard(
    readiness: SetupReadiness,
    packageName: String,
    onRequestNotifications: () -> Unit,
    onOpenUnknownApps: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestMediaProjection: () -> Unit,
    onCopyAdbCommand: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(!readiness.coreReady) }
    val adbCommand = "adb shell pm grant $packageName android.permission.READ_LOGS"

    StudioCard(modifier = Modifier.testTag("guided_setup_card")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .minimumInteractiveComponentSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = "Guided Device Readiness",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "${readiness.completedSteps}/5 capabilities ready",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse setup" else "Expand setup"
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                SetupStepRow(
                    title = "Bridge Notifications",
                    subtitle = "Keeps live WS/MCP server status visible",
                    granted = readiness.notificationsGranted,
                    actionLabel = "Allow",
                    tag = "setup_notifications_btn",
                    onAction = onRequestNotifications
                )
                SetupStepRow(
                    title = "APK Deployment Permission",
                    subtitle = "Required to confirm & install IDE builds",
                    granted = readiness.unknownAppsGranted,
                    actionLabel = "Grant",
                    tag = "setup_unknown_apps_btn",
                    onAction = onOpenUnknownApps
                )
                SetupStepRow(
                    title = "Accessibility Control",
                    subtitle = "Enables inject_tap, inject_text & fast screenshots",
                    granted = readiness.accessibilityEnabled,
                    actionLabel = "Enable",
                    tag = "setup_accessibility_btn",
                    onAction = onOpenAccessibility
                )
                SetupStepRow(
                    title = "Screen Capture & Recording",
                    subtitle = "MediaProjection for MP4 screen_record",
                    granted = readiness.screenCaptureGranted,
                    actionLabel = "Authorize",
                    tag = "setup_projection_btn",
                    onAction = onRequestMediaProjection
                )
                SetupStepRow(
                    title = "Cross-App System Logcat (Optional)",
                    subtitle = if (readiness.systemLogcatGranted) "System-wide logcat active" else "Currently reading own-process logs; run ADB grant once",
                    granted = readiness.systemLogcatGranted,
                    actionLabel = "Copy ADB",
                    tag = "setup_adb_logcat_btn",
                    onAction = { onCopyAdbCommand(adbCommand) }
                )
            }
        }
    }
}

@Composable
private fun SetupStepRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    tag: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = if (granted) "Granted" else "Not granted",
                tint = if (granted) EmeraldLive else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(
            onClick = onAction,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag(tag),
            shape = MaterialTheme.shapes.small
        ) {
            Text(
                text = if (granted) "Ready" else actionLabel,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApkInstallConfirmationSheet(
    pending: PendingApkInstall,
    appIcon: Bitmap?,
    defaultAutoLaunch: Boolean,
    onConfirm: (Boolean) -> Unit,
    onDecline: () -> Unit
) {
    var autoLaunch by remember(pending.transferId) { mutableStateOf(pending.autoLaunchRequested || defaultAutoLaunch) }
    var showPermissions by remember { mutableStateOf(false) }
    val sizeMb = "%.2f MB".format(pending.totalSizeBytes / (1024.0 * 1024.0))

    ModalBottomSheet(
        onDismissRequest = onDecline,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (appIcon != null) {
                    Image(
                        bitmap = appIcon.asImageBitmap(),
                        contentDescription = "${pending.appName} icon",
                        modifier = Modifier
                            .size(56.dp)
                            .clip(MaterialTheme.shapes.small)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(CobaltContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.InstallMobile,
                            contentDescription = null,
                            tint = OnCobaltContainer,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (pending.isUpdate) "Update Installed App?" else "Install New App?",
                        style = MaterialTheme.typography.labelMedium,
                        color = CobaltPrimary
                    )
                    Text(
                        text = pending.appName,
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        text = "${pending.packageName} • v${pending.versionName}",
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Source", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(pending.sourceIde, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Bundle Size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("$sizeMb (${pending.apkPaths.size} APK${if (pending.apkPaths.size > 1) " splits" else ""})", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
            }

            if (pending.requestedPermissions.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                        .clickable { showPermissions = !showPermissions }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Requested Permissions (${pending.requestedPermissions.size})",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Icon(
                        imageVector = if (showPermissions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle permissions"
                    )
                }
                AnimatedVisibility(visible = showPermissions) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(pending.requestedPermissions) { perm ->
                            Text(
                                text = perm.substringAfterLast('.'),
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-launch after install", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Open app immediately once confirmed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoLaunch,
                    onCheckedChange = { autoLaunch = it },
                    modifier = Modifier.testTag("install_auto_launch_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("decline_apk_install_btn")
                ) {
                    Text("Decline", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = { onConfirm(autoLaunch) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_apk_install_btn"),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary)
                ) {
                    Text(if (pending.isUpdate) "Update App" else "Install App", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OutboundConnectSheet(
    defaultManualUrl: String,
    defaultWsPort: Int,
    discoveredPeers: List<DiscoveredIdePeer>,
    isScanning: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (url: String, ideName: String, flavor: IdeFlavor, mode: ConnectionMode, credential: String?) -> Unit,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var manualUrl by remember { mutableStateOf(defaultManualUrl.ifBlank { "ws://192.168.1.100:8765/ws" }) }
    var ideName by remember { mutableStateOf("Antigravity Agent") }
    var selectedFlavor by remember { mutableStateOf(IdeFlavor.ANTIGRAVITY) }
    var credential by remember { mutableStateOf("") }
    var usbPort by remember { mutableStateOf(defaultWsPort.toString()) }
    var urlError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = {
            onStopScan()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Connect Outbound to IDE", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = {
                    onStopScan()
                    onDismiss()
                }) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Discover", maxLines = 1, softWrap = false) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Manual", maxLines = 1, softWrap = false) }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("USB", maxLines = 1, softWrap = false) }
                )
            }

            when (selectedTab) {
                0 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isScanning) "Scanning Wi-Fi..." else "Scan Wi-Fi for IDEs",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { if (isScanning) onStopScan() else onStartScan() },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("mdns_scan_toggle_btn")
                        ) {
                            Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isScanning) "Stop" else "Scan", maxLines = 1, softWrap = false)
                        }
                    }

                    if (discoveredPeers.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No IDE extensions advertised yet. Ensure your workstation and phone share the same Wi-Fi, or switch to Manual URL / USB Relay.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 220.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(discoveredPeers) { peer ->
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onConnect(
                                                peer.endpointUrl,
                                                peer.serviceName,
                                                peer.ideFlavor,
                                                ConnectionMode.OUTBOUND,
                                                credential.takeIf { it.isNotBlank() }
                                            )
                                            onStopScan()
                                            onDismiss()
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(peer.serviceName, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                peer.endpointUrl,
                                                fontFamily = JetBrainsMonoFamily,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            "Connect",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = CobaltPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IdeFlavor.entries.forEach { flavor ->
                            FilterChip(
                                selected = selectedFlavor == flavor,
                                onClick = {
                                    selectedFlavor = flavor
                                    ideName = flavor.displayName
                                },
                                label = { Text(flavor.displayName) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = manualUrl,
                        onValueChange = {
                            manualUrl = it
                            urlError = null
                        },
                        label = { Text("WebSocket / HTTP Endpoint URL") },
                        placeholder = { Text("ws://192.168.1.50:8765/ws") },
                        isError = urlError != null,
                        supportingText = urlError?.let { { Text(it) } },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_endpoint_input")
                    )
                    OutlinedTextField(
                        value = credential,
                        onValueChange = { credential = it },
                        label = { Text("Pairing Code or Bearer Token (Optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val trimmed = manualUrl.trim()
                            if (trimmed.isBlank() || (!trimmed.startsWith("ws://") && !trimmed.startsWith("wss://") && !trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) {
                                urlError = "Enter a valid ws://, wss://, http://, or https:// URL"
                            } else {
                                onConnect(trimmed, ideName, selectedFlavor, ConnectionMode.OUTBOUND, credential.takeIf { it.isNotBlank() })
                                onDismiss()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("manual_connect_submit_btn")
                    ) {
                        Text("Connect to IDE")
                    }
                }

                2 -> {
                    val adbCmd = "adb reverse tcp:${usbPort.ifBlank { defaultWsPort.toString() }} tcp:${usbPort.ifBlank { defaultWsPort.toString() }}"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Usb, contentDescription = null, tint = CobaltPrimary)
                        Text(
                            "Run this command on your laptop with USB debugging enabled, then connect over loopback:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    MonospaceEndpointRow(
                        label = "ADB Reverse Relay Command",
                        value = adbCmd,
                        onCopied = { onCopyText("Copied adb reverse command") }
                    )
                    OutlinedTextField(
                        value = usbPort,
                        onValueChange = { usbPort = it.filter(Char::isDigit).take(5) },
                        label = { Text("Relay Port") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val p = usbPort.toIntOrNull() ?: defaultWsPort
                            onConnect(
                                "ws://127.0.0.1:$p/ws",
                                "USB Tether IDE",
                                IdeFlavor.ANTIGRAVITY,
                                ConnectionMode.USB_TETHER,
                                credential.takeIf { it.isNotBlank() }
                            )
                            onDismiss()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("usb_connect_submit_btn")
                    ) {
                        Text("Connect via USB Loopback (127.0.0.1)")
                    }
                }
            }
        }
    }
}
