package com.localshare.app.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

class HttpStreamsTest {

    @Test
    fun satisfiableRangesAreClampedToTheFile() {
        assertEquals(ByteRange.Partial(0, 1), parseByteRange("bytes=0-1", 100))
        assertEquals(ByteRange.Partial(40, 99), parseByteRange("bytes=40-", 100))
        assertEquals(ByteRange.Partial(90, 99), parseByteRange("bytes=90-500", 100))
        assertEquals(ByteRange.Partial(95, 99), parseByteRange("bytes=-5", 100))
        assertEquals(ByteRange.Partial(0, 99), parseByteRange("bytes=-500", 100))
    }

    @Test
    fun rangesOutsideTheFileAreUnsatisfiable() {
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=100-", 100))
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=-0", 100))
        assertEquals(ByteRange.Unsatisfiable, parseByteRange("bytes=0-0", 0))
    }

    @Test
    fun missingMalformedAndMultipartRangesFallBackToTheWholeFile() {
        listOf(null, "", "bytes=-", "bytes=9-2", "bytes=0-1,5-6", "items=0-1", "bytes=99999999999999999999-").forEach {
            assertEquals("$it", ByteRange.Full, parseByteRange(it, 100))
        }
    }

    @Test
    fun copyExactlyRejectsAFileThatGotShorter() {
        assertThrows(EOFException::class.java) {
            ByteArrayInputStream(ByteArray(5)).copyExactly(ByteArrayOutputStream(), 6)
        }
    }

    @Test
    fun filesWithTheSameNameGetDifferentPathsInAZip() {
        val used = HashSet<String>()
        val paths = listOf("a.jpg", "A.JPG", "a.jpg", "a (2).jpg", "my.dir/file", "my.dir/file", ".env", ".env")
        assertEquals(
            listOf("a.jpg", "A (2).JPG", "a (3).jpg", "a (2) (2).jpg", "my.dir/file", "my.dir/file (2)", ".env", ".env (2)"),
            paths.map { uniquePath(it, used) },
        )
    }

    @Test
    fun chunkedCopyIsOnlyTerminatedAfterACompleteRead() {
        val complete = ByteArrayOutputStream()
        ByteArrayInputStream("hello".toByteArray()).copyChunked(complete)
        assertArrayEquals("5\r\nhello\r\n0\r\n\r\n".toByteArray(), complete.toByteArray())

        val broken = ByteArrayOutputStream()
        val failing = object : InputStream() {
            private var sent = false
            override fun read(): Int = throw IOException("lost")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent) throw IOException("lost")
                sent = true
                b[off] = 'x'.code.toByte()
                return 1
            }
        }
        assertThrows(IOException::class.java) { failing.copyChunked(broken) }
        assertArrayEquals("1\r\nx\r\n".toByteArray(), broken.toByteArray())
    }
}
