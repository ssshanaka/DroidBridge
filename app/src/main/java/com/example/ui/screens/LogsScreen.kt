package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.preferences.TargetFrameworkPreset
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.UnifiedLogEvent
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.TerminalAmber
import com.example.ui.theme.TerminalBackground
import com.example.ui.theme.TerminalCyan
import com.example.ui.theme.TerminalEmerald
import com.example.ui.theme.TerminalRose
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalTextMuted
import com.example.ui.theme.TerminalTextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    logs: List<UnifiedLogEvent>,
    bufferedOfflineCount: Int,
    frameworkPreset: TargetFrameworkPreset,
    targetPackage: String,
    logsFocusTrigger: Int = 0,
    onSelectFramework: (TargetFrameworkPreset) -> Unit,
    onReplayBuffered: () -> Unit,
    onExportLogs: (List<UnifiedLogEvent>) -> Unit,
    onClearLogs: () -> Unit,
    onCopiedFeedback: (String) -> Unit
) {
    var selectedChannel by remember { mutableStateOf<LogChannel?>(null) }
    var minLevel by remember { mutableStateOf(LogLevel.VERBOSE) }
    var applyFrameworkFilter by remember { mutableStateOf(false) }
    var applyPackageFilter by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isPaused by remember { mutableStateOf(false) }
    var pausedSnapshot by remember { mutableStateOf<List<UnifiedLogEvent>>(emptyList()) }
    var expandedLogId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(logsFocusTrigger) {
        if (logsFocusTrigger > 0 && targetPackage.isNotBlank()) {
            applyPackageFilter = true
            selectedChannel = null
        }
    }

    val activeSource = if (isPaused) pausedSnapshot else logs
    val filteredLogs = remember(
        activeSource,
        selectedChannel,
        minLevel,
        searchQuery,
        applyFrameworkFilter,
        applyPackageFilter,
        frameworkPreset,
        targetPackage
    ) {
        val q = searchQuery.trim()
        val presetTags = frameworkPreset.logFilterTags
        val pkgTrim = targetPackage.trim()
        val pkgShort = pkgTrim.substringAfterLast('.')
        activeSource.filter { evt ->
            val matchesChannel = selectedChannel == null || evt.channel == selectedChannel
            val matchesLevel = evt.level.priority >= minLevel.priority
            val matchesQuery = q.isEmpty() ||
                evt.tag.contains(q, ignoreCase = true) ||
                evt.message.contains(q, ignoreCase = true) ||
                evt.processName.contains(q, ignoreCase = true)
            val matchesFramework = !applyFrameworkFilter || presetTags.isEmpty() ||
                presetTags.any { tag -> evt.tag.contains(tag, ignoreCase = true) || evt.message.contains(tag, ignoreCase = true) } ||
                evt.channel == LogChannel.CRASH || evt.channel == LogChannel.PERF
            val matchesPackage = !applyPackageFilter || pkgTrim.isEmpty() ||
                evt.processName.contains(pkgTrim, ignoreCase = true) ||
                evt.message.contains(pkgTrim, ignoreCase = true) ||
                (pkgShort.isNotBlank() && evt.tag.contains(pkgShort, ignoreCase = true)) ||
                evt.channel == LogChannel.CRASH
            matchesChannel && matchesLevel && matchesQuery && matchesFramework && matchesPackage
        }
    }

    val channelTabs = listOf<LogChannel?>(null) + LogChannel.entries
    val selectedTabIndex = channelTabs.indexOf(selectedChannel).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header + Toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live Telemetry Stream",
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${filteredLogs.size} events • ${if (isPaused) "Paused" else "Streaming"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        if (!isPaused) {
                            pausedSnapshot = logs
                        }
                        isPaused = !isPaused
                    },
                    modifier = Modifier.testTag("logs_pause_btn")
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (isPaused) "Resume stream" else "Pause stream"
                    )
                }
                IconButton(
                    onClick = onReplayBuffered,
                    modifier = Modifier.testTag("logs_replay_btn")
                ) {
                    BadgedBox(
                        badge = {
                            if (bufferedOfflineCount > 0) {
                                Badge { Text(bufferedOfflineCount.coerceAtMost(99).toString()) }
                            }
                        }
                    ) {
                        Icon(Icons.Default.Replay, contentDescription = "Replay buffered logs")
                    }
                }
                IconButton(
                    onClick = { onExportLogs(filteredLogs) },
                    modifier = Modifier.testTag("logs_export_btn")
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Export logs")
                }
                IconButton(
                    onClick = onClearLogs,
                    modifier = Modifier.testTag("logs_clear_btn")
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs")
                }
            }
        }

        // Channel Tabs
        ScrollableTabRow(
            selectedTabIndex = selectedTabIndex,
            edgePadding = 0.dp,
            containerColor = Color.Transparent
        ) {
            channelTabs.forEach { channel ->
                Tab(
                    selected = selectedChannel == channel,
                    onClick = { selectedChannel = channel },
                    text = {
                        Text(
                            text = channel?.label ?: "All",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        // Search + Level Filter Pills
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text("Filter by tag, message, or process...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("logs_search_input")
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (targetPackage.isNotBlank()) {
                val shortPkg = targetPackage.substringAfterLast('.')
                FilterChip(
                    selected = applyPackageFilter,
                    onClick = { applyPackageFilter = !applyPackageFilter },
                    label = { Text("App: $shortPkg", maxLines = 1, softWrap = false) },
                    modifier = Modifier.testTag("log_package_filter_chip")
                )
            }
            if (frameworkPreset != TargetFrameworkPreset.ALL) {
                FilterChip(
                    selected = applyFrameworkFilter,
                    onClick = { applyFrameworkFilter = !applyFrameworkFilter },
                    label = { Text("${frameworkPreset.shortLabel} Filter", maxLines = 1, softWrap = false) },
                    modifier = Modifier.testTag("log_framework_filter_chip")
                )
            }
            TargetFrameworkPreset.entries.forEach { preset ->
                if (preset != frameworkPreset && preset != TargetFrameworkPreset.ALL) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSelectFramework(preset)
                            applyFrameworkFilter = true
                        },
                        label = { Text(preset.shortLabel, maxLines = 1, softWrap = false) }
                    )
                }
            }
            LogLevel.entries.forEach { lvl ->
                FilterChip(
                    selected = minLevel == lvl,
                    onClick = { minLevel = lvl },
                    label = { Text("${lvl.code}+", fontFamily = JetBrainsMonoFamily, maxLines = 1, softWrap = false) },
                    modifier = Modifier.testTag("log_level_chip_${lvl.code}")
                )
            }
        }

        // High-Contrast Monospace Terminal Viewport
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(MaterialTheme.shapes.medium)
                .background(TerminalBackground)
        ) {
            if (filteredLogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No matching log events yet.\nUse Dashboard → Test Log or trigger app activity to observe real-time output.",
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = TerminalTextMuted
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredLogs, key = { it.id }) { event ->
                        TerminalLogRow(
                            event = event,
                            expanded = expandedLogId == event.id,
                            onToggleExpand = {
                                expandedLogId = if (expandedLogId == event.id) null else event.id
                            },
                            onCopiedFeedback = onCopiedFeedback
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalLogRow(
    event: UnifiedLogEvent,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopiedFeedback: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val timeText = remember(event.timestampMs) {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(event.timestampMs))
    }
    val levelColor = when (event.level) {
        LogLevel.ERROR -> TerminalRose
        LogLevel.WARN -> TerminalAmber
        LogLevel.INFO -> TerminalEmerald
        LogLevel.DEBUG -> TerminalCyan
        LogLevel.VERBOSE -> TerminalTextMuted
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraSmall)
            .background(if (expanded) TerminalSurface else Color.Transparent)
            .clickable { onToggleExpand() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = timeText,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 10.sp,
                color = TerminalTextMuted
            )
            Text(
                text = event.level.code,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = levelColor
            )
            Text(
                text = "[${event.channel.wireName}/${event.tag}]",
                fontFamily = JetBrainsMonoFamily,
                fontSize = 11.sp,
                color = TerminalCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = event.message,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = TerminalTextPrimary,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis
        )
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = Color(0xFF334155))
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "proc: ${event.processName}",
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    color = TerminalTextMuted
                )
                Text(
                    text = "Copy Entry",
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                    color = TerminalCyan,
                    modifier = Modifier
                        .clickable {
                            clipboard.setText(AnnotatedString("$timeText ${event.level.code}/${event.tag}: ${event.message}"))
                            onCopiedFeedback("Copied log entry")
                        }
                        .padding(4.dp)
                )
            }
        }
    }
}
