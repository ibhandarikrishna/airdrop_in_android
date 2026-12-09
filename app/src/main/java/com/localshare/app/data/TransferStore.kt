package com.localshare.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.EOFException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/** A file on this Android phone that the iPhone/Mac can download. */
data class OutgoingFile(
    val id: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mime: String,
)

/** A file the iPhone/Mac is sending (or has sent) to this phone. */
data class IncomingFile(
    val id: Long,
    val name: String,
    val mime: String,
    val total: Long,
    val received: Long = 0,
    val done: Boolean = false,
    val failed: Boolean = false,
    val uri: Uri? = null,
)

class TransferStore(context: Context) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val ids = AtomicLong(1)

    private val _outgoing = MutableStateFlow<List<OutgoingFile>>(emptyList())
    val outgoing: StateFlow<List<OutgoingFile>> = _outgoing.asStateFlow()

    private val _incoming = MutableStateFlow<List<IncomingFile>>(emptyList())
    val incoming: StateFlow<List<IncomingFile>> = _incoming.asStateFlow()

    // ---------- outgoing (Android -> iPhone) ----------

    fun addOutgoing(uris: List<Uri>) {
        val described = uris.mapNotNull { describe(it) }
        _outgoing.update { current ->
            current + described.filter { n -> current.none { it.uri == n.uri } }
        }
    }

    fun removeOutgoing(id: String) = _outgoing.update { list -> list.filterNot { it.id == id } }

    fun clearOutgoing() = _outgoing.update { emptyList() }

    fun findOutgoing(id: String): OutgoingFile? = _outgoing.value.firstOrNull { it.id == id }

    private fun describe(uri: Uri): OutgoingFile? = runCatching {
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        val finalName = name ?: uri.lastPathSegment ?: "file"
        OutgoingFile(
            id = ids.getAndIncrement().toString(),
            uri = uri,
            name = finalName,
            size = size,
            mime = resolver.getType(uri) ?: guessMime(finalName),
        )
    }.getOrNull()

    // ---------- incoming (iPhone -> Android) ----------

    /**
     * Streams exactly [length] bytes from [source] into MediaStore.
     * Photos -> Pictures/LocalShare, videos -> Movies/LocalShare, everything else -> Download/LocalShare.
     * Blocking: call from a background thread.
     */
    fun saveIncoming(rawName: String, rawMime: String?, length: Long, source: InputStream): IncomingFile {
        val name = sanitizeName(rawName)
        val mime = rawMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: guessMime(name)
        val id = ids.getAndIncrement()
        _incoming.update { it + IncomingFile(id, name, mime, length) }

        val uri = insertPending(name, mime) ?: run {
            markFailed(id)
            throw IllegalStateException("Could not create file in storage")
        }

        try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Cannot open output")
            out.use { os ->
                val buf = ByteArray(64 * 1024)
                var remaining = length
                var done = 0L
                var lastReport = 0L
                while (remaining > 0) {
                    val n = source.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n < 0) throw EOFException("Connection closed after $done of $length bytes")
                    os.write(buf, 0, n)
                    remaining -= n
                    done += n
                    if (done - lastReport >= 512 * 1024) {
                        lastReport = done
                        updateIncoming(id) { it.copy(received = done) }
                    }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            updateIncoming(id) { it.copy(received = length, done = true, uri = uri) }
            return _incoming.value.first { it.id == id }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            markFailed(id)
            throw e
        }
    }

    fun clearFinishedIncoming() = _incoming.update { list -> list.filterNot { it.done || it.failed } }

    private fun insertPending(name: String, mime: String): Uri? {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val (collection, folder) = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(volume) to "Pictures/LocalShare"
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume) to "Movies/LocalShare"
            else -> MediaStore.Downloads.getContentUri(volume) to "Download/LocalShare"
        }
        fun values(path: String) = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return runCatching { resolver.insert(collection, values(folder)) }.getOrNull()
            // Fallback: some devices reject unusual image/video types in the media collections.
            ?: runCatching {
                resolver.insert(MediaStore.Downloads.getContentUri(volume), values("Download/LocalShare"))
            }.getOrNull()
    }

    private fun updateIncoming(id: Long, change: (IncomingFile) -> IncomingFile) =
        _incoming.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun markFailed(id: Long) = updateIncoming(id) { it.copy(failed = true) }

    companion object {
        fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }

        fun sanitizeName(name: String): String {
            val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""[\u0000-\u001f:*?"<>|]"""), "_")
                .trim().trimStart('.')
            return cleaned.take(120).ifBlank { "file" }
        }
    }
}
