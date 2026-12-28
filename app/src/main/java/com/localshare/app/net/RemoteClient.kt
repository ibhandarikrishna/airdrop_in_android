package com.localshare.app.net

import android.content.Context
import com.localshare.app.data.OutgoingFile
import com.localshare.app.data.StorageFullException
import com.localshare.app.data.TransferStore
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Talks to another phone's Air Share server using the same API as the browser page:
 * list its shared files, download them, and upload files back to it.
 */
class RemoteClient(context: Context, private val store: TransferStore, private val remote: PeerDevice) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    @Volatile private var closed = false
    @Volatile private var active: HttpURLConnection? = null

    class SessionEndedException : IOException("The other phone stopped sharing.")

    data class RemoteFile(val id: String, val name: String, val size: Long, val mime: String, val folder: String)
    data class RemoteInfo(val device: String, val files: List<RemoteFile>, val free: Long)

    /** Aborts the current transfer and refuses new ones. Does network work: call off the main thread. */
    fun close() {
        closed = true
        active?.disconnect()
    }

    fun info(): RemoteInfo {
        val connection = open("GET", "/api/info", "")
        try {
            checkStatus(connection)
            if (connection.contentLengthLong > MAX_INFO_BYTES) throw IOException("File list is too large.")
            val body = connection.inputStream.use { input ->
                val bytes = input.readNBytesCompat(MAX_INFO_BYTES + 1)
                if (bytes.size > MAX_INFO_BYTES) throw IOException("File list is too large.")
                String(bytes, Charsets.UTF_8)
            }
            val json = JSONObject(body)
            val array = json.optJSONArray("files")
            val count = minOf(array?.length() ?: 0, MAX_FILES)
            val files = (0 until count).mapNotNull { i ->
                val item = array!!.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                if (id.isBlank()) null
                else RemoteFile(
                    id = id,
                    name = item.optString("name", "file"),
                    size = item.optLong("size", -1),
                    mime = item.optString("mime", "application/octet-stream"),
                    folder = item.optString("folder"),
                )
            }
            return RemoteInfo(
                device = json.optString("device").ifBlank { remote.name }.take(80),
                files = files,
                free = json.optLong("free", Long.MAX_VALUE),
            )
        } finally {
            connection.disconnect()
        }
    }

    /** Downloads the original bytes of [file] and saves them like any other received file. */
    fun download(file: RemoteFile) {
        val connection = open("GET", "/dl/${pathPart(file.id)}", "")
        try {
            checkStatus(connection)
            val mime = connection.contentType?.substringBefore(';')?.trim() ?: file.mime
            connection.inputStream.use { input ->
                store.saveIncoming(file.name, mime, connection.contentLengthLong, input, file.folder)
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Uploads one of this phone's shared files to the other phone (same as the browser's Send tab).
     * [remoteFree] is the space the other phone reported, so a file that can't fit is never sent.
     */
    fun upload(file: OutgoingFile, remoteFree: Long) {
        var temp: File? = null
        try {
            var length = file.size
            if (length < 0) {
                // The server needs a Content-Length; stage unknown-size files in the cache first.
                val staged = File.createTempFile("upload", null, appContext.cacheDir)
                temp = staged
                (resolver.openInputStream(file.uri) ?: throw IOException("Cannot open ${file.name}.")).use { input ->
                    staged.outputStream().use { copy(input, it) }
                }
                length = staged.length()
            }
            if (length > remoteFree) throw remoteFull(file)
            val stagedFile: File? = temp
            val folderQuery = if (file.folderPath.isBlank()) "" else "&folder=${pathPart(file.folderPath)}"
            val connection = open("POST", "/up", "&name=${pathPart(file.name)}$folderQuery")
            try {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", file.mime)
                connection.setFixedLengthStreamingMode(length)
                val source = stagedFile?.inputStream() ?: resolver.openInputStream(file.uri)
                    ?: throw IOException("Cannot open ${file.name}.")
                source.use { input -> connection.outputStream.use { copy(input, it) } }
                if (connection.responseCode == 507) throw remoteFull(file)
                checkStatus(connection)
            } finally {
                connection.disconnect()
            }
        } finally {
            temp?.delete()
        }
    }

    private fun remoteFull(file: OutgoingFile) =
        StorageFullException("Not enough free space on the other phone for ${file.name}.")

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            checkOpen()
            val read = input.read(buffer)
            if (read < 0) return
            output.write(buffer, 0, read)
        }
    }

    private fun checkOpen() {
        if (closed) throw IOException("Disconnected.")
    }

    private fun checkStatus(connection: HttpURLConnection) {
        val code = connection.responseCode
        checkOpen()
        if (code == 403) throw SessionEndedException()
        if (code !in 200..299) throw IOException("The other phone answered with error $code.")
    }

    private fun open(method: String, path: String, extraQuery: String): HttpURLConnection {
        checkOpen()
        val host = if (remote.host.contains(':') && !remote.host.startsWith("[")) "[${remote.host}]" else remote.host
        val token = URLEncoder.encode(remote.token, "UTF-8")
        val url = URL("http://$host:${remote.port}$path?k=$token$extraQuery")
        val wifi = NetworkUtils.wifiNetworkFor(appContext, remote.host)
        return ((wifi?.openConnection(url) ?: url.openConnection()) as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            active = this
        }
    }

    private fun pathPart(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MAX_INFO_BYTES = 2 * 1024 * 1024
        private const val MAX_FILES = 2_000
        private const val BUFFER_SIZE = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 30_000
    }
}
