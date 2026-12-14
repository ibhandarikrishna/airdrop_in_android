package com.localshare.app.net

data class PeerFile(
    val id: String,
    val name: String,
    val size: Long,
    val mime: String,
    val folder: String,
)

data class PeerTransferRequest(
    val id: String,
    val sender: String,
    val files: List<PeerFile>,
)

data class PeerDevice(
    val name: String,
    val host: String,
    val port: Int,
    val token: String,
)
