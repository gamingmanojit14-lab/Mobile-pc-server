package com.example.engine

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.example.model.DiscoveredPcServer
import com.example.security.InputValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

data class ParsedPairingQr(
    val ipAddress: String,
    val port: Int,
    val pairingCode: String,
    val useTls: Boolean
)

/**
 * Automatic local Wi-Fi discovery of LoopCast PC Servers via Android NsdManager (mDNS _loopcast._tcp)
 * and UDP LAN broadcast probing on port 47821, plus QR pairing payload parsing.
 */
class PcDiscoveryClient(private val context: Context) {

    private val _discoveredServers = MutableStateFlow<List<DiscoveredPcServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredPcServer>> = _discoveredServers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun startMdnsDiscovery() {
        stopMdnsDiscovery()
        runCatching {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager
            _isScanning.value = true
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("_loopcast")) {
                        @Suppress("DEPRECATION")
                        manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = info.host?.hostAddress ?: return
                                if (InputValidator.isPrivateLanHost(host)) {
                                    addOrUpdateServer(
                                        DiscoveredPcServer(
                                            hostname = info.serviceName,
                                            ipAddress = host,
                                            port = info.port,
                                            discoveredVia = "mDNS"
                                        )
                                    )
                                }
                            }
                        })
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {
                    _isScanning.value = false
                }
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    _isScanning.value = false
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    _isScanning.value = false
                }
            }
            discoveryListener = listener
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stopMdnsDiscovery() {
        runCatching {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        }
        discoveryListener = null
        _isScanning.value = false
    }

    /**
     * Broadcasts a LoopCast UDP discovery probe on local Wi-Fi (port 47821) and collects
     * authentic responses from running LoopCast PC Servers within timeoutMs.
     */
    suspend fun scanLanBroadcast(timeoutMs: Long = 2200L): List<DiscoveredPcServer> = withContext(Dispatchers.IO) {
        _isScanning.value = true
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifiManager?.createMulticastLock("loopcast_lan_discovery")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        }.getOrNull()

        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 450
                val payload = "LOOPCAST_DISCOVER_V1".toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(
                    payload,
                    payload.size,
                    InetAddress.getByName("255.255.255.255"),
                    DISCOVERY_UDP_PORT
                )
                runCatching { socket.send(packet) }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    val responsePacket = DatagramPacket(buffer, buffer.size)
                    val received = runCatching {
                        socket.receive(responsePacket)
                        true
                    }.getOrDefault(false)
                    if (!received) continue

                    val text = String(responsePacket.data, 0, responsePacket.length, Charsets.UTF_8)
                    val hostAddr = responsePacket.address?.hostAddress ?: continue
                    if (!InputValidator.isPrivateLanHost(hostAddr)) continue
                    runCatching {
                        val json = JSONObject(text)
                        if (json.optString("service") == "loopcast-pc-server") {
                            addOrUpdateServer(
                                DiscoveredPcServer(
                                    hostname = json.optString("hostname", "LoopCast PC"),
                                    ipAddress = json.optString("ip", hostAddr),
                                    port = json.optInt("port", 8765),
                                    useTls = json.optBoolean("tls", false),
                                    discoveredVia = "UDP LAN"
                                )
                            )
                        }
                    }
                }
            }
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
            _isScanning.value = false
        }
        _discoveredServers.value
    }

    private fun addOrUpdateServer(server: DiscoveredPcServer) {
        val current = _discoveredServers.value.toMutableList()
        val idx = current.indexOfFirst { it.ipAddress == server.ipAddress && it.port == server.port }
        if (idx >= 0) current[idx] = server else current.add(server)
        _discoveredServers.value = current
    }

    companion object {
        const val SERVICE_TYPE = "_loopcast._tcp."
        const val DISCOVERY_UDP_PORT = 47821

        /**
         * Parses QR code payloads in the format:
         * loopcast://pair?ip=192.168.1.50&port=8765&code=482913&tls=0
         */
        fun parsePairingQrPayload(raw: String): ParsedPairingQr? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("loopcast://pair")) return null
            return runCatching {
                val uri = Uri.parse(trimmed)
                val ip = uri.getQueryParameter("ip")?.trim() ?: return null
                val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 8765
                val code = uri.getQueryParameter("code")?.trim() ?: return null
                val tls = uri.getQueryParameter("tls") == "1" || uri.getQueryParameter("tls") == "true"
                if (!InputValidator.isPrivateLanHost(ip) || !InputValidator.isValidPort(port) || code.length < 4) {
                    return null
                }
                ParsedPairingQr(ipAddress = ip, port = port, pairingCode = code, useTls = tls)
            }.getOrNull()
        }
    }
}
