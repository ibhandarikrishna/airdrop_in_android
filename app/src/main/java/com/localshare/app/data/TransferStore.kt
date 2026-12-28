package com.localshare.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/** A file on this Android phone that the iPhone/Mac can download. */
data class OutgoingFile(
    val id: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mime: String,
    val folderPath: String = "",
)

/** A file the iPhone/Mac is sending (or has sent) to this phone. */
data class IncomingFile(
    val id: Long,
    val name: String,
    val mime: String,
    val total: Long,
    val folderPath: String = "",
    val received: Long = 0,
    val done: Boolean = false,
    val failed: Boolean = false,
    val uri: Uri? = null,
)

class StorageFullException(message: String) : IOException(message)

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

    fun addOutgoingFolder(treeUri: Uri) {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val visited = mutableSetOf<String>()
        val described = mutableListOf<OutgoingFile>()
        val rootName = queryDocumentName(treeUri, rootId)
            ?: throw IllegalStateException("Could not read the selected folder name")

        fun visit(documentId: String, path: String) {
            if (!visited.add(documentId)) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idColumn)
                    val name = cursor.getString(nameColumn) ?: "file"
                    if (cursor.getString(mimeColumn) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        visit(childId, listOf(path, name).filter { it.isNotBlank() }.joinToString("/"))
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val file = describe(uri, path)
                        if (file != null) described += file.copy(
                            name = TransferStore.sanitizeName(name),
                            size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else -1L,
                        )
                    }
                }
            } ?: throw IllegalStateException("Could not read the selected folder")
        }

        visit(rootId, rootName)
        _outgoing.update { current ->
            current + described.filter { file -> current.none { it.uri == file.uri } }
        }
    }

    fun removeOutgoing(id: String) = _outgoing.update { list -> list.filterNot { it.id == id } }

    fun clearOutgoing() = _outgoing.update { emptyList() }

    fun findOutgoing(id: String): OutgoingFile? = _outgoing.value.firstOrNull { it.id == id }

    private fun describe(uri: Uri, folderPath: String = ""): OutgoingFile? = runCatching {
        var size = -1L
        var queriedName: String? = null
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0 && !c.isNull(ni)) queriedName = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
        } catch (_: Exception) {
        }
        val mimeType: String? = resolver.getType(uri)
        val displayName: String? = queriedName
        val usedFallbackName = displayName.isNullOrBlank()
        var finalName: String = if (!usedFallbackName) displayName!! else (uri.lastPathSegment ?: "file")
        val isMedia = mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))
        // Photo picker can return a bare numeric ID with no extension; derive one from the MIME type.
        // Only for fallback names or photos/videos, so real extensionless files (Makefile, LICENSE) keep their name.
        if ((usedFallbackName || isMedia) && !finalName.contains('.')) {
            val ext: String? = mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            if (ext != null) finalName = "$finalName.$ext"
        }
        OutgoingFile(
            id = ids.getAndIncrement().toString(),
            uri = uri,
            name = finalName,
            size = size,
            mime = mimeType ?: guessMime(finalName),
            folderPath = folderPath,
        )
    }.getOrNull()

    private fun queryDocumentName(treeUri: Uri, documentId: String): String? {
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return resolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { TransferStore.sanitizeName(it) } else null
        }
    }

    // ---------- incoming (iPhone -> Android) ----------

    /**
     * Streams exactly [length] bytes from [source] into MediaStore.
     * Photos -> Pictures/LocalShare, videos -> Movies/LocalShare, everything else -> Download/LocalShare.
     * Blocking: call from a background thread.
     */
    fun saveIncoming(
        rawName: String,
        rawMime: String?,
        length: Long,
        source: InputStream,
        folderPath: String = "",
    ): IncomingFile {
        require(length >= -1L) { "Invalid incoming file size" }
        if (length > 0 && length > availableSpace()) {
            throw StorageFullException("Not enough free space on this phone for $rawName.")
        }
        val name = sanitizeName(rawName)
        val safeFolderPath = sanitizeRelativePath(folderPath)
        val mime = rawMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: guessMime(name)
        val id = ids.getAndIncrement()
        _incoming.update { it + IncomingFile(id, name, mime, length, safeFolderPath) }

        val uri = insertPending(name, mime, safeFolderPath) ?: run {
            markFailed(id)
            throw IllegalStateException("Could not create file in storage")
        }

        try {
            var written = 0L
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Cannot open output")
            out.use { os ->
                val buf = ByteArray(64 * 1024)
                var remaining = length
                var lastReport = 0L
                while (remaining != 0L) {
                    val requested = if (remaining > 0) minOf(buf.size.toLong(), remaining).toInt() else buf.size
                    val n = source.read(buf, 0, requested)
                    if (n < 0 && remaining > 0) throw EOFException("Connection closed after $written of $length bytes")
                    if (n < 0) break
                    os.write(buf, 0, n)
                    if (remaining > 0) remaining -= n
                    written += n
                    if (remaining < 0 && written % SPACE_CHECK_BYTES < n && freeSpace() < STORAGE_RESERVE_BYTES) {
                        // Unknown-length transfers: stop before the phone's storage fills up.
                        throw StorageFullException("Not enough free space on this phone for $rawName.")
                    }
                    if (written - lastReport >= 512 * 1024) {
                        lastReport = written
                        val progress = written
                        updateIncoming(id) { it.copy(received = progress) }
                    }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val finalSize = written
            val saved = IncomingFile(id, name, mime, finalSize, safeFolderPath, finalSize, done = true, uri = uri)
            updateIncoming(id) { saved }
            return saved
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            markFailed(id)
            throw e
        }
    }

    fun clearFinishedIncoming() = _incoming.update { list -> list.filterNot { it.done || it.failed } }

    /** Bytes that can still be received while keeping the safety reserve free. */
    fun availableSpace(): Long = maxOf(0L, freeSpace() - STORAGE_RESERVE_BYTES)

    private fun freeSpace(): Long =
        runCatching { (appContext.getExternalFilesDir(null) ?: appContext.filesDir).usableSpace }.getOrDefault(Long.MAX_VALUE)

    private fun insertPending(name: String, mime: String, folderPath: String): Uri? {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val (collection, folder) = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(volume) to "Pictures/LocalShare"
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume) to "Movies/LocalShare"
            else -> MediaStore.Downloads.getContentUri(volume) to "Download/LocalShare"
        }
        val destination = listOf(folder, folderPath).filter { it.isNotBlank() }.joinToString("/")
        fun values(path: String) = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return runCatching { resolver.insert(collection, values(destination)) }.getOrNull()
            // Fallback: some devices reject unusual image/video types in the media collections.
            ?: runCatching {
                resolver.insert(MediaStore.Downloads.getContentUri(volume), values("Download/LocalShare"))
            }.getOrNull()
    }

    private fun updateIncoming(id: Long, change: (IncomingFile) -> IncomingFile) =
        _incoming.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun markFailed(id: Long) = updateIncoming(id) { it.copy(failed = true) }

    companion object {
        /** Keep this much space free so a transfer can never fill the phone completely. */
        private const val STORAGE_RESERVE_BYTES = 200L * 1024 * 1024
        private const val SPACE_CHECK_BYTES = 32L * 1024 * 1024
        private const val MAX_NAME_LENGTH = 120
        private const val MAX_EXTENSION_LENGTH = 17

        fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }

        fun sanitizeName(name: String): String {
            val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""[\u0000-\u001f\u007f:*?"<>|]"""), "_")
                // Drop invisible/bidi characters (e.g. U+202E) that can disguise "evil.apk" as an image name.
                .filterNot {
                    val type = Character.getType(it)
                    type == Character.FORMAT.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
                        type == Character.PARAGRAPH_SEPARATOR.toInt()
                }
                .trim().trimStart('.')
            return shorten(cleaned).ifBlank { "file" }
        }

        /** Cuts long names in the middle so the extension, which decides how the file opens, is kept. */
        private fun shorten(name: String): String {
            if (name.length <= MAX_NAME_LENGTH) return name
            val dot = name.lastIndexOf('.')
            val extension = if (dot > 0 && name.length - dot <= MAX_EXTENSION_LENGTH) name.substring(dot) else ""
            return name.take(MAX_NAME_LENGTH - extension.length).trimEnd { it.isHighSurrogate() } + extension
        }

        fun sanitizeRelativePath(path: String): String =
            path.split('/', '\\')
                .filter { it.isNotBlank() && it != "." && it != ".." }
                .map(::sanitizeName)
                .joinToString("/")
    }
}
