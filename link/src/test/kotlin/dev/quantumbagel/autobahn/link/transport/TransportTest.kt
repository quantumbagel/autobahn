// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.transport

import dev.quantumbagel.autobahn.link.session.MessageIo
import dev.quantumbagel.autobahn.link.wire.FrameDecoder
import dev.quantumbagel.autobahn.link.wire.RawMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class TransportTest {
    private suspend fun expectFailure(kind: LinkTransportException.Kind, block: suspend () -> Unit) {
        try {
            block()
            fail("expected $kind")
        } catch (e: LinkTransportException) {
            assertEquals(e.message, kind, e.kind)
        }
    }

    @Test
    fun memoryLinkDeliversInOrderAndEndsCleanly() = runTest {
        val link = MemoryLink.pair()
        link.phone.writeFrame(byteArrayOf(1))
        link.phone.writeFrame(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(1), link.headUnit.read())
        assertArrayEquals(byteArrayOf(2), link.headUnit.read())
        link.phone.close()
        expectFailure(LinkTransportException.Kind.PEER_CLOSED) { link.headUnit.read() }
        expectFailure(LinkTransportException.Kind.CLOSED_LOCALLY) { link.phone.read() }
        expectFailure(LinkTransportException.Kind.CLOSED_LOCALLY) { link.phone.writeFrame(byteArrayOf(3)) }
        assertTrue(link.phone.isClosed)
    }

    @Test
    fun pauseDropAndLateDelivery() = runTest {
        val link = MemoryLink.pair()
        val pipe = link.toHeadUnit
        pipe.pause()
        link.phone.writeFrame(byteArrayOf(1))
        val reader = async { link.headUnit.read() }
        delay(1_000)
        assertFalse(reader.isCompleted)
        pipe.resume()
        assertArrayEquals(byteArrayOf(1), reader.await())

        pipe.dropNext(1)
        link.phone.writeFrame(byteArrayOf(2))
        pipe.holdNext(1)
        link.phone.writeFrame(byteArrayOf(3))
        link.phone.writeFrame(byteArrayOf(4))
        assertArrayEquals(byteArrayOf(4), link.headUnit.read())
        assertEquals(1, pipe.heldFrames)
        pipe.releaseHeld()
        assertArrayEquals("held frame arrives late, after newer ones", byteArrayOf(3), link.headUnit.read())
        assertEquals(1, pipe.framesDropped)
        assertEquals(4, pipe.framesWritten)
    }

    @Test
    fun cutMidFrameEndsBothDirectionsAndTheReaderSeesATruncatedFrame() = runTest {
        val link = MemoryLink.pair()
        val phone = MessageIo(link.phone)
        val hu = MessageIo(link.headUnit)
        phone.send(RawMessage(0, 1, ByteArray(10)), encrypt = false)
        link.toHeadUnit.cutNextMidFrame()
        phone.send(RawMessage(0, 2, ByteArray(100)), encrypt = false)
        assertEquals(1, hu.receive().id)
        expectFailure(LinkTransportException.Kind.TRUNCATED) { hu.receive() }
        // The other direction ended too, cleanly at a frame boundary.
        expectFailure(LinkTransportException.Kind.PEER_CLOSED) { phone.receive() }
    }

    @Test
    fun unplugBetweenFramesIsACleanEnd() = runTest {
        val link = MemoryLink.pair()
        val hu = MessageIo(link.headUnit)
        MessageIo(link.phone).send(RawMessage(0, 1, ByteArray(3)), encrypt = false)
        link.cutCable()
        assertEquals(1, hu.receive().id)
        expectFailure(LinkTransportException.Kind.PEER_CLOSED) { hu.receive() }
    }

    /** Records each write call separately, to prove one call per frame. */
    private class CallRecorder : OutputStream() {
        val calls = ArrayList<ByteArray>()
        override fun write(b: Int) = throw AssertionError("single-byte write")

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            calls += b.copyOfRange(off, off + len)
            Thread.sleep(0, 50_000) // widen any race between writers
        }
    }

    @Test
    fun streamWritesAreWholeFramesEvenWithConcurrentWriters() = runBlocking {
        val sink = CallRecorder()
        val t = StreamTransport(InputStream.nullInputStream(), sink)
        val io = MessageIo(t)
        withTimeout(20_000) {
            (0 until 8).map { w ->
                async(Dispatchers.Default) {
                    repeat(20) { i ->
                        io.send(
                            RawMessage(w + 1, i, ByteArray(20_000 + i) { w.toByte() }),
                            encrypt = false
                        )
                    }
                }
            }.awaitAll()
        }
        // Every write call is exactly one frame, and each message's frames are contiguous.
        val d = FrameDecoder()
        var lastChannel = -1
        var open = false
        for (call in sink.calls) {
            d.push(call)
            val f = d.next() ?: throw AssertionError("a write held a partial frame")
            assertEquals("a write held more than one frame", 0, d.pendingBytes)
            if (open) assertEquals("frames of two messages interleaved", lastChannel, f.channel)
            open = !f.isLast
            lastChannel = f.channel
        }
        assertEquals(8 * 20 * 2, sink.calls.size)
    }

    /** Blocks in read like an accessory descriptor until data arrives or it is closed. */
    private class GateInput : InputStream() {
        private val queue = LinkedBlockingQueue<ByteArray>()

        @Volatile
        private var closed = false

        fun feed(b: ByteArray) = queue.put(b)
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (true) {
                if (closed) throw IOException("closed")
                val chunk = queue.poll(10, TimeUnit.MILLISECONDS) ?: continue
                if (chunk.isEmpty()) return -1
                chunk.copyInto(b, off)
                return chunk.size
            }
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun streamReadEndOfStreamAndCloseUnblocksAPendingRead() = runBlocking {
        val input = GateInput()
        var closed = false
        val t = StreamTransport(input, ByteArrayOutputStream(), onClose = { closed = true })
        input.feed(byteArrayOf(5, 6))
        withTimeout(5_000) { assertArrayEquals(byteArrayOf(5, 6), t.read()) }
        val pending = async(Dispatchers.Default) { runCatching { t.read() } }
        delay(100)
        t.close()
        val r = withTimeout(5_000) { pending.await() }
        assertTrue(closed)
        assertEquals(LinkTransportException.Kind.CLOSED_LOCALLY, (r.exceptionOrNull() as LinkTransportException).kind)

        val ended = StreamTransport(InputStream.nullInputStream(), ByteArrayOutputStream())
        withTimeout(5_000) { expectFailure(LinkTransportException.Kind.PEER_CLOSED) { ended.read() } }
    }

    @Test
    fun usbGoneErrnoIsAPeerCloseAndOtherErrorsAreIoErrors() = runBlocking {
        val eio = StreamTransport(object : InputStream() {
            override fun read(): Int = throw IOException("read failed: EIO (I/O error)")
            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
        }, ByteArrayOutputStream())
        withTimeout(5_000) { expectFailure(LinkTransportException.Kind.PEER_CLOSED) { eio.read() } }
        val other = StreamTransport(InputStream.nullInputStream(), object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk on fire")
            override fun write(b: ByteArray, off: Int, len: Int) = write(0)
        })
        withTimeout(5_000) { expectFailure(LinkTransportException.Kind.IO_ERROR) { other.writeFrame(byteArrayOf(1)) } }
    }

    @Test
    fun aStalledWriteTimesOutAndClosesTheTransport() = runBlocking {
        val release = CountDownLatch(1)
        val blocking = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) {
                // Blocks like a USB write nobody reads, until close() releases it.
                release.await()
                throw IOException("closed")
            }

            override fun close() = release.countDown()
        }
        val t = StreamTransport(InputStream.nullInputStream(), blocking, writeTimeoutMillis = 200)
        withTimeout(5_000) { expectFailure(LinkTransportException.Kind.WRITE_STALLED) { t.writeFrame(byteArrayOf(1)) } }
        assertTrue(t.isClosed)
        launch { }.join()
    }
}
