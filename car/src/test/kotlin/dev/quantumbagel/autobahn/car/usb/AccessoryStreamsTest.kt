// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.wire.FrameDecoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Collections

/**
 * The accessory descriptor's byte paths (F14 and the I/O review items): a zero-length read is a zero-length USB packet,
 * not the car going away; the read buffer is at least 16 KiB; each protocol frame is one write call; an errno from the
 * descriptor reaches `StreamTransport` as the IOException it classifies. Fake descriptor calls.
 */
class AccessoryStreamsTest {
    @Test
    fun aZeroLengthReadIsNotEndOfStream() {
        val script = ArrayDeque(listOf(0, 0, 0, 5))
        var pauses = 0
        val input = AccessoryInput(read = { b, off, _ ->
            val n = script.removeFirst()
            for (i in 0 until n) b[off + i] = (i + 1).toByte()
            n
        }, pause = { pauses++ })
        val buf = ByteArray(16)
        assertEquals("the three zero-length packets are skipped", 5, input.read(buf, 0, buf.size))
        assertEquals(3, input.zeroLengthReads)
        assertEquals("the first few retry at once", 0, pauses)
    }

    @Test
    fun manyZeroLengthReadsInARowPauseBetweenTriesInsteadOfSpinning() {
        var calls = 0
        var pauses = 0
        val input = AccessoryInput(read = { _, _, _ -> if (++calls <= 100) 0 else 1 }, pause = { pauses++ })
        assertEquals(1, input.read(ByteArray(4), 0, 4))
        assertTrue("paused $pauses times", pauses in 1..100)
    }

    @Test
    fun theDescriptorsErrorsPassAsIoExceptions() {
        val input = AccessoryInput(read = { _, _, _ -> throw IOException("read failed: EIO (I/O error)") })
        try {
            input.read(ByteArray(4), 0, 4)
            fail("no exception")
        } catch (e: IOException) {
            assertTrue(e.message!!, "EIO" in e.message!!)
        }
        assertEquals(-1, AccessoryInput(read = { _, _, _ -> -1 }).read(ByteArray(4), 0, 4))
    }

    @Test
    fun throughTheTransportAZeroLengthPacketDoesNotEndTheLinkAndAnErrnoDetaches() = runBlocking {
        val script = ArrayDeque(listOf(0, 3))
        val ok = AccessoryStreams.transport(
            read = { b, off, _ -> script.removeFirst().also { n -> for (i in 0 until n) b[off + i] = 7 } },
            write = { _, _, len -> len },
            onClose = {},
        )
        assertArrayEquals(byteArrayOf(7, 7, 7), withTimeout(5_000) { ok.read() })
        val gone = AccessoryStreams.transport(
            read = { _, _, _ -> throw IOException("read failed: ENODEV (No such device)") },
            write = { _, _, len -> len },
            onClose = {},
        )
        try {
            withTimeout(5_000) { gone.read() }
            fail("no exception")
        } catch (e: LinkTransportException) {
            assertEquals(LinkTransportException.Kind.PEER_CLOSED, e.kind)
        }
    }

    @Test
    fun readsAskForAtLeastSixteenKibibytes() = runBlocking {
        var asked = 0
        val t = AccessoryStreams.transport(
            read = { _, _, len -> asked = len; 1 },
            write = { _, _, len -> len },
            onClose = {})
        withTimeout(5_000) { t.read() }
        assertTrue("asked $asked", asked >= 16 * 1024)
    }

    @Test
    fun eachProtocolFrameIsOneWriteCallEvenWithConcurrentWriters() = runBlocking {
        val calls = Collections.synchronizedList(ArrayList<ByteArray>())
        val t = AccessoryStreams.transport(
            read = { _, _, _ -> 0 },
            write = { b, off, len -> calls += b.copyOfRange(off, off + len); Thread.sleep(0, 50_000); len },
            onClose = {},
        )
        val frames = (1..40).map { i -> frame(channel = i % 4, size = 100 + i * 300) }
        withTimeout(10_000) {
            frames.map { f -> async(kotlinx.coroutines.Dispatchers.IO) { t.writeFrame(f) } }.awaitAll()
        }
        assertEquals("one write call per frame", frames.size, calls.size)
        val d = FrameDecoder()
        for (c in calls) {
            d.push(c)
            assertTrue("a write held a whole frame", d.next() != null)
            assertEquals("and nothing more", 0, d.pendingBytes)
        }
    }

    @Test
    fun aShortWriteFromTheDescriptorIsFinishedNotDropped() {
        val written = ArrayList<Int>()
        val out = AccessoryOutput(write = { _, _, len -> minOf(len, 1000).also { written += it } })
        out.write(ByteArray(2500), 0, 2500)
        assertEquals(listOf(1000, 1000, 500), written)
        assertEquals(1, out.shortWrites)
    }

    /** A complete protocol frame: channel, flags FIRST|LAST, 16-bit length, payload. */
    private fun frame(channel: Int, size: Int): ByteArray =
        byteArrayOf(
            channel.toByte(),
            0x03,
            (size shr 8).toByte(),
            size.toByte()
        ) + ByteArray(size) { (it % 251).toByte() }
}
