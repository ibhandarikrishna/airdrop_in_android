package com.localshare.app

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localshare.app.data.TransferStore
import com.localshare.app.net.HotspotController
import com.localshare.app.net.LocalHttpServer
import com.localshare.app.net.NetworkUtils
import com.localshare.app.net.PeerDevice
import com.localshare.app.net.PeerDiscovery
import com.localshare.app.net.PeerTransferRequest
import com.localshare.app.net.RemoteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom

enum class ShareMode { HOTSPOT, WIFI }

/** Another phone this app connected to by scanning its QR code. */
data class RemoteConnection(val name: String, val host: String, val reachable: Boolean)

private const val SYNC_INTERVAL_MS = 2_000L
private const val MAX_ATTEMPTS = 3

sealed interface ShareStatus {
    data object Idle : ShareStatus
    data object Starting : ShareStatus
    data class Ready(
        val mode: ShareMode,
        /** Null when the hotspot address could not be detected: the UI shows a manual fallback. */
        val url: String?,
        val port: Int,
        val token: String,
        val ssid: String? = null,
        val password: String? = null,
        val diagnostics: String? = null,
    ) : ShareStatus
    data class Error(val message: String) : ShareStatus
}

class ShareViewModel(app: Application) : AndroidViewModel(app) {

    val store: TransferStore = (app as LocalShareApp).store

    private val _status = MutableStateFlow<ShareStatus>(ShareStatus.Idle)
    val status: StateFlow<ShareStatus> = _status.asStateFlow()

    private val _nearbyPeers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val nearbyPeers: StateFlow<List<PeerDevice>> = _nearbyPeers.asStateFlow()

    private val _isDiscoveringPeers = MutableStateFlow(false)
    val isDiscoveringPeers: StateFlow<Boolean> = _isDiscoveringPeers.asStateFlow()

    private val _remote = MutableStateFlow<RemoteConnection?>(null)
    /** The other phone this app scanned and is syncing with (browser-style), or null. */
    val remote: StateFlow<RemoteConnection?> = _remote.asStateFlow()

    private val _pendingPeerRequests = MutableStateFlow<List<PeerTransferRequest>>(emptyList())
    val pendingPeerRequests: StateFlow<List<PeerTransferRequest>> = _pendingPeerRequests.asStateFlow()

    private val _peerMessage = MutableStateFlow<String?>(null)
    val peerMessage: StateFlow<String?> = _peerMessage.asStateFlow()

    private var server: LocalHttpServer? = null
    private var hotspot: HotspotController? = null
    private var peerDiscovery: PeerDiscovery? = null
    private var remoteJob: Job? = null
    private var pendingRequestsJob: Job? = null

    fun start(mode: ShareMode) {
        val s = _status.value
        if (s is ShareStatus.Starting || s is ShareStatus.Ready) return
        _status.value = ShareStatus.Starting

        viewModelScope.launch {
            val token = randomToken()
            val srv = LocalHttpServer(getApplication(), store, token, deviceName())
            try {
                withContext(Dispatchers.IO) { srv.start() }
            } catch (e: IOException) {
                fail("Could not start local server: ${e.message}")
                return@launch
            }
            server = srv
            peerDiscovery = PeerDiscovery(getApplication())
            pendingRequestsJob = viewModelScope.launch {
                srv.pendingPeerRequests.collect { _pendingPeerRequests.value = it }
            }

            when (mode) {
                ShareMode.WIFI -> {
                    val ip = NetworkUtils.wifiClientIp(getApplication())
                    if (ip == null) {
                        fail("This phone is not connected to Wi-Fi. Connect both devices to the same Wi-Fi, or use Phone hotspot.")
                    } else {
                        advertisePeerServer(srv, token)
                        _status.value = ShareStatus.Ready(mode, url(ip, srv.port, token), srv.port, token)
                    }
                }

                ShareMode.HOTSPOT -> {
                    val hc = HotspotController(getApplication())
                    hotspot = hc
                    hc.start(
                        onStarted = { creds ->
                            viewModelScope.launch {
                                val ip = waitForHotspotIp()
                                if (_status.value !is ShareStatus.Starting) return@launch // stopped meanwhile
                                advertisePeerServer(srv, token)
                                // Keep the hotspot running even if the address is unknown:
                                // the user can read it on the iPhone (Wi-Fi › (i) › Router).
                                _status.value = ShareStatus.Ready(
                                    mode = mode,
                                    url = ip?.let { url(it, srv.port, token) },
                                    port = srv.port,
                                    token = token,
                                    ssid = creds.ssid,
                                    password = creds.password,
                                    diagnostics = if (ip == null) NetworkUtils.diagnostics(getApplication()) else null,
                                )
                            }
                        },
                        onStopped = {
                            if (_status.value is ShareStatus.Ready) fail("The hotspot was turned off by the system.")
                        },
                        onFailed = { msg -> fail(msg) },
                    )
                }
            }
        }
    }

    fun stop() {
        hotspot?.stop()
        hotspot = null
        pendingRequestsJob?.cancel()
        pendingRequestsJob = null
        peerDiscovery?.stop()
        peerDiscovery = null
        server?.stop()
        server = null
        _nearbyPeers.value = emptyList()
        _isDiscoveringPeers.value = false
        _pendingPeerRequests.value = emptyList()
        _peerMessage.value = null
        _status.value = ShareStatus.Idle
    }

    fun discoverPeers() {
        _peerMessage.value = null
        val discovery = peerDiscovery
        if (discovery == null) {
            _peerMessage.value = "Start sharing on this phone before finding nearby devices."
            return
        }
        _isDiscoveringPeers.value = true
        discovery.discover(
            onChanged = { _nearbyPeers.value = it },
            onError = { code ->
                _isDiscoveringPeers.value = false
                _peerMessage.value = "Nearby discovery failed (code $code)."
            },
        )
    }

    /** Handles the QR shown by another Air Share phone: http://ip:port/#token */
    fun connectFromQr(raw: String) {
        val text = raw.trim()
        if (text.startsWith("WIFI:", ignoreCase = true)) {
            _peerMessage.value = "That's the hotspot Wi-Fi code. Join it with your Camera app or Wi-Fi settings, then scan the second QR code here."
            return
        }
        val uri = runCatching { Uri.parse(text) }.getOrNull()
        val host = uri?.host
        val token = uri?.fragment
        if (uri == null || uri.scheme != "http" || host.isNullOrBlank() || token.isNullOrBlank() || uri.port <= 0) {
            _peerMessage.value = "That QR code isn't an Air Share code. Scan the QR on the other phone's Air Share screen."
            return
        }
        connectTo(PeerDevice(name = host, host = host, port = uri.port, token = token))
    }

    /**
     * Works like the browser page: keeps the other phone's shared list in sync, downloads every new
     * file it adds, and uploads every file added here under Send. Each file transfers once.
     */
    fun connectTo(peer: PeerDevice) {
        disconnectRemote()
        _peerMessage.value = null
        _remote.value = RemoteConnection(peer.name, peer.host, reachable = false)
        remoteJob = viewModelScope.launch(Dispatchers.IO) {
            val client = RemoteClient(getApplication(), store, peer)
            val downloaded = mutableSetOf<String>()
            val uploaded = mutableSetOf<String>()
            val failures = mutableMapOf<String, Int>()
            while (isActive) {
                try {
                    val info = client.info()
                    _remote.update { it?.copy(name = info.device, reachable = true) }
                    for (file in info.files) {
                        val key = "dl:${file.id}"
                        if (file.id in downloaded || (failures[key] ?: 0) >= MAX_ATTEMPTS) continue
                        try {
                            client.download(file)
                            downloaded += file.id
                        } catch (e: RemoteClient.SessionEndedException) {
                            throw e
                        } catch (e: IOException) {
                            failures[key] = (failures[key] ?: 0) + 1
                        }
                    }
                    for (file in store.outgoing.value) {
                        val key = "up:${file.id}"
                        if (file.id in uploaded || (failures[key] ?: 0) >= MAX_ATTEMPTS) continue
                        try {
                            client.upload(file)
                            uploaded += file.id
                        } catch (e: RemoteClient.SessionEndedException) {
                            throw e
                        } catch (e: IOException) {
                            failures[key] = (failures[key] ?: 0) + 1
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteClient.SessionEndedException) {
                    _remote.value = null
                    _peerMessage.value = "The other phone stopped sharing. Scan its new QR code to reconnect."
                    break
                } catch (e: Exception) {
                    _remote.update { it?.copy(reachable = false) }
                }
                delay(SYNC_INTERVAL_MS)
            }
        }
    }

    fun disconnectRemote() {
        remoteJob?.cancel()
        remoteJob = null
        _remote.value = null
    }

    fun stopDiscoveringPeers() {
        peerDiscovery?.stopDiscovery()
        _isDiscoveringPeers.value = false
        _nearbyPeers.value = emptyList()
    }

    fun decidePeerRequest(requestId: String, accepted: Boolean) {
        val currentServer = server ?: return
        currentServer.decidePeerRequest(requestId, accepted)
        if (!accepted) _peerMessage.value = "Transfer declined."
    }

    fun clearPeerMessage() {
        _peerMessage.value = null
    }

    fun addOutgoingFolder(uri: Uri, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.addOutgoingFolder(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Could not read that folder: ${e.message ?: "access denied"}")
            }
        }
    }

    fun showError(message: String) {
        stop()
        _status.value = ShareStatus.Error(message)
    }

    private fun fail(message: String) = showError(message)

    private fun advertisePeerServer(server: LocalHttpServer, token: String) {
        peerDiscovery?.advertise(server.port, token, deviceName()) { code ->
            _peerMessage.value = "Could not advertise this phone nearby (code $code)."
        }
    }

    /** The hotspot interface can take a moment to get its IP address. */
    private suspend fun waitForHotspotIp(): String? {
        repeat(25) {
            NetworkUtils.hotspotIp(getApplication())?.let { return it }
            delay(400)
        }
        return null
    }

    override fun onCleared() {
        disconnectRemote()
        stop()
    }

    private fun url(ip: String, port: Int, token: String) = "http://$ip:$port/#$token"

    private fun deviceName(): String {
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty()
        return if (model.startsWith(maker, ignoreCase = true)) model
        else "${maker.replaceFirstChar { it.uppercase() }} $model".trim()
    }

    private fun randomToken(): String {
        val chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return (1..8).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}
