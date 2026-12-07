package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.example.protocol.DiscoveredIdePeer
import com.example.protocol.IdeFlavor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

class MdnsDiscoveryManager(private val context: Context) {

    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val _discoveredPeers = MutableStateFlow<List<DiscoveredIdePeer>>(emptyList())
    val discoveredPeers: StateFlow<List<DiscoveredIdePeer>> = _discoveredPeers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val registeredListeners = mutableListOf<NsdManager.RegistrationListener>()
    private val discoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var udpListenerJob: Job? = null

    private val serviceTypesToScan = listOf(
        "_vscode._tcp.",
        "_antigravity._tcp.",
        "_cursor._tcp.",
        "_opencode._tcp.",
        "_mcp._tcp.",
        "_droidbridge._tcp."
    )

    fun registerLocalServices(wsPort: Int, httpMcpPort: Int) {
        unregisterLocalServices()
        registerService("DroidBridge-WS", "_droidbridge._tcp.", wsPort)
        registerService("DroidBridge-MCP", "_mcp._tcp.", httpMcpPort)
    }

    private fun registerService(name: String, type: String, port: Int) {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = type
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i("DroidBridgeNsd", "Registered mDNS: ${serviceInfo.serviceName} (${serviceInfo.serviceType})")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w("DroidBridgeNsd", "mDNS registration failed ($type): $errorCode")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            registeredListeners.add(listener)
        }
    }

    fun unregisterLocalServices() {
        val manager = nsdManager ?: return
        registeredListeners.forEach { listener ->
            runCatching { manager.unregisterService(listener) }
        }
        registeredListeners.clear()
    }

    fun startDiscovery(scope: CoroutineScope) {
        stopDiscovery()
        _isScanning.value = true
        val manager = nsdManager
        if (manager != null) {
            serviceTypesToScan.forEach { serviceType ->
                val discoveryListener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) = Unit

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        if (serviceInfo.serviceName.startsWith("DroidBridge-")) return
                        resolvePeer(manager, serviceInfo)
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                        _discoveredPeers.update { list ->
                            list.filterNot { it.serviceName == serviceInfo.serviceName }
                        }
                    }

                    override fun onDiscoveryStopped(serviceType: String) = Unit
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                }
                runCatching {
                    manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
                    discoveryListeners.add(discoveryListener)
                }
            }
        }

        // Also listen for UDP LAN IDE broadcast beacons on port 8767
        udpListenerJob = scope.launch(Dispatchers.IO) {
            runCatching {
                DatagramSocket(8767).use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 2500
                    val buffer = ByteArray(2048)
                    while (isActive && _isScanning.value) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        runCatching {
                            socket.receive(packet)
                            val payload = String(packet.data, 0, packet.length)
                            val json = JSONObject(payload)
                            val name = json.optString("name", "IDE Agent")
                            val port = json.optInt("port", 8765)
                            val scheme = json.optString("scheme", "ws")
                            val host = packet.address.hostAddress ?: return@runCatching
                            val flavor = classifyFlavor(name, json.optString("type", ""))
                            addOrUpdatePeer(
                                DiscoveredIdePeer(
                                    serviceName = name,
                                    host = host,
                                    port = port,
                                    serviceType = "udp-beacon",
                                    ideFlavor = flavor,
                                    endpointUrl = "$scheme://$host:$port/ws"
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePeer(manager: NsdManager, serviceInfo: NsdServiceInfo) {
        runCatching {
            manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress ?: return
                    val port = info.port
                    val flavor = classifyFlavor(info.serviceName, info.serviceType)
                    val scheme = if (info.serviceType.contains("mcp")) "http" else "ws"
                    val path = if (scheme == "http") "/mcp" else "/ws"
                    addOrUpdatePeer(
                        DiscoveredIdePeer(
                            serviceName = info.serviceName,
                            host = host,
                            port = port,
                            serviceType = info.serviceType,
                            ideFlavor = flavor,
                            endpointUrl = "$scheme://$host:$port$path"
                        )
                    )
                }
            })
        }
    }

    private fun addOrUpdatePeer(peer: DiscoveredIdePeer) {
        _discoveredPeers.update { current ->
            val filtered = current.filterNot { it.host == peer.host && it.port == peer.port }
            listOf(peer) + filtered
        }
    }

    private fun classifyFlavor(name: String, type: String): IdeFlavor {
        val combined = "$name $type".lowercase()
        return when {
            "vscode" in combined || "vs code" in combined -> IdeFlavor.VSCODE
            "antigravity" in combined -> IdeFlavor.ANTIGRAVITY
            "cursor" in combined -> IdeFlavor.CURSOR
            "opencode" in combined -> IdeFlavor.OPENCODE
            else -> IdeFlavor.CUSTOM
        }
    }

    fun stopDiscovery() {
        _isScanning.value = false
        udpListenerJob?.cancel()
        udpListenerJob = null
        val manager = nsdManager ?: return
        discoveryListeners.forEach { listener ->
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        discoveryListeners.clear()
    }

    fun getLocalIpAddress(): String {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val linkProps: LinkProperties? = cm?.getLinkProperties(network)
            linkProps?.linkAddresses?.forEach { linkAddr ->
                val addr = linkAddr.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress ?: "127.0.0.1"
                }
            }
        }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr: InetAddress = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
        }
        return "127.0.0.1"
    }
}
