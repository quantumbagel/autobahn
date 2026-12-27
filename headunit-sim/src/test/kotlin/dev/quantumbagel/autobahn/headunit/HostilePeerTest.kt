// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.PingRequest
import dev.quantumbagel.autobahn.link.message.VersionRequest
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.QueueLimits
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.link.wire.Frame
import dev.quantumbagel.autobahn.link.wire.FrameFlags
import dev.quantumbagel.autobahn.link.wire.Fragmenter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * A head unit (or USB accessory) that does not follow the protocol, through the real session: it can make the session
 * end, with a typed diagnosis, but not make it hold more than the caps.
 */
class HostilePeerTest {
    private fun TestScope.session(link: MemoryLink, config: SessionConfig = SessionConfig()) =
        CarSession(link.phone, TestIds.phone, config, MonotonicClock { testScheduler.currentTime })

    private fun ping(i: Long) = Fragmenter.frames(PingRequest(i).on(0)).single().encode()

    @Test
    fun aFloodBeforeAuthenticationEndsTheSessionAtTheCap() = runTest {
        val link = MemoryLink.pair()
        repeat(10_000) { link.headUnit.writeFrame(ping(it.toLong())) }
        val s = session(link)
        s.start(backgroundScope)
        val d = withTimeout(60_000) { s.result.await() }
        assertEquals(DiagnosisCode.PROTOCOL_ERROR, d.code)
        assertTrue(d.detail.orEmpty(), d.detail.orEmpty().contains("messages before authentication"))
        val cap = QueueLimits().messagesBeforeAuth
        assertTrue("read ${s.messagesReceived.value}", s.messagesReceived.value <= cap)
        assertTrue("answered ${link.toHeadUnit.framesWritten}", link.toHeadUnit.framesWritten <= cap)
    }

    @Test
    fun bytesBeforeAuthenticationAreCapped() = runTest {
        val link = MemoryLink.pair()
        val big = ByteArray(16_000)
        repeat(40) {
            link.headUnit.writeFrame(
                Frame(
                    0,
                    FrameFlags.SINGLE,
                    null,
                    byteArrayOf(0x7f, 0x7f) + big
                ).encode()
            )
        }
        val s = session(link)
        s.start(backgroundScope)
        val d = withTimeout(60_000) { s.result.await() }
        assertEquals(DiagnosisCode.PROTOCOL_ERROR, d.code)
        assertTrue(d.detail.orEmpty(), d.detail.orEmpty().contains("bytes before authentication"))
    }

    @Test
    fun emptyFragmentsEndTheSessionInsteadOfAccumulating() = runTest {
        val link = MemoryLink.pair()
        link.headUnit.writeFrame(Frame(0, FrameFlags.FIRST, 1000, ByteArray(10)).encode())
        repeat(100_000) { link.headUnit.writeFrame(Frame(0, 0, null, ByteArray(0)).encode()) }
        val s = session(link)
        s.start(backgroundScope)
        val d = withTimeout(60_000) { s.result.await() }
        assertEquals(DiagnosisCode.PROTOCOL_ERROR, d.code)
        assertTrue(d.detail.orEmpty(), d.detail.orEmpty().contains("empty fragment"))
    }

    @Test
    fun randomStreamsAlwaysEndTyped() = runTest {
        val rnd = Random(20261219)
        val seen = HashMap<DiagnosisCode, Int>()
        repeat(150) { trial ->
            val link = MemoryLink.pair()
            if (trial % 2 == 0) link.headUnit.writeFrame(
                Fragmenter.frames(VersionRequest(1, 7).on(0)).single().encode()
            )
            repeat(1 + rnd.nextInt(200)) {
                if (rnd.nextBoolean()) {
                    link.headUnit.writeFrame(ByteArray(1 + rnd.nextInt(600)).also(rnd::nextBytes))
                } else {
                    val n = rnd.nextInt(300)
                    val flags = rnd.nextInt(16)
                    val fragmentedFirst = flags and FrameFlags.FIRST != 0 && flags and FrameFlags.LAST == 0
                    val total = if (fragmentedFirst) rnd.nextInt(5_000_000) else null
                    link.headUnit.writeFrame(
                        Frame(
                            rnd.nextInt(8),
                            flags,
                            total,
                            ByteArray(n).also(rnd::nextBytes)
                        ).encode()
                    )
                }
            }
            if (rnd.nextBoolean()) link.cutCable()
            val s = session(
                link,
                SessionConfig(timeouts = SessionTimeouts(versionRequest = 2_000, negotiationStep = 2_000))
            )
            val job = s.start(backgroundScope)
            val d = withTimeout(60_000) { s.result.await() }
            seen.merge(d.code, 1, Int::plus)
            assertTrue(
                "trial $trial read ${s.messagesReceived.value}",
                s.messagesReceived.value <= QueueLimits().messagesBeforeAuth
            )
            job.cancel()
        }
        // Garbage ends as a protocol error, a stall or (after a cut cable) a detach; never as a session that runs on.
        val expected = setOf(
            DiagnosisCode.PROTOCOL_ERROR, DiagnosisCode.NO_VERSION_REQUEST, DiagnosisCode.NEGOTIATION_STALLED,
            DiagnosisCode.IDENTITY_REJECTED, DiagnosisCode.VERSION_MISMATCH, DiagnosisCode.DETACHED,
            DiagnosisCode.TRANSPORT_FAILURE,
        )
        assertTrue("$seen", expected.containsAll(seen.keys))
        assertTrue("$seen", (seen[DiagnosisCode.PROTOCOL_ERROR] ?: 0) > 0)
    }

    @Test
    fun anAppThatStopsCollectingEventsCapsTheBacklog() = runTest {
        val rig = Rig(this, config = SessionConfig(queues = QueueLimits(pendingEvents = 100)))
        rig.simJob = rig.sim.start(backgroundScope)
        rig.sessionJob = rig.session.start(backgroundScope)
        withTimeout(60_000) { rig.session.state.first { it is LinkState.Streaming } }
        repeat(300) { rig.sim.tapTouch(100, 100, holdMillis = 1) }
        withTimeout(60_000) { rig.session.ignored.first { it.eventsDropped > 0 } }
        assertFalse("still running", rig.session.result.isCompleted)
        rig.sim.shutdownPolitely()
        withTimeout(60_000) { rig.session.result.await() }
        val delivered = rig.session.events.toList()
        assertTrue("${delivered.size} delivered", delivered.size <= 101)
        assertTrue(delivered.last() is CarEvent.Ended)
        assertEquals(DiagnosisCode.HEAD_UNIT_ENDED, (delivered.last() as CarEvent.Ended).diagnosis.code)
        assertTrue(rig.session.ignored.value.eventsDropped >= 600 - 100)
    }
}
