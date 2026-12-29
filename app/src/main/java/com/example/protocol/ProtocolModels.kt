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
    VSCODE("VS Code"),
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
    const val STREAM_SCREEN = "stream_screen"
    const val INJECT_TAP = "inject_tap"
    const val INJECT_SWIPE = "inject_swipe"
    const val INJECT_LONG_PRESS = "inject_long_press"
    const val INJECT_TEXT = "inject_text"
    const val PRESS_KEY = "press_key"
    const val HOT_UI_PATCH = "hot_ui_patch"
    const val HOT_RELOAD_TRIGGER = "hot_reload_trigger"
    const val REQUEST_LOGS = "request_logs"
    const val PAIR_REQUEST = "pair_request"
    const val AUTH = "auth"
    const val AGENT_LOG = "agent_log"
    const val PING = "ping"
    const val INSPECT_UI_TREE = "inspect_ui_tree"
    const val AUDIT_UI_LAYOUT = "audit_ui_layout"
    const val GET_APP_STATE = "get_app_state"
    const val GET_APP_EVENTS = "get_app_events"
    const val WAIT_FOR_APP_EVENT = "wait_for_app_event"
    const val GET_CLIPBOARD = "get_clipboard"
    const val SET_CLIPBOARD = "set_clipboard"
    const val TAP_TEXT = "tap_text"
    const val TAP_NODE = "tap_node"
    const val DOUBLE_TAP_ELEMENT = "double_tap_element"
    const val LONG_PRESS_ELEMENT = "long_press_element"
    const val DRAG_AND_DROP = "drag_and_drop"
    const val TYPE_INTO_FIELD = "type_into_field"
    const val SCROLL_ACTION = "scroll_action"
    const val WAIT_FOR_ELEMENT = "wait_for_element"
    const val WAIT_FOR_IDLE = "wait_for_idle"
    const val WAIT_UNTIL_GONE = "wait_until_gone"
    const val SCROLL_TO_TEXT = "scroll_to_text"
    const val ASSERT_ELEMENT_STATE = "assert_element_state"
    const val OPEN_DEEP_LINK = "open_deep_link"
    const val SEND_APP_BROADCAST = "send_app_broadcast"

    // App -> IDE
    const val INSTALL_STATUS = "install_status"
    const val LOGCAT_CHUNK = "logcat_chunk"
    const val CRASH_REPORT = "crash_report"
    const val SCREENSHOT_DATA = "screenshot_data"
    const val SCREEN_RECORD = "screen_record"
    const val STREAM_STATUS = "stream_status"
    const val STAGE_INTERACTION = "stage_interaction"
    const val PERF_METRICS = "perf_metrics"
    const val CONNECTION_STATUS = "connection_status"
    const val PAIR_RESPONSE = "pair_response"
    const val PONG = "pong"
    const val COMMAND_ACK = "command_ack"
    const val APP_EVENT = "app_event"
}

data class StageRenderState(
    val revision: Int = 0,
    val title: String = "Live Stage",
    val treeJson: String = "",
    val stateJson: String = "{}",
    val themeJson: String = "{}",
    val renderTimeMs: Long = 0L,
    val sourceIde: String = "",
    val framework: String = "compose_json",
    val updatedAtMs: Long = 0L,
    val lastEventSummary: String? = null
)

object BinaryFrameHeader {
    val MAGIC = byteArrayOf(0x44, 0x42, 0x50, 0x4B) // "DBPK"
    const val TYPE_METADATA: Byte = 0x01
    const val TYPE_CHUNK: Byte = 0x02
    const val TYPE_FINISH: Byte = 0x03
}

object DbsfFrameHeader {
    val MAGIC = byteArrayOf(0x44, 0x42, 0x53, 0x46) // "DBSF"
    const val HEADER_SIZE = 16

    fun encodeFrame(width: Int, height: Int, timestampMs: Long, jpegBytes: ByteArray): ByteArray {
        val out = ByteArray(HEADER_SIZE + jpegBytes.size)
        val buf = java.nio.ByteBuffer.wrap(out)
        buf.put(MAGIC)
        buf.putShort((width and 0xFFFF).toShort())
        buf.putShort((height and 0xFFFF).toShort())
        buf.putLong(timestampMs)
        buf.put(jpegBytes)
        return out
    }
}

