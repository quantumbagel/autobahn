// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.transport

import kotlinx.coroutines.channels.Channel

/**
 * An in-memory duplex link for deterministic tests: [phone] and [headUnit] are the two ends. Each direction is a
 * [Pipe] the test can pause, and the cable can be cut. Nothing here uses threads or wall-clock time.
 */
class MemoryLink private constructor() {
    /** Bytes the phone writes, read by the head unit. */
    val toHeadUnit: Pipe = Pipe()

    /** Bytes the head unit writes, read by the phone. */
    val toPhone: Pipe = Pipe()

    val phone: LinkTransport = Endpoint(incoming = toPhone, outgoing = toHeadUnit)
    val headUnit: LinkTransport = Endpoint(incoming = toHeadUnit, outgoing = toPhone)

    /**
     * Unplug: both directions end. Bytes already queued still arrive (they were on the wire), then end of stream.
     */
    fun cutCable() {
        toHeadUnit.endFromWriter()
        toPhone.endFromWriter()
    }

    class Pipe internal constructor() {
        private val lock = Any()
        private val queue = ArrayDeque<ByteArray>()
        private val doorbell = Channel<Unit>(Channel.CONFLATED)
        private var paused = false
        private var writerEnded = false
        private var readerClosed = false

        var framesWritten: Int = 0
            private set

        /** Stop delivering (writes still queue) until [resume]. */
        fun pause() = change { paused = true }

        fun resume() = change { paused = false }

        internal fun write(frame: ByteArray) {
            synchronized(lock) {
                if (readerClosed || writerEnded) throw LinkTransportException(
                    LinkTransportException.Kind.PEER_CLOSED,
                    "the other end is gone"
                )
                framesWritten++
                queue.addLast(frame.copyOf())
            }
            doorbell.trySend(Unit)
        }

        internal suspend fun read(): ByteArray {
            while (true) {
                synchronized(lock) {
                    if (readerClosed) throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed")
                    if (!paused && queue.isNotEmpty()) {
                        return queue.removeFirst()
                    }
                    if (writerEnded && queue.isEmpty()) {
                        throw LinkTransportException(LinkTransportException.Kind.PEER_CLOSED, "end of stream")
                    }
                }
                doorbell.receive()
            }
        }

        /** The writer is gone: the reader gets what is queued, then end of stream. */
        internal fun endFromWriter() = change { writerEnded = true }

        internal fun closeReader() = change { readerClosed = true }

        private fun change(block: () -> Unit) {
            synchronized(lock) { block() }
            doorbell.trySend(Unit)
        }
    }

    private class Endpoint(private val incoming: Pipe, private val outgoing: Pipe) : LinkTransport {
        @Volatile
        private var closed = false

        override suspend fun read(): ByteArray = incoming.read()

        override suspend fun writeFrame(frame: ByteArray) {
            if (closed) throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed")
            outgoing.write(frame)
        }

        override fun close() {
            if (closed) return
            closed = true
            incoming.closeReader()
            outgoing.endFromWriter()
        }

        override val isClosed: Boolean get() = closed
    }

    companion object {
        fun pair(): MemoryLink = MemoryLink()
    }
}
