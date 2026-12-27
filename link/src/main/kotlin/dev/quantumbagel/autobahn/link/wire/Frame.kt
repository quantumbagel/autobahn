// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

/**
 * Frame flag bits. FIRST|LAST is a whole message in one frame; FIRST alone starts a fragmented message (and the header
 * then carries the total plaintext length); neither is a middle fragment; LAST alone ends one. CONTROL marks a
 * control message (channel open and the like) on a service channel; ENCRYPTED says the payload is one TLS record.
 */
object FrameFlags {
    const val FIRST: Int = 0x01
    const val LAST: Int = 0x02
    const val CONTROL: Int = 0x04
    const val ENCRYPTED: Int = 0x08
    const val SINGLE: Int = FIRST or LAST
}

/** Sizes and caps. Receive caps bound memory from an untrusted peer; send sizes keep one frame per USB transfer. */
data class FrameLimits(
    /** Largest whole message accepted (plaintext, id included). */
    val maxMessageBytes: Int = 1 shl 20,
    /** Largest sum of all unfinished fragmented messages across channels. */
    val maxUnfinishedBytes: Int = 2 shl 20,
    /**
     * Most fragments held for unfinished messages across channels. Fragments are never empty, so this and
     * [maxUnfinishedBytes] together bound what a peer can make this side keep. A 1 MiB message in 16 KiB fragments (the
     * size this side sends; no real head unit's inbound fragmenting is known, and the inbound messages in the earlier
     * project's evidence were small) is 65 of them; 2048 leaves room for peers that cut 1 KiB fragments.
     */
    val maxUnfinishedFragments: Int = 2048,
) {
    companion object {
        const val HEADER_LEN: Int = 4
        const val FIRST_HEADER_LEN: Int = 8
        const val MAX_PAYLOAD_LEN: Int = 0xFFFF

        /** Plaintext carried by a single frame or the first fragment. */
        const val FIRST_CHUNK: Int = 16_120

        /** Plaintext carried by each later fragment (4 header bytes fewer than the first). */
        const val NEXT_CHUNK: Int = 16_124

        /** TLS 1.2 AES-GCM record overhead: 5 header + 8 explicit nonce + 16 tag. */
        const val TLS_RECORD_OVERHEAD: Int = 29

        /** Every frame this side sends fits one 16 KiB USB transfer: 8 + 16 120 + 29 = 16 157. */
        const val MAX_SENT_FRAME_LEN: Int = 16_384

        val DEFAULT: FrameLimits = FrameLimits()
    }
}

/** One frame as on the wire. [payload] is ciphertext when [encrypted]; [totalLength] is set only on FIRST-not-LAST. */
class Frame(val channel: Int, val flags: Int, val totalLength: Int?, val payload: ByteArray) {
    init {
        require(channel in 0..255) { "channel must fit a byte: $channel" }
        require(flags in 0..255) { "flags must fit a byte: $flags" }
        require(payload.size <= FrameLimits.MAX_PAYLOAD_LEN) { "payload ${payload.size} exceeds ${FrameLimits.MAX_PAYLOAD_LEN}" }
        require((totalLength != null) == (isFirst && !isLast)) { "total length belongs exactly on a first, not-last frame" }
    }

    val isFirst: Boolean get() = flags and FrameFlags.FIRST != 0
    val isLast: Boolean get() = flags and FrameFlags.LAST != 0
    val isControl: Boolean get() = flags and FrameFlags.CONTROL != 0
    val isEncrypted: Boolean get() = flags and FrameFlags.ENCRYPTED != 0
    val headerLength: Int get() = if (totalLength != null) FrameLimits.FIRST_HEADER_LEN else FrameLimits.HEADER_LEN
    val encodedLength: Int get() = headerLength + payload.size

    fun encode(): ByteArray {
        val out = ByteArray(encodedLength)
        out[0] = channel.toByte()
        out[1] = flags.toByte()
        out[2] = (payload.size ushr 8).toByte()
        out[3] = payload.size.toByte()
        if (totalLength != null) {
            out[4] = (totalLength ushr 24).toByte()
            out[5] = (totalLength ushr 16).toByte()
            out[6] = (totalLength ushr 8).toByte()
            out[7] = totalLength.toByte()
        }
        payload.copyInto(out, headerLength)
        return out
    }

    override fun toString(): String =
        "Frame(ch=$channel, flags=0x${flags.toString(16)}, total=$totalLength, ${payload.size} B)"
}

/**
 * Cuts a byte stream into frames. Bytes may arrive in any split; [next] returns a frame once all of it is buffered.
 * The payload length is two bytes, so a frame can never ask for more than 65 535 bytes; the buffer never holds more
 * than one frame plus whatever arrived after it.
 */
class FrameDecoder {
    private var buf = ByteArray(FrameLimits.FIRST_HEADER_LEN + FrameLimits.MAX_PAYLOAD_LEN)
    private var start = 0
    private var end = 0

    /** Bytes held that do not yet form a whole frame. Non-zero at end of stream means the peer stopped mid-frame. */
    val pendingBytes: Int get() = end - start

    fun push(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        if (end + length > buf.size) {
            val live = end - start
            val needed = live + length
            val target = if (needed <= buf.size) buf else ByteArray(maxOf(needed, buf.size * 2))
            buf.copyInto(target, 0, start, end)
            buf = target
            start = 0
            end = live
        }
        bytes.copyInto(buf, end, offset, offset + length)
        end += length
    }

    /** The next whole frame, or null if more bytes are needed. Throws [WireError] for a malformed header. */
    fun next(): Frame? {
        val avail = end - start
        if (avail < FrameLimits.HEADER_LEN) return null
        val channel = buf[start].toInt() and 0xFF
        val flags = buf[start + 1].toInt() and 0xFF
        val len = ((buf[start + 2].toInt() and 0xFF) shl 8) or (buf[start + 3].toInt() and 0xFF)
        val fragmentedFirst = flags and FrameFlags.FIRST != 0 && flags and FrameFlags.LAST == 0
        val header = if (fragmentedFirst) FrameLimits.FIRST_HEADER_LEN else FrameLimits.HEADER_LEN
        if (avail < header + len) return null
        val total = if (fragmentedFirst) {
            val t = ((buf[start + 4].toLong() and 0xFF) shl 24) or ((buf[start + 5].toLong() and 0xFF) shl 16) or
                    ((buf[start + 6].toLong() and 0xFF) shl 8) or (buf[start + 7].toLong() and 0xFF)
            if (t > Int.MAX_VALUE) throw WireError.TooLarge(t, Int.MAX_VALUE.toLong())
            t.toInt()
        } else {
            null
        }
        val payload = buf.copyOfRange(start + header, start + header + len)
        start += header + len
        if (start == end) {
            start = 0
            end = 0
        }
        return Frame(channel, flags, total, payload)
    }
}

/** A whole protocol message: a 16-bit id and its body, on a channel. */
class RawMessage(
    val channel: Int,
    val id: Int,
    val body: ByteArray,
    val control: Boolean = false,
    val encrypted: Boolean = false,
) {
    init {
        require(channel in 0..255) { "channel must fit a byte: $channel" }
        require(id in 0..0xFFFF) { "message id must fit 16 bits: $id" }
    }

    /** Id (big endian) followed by the body: what is fragmented and encrypted. */
    fun plaintext(): ByteArray {
        val out = ByteArray(2 + body.size)
        out[0] = (id ushr 8).toByte()
        out[1] = id.toByte()
        body.copyInto(out, 2)
        return out
    }

    override fun toString(): String =
        "RawMessage(ch=$channel, id=0x${
            id.toString(16).padStart(4, '0')
        }, ${body.size} B${if (control) ", control" else ""}${if (encrypted) ", encrypted" else ""})"

    companion object {
        fun fromPlaintext(channel: Int, plain: ByteArray, control: Boolean, encrypted: Boolean): RawMessage {
            if (plain.size < 2) throw WireError.Malformed("message on channel $channel shorter than its id")
            val id = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
            return RawMessage(channel, id, plain.copyOfRange(2, plain.size), control, encrypted)
        }
    }
}

/** Turns one message into the frames that carry it. [encrypt] seals each chunk separately (one TLS record each). */
object Fragmenter {
    fun frames(message: RawMessage, encrypt: ((ByteArray) -> ByteArray)? = null): List<Frame> {
        val plain = message.plaintext()
        val base =
            (if (message.control) FrameFlags.CONTROL else 0) or (if (encrypt != null) FrameFlags.ENCRYPTED else 0)
        val seal: (ByteArray) -> ByteArray = encrypt ?: { it }
        if (plain.size <= FrameLimits.FIRST_CHUNK) {
            return listOf(Frame(message.channel, base or FrameFlags.SINGLE, null, seal(plain)))
        }
        val frames = ArrayList<Frame>()
        frames += Frame(
            message.channel,
            base or FrameFlags.FIRST,
            plain.size,
            seal(plain.copyOfRange(0, FrameLimits.FIRST_CHUNK))
        )
        var pos = FrameLimits.FIRST_CHUNK
        while (pos < plain.size) {
            val next = minOf(plain.size, pos + FrameLimits.NEXT_CHUNK)
            val flags = base or (if (next == plain.size) FrameFlags.LAST else 0)
            frames += Frame(message.channel, flags, null, seal(plain.copyOfRange(pos, next)))
            pos = next
        }
        return frames
    }
}

/**
 * Rebuilds messages from decrypted frame payloads, per channel (frames of different channels may interleave). Totals
 * are checked against [FrameLimits] before anything is kept, and fragments are kept as received, never in a buffer
 * sized from the peer's declared total. Empty fragments, a fragmented message whose first fragment already holds all
 * of it, fragments out of order and more fragments than [FrameLimits.maxUnfinishedFragments] are refused with a
 * [WireError], so what is held never exceeds [FrameLimits.maxUnfinishedBytes] bytes in that many pieces.
 */
class Reassembler(private val limits: FrameLimits = FrameLimits.DEFAULT) {
    private class Partial(val total: Int, val control: Boolean, val encrypted: Boolean) {
        val parts = ArrayList<ByteArray>()
        var size = 0
    }

    private val partial = HashMap<Int, Partial>()
    private var unfinished = 0L
    private var heldParts = 0
    private var heldBytes = 0L

    /** Plaintext bytes held for unfinished messages (what is actually allocated, not the declared totals). */
    val retainedBytes: Long get() = heldBytes

    /** Fragments held for unfinished messages. */
    val retainedFragments: Int get() = heldParts

    /** Feed one frame whose payload is already plaintext. Returns a message when the frame completes one. */
    fun push(frame: Frame, plaintext: ByteArray): RawMessage? {
        val ch = frame.channel
        when {
            frame.isFirst && frame.isLast -> {
                if (partial.containsKey(ch)) throw WireError.Malformed("channel $ch: new message before the last one ended")
                if (plaintext.size > limits.maxMessageBytes) throw WireError.TooLarge(
                    plaintext.size.toLong(),
                    limits.maxMessageBytes.toLong()
                )
                return RawMessage.fromPlaintext(ch, plaintext, frame.isControl, frame.isEncrypted)
            }

            frame.isFirst -> {
                if (partial.containsKey(ch)) throw WireError.Malformed("channel $ch: new message before the last one ended")
                val total =
                    frame.totalLength ?: throw WireError.Malformed("channel $ch: first fragment without a total")
                if (total > limits.maxMessageBytes) throw WireError.TooLarge(
                    total.toLong(),
                    limits.maxMessageBytes.toLong()
                )
                if (plaintext.isEmpty()) throw WireError.Malformed("channel $ch: empty first fragment")
                if (total <= plaintext.size) {
                    throw WireError.Malformed("channel $ch: total $total does not exceed the first fragment's ${plaintext.size}")
                }
                if (heldParts + 1 > limits.maxUnfinishedFragments) {
                    throw WireError.LimitExceeded("unfinished fragments", heldParts + 1L, limits.maxUnfinishedFragments.toLong())
                }
                if (unfinished + total > limits.maxUnfinishedBytes) {
                    throw WireError.TooLarge(unfinished + total, limits.maxUnfinishedBytes.toLong())
                }
                val p = Partial(total, frame.isControl, frame.isEncrypted)
                p.parts += plaintext
                p.size = plaintext.size
                partial[ch] = p
                unfinished += total
                heldParts++
                heldBytes += plaintext.size
                return null
            }

            else -> {
                val p = partial[ch] ?: throw WireError.Malformed("channel $ch: fragment without a first fragment")
                if (plaintext.isEmpty()) {
                    drop(ch)
                    throw WireError.Malformed("channel $ch: empty fragment")
                }
                if (p.size.toLong() + plaintext.size > p.total) {
                    drop(ch)
                    throw WireError.Malformed("channel $ch: fragments exceed the declared total ${p.total}")
                }
                if (!frame.isLast && heldParts + 1 > limits.maxUnfinishedFragments) {
                    drop(ch)
                    throw WireError.LimitExceeded("unfinished fragments", heldParts + 1L, limits.maxUnfinishedFragments.toLong())
                }
                p.parts += plaintext
                p.size += plaintext.size
                heldParts++
                heldBytes += plaintext.size
                if (!frame.isLast) return null
                drop(ch)
                if (p.size != p.total) throw WireError.Malformed("channel $ch: message ended at ${p.size} of ${p.total} bytes")
                val whole = ByteArray(p.size)
                var at = 0
                for (part in p.parts) {
                    part.copyInto(whole, at)
                    at += part.size
                }
                return RawMessage.fromPlaintext(ch, whole, p.control, p.encrypted)
            }
        }
    }

    /** Channels with a message in progress. */
    val openChannels: Set<Int> get() = partial.keys.toSet()

    private fun drop(ch: Int) {
        partial.remove(ch)?.let {
            unfinished -= it.total
            heldParts -= it.parts.size
            heldBytes -= it.size
        }
    }
}
