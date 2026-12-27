// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtoTest {
    @Test
    fun varintsMatchTheProtobufEncoding() {
        assertEquals("0801", ProtoWriter.encode { int32(1, 1) }.hex())
        assertEquals("08ac02", ProtoWriter.encode { int32(1, 300) }.hex())
        // A negative int32 is sign-extended to ten bytes.
        assertEquals("08ffffffffffffffffff01", ProtoWriter.encode { int32(1, -1) }.hex())
        assertEquals("08fdffffffffffffffff01", ProtoWriter.encode { int32(1, -3) }.hex())
        assertEquals("1080808080 08".replace(" ", ""), ProtoWriter.encode { uint32(2, Int.MIN_VALUE) }.hex())
    }

    @Test
    fun zigzagSint32() {
        assertEquals("0800", ProtoWriter.encode { sint32(1, 0) }.hex())
        assertEquals("0801", ProtoWriter.encode { sint32(1, -1) }.hex())
        assertEquals("0802", ProtoWriter.encode { sint32(1, 1) }.hex())
        for (v in listOf(0, 1, -1, 63, -64, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertEquals(v, Fields(ProtoWriter.encode { sint32(1, v) }).sint32(1))
        }
    }

    @Test
    fun fixedAndLengthDelimitedRoundTrip() {
        val bytes = ProtoWriter.encode {
            fixed32(1, 0x01020304)
            fixed64(2, 0x0102030405060708)
            string(3, "héllo")
            bytes(4, byteArrayOf(1, 2, 3))
            message(5) { int32(1, 7) }
            bool(6, true)
        }
        assertEquals("0d04030201", bytes.copyOfRange(0, 5).hex())
        val f = Fields(bytes)
        assertEquals(0x01020304L, f.long(1))
        assertEquals(0x0102030405060708L, f.long(2))
        assertEquals("héllo", f.string(3))
        assertArrayEquals(byteArrayOf(1, 2, 3), f.bytes(4))
        assertEquals(7, f.message(5) { Fields(it).int(1) })
        assertEquals(true, f.bool(6))
    }

    @Test
    fun unknownFieldsAreSkippedAndRepeatedFieldsAcceptBothForms() {
        val bytes = ProtoWriter.encode {
            int32(99, 5)
            fixed64(98, 1)
            bytes(97, ByteArray(10))
            int32(1, 4)
            int32(1, 5)
            bytes(1, ProtoWriter().apply { rawVarint(6); rawVarint(7) }.toByteArray()) // packed run
        }
        val f = Fields(bytes)
        assertEquals(listOf(4, 5, 6, 7), f.repeatedInts(1))
        assertNull(f.int(2))
        assertEquals(setOf(97, 98, 99), f.unknown(setOf(1)).map { it.number }.toSet())
    }

    @Test
    fun hostileInputIsRefusedWithoutAllocating() {
        // Length-delimited field claiming 2 GiB inside a 6-byte message.
        val claim = hexBytes("0a" + "ffffffff07")
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(claim) }
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(hexBytes("08")) }
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(hexBytes("08ffffffffffffffffffff01")) }
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(hexBytes("0b")) } // group start
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(hexBytes("00")) } // field 0
        assertThrows(WireError.Malformed::class.java) { ProtoReader.fields(hexBytes("0d0102")) } // short fixed32
    }

    @Test
    fun randomBytesNeverCrashTheReader() {
        val rnd = java.util.Random(42)
        repeat(2_000) {
            val b = ByteArray(rnd.nextInt(40)).also(rnd::nextBytes)
            try {
                ProtoReader.fields(b)
            } catch (_: WireError) {
            }
        }
    }
}
