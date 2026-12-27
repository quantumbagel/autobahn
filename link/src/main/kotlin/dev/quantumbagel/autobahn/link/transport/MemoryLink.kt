// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.transport

import kotlinx.coroutines.channels.Channel

/**
 * An in-memory duplex link for deterministic tests: [phone] and [headUnit] are the two ends. Each direction is a
 * [Pipe] whose delivery the test controls: pause, drop, hold for late delivery, or cut the cable in the middle of a
 * frame. Nothing here uses threads or wall-clock time.
 */
class MemoryLink private constructor() {
    /** Bytes the phone writes, read by the head unit. */
    val toHeadUnit: Pipe = Pipe(::cutCable)

    /** Bytes the head unit writes, read by the phone. */
    val toPhone: Pipe = Pipe(::cutCable)

    val phone: LinkTransport = Endpoint(incoming = toPhone, outgoing = toHeadUnit)
    val headUnit: LinkTransport = Endpoint(incoming = toHeadUnit, outgoing = toPhone)

    /**
     * Unplug: both directions end. Bytes already queued still arrive (they were on the wire), then end of stream; held
     * frames are lost.
     */
    fun cutCable() {
        toHeadUnit.endFromWriter()
        toPhone.endFromWriter()
    }

    class Pipe internal constructor(private val onCut: () -> Unit) {
        private val lock = Any()
        private val queue = ArrayDeque<ByteArray>()
        private val held = ArrayList<ByteArray>()
        private val doorbell = Channel<Unit>(Channel.CONFLATED)
        private var paused = false
        private var dropCount = 0
        private var holdCount = 0
        private var cutNext = false
        private var writerEnded = false
        private var readerClosed = false

        /** Frames handed to [write], whatever happened to them. */
        var framesWritten: Int = 0
            private set
        var framesDropped: Int = 0
            private set
        var bytesDelivered: Long = 0
            private set

        /** Stop delivering (writes still queue) until [resume]. */
        fun pause() = change { paused = true }

        fun resume() = change { paused = false }

        /** Silently lose the next [n] frames. */
        fun dropNext(n: Int) = change { dropCount += n }

        /**
         * Keep the next [n] frames back until [releaseHeld]: late delivery, after whatever was written meanwhile. This
         * reorders frames, so once TLS is up the receiver rejects the late record (as it should); to delay encrypted
         * traffic without reordering it, use [pause].
         */
        fun holdNext(n: Int) = change { holdCount += n }

        fun releaseHeld() = change {
            queue.addAll(held)
            held.clear()
        }

        /** The next frame delivers only its first half; then the cable is cut (both directions end). */
        fun cutNextMidFrame() = change { cutNext = true }

        val heldFrames: Int get() = synchronized(lock) { held.size }

        internal fun write(frame: ByteArray) {
            var cut = false
            synchronized(lock) {
                if (readerClosed || writerEnded) throw LinkTransportException(
                    LinkTransportException.Kind.PEER_CLOSED,
                    "the other end is gone"
                )
                framesWritten++
                when {
                    cutNext -> {
                        cutNext = false
                        queue.addLast(frame.copyOfRange(0, maxOf(1, frame.size / 2)))
                        cut = true
                    }

                    dropCount > 0 -> {
                        dropCount--
                        framesDropped++
                    }

                    holdCount > 0 -> {
                        holdCount--
                        held += frame.copyOf()
                    }

                    else -> queue.addLast(frame.copyOf())
                }
            }
            doorbell.trySend(Unit)
            if (cut) onCut()
        }

        internal suspend fun read(): ByteArray {
            while (true) {
                synchronized(lock) {
                    if (readerClosed) throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed")
                    if (!paused && queue.isNotEmpty()) {
                        val b = queue.removeFirst()
                        bytesDelivered += b.size
                        return b
                    }
                    if (writerEnded && queue.isEmpty()) {
                        throw LinkTransportException(LinkTransportException.Kind.PEER_CLOSED, "end of stream")
                    }
                }
                doorbell.receive()
            }
        }

        /** The writer is gone: the reader gets what is queued, then end of stream. */
        internal fun endFromWriter() = change {
            writerEnded = true
            held.clear()
        }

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
