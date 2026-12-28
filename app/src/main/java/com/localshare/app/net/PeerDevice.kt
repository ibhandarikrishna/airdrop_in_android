package com.localshare.app.net

/** Another phone running Air Share, from its QR code or a typed address and code. */
data class PeerDevice(
    val name: String,
    val host: String,
    val port: Int,
    val token: String,
)
