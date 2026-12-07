package com.example.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.preferences.TargetFrameworkPreset
import com.example.protocol.StageRenderState
import com.example.ui.components.MonospaceEndpointRow
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.theme.CobaltContainer
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OnCobaltContainer
import com.example.ui.theme.OnCrimsonContainer
import com.example.ui.theme.OnEmeraldContainer
import com.example.ui.theme.TerminalBackground
import com.example.ui.theme.TerminalCyan
import com.example.ui.theme.TerminalTextPrimary
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveStageScreen(
    stageState: StageRenderState,
    frameworkPreset: TargetFrameworkPreset,
    localIp: String,
    httpMcpPort: Int,
    isStreamingScreen: Boolean,
    streamFps: Int,
    screenCaptureGranted: Boolean,
    onToggleScreenStream: () -> Unit,
    onRequestMediaProjection: () -> Unit,
    onTriggerHotReload: () -> Unit,
    onLoadSampleTemplate: (String) -> Unit,
    onClearStage: () -> Unit,
    onStageInteraction: (componentId: String, action: String, stateKey: String?, value: Any?) -> Unit,
    onCopyFeedback: (String) -> Unit
) {
    var samplesMenuExpanded by remember { mutableStateOf(false) }
    var rawJsonExpanded by remember { mutableStateOf(false) }

    val parsedTree = remember(stageState.treeJson) {
        stageState.treeJson.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
    }
    val parsedState = remember(stageState.stateJson) {
        runCatching { JSONObject(stageState.stateJson) }.getOrDefault(JSONObject())
    }
    val parsedTheme = remember(stageState.themeJson) {
        runCatching { JSONObject(stageState.themeJson) }.getOrDefault(JSONObject())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Live Stage Header & Instant Controls
        item {
            StudioCard(modifier = Modifier.testTag("live_stage_header_card")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stageState.title.ifBlank { "Live Stage" },
                            style = MaterialTheme.typography.headlineSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (stageState.revision > 0) {
                                "Source: ${stageState.sourceIde} • ${stageState.framework}"
                            } else {
                                "Zero-rebuild instant Compose UI & hot-reload host"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusPill(
                        label = if (stageState.revision > 0) "Rev #${stageState.revision}" else "Idle",
                        isLive = stageState.revision > 0
                    )
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetricChip("Render", if (stageState.revision > 0) "${stageState.renderTimeMs} ms" else "—")
                    MetricChip(
                        "Mirror",
                        if (isStreamingScreen) "DBSF ${streamFps} FPS" else "Paused",
                        highlight = isStreamingScreen
                    )
                    MetricChip("Stack", frameworkPreset.shortLabel)
                }

                Spacer(Modifier.height(12.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (screenCaptureGranted) onToggleScreenStream() else onRequestMediaProjection()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        colors = if (isStreamingScreen) {
                            ButtonDefaults.buttonColors(containerColor = CrimsonContainer, contentColor = OnCrimsonContainer)
                        } else {
                            ButtonDefaults.buttonColors(containerColor = CobaltPrimary)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("stage_stream_toggle_btn")
                    ) {
                        Icon(
                            imageVector = if (isStreamingScreen) Icons.Default.Stop else Icons.Default.Cast,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                !screenCaptureGranted -> "Grant Mirror"
                                isStreamingScreen -> "Stop Mirror"
                                else -> "Start Mirror"
                            },
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    OutlinedButton(
                        onClick = onTriggerHotReload,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("stage_hot_reload_btn")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Hot Reload", maxLines = 1, softWrap = false)
                    }

                    Box {
                        OutlinedButton(
                            onClick = { samplesMenuExpanded = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("stage_load_sample_btn")
                        ) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Samples", maxLines = 1, softWrap = false)
                        }
                        DropdownMenu(
                            expanded = samplesMenuExpanded,
                            onDismissRequest = { samplesMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Kotlin Counter & Input Form") },
                                onClick = {
                                    samplesMenuExpanded = false
                                    onLoadSampleTemplate("kotlin_counter")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("React Native Profile & Toggles") },
                                onClick = {
                                    samplesMenuExpanded = false
                                    onLoadSampleTemplate("rn_profile")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Flutter Checkout & Slider") },
                                onClick = {
                                    samplesMenuExpanded = false
                                    onLoadSampleTemplate("flutter_checkout")
                                }
                            )
                        }
                    }

                    if (stageState.revision > 0) {
                        OutlinedButton(
                            onClick = onClearStage,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("stage_clear_btn")
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear", maxLines = 1, softWrap = false)
                        }
                    }
                }

                if (!stageState.lastEventSummary.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(EmeraldContainer)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Event: ${stageState.lastEventSummary}",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            color = OnEmeraldContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 2. Declarative Preview Canvas
        item {
            if (parsedTree == null) {
                StudioCard(modifier = Modifier.testTag("live_stage_empty_card")) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(CobaltContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = "Live Stage Empty",
                                tint = CobaltPrimary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Text("Ready for Instant IDE Previews", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Your IDE extension can push declarative JSON UI patches here in under 50ms—no Gradle rebuild or APK reinstall required. Widget interactions stream directly back to your IDE.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        MonospaceEndpointRow(
                            label = "HTTP Instant Render Endpoint",
                            value = "http://$localIp:$httpMcpPort/api/stage/render",
                            onCopied = { onCopyFeedback("Copied Stage Render URL") }
                        )
                        MonospaceEndpointRow(
                            label = "HTTP Hot Reload Trigger Endpoint",
                            value = "http://$localIp:$httpMcpPort/api/stage/reload",
                            onCopied = { onCopyFeedback("Copied Hot Reload URL") }
                        )
                        Button(
                            onClick = { onLoadSampleTemplate("kotlin_counter") },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("stage_try_sample_btn")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Load Interactive Sample Preview",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = parseOptionalColor(parsedTheme.optString("surface"), MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("live_stage_canvas")
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        RenderStageNode(
                            node = parsedTree,
                            state = parsedState,
                            theme = parsedTheme,
                            onInteraction = onStageInteraction
                        )
                    }
                }
            }
        }

        // 3. Raw JSON Inspector for IDE Extension Builders
        if (parsedTree != null) {
            item {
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
                            .clickable { rawJsonExpanded = !rawJsonExpanded }
                            .testTag("stage_raw_json_toggle"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Code, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Inspect Stage JSON & State",
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 12.sp,
                                color = TerminalCyan
                            )
                        }
                        Icon(
                            imageVector = if (rawJsonExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle raw JSON",
                            tint = TerminalTextPrimary
                        )
                    }

                    AnimatedVisibility(visible = rawJsonExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .height(220.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = "STATE:\n${parsedState.toString(2)}\n\nTREE:\n${parsedTree.toString(2)}",
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = TerminalTextPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricChip(label: String, value: String, highlight: Boolean = false) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = if (highlight) EmeraldContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (highlight) EmeraldLive else MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$label:",
                style = MaterialTheme.typography.labelSmall,
                color = if (highlight) OnEmeraldContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = value,
                fontFamily = JetBrainsMonoFamily,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (highlight) OnEmeraldContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenderStageNode(
    node: JSONObject,
    state: JSONObject,
    theme: JSONObject,
    onInteraction: (componentId: String, action: String, stateKey: String?, value: Any?) -> Unit,
    modifier: Modifier = Modifier
) {
    val type = node.optString("type", "column").lowercase()
    val id = node.optString("id").ifBlank { type }
    val pad = node.optInt("padding", 0).coerceIn(0, 48).dp
    val spacing = node.optInt("spacing", 8).coerceIn(0, 32).dp
    val primaryHex = theme.optString("primary").ifBlank { node.optString("color") }
    val primaryColor = parseOptionalColor(primaryHex, CobaltPrimary)

    when (type) {
        "column", "scroll_column" -> {
            val hAlign = when (node.optString("horizontal_alignment").lowercase()) {
                "center" -> Alignment.CenterHorizontally
                "end" -> Alignment.End
                else -> Alignment.Start
            }
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .let { m ->
                        val bg = parseNullableColor(node.optString("background"))
                        if (bg != null) m.background(bg, RoundedCornerShape(node.optInt("corner_radius", 8).dp)) else m
                    }
                    .padding(pad),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = hAlign
            ) {
                RenderChildren(node.optJSONArray("children"), state, theme, onInteraction)
            }
        }
        "row" -> {
            val vAlign = when (node.optString("vertical_alignment").lowercase()) {
                "top" -> Alignment.Top
                "bottom" -> Alignment.Bottom
                else -> Alignment.CenterVertically
            }
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(pad),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = vAlign
            ) {
                val children = node.optJSONArray("children")
                if (children != null) {
                    for (i in 0 until children.length()) {
                        val child = children.optJSONObject(i) ?: continue
                        val w = child.optDouble("weight", 0.0).toFloat()
                        val childMod = if (w > 0f) Modifier.weight(w) else Modifier
                        RenderStageNode(child, state, theme, onInteraction, childMod)
                    }
                }
            }
        }
        "flow_row" -> {
            FlowRow(
                modifier = modifier.fillMaxWidth().padding(pad),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing)
            ) {
                RenderChildren(node.optJSONArray("children"), state, theme, onInteraction)
            }
        }
        "card" -> {
            val corner = node.optInt("corner_radius", 12).coerceIn(0, 32).dp
            val bg = parseOptionalColor(node.optString("background"), MaterialTheme.colorScheme.surface)
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(corner),
                color = bg,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                tonalElevation = 1.dp
            ) {
                Column(
                    modifier = Modifier.padding(if (node.has("padding")) pad else 14.dp),
                    verticalArrangement = Arrangement.spacedBy(spacing)
                ) {
                    RenderChildren(node.optJSONArray("children"), state, theme, onInteraction)
                }
            }
        }
        "box" -> {
            val bg = parseOptionalColor(node.optString("background"), Color.Transparent)
            val corner = node.optInt("corner_radius", 10).coerceIn(0, 32).dp
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(corner))
                    .background(bg)
                    .padding(if (node.has("padding")) pad else 10.dp)
            ) {
                RenderChildren(node.optJSONArray("children"), state, theme, onInteraction)
            }
        }
        "text" -> {
            val rawText = resolveTemplate(node.optString("text", ""), state)
            val style = when (node.optString("style", "body").lowercase()) {
                "headline" -> MaterialTheme.typography.headlineSmall
                "title" -> MaterialTheme.typography.titleMedium
                "subtitle" -> MaterialTheme.typography.titleSmall
                "label" -> MaterialTheme.typography.labelMedium
                "mono" -> MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                else -> MaterialTheme.typography.bodyMedium
            }
            val textColor = parseOptionalColor(node.optString("color"), MaterialTheme.colorScheme.onSurface)
            Text(
                text = rawText,
                style = style,
                fontWeight = if (node.optBoolean("bold", false)) FontWeight.SemiBold else style.fontWeight,
                color = textColor,
                modifier = modifier
            )
        }
        "icon" -> {
            val iconVec = when (node.optString("name", "bolt").lowercase()) {
                "check" -> Icons.Default.CheckCircle
                "star" -> Icons.Default.Star
                "code" -> Icons.Default.Code
                "phone" -> Icons.Default.PhoneAndroid
                "play" -> Icons.Default.PlayArrow
                "refresh" -> Icons.Default.Refresh
                "warning" -> Icons.Default.Warning
                "info" -> Icons.Default.Info
                else -> Icons.Default.Bolt
            }
            val sz = node.optInt("size", 24).coerceIn(14, 64).dp
            Icon(
                imageVector = iconVec,
                contentDescription = node.optString("name", "icon"),
                tint = parseOptionalColor(node.optString("color"), primaryColor),
                modifier = modifier.size(sz)
            )
        }
        "image_base64" -> {
            val b64 = node.optString("data", "")
            val bmp = remember(b64) {
                runCatching {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
            }
            if (bmp != null) {
                val h = node.optInt("height", 160).coerceIn(48, 420).dp
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = node.optString("alt", "Stage image"),
                    contentScale = ContentScale.Crop,
                    modifier = modifier
                        .fillMaxWidth()
                        .height(h)
                        .clip(MaterialTheme.shapes.small)
                )
            }
        }
        "progress" -> {
            if (node.has("value")) {
                val progress = node.optDouble("value", 0.5).toFloat().coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    color = primaryColor,
                    modifier = modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(
                    color = primaryColor,
                    modifier = modifier.fillMaxWidth()
                )
            }
        }
        "divider" -> HorizontalDivider(modifier = modifier, color = MaterialTheme.colorScheme.outline)
        "spacer" -> {
            val h = node.optInt("height", 8).coerceIn(0, 64).dp
            val w = node.optInt("width", 0).coerceIn(0, 64).dp
            Spacer(modifier = Modifier.height(h).width(w))
        }
        "button" -> {
            val label = resolveTemplate(node.optString("text", "Action"), state)
            val stateKey = node.optString("state_key").takeIf { it.isNotBlank() }
            val incBy = node.optInt("increment_by", 0)
            Button(
                onClick = {
                    val nextVal: Any? = if (stateKey != null && incBy != 0) {
                        state.optInt(stateKey, 0) + incBy
                    } else null
                    onInteraction(id, "click", stateKey, nextVal)
                },
                colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
                modifier = modifier
                    .minimumInteractiveComponentSize()
                    .testTag("stage_widget_$id")
            ) {
                Text(label)
            }
        }
        "outlined_button" -> {
            val label = resolveTemplate(node.optString("text", "Action"), state)
            val stateKey = node.optString("state_key").takeIf { it.isNotBlank() }
            OutlinedButton(
                onClick = { onInteraction(id, "click", stateKey, node.opt("set_value")) },
                modifier = modifier
                    .minimumInteractiveComponentSize()
                    .testTag("stage_widget_$id")
            ) {
                Text(label)
            }
        }
        "text_field" -> {
            val stateKey = node.optString("state_key").ifBlank { id }
            val curVal = if (state.has(stateKey)) state.optString(stateKey, "") else node.optString("value", "")
            OutlinedTextField(
                value = curVal,
                onValueChange = { newText ->
                    onInteraction(id, "input_change", stateKey, newText)
                },
                label = { Text(resolveTemplate(node.optString("label", "Input"), state)) },
                placeholder = { Text(resolveTemplate(node.optString("placeholder", ""), state)) },
                singleLine = node.optBoolean("single_line", true),
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("stage_widget_$id")
            )
        }
        "switch" -> {
            val stateKey = node.optString("state_key").ifBlank { id }
            val checked = if (state.has(stateKey)) state.optBoolean(stateKey, false) else node.optBoolean("checked", false)
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = resolveTemplate(node.optString("label", id), state),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = checked,
                    onCheckedChange = { next ->
                        onInteraction(id, "toggle", stateKey, next)
                    },
                    modifier = Modifier.testTag("stage_widget_$id")
                )
            }
        }
        "chip" -> {
            val stateKey = node.optString("state_key").ifBlank { id }
            val selected = if (state.has(stateKey)) state.optBoolean(stateKey, false) else node.optBoolean("selected", false)
            FilterChip(
                selected = selected,
                onClick = { onInteraction(id, "chip_toggle", stateKey, !selected) },
                label = { Text(resolveTemplate(node.optString("label", id), state)) },
                modifier = modifier.testTag("stage_widget_$id")
            )
        }
        "slider" -> {
            val stateKey = node.optString("state_key").ifBlank { id }
            val min = node.optDouble("min", 0.0).toFloat()
            val max = node.optDouble("max", 100.0).toFloat().coerceAtLeast(min + 1f)
            val current = if (state.has(stateKey)) state.optDouble(stateKey, min.toDouble()).toFloat() else node.optDouble("value", min.toDouble()).toFloat()
            Column(modifier = modifier.fillMaxWidth()) {
                val labelText = resolveTemplate(node.optString("label", ""), state)
                if (labelText.isNotBlank()) {
                    Text("$labelText (${current.toInt()})", style = MaterialTheme.typography.labelMedium)
                }
                Slider(
                    value = current.coerceIn(min, max),
                    onValueChange = { next -> onInteraction(id, "slider_change", stateKey, next.toInt()) },
                    valueRange = min..max,
                    modifier = Modifier.testTag("stage_widget_$id")
                )
            }
        }
    }
}

@Composable
private fun RenderChildren(
    children: JSONArray?,
    state: JSONObject,
    theme: JSONObject,
    onInteraction: (componentId: String, action: String, stateKey: String?, value: Any?) -> Unit
) {
    if (children == null) return
    for (i in 0 until children.length()) {
        val child = children.optJSONObject(i) ?: continue
        RenderStageNode(child, state, theme, onInteraction)
    }
}

private fun resolveTemplate(raw: String, state: JSONObject): String {
    if (!raw.contains("{{")) return raw
    return Regex("\\{\\{([^}]+)\\}\\}").replace(raw) { match ->
        val key = match.groupValues[1].trim()
        if (state.has(key)) state.opt(key)?.toString() ?: "" else match.value
    }
}

private fun parseNullableColor(hex: String?): Color? {
    val clean = hex?.trim()?.takeIf { it.startsWith("#") } ?: return null
    return runCatching {
        Color(android.graphics.Color.parseColor(clean))
    }.getOrNull()
}

private fun parseOptionalColor(hex: String?, fallback: Color): Color {
    return parseNullableColor(hex) ?: fallback
}
