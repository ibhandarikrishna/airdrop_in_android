package com.localshare.app.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import android.util.Size
import com.localshare.app.data.StorageFullException
import com.localshare.app.data.TransferStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Tiny HTTP/1.1 server (no external library) that serves:
 *   GET  /                 -> the web page the iPhone/Mac opens in Safari (bundled in assets)
 *   GET  /api/info?k=      -> device name + list of files shared from Android
 *   GET  /dl/{id}?k=       -> download one file   (&inline=1 to view in browser)
 *   GET  /thumb/{id}?k=    -> small preview of a shared photo
 *   GET  /zip?k=&ids=      -> several files in one ZIP ("Download all")
 *   POST /up?k=&name=&folder= -> raw file body upload (iPhone/Mac/other phone -> this phone)
 * API calls must carry the random session token `k` from the QR code or the typed access code.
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
    private val activeConnections = AtomicInteger(0)
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private data class Attempts(val count: Int, val since: Long)
    private val failedAttempts = ConcurrentHashMap<String, Attempts>()
    private val tokenBytes = token.uppercase().toByteArray(Charsets.UTF_8)
    @Volatile private var running = false

    /** One download the page asked to track with `&batch=`. A browser may request the same download twice. */
    private class Delivery {
        val running = AtomicInteger(0)
        val broken: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var sent = 0
        @Volatile var delivered: List<String>? = null
    }

    private val deliveries: MutableMap<String, Delivery> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Delivery>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Delivery>) = size > MAX_DELIVERIES
        },
    )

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
                val remote = socket.inetAddress
                // Only phones/computers on the same local network or hotspot may connect, never mobile data/VPN peers.
                // Mobile networks and VPNs also use private addresses, so check which connection it arrived on too.
                if (!isLocalAddress(remote) || isLockedOut(remote) || activeConnections.get() >= MAX_CONNECTIONS ||
                    NetworkUtils.isMobileOrVpnAddress(context, socket.localAddress)
                ) {
                    runCatching { socket.close() }
                    continue
                }
                activeConnections.incrementAndGet()
                openSockets.add(socket)
                // stop() may have closed the open sockets just before this one was added.
                if (!running) runCatching { socket.close() }
                try {
                    pool.execute {
                        try {
                            handle(socket)
                        } finally {
                            openSockets.remove(socket)
                            activeConnections.decrementAndGet()
                        }
                    }
                } catch (e: Exception) {
                    openSockets.remove(socket)
                    activeConnections.decrementAndGet()
                    runCatching { socket.close() }
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        // Interrupting a thread doesn't unblock socket I/O; closing the socket ends the transfer.
        openSockets.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    // ------------------------------------------------------------------

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
    ) {
        var delivery: Delivery? = null
        var sentIds: List<String> = emptyList()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val req = readRequest(input) ?: return
                try {
                    route(req, s.inetAddress, input, out)
                    out.flush()
                    req.delivery?.let { if (req.sentIds.isNotEmpty() && wasReceived(s, input)) it.delivered = req.sentIds }
                } catch (e: StorageFullException) {
                    sendText(out, 507, "Not enough free space on the phone")
                    out.flush()
                    drain(s, input)
                } finally {
                    req.delivery?.running?.decrementAndGet()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Request failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Written data may still be waiting in buffers, so a finished write doesn't prove the file arrived.
     * A browser closes the connection normally once it has everything, and resets it when it gave up earlier.
     */
    private fun wasReceived(socket: Socket, input: InputStream): Boolean = try {
        socket.shutdownOutput()
        socket.soTimeout = RECEIPT_TIMEOUT_MS
        input.read() < 0
    } catch (e: IOException) {
        false
    }

    /** Closing with unread upload data resets the connection, and the sender may never see the response. */
    private fun drain(socket: Socket, input: InputStream) {
        socket.shutdownOutput()
        socket.soTimeout = 2_000
        val deadline = System.currentTimeMillis() + DRAIN_TIMEOUT_MS
        val buffer = ByteArray(64 * 1024)
        while (System.currentTimeMillis() < deadline && input.read(buffer) >= 0) Unit
    }

    private fun route(req: Request, remote: InetAddress, input: InputStream, out: OutputStream) {
        when {
            !isAllowedHost(req.headers["host"]) -> sendText(out, 421, "Open the address from the QR code")

            req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                sendBytes(out, 200, "text/html; charset=utf-8", indexHtml)

            req.path == "/favicon.ico" -> sendText(out, 404, "Not found")

            !checkToken(req.query["k"], remote) ->
                sendJson(out, 403, JSONObject().put("error", "bad_token"))

            req.method == "GET" && req.path == "/api/info" -> sendJson(out, 200, info(req))

            req.method == "GET" && req.path.startsWith("/dl/") -> {
                trackDelivery(req)
                serveDownload(req, out)
            }

            req.method == "GET" && req.path == "/zip" -> {
                trackDelivery(req)
                serveZip(req, out)
            }

            req.method == "GET" && req.path.startsWith("/thumb/") ->
                serveThumbnail(req.path.removePrefix("/thumb/"), out)

            req.method == "POST" && req.path == "/up" -> receiveUpload(req, input, out)

            else -> sendText(out, 404, "Not found")
        }
    }

    private fun trackDelivery(req: Request) {
        val id = req.query["batch"]?.takeIf { it.matches(Regex("[a-z0-9]{8,40}")) } ?: return
        val delivery = synchronized(deliveries) { deliveries.getOrPut(id) { Delivery() } }
        delivery.running.incrementAndGet()
        req.delivery = delivery
    }

    private fun deliveryReport(ids: List<String>): JSONObject {
        val report = JSONObject()
        ids.forEach { id ->
            val delivery = deliveries[id] ?: return@forEach
            val delivered = delivery.delivered
            val state = if (delivered != null) "done" else if (delivery.running.get() > 0) "sending" else "failed"
            report.put(
                id,
                JSONObject()
                    .put("state", state)
                    .put("sent", delivery.sent)
                    .put("ids", JSONArray(delivered.orEmpty()))
                    .put("broken", JSONArray(delivery.broken.toList())),
            )
        }
        return report
    }

    private fun info(req: Request): JSONObject {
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
        return JSONObject().put("device", deviceName).put("files", files).put("free", store.availableSpace())
            .put("batches", deliveryReport(req.query["batches"].orEmpty().split(',').filter { it.isNotEmpty() }))
    }

    private fun serveDownload(req: Request, out: OutputStream) {
        val inline = req.query["inline"] == "1"
        val file = store.findOutgoing(req.path.removePrefix("/dl/"))
            ?: return sendText(out, 404, "File no longer shared")
        // Safari only plays videos from servers that support byte ranges. There is no ETag to
        // validate If-Range against, so those requests get the whole file.
        val range = if (file.size < 0 || req.headers.containsKey("if-range")) ByteRange.Full
        else parseByteRange(req.headers["range"], file.size)
        if (range == ByteRange.Unsatisfiable) {
            return writeHead(out, 416, "text/plain; charset=utf-8", 0, mapOf("Content-Range" to "bytes */${file.size}"))
        }
        val stream = runCatching { context.contentResolver.openInputStream(file.uri) }.getOrNull()
            ?: return sendText(out, 410, "File is no longer available on the phone")
        stream.use { src ->
            // HTML/SVG/XML could run script on this page's origin, so never render them and sandbox them.
            val active = ACTIVE_MIME_PARTS.any { file.mime.contains(it, ignoreCase = true) }
            val disposition = (if (inline && !active) "inline" else "attachment") +
                "; filename=\"${asciiName(file.name)}\"; filename*=UTF-8''${pct(file.name)}"
            val headers = mutableMapOf("Content-Disposition" to disposition)
            if (active) headers["Content-Security-Policy"] = "sandbox"
            if (file.size < 0) {
                headers["Transfer-Encoding"] = "chunked"
                writeHead(out, 200, file.mime, null, headers)
                src.copyChunked(out)
                req.sentIds = listOf(file.id)
                return
            }
            headers["Accept-Ranges"] = "bytes"
            if (range is ByteRange.Partial) {
                src.skipFully(range.start)
                headers["Content-Range"] = "bytes ${range.start}-${range.endInclusive}/${file.size}"
                writeHead(out, 206, file.mime, range.length, headers)
                src.copyExactly(out, range.length)
            } else {
                writeHead(out, 200, file.mime, file.size, headers)
                src.copyExactly(out, file.size)
                req.sentIds = listOf(file.id)
            }
        }
    }

    /** Streams the requested files as one ZIP. Files that can't be opened are left out and reported as broken. */
    private fun serveZip(req: Request, out: OutputStream) {
        val wanted = req.query["ids"].orEmpty().split(',').toSet()
        val files = store.outgoing.value.filter { it.id in wanted }
        if (files.isEmpty()) return sendText(out, 404, "Files no longer shared")
        val name = "AirShare-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"
        val headers = mapOf("Content-Disposition" to "attachment; filename=\"$name\"", "Transfer-Encoding" to "chunked")
        writeHead(out, 200, "application/zip", null, headers)

        val chunked = ChunkedOutputStream(out)
        val buffered = BufferedOutputStream(chunked, 64 * 1024)
        val zip = object : ZipOutputStream(buffered) {
            init {
                buf = ByteArray(64 * 1024) // the default 512 bytes is slow for large files
            }
        }
        zip.setLevel(Deflater.NO_COMPRESSION) // photos and videos don't shrink, so don't spend time on it
        val usedPaths = HashSet<String>()
        val sent = ArrayList<String>()
        val buffer = ByteArray(64 * 1024)
        for (file in files) {
            val source = runCatching { context.contentResolver.openInputStream(file.uri) }.getOrNull()
            if (source == null) {
                req.delivery?.broken?.add(file.id)
                continue
            }
            source.use {
                val folder = TransferStore.sanitizeRelativePath(file.folderPath)
                val path = listOf(folder, TransferStore.sanitizeName(file.name)).filter { it.isNotEmpty() }.joinToString("/")
                zip.putNextEntry(ZipEntry(uniquePath(path, usedPaths)))
                while (true) {
                    val read = try {
                        source.read(buffer)
                    } catch (e: Exception) {
                        // A half-written file can't be taken back out of the ZIP, so the whole download has to fail.
                        req.delivery?.broken?.add(file.id)
                        throw e
                    }
                    if (read < 0) break
                    zip.write(buffer, 0, read)
                }
                zip.closeEntry()
            }
            sent += file.id
            req.delivery?.sent = sent.size
        }
        if (sent.isEmpty()) throw IOException("None of the files could be opened")
        zip.finish()
        buffered.flush()
        chunked.finish()
        req.sentIds = sent
    }

    private fun serveThumbnail(id: String, out: OutputStream) {
        val file = store.findOutgoing(id)?.takeIf { it.mime.startsWith("image/") }
            ?: return sendText(out, 404, "No preview")
        val resolver = context.contentResolver
        val bitmap = runCatching { resolver.loadThumbnail(file.uri, Size(THUMBNAIL_PX, THUMBNAIL_PX), null) }
            .recoverCatching {
                // Not every app that shares photos provides thumbnails; decode a scaled-down copy instead.
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, file.uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / THUMBNAIL_PX))
                }
            }
            .getOrNull() ?: return sendText(out, 404, "No preview")
        val png = bitmap.hasAlpha()
        val bytes = ByteArrayOutputStream().also {
            bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 80, it)
        }.toByteArray()
        val type = if (png) "image/png" else "image/jpeg"
        writeHead(out, 200, type, bytes.size.toLong(), mapOf("Cache-Control" to "private, max-age=3600"))
        out.write(bytes)
    }

    private fun receiveUpload(req: Request, input: InputStream, out: OutputStream) {
        val length = req.headers["content-length"]?.toLongOrNull()
            ?: return sendText(out, 411, "Content-Length required")
        if (length < 0) return sendText(out, 400, "Invalid file size")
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
        val deadline = System.currentTimeMillis() + HEAD_TIMEOUT_MS
        while (true) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            // Slow senders must not hold a connection slot forever (MAX_CONNECTIONS).
            if (buf.size() > 16 * 1024 || System.currentTimeMillis() > deadline) return null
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
        if ("Cache-Control" !in extra) sb.append("Cache-Control: no-store\r\n")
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
        200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; 403 -> "Forbidden"
        404 -> "Not Found"; 410 -> "Gone"; 411 -> "Length Required"
        416 -> "Range Not Satisfiable"; 421 -> "Misdirected Request"
        507 -> "Insufficient Storage"
        else -> "Error"
    }

    /** Constant-time token check with a per-address lockout against guessing. Codes are uppercase-only. */
    private fun checkToken(candidate: String?, remote: InetAddress): Boolean {
        val key = remote.hostAddress.orEmpty()
        val ok = candidate != null &&
            MessageDigest.isEqual(candidate.trim().uppercase().toByteArray(Charsets.UTF_8), tokenBytes)
        if (ok) {
            failedAttempts.remove(key)
        } else {
            val now = System.currentTimeMillis()
            failedAttempts.compute(key) { _, old ->
                if (old == null || now - old.since > LOCKOUT_MS) Attempts(1, now) else old.copy(count = old.count + 1)
            }
        }
        return ok
    }

    private fun isLockedOut(remote: InetAddress): Boolean {
        val attempts = failedAttempts[remote.hostAddress.orEmpty()] ?: return false
        return attempts.count >= MAX_FAILED_ATTEMPTS && System.currentTimeMillis() - attempts.since <= LOCKOUT_MS
    }

    /** Blocks DNS-rebinding: browsers must use the IP address from the QR code, not a hostname. */
    private fun isAllowedHost(host: String?): Boolean {
        if (host.isNullOrBlank() || host.startsWith("[")) return true
        return host.substringBefore(':').matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
    }

    private fun isLocalAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        // IPv6 unique-local addresses (fc00::/7) are private too.
        return address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    private fun pct(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun asciiName(s: String) = s.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")

    companion object {
        private const val TAG = "LocalHttpServer"
        private const val MAX_CONNECTIONS = 32
        private const val MAX_FAILED_ATTEMPTS = 10
        private const val LOCKOUT_MS = 5 * 60 * 1000L
        private const val HEAD_TIMEOUT_MS = 15_000L
        private const val DRAIN_TIMEOUT_MS = 10_000L
        private const val THUMBNAIL_PX = 160
        private const val MAX_DELIVERIES = 500

        /** Long, because the browser may wait for the user to answer "Do you want to download?". */
        private const val RECEIPT_TIMEOUT_MS = 5 * 60 * 1000
        private val ACTIVE_MIME_PARTS = listOf("html", "svg", "xml", "javascript")
    }
}
