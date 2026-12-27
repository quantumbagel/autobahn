// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.importer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** `readAtMost` stands in for `InputStream.readNBytes`, which Android has only from API 33. */
class BoundedReadTest {
    /** A stream that returns one byte per read, as a pipe or a slow file system may. */
    private class Trickle(private val data: ByteArray) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at < data.size) data[at++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at >= data.size) return -1
            b[off] = data[at++]
            return 1
        }
    }

    private fun bytes(n: Int) = ByteArray(n) { (it % 251).toByte() }

    @Test
    fun aShortStreamIsReadToItsEnd() {
        assertArrayEquals(bytes(10), ByteArrayInputStream(bytes(10)).readAtMost(100))
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readAtMost(100).size)
    }

    @Test
    fun aLongStreamIsCutAtTheLimit() {
        assertArrayEquals(bytes(100), ByteArrayInputStream(bytes(1000)).readAtMost(100))
        assertEquals(0, ByteArrayInputStream(bytes(5)).readAtMost(0).size)
    }

    @Test
    fun theLimitSpansSeveralInternalChunks() {
        val n = 3 * 8192 + 17
        assertArrayEquals(bytes(n), ByteArrayInputStream(bytes(n + 1000)).readAtMost(n))
    }

    @Test
    fun shortReadsDoNotEndTheReadEarly() {
        assertArrayEquals(bytes(300), Trickle(bytes(1000)).readAtMost(300))
        assertArrayEquals(bytes(40), Trickle(bytes(40)).readAtMost(300))
    }

    @Test
    fun oneByteOverALimitIsVisibleToTheCaller() {
        // A caller that caps a file at `limit` asks for one byte more and refuses when it gets that many.
        val limit = 256 * 1024
        assertEquals(limit + 1, ByteArrayInputStream(bytes(limit + 50)).readAtMost(limit + 1).size)
        assertEquals(limit, ByteArrayInputStream(bytes(limit)).readAtMost(limit + 1).size)
    }
}
