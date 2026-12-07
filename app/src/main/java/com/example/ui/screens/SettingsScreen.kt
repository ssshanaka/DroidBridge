package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.PairedIdeEntity
import com.example.data.preferences.BridgeSettings
import com.example.data.preferences.ThemeMode
import com.example.ui.components.MonospaceEndpointRow
import com.example.ui.components.StudioCard
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.TerminalBackground
import com.example.ui.theme.TerminalEmerald

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: BridgeSettings,
    localIp: String,
    pairedIdes: List<PairedIdeEntity>,
    mcpTools: List<Pair<String, String>>,
    inspectorOutput: String,
    onUpdatePorts: (Int, Int) -> Unit,
    onSetTls: (Boolean) -> Unit,
    onSetTrustUsbLoopback: (Boolean) -> Unit,
    onSetAutoStart: (Boolean) -> Unit,
    onSetAutoLaunch: (Boolean) -> Unit,
    onSetPersistLogs: (Boolean) -> Unit,
    onSetMaxLogBuffer: (Int) -> Unit,
    onSetBackendDebugUrl: (String) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
    onRevokePairedIde: (Long) -> Unit,
    onExecuteMcpTool: (String, String) -> Unit,
    onCopyFeedback: (String) -> Unit
) {
    var wsPortInput by remember(settings.wsPort) { mutableStateOf(settings.wsPort.toString()) }
    var httpPortInput by remember(settings.httpMcpPort) { mutableStateOf(settings.httpMcpPort.toString()) }
    var debugUrlInput by remember(settings.backendDebugUrl) { mutableStateOf(settings.backendDebugUrl) }
    var showInspectorSheet by remember { mutableStateOf(false) }

    val clipboard = LocalClipboardManager.current
    val mcpSnippet = """
        {
          "mcpServers": {
            "droidbridge": {
              "url": "http://$localIp:${settings.httpMcpPort}/mcp",
              "headers": {
                "Authorization": "Bearer YOUR_PAIRING_TOKEN"
              }
            }
          }
        }
    """.trimIndent()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "Settings & MCP Server",
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Embedded Server & Ports
        item {
            StudioCard {
                Text("Network & Server Endpoints", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = wsPortInput,
                        onValueChange = { wsPortInput = it.filter(Char::isDigit).take(5) },
                        label = { Text("WebSocket Port", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("settings_ws_port_input")
                    )
                    OutlinedTextField(
                        value = httpPortInput,
                        onValueChange = { httpPortInput = it.filter(Char::isDigit).take(5) },
                        label = { Text("HTTP / MCP Port", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("settings_mcp_port_input")
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        val ws = wsPortInput.toIntOrNull() ?: 8765
                        val mcp = httpPortInput.toIntOrNull() ?: 8766
                        onUpdatePorts(ws, mcp)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("settings_apply_ports_btn")
                ) {
                    Text(
                        text = "Apply Ports & Restart Bridge",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.height(12.dp))
                SettingSwitchRow(
                    title = "Local Self-Signed TLS (wss://)",
                    subtitle = "Encrypt WebSocket frames over Wi-Fi",
                    checked = settings.tlsEnabled,
                    tag = "settings_tls_switch",
                    onCheckedChange = onSetTls
                )
                SettingSwitchRow(
                    title = "Auto-Start Bridge on Launch",
                    subtitle = "Start foreground WS & MCP listener automatically",
                    checked = settings.autoStartBridge,
                    tag = "settings_autostart_switch",
                    onCheckedChange = onSetAutoStart
                )
            }
        }

        // Security & Deployment Policy
        item {
            StudioCard {
                Text("Deployment & Security", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))

                SettingSwitchRow(
                    title = "Auto-Trust USB Loopback",
                    subtitle = "Allow 127.0.0.1 adb reverse sessions without pairing code",
                    checked = settings.trustUsbLoopback,
                    tag = "settings_trust_usb_switch",
                    onCheckedChange = onSetTrustUsbLoopback
                )
                SettingSwitchRow(
                    title = "Auto-Launch Installed Apps",
                    subtitle = "Open newly installed app after confirmation",
                    checked = settings.autoLaunchAfterInstall,
                    tag = "settings_autolaunch_switch",
                    onCheckedChange = onSetAutoLaunch
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = EmeraldLive)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Explicit APK Install Confirmation", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Enforced ON: every incoming APK requires explicit review and confirmation. Local-only network, zero analytics.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // MCP Inspector & Config Export
        item {
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Embedded MCP Server", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${mcpTools.size} registered tools • JSON-RPC 2.0 + SSE",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { showInspectorSheet = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("open_mcp_inspector_btn")
                    ) {
                        Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Inspector", maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.height(10.dp))
                MonospaceEndpointRow(
                    label = "Copy Cursor / Antigravity MCP Config",
                    value = "http://$localIp:${settings.httpMcpPort}/mcp",
                    onCopied = {
                        clipboard.setText(AnnotatedString(mcpSnippet))
                        onCopyFeedback("Copied mcp.json snippet")
                    }
                )
            }
        }

        // Logs & Backend Debug Endpoint
        item {
            StudioCard {
                Text("Log Retention & Backend Stream", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                SettingSwitchRow(
                    title = "Persist Logs Locally (Room)",
                    subtitle = "Disabled by default for real-time memory-only streaming",
                    checked = settings.persistLogsToDatabase,
                    tag = "settings_persist_logs_switch",
                    onCheckedChange = onSetPersistLogs
                )
                Spacer(Modifier.height(8.dp))
                Text("Ring Buffer Capacity", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(500, 1000, 2500, 5000).forEach { cap ->
                        FilterChip(
                            selected = settings.maxLogBufferSize == cap,
                            onClick = { onSetMaxLogBuffer(cap) },
                            label = { Text("$cap lines", maxLines = 1, softWrap = false) }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = debugUrlInput,
                    onValueChange = { debugUrlInput = it },
                    label = { Text("Optional Local Backend Debug Poll URL", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    placeholder = { Text("http://127.0.0.1:8080/debug/logs") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onSetBackendDebugUrl(debugUrlInput)
                        onCopyFeedback("Saved backend debug URL")
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Save Backend Debug URL",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Paired IDEs
        item {
            StudioCard {
                Text("Paired IDE Tokens (${pairedIdes.size})", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                if (pairedIdes.isEmpty()) {
                    Text(
                        "No persistent IDE tokens issued yet. Use the 6-digit pairing code on Dashboard.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pairedIdes.forEach { ide ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ide.ideName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${ide.connectionMode} • ${ide.authToken.take(12)}...",
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onRevokePairedIde(ide.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Revoke ${ide.ideName}", tint = CrimsonError)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Visual Appearance
        item {
            StudioCard {
                Text("Appearance", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onSetThemeMode(mode) },
                            label = {
                                Text(
                                    mode.name.lowercase().replaceFirstChar { it.uppercase() },
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "Material You Dynamic Color",
                    subtitle = "Use wallpaper accent colors on Android 12+",
                    checked = settings.dynamicColor,
                    tag = "settings_dynamic_color_switch",
                    onCheckedChange = onSetDynamicColor
                )
            }
        }
    }

    if (showInspectorSheet) {
        McpInspectorBottomSheet(
            mcpTools = mcpTools,
            inspectorOutput = inspectorOutput,
            onExecuteTool = onExecuteMcpTool,
            onDismiss = { showInspectorSheet = false }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpInspectorBottomSheet(
    mcpTools: List<Pair<String, String>>,
    inspectorOutput: String,
    onExecuteTool: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTool by remember { mutableStateOf(mcpTools.firstOrNull()?.first ?: "antigravity_get_device_info") }
    var argsJson by remember { mutableStateOf("{}") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("MCP Tool Inspector", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close Inspector")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 170.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                mcpTools.forEach { (name, desc) ->
                    val isSel = selectedTool == name
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, if (isSel) CobaltPrimary else MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedTool = name
                                argsJson = when (name) {
                                    "antigravity_request_logs" -> """{"limit": 10}"""
                                    "antigravity_inject_tap" -> """{"x": 200, "y": 400}"""
                                    "antigravity_inject_text" -> """{"text": "hello"}"""
                                    else -> "{}"
                                }
                            }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(name, fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelLarge)
                            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            OutlinedTextField(
                value = argsJson,
                onValueChange = { argsJson = it },
                label = { Text("Arguments JSON") },
                modifier = Modifier.fillMaxWidth().testTag("mcp_args_input")
            )

            Button(
                onClick = { onExecuteTool(selectedTool, argsJson) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("mcp_execute_tool_btn")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Execute $selectedTool",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (inspectorOutput.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = 200.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(TerminalBackground)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = inspectorOutput,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        color = TerminalEmerald
                    )
                }
            }
        }
    }
}
