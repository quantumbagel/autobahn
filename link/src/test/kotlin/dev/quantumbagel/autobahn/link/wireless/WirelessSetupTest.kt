// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wireless

import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.ProtocolException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask

class WirelessSetupTest {
    private val name = "simulated network"
    private val phrase = "x".repeat(12)
    private val mac = "02:00:00:00:00:42"
    private val out = ByteArrayOutputStream()

    private fun frame(id: Int, body: ByteArray = byteArrayOf()): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeShort(body.size)
            writeShort(id)
            write(body)
        }
        return bytes.toByteArray()
    }

    private fun start(host: String = "172.20.1.2", port: Long = 42123) = frame(1, ProtoWriter.encode {
        string(1, host)
        varint(2, port)
    })

    private fun info(
        ssid: String = name,
        pass: String = phrase,
        bssid: String? = null,
        mode: Long? = 8,
        extra: ProtoWriter.() -> Unit = {},
    ) = frame(3, ProtoWriter.encode {
        string(1, ssid)
        string(2, pass)
        if (bssid != null) string(3, bssid)
        if (mode != null) varint(4, mode)
        extra()
    })

    private fun setup(bytes: ByteArray) = WirelessSetup(bytes.inputStream(), out)
    private val ping = frame(8, byteArrayOf(8, 42))
    private val pong = frame(9, byteArrayOf(8, 42))
    private val success = byteArrayOf(0, 2, 0, 7, 24, 0, 0, 2, 0, 6, 8, 0)

    @Test
    fun fragmentedVersionStartAndInfoThenKeepServingWithoutConsumingAhead() {
        val version = frame(4, byteArrayOf(8, 4, 16, 2, 24, 1, 32, 1, 32, 2))
        val network = info(bssid = mac) { bytes(77, ByteArray(300)) }
        val input = object : ByteArrayInputStream(version + start() + ping + network + ping) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(1, len))
        }
        val link = WirelessSetup(input, out)
        val offer = link.negotiate()
        assertEquals("172.20.1.2", offer.address)
        assertEquals(42123, offer.port)
        assertEquals(name, offer.ssid)
        assertEquals(phrase, offer.passphrase)
        assertEquals(mac, offer.bssid)
        for (value in listOf(offer.address, name, phrase, mac)) assertFalse(offer.toString().contains(value))
        val versionReply = byteArrayOf(0, 8, 0, 5, 8, 4, 16, 2, 32, 0, 40, 1)
        val beforeJoin = versionReply + byteArrayOf(0, 0, 0, 2) + pong
        assertArrayEquals(beforeJoin, out.toByteArray())
        assertEquals(ping.size, input.available())
        link.connected()
        link.servePings()
        link.failed()
        assertArrayEquals(beforeJoin + success + pong, out.toByteArray())
    }

    @Test
    fun unsolicitedInfoCanPrecedeStartAndNoIdentifierIsInvented() {
        val offer = setup(info("é".repeat(16)) + frame(90) + start("10.0.0.1", 65535)).negotiate()
        assertEquals(65535, offer.port)
        assertNull(offer.bssid)
        assertEquals(0, out.size())
    }

    @Test
    fun startOnlyReceiverGetsEmptyInfoRequestAndFailureOnce() {
        val link = setup(start("192.168.0.1", 1) + info())
        assertThrows(IllegalStateException::class.java) { link.connected() }
        link.negotiate()
        link.failed()
        link.failed()
        assertThrows(IllegalStateException::class.java) { link.connected() }
        assertArrayEquals(frame(2) + frame(6, ProtoWriter.encode { int32(1, -11) }), out.toByteArray())
    }

    @Test
    fun failedIsBestEffortWhenPeerHasAlreadyGoneAway() {
        val link = WirelessSetup((info() + start()).inputStream(), object : OutputStream() {
            override fun write(b: Int): Unit = throw IOException()
        })
        link.negotiate()
        link.failed()
    }

    @Test
    fun legacyAndSupportedVersionsAreSeparateFromProjectionVersions() {
        for (major in listOf(1, 4, 5, 6)) {
            out.reset()
            val request = if (major == 1) frame(4) else frame(4, byteArrayOf(8, major.toByte()))
            setup(request + start() + info()).negotiate()
            assertArrayEquals(frame(5, byteArrayOf(8, major.toByte(), 16, 0, 32, 0)) + frame(2), out.toByteArray())
        }
    }

    @Test
    fun incompatibleVersionIsRefusedOnTheWireBeforeAnyJoin() {
        for (major in listOf(0, 2, 3, 7, 99)) {
            out.reset()
            val link = setup(frame(4, byteArrayOf(8, major.toByte())) + start() + info())
            val failure = assertThrows(ProtocolException::class.java) { link.negotiate() }
            assertTrue(failure.message.orEmpty().contains("version"))
            link.failed()
            assertArrayEquals(frame(5, ProtoWriter.encode { int32(1, major); int32(2, 0); int32(4, -1) }), out.toByteArray())
        }
    }

    @Test
    fun noHostnamesAmbiguousAddressesOrOutOfRangePorts() {
        for (host in listOf("127.0.0.1", "172.15.1.2", "172.32.1.2", "192.169.1.2", "169.254.1.1", "8.8.8.8",
            "224.0.0.1", "0.0.0.0", "10.0.0.255", "10.0.0.0", "10.0.0.256", "010.0.0.1", "10.1", "10.0.0.1.",
            "10.0.0.+1", "10.0.0.１", "10.0.0.1\n", "unit.invalid", "::ffff:10.0.0.1")) {
            assertThrows(ProtocolException::class.java) { setup(start(host) + info()).negotiate() }
        }
        for (port in listOf(0L, 65536L, -1L, 0x100000001L)) {
            assertThrows(ProtocolException::class.java) { setup(start(port = port) + info()).negotiate() }
        }
        assertEquals(0, out.size())
    }

    @Test
    fun onlyExplicitWpa2AndWellFormedNetworkFields() {
        val bad = listOf(info(""), info("é".repeat(17)), info("a\u0000b"), info(pass = "x".repeat(7)),
            info(pass = "x".repeat(64)), info(pass = phrase + "é"), info(pass = phrase + "\n"),
            info(bssid = ""), info(bssid = "00:00:00:00:00:00"), info(bssid = "01:00:00:00:00:42"),
            info(bssid = "zz:00:00:00:00:42"), info { int32(4, 8) }, info { string(3, mac); string(3, mac) },
            frame(3, ProtoWriter.encode { bytes(1, byteArrayOf(-64, -128)); string(2, phrase); int32(4, 8) }),
            frame(3, ProtoWriter.encode { string(1, name); string(2, phrase); fixed32(4, 8) })) +
            listOf(null, 0L, 4L, 5L, 12L, 32L, 0x100000008L).map { info(mode = it) }
        for (message in bad) {
            val error = assertThrows(ProtocolException::class.java) { setup(start() + message).negotiate() }
            for (value in listOf(phrase, name, mac)) assertFalse(error.stackTraceToString().contains(value))
        }
    }

    @Test
    fun rejectTruncationOverflowGroupsAndNegotiationFloods() {
        for (cut in 0 until start().size) {
            assertThrows(EOFException::class.java) { setup(start().copyOf(cut)).negotiate() }
        }
        for (input in listOf(byteArrayOf(-1, -1, 0, 1), frame(1, byteArrayOf(10, 127)), frame(1, byteArrayOf(11)),
            frame(4, byteArrayOf(8, -124) + ByteArray(8) { -128 } + byteArrayOf(2)), frame(8, byteArrayOf(0)),
            frame(10), start() + start(port = 2), ByteArray(4 * 100) { if (it % 4 == 3) 90 else 0 })) {
            assertThrows(ProtocolException::class.java) { setup(input).negotiate() }
        }
    }

    @Test
    fun pingsDoNotReflectUntrustedExtensionDataOrAnswerPongs() {
        val extended = frame(8, ProtoWriter.encode { varint(1, 42); string(2, phrase) })
        val link = setup(info() + start() + extended + pong + frame(8) + frame(88) + frame(8, byteArrayOf(8)))
        link.negotiate()
        assertThrows(ProtocolException::class.java) { link.servePings() }
        assertArrayEquals(pong + frame(9), out.toByteArray())
    }

    @Test
    fun pendingJoinCannotSucceedAfterReceiverRestart() {
        val link = setup(info() + start() + frame(4))
        link.negotiate()
        assertThrows(ProtocolException::class.java) { link.servePings() }
        assertThrows(IllegalStateException::class.java) { link.connected() }
    }

    @Test
    fun joinBoundaryAndRejectionAreTerminalForThisAttempt() {
        val link = setup(ping + start("172.16.0.1") + frame(4) + info(pass = "a".repeat(63)) + frame(10))
        link.negotiate()
        assertThrows(IllegalStateException::class.java) { link.negotiate() }
        assertThrows(ProtocolException::class.java) { link.servePings() }
        link.failed()
        assertArrayEquals(pong + frame(2) + frame(5, byteArrayOf(8, 1, 16, 0, 32, 0)), out.toByteArray())
    }

    @Test
    fun partialSuccessWriteIsNotRetriedOrContradicted() {
        val sink = object : OutputStream() {
            override fun write(b: Int) {
                if (out.size() == 6) throw IOException()
                out.write(b)
            }
        }
        val link = WirelessSetup((info() + start()).inputStream(), sink)
        link.negotiate()
        assertThrows(IOException::class.java) { link.connected() }
        assertThrows(IllegalStateException::class.java) { link.connected() }
        link.failed()
        assertArrayEquals(success.copyOf(6), out.toByteArray())
    }

    @Test
    fun eofBetweenFramesIsCleanButEofInsideAPingIsNot() {
        for (cut in 0 until ping.size) {
            val link = setup(info() + start("172.31.0.1") + ping.copyOf(cut))
            link.negotiate()
            if (cut == 0) link.servePings() else assertThrows(EOFException::class.java) { link.servePings() }
        }
        assertEquals(0, out.size())
    }

    @Test(timeout = 5000)
    fun blockedReaderDoesNotBlockJoinAndSuccessPairCannotBeSplitByPong() {
        val joining = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val bytes = start() + info()
        val source = object : ByteArrayInputStream(bytes + ping) {
            override fun read(): Int {
                if (pos == bytes.size) {
                    reading.countDown()
                    joining.await()
                }
                return super.read()
            }
        }
        val sink = object : OutputStream() {
            override fun write(b: Int) {
                out.write(b)
                if (out.size() == 5) joining.countDown()
                Thread.yield()
            }
        }
        val link = WirelessSetup(source, sink)
        link.negotiate()
        val task = FutureTask { link.servePings() }
        Thread(task).apply { isDaemon = true; start() }
        reading.await()
        link.connected()
        task.get()
        assertArrayEquals(frame(2) + success + pong, out.toByteArray())
    }

    /** What a Honda Accord of 2026 did on 1 January 2027. Without a serial it hung up, and it never started by itself. */
    @Test(timeout = 10_000)
    fun aCarThatWantsToKnowThePhoneAndWaitsToBeAsked() = runBlocking {
        val fromCar = PipedOutputStream()
        val toCar = PipedInputStream(4096)
        val link = WirelessSetup(PipedInputStream(fromCar, 4096), PipedOutputStream(toCar), PhoneIdentity("SERIAL", "id"))
        val heard = DataInputStream(toCar)
        fun next(): Pair<Int, ByteArray> {
            val size = heard.readUnsignedShort()
            return heard.readUnsignedShort() to ByteArray(size).also { heard.readFully(it) }
        }
        fun nextButPings() = generateSequence { next() }.first { it.first != 8 }
        fun say(frame: ByteArray) = fromCar.run { write(frame); flush() }
        val offer = async(Dispatchers.IO) { link.negotiate() }
        val pings = launch(Dispatchers.IO) { link.keepAlive(everyMillis = 10) }

        say(frame(4, ProtoWriter.encode { int32(1, 4); int32(2, 1); int32(3, 0); int32(4, 5180); int32(4, 5200); bytes(5, ByteArray(150)) }))
        val (id, answer) = next()
        assertEquals(5, id)
        assertArrayEquals(ProtoWriter.encode {
            int32(1, 4); int32(2, 1); string(3, "SERIAL"); int32(4, 0); int32(5, 0); bytes(6, ProtoWriter.encode { string(1, "id") })
        }, answer)
        assertEquals("a ping before anything else", 8, next().first)
        for (notYet in listOf(-6, -4)) {
            assertEquals(1 to 0, nextButPings().let { it.first to it.second.size })
            repeat(70) { say(pong) }
            say(frame(7, ProtoWriter.encode { int32(3, notYet) }))
        }
        assertEquals(1, nextButPings().first)
        say(frame(7, ProtoWriter.encode { string(1, "192.168.1.1"); int32(2, 30515); int32(3, 0) }))
        // It may be asked once more before its answer arrives.
        assertEquals(2, generateSequence { nextButPings() }.first { it.first != 1 }.first)
        say(info(bssid = mac, mode = 40))
        assertEquals(30515, offer.await().port)
        link.connected()
        assertEquals("the car started nothing, so there is no start to answer", 6, nextButPings().first)
        pings.cancel()
    }
}
