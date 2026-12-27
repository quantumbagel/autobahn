// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class FrameTest {
    private fun decodeAll(bytes: ByteArray, splits: List<Int> = listOf(bytes.size)): List<Frame> {
        val d = FrameDecoder()
        val out = ArrayList<Frame>()
        var pos = 0
        for (n in splits) {
            val end = minOf(bytes.size, pos + n)
            d.push(bytes, pos, end - pos)
            pos = end
            while (true) out += d.next() ?: break
        }
        assertEquals(0, d.pendingBytes)
        return out
    }

    @Test
    fun headerGoldenBytes() {
        // Version request 1.7 on the control channel, single frame, clear.
        val m = RawMessage(0, 0x0001, byteArrayOf(0, 1, 0, 7))
        val frames = Fragmenter.frames(m)
        assertEquals(1, frames.size)
        assertEquals("0003000600010001 0007".replace(" ", ""), frames[0].encode().hex())
        // A control message on a service channel, flagged CONTROL.
        val open = Fragmenter.frames(RawMessage(3, 0x0007, hexBytes("08001003"), control = true)).single()
        assertEquals("0307000600070800 1003".replace(" ", ""), open.encode().hex())
    }

    @Test
    fun flagBits() {
        assertEquals(1, FrameFlags.FIRST)
        assertEquals(2, FrameFlags.LAST)
        assertEquals(4, FrameFlags.CONTROL)
        assertEquals(8, FrameFlags.ENCRYPTED)
        val f = Frame(5, FrameFlags.FIRST or FrameFlags.ENCRYPTED, 70_000, ByteArray(3))
        assertTrue(f.isFirst && !f.isLast && f.isEncrypted && !f.isControl)
        assertEquals("0509 0003 00011170 000000".replace(" ", ""), f.encode().hex())
    }

    @Test
    fun decoderTakesAnySplit() {
        val msgs = (0 until 20).map { RawMessage(it % 4, 0x8000 + it, ByteArray(it * 37) { b -> b.toByte() }) }
        val stream = msgs.flatMap { Fragmenter.frames(it) }.map { it.encode() }.reduce(ByteArray::plus)
        val rnd = Random(7)
        for (trial in 0 until 30) {
            val splits = generateSequence { 1 + rnd.nextInt(50) }.take(stream.size).toList()
            val frames = decodeAll(stream, splits)
            val r = Reassembler()
            val got = frames.mapNotNull { r.push(it, it.payload) }
            assertEquals(msgs.map { it.id }, got.map { it.id })
            msgs.zip(got).forEach { (a, b) -> assertArrayEquals(a.body, b.body) }
        }
    }

    @Test
    fun fragmentationAtBoundarySizes() {
        val first = FrameLimits.FIRST_CHUNK
        val next = FrameLimits.NEXT_CHUNK
        val sizes = listOf(
            0, 1, first - 3, first - 2, first - 1, first, first + 1, first + next - 2, first + next - 1, first + next,
            first + 2 * next - 2, first + 2 * next, 100_000, 1_000_000 - 2
        )
        for (plain in sizes) {
            val bodyLen = maxOf(0, plain - 2)
            val m = RawMessage(9, 0x0000, ByteArray(bodyLen) { (it * 31).toByte() })
            val frames = Fragmenter.frames(m)
            val total = bodyLen + 2
            val expected = if (total <= first) 1 else 1 + (total - first + next - 1) / next
            assertEquals("frames for $total bytes", expected, frames.size)
            assertTrue(frames.first().isFirst)
            assertTrue(frames.last().isLast)
            if (frames.size > 1) {
                assertEquals(total, frames.first().totalLength)
                assertEquals(first, frames.first().payload.size)
                frames.drop(1).dropLast(1)
                    .forEach { assertEquals(next, it.payload.size); assertFalse(it.isFirst || it.isLast) }
            }
            frames.forEach { assertTrue(it.encodedLength <= FrameLimits.FIRST_HEADER_LEN + first) }
            val r = Reassembler()
            val back = frames.mapNotNull { r.push(it, it.payload) }.single()
            assertArrayEquals(m.body, back.body)
        }
    }

    @Test
    fun largestEncryptedFrameFitsOneTransfer() {
        assertTrue(FrameLimits.FIRST_HEADER_LEN + FrameLimits.FIRST_CHUNK + FrameLimits.TLS_RECORD_OVERHEAD <= FrameLimits.MAX_SENT_FRAME_LEN)
        assertEquals(16_157, FrameLimits.FIRST_HEADER_LEN + FrameLimits.FIRST_CHUNK + FrameLimits.TLS_RECORD_OVERHEAD)
        assertEquals(16_157, FrameLimits.HEADER_LEN + FrameLimits.NEXT_CHUNK + FrameLimits.TLS_RECORD_OVERHEAD)
    }

    @Test
    fun interleavedChannelsReassembleSeparately() {
        val a = Fragmenter.frames(RawMessage(1, 0, ByteArray(40_000) { 1 }))
        val b = Fragmenter.frames(RawMessage(2, 0, ByteArray(40_000) { 2 }))
        val r = Reassembler()
        val out = a.zip(b).flatMap { (x, y) -> listOf(x, y) }.mapNotNull { r.push(it, it.payload) }
        assertEquals(listOf(1, 2), out.map { it.channel })
        assertTrue(out[0].body.all { it == 1.toByte() })
    }

    @Test
    fun malformedSequencesAreTypedErrors() {
        val frames = Fragmenter.frames(RawMessage(1, 0, ByteArray(20_000)))
        assertThrows(WireError.Malformed::class.java) {
            Reassembler().push(
                frames[1],
                frames[1].payload
            )
        } // orphan last
        val r = Reassembler()
        r.push(frames[0], frames[0].payload)
        assertThrows(WireError.Malformed::class.java) {
            r.push(
                frames[0],
                frames[0].payload
            )
        } // new first while unfinished
        // Declared total shorter than what arrives.
        val lying = Frame(1, FrameFlags.FIRST, 16_200, frames[0].payload)
        val r2 = Reassembler()
        r2.push(lying, lying.payload)
        assertThrows(WireError.Malformed::class.java) { r2.push(frames[1], frames[1].payload) }
        // Ends short of the declared total.
        val long = Frame(1, FrameFlags.FIRST, 30_000, frames[0].payload)
        val r3 = Reassembler()
        r3.push(long, long.payload)
        assertThrows(WireError.Malformed::class.java) { r3.push(frames[1], frames[1].payload) }
        // A message shorter than its id.
        assertThrows(WireError.Malformed::class.java) {
            Reassembler().push(
                Frame(
                    0,
                    FrameFlags.SINGLE,
                    null,
                    byteArrayOf(1)
                ), byteArrayOf(1)
            )
        }
    }

    @Test
    fun oversizedTotalsAreRefusedBeforeAnythingIsKept() {
        val r = Reassembler(FrameLimits(maxMessageBytes = 1 shl 20, maxUnfinishedBytes = 2 shl 20))
        // A first fragment that claims 2 GiB: refused from the header alone.
        val huge = Frame(1, FrameFlags.FIRST, Int.MAX_VALUE, ByteArray(10))
        val e = assertThrows(WireError.TooLarge::class.java) { r.push(huge, huge.payload) }
        assertEquals(Int.MAX_VALUE.toLong(), e.size)
        // Several channels each under the per-message cap, together over the unfinished cap.
        val oneMiB = 1 shl 20
        r.push(Frame(1, FrameFlags.FIRST, oneMiB, ByteArray(10)), ByteArray(10))
        r.push(Frame(2, FrameFlags.FIRST, oneMiB, ByteArray(10)), ByteArray(10))
        assertThrows(WireError.TooLarge::class.java) {
            r.push(
                Frame(3, FrameFlags.FIRST, oneMiB, ByteArray(10)),
                ByteArray(10)
            )
        }
        // A header claiming a total above 2^31 is refused by the decoder.
        val d = FrameDecoder()
        d.push(hexBytes("0101 0000 ffffffff".replace(" ", "")))
        assertThrows(WireError.TooLarge::class.java) { d.next() }
    }

    @Test
    fun decoderWaitsForWholeFramesAndReportsLeftovers() {
        val bytes = Fragmenter.frames(RawMessage(0, 1, ByteArray(10))).single().encode()
        val d = FrameDecoder()
        d.push(bytes, 0, 5)
        assertNull(d.next())
        assertEquals(5, d.pendingBytes)
        d.push(bytes, 5, bytes.size - 5)
        assertEquals(0, d.next()!!.channel)
        assertEquals(0, d.pendingBytes)
    }
}
