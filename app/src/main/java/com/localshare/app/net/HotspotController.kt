package com.localshare.app.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Starts Android's "local-only hotspot": a private Wi-Fi network created by this phone
 * that has NO internet. The iPhone/Mac joins it and talks only to this phone,
 * so no mobile data is used at all.
 */
class HotspotController(context: Context) {

    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    // Android may answer a start request after stop(). All callbacks and stop() run on the main thread.
    private var cancelled = false

    data class Credentials(val ssid: String, val password: String?)

    @SuppressLint("MissingPermission") // checked by the UI before calling
    fun start(
        onStarted: (Credentials) -> Unit,
        onStopped: () -> Unit,
        onFailed: (String) -> Unit,
    ) {
        val started = onStarted
        val stopped = onStopped
        val failed = onFailed
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    if (cancelled) {
                        r.close()
                        return
                    }
                    reservation = r
                    started(readCredentials(r))
                }

                override fun onStopped() {
                    reservation = null
                    if (!cancelled) stopped()
                }

                override fun onFailed(reason: Int) {
                    if (cancelled) return
                    failed(
                        when (reason) {
                            ERROR_INCOMPATIBLE_MODE ->
                                "Turn off your normal mobile hotspot (and try turning Wi-Fi off), then try again."
                            ERROR_TETHERING_DISALLOWED ->
                                "Hotspot is blocked on this phone (device policy)."
                            ERROR_NO_CHANNEL ->
                                "No free Wi-Fi channel. Try again in a moment."
                            else -> "Could not start hotspot (code $reason)."
                        }
                    )
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            failed("Permission missing, or Location is turned off. Turn on Location and try again.")
        } catch (e: IllegalStateException) {
            failed("A hotspot request is already running. Stop and try again.")
        }
    }

    fun stop() {
        cancelled = true
        reservation?.close()
        reservation = null
    }

    @Suppress("DEPRECATION")
    private fun readCredentials(r: WifiManager.LocalOnlyHotspotReservation): Credentials =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = r.softApConfiguration
            Credentials(c.ssid.orEmpty().trim('"'), c.passphrase)
        } else {
            val c = r.wifiConfiguration
            Credentials(c?.SSID.orEmpty().trim('"'), c?.preSharedKey?.trim('"'))
        }
}
