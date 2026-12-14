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
import com.localshare.app.net.PeerClient
import com.localshare.app.net.PeerDevice
import com.localshare.app.net.PeerDiscovery
import com.localshare.app.net.PeerTransferRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom

enum class ShareMode { HOTSPOT, WIFI }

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

    private val _isSendingToPeer = MutableStateFlow(false)
    val isSendingToPeer: StateFlow<Boolean> = _isSendingToPeer.asStateFlow()

    private val _pendingPeerRequests = MutableStateFlow<List<PeerTransferRequest>>(emptyList())
    val pendingPeerRequests: StateFlow<List<PeerTransferRequest>> = _pendingPeerRequests.asStateFlow()

    private val _peerMessage = MutableStateFlow<String?>(null)
    val peerMessage: StateFlow<String?> = _peerMessage.asStateFlow()

    private var server: LocalHttpServer? = null
    private var hotspot: HotspotController? = null
    private var peerDiscovery: PeerDiscovery? = null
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
        _isSendingToPeer.value = false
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
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull()
        val host = uri?.host
        val token = uri?.fragment
        if (uri == null || uri.scheme != "http" || host.isNullOrBlank() || token.isNullOrBlank() || uri.port <= 0) {
            _peerMessage.value = "That QR code isn't an Air Share code. Scan the QR on the other phone's Air Share screen."
            return
        }
        val peer = PeerDevice(name = host, host = host, port = uri.port, token = token)
        _nearbyPeers.update { list -> list.filterNot { it.host == host && it.port == peer.port } + peer }
        _peerMessage.value = "Connected to $host. Add files and tap Send."
    }

    fun stopDiscoveringPeers() {
        peerDiscovery?.stopDiscovery()
        _isDiscoveringPeers.value = false
        _nearbyPeers.value = emptyList()
    }

    fun sendToPeer(peer: PeerDevice) {
        if (_isSendingToPeer.value) return
        val files = store.outgoing.value
        if (files.isEmpty()) {
            _peerMessage.value = "Add files or a folder before sending."
            return
        }
        _isSendingToPeer.value = true
        _peerMessage.value = "Waiting for ${peer.name} to approve ${files.size} file(s)…"
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    PeerClient(getApplication()).sendFiles(peer, deviceName(), files)
                }
                _peerMessage.value = "Sent ${files.size} file(s) to ${peer.name}."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _peerMessage.value = e.message ?: "Could not send files to ${peer.name}."
            } finally {
                _isSendingToPeer.value = false
            }
        }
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
