package com.localshare.app.net

import android.content.Context
import com.localshare.app.data.OutgoingFile
import com.localshare.app.data.TransferStore
import org.json.JSONObject
import java.io.File
import java.io.IOException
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

    class SessionEndedException : IOException("The other phone stopped sharing.")

    data class RemoteFile(val id: String, val name: String, val size: Long, val mime: String, val folder: String)
    data class RemoteInfo(val device: String, val files: List<RemoteFile>)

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
            return RemoteInfo(json.optString("device").ifBlank { remote.name }.take(80), files)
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

    /** Uploads one of this phone's shared files to the other phone (same as the browser's Send tab). */
    fun upload(file: OutgoingFile) {
        var temp: File? = null
        try {
            var length = file.size
            if (length < 0) {
                // The server needs a Content-Length; stage unknown-size files in the cache first.
                val staged = File.createTempFile("upload", null, appContext.cacheDir)
                temp = staged
                (resolver.openInputStream(file.uri) ?: throw IOException("Cannot open ${file.name}.")).use { input ->
                    staged.outputStream().use { input.copyTo(it, BUFFER_SIZE) }
                }
                length = staged.length()
            }
            val stagedFile: File? = temp
            val folderQuery = if (file.folderPath.isBlank()) "" else "&folder=${pathPart(file.folderPath)}"
            val connection = open("POST", "/up", "&name=${pathPart(file.name)}$folderQuery")
            try {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", file.mime)
                connection.setFixedLengthStreamingMode(length)
                val source = stagedFile?.inputStream() ?: resolver.openInputStream(file.uri)
                    ?: throw IOException("Cannot open ${file.name}.")
                source.use { input -> connection.outputStream.use { input.copyTo(it, BUFFER_SIZE) } }
                checkStatus(connection)
            } finally {
                connection.disconnect()
            }
        } finally {
            temp?.delete()
        }
    }

    private fun checkStatus(connection: HttpURLConnection) {
        val code = connection.responseCode
        if (code == 403) throw SessionEndedException()
        if (code !in 200..299) throw IOException("The other phone answered with error $code.")
    }

    private fun open(method: String, path: String, extraQuery: String): HttpURLConnection {
        val host = if (remote.host.contains(':') && !remote.host.startsWith("[")) "[${remote.host}]" else remote.host
        val token = URLEncoder.encode(remote.token, "UTF-8")
        return (URL("http://$host:${remote.port}$path?k=$token$extraQuery").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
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
