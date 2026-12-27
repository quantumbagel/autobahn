// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.transport

/**
 * The byte path to the head unit: USB accessory, TCP, or in memory.
 *
 * - [read] suspends until bytes arrive; any split is allowed (the frame decoder reassembles).
 * - [writeFrame] takes exactly one whole protocol frame and writes it in one go. Implementations never interleave
 *   two frames' bytes, even with concurrent callers; on USB one call is one bulk transfer.
 * - [close] is idempotent and unblocks a pending [read] or [writeFrame].
 *
 * Every failure is a [LinkTransportException] with a [LinkTransportException.Kind].
 */
interface LinkTransport {
    suspend fun read(): ByteArray

    suspend fun writeFrame(frame: ByteArray)

    fun close()

    val isClosed: Boolean
}

class LinkTransportException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** The other side ended the stream cleanly (EOF, or USB EIO/ENODEV: the car went away). */
        PEER_CLOSED,

        /** This side closed the transport. */
        CLOSED_LOCALLY,

        /** An I/O error that is not a clean end. */
        IO_ERROR,

        /** A write did not complete in time. */
        WRITE_STALLED,

        /** The stream ended in the middle of a frame (detected by the frame reader, not the transport). */
        TRUNCATED,
    }
}
