package com.localshare.app

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localshare.app.data.TransferStore
import com.localshare.app.net.HotspotController
import com.localshare.app.net.LocalHttpServer
import com.localshare.app.net.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private var server: LocalHttpServer? = null
    private var hotspot: HotspotController? = null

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
        server?.stop()
        server = null
        _status.value = ShareStatus.Idle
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
        stop()
    }

    private fun url(ip: String, port: Int, token: String) = "http://$ip:$port/?k=$token"

    private fun deviceName(): String {
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty()
        return if (model.startsWith(maker, ignoreCase = true)) model
        else "${maker.replaceFirstChar { it.uppercase() }} $model".trim()
    }

    private fun randomToken(): String {
        val chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return (1..12).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}
