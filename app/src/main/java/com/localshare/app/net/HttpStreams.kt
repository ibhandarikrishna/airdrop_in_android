package com.localshare.app.net

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

internal sealed interface ByteRange {
    /** No usable range: send the whole file. */
    data object Full : ByteRange
    data object Unsatisfiable : ByteRange
    data class Partial(val start: Long, val endInclusive: Long) : ByteRange {
        val length: Long get() = endInclusive - start + 1
    }
}

/** Parses a single `bytes=` range. Malformed or multi-part ranges are ignored, as HTTP allows. */
internal fun parseByteRange(header: String?, size: Long): ByteRange {
    val match = header?.let { RANGE_PATTERN.matchEntire(it.trim()) } ?: return ByteRange.Full
    val (first, last) = match.destructured
    if (first.isEmpty()) {
        if (last.isEmpty()) return ByteRange.Full
        val suffix = last.toLongOrNull() ?: return ByteRange.Full
        if (suffix == 0L || size == 0L) return ByteRange.Unsatisfiable
        return ByteRange.Partial(maxOf(0L, size - suffix), size - 1)
    }
    val start = first.toLongOrNull() ?: return ByteRange.Full
    val end = if (last.isEmpty()) Long.MAX_VALUE else last.toLongOrNull() ?: return ByteRange.Full
    if (end < start) return ByteRange.Full
    if (start >= size) return ByteRange.Unsatisfiable
    return ByteRange.Partial(start, minOf(end, size - 1))
}

private val RANGE_PATTERN = Regex("""bytes=(\d*)-(\d*)""", RegexOption.IGNORE_CASE)

internal fun InputStream.skipFully(count: Long) {
    var remaining = count
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
        } else {
            if (read() < 0) throw EOFException("File is shorter than expected")
            remaining--
        }
    }
}

internal fun InputStream.copyExactly(out: OutputStream, count: Long) {
    val buffer = ByteArray(64 * 1024)
    var remaining = count
    while (remaining > 0) {
        val read = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read < 0) throw EOFException("File is shorter than expected")
        out.write(buffer, 0, read)
        remaining -= read
    }
}

/**
 * Copies a stream of unknown length as HTTP chunks. The final empty chunk is only written after a
 * complete read, so the receiver can tell a finished file from a broken connection.
 */
internal fun InputStream.copyChunked(out: OutputStream) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        if (read == 0) continue
        out.write("${read.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
        out.write(buffer, 0, read)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
    }
    out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
}
