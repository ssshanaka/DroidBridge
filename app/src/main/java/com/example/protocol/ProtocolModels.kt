package com.example.protocol

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

enum class LogChannel(val wireName: String, val label: String) {
    LOGCAT("logcat", "Logcat"),
    BACKEND("backend", "Backend"),
    CRASH("crash", "Crash/ANR"),
    PERF("perf", "Perf"),
    AGENT("agent", "Agent")
}

enum class LogLevel(val code: String, val priority: Int) {
    VERBOSE("V", 0),
    DEBUG("D", 1),
    INFO("I", 2),
    WARN("W", 3),
    ERROR("E", 4);

    companion object {
        fun fromCode(code: String): LogLevel {
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: INFO
        }
    }
}

enum class ConnectionMode(val label: String) {
    INBOUND("Device Server"),
    OUTBOUND("IDE Client"),
    USB_TETHER("USB Relay")
}

enum class IdeFlavor(val displayName: String) {
    ANTIGRAVITY("Antigravity Agent"),
    CURSOR("Cursor"),
    OPENCODE("OpenCode"),
    CUSTOM("Custom MCP/WS")
}

@JsonClass(generateAdapter = true)
data class UnifiedLogEvent(
    val id: Long = System.nanoTime(),
    val timestampMs: Long = System.currentTimeMillis(),
    val channel: LogChannel = LogChannel.LOGCAT,
    val level: LogLevel = LogLevel.INFO,
    val tag: String = "DroidBridge",
    val processName: String = "com.example",
    val message: String,
    val metadataJson: String? = null
)

@JsonClass(generateAdapter = true)
data class PerfSnapshot(
    val timestampMs: Long = System.currentTimeMillis(),
    val usedMemoryMb: Long,
    val totalMemoryMb: Long,
    val jvmHeapMb: Long,
    val cpuLoadPercent: Float,
    val droppedFramePercent: Float,
    val avgFrameTimeMs: Float,
    val networkRxKbPerSec: Float,
    val networkTxKbPerSec: Float
)

@JsonClass(generateAdapter = true)
data class DiscoveredIdePeer(
    val serviceName: String,
    val host: String,
    val port: Int,
    val serviceType: String,
    val ideFlavor: IdeFlavor,
    val endpointUrl: String,
    val discoveredAt: Long = System.currentTimeMillis()
)

@JsonClass(generateAdapter = true)
data class ActiveSessionInfo(
    val sessionId: String,
    val ideName: String,
    val ideType: String,
    val endpoint: String,
    val mode: ConnectionMode,
    val connectedAtMs: Long,
    val latencyMs: Long = 0L,
    val isAuthenticated: Boolean = false
)

@JsonClass(generateAdapter = true)
data class PendingApkInstall(
    val transferId: String,
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val totalSizeBytes: Long,
    val apkPaths: List<String>,
    val requestedPermissions: List<String>,
    val isUpdate: Boolean,
    val autoLaunchRequested: Boolean,
    val sourceIde: String,
    val receivedAtMs: Long = System.currentTimeMillis()
)

@JsonClass(generateAdapter = true)
data class ProtocolEnvelope(
    val type: String,
    @Json(name = "request_id") val requestId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val payload: Map<String, Any?> = emptyMap()
)

object ProtocolTypes {
    // IDE -> App
    const val INSTALL_APK = "install_apk"
    const val LAUNCH_APP = "launch_app"
    const val STOP_APP = "stop_app"
    const val CLEAR_DATA = "clear_data"
    const val SCREENSHOT = "screenshot"
    const val RECORD_SCREEN = "record_screen"
    const val INJECT_TAP = "inject_tap"
    const val INJECT_TEXT = "inject_text"
    const val REQUEST_LOGS = "request_logs"
    const val PAIR_REQUEST = "pair_request"
    const val AUTH = "auth"
    const val AGENT_LOG = "agent_log"
    const val PING = "ping"

    // App -> IDE
    const val INSTALL_STATUS = "install_status"
    const val LOGCAT_CHUNK = "logcat_chunk"
    const val CRASH_REPORT = "crash_report"
    const val SCREENSHOT_DATA = "screenshot_data"
    const val SCREEN_RECORD = "screen_record"
    const val PERF_METRICS = "perf_metrics"
    const val CONNECTION_STATUS = "connection_status"
    const val PAIR_RESPONSE = "pair_response"
    const val PONG = "pong"
    const val COMMAND_ACK = "command_ack"
}

object BinaryFrameHeader {
    val MAGIC = byteArrayOf(0x44, 0x42, 0x50, 0x4B) // "DBPK"
    const val TYPE_METADATA: Byte = 0x01
    const val TYPE_CHUNK: Byte = 0x02
    const val TYPE_FINISH: Byte = 0x03
}
