package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.preferences.TargetFrameworkPreset
import com.example.service.InstalledAppSummary
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OnEmeraldContainer
import com.example.ui.theme.TerminalBackground
import com.example.ui.theme.TerminalCyan
import com.example.ui.theme.TerminalEmerald
import com.example.ui.theme.TerminalTextPrimary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentPromptCard(
    modifier: Modifier = Modifier,
    frameworkPreset: TargetFrameworkPreset,
    targetPackage: String,
    samplePrompt: String,
    recentApps: List<InstalledAppSummary>,
    initiallyExpanded: Boolean = false,
    onSelectFramework: (TargetFrameworkPreset) -> Unit,
    onTargetPackageChange: (String) -> Unit,
    onOpenConnectionGuide: () -> Unit,
    onCopyPrompt: (String) -> Unit,
    onSharePrompt: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var cardExpanded by remember { mutableStateOf(initiallyExpanded) }
    var previewExpanded by remember { mutableStateOf(false) }

    StudioCard(modifier = modifier.testTag("agent_prompt_card")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { cardExpanded = !cardExpanded }
                .minimumInteractiveComponentSize(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "AI Agent Prompt & Stack",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Stack: ${frameworkPreset.displayName} • Tap to ${if (cardExpanded) "hide" else "copy prompt"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onOpenConnectionGuide,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("open_ide_guide_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Guide", maxLines = 1, softWrap = false)
                }
                Icon(
                    imageVector = if (cardExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (cardExpanded) "Collapse prompt card" else "Expand prompt card"
                )
            }
        }

        AnimatedVisibility(visible = cardExpanded) {
            Column(modifier = Modifier.padding(top = 10.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(10.dp))

                Text("Target Stack Preset", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TargetFrameworkPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = frameworkPreset == preset,
                            onClick = { onSelectFramework(preset) },
                            label = { Text(preset.displayName, maxLines = 1, softWrap = false) },
                            modifier = Modifier.testTag("framework_chip_${preset.name.lowercase()}")
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = targetPackage,
                    onValueChange = onTargetPackageChange,
                    label = { Text("Target App Package (Optional)") },
                    placeholder = { Text("com.example.myapp") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("target_package_input")
                )

                if (recentApps.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        recentApps.take(4).forEach { app ->
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.clickable { onTargetPackageChange(app.packageName) }
                            ) {
                                Text(
                                    text = app.appName,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(TerminalBackground)
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { previewExpanded = !previewExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Code, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Live Agent Prompt (${frameworkPreset.shortLabel})",
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TerminalCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = if (previewExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (previewExpanded) "Collapse prompt preview" else "Expand prompt preview",
                            tint = TerminalTextPrimary
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 76.dp, max = if (previewExpanded) 280.dp else 96.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = samplePrompt,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = TerminalTextPrimary
                        )
                    }

                    AnimatedVisibility(visible = !previewExpanded) {
                        Text(
                            text = "Tap header to expand full prompt preview",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 10.sp,
                            color = TerminalEmerald,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            clipboard.setText(AnnotatedString(samplePrompt))
                            onCopyPrompt(samplePrompt)
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1.3f)
                            .minimumInteractiveComponentSize()
                            .testTag("copy_agent_prompt_btn"),
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Prompt", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { onSharePrompt(samplePrompt) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("share_agent_prompt_btn")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdeConnectGuideSheet(
    localIp: String,
    wsPort: Int,
    httpMcpPort: Int,
    tlsEnabled: Boolean,
    pairingCode: String,
    frameworkPreset: TargetFrameworkPreset,
    samplePrompt: String,
    selfCheckOutput: String?,
    onRunSelfCheck: () -> Unit,
    onCopyPrompt: (String) -> Unit,
    onCopyFeedback: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val wsScheme = if (tlsEnabled) "wss" else "ws"
    val adbCmd = "adb reverse tcp:$wsPort tcp:$wsPort && adb reverse tcp:$httpMcpPort tcp:$httpMcpPort"
    val pairCurl = """curl -X POST http://$localIp:$httpMcpPort/api/pair -H "Content-Type: application/json" -d '{"code":"$pairingCode","ide_name":"Antigravity","ide_type":"ANTIGRAVITY"}'"""
    val mcpConfig = """
        {
          "mcpServers": {
            "droidbridge": {
              "url": "http://$localIp:$httpMcpPort/mcp",
              "headers": {
                "Authorization": "Bearer <TOKEN_FROM_PAIR>"
              }
            }
          }
        }
    """.trimIndent()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("How to Connect Your IDE", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Works with Antigravity, Cursor, OpenCode, or any MCP/WebSocket agent",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close Guide")
                }
            }

            // Step 1
            GuideStepContainer(
                stepNumber = "1",
                title = "Ensure Network Reachability",
                description = "Keep your phone and computer on the same Wi-Fi, or connect a USB cable and run adb reverse once:"
            ) {
                MonospaceEndpointRow(
                    label = "WebSocket & MCP Ports",
                    value = "$wsScheme://$localIp:$wsPort/ws  |  http://$localIp:$httpMcpPort/mcp",
                    onCopied = { onCopyFeedback("Copied endpoint summary") }
                )
                MonospaceEndpointRow(
                    label = "USB Tether Fallback (Optional)",
                    value = adbCmd,
                    onCopied = { onCopyFeedback("Copied adb reverse command") }
                )
                OutlinedButton(
                    onClick = onRunSelfCheck,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("guide_self_check_btn")
                ) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Test Local Bridge (/health + MCP)", maxLines = 1, softWrap = false)
                }
                if (!selfCheckOutput.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(EmeraldContainer)
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldLive, modifier = Modifier.size(18.dp))
                        Text(
                            text = selfCheckOutput,
                            fontFamily = JetBrainsMonoFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = OnEmeraldContainer
                        )
                    }
                }
            }

            // Step 2
            GuideStepContainer(
                stepNumber = "2",
                title = "USB Plug & Play or Wi-Fi Pair",
                description = "Over USB (adb reverse), connections to 127.0.0.1 auto-authenticate without a code. Over Wi-Fi LAN, exchange code ($pairingCode) once:"
            ) {
                MonospaceEndpointRow(
                    label = "Pair Command (Wi-Fi LAN Token)",
                    value = pairCurl,
                    onCopied = { onCopyFeedback("Copied curl pair command") }
                )
                MonospaceEndpointRow(
                    label = "Copy mcp.json Snippet",
                    value = "http://$localIp:$httpMcpPort/mcp",
                    onCopied = {
                        clipboard.setText(AnnotatedString(mcpConfig))
                        onCopyFeedback("Copied mcp.json snippet")
                    }
                )
            }

            // Step 3
            GuideStepContainer(
                stepNumber = "3",
                title = "Send Prompt or Connect Extension (${frameworkPreset.shortLabel})",
                description = "Paste the Sample Agent Prompt into your IDE chat—or point your IDE runtime extension at ws://127.0.0.1:$wsPort/ws (USB) or ws://$localIp:$wsPort/ws (Wi-Fi) for live screen mirroring and instant Stage UI previews."
            ) {
                MonospaceEndpointRow(
                    label = "Live Stage Render & Hot-Reload Endpoints",
                    value = "http://$localIp:$httpMcpPort/api/stage/render  |  /api/stage/reload",
                    onCopied = { onCopyFeedback("Copied Stage endpoints") }
                )
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(samplePrompt))
                        onCopyPrompt(samplePrompt)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("guide_copy_prompt_btn"),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Full Agent Prompt", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun GuideStepContainer(
    stepNumber: String,
    title: String,
    description: String,
    content: @Composable () -> Unit
) {
    StudioCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(CobaltPrimary),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stepNumber,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}
