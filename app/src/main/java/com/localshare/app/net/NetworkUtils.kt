package com.localshare.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    /** IPv4 address of this phone on the Wi-Fi network it is connected to (as a client). */
    fun wifiClientIp(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val lp = cm.getLinkProperties(network) ?: continue
            lp.linkAddresses
                .map { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.let { return it.hostAddress }
        }
        return null
    }

    /**
     * IPv4 address of the local-only hotspot interface.
     * The hotspot interface is not a "Network" in ConnectivityManager, so we take every
     * private IPv4 address on the device and drop the ones that belong to normal networks
     * (Wi-Fi client, mobile data, VPN).
     */
    fun hotspotIp(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val known = cm.allNetworks
            .mapNotNull { cm.getLinkProperties(it) }
            .flatMap { lp -> lp.linkAddresses.mapNotNull { it.address.hostAddress } }
            .toSet()

        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val candidates = interfaces
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { ni ->
                ni.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress && it.hostAddress !in known }
                    .map { ni.name to it.hostAddress!! }
            }

        return candidates.maxByOrNull { (name, ip) ->
            var score = 0
            if (name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap")) score += 3
            if (name.startsWith("wlan")) score += 2
            if (ip.endsWith(".1")) score += 1 // hotspot owner is usually x.x.x.1
            score
        }?.second
    }
}
