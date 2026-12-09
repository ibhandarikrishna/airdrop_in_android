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
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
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
     * We list every private IPv4 address on the device and drop only those that belong to
     * internet-capable networks (Wi-Fi client, mobile data, VPN). The hotspot never has
     * internet, so it is kept even on Android versions that register it as a "local network".
     */
    fun hotspotIp(context: Context): String? {
        val internetAddresses = internetNetworkAddresses(context)
        return ipv4Candidates()
            .filter { (name, ip) -> ip !in internetAddresses && !isMobileOrVpn(name) }
            .maxByOrNull { (name, ip) ->
                var score = 0
                if (name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap")) score += 3
                if (name.startsWith("wlan")) score += 2
                if (ip.endsWith(".1")) score += 1 // the hotspot owner is usually x.x.x.1
                score
            }?.second
    }

    /** Short text listing interfaces and addresses, shown on screen to help debugging. */
    fun diagnostics(context: Context): String {
        val internet = internetNetworkAddresses(context)
        val all = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        val lines = all.mapNotNull { ni ->
            val addrs = ni.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
            if (addrs.isEmpty()) null
            else {
                val up = runCatching { ni.isUp }.getOrDefault(false)
                "${ni.name}${if (up) "" else "(down)"}: " +
                    addrs.joinToString { if (it in internet) "$it*" else it }
            }
        }
        return if (lines.isEmpty()) "no IPv4 interfaces visible" else lines.joinToString("; ")
    }

    private fun ipv4Candidates(): List<Pair<String, String>> {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
        return interfaces
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { ni ->
                ni.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress }
                    .mapNotNull { addr -> addr.hostAddress?.let { ni.name to it } }
            }
    }

    private fun internetNetworkAddresses(context: Context): Set<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks
            .filter { n ->
                cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }
            .mapNotNull { cm.getLinkProperties(it) }
            .flatMap { lp -> lp.linkAddresses.mapNotNull { it.address.hostAddress } }
            .toSet()
    }

    private fun isMobileOrVpn(name: String) =
        name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") ||
            name.startsWith("dummy") || name.startsWith("v4-")
}
