// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.message.LinkMessage
import dev.quantumbagel.autobahn.link.secure.SecureChannel
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.wire.FrameDecoder
import dev.quantumbagel.autobahn.link.wire.FrameLimits
import dev.quantumbagel.autobahn.link.wire.Fragmenter
import dev.quantumbagel.autobahn.link.wire.RawMessage
import dev.quantumbagel.autobahn.link.wire.Reassembler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Messages over a [LinkTransport]: fragmentation, per-frame encryption, reassembly. Used by both the phone session
 * and the simulated head unit.
 *
 * Sending holds one mutex across sealing and writing a whole message, so (a) a message's frames go out contiguously,
 * never interleaved with another message's, and (b) TLS records are written in the order they were sealed, which the
 * record sequence numbers require. (c) A caller that is cancelled while its message waits for the lock sends nothing; once
 * the message is sealed all of it is written, because a record or fragment left out makes everything after it unreadable.
 * Closing the transport ends such a write, as does the transport's own limit. Receiving is single-consumer.
 */
class MessageIo(private val transport: LinkTransport, limits: FrameLimits = FrameLimits.DEFAULT) {
    private val sendLock = Mutex()
    private val decoder = FrameDecoder()
    private val reassembler = Reassembler(limits)
    private val ready = ArrayDeque<RawMessage>()

    /** Set once the handshake is done; from then on [send] encrypts unless told otherwise. */
    @Volatile
    var secure: SecureChannel? = null

    /** Told of each whole message written: its channel, id and the length of its body. Must not block. */
    @Volatile
    var onSent: ((channel: Int, id: Int, bytes: Int) -> Unit)? = null

    suspend fun send(message: RawMessage, encrypt: Boolean = secure?.isEstablished == true) {
        sendLock.withLock {
            withContext(NonCancellable) {
                val channel = if (encrypt) secure ?: error("no secure channel") else null
                val frames = Fragmenter.frames(message, channel?.let { c -> { plain: ByteArray -> c.encrypt(plain) } })
                for (f in frames) {
                    val bytes = f.encode()
                    check(bytes.size <= FrameLimits.MAX_SENT_FRAME_LEN) { "frame of ${bytes.size} bytes exceeds one transfer" }
                    transport.writeFrame(bytes)
                }
                onSent?.invoke(message.channel, message.id, message.body.size)
            }
        }
    }

    suspend fun send(
        message: LinkMessage,
        channel: Int,
        control: Boolean = false,
        encrypt: Boolean = secure?.isEstablished == true
    ) =
        send(message.on(channel, control), encrypt)

    /**
     * The next whole message. Throws [LinkTransportException] when the stream ends ([LinkTransportException.Kind.TRUNCATED]
     * if it ended inside a frame or a fragmented message), [dev.quantumbagel.autobahn.link.wire.WireError] for bad data,
     * and [dev.quantumbagel.autobahn.link.secure.SecureChannelException] when a record does not decrypt.
     */
    suspend fun receive(): RawMessage {
        while (true) {
            ready.removeFirstOrNull()?.let { return it }
            val frame = decoder.next()
            if (frame != null) {
                val plain = if (frame.isEncrypted) {
                    (secure ?: throw LinkTransportException(
                        LinkTransportException.Kind.IO_ERROR,
                        "encrypted frame before the handshake"
                    )).decrypt(frame.payload)
                } else {
                    frame.payload
                }
                reassembler.push(frame, plain)?.let { ready.addLast(it) }
                continue
            }
            val bytes = try {
                transport.read()
            } catch (e: LinkTransportException) {
                if (e.kind == LinkTransportException.Kind.PEER_CLOSED && (decoder.pendingBytes > 0 || reassembler.openChannels.isNotEmpty())) {
                    throw LinkTransportException(
                        LinkTransportException.Kind.TRUNCATED,
                        "the stream ended inside a frame",
                        e
                    )
                }
                throw e
            }
            decoder.push(bytes)
        }
    }

    fun close() {
        secure?.close()
        transport.close()
    }
}
