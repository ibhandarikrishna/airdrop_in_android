package com.localshare.app

import android.app.Application
import android.content.Intent
import android.net.InetAddresses
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localshare.app.data.StorageFullException
import com.localshare.app.data.TransferStore
import com.localshare.app.net.HotspotController
import com.localshare.app.net.LocalHttpServer
import com.localshare.app.net.NetworkUtils
import com.localshare.app.net.PeerDevice
import com.localshare.app.net.PeerTransferRequest
import com.localshare.app.net.RemoteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet6Address
import java.security.SecureRandom
import kotlin.concurrent.thread

enum class ShareMode { HOTSPOT, WIFI }

/** Another phone this app connected to by scanning its QR code. */
data class RemoteConnection(val name: String, val host: String, val reachable: Boolean)

private const val SYNC_INTERVAL_MS = 2_000L
private const val MAX_ATTEMPTS = 3
private const val TOKEN_LENGTH = 10
private const val DEFAULT_PORT = 8080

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

    private val _remote = MutableStateFlow<RemoteConnection?>(null)
    /** The other phone this app scanned and is syncing with (browser-style), or null. */
    val remote: StateFlow<RemoteConnection?> = _remote.asStateFlow()

    private val _pendingConnection = MutableStateFlow<PeerDevice?>(null)
    /** A scanned phone waiting for the user to confirm before any file is exchanged. */
    val pendingConnection: StateFlow<PeerDevice?> = _pendingConnection.asStateFlow()

    private val _pendingPeerRequests = MutableStateFlow<List<PeerTransferRequest>>(emptyList())
    val pendingPeerRequests: StateFlow<List<PeerTransferRequest>> = _pendingPeerRequests.asStateFlow()

    private val _peerMessage = MutableStateFlow<String?>(null)
    val peerMessage: StateFlow<String?> = _peerMessage.asStateFlow()

    private var server: LocalHttpServer? = null
    private var hotspot: HotspotController? = null
    private var remoteJob: Job? = null
    private var remoteClient: RemoteClient? = null
    private var pendingRequestsJob: Job? = null

    fun start(mode: ShareMode) {
        val s = _status.value
        if (s is ShareStatus.Starting || s is ShareStatus.Ready) return
        _status.value = ShareStatus.Starting

        viewModelScope.launch {
            val token = randomToken()
            val srv = LocalHttpServer(getApplication(), store, token, deviceName())
            try {
                withContext(Dispatchers.IO) { srv.start(DEFAULT_PORT) }
            } catch (e: IOException) {
                fail("Could not start local server: ${e.message}")
                return@launch
            }
            server = srv
            pendingRequestsJob = viewModelScope.launch {
                srv.pendingPeerRequests.collect { _pendingPeerRequests.value = it }
            }

            when (mode) {
                ShareMode.WIFI -> {
                    val ip = NetworkUtils.wifiClientIp(getApplication())
                    if (ip == null) {
                        fail("This phone is not connected to Wi-Fi. Connect both devices to the same Wi-Fi, or use Phone hotspot.")
                    } else {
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
        server?.stop()
        server = null
        _pendingPeerRequests.value = emptyList()
        _peerMessage.value = null
        _status.value = ShareStatus.Idle
    }

    /** Handles the QR shown by another Air Share phone: http://ip:port/#token */
    fun connectFromQr(raw: String) {
        val text = raw.trim()
        if (text.startsWith("WIFI:", ignoreCase = true)) {
            _peerMessage.value = "That's the hotspot Wi-Fi code. Join it with your Camera app or Wi-Fi settings, then scan the second QR code here."
            return
        }
        val uri = runCatching { Uri.parse(text) }.getOrNull()
        val host = uri?.host?.removePrefix("[")?.removeSuffix("]")
        val token = uri?.fragment
        if (uri == null || uri.scheme != "http" || host.isNullOrBlank() || token.isNullOrBlank() ||
            !isValidToken(token) || uri.port !in 1..65535
        ) {
            _peerMessage.value = "That QR code isn't an Air Share code. Scan the QR on the other phone's Air Share screen."
            return
        }
        if (!isPrivateNetworkAddress(host)) {
            // Never sync files with internet hosts or this phone itself, only with a phone on the local network.
            _peerMessage.value = "That QR code points outside your local network, so Air Share won't connect to it."
            return
        }
        _peerMessage.value = null
        _pendingConnection.value = PeerDevice(name = host, host = host, port = uri.port, token = token)
    }

    /**
     * Connects with the address and code shown on the other phone, for when the QR scanner is unavailable.
     * Returns an error to show next to the fields, or null when the connection is ready to confirm.
     */
    fun connectManually(address: String, code: String): String? {
        val text = address.trim()
        val uri = runCatching { Uri.parse(if ("://" in text) text else "http://$text") }.getOrNull()
        val host = uri?.host?.removePrefix("[")?.removeSuffix("]")
        val port = if (uri == null || uri.port == -1) DEFAULT_PORT else uri.port
        if (uri?.scheme?.lowercase() != "http" || host.isNullOrBlank() || port !in 1..65535) {
            return "Enter the address shown on the other phone, like 192.168.1.5:$DEFAULT_PORT."
        }
        if (!isPrivateNetworkAddress(host)) return "That address isn't on your local network."
        val token = code.filterNot { it.isWhitespace() }.uppercase()
        if (token.length != TOKEN_LENGTH || !isValidToken(token)) {
            return "Enter the $TOKEN_LENGTH-character code shown on the other phone."
        }
        _peerMessage.value = null
        _pendingConnection.value = PeerDevice(name = host, host = host, port = port, token = token)
        return null
    }

    private fun isValidToken(token: String) = token.matches(Regex("[A-Za-z0-9]{8,64}"))

    fun confirmConnection() {
        val peer = _pendingConnection.value ?: return
        _pendingConnection.value = null
        connectTo(peer)
    }

    fun cancelConnection() {
        _pendingConnection.value = null
    }

    private fun isPrivateNetworkAddress(host: String): Boolean {
        // Only accept IP literals: a hostname would need DNS, which could point anywhere.
        if (!InetAddresses.isNumericAddress(host)) return false
        val address = runCatching { InetAddresses.parseNumericAddress(host) }.getOrNull() ?: return false
        if (address.isLoopbackAddress || address.isAnyLocalAddress) return false
        return address.isSiteLocalAddress || address.isLinkLocalAddress ||
            (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC)
    }

    /**
     * Works like the browser page: keeps the other phone's shared list in sync, downloads every new
     * file it adds, and uploads every file added here under Send. Each file transfers once.
     */
    fun connectTo(peer: PeerDevice) {
        disconnectRemote()
        _peerMessage.value = null
        _remote.value = RemoteConnection(peer.name, peer.host, reachable = false)
        val client = RemoteClient(getApplication(), store, peer)
        remoteClient = client
        remoteJob = viewModelScope.launch(Dispatchers.IO) {
            val history = getApplication<LocalShareApp>().syncHistory
                .getOrPut(peer.token.uppercase()) { SyncHistory() }
            val downloaded = history.downloaded
            val uploaded = history.uploaded
            val failures = mutableMapOf<String, Int>()

            // One bad file (expired access, storage error) must not stop the files after it.
            fun attempt(key: String, label: String, done: () -> Unit, transfer: () -> Unit) {
                ensureActive()
                try {
                    transfer()
                    done()
                } catch (e: RemoteClient.SessionEndedException) {
                    throw e
                } catch (e: StorageFullException) {
                    ensureActive()
                    failures[key] = MAX_ATTEMPTS
                    _peerMessage.value = e.message
                } catch (e: Exception) {
                    ensureActive()
                    // If the other phone can't be reached this throws too: an outage doesn't count against the file.
                    client.info()
                    val count = (failures[key] ?: 0) + 1
                    failures[key] = count
                    if (count == MAX_ATTEMPTS) _peerMessage.value = "Couldn't $label after $MAX_ATTEMPTS tries."
                }
            }

            while (isActive) {
                try {
                    val info = client.info()
                    onMain { _remote.update { it?.copy(name = info.device, reachable = true) } }
                    for (file in info.files) {
                        val key = "dl:${file.id}"
                        if (file.id in downloaded || (failures[key] ?: 0) >= MAX_ATTEMPTS) continue
                        attempt(key, "download \"${file.name}\"", { downloaded += file.id }) { client.download(file) }
                    }
                    for (file in store.outgoing.value) {
                        val key = "up:${file.id}"
                        if (file.id in uploaded || (failures[key] ?: 0) >= MAX_ATTEMPTS) continue
                        attempt(key, "send \"${file.name}\"", { uploaded += file.id }) { client.upload(file, info.free) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteClient.SessionEndedException) {
                    onMain {
                        _remote.value = null
                        _peerMessage.value = "The other phone stopped sharing. Scan its new QR code to reconnect."
                    }
                    break
                } catch (e: Exception) {
                    onMain { _remote.update { it?.copy(reachable = false) } }
                }
                delay(SYNC_INTERVAL_MS)
            }
        }
    }

    /** Skipped once the job is cancelled, so an old connection can never change the state of a new one. */
    private suspend fun onMain(block: () -> Unit) = withContext(Dispatchers.Main) { block() }

    fun disconnectRemote() {
        remoteJob?.cancel()
        remoteJob = null
        // Cancelling can't interrupt blocking I/O, so also close the connection to end the current file.
        remoteClient?.let { client -> thread(name = "remote-close") { client.close() } }
        remoteClient = null
        _remote.value = null
    }

    fun decidePeerRequest(requestId: String, accepted: Boolean) {
        val currentServer = server ?: return
        currentServer.decidePeerRequest(requestId, accepted)
        if (!accepted) _peerMessage.value = "Transfer declined."
    }

    fun clearPeerMessage() {
        _peerMessage.value = null
    }

    /** Reads names and sizes in the background: cloud and other providers can be slow to answer. */
    fun addOutgoing(uris: List<Uri>, persistAccess: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            if (persistAccess) {
                val resolver = getApplication<Application>().contentResolver
                uris.forEach { uri ->
                    runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
            }
            store.addOutgoing(uris)
        }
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
        // Uppercase-only without look-alikes (I, O, 0, 1) so it can be typed on a Mac; ~50 bits of entropy.
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return (1..TOKEN_LENGTH).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}
