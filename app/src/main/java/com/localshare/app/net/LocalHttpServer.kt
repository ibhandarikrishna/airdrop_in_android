package com.localshare.app.net

import android.content.Context
import android.util.Log
import com.localshare.app.data.TransferStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Tiny HTTP/1.1 server (no external library) that serves:
 *   GET  /                 -> the web page the iPhone/Mac opens in Safari (bundled in assets)
 *   GET  /api/info?k=      -> device name + list of files shared from Android
 *   GET  /dl/{id}?k=       -> download one file   (&inline=1 to view in browser)
 *   POST /up?k=&name=      -> raw file body upload (iPhone -> Android)
 * Every API call must carry the random session token `k` from the QR code.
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
            )
        }
        return JSONObject().put("device", deviceName).put("files", files)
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
        val saved = store.saveIncoming(name, mime, length, input)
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
        200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; 410 -> "Gone"
        411 -> "Length Required"; else -> "Error"
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    private fun pct(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun asciiName(s: String) = s.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")

    companion object {
        private const val TAG = "LocalHttpServer"
    }
}
