// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.transport.StreamTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.Collections

/** Real sockets and real time, so every wait is bounded. */
class TcpRunnerTest {
    @Test
    fun aJvmPhoneConnectsTwiceOverLoopbackAndTheRunnerSaysPass() = runBlocking {
        withTimeout(30_000) {
            val lines = Collections.synchronizedList(ArrayList<String>())
            val port = CompletableDeferred<Int>()
            val options =
                TcpRunner.Options(port = 0, connections = 2, acceptSeconds = 10, streamSeconds = 10, holdMillis = 300)
            val runner = async(Dispatchers.IO) { TcpRunner(options) { lines += it }.run { port.complete(it) } }
            val p = port.await()
            for (n in 1..2) {
                val socket = withContext(Dispatchers.IO) { Socket(InetAddress.getLoopbackAddress(), p) }
                val session = CarSession(StreamTransport.of(socket), TestIds.phone, generation = n)
                val scope = CoroutineScope(coroutineContext + Dispatchers.Default)
                var touches = 0
                val app = scope.launch {
                    session.events.collect { e ->
                        if (e is CarEvent.KeyframeRequested) {
                            session.offerVideo(SyntheticEncoder.config(), true, false, 0)
                            session.offerVideo(SyntheticEncoder.frame("home", true), false, true, 1)
                        }
                        if (e is CarEvent.Touch) touches++
                    }
                }
                session.start(scope)
                val d = session.result.await()
                assertEquals("connection $n: $d", DiagnosisCode.HEAD_UNIT_ENDED, d.code)
                assertEquals("the runner's tap arrived as down and up", 2, touches)
                app.join()
                assertTrue(socket.isClosed)
            }
            val results = runner.await()
            assertEquals(2, results.size)
            assertTrue(results.joinToString { it.why }, results.all { it.pass })
            assertTrue(lines.first().contains("127.0.0.1"))
            assertTrue(lines.first().contains("says nothing about a real car"))
            assertTrue(lines.last(), lines.last().contains("RESULT: PASS"))
        }
    }

    @Test
    fun noPhoneMeansFail() = runBlocking {
        withTimeout(10_000) {
            val lines = Collections.synchronizedList(ArrayList<String>())
            val results = withContext(Dispatchers.IO) {
                TcpRunner(
                    TcpRunner.Options(port = 0, acceptSeconds = 1),
                    { lines += it }).run()
            }
            assertFalse(results.single().pass)
            assertTrue(lines.last().contains("RESULT: FAIL"))
        }
    }

    @Test
    fun optionsParse() {
        val o = TcpRunner.parse(
            listOf(
                "--port",
                "6000",
                "--profile",
                "compact",
                "--connections",
                "3",
                "--silent-from",
                "auth",
                "--reject-identity",
                "tls",
                "--no-ack",
                "--no-tap"
            )
        )
        assertEquals(6000, o.port)
        assertEquals(HeadUnitProfile.COMPACT, o.profile)
        assertEquals(3, o.connections)
        assertEquals(SimStage.AUTH, o.faults.silentFrom)
        assertEquals(IdentityRejection.TLS_ALERT, o.faults.rejectIdentity)
        assertFalse(o.faults.acknowledge)
        assertFalse(o.tap)
        try {
            TcpRunner.parse(listOf("--bogus"))
            throw AssertionError("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    }
}
