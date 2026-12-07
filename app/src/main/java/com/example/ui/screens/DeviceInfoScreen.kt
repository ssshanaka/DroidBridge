package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.protocol.PerfSnapshot
import com.example.service.InstalledAppSummary
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.viewmodel.DeviceTelemetryUi

@Composable
fun DeviceInfoScreen(
    device: DeviceTelemetryUi,
    perf: PerfSnapshot,
    launchableApps: List<InstalledAppSummary>,
    onLaunchApp: (String) -> Unit,
    onStopApp: (String) -> Unit,
    onClearData: (String) -> Unit
) {
    val ramProgress = if (perf.totalMemoryMb > 0) {
        (perf.usedMemoryMb.toFloat() / perf.totalMemoryMb.toFloat()).coerceIn(0f, 1f)
    } else 0f

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "Device & Performance",
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Hardware & OS Summary
        item {
            StudioCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = CobaltPrimary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = device.model,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Android ${device.androidVersion} (API ${device.apiLevel})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))

                InfoKeyValueRow("Display", "${device.resolution} (${device.densityDpi} dpi)")
                InfoKeyValueRow("Supported ABIs", device.abis, maxValueLines = 2)
            }
        }

        // Network & Battery Status
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StudioCard(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Wifi, contentDescription = null, tint = CobaltPrimary, modifier = Modifier.size(20.dp))
                        Text("Link", style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
                    }
                    Spacer(Modifier.height(8.dp))
                    StatusPill(
                        label = device.networkTransport,
                        isLive = device.networkTransport != "Offline"
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = device.localIp,
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                StudioCard(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.BatteryChargingFull, contentDescription = null, tint = CobaltPrimary, modifier = Modifier.size(20.dp))
                        Text("Power", style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "${device.batteryPercent}%",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        text = "${if (device.isCharging) "Charging" else "Battery"} • ${"%.1f".format(device.batteryTempC)}°C",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Live Performance Metrics
        item {
            StudioCard(modifier = Modifier.testTag("perf_metrics_card")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = CobaltPrimary)
                    Text(
                        text = "Live Performance Telemetry",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("System Memory", style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false)
                    Text(
                        "${perf.usedMemoryMb} / ${perf.totalMemoryMb} MB",
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { ramProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                )

                Spacer(Modifier.height(14.dp))
                InfoKeyValueRow("App Heap + Native", "${perf.jvmHeapMb} MB")
                InfoKeyValueRow("Process CPU Load", "${"%.1f".format(perf.cpuLoadPercent)}%")
                InfoKeyValueRow(
                    "Frame Timing",
                    "${"%.1f".format(perf.avgFrameTimeMs)} ms • ${"%.1f".format(perf.droppedFramePercent)}% jank"
                )
                InfoKeyValueRow(
                    "Network I/O",
                    "↓${"%.1f".format(perf.networkRxKbPerSec)} ↑${"%.1f".format(perf.networkTxKbPerSec)} KB/s"
                )
            }
        }

        // Installed Apps Control List
        item {
            Text(
                "Installed Launchable Apps (${launchableApps.size})",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        items(launchableApps.take(25), key = { it.packageName }) { app ->
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.appName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${app.packageName} • v${app.versionName}",
                            fontFamily = JetBrainsMonoFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row {
                        FilledTonalIconButton(onClick = { onLaunchApp(app.packageName) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Launch ${app.appName}")
                        }
                        IconButton(onClick = { onStopApp(app.packageName) }) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop ${app.appName}")
                        }
                        IconButton(onClick = { onClearData(app.packageName) }) {
                            Icon(Icons.Default.CleaningServices, contentDescription = "Clear ${app.appName} data")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoKeyValueRow(label: String, value: String, maxValueLines: Int = 1) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.42f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            fontFamily = JetBrainsMonoFamily,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = maxValueLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.58f)
        )
    }
}
