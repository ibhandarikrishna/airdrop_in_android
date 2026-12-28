package com.localshare.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    /** IPv4 address of this phone on the Wi-Fi network it is connected to (as a client). */
    fun wifiClientIp(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!isPlainWifi(caps)) continue
            val lp = cm.getLinkProperties(network) ?: continue
            lp.linkAddresses
                .map { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.let { return it.hostAddress }
        }
        return null
    }

    /**
     * The Wi-Fi network that directly contains [host], or null to use the default route. Without this,
     * Android sends traffic over mobile data when the Wi-Fi (such as a hotspot) has no internet.
     */
    fun wifiNetworkFor(context: Context, host: String): Network? = runCatching {
        val address = InetAddresses.parseNumericAddress(host)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Going around an active VPN can be forbidden, so leave routing to the VPN in that case.
        val active = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return@runCatching null
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { network ->
            cm.getNetworkCapabilities(network)?.let(::isPlainWifi) == true &&
                cm.getLinkProperties(network)?.routes.orEmpty().any { !it.isDefaultRoute && it.matches(address) }
        }
    }.getOrNull()

    /** True if [local], one of this phone's own addresses, belongs to mobile data or a VPN. */
    fun isMobileOrVpnAddress(context: Context, local: InetAddress): Boolean {
        val name = runCatching { NetworkInterface.getByInetAddress(local)?.name }.getOrNull()
        if (name != null && isMobileOrVpn(name)) return true
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.any { network ->
                val caps = cm.getNetworkCapabilities(network)
                caps != null &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) &&
                    cm.getLinkProperties(network)?.linkAddresses.orEmpty().any { it.address == local }
            }
        }.getOrDefault(false)
    }

    /** A VPN running over Wi-Fi reports both transports, so Wi-Fi alone isn't enough. */
    private fun isPlainWifi(caps: NetworkCapabilities) =
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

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
            name.startsWith("dummy") || name.startsWith("v4-") || name.startsWith("ppp") ||
            name.startsWith("wg") || name.startsWith("ipsec")
}
