package com.example.network

import com.example.data.repository.BridgeRepository
import com.example.protocol.ActiveSessionInfo
import com.example.protocol.ConnectionMode
import com.example.protocol.IdeFlavor
import com.example.protocol.ProtocolTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

enum class OutboundConnectionState {
    DISCONNECTED, CONNECTING, CONNECTED, ERROR
}

class OutboundIdeClient(
    private val repository: BridgeRepository,
    private val embeddedServer: EmbeddedBridgeServer
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var activeSocket: WebSocket? = null
    private var lastPingSentAt = 0L

    private val _connectionState = MutableStateFlow(OutboundConnectionState.DISCONNECTED)
    val connectionState: StateFlow<OutboundConnectionState> = _connectionState.asStateFlow()

    private val _activeSession = MutableStateFlow<ActiveSessionInfo?>(null)
    val activeSession: StateFlow<ActiveSessionInfo?> = _activeSession.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val client: OkHttpClient by lazy {
        // Trust local LAN self-signed certs for local wss:// IDE servers
        val trustLocal = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustLocal, SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustLocal[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    fun connect(
        endpointUrl: String,
        ideName: String,
        ideFlavor: IdeFlavor,
        mode: ConnectionMode,
        pairingCodeOrToken: String? = null
    ) {
        disconnect()
        val normalized = normalizeWsUrl(endpointUrl)
        if (normalized == null) {
            _connectionState.value = OutboundConnectionState.ERROR
            _lastError.value = "Invalid WebSocket URL: $endpointUrl"
            return
        }

        _connectionState.value = OutboundConnectionState.CONNECTING
        _lastError.value = null

        val reqBuilder = Request.Builder().url(normalized)
        if (!pairingCodeOrToken.isNullOrBlank() && pairingCodeOrToken.startsWith("db_")) {
            reqBuilder.addHeader("Authorization", "Bearer $pairingCodeOrToken")
        }

        activeSocket = client.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sessionId = UUID.randomUUID().toString()
                _connectionState.value = OutboundConnectionState.CONNECTED
                _activeSession.value = ActiveSessionInfo(
                    sessionId = sessionId,
                    ideName = ideName,
                    ideType = ideFlavor.name,
                    endpoint = normalized,
                    mode = mode,
                    connectedAtMs = System.currentTimeMillis(),
                    latencyMs = 0L,
                    isAuthenticated = true
                )

                val hello = JSONObject().apply {
                    put("type", ProtocolTypes.CONNECTION_STATUS)
                    put("timestamp", System.currentTimeMillis())
                    put("payload", JSONObject().apply {
                        put("status", "connected")
                        put("device_model", android.os.Build.MODEL)
                        put("sdk_int", android.os.Build.VERSION.SDK_INT)
                        if (!pairingCodeOrToken.isNullOrBlank()) {
                            put("pairing_credential", pairingCodeOrToken)
                        }
                    })
                }.toString()
                webSocket.send(hello)

                scope.launch {
                    repository.saveOutboundPairing(
                        ideName = ideName,
                        ideType = ideFlavor.name,
                        endpointUrl = normalized,
                        mode = mode.name,
                        authToken = pairingCodeOrToken ?: "outbound-${sessionId.take(8)}",
                        latencyMs = 0L
                    )
                }
                startHeartbeat(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch {
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: return@launch
                    val type = json.optString("type", "")
                    val reqId = json.optString("request_id").takeIf { it.isNotBlank() }
                    val payload = json.optJSONObject("payload") ?: JSONObject()

                    if (type == ProtocolTypes.PONG) {
                        val rtt = (System.currentTimeMillis() - lastPingSentAt).coerceAtLeast(1L)
                        _activeSession.value = _activeSession.value?.copy(latencyMs = rtt)
                        return@launch
                    }
                    if (type == ProtocolTypes.PING) {
                        sendEnvelope(ProtocolTypes.PONG, reqId, JSONObject().put("ts", System.currentTimeMillis()))
                        return@launch
                    }

                    val result = embeddedServer.dispatchJsonCommand(type, payload, ideName)
                    val respType = when (type) {
                        ProtocolTypes.SCREENSHOT -> ProtocolTypes.SCREENSHOT_DATA
                        ProtocolTypes.REQUEST_LOGS -> ProtocolTypes.LOGCAT_CHUNK
                        else -> ProtocolTypes.COMMAND_ACK
                    }
                    sendEnvelope(respType, reqId, result)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Outbound binary frame handling if IDE pushes DBPK binary directly over outbound WS
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                handleClosed(null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                handleClosed(t.message ?: "Connection failed")
            }
        })
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _connectionState.value == OutboundConnectionState.CONNECTED) {
                lastPingSentAt = System.currentTimeMillis()
                val ping = JSONObject().apply {
                    put("type", ProtocolTypes.PING)
                    put("timestamp", lastPingSentAt)
                    put("payload", JSONObject())
                }.toString()
                webSocket.send(ping)
                delay(5000L)
            }
        }
    }

    fun sendEnvelope(type: String, requestId: String? = null, payload: JSONObject) {
        val sock = activeSocket ?: return
        val envelope = JSONObject().apply {
            put("type", type)
            if (requestId != null) put("request_id", requestId)
            put("timestamp", System.currentTimeMillis())
            put("payload", payload)
        }.toString()
        sock.send(envelope)
    }

    fun sendBinary(bytes: ByteArray): Boolean {
        val sock = activeSocket ?: return false
        if (sock.queueSize() > 256_000L) return false
        return sock.send(ByteString.of(*bytes))
    }

    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        activeSocket?.close(1000, "User disconnected")
        activeSocket = null
        _connectionState.value = OutboundConnectionState.DISCONNECTED
        _activeSession.value = null
    }

    private fun handleClosed(error: String?) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        activeSocket = null
        _activeSession.value = null
        if (error != null) {
            _connectionState.value = OutboundConnectionState.ERROR
            _lastError.value = error
        } else {
            _connectionState.value = OutboundConnectionState.DISCONNECTED
        }
    }

    private fun normalizeWsUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        return when {
            trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            else -> "ws://$trimmed"
        }
    }
}
