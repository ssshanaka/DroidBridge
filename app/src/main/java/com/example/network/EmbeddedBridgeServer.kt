package com.example.network

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.data.repository.BridgeRepository
import com.example.protocol.ActiveSessionInfo
import com.example.protocol.BinaryFrameHeader
import com.example.protocol.ConnectionMode
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.ProtocolTypes
import com.example.protocol.UnifiedLogEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class BinaryTransferBuffer(
    val transferId: String,
    val sourceIde: String,
    val packageName: String?,
    val autoLaunch: Boolean,
    val totalSplits: Int,
    val splitFiles: ConcurrentHashMap<Int, File> = ConcurrentHashMap()
)

class EmbeddedBridgeServer(
    private val context: Context,
    private val repository: BridgeRepository,
    private val mcpHandler: McpServerHandler,
    private val dispatcher: BridgeCommandDispatcher,
    private val onApkBundleReady: suspend (transferId: String, apkFiles: List<File>, packageName: String?, autoLaunch: Boolean, sourceIde: String) -> Unit,
    private val onExternalLogIngested: (UnifiedLogEvent) -> Unit
) {
    private var serverScope: CoroutineScope? = null
    private var wsServerSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _boundWsPort = MutableStateFlow(8765)
    val boundWsPort: StateFlow<Int> = _boundWsPort.asStateFlow()

    private val _boundHttpPort = MutableStateFlow(8766)
    val boundHttpPort: StateFlow<Int> = _boundHttpPort.asStateFlow()

    private val _tlsActive = MutableStateFlow(false)
    val tlsActive: StateFlow<Boolean> = _tlsActive.asStateFlow()

    private val _inboundSessions = MutableStateFlow<List<ActiveSessionInfo>>(emptyList())
    val inboundSessions: StateFlow<List<ActiveSessionInfo>> = _inboundSessions.asStateFlow()

    private val _serverError = MutableStateFlow<String?>(null)
    val serverError: StateFlow<String?> = _serverError.asStateFlow()

    private val _protocolEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val protocolEvents: SharedFlow<String> = _protocolEvents.asSharedFlow()

    private val wsClients = ConcurrentHashMap<String, WsClientConnection>()
    private val sseClients = CopyOnWriteArrayList<SseClientConnection>()
    private val binaryTransfers = ConcurrentHashMap<String, BinaryTransferBuffer>()

    @Volatile
    private var trustUsbLoopback: Boolean = true

    fun setTrustUsbLoopback(enabled: Boolean) {
        trustUsbLoopback = enabled
    }

    private fun isLoopbackAddress(ip: String): Boolean {
        return ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1" || ip.startsWith("127.")
    }

    fun start(wsPort: Int, httpMcpPort: Int, tlsEnabled: Boolean, trustUsb: Boolean = trustUsbLoopback) {
        stop()
        trustUsbLoopback = trustUsb
        _serverError.value = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serverScope = scope
        _boundWsPort.value = wsPort
        _boundHttpPort.value = httpMcpPort
        _tlsActive.value = tlsEnabled

        scope.launch {
            try {
                wsServerSocket = if (tlsEnabled) {
                    val sslCtx = LocalTlsHelper.getOrCreateServerSslContext(context)
                    sslCtx.serverSocketFactory.createServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress("0.0.0.0", wsPort))
                    }
                } else {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress("0.0.0.0", wsPort))
                    }
                }

                httpServerSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", httpMcpPort))
                }

                _isRunning.value = true
                launch { acceptLoop(wsServerSocket!!, isWsPort = true, scope = scope) }
                launch { acceptLoop(httpServerSocket!!, isWsPort = false, scope = scope) }
            } catch (t: Throwable) {
                Log.e("EmbeddedBridgeServer", "Failed to start server", t)
                _serverError.value = t.message ?: "Port binding failed"
                _isRunning.value = false
            }
        }
    }

    private suspend fun acceptLoop(serverSocket: ServerSocket, isWsPort: Boolean, scope: CoroutineScope) {
        while (scope.isActive && !serverSocket.isClosed) {
            try {
                val socket = serverSocket.accept()
                scope.launch {
                    handleClientSocket(socket, isWsPort)
                }
            } catch (_: IOException) {
                break
            }
        }
    }

    private suspend fun handleClientSocket(socket: Socket, isWsPort: Boolean) {
        socket.tcpNoDelay = true
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()

        try {
            val request = readHttpRequestHead(input) ?: run {
                socket.close()
                return
            }

            val upgradeHeader = request.headers["upgrade"]?.lowercase()
            if (upgradeHeader == "websocket" || (isWsPort && request.headers.containsKey("sec-websocket-key"))) {
                handleWebSocketSession(socket, input, output, request, remoteIp)
                return
            }

            handleHttpRequest(socket, input, output, request, remoteIp)
        } catch (t: Throwable) {
            Log.d("EmbeddedBridgeServer", "Client disconnected ($remoteIp): ${t.message}")
            runCatching { socket.close() }
        }
    }

    private suspend fun handleHttpRequest(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        request: HttpHead,
        remoteIp: String
    ) {
        val path = request.path.substringBefore("?")
        if (request.method.equals("OPTIONS", ignoreCase = true)) {
            writeHttpResponse(output, 204, "text/plain", ByteArray(0))
            socket.close()
            return
        }

        if (request.method == "GET" && path == "/mcp/sse") {
            val headers = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/event-stream\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Connection: keep-alive\r\n" +
                "Access-Control-Allow-Origin: *\r\n\r\n"
            output.write(headers.toByteArray(StandardCharsets.UTF_8))
            val initEvent = "event: endpoint\ndata: /mcp\n\n"
            output.write(initEvent.toByteArray(StandardCharsets.UTF_8))
            output.flush()
            val sseClient = SseClientConnection(UUID.randomUUID().toString(), socket, output)
            sseClients.add(sseClient)
            // Keep open until client closes
            while (!socket.isClosed) {
                val b = input.read()
                if (b == -1) break
            }
            sseClients.remove(sseClient)
            runCatching { socket.close() }
            return
        }

        val contentLength = request.headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)

        when {
            request.method == "GET" && path == "/health" -> {
                val payload = JSONObject().apply {
                    put("status", "ok")
                    put("service", "DroidBridge")
                    put("ws_port", _boundWsPort.value)
                    put("http_mcp_port", _boundHttpPort.value)
                    put("tls", _tlsActive.value)
                    put("usb_loopback_auto_auth", trustUsbLoopback)
                }.toString()
                writeHttpResponse(output, 200, "application/json", payload.toByteArray())
            }
            request.method == "GET" && path == "/device" -> {
                val info = dispatcher.handleGetDeviceInfo().toString()
                writeHttpResponse(output, 200, "application/json", info.toByteArray())
            }
            request.method == "GET" && path == "/api/status" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(
                        output,
                        401,
                        "application/json",
                        JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray()
                    )
                } else {
                    val statusJson = dispatcher.handleGetStatusSnapshot().toString()
                    writeHttpResponse(output, 200, "application/json", statusJson.toByteArray())
                }
            }
            request.method == "GET" && path == "/api/recording/latest" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(
                        output,
                        401,
                        "application/json",
                        JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray()
                    )
                } else {
                    val file = com.example.service.ScreenCaptureService.instance?.getLatestRecordingFile()
                    if (file == null || !file.exists()) {
                        writeHttpResponse(
                            output,
                            404,
                            "application/json",
                            JSONObject().put("ok", false).put("error", "No completed screen recording available").toString().toByteArray()
                        )
                    } else {
                        val bytes = file.readBytes()
                        writeHttpResponse(output, 200, "video/mp4", bytes)
                    }
                }
            }
            request.method == "POST" && path == "/mcp" -> {
                val rawBody = String(bodyBytes, StandardCharsets.UTF_8)
                val reqJson = runCatching { JSONObject(rawBody) }.getOrNull()
                val method = reqJson?.optString("method", "") ?: ""
                val requiresAuth = method == "tools/call"
                if (requiresAuth && !isHttpAuthorized(request, remoteIp)) {
                    val err = JSONObject().apply {
                        put("jsonrpc", "2.0")
                        put("id", reqJson?.opt("id") ?: JSONObject.NULL)
                        put("error", JSONObject().apply {
                            put("code", -32001)
                            put("message", "Unauthorized: provide Authorization Bearer token or X-Pairing-Code")
                        })
                    }.toString()
                    writeHttpResponse(output, 401, "application/json", err.toByteArray())
                } else {
                    val responseJson = mcpHandler.handleJsonRpc(rawBody)
                    _protocolEvents.tryEmit("MCP <- $method")
                    writeHttpResponse(output, 200, "application/json", responseJson.toByteArray())
                }
            }
            request.method == "POST" && path == "/api/pair" -> {
                val json = runCatching { JSONObject(String(bodyBytes, StandardCharsets.UTF_8)) }.getOrNull()
                val code = json?.optString("code") ?: request.headers["x-pairing-code"]
                val ideName = json?.optString("ide_name", "IDE Client") ?: "IDE Client"
                val ideType = json?.optString("ide_type", "CUSTOM") ?: "CUSTOM"
                val paired = repository.verifyOrPairToken(
                    pairingCodeInput = code,
                    tokenInput = null,
                    ideName = ideName,
                    ideType = ideType,
                    endpoint = remoteIp,
                    mode = ConnectionMode.INBOUND.name
                )
                if (paired != null) {
                    val resp = JSONObject().apply {
                        put("ok", true)
                        put("token", paired.authToken)
                        put("ide_name", paired.ideName)
                    }.toString()
                    writeHttpResponse(output, 200, "application/json", resp.toByteArray())
                } else {
                    val err = JSONObject().put("ok", false).put("error", "Invalid or expired pairing code").toString()
                    writeHttpResponse(output, 401, "application/json", err.toByteArray())
                }
            }
            request.method == "POST" && path == "/api/apk" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(
                        output,
                        401,
                        "application/json",
                        JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray()
                    )
                } else {
                    val result = handleHttpApkUpload(request, bodyBytes, remoteIp)
                    writeHttpResponse(output, 200, "application/json", result.toString().toByteArray())
                }
            }
            request.method == "POST" && (path == "/api/logs/backend" || path == "/api/logs/agent") -> {
                val channel = if (path.endsWith("agent")) LogChannel.AGENT else LogChannel.BACKEND
                val raw = String(bodyBytes, StandardCharsets.UTF_8)
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                val event = UnifiedLogEvent(
                    timestampMs = obj?.optLong("timestamp", System.currentTimeMillis()) ?: System.currentTimeMillis(),
                    channel = channel,
                    level = LogLevel.fromCode(obj?.optString("level", "I") ?: "I"),
                    tag = obj?.optString("tag", channel.label) ?: channel.label,
                    processName = obj?.optString("process", remoteIp) ?: remoteIp,
                    message = obj?.optString("message", raw) ?: raw,
                    metadataJson = obj?.optJSONObject("metadata")?.toString()
                )
                onExternalLogIngested(event)
                writeHttpResponse(output, 200, "application/json", JSONObject().put("ok", true).toString().toByteArray())
            }
            request.method == "POST" && path == "/api/app-event" -> {
                val raw = String(bodyBytes, StandardCharsets.UTF_8)
                val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("message", raw) }
                val res = dispatcher.handleIngestCustomAppEvent(obj, "HTTP ($remoteIp)")
                _protocolEvents.tryEmit("APP_EVENT <- ${obj.optString("event_name", "custom")}")
                writeHttpResponse(output, 200, "application/json", res.toString().toByteArray())
            }
            request.method == "GET" && path == "/api/app-state" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(output, 401, "application/json", JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray())
                } else {
                    val stateJson = dispatcher.handleGetAppState().toString()
                    writeHttpResponse(output, 200, "application/json", stateJson.toByteArray())
                }
            }
            request.method == "GET" && path == "/api/app-events" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(output, 401, "application/json", JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray())
                } else {
                    val eventsJson = dispatcher.handleGetAppEvents(0L, null, null, 80).toString()
                    writeHttpResponse(output, 200, "application/json", eventsJson.toByteArray())
                }
            }
            request.method == "GET" && path == "/api/stage/state" -> {
                val stateJson = dispatcher.handleGetStageState().toString()
                writeHttpResponse(output, 200, "application/json", stateJson.toByteArray())
            }
            request.method == "POST" && path == "/api/stage/render" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(
                        output,
                        401,
                        "application/json",
                        JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray()
                    )
                } else {
                    val obj = runCatching { JSONObject(String(bodyBytes, StandardCharsets.UTF_8)) }.getOrNull()
                    if (obj == null) {
                        writeHttpResponse(
                            output,
                            400,
                            "application/json",
                            JSONObject().put("ok", false).put("error", "Invalid JSON payload").toString().toByteArray()
                        )
                    } else {
                        val res = dispatcher.handleHotUiPatch(obj, "HTTP ($remoteIp)")
                        _protocolEvents.tryEmit("HTTP <- /api/stage/render (rev ${res.optInt("revision")})")
                        writeHttpResponse(output, 200, "application/json", res.toString().toByteArray())
                    }
                }
            }
            request.method == "POST" && path == "/api/stage/reload" -> {
                if (!isHttpAuthorized(request, remoteIp)) {
                    writeHttpResponse(
                        output,
                        401,
                        "application/json",
                        JSONObject().put("ok", false).put("error", "Unauthorized").toString().toByteArray()
                    )
                } else {
                    val obj = runCatching { JSONObject(String(bodyBytes, StandardCharsets.UTF_8)) }.getOrDefault(JSONObject())
                    val framework = obj.optString("framework", "react_native")
                    val devServerUrl = obj.optString("dev_server_url").takeIf { it.isNotBlank() }
                    val res = dispatcher.handleHotReload(framework, devServerUrl)
                    _protocolEvents.tryEmit("HTTP <- /api/stage/reload ($framework)")
                    writeHttpResponse(output, 200, "application/json", res.toString().toByteArray())
                }
            }
            else -> {
                writeHttpResponse(
                    output,
                    404,
                    "application/json",
                    JSONObject().put("error", "Not found: $path").toString().toByteArray()
                )
            }
        }
        socket.close()
    }

    private suspend fun isHttpAuthorized(request: HttpHead, remoteIp: String): Boolean {
        if (trustUsbLoopback && isLoopbackAddress(remoteIp)) {
            return true
        }
        val auth = request.headers["authorization"]
        val token = auth?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
        if (!token.isNullOrBlank()) {
            return repository.verifyOrPairToken(null, token, "HTTP Client", "CUSTOM", "http", ConnectionMode.INBOUND.name) != null
        }
        val code = request.headers["x-pairing-code"]
        if (!code.isNullOrBlank()) {
            return repository.verifyOrPairToken(code, null, "HTTP Client", "CUSTOM", "http", ConnectionMode.INBOUND.name) != null
        }
        return false
    }

    private suspend fun handleHttpApkUpload(
        request: HttpHead,
        bodyBytes: ByteArray,
        remoteIp: String
    ): JSONObject {
        val transferId = request.headers["x-transfer-id"] ?: UUID.randomUUID().toString()
        val splitIndex = request.headers["x-split-index"]?.toIntOrNull() ?: 0
        val totalSplits = (request.headers["x-total-splits"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
        val pkgName = request.headers["x-package-name"]
        val autoLaunch = request.headers["x-auto-launch"]?.toBooleanStrictOrNull() ?: true
        val sourceIde = request.headers["x-ide-name"] ?: "IDE ($remoteIp)"

        val contentType = request.headers["content-type"] ?: "application/octet-stream"
        val apkBytes = if (contentType.contains("multipart/form-data")) {
            extractMultipartApkBytes(contentType, bodyBytes) ?: bodyBytes
        } else {
            bodyBytes
        }

        val dir = File(context.cacheDir, "apks/$transferId").apply { mkdirs() }
        val file = File(dir, "split_$splitIndex.apk")
        FileOutputStream(file).use { it.write(apkBytes) }

        val buffer = binaryTransfers.getOrPut(transferId) {
            BinaryTransferBuffer(transferId, sourceIde, pkgName, autoLaunch, totalSplits)
        }
        buffer.splitFiles[splitIndex] = file

        if (buffer.splitFiles.size >= buffer.totalSplits) {
            binaryTransfers.remove(transferId)
            val orderedFiles = (0 until buffer.totalSplits).mapNotNull { buffer.splitFiles[it] }
            onApkBundleReady(transferId, orderedFiles, buffer.packageName, buffer.autoLaunch, buffer.sourceIde)
        }

        return JSONObject().apply {
            put("ok", true)
            put("transfer_id", transferId)
            put("received_splits", buffer.splitFiles.size)
            put("total_splits", buffer.totalSplits)
        }
    }

    private fun extractMultipartApkBytes(contentType: String, body: ByteArray): ByteArray? {
        val boundaryMatch = Regex("boundary=([^;\\s]+)").find(contentType) ?: return null
        val boundary = "--" + boundaryMatch.groupValues[1].trim('"')
        val bodyStr = String(body, StandardCharsets.ISO_8859_1)
        val startMarker = "\r\n\r\n"
        val firstBoundary = bodyStr.indexOf(boundary)
        if (firstBoundary == -1) return null
        val headerEnd = bodyStr.indexOf(startMarker, firstBoundary)
        if (headerEnd == -1) return null
        val dataStart = headerEnd + startMarker.length
        val nextBoundary = bodyStr.indexOf("\r\n$boundary", dataStart)
        if (nextBoundary == -1) return null
        return body.copyOfRange(dataStart, nextBoundary)
    }

    private suspend fun handleWebSocketSession(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        request: HttpHead,
        remoteIp: String
    ) {
        val key = request.headers["sec-websocket-key"]
        if (key.isNullOrBlank()) {
            writeHttpResponse(output, 400, "text/plain", "Missing Sec-WebSocket-Key".toByteArray())
            socket.close()
            return
        }

        val acceptDigest = MessageDigest.getInstance("SHA-1")
            .digest((key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
        val acceptKey = Base64.encodeToString(acceptDigest, Base64.NO_WRAP)

        val handshakeResp = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $acceptKey\r\n\r\n"
        output.write(handshakeResp.toByteArray(StandardCharsets.UTF_8))
        output.flush()

        val sessionId = UUID.randomUUID().toString()
        val conn = WsClientConnection(
            sessionId = sessionId,
            socket = socket,
            output = output,
            remoteIp = remoteIp
        )
        wsClients[sessionId] = conn

        // Allow header-based pre-auth OR auto-trust USB loopback (127.0.0.1 via adb reverse)
        val headerToken = request.headers["authorization"]?.removePrefix("Bearer ")?.trim()
            ?: request.headers["x-auth-token"]
        if (!headerToken.isNullOrBlank()) {
            val paired = repository.verifyOrPairToken(null, headerToken, "IDE Client", "CUSTOM", remoteIp, ConnectionMode.INBOUND.name)
            if (paired != null) {
                conn.isAuthenticated = true
                conn.ideName = paired.ideName
                conn.ideType = paired.ideType
                conn.authToken = paired.authToken
            }
        } else if (trustUsbLoopback && isLoopbackAddress(remoteIp)) {
            conn.isAuthenticated = true
            conn.ideName = request.headers["x-ide-name"]?.takeIf { it.isNotBlank() } ?: "USB Loopback IDE"
            conn.ideType = "ANTIGRAVITY"
            conn.sendJson(ProtocolTypes.CONNECTION_STATUS, null, JSONObject().apply {
                put("status", "connected")
                put("usb_loopback_trusted", true)
                put("device", android.os.Build.MODEL)
            })
        }
        refreshSessionsState()

        val dataIn = DataInputStream(input)
        val fragmentedPayload = ByteArrayOutputStream()
        var currentOpcode = -1

        try {
            while (!socket.isClosed) {
                val b0 = try { dataIn.readUnsignedByte() } catch (_: EOFException) { break }
                val b1 = dataIn.readUnsignedByte()

                val fin = (b0 and 0x80) != 0
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()

                if (len == 126L) {
                    len = dataIn.readUnsignedShort().toLong()
                } else if (len == 127L) {
                    len = dataIn.readLong()
                }

                if (len < 0 || len > 64 * 1024 * 1024) break

                val maskKey = if (masked) ByteArray(4).also { dataIn.readFully(it) } else null
                val payload = ByteArray(len.toInt())
                dataIn.readFully(payload)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                    }
                }

                when (opcode) {
                    0x8 -> { // Close
                        conn.sendFrame(0x8, ByteArray(0))
                        break
                    }
                    0x9 -> { // Ping
                        conn.sendFrame(0xA, payload)
                    }
                    0xA -> { // Pong
                        val rtt = (System.currentTimeMillis() - conn.lastPingSentMs).coerceAtLeast(1L)
                        conn.latencyMs = rtt
                        conn.authToken?.let { repository.updateSessionLatency(it, rtt) }
                        refreshSessionsState()
                    }
                    0x1, 0x2, 0x0 -> {
                        if (opcode != 0x0) {
                            currentOpcode = opcode
                            fragmentedPayload.reset()
                        }
                        fragmentedPayload.write(payload)
                        if (fin) {
                            val fullBytes = fragmentedPayload.toByteArray()
                            fragmentedPayload.reset()
                            if (currentOpcode == 0x1) {
                                handleWsTextMessage(conn, String(fullBytes, StandardCharsets.UTF_8))
                            } else if (currentOpcode == 0x2) {
                                handleWsBinaryFrame(conn, fullBytes)
                            }
                        }
                    }
                }
            }
        } finally {
            wsClients.remove(sessionId)
            refreshSessionsState()
            runCatching { socket.close() }
        }
    }

    private suspend fun handleWsTextMessage(conn: WsClientConnection, text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        val type = json.optString("type", "")
        val requestId = json.optString("request_id").takeIf { it.isNotBlank() }
        val payload = json.optJSONObject("payload") ?: JSONObject()
        _protocolEvents.tryEmit("WS <- $type (${conn.ideName})")

        if (type == ProtocolTypes.PAIR_REQUEST || type == ProtocolTypes.AUTH) {
            val paired = repository.verifyOrPairToken(
                pairingCodeInput = payload.optString("code").takeIf { it.isNotBlank() },
                tokenInput = payload.optString("token").takeIf { it.isNotBlank() },
                ideName = payload.optString("ide_name", "IDE Agent"),
                ideType = payload.optString("ide_type", "CUSTOM"),
                endpoint = conn.remoteIp,
                mode = ConnectionMode.INBOUND.name
            )
            if (paired != null) {
                conn.isAuthenticated = true
                conn.ideName = paired.ideName
                conn.ideType = paired.ideType
                conn.authToken = paired.authToken
                refreshSessionsState()
                conn.sendJson(ProtocolTypes.PAIR_RESPONSE, requestId, JSONObject().apply {
                    put("ok", true)
                    put("token", paired.authToken)
                    put("ide_name", paired.ideName)
                })
                conn.sendJson(ProtocolTypes.CONNECTION_STATUS, null, JSONObject().apply {
                    put("status", "connected")
                    put("device", android.os.Build.MODEL)
                })
            } else {
                conn.sendJson(ProtocolTypes.PAIR_RESPONSE, requestId, JSONObject().apply {
                    put("ok", false)
                    put("error", "Invalid or expired pairing code / token")
                })
            }
            return
        }

        if (type == ProtocolTypes.PING) {
            conn.sendJson(ProtocolTypes.PONG, requestId, JSONObject().put("ts", System.currentTimeMillis()))
            return
        }

        if (!conn.isAuthenticated) {
            conn.sendJson(ProtocolTypes.COMMAND_ACK, requestId, JSONObject().apply {
                put("ok", false)
                put("error", "Unauthenticated session. Send pair_request or auth first.")
            })
            return
        }

        val result = dispatchJsonCommand(type, payload, conn.ideName)
        val responseType = when (type) {
            ProtocolTypes.SCREENSHOT -> ProtocolTypes.SCREENSHOT_DATA
            ProtocolTypes.REQUEST_LOGS -> ProtocolTypes.LOGCAT_CHUNK
            else -> ProtocolTypes.COMMAND_ACK
        }
        conn.sendJson(responseType, requestId, result)
    }

    private suspend fun handleWsBinaryFrame(conn: WsClientConnection, frame: ByteArray) {
        if (!conn.isAuthenticated || frame.size < 8) return
        if (frame[0] != BinaryFrameHeader.MAGIC[0] ||
            frame[1] != BinaryFrameHeader.MAGIC[1] ||
            frame[2] != BinaryFrameHeader.MAGIC[2] ||
            frame[3] != BinaryFrameHeader.MAGIC[3]
        ) return

        val msgType = frame[4]
        val buf = ByteBuffer.wrap(frame, 5, frame.size - 5)
        val sessionLen = buf.short.toInt() and 0xFFFF
        if (sessionLen <= 0 || sessionLen > buf.remaining()) return
        val sessionBytes = ByteArray(sessionLen)
        buf.get(sessionBytes)
        val transferId = String(sessionBytes, StandardCharsets.UTF_8)

        when (msgType) {
            BinaryFrameHeader.TYPE_METADATA -> {
                val jsonBytes = ByteArray(buf.remaining())
                buf.get(jsonBytes)
                val meta = JSONObject(String(jsonBytes, StandardCharsets.UTF_8))
                binaryTransfers[transferId] = BinaryTransferBuffer(
                    transferId = transferId,
                    sourceIde = conn.ideName,
                    packageName = meta.optString("package_name").takeIf { it.isNotBlank() },
                    autoLaunch = meta.optBoolean("auto_launch", true),
                    totalSplits = meta.optInt("total_splits", 1).coerceAtLeast(1)
                )
            }
            BinaryFrameHeader.TYPE_CHUNK -> {
                val splitIndex = buf.short.toInt() and 0xFFFF
                val chunkIndex = buf.int
                val totalChunks = buf.int
                val chunkBytes = ByteArray(buf.remaining())
                buf.get(chunkBytes)

                val transfer = binaryTransfers.getOrPut(transferId) {
                    BinaryTransferBuffer(transferId, conn.ideName, null, true, 1)
                }
                val dir = File(context.cacheDir, "apks/$transferId").apply { mkdirs() }
                val file = transfer.splitFiles.getOrPut(splitIndex) { File(dir, "split_$splitIndex.apk") }
                FileOutputStream(file, chunkIndex > 0).use { it.write(chunkBytes) }
                _protocolEvents.tryEmit("APK chunk ${chunkIndex + 1}/$totalChunks ($transferId)")
            }
            BinaryFrameHeader.TYPE_FINISH -> {
                val transfer = binaryTransfers.remove(transferId) ?: return
                val ordered = transfer.splitFiles.toSortedMap().values.toList()
                onApkBundleReady(transferId, ordered, transfer.packageName, transfer.autoLaunch, transfer.sourceIde)
            }
        }
    }

    suspend fun dispatchJsonCommand(type: String, payload: JSONObject, sourceIde: String): JSONObject {
        return when (type) {
            ProtocolTypes.INSTALL_APK -> {
                val splitsArr = payload.optJSONArray("splits")
                val splits = splitsArr?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                }
                dispatcher.handleInstallApkBase64(
                    base64Data = payload.optString("apk_data").takeIf { it.isNotBlank() },
                    splitsBase64 = splits,
                    packageName = payload.optString("package_name").takeIf { it.isNotBlank() },
                    autoLaunch = payload.optBoolean("auto_launch", true),
                    sourceIde = sourceIde
                )
            }
            ProtocolTypes.LAUNCH_APP -> dispatcher.handleLaunchApp(payload.optString("package_name"))
            ProtocolTypes.STOP_APP -> dispatcher.handleStopApp(payload.optString("package_name"))
            ProtocolTypes.CLEAR_DATA -> dispatcher.handleClearData(payload.optString("package_name"))
            ProtocolTypes.SCREENSHOT -> dispatcher.handleScreenshot()
            ProtocolTypes.RECORD_SCREEN -> dispatcher.handleRecordScreen(
                action = payload.optString("action", "start"),
                durationSec = payload.optInt("duration_sec", 10)
            )
            ProtocolTypes.STREAM_SCREEN -> dispatcher.handleStreamScreen(
                action = payload.optString("action", "start"),
                fps = payload.optInt("fps", 15),
                quality = payload.optInt("quality", 65),
                maxWidth = payload.optInt("max_width", 540)
            )
            ProtocolTypes.INJECT_TAP -> dispatcher.handleInjectTap(
                x = payload.optDouble("x", 0.0).toFloat(),
                y = payload.optDouble("y", 0.0).toFloat(),
                normalized = payload.optBoolean("normalized", false)
            )
            ProtocolTypes.INJECT_SWIPE -> dispatcher.handleInjectSwipe(
                x1 = payload.optDouble("x1", 0.0).toFloat(),
                y1 = payload.optDouble("y1", 0.0).toFloat(),
                x2 = payload.optDouble("x2", 0.0).toFloat(),
                y2 = payload.optDouble("y2", 0.0).toFloat(),
                durationMs = payload.optLong("duration_ms", 280L),
                normalized = payload.optBoolean("normalized", false)
            )
            ProtocolTypes.INJECT_LONG_PRESS -> dispatcher.handleInjectLongPress(
                x = payload.optDouble("x", 0.0).toFloat(),
                y = payload.optDouble("y", 0.0).toFloat(),
                durationMs = payload.optLong("duration_ms", 600L),
                normalized = payload.optBoolean("normalized", false)
            )
            ProtocolTypes.INJECT_TEXT -> dispatcher.handleInjectText(payload.optString("text", ""))
            ProtocolTypes.PRESS_KEY -> dispatcher.handlePressKey(payload.optString("key", "BACK"))
            ProtocolTypes.HOT_UI_PATCH -> dispatcher.handleHotUiPatch(payload, sourceIde)
            ProtocolTypes.HOT_RELOAD_TRIGGER -> dispatcher.handleHotReload(
                framework = payload.optString("framework", "react_native"),
                devServerUrl = payload.optString("dev_server_url").takeIf { it.isNotBlank() }
            )
            ProtocolTypes.REQUEST_LOGS -> dispatcher.handleRequestLogs(
                channel = payload.optString("channel").takeIf { it.isNotBlank() },
                level = payload.optString("level").takeIf { it.isNotBlank() },
                tag = payload.optString("tag").takeIf { it.isNotBlank() },
                limit = payload.optInt("limit", 100)
            )
            ProtocolTypes.AGENT_LOG -> {
                onExternalLogIngested(
                    UnifiedLogEvent(
                        channel = LogChannel.AGENT,
                        level = LogLevel.fromCode(payload.optString("level", "I")),
                        tag = payload.optString("tag", "Agent"),
                        processName = sourceIde,
                        message = payload.optString("message", ""),
                        metadataJson = payload.optJSONObject("metadata")?.toString()
                    )
                )
                JSONObject().put("ok", true)
            }
            ProtocolTypes.INSPECT_UI_TREE -> dispatcher.handleInspectUiTree(
                maxNodes = payload.optInt("max_nodes", 180),
                includeAllWindows = payload.optBoolean("include_all_windows", true),
                includeNonInteractive = payload.optBoolean("include_non_interactive", false)
            )
            ProtocolTypes.AUDIT_UI_LAYOUT -> dispatcher.handleAuditUiLayout(
                includeAllWindows = payload.optBoolean("include_all_windows", true)
            )
            ProtocolTypes.GET_APP_STATE -> dispatcher.handleGetAppState()
            ProtocolTypes.GET_APP_EVENTS -> dispatcher.handleGetAppEvents(
                sinceSeq = payload.optLong("since_seq", 0L),
                category = payload.optString("category").takeIf { it.isNotBlank() },
                packageName = payload.optString("package_name").takeIf { it.isNotBlank() },
                limit = payload.optInt("limit", 50)
            )
            ProtocolTypes.WAIT_FOR_APP_EVENT -> dispatcher.handleWaitForAppEvent(
                category = payload.optString("category").takeIf { it.isNotBlank() },
                queryText = payload.optString("query").takeIf { it.isNotBlank() },
                packageName = payload.optString("package_name").takeIf { it.isNotBlank() },
                sinceSeq = if (payload.has("since_seq")) payload.optLong("since_seq") else null,
                timeoutMs = payload.optLong("timeout_ms", 5000L)
            )
            ProtocolTypes.GET_CLIPBOARD -> dispatcher.handleGetClipboard()
            ProtocolTypes.SET_CLIPBOARD -> dispatcher.handleSetClipboard(payload.optString("text", ""))
            ProtocolTypes.TAP_TEXT -> dispatcher.handleTapText(
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                timeoutMs = payload.optLong("timeout_ms", 3500L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.TAP_NODE -> dispatcher.handleTapNode(
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                hint = payload.optString("hint").takeIf { it.isNotBlank() },
                className = payload.optString("class_name").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                nth = payload.optInt("nth", 0),
                timeoutMs = payload.optLong("timeout_ms", 3500L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.DOUBLE_TAP_ELEMENT -> dispatcher.handleDoubleTapElement(
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                nth = payload.optInt("nth", 0),
                timeoutMs = payload.optLong("timeout_ms", 3500L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.LONG_PRESS_ELEMENT -> dispatcher.handleLongPressElement(
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                nth = payload.optInt("nth", 0),
                durationMs = payload.optLong("duration_ms", 700L),
                timeoutMs = payload.optLong("timeout_ms", 3500L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.DRAG_AND_DROP -> dispatcher.handleDragAndDrop(
                fromNodeId = payload.optString("from_node_id").takeIf { it.isNotBlank() },
                fromQuery = payload.optString("from_query").takeIf { it.isNotBlank() },
                toNodeId = payload.optString("to_node_id").takeIf { it.isNotBlank() },
                toQuery = payload.optString("to_query").takeIf { it.isNotBlank() },
                x1 = if (payload.has("x1")) payload.optDouble("x1").toFloat() else null,
                y1 = if (payload.has("y1")) payload.optDouble("y1").toFloat() else null,
                x2 = if (payload.has("x2")) payload.optDouble("x2").toFloat() else null,
                y2 = if (payload.has("y2")) payload.optDouble("y2").toFloat() else null,
                durationMs = payload.optLong("duration_ms", 550L),
                normalized = payload.optBoolean("normalized", true),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.TYPE_INTO_FIELD -> dispatcher.handleTypeIntoField(
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                hint = payload.optString("hint").takeIf { it.isNotBlank() },
                text = payload.optString("text", ""),
                clearFirst = payload.optBoolean("clear_first", true),
                submit = payload.optBoolean("submit", false),
                exact = payload.optBoolean("exact", false),
                timeoutMs = payload.optLong("timeout_ms", 3500L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.SCROLL_ACTION -> dispatcher.handleScrollAction(
                direction = payload.optString("direction", "down"),
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                distanceRatio = payload.optDouble("distance_ratio", 0.52).toFloat(),
                durationMs = payload.optLong("duration_ms", 320L),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.WAIT_FOR_ELEMENT -> dispatcher.handleWaitForElement(
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                timeoutMs = payload.optLong("timeout_ms", 5000L)
            )
            ProtocolTypes.WAIT_FOR_IDLE -> dispatcher.handleWaitForIdle(
                quietMs = payload.optLong("quiet_ms", 450L),
                timeoutMs = payload.optLong("timeout_ms", 5000L)
            )
            ProtocolTypes.WAIT_UNTIL_GONE -> dispatcher.handleWaitUntilGone(
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                timeoutMs = payload.optLong("timeout_ms", 5000L)
            )
            ProtocolTypes.SCROLL_TO_TEXT -> dispatcher.handleScrollToText(
                query = payload.optString("query", ""),
                direction = payload.optString("direction", "down"),
                maxSwipes = payload.optInt("max_swipes", 6),
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.ASSERT_ELEMENT_STATE -> dispatcher.handleAssertElementState(
                nodeId = payload.optString("node_id").takeIf { it.isNotBlank() },
                query = payload.optString("query").takeIf { it.isNotBlank() },
                viewId = payload.optString("view_id").takeIf { it.isNotBlank() },
                hint = payload.optString("hint").takeIf { it.isNotBlank() },
                exact = payload.optBoolean("exact", false),
                expectedVisible = payload.optBoolean("expected_visible", true),
                expectedText = payload.optString("expected_text").takeIf { it.isNotBlank() },
                expectedEnabled = if (payload.has("expected_enabled")) payload.optBoolean("expected_enabled") else null,
                expectedChecked = if (payload.has("expected_checked")) payload.optBoolean("expected_checked") else null,
                expectedSelected = if (payload.has("expected_selected")) payload.optBoolean("expected_selected") else null,
                expectedFocused = if (payload.has("expected_focused")) payload.optBoolean("expected_focused") else null,
                expectedError = payload.optString("expected_error").takeIf { it.isNotBlank() },
                timeoutMs = payload.optLong("timeout_ms", 3500L)
            )
            ProtocolTypes.OPEN_DEEP_LINK -> dispatcher.handleOpenDeepLink(
                uri = payload.optString("uri", ""),
                packageName = payload.optString("package_name").takeIf { it.isNotBlank() },
                includeDiff = payload.optBoolean("include_diff", true)
            )
            ProtocolTypes.SEND_APP_BROADCAST -> dispatcher.handleSendAppBroadcast(
                action = payload.optString("action", ""),
                packageName = payload.optString("package_name").takeIf { it.isNotBlank() },
                extras = payload.optJSONObject("extras")
            )
            else -> JSONObject().put("ok", false).put("error", "Unknown command: $type")
        }
    }

    fun broadcastBinary(frameBytes: ByteArray) {
        val scope = serverScope ?: return
        wsClients.values.forEach { client ->
            if (client.isAuthenticated && client.binaryInFlight.compareAndSet(false, true)) {
                scope.launch {
                    try {
                        runCatching { client.sendFrame(0x2, frameBytes) }
                    } finally {
                        client.binaryInFlight.set(false)
                    }
                }
            }
        }
    }

    fun broadcastMessage(type: String, payload: JSONObject) {
        val envelope = JSONObject().apply {
            put("type", type)
            put("timestamp", System.currentTimeMillis())
            put("payload", payload)
        }.toString()

        wsClients.values.forEach { client ->
            if (client.isAuthenticated) {
                runCatching { client.sendText(envelope) }
            }
        }
        sseClients.forEach { sse ->
            runCatching {
                val notification = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/droidbridge/$type")
                    put("params", payload)
                }.toString()
                sse.sendEvent(type, notification)
            }.onFailure {
                sseClients.remove(sse)
            }
        }
    }

    fun pingAllClients() {
        wsClients.values.forEach { client ->
            if (client.isAuthenticated) {
                client.lastPingSentMs = System.currentTimeMillis()
                runCatching { client.sendFrame(0x9, "hb".toByteArray()) }
            }
        }
    }

    private fun refreshSessionsState() {
        _inboundSessions.value = wsClients.values.map {
            ActiveSessionInfo(
                sessionId = it.sessionId,
                ideName = it.ideName,
                ideType = it.ideType,
                endpoint = it.remoteIp,
                mode = ConnectionMode.INBOUND,
                connectedAtMs = it.connectedAtMs,
                latencyMs = it.latencyMs,
                isAuthenticated = it.isAuthenticated
            )
        }
    }

    fun stop() {
        _isRunning.value = false
        wsClients.values.forEach { runCatching { it.socket.close() } }
        wsClients.clear()
        sseClients.forEach { runCatching { it.socket.close() } }
        sseClients.clear()
        runCatching { wsServerSocket?.close() }
        runCatching { httpServerSocket?.close() }
        wsServerSocket = null
        httpServerSocket = null
        serverScope?.cancel()
        serverScope = null
        _inboundSessions.value = emptyList()
    }

    private data class HttpHead(
        val method: String,
        val path: String,
        val headers: Map<String, String>
    )

    private fun readHttpRequestHead(input: InputStream): HttpHead? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
            if (headerBytes.size() > 32_768) return null
        }

        val headText = String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1)
        val lines = headText.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val parts = lines.first().split(" ")
        if (parts.size < 2) return null

        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                val k = lines[i].substring(0, idx).trim().lowercase()
                val v = lines[i].substring(idx + 1).trim()
                headers[k] = v
            }
        }
        return HttpHead(parts[0].uppercase(), parts[1], headers)
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(out, offset, count - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == count) out else out.copyOf(offset)
    }

    private fun writeHttpResponse(
        output: OutputStream,
        statusCode: Int,
        contentType: String,
        body: ByteArray
    ) {
        val statusText = when (statusCode) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Headers: Content-Type, Authorization, X-Pairing-Code, X-Transfer-Id, X-Split-Index, X-Total-Splits, X-Package-Name, X-Auto-Launch, X-Ide-Name\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private class WsClientConnection(
        val sessionId: String,
        val socket: Socket,
        private val output: OutputStream,
        val remoteIp: String,
        var ideName: String = "Unpaired Client",
        var ideType: String = "CUSTOM",
        var authToken: String? = null,
        var isAuthenticated: Boolean = false,
        val connectedAtMs: Long = System.currentTimeMillis(),
        var latencyMs: Long = 0L,
        var lastPingSentMs: Long = 0L
    ) {
        private val writeLock = Any()
        val binaryInFlight = AtomicBoolean(false)

        fun sendJson(type: String, requestId: String?, payload: JSONObject) {
            val msg = JSONObject().apply {
                put("type", type)
                if (requestId != null) put("request_id", requestId)
                put("timestamp", System.currentTimeMillis())
                put("payload", payload)
            }.toString()
            sendText(msg)
        }

        fun sendText(text: String) = sendFrame(0x1, text.toByteArray(StandardCharsets.UTF_8))

        fun sendFrame(opcode: Int, payload: ByteArray) {
            synchronized(writeLock) {
                val len = payload.size
                val header = ByteArrayOutputStream()
                header.write(0x80 or (opcode and 0x0F))
                when {
                    len < 126 -> header.write(len)
                    len <= 65535 -> {
                        header.write(126)
                        header.write((len ushr 8) and 0xFF)
                        header.write(len and 0xFF)
                    }
                    else -> {
                        header.write(127)
                        val l = len.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            header.write(((l ushr shift) and 0xFF).toInt())
                        }
                    }
                }
                output.write(header.toByteArray())
                if (payload.isNotEmpty()) output.write(payload)
                output.flush()
            }
        }
    }

    private class SseClientConnection(
        val id: String,
        val socket: Socket,
        private val output: OutputStream
    ) {
        private val lock = Any()
        fun sendEvent(event: String, data: String) {
            synchronized(lock) {
                val frame = "event: $event\ndata: $data\n\n"
                output.write(frame.toByteArray(StandardCharsets.UTF_8))
                output.flush()
            }
        }
    }
}
