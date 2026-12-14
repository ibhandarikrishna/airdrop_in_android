package com.localshare.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap

class PeerDiscovery(context: Context) {
    private val manager = context.applicationContext.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var token: String? = null
    private var onPeersChanged: ((List<PeerDevice>) -> Unit)? = null
    private val peers = ConcurrentHashMap<String, PeerDevice>()

    @Suppress("DEPRECATION")
    fun advertise(
        port: Int,
        accessToken: String,
        deviceName: String,
        onError: (Int) -> Unit,
    ) {
        stopAdvertising()
        token = accessToken
        val service = NsdServiceInfo().apply {
            serviceName = "AirShare-${accessToken.take(5)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("token", accessToken)
            setAttribute("device", deviceName.take(60))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = onError(errorCode)
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = listener
        manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    @Suppress("DEPRECATION")
    fun discover(
        onChanged: (List<PeerDevice>) -> Unit,
        onError: (Int) -> Unit,
    ) {
        stopDiscovery()
        onPeersChanged = onChanged
        peers.clear()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                stopDiscovery()
                onError(errorCode)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                stopDiscovery()
                onError(errorCode)
            }
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                peers.remove(serviceInfo.serviceName)
                publish()
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.trimEnd('.') != SERVICE_TYPE.trimEnd('.')) return
                manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val attributes = info.attributes
                        val remoteToken = attributes["token"]?.toString(Charsets.UTF_8) ?: return
                        if (remoteToken == token) return
                        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                                ?: info.hostAddresses.firstOrNull()?.hostAddress
                        } else {
                            @Suppress("DEPRECATION")
                            info.host?.hostAddress
                        } ?: return
                        peers[info.serviceName] = PeerDevice(
                            name = attributes["device"]?.toString(Charsets.UTF_8) ?: info.serviceName,
                            host = address,
                            port = info.port,
                            token = remoteToken,
                        )
                        publish()
                    }
                })
            }
        }
        discovery = listener
        manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stopDiscovery() {
        discovery?.let { listener ->
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        discovery = null
        peers.clear()
        publish()
    }

    fun stop() {
        stopDiscovery()
        stopAdvertising()
    }

    private fun stopAdvertising() {
        registration?.let { listener ->
            runCatching { manager.unregisterService(listener) }
        }
        registration = null
        token = null
    }

    private fun publish() {
        onPeersChanged?.invoke(peers.values.sortedBy { it.name })
    }

    companion object {
        private const val SERVICE_TYPE = "_airshare._tcp."
    }
}
