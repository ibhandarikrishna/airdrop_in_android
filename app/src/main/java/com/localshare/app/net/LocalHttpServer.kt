package com.localshare.app.net

import android.content.Context
import android.util.Log
import com.localshare.app.data.TransferStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

/**
 * Tiny HTTP/1.1 server (no external library) that serves:
 *   GET  /                 -> the web page the iPhone/Mac opens in Safari (bundled in assets)
 *   GET  /api/info?k=      -> device name + list of files shared from Android
 *   GET  /dl/{id}?k=       -> download one file   (&inline=1 to view in browser)
 *   POST /up?k=&name=      -> raw file body upload (iPhone -> Android)
 * API calls must carry the random session token `k` from the QR code or local service discovery.
 * One request per connection (Connection: close) keeps it simple and robust.
 */
class LocalHttpServer(
    private val context: Context,
    private val store: TransferStore,
    private val token: String,
    private val deviceName: String,
) {
    private var serverSocket: ServerSocket? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    @Volatile private var running = false
    private val peerRequests = ConcurrentHashMap<String, PeerTransferRequest>()
    private val peerDecisions = ConcurrentHashMap<String, String>()
    private val receivedPeerFiles = ConcurrentHashMap.newKeySet<String>()
    private val _pendingPeerRequests = MutableStateFlow<List<PeerTransferRequest>>(emptyList())
    val pendingPeerRequests: StateFlow<List<PeerTransferRequest>> = _pendingPeerRequests

    private val indexHtml: ByteArray by lazy {
        context.assets.open("web/index.html").use { it.readBytes() }
    }

    val port: Int get() = serverSocket?.localPort ?: -1

    /** Binds on all interfaces (hotspot / Wi-Fi). Falls back to a random free port. */
    @Throws(IOException::class)
    fun start(preferredPort: Int = 8080) {
        val ss = try {
            ServerSocket(preferredPort)
        } catch (e: IOException) {
            ServerSocket(0)
        }
        serverSocket = ss
        running = true
        thread(name = "http-accept", isDaemon = true) {
            while (running) {
                val socket = try {
                    ss.accept()
                } catch (e: IOException) {
                    break
                }
                pool.execute { handle(socket) }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        pool.shutdownNow()
    }

    fun decidePeerRequest(id: String, accepted: Boolean): Boolean {
        if (!peerRequests.containsKey(id)) return false
        val decision = if (accepted) "accepted" else "rejected"
        if (peerDecisions.putIfAbsent(id, decision) != null) return false
        publishPeerRequests()
        return true
    }

    // ------------------------------------------------------------------

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
    )

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val req = readRequest(input) ?: return
                route(req, input, out)
                out.flush()
            } catch (e: Exception) {
                Log.w(TAG, "Request failed: ${e.message}")
            }
        }
    }

    private fun route(req: Request, input: InputStream, out: OutputStream) {
        when {
            req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                sendBytes(out, 200, "text/html; charset=utf-8", indexHtml)

            req.path == "/favicon.ico" -> sendText(out, 404, "Not found")

            req.query["k"]?.equals(token, ignoreCase = true) != true ->
                sendJson(out, 403, JSONObject().put("error", "bad_token"))

            req.method == "GET" && req.path == "/api/info" -> sendJson(out, 200, info())

            req.method == "GET" && req.path == "/peer/requests" -> sendJson(out, 200, pendingRequestsJson())

            req.method == "POST" && req.path == "/peer/requests" -> receivePeerRequest(req, input, out)

            req.method == "POST" && req.path.matches(Regex("""/peer/requests/[^/]+/decision""")) ->
                decidePeerRequest(req, input, out)

            req.method == "GET" && req.path.matches(Regex("""/peer/requests/[^/]+/status""")) ->
                peerRequestStatus(req.path, out)

            req.method == "POST" && req.path.matches(Regex("""/peer/requests/[^/]+/files/[^/]+""")) ->
                receivePeerFile(req, input, out)

            req.method == "GET" && req.path.startsWith("/dl/") ->
                serveDownload(req.path.removePrefix("/dl/"), req.query["inline"] == "1", out)

            req.method == "POST" && req.path == "/up" -> receiveUpload(req, input, out)

            else -> sendText(out, 404, "Not found")
        }
    }

    private fun info(): JSONObject {
        val files = JSONArray()
        store.outgoing.value.forEach { f ->
            files.put(
                JSONObject()
                    .put("id", f.id)
                    .put("name", f.name)
                    .put("size", f.size)
                    .put("mime", f.mime)
                    .put("folder", f.folderPath)
            )
        }
        return JSONObject().put("device", deviceName).put("files", files)
    }

    private fun receivePeerRequest(req: Request, input: InputStream, out: OutputStream) {
        val body = readJsonBody(req, input) ?: return sendText(out, 400, "Invalid request")
        val id = body.optString("id")
        val sender = body.optString("sender").take(80)
        val filesJson = body.optJSONArray("files")
        if (!id.matches(Regex("""[A-Za-z0-9-]{1,80}""")) || sender.isBlank() ||
            filesJson == null || filesJson.length() !in 1..500
        ) return sendText(out, 400, "Invalid transfer request")

        val files = (0 until filesJson.length()).mapNotNull { index ->
            val item = filesJson.optJSONObject(index) ?: return@mapNotNull null
            val fileId = item.optString("id")
            val name = item.optString("name")
            val size = item.optLong("size", -1)
            val mime = item.optString("mime", "application/octet-stream")
            if (fileId.isBlank() || name.isBlank() || size < -1) null
            else PeerFile(fileId, TransferStore.sanitizeName(name), size, mime, item.optString("folder"))
        }
        if (files.size != filesJson.length() || files.map { it.id }.distinct().size != files.size) {
            return sendText(out, 400, "Invalid file list")
        }
        val request = PeerTransferRequest(id, sender, files)
        if (peerRequests.putIfAbsent(id, request) != null) return sendText(out, 409, "Request already exists")
        publishPeerRequests()
        sendJson(out, 202, JSONObject().put("ok", true))
    }

    private fun decidePeerRequest(req: Request, input: InputStream, out: OutputStream) {
        val id = req.path.removePrefix("/peer/requests/").removeSuffix("/decision")
        val request = peerRequests[id] ?: return sendText(out, 404, "Request not found")
        val body = readJsonBody(req, input) ?: return sendText(out, 400, "Invalid decision")
        if (!body.has("accepted")) return sendText(out, 400, "Missing decision")
        val accepted = body.optBoolean("accepted")
        if (peerRequests[id] != request || !decidePeerRequest(id, accepted)) {
            return sendText(out, 409, "Request already decided")
        }
        sendJson(out, 200, JSONObject().put("decision", if (accepted) "accepted" else "rejected"))
    }

    private fun peerRequestStatus(path: String, out: OutputStream) {
        val id = path.removePrefix("/peer/requests/").removeSuffix("/status")
        val decision = peerDecisions[id] ?: if (peerRequests.containsKey(id)) "pending" else "unknown"
        sendJson(out, if (decision == "unknown") 404 else 200, JSONObject().put("decision", decision))
    }

    private fun receivePeerFile(req: Request, input: InputStream, out: OutputStream) {
        val parts = req.path.removePrefix("/peer/requests/").split('/')
        if (parts.size != 3 || parts[1] != "files") return sendText(out, 400, "Invalid file request")
        val request = peerRequests[parts[0]] ?: return sendText(out, 404, "Request not found")
        if (peerDecisions[request.id] != "accepted") return sendText(out, 403, "Transfer not approved")
        val file = request.files.firstOrNull { it.id == parts[2] }
            ?: return sendText(out, 404, "File not requested")
        val contentLength = req.headers["content-length"]?.toLongOrNull()
        val isChunked = req.headers["transfer-encoding"].equals("chunked", ignoreCase = true)
        if (contentLength != null && isChunked) return sendText(out, 400, "Ambiguous file length")
        if (contentLength == null && !isChunked) return sendText(out, 411, "Content-Length required")
        if (contentLength != null && contentLength < 0) return sendText(out, 400, "Invalid file size")
        if (file.size >= 0 && contentLength != file.size) return sendText(out, 400, "File size changed")
        val fileKey = "${request.id}:${file.id}"
        if (!receivedPeerFiles.add(fileKey)) return sendText(out, 409, "File already received")
        val saved = try {
            store.saveIncoming(
                file.name,
                req.headers["content-type"]?.substringBefore(';')?.trim() ?: file.mime,
                contentLength ?: -1L,
                if (isChunked) ChunkedInputStream(input) else input,
                decode(req.headers["x-airshare-folder"].orEmpty()),
            )
        } catch (e: Exception) {
            receivedPeerFiles.remove(fileKey)
            throw e
        }
        if (request.files.all { receivedPeerFiles.contains("${request.id}:${it.id}") }) {
            peerRequests.remove(request.id)
            peerDecisions.remove(request.id)
            request.files.forEach { receivedPeerFiles.remove("${request.id}:${it.id}") }
            publishPeerRequests()
        }
        sendJson(out, 200, JSONObject().put("ok", true).put("name", saved.name))
    }

    private fun pendingRequestsJson(): JSONObject {
        val pending = JSONArray()
        _pendingPeerRequests.value.forEach { request ->
            val files = JSONArray()
            request.files.forEach { file ->
                files.put(
                    JSONObject()
                        .put("id", file.id)
                        .put("name", file.name)
                        .put("size", file.size)
                        .put("mime", file.mime)
                        .put("folder", file.folder)
                )
            }
            pending.put(JSONObject().put("id", request.id).put("sender", request.sender).put("files", files))
        }
        return JSONObject().put("requests", pending)
    }

    private fun publishPeerRequests() {
        _pendingPeerRequests.value = peerRequests.values
            .filter { !peerDecisions.containsKey(it.id) }
            .sortedBy { it.id }
    }

    private fun readJsonBody(req: Request, input: InputStream): JSONObject? {
        val length = req.headers["content-length"]?.toIntOrNull() ?: return null
        if (length !in 1..MAX_JSON_BYTES) return null
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(bytes, offset, length - offset)
            if (count < 0) return null
            offset += count
        }
        return runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
    }

    private class ChunkedInputStream(private val source: InputStream) : InputStream() {
        private var remaining = 0L
        private var finished = false

        override fun read(): Int {
            beginChunk()
            if (finished) return -1
            val value = source.read()
            if (value < 0) throw EOFException("Incomplete chunked request")
            remaining--
            if (remaining == 0L) consumeChunkEnding()
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            beginChunk()
            if (finished) return -1
            val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count < 0) throw EOFException("Incomplete chunked request")
            remaining -= count
            if (remaining == 0L) consumeChunkEnding()
            return count
        }

        private fun beginChunk() {
            if (remaining > 0 || finished) return
            val sizeText = readLine().substringBefore(';').trim()
            val size = sizeText.toLongOrNull(16)
                ?: throw IOException("Invalid chunk size")
            if (size < 0) throw IOException("Invalid chunk size")
            if (size == 0L) {
                while (readLine().isNotEmpty()) Unit
                finished = true
            } else {
                remaining = size
            }
        }

        private fun consumeChunkEnding() {
            if (source.read() != 13 || source.read() != 10) {
                throw IOException("Invalid chunk ending")
            }
        }

        private fun readLine(): String {
            val line = ByteArrayOutputStream()
            var previous = -1
            while (line.size() <= MAX_CHUNK_LINE_BYTES) {
                val current = source.read()
                if (current < 0) throw EOFException("Incomplete chunked request")
                if (previous == 13 && current == 10) {
                    val bytes = line.toByteArray()
                    return String(bytes, 0, bytes.size - 1, Charsets.US_ASCII)
                }
                line.write(current)
                previous = current
            }
            throw IOException("Chunk header is too long")
        }
    }

    private fun serveDownload(id: String, inline: Boolean, out: OutputStream) {
        val file = store.findOutgoing(id) ?: return sendText(out, 404, "File no longer shared")
        val stream = runCatching { context.contentResolver.openInputStream(file.uri) }.getOrNull()
            ?: return sendText(out, 410, "File is no longer available on the phone")
        stream.use { src ->
            val disposition = (if (inline) "inline" else "attachment") +
                "; filename=\"${asciiName(file.name)}\"; filename*=UTF-8''${pct(file.name)}"
            writeHead(
                out, 200, file.mime, file.size.takeIf { it >= 0 },
                mapOf("Content-Disposition" to disposition),
            )
            src.copyTo(out, 64 * 1024)
        }
    }

    private fun receiveUpload(req: Request, input: InputStream, out: OutputStream) {
        val length = req.headers["content-length"]?.toLongOrNull()
            ?: return sendText(out, 411, "Content-Length required")
        if (req.headers["expect"].equals("100-continue", ignoreCase = true)) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            out.flush()
        }
        val name = req.query["name"] ?: "file"
        val mime = req.headers["content-type"]?.substringBefore(';')?.trim()
        val saved = store.saveIncoming(name, mime, length, input, req.query["folder"].orEmpty())
        sendJson(out, 200, JSONObject().put("ok", true).put("name", saved.name))
    }

    // ---------------- HTTP plumbing ----------------

    private fun readRequest(input: InputStream): Request? {
        val head = readHead(input) ?: return null
        val lines = head.split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]
        val path = decode(target.substringBefore('?'))
        val query = target.substringAfter('?', "")
            .split('&')
            .filter { it.isNotEmpty() }
            .associate { kv -> decode(kv.substringBefore('=')) to decode(kv.substringAfter('=', "")) }
        val headers = lines.drop(1)
            .filter { ':' in it }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return Request(method, path, query, headers)
    }

    /** Reads bytes up to and including the blank line that ends the HTTP head. */
    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0 // progress through \r\n\r\n
        while (true) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            if (buf.size() > 16 * 1024) return null
            state = when {
                b == 13 && state == 2 -> 3
                b == 13 -> 1
                b == 10 && state == 1 -> 2
                b == 10 && state == 3 -> 4
                else -> 0
            }
            if (state == 4) return buf.toString("ISO-8859-1").trimEnd()
        }
    }

    private fun writeHead(
        out: OutputStream,
        code: Int,
        type: String,
        length: Long?,
        extra: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
        sb.append("Content-Type: ").append(type).append("\r\n")
        if (length != null) sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Connection: close\r\n")
        extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendBytes(out: OutputStream, code: Int, type: String, body: ByteArray) {
        writeHead(out, code, type, body.size.toLong())
        out.write(body)
    }

    private fun sendText(out: OutputStream, code: Int, text: String) =
        sendBytes(out, code, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))

    private fun sendJson(out: OutputStream, code: Int, json: JSONObject) =
        sendBytes(out, code, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 403 -> "Forbidden"
        404 -> "Not Found"; 409 -> "Conflict"; 410 -> "Gone"; 411 -> "Length Required"
        else -> "Error"
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    private fun pct(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun asciiName(s: String) = s.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")

    companion object {
        private const val TAG = "LocalHttpServer"
        private const val MAX_JSON_BYTES = 1024 * 1024
        private const val MAX_CHUNK_LINE_BYTES = 8192
    }
}
