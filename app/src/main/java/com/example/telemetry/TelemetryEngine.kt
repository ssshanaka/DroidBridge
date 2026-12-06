package com.example.telemetry

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import androidx.core.content.ContextCompat
import com.example.data.repository.BridgeRepository
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.PerfSnapshot
import com.example.protocol.UnifiedLogEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

class TelemetryEngine(
    private val context: Context,
    private val repository: BridgeRepository,
    private val onEmitLogToBridge: (UnifiedLogEvent) -> Unit,
    private val onEmitPerfToBridge: (PerfSnapshot) -> Unit,
    private val onEmitCrashToBridge: (UnifiedLogEvent) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var logcatJob: Job? = null
    private var perfJob: Job? = null
    private var backendPollJob: Job? = null
    private var logcatProcess: java.lang.Process? = null

    private val _logs = MutableStateFlow<List<UnifiedLogEvent>>(emptyList())
    val logs: StateFlow<List<UnifiedLogEvent>> = _logs.asStateFlow()

    private val _bufferedOfflineCount = MutableStateFlow(0)
    val bufferedOfflineCount: StateFlow<Int> = _bufferedOfflineCount.asStateFlow()

    private val _perfSnapshot = MutableStateFlow(
        PerfSnapshot(
            usedMemoryMb = 0,
            totalMemoryMb = 0,
            jvmHeapMb = 0,
            cpuLoadPercent = 0f,
            droppedFramePercent = 0f,
            avgFrameTimeMs = 16.6f,
            networkRxKbPerSec = 0f,
            networkTxKbPerSec = 0f
        )
    )
    val perfSnapshot: StateFlow<PerfSnapshot> = _perfSnapshot.asStateFlow()

    private val _hasSystemLogcatPermission = MutableStateFlow(checkReadLogsPermission())
    val hasSystemLogcatPermission: StateFlow<Boolean> = _hasSystemLogcatPermission.asStateFlow()

    private val offlineReplayQueue = ArrayDeque<UnifiedLogEvent>()
    private val queueLock = Any()

    // Frame jank tracking
    @Volatile private var frameCount = 0
    @Volatile private var droppedFrames = 0
    @Volatile private var accumulatedFrameMs = 0f
    @Volatile private var lastFrameNanos = 0L
    @Volatile private var trackingFrames = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!trackingFrames) return
            if (lastFrameNanos != 0L) {
                val deltaMs = (frameTimeNanos - lastFrameNanos) / 1_000_000f
                frameCount++
                accumulatedFrameMs += deltaMs
                if (deltaMs > 20f) {
                    droppedFrames++
                }
            }
            lastFrameNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val pollHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    private val logcatRegex = Regex(
        "^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s+(\\d+)\\s+\\d+\\s+([VDIWEF])\\s+([^:]+):\\s*(.*)$"
    )

    fun start(hasActiveIdeConnection: () -> Boolean) {
        refreshPermissions()
        installCrashHook()
        collectHistoricalExitReasons()
        startLogcatStream(hasActiveIdeConnection)
        startPerformanceSampler()
        startFrameMonitor()
        startBackendDebugPoller(hasActiveIdeConnection)
    }

    fun refreshPermissions() {
        _hasSystemLogcatPermission.value = checkReadLogsPermission()
    }

    private fun checkReadLogsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_LOGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun installCrashHook() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val stack = throwable.stackTraceToString().take(3000)
            val event = UnifiedLogEvent(
                channel = LogChannel.CRASH,
                level = LogLevel.ERROR,
                tag = "UncaughtException",
                processName = context.packageName,
                message = "Thread ${thread.name}: ${throwable::class.java.simpleName}: ${throwable.message}\n$stack"
            )
            appendLog(event, isIdeConnected = true)
            onEmitCrashToBridge(event)
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun collectHistoricalExitReasons() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        scope.launch {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val reasons = am.getHistoricalProcessExitReasons(null, 0, 10)
                reasons.forEach { info ->
                    val isCrashOrAnr = info.reason == ApplicationExitInfo.REASON_CRASH ||
                        info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        info.reason == ApplicationExitInfo.REASON_ANR
                    if (isCrashOrAnr) {
                        val reasonName = when (info.reason) {
                            ApplicationExitInfo.REASON_ANR -> "ANR"
                            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native Crash"
                            else -> "App Crash"
                        }
                        val traceText = runCatching {
                            info.traceInputStream?.bufferedReader()?.readText()?.take(1200)
                        }.getOrNull()
                        val event = UnifiedLogEvent(
                            timestampMs = info.timestamp,
                            channel = LogChannel.CRASH,
                            level = LogLevel.ERROR,
                            tag = reasonName,
                            processName = info.processName,
                            message = "${info.description ?: reasonName} (status=${info.status})${if (!traceText.isNullOrBlank()) "\n$traceText" else ""}"
                        )
                        appendLog(event, isIdeConnected = false)
                    }
                }
            }
        }
    }

    private fun startLogcatStream(hasActiveIdeConnection: () -> Boolean) {
        logcatJob?.cancel()
        logcatJob = scope.launch {
            while (isActive) {
                try {
                    val cmd = arrayOf("logcat", "-v", "threadtime", "-T", "40")
                    val proc = Runtime.getRuntime().exec(cmd)
                    logcatProcess = proc
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            val event = parseLogcatLine(line)
                            val connected = hasActiveIdeConnection()
                            appendLog(event, connected)
                            if (connected) {
                                onEmitLogToBridge(event)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    appendLog(
                        UnifiedLogEvent(
                            channel = LogChannel.LOGCAT,
                            level = LogLevel.WARN,
                            tag = "LogcatReader",
                            processName = context.packageName,
                            message = "Logcat stream restarting: ${t.message}"
                        ),
                        isIdeConnected = false
                    )
                }
                delay(1500L)
            }
        }
    }

    private fun parseLogcatLine(line: String): UnifiedLogEvent {
        val match = logcatRegex.matchEntire(line)
        return if (match != null) {
            val pid = match.groupValues[1]
            val level = LogLevel.fromCode(match.groupValues[2])
            val tag = match.groupValues[3].trim()
            val msg = match.groupValues[4]
            UnifiedLogEvent(
                channel = LogChannel.LOGCAT,
                level = level,
                tag = tag,
                processName = "pid:$pid",
                message = msg
            )
        } else {
            UnifiedLogEvent(
                channel = LogChannel.LOGCAT,
                level = LogLevel.INFO,
                tag = "System",
                processName = context.packageName,
                message = line
            )
        }
    }

    private fun startPerformanceSampler() {
        perfJob?.cancel()
        perfJob = scope.launch {
            var lastRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
            var lastTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
            var lastCpuMs = Process.getElapsedCpuTime()
            var lastWallMs = System.currentTimeMillis()
            var tickCounter = 0

            while (isActive) {
                delay(2000L)
                val nowWall = System.currentTimeMillis()
                val wallDelta = (nowWall - lastWallMs).coerceAtLeast(1L)
                lastWallMs = nowWall

                val nowCpu = Process.getElapsedCpuTime()
                val cpuDelta = (nowCpu - lastCpuMs).coerceAtLeast(0L)
                lastCpuMs = nowCpu
                val cpuPct = ((cpuDelta.toFloat() / wallDelta.toFloat()) * 100f)
                    .coerceIn(0f, 100f)

                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                val totalMb = memInfo.totalMem / (1024L * 1024L)
                val usedMb = (memInfo.totalMem - memInfo.availMem) / (1024L * 1024L)

                val runtime = Runtime.getRuntime()
                val jvmHeapMb = ((runtime.totalMemory() - runtime.freeMemory()) +
                    Debug.getNativeHeapAllocatedSize()) / (1024L * 1024L)

                val curRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
                val curTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
                val rxKbps = ((curRx - lastRx).coerceAtLeast(0L) / 1024f) / (wallDelta / 1000f)
                val txKbps = ((curTx - lastTx).coerceAtLeast(0L) / 1024f) / (wallDelta / 1000f)
                lastRx = curRx
                lastTx = curTx

                val fCount = frameCount.coerceAtLeast(1)
                val dropPct = (droppedFrames.toFloat() / fCount) * 100f
                val avgFrame = accumulatedFrameMs / fCount
                frameCount = 0
                droppedFrames = 0
                accumulatedFrameMs = 0f

                val snapshot = PerfSnapshot(
                    timestampMs = nowWall,
                    usedMemoryMb = usedMb,
                    totalMemoryMb = totalMb,
                    jvmHeapMb = jvmHeapMb,
                    cpuLoadPercent = cpuPct,
                    droppedFramePercent = dropPct,
                    avgFrameTimeMs = if (avgFrame > 0f) avgFrame else 16.6f,
                    networkRxKbPerSec = rxKbps,
                    networkTxKbPerSec = txKbps
                )
                _perfSnapshot.value = snapshot
                onEmitPerfToBridge(snapshot)

                tickCounter++
                if (tickCounter % 5 == 0) {
                    appendLog(
                        UnifiedLogEvent(
                            channel = LogChannel.PERF,
                            level = if (dropPct > 15f) LogLevel.WARN else LogLevel.DEBUG,
                            tag = "PerfMonitor",
                            processName = context.packageName,
                            message = "RAM ${usedMb}/${totalMb}MB | Heap ${jvmHeapMb}MB | CPU ${"%.1f".format(cpuPct)}% | Drop ${"%.1f".format(dropPct)}% | Net ↓${"%.1f".format(rxKbps)} ↑${"%.1f".format(txKbps)} KB/s"
                        ),
                        isIdeConnected = false
                    )
                }
            }
        }
    }

    private fun startFrameMonitor() {
        trackingFrames = true
        mainHandler.post {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun startBackendDebugPoller(hasActiveIdeConnection: () -> Boolean) {
        backendPollJob?.cancel()
        backendPollJob = scope.launch {
            while (isActive) {
                val url = repository.settings.first().backendDebugUrl
                if (url.isNotBlank()) {
                    runCatching {
                        val req = Request.Builder().url(url).get().build()
                        pollHttpClient.newCall(req).execute().use { resp ->
                            val body = resp.body?.string()?.take(600) ?: ""
                            val event = UnifiedLogEvent(
                                channel = LogChannel.BACKEND,
                                level = if (resp.isSuccessful) LogLevel.INFO else LogLevel.WARN,
                                tag = "DebugHTTP",
                                processName = url,
                                message = "HTTP ${resp.code}: $body"
                            )
                            val connected = hasActiveIdeConnection()
                            appendLog(event, connected)
                            if (connected) onEmitLogToBridge(event)
                        }
                    }
                }
                delay(5000L)
            }
        }
    }

    fun recordExternalLog(event: UnifiedLogEvent, isIdeConnected: Boolean) {
        appendLog(event, isIdeConnected)
        if (isIdeConnected) {
            onEmitLogToBridge(event)
        }
    }

    fun replayBufferedLogs(): Int {
        val batch = synchronized(queueLock) {
            val items = offlineReplayQueue.toList()
            offlineReplayQueue.clear()
            _bufferedOfflineCount.value = 0
            items
        }
        batch.forEach { onEmitLogToBridge(it) }
        return batch.size
    }

    fun clearLogs() {
        _logs.value = emptyList()
        synchronized(queueLock) {
            offlineReplayQueue.clear()
            _bufferedOfflineCount.value = 0
        }
    }

    private fun appendLog(event: UnifiedLogEvent, isIdeConnected: Boolean) {
        scope.launch {
            val maxSize = repository.settings.first().maxLogBufferSize
            _logs.update { current ->
                (listOf(event) + current).take(maxSize)
            }
            repository.persistLogIfEnabled(event, isIdeConnected)
        }
        if (!isIdeConnected) {
            synchronized(queueLock) {
                if (offlineReplayQueue.size >= 300) {
                    offlineReplayQueue.removeFirst()
                }
                offlineReplayQueue.addLast(event)
                _bufferedOfflineCount.value = offlineReplayQueue.size
            }
        }
    }

    fun stop() {
        trackingFrames = false
        mainHandler.post { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        logcatJob?.cancel()
        perfJob?.cancel()
        backendPollJob?.cancel()
        runCatching { logcatProcess?.destroy() }
        logcatProcess = null
    }
}
