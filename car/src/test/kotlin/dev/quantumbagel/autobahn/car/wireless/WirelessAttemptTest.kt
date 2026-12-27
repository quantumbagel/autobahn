// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.headunit.TcpRunner
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.StreamTransport
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wireless.WirelessSetup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WirelessAttemptTest {
    /** Like an RFCOMM socket: once the script is consumed a read blocks until explicit close. */
    private class Radio(script: ByteArray) : InputStream() {
        private val input = ByteArrayInputStream(script)
        val closed = CountDownLatch(1)
        val reading = CompletableDeferred<Unit>()
        override fun read(): Int {
            val b = input.read()
            if (b >= 0) return b
            reading.complete(Unit)
            if (!closed.await(20, TimeUnit.SECONDS)) throw IOException("Radio leaked")
            return -1
        }
        override fun close() = closed.countDown()
    }

    private fun script(port: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val frames = DataOutputStream(output)
        fun frame(id: Int, body: ByteArray) {
            frames.writeShort(body.size)
            frames.writeShort(id)
            frames.write(body)
        }
        frame(4, ProtoWriter.encode { int32(1, 1); int32(2, 0) })
        frame(1, ProtoWriter.encode { string(1, "192.168.42.1"); int32(2, port) })
        frame(3, ProtoWriter.encode { string(1, "Simulated"); string(2, "x".repeat(12)); int32(4, 8) })
        return output.toByteArray()
    }

    @Test
    fun wirelessSetupToRealTcpSessionAndBack() = runBlocking {
        withTimeout(30_000) {
            val listening = CompletableDeferred<Int>()
            val runner = async(Dispatchers.IO) {
                TcpRunner(TcpRunner.Options(port = 0, acceptSeconds = 8, streamSeconds = 8, holdMillis = 250)) {}
                    .run { listening.complete(it) }.single()
            }
            val port = listening.await()
            val bluetooth = Radio(script(port))
            // Only the test network redirects the offered private address to a local simulated head unit.
            val tcp = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    assertEquals(InetSocketAddress("192.168.42.1", port), endpoint)
                    super.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), timeout)
                }
            }
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(bluetooth), ByteArrayOutputStream()) },
                join = { own(tcp) },
            )
            val phone = throwawayPhone("wireless")
            try {
                val stages = mutableListOf<WirelessStage>()
                val ready = attempt.connect(this) { stages.add(it) }
                assertEquals(listOf(WirelessStage.BLUETOOTH, WirelessStage.NEGOTIATING,
                    WirelessStage.WIFI, WirelessStage.TCP), stages)
                val link = LinkController(this, ready, { phone }, policy = ReconnectPolicy.NONE)
                var touches = 0
                val events = launch {
                    link.events.collect { event ->
                        if (event is CarEvent.KeyframeRequested) {
                            val session = checkNotNull(link.session.value)
                            val prefix = byteArrayOf(0, 0, 0, 1)
                            session.offerVideo(prefix + byteArrayOf(0x67, 0x42, 0, 31) + prefix + byteArrayOf(0x68, 1), true, false, 0)
                            session.offerVideo(prefix + byteArrayOf(0x65, 1, 2, 3), false, true, 1)
                        }
                        if (event is CarEvent.Touch) touches++
                    }
                }
                try {
                    link.accessoryAttached(permitted = true)
                    val end = link.state.first { it is LinkState.Ended } as LinkState.Ended
                    assertTrue(end.toString(), !end.diagnosis.code.failure)
                    val result = runner.await()
                    assertTrue(result.why, result.pass)
                    assertEquals(2, touches)
                    assertNotNull(link.timeline.at(Mark.WIRELESS_HANDOFF))
                    assertNull(link.timeline.at(Mark.USB_HANDOFF))
                    assertNull(link.timeline.cableToUsableHome())
                    assertNull(ready.open())
                } finally {
                    link.close()
                    events.cancelAndJoin()
                }
            } finally {
                attempt.close()
                phone.destroy()
            }
            assertTrue(tcp.isClosed)
            assertEquals(0L, bluetooth.closed.count)
        }
    }

    @Test
    fun aDroppedSessionGoesThroughAWholeNewSetupAndTheCarsGoodbyeEndsIt() = runBlocking {
        withTimeout(30_000) {
            java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { car ->
                val radios = ArrayList<Radio>()
                val sockets = ArrayList<Socket>()
                val timeouts = ArrayList<Long>()
                val cars = CoroutineScope(Dispatchers.IO + Job())
                val connection = WirelessConnection(cars) { timeout ->
                    timeouts += timeout
                    assertTrue("nothing of the last setup is left", radios.all { it.closed.count == 0L } && sockets.all { it.isClosed })
                    WirelessAttempt(
                        radio = { WirelessSetup(own(Radio(script(car.localPort)).also { radios += it }), ByteArrayOutputStream()) },
                        join = {
                            own(object : Socket() {
                                override fun connect(endpoint: SocketAddress, timeout: Int) =
                                    super.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), car.localPort), timeout)
                            }.also { sockets += it })
                        },
                        timeoutMillis = timeout,
                    )
                }
                val sims = kotlinx.coroutines.channels.Channel<SimulatedHeadUnit>(4)
                cars.launch {
                    while (true) {
                        val peer = runCatching { car.accept() }.getOrNull() ?: break // the test is over
                        val sim = SimulatedHeadUnit(StreamTransport.of(peer))
                        sim.start(cars)
                        sims.send(sim)
                    }
                }
                val phone = throwawayPhone("wireless reconnect")
                val link = LinkController(
                    this, connection.connect {}, { phone }, policy = ReconnectPolicy(backoffMillis = listOf(50)),
                )
                val events = launch { link.events.collect { } }
                link.accessoryAttached(permitted = true)
                val first = sims.receive()
                link.state.first { it is LinkState.Streaming && it.videoFocused }
                first.unplug()
                val second = sims.receive()
                link.state.first { it is LinkState.Streaming && it.videoFocused && it.attempt == 1 }
                assertEquals(listOf(SETUP_MILLIS, RECONNECT_MILLIS), timeouts)
                second.shutdownPolitely()
                val end = link.state.first { it is LinkState.Ended } as LinkState.Ended
                assertEquals(DiagnosisCode.HEAD_UNIT_ENDED, end.diagnosis.code)
                delay(300)
                assertEquals("no third setup", 2, radios.size)
                connection.close()
                assertTrue(radios.all { it.closed.count == 0L } && sockets.all { it.isClosed })
                link.close()
                events.cancelAndJoin()
                cars.cancel()
                phone.destroy()
            }
        }
    }

    @Test
    fun aPhoneThatCannotConnectFailsTheAttemptWithoutTouchingTheRadio() = runBlocking {
        var created = 0
        val connection = WirelessConnection(this, ready = { false }) {
            created++
            WirelessAttempt(radio = { throw IOException("off") }, join = { error("no offer") })
        }
        assertTrue(runCatching { connection.connect {} }.isFailure)
        val port = WirelessPort(null) { null }
        assertNull(port.reopen())
        assertEquals(1, created)
        connection.close()
        assertTrue("closed for good", runCatching { connection.connect {} }.isFailure)
    }

    @Test
    fun stopInterruptsBlockedNegotiation() = runBlocking {
        withTimeout(5_000) {
            val bluetooth = Radio(byteArrayOf())
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(bluetooth), ByteArrayOutputStream()) },
                join = { error("Never join without an offer") },
            )
            val job = launch { attempt.connect(this) {} }
            bluetooth.reading.await()
            job.cancelAndJoin()
            assertEquals(0L, bluetooth.closed.count)
            attempt.close()
        }
    }

    @Test
    fun stopWhileAndroidIsWaitingForApprovalClosesEverythingOnce() = runBlocking {
        withTimeout(5_000) {
            val radio = Radio(script(1234))
            val waiting = CompletableDeferred<Unit>()
            var releases = 0
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(radio), ByteArrayOutputStream()) },
                join = {
                    own(java.io.Closeable { releases++ })
                    waiting.complete(Unit)
                    awaitCancellation()
                },
            )
            val job = launch { attempt.connect(this@withTimeout) {} }
            waiting.await()
            job.cancelAndJoin()
            attempt.close()
            assertEquals(1, releases)
            assertNull(attempt.problem)
            assertEquals(0L, radio.closed.count)
        }
    }

    @Test
    fun stopDuringBlockedDialClosesTheBoundSocketAndRadio() = runBlocking {
        withTimeout(5_000) {
            val radio = Radio(script(1234))
            val dialing = CompletableDeferred<Unit>()
            val closed = CountDownLatch(1)
            val socket = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    assertEquals(8_000, timeout)
                    dialing.complete(Unit)
                    check(closed.await(4, TimeUnit.SECONDS))
                    throw IOException("closed")
                }
                override fun close() {
                    super.close()
                    closed.countDown()
                }
            }
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(radio), ByteArrayOutputStream()) },
                join = { own(socket) },
            )
            val job = launch { attempt.connect(this@withTimeout) {} }
            dialing.await()
            job.cancelAndJoin()
            assertTrue(socket.isClosed)
            assertNull(attempt.problem)
            assertEquals(0L, radio.closed.count)
        }
    }

    @Test
    fun deadlineUnblocksSilentRadioAndNeverJoins() = runBlocking {
        withTimeout(5_000) {
            val radio = Radio(byteArrayOf())
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(radio), ByteArrayOutputStream()) },
                join = { error("no offer") }, timeoutMillis = 250,
            )
            assertTrue(runCatching { attempt.connect(this) {} }.isFailure)
            assertEquals(WirelessProblem.TIMEOUT, attempt.problem)
            assertEquals(0L, radio.closed.count)
        }
    }

    @Test
    fun radioEofWhileJoiningCancelsTheApprovalNotTheNextAttempt() = runBlocking {
        withTimeout(5_000) {
            val radio = Radio(script(1234))
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(radio), ByteArrayOutputStream()) },
                join = {
                    val request = own(CarWifiJoin<Int> { error("not a network loss") })
                    request.await {
                        radio.close()
                        java.io.Closeable { }
                    }
                    error("cannot dial")
                },
            )
            assertTrue(runCatching { attempt.connect(this) {} }.isFailure)
            assertEquals(WirelessProblem.RADIO_LOST, attempt.problem)
            val late = Socket()
            assertTrue(runCatching { attempt.own(late) }.isFailure)
            assertTrue(late.isClosed)
        }
    }

    @Test
    fun losingBluetoothOnceTheSocketIsUpEndsNothing() = runBlocking {
        withTimeout(10_000) {
            java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { car ->
                val radio = Radio(script(car.localPort))
                val tcp = object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) =
                        super.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), car.localPort), timeout)
                }
                val serving = CoroutineScope(Dispatchers.IO + Job())
                val attempt = WirelessAttempt(
                    radio = { WirelessSetup(own(radio), ByteArrayOutputStream()) },
                    join = { own(tcp) },
                )
                val link = checkNotNull(attempt.connect(serving) {}.open())
                radio.close() // the car hangs up Bluetooth, as some do once Wi-Fi carries the session
                serving.coroutineContext[Job]!!.children.forEach { it.join() }
                assertNull(attempt.problem)
                car.accept().use { peer ->
                    withContext(Dispatchers.IO) { peer.getOutputStream().write(byteArrayOf(1, 2, 3)) }
                    assertEquals(3, link.read().size)
                }
                attempt.close()
                assertTrue(tcp.isClosed)
            }
        }
    }

    @Test
    fun theObstacleNamedIsTheOneToPutRightFirst() {
        assertEquals(WirelessProblem.PERMISSION, obstacle(permitted = false, bluetoothOn = false, wifiOn = false))
        assertEquals(WirelessProblem.BLUETOOTH_OFF, obstacle(permitted = true, bluetoothOn = false, wifiOn = false))
        assertEquals(WirelessProblem.WIFI_OFF, obstacle(permitted = true, bluetoothOn = true, wifiOn = false))
        assertNull(obstacle(permitted = true, bluetoothOn = true, wifiOn = true))
    }

    @Test
    fun failureToJoinDoesNotLeakTheBluetoothReader() = runBlocking {
        withTimeout(5_000) {
            val bluetooth = Radio(script(1234))
            val attempt = WirelessAttempt(
                radio = { WirelessSetup(own(bluetooth), ByteArrayOutputStream()) },
                join = { throw IOException("Declined") },
            )
            var stage = WirelessStage.IDLE
            val failure = runCatching { attempt.connect(this) { stage = it } }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(WirelessStage.WIFI, stage)
            assertEquals(0L, bluetooth.closed.count)
        }
    }
}
