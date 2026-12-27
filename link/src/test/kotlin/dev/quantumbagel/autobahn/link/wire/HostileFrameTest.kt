// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Frame streams an untrusted peer could send: whatever arrives, what the reassembler holds stays within the caps
 * (counted as actually held, not as declared), and every stream ends in messages or a [WireError], never another
 * exception.
 */
class HostileFrameTest {
    private val small =
        FrameLimits(maxMessageBytes = 64 * 1024, maxUnfinishedBytes = 128 * 1024, maxUnfinishedFragments = 64)

    private fun first(ch: Int, total: Int, n: Int) = Frame(ch, FrameFlags.FIRST, total, ByteArray(n) { 1 })
    private fun middle(ch: Int, n: Int) = Frame(ch, 0, null, ByteArray(n) { 2 })
    private fun last(ch: Int, n: Int) = Frame(ch, FrameFlags.LAST, null, ByteArray(n) { 3 })

    @Test
    fun emptyMiddleFragmentsAreRefusedAtOnce() {
        val r = Reassembler(small)
        r.push(first(1, 1000, 10), ByteArray(10))
        assertThrows(WireError.Malformed::class.java) { r.push(middle(1, 0), ByteArray(0)) }
        assertEquals(0L, r.retainedBytes)
        assertEquals(0, r.retainedFragments)
        assertTrue(r.openChannels.isEmpty())
        // An empty last fragment is refused too, and so is an empty first fragment.
        r.push(first(2, 1000, 10), ByteArray(10))
        assertThrows(WireError.Malformed::class.java) { r.push(last(2, 0), ByteArray(0)) }
        assertThrows(WireError.Malformed::class.java) { r.push(first(3, 1000, 0), ByteArray(0)) }
        assertEquals(0L, r.retainedBytes)
    }

    @Test
    fun aFragmentedMessageMustHaveMoreToCome() {
        val r = Reassembler(small)
        assertThrows(WireError.Malformed::class.java) { r.push(first(1, 10, 10), ByteArray(10)) }
        assertThrows(WireError.Malformed::class.java) { r.push(first(1, 5, 10), ByteArray(10)) }
        assertEquals(0, r.retainedFragments)
    }

    @Test
    fun tinyFragmentsStopAtTheFragmentCap() {
        val r = Reassembler(small)
        r.push(first(1, 60_000, 1), ByteArray(1))
        val e = assertThrows(WireError.LimitExceeded::class.java) {
            repeat(100_000) { r.push(middle(1, 1), ByteArray(1)) }
        }
        assertEquals(small.maxUnfinishedFragments.toLong(), e.limit)
        assertEquals(0, r.retainedFragments)
        // The cap is across channels: 64 channels with one first fragment each, then the 65th is refused.
        val r2 = Reassembler(small)
        repeat(64) { ch -> r2.push(first(ch, 100, 1), ByteArray(1)) }
        assertThrows(WireError.LimitExceeded::class.java) { r2.push(first(64, 100, 1), ByteArray(1)) }
        assertEquals(64, r2.retainedFragments)
        assertEquals(64L, r2.retainedBytes)
    }

    @Test
    fun outOfOrderFragmentsAreRefused() {
        val r = Reassembler(small)
        assertThrows(WireError.Malformed::class.java) { r.push(middle(1, 5), ByteArray(5)) }
        assertThrows(WireError.Malformed::class.java) { r.push(last(1, 5), ByteArray(5)) }
        r.push(first(1, 100, 10), ByteArray(10))
        assertThrows(WireError.Malformed::class.java) { r.push(first(1, 100, 10), ByteArray(10)) }
        val r2 = Reassembler(small)
        r2.push(first(1, 100, 10), ByteArray(10))
        val single = Frame(1, FrameFlags.SINGLE, null, ByteArray(4))
        assertThrows(WireError.Malformed::class.java) { r2.push(single, single.payload) }
    }

    @Test
    fun legitimateFragmentedMessagesStillReassemble() {
        val r = Reassembler()
        val m = RawMessage(3, 0x8001, ByteArray((1 shl 20) - 2) { it.toByte() })
        val frames = Fragmenter.frames(m)
        val got = frames.mapNotNull { r.push(it, it.payload) }.single()
        assertEquals(m.body.size, got.body.size)
        assertEquals(0L, r.retainedBytes)
    }

    @Test
    fun randomFrameStreamsStayWithinTheCapsAndEndTyped() {
        val rnd = Random(20261219)
        var refused = 0
        var completed = 0
        repeat(3000) {
            val r = Reassembler(small)
            try {
                repeat(1 + rnd.nextInt(400)) {
                    val ch = rnd.nextInt(4)
                    val n = when (rnd.nextInt(4)) {
                        0 -> 0
                        1 -> 1
                        else -> rnd.nextInt(3000)
                    }
                    val frame = when (rnd.nextInt(5)) {
                        0 -> Frame(ch, FrameFlags.SINGLE, null, ByteArray(n))
                        1 -> {
                            val total = when (rnd.nextInt(3)) {
                                0 -> rnd.nextInt(Int.MAX_VALUE)
                                1 -> n + rnd.nextInt(5)
                                else -> n + rnd.nextInt(20_000)
                            }
                            Frame(ch, FrameFlags.FIRST, total, ByteArray(n))
                        }

                        2, 3 -> middle(ch, n)
                        else -> last(ch, n)
                    }
                    if (r.push(frame, frame.payload) != null) completed++
                    assertTrue(r.retainedBytes <= small.maxUnfinishedBytes)
                    assertTrue(r.retainedFragments <= small.maxUnfinishedFragments)
                }
            } catch (e: WireError) {
                refused++
            }
            assertTrue(r.retainedBytes <= small.maxUnfinishedBytes)
        }
        assertTrue("some streams must be refused", refused > 0)
        assertTrue("some messages must get through", completed > 0)
    }

    @Test
    fun randomBytesDecodeToFramesOrTypedErrors() {
        val rnd = Random(37)
        repeat(500) {
            val d = FrameDecoder()
            val r = Reassembler(small)
            try {
                repeat(50) {
                    val chunk = ByteArray(rnd.nextInt(4096)).also(rnd::nextBytes)
                    d.push(chunk)
                    while (true) {
                        val f = d.next() ?: break
                        r.push(f, f.payload)
                    }
                    assertTrue(d.pendingBytes <= FrameLimits.FIRST_HEADER_LEN + FrameLimits.MAX_PAYLOAD_LEN)
                    assertTrue(r.retainedBytes <= small.maxUnfinishedBytes)
                }
            } catch (e: WireError) {
                assertNotNull(e.message)
            }
        }
    }
}
