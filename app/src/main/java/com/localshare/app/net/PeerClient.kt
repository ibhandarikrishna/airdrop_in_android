package com.localshare.app.net

import android.content.Context
import com.localshare.app.data.OutgoingFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

class PeerClient(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun sendFiles(
        receiver: PeerDevice,
        senderName: String,
        files: List<OutgoingFile>,
    ) {
        require(files.isNotEmpty()) { "Add at least one file before sending." }
        val requestId = UUID.randomUUID().toString()
        val description = JSONArray()
        files.forEach { file ->
            description.put(
                JSONObject()
                    .put("id", file.id)
                    .put("name", file.name)
                    .put("size", file.size)
                    .put("mime", file.mime)
                    .put("folder", file.folderPath)
            )
        }
        request(
            receiver,
            "POST",
            "/peer/requests",
            JSONObject()
                .put("id", requestId)
                .put("sender", senderName)
                .put("files", description),
        )

        var decision: String
        val deadline = System.currentTimeMillis() + APPROVAL_TIMEOUT_MS
        do {
            Thread.sleep(800)
            decision = request(receiver, "GET", "/peer/requests/${pathPart(requestId)}/status")
                .optString("decision", "unknown")
        } while (decision == "pending" && System.currentTimeMillis() < deadline)
        when (decision) {
            "accepted" -> Unit
            "rejected" -> throw IOException("The other device declined the transfer.")
            else -> throw IOException("The other device did not approve the transfer in time.")
        }

        files.forEach { file -> upload(receiver, requestId, file) }
    }

    private fun upload(receiver: PeerDevice, requestId: String, file: OutgoingFile) {
        val connection = open(receiver, "POST", "/peer/requests/${pathPart(requestId)}/files/${pathPart(file.id)}")
        connection.setRequestProperty("Content-Type", file.mime)
        if (file.folderPath.isNotBlank()) {
            connection.setRequestProperty("X-AirShare-Folder", pathPart(file.folderPath))
        }
        if (file.size >= 0) connection.setFixedLengthStreamingMode(file.size)
        else connection.setChunkedStreamingMode(BUFFER_SIZE)
        connection.doOutput = true
        try {
            val source = resolver.openInputStream(file.uri)
                ?: throw IOException("Cannot open ${file.name}.")
            source.use { input ->
                connection.outputStream.use { output -> input.copyTo(output, BUFFER_SIZE) }
            }
            if (connection.responseCode !in 200..299) {
                throw IOException("Could not send ${file.name}: ${connection.responseCode}.")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun request(
        host: PeerDevice,
        method: String,
        path: String,
        body: JSONObject? = null,
    ): JSONObject {
        val connection = open(host, method, path)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("Peer request failed ($code): $response")
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(host: PeerDevice, method: String, path: String): HttpURLConnection {
        val address = if (host.host.contains(':') && !host.host.startsWith("[")) "[${host.host}]" else host.host
        val token = URLEncoder.encode(host.token, "UTF-8")
        return (URL("http://$address:${host.port}$path?k=$token").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
    }

    private fun pathPart(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val APPROVAL_TIMEOUT_MS = 120_000L
    }
}
