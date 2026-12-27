// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.VersionResponse
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.MessageIo
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.link.wire.RawMessage
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The version exchange. Every recorded session of the earlier project's car carried 4.1 in the head unit's version
 * request, and the bench 1.7; the phone echoes what it is asked with status 0 for the majors head units are known to
 * send (1 to 4), and refuses anything else with 0xFFFF and L04.
 */
class VersionNegotiationTest {
    private fun acceptedAndStreams(major: Int, minor: Int) = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(protocolMajor = major, protocolMinor = minor))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        val ready = withTimeoutOrNull(30_000) { rig.awaitStreaming() }
        assertNotNull("$major.$minor did not stream: ${rig.session.state.value}", ready)
        val r = rig.sim.record()
        assertEquals("status for $major.$minor", VersionResponse.STATUS_MATCH, r.phoneVersionStatus)
        assertEquals("the requested version is echoed", "$major.$minor", r.phoneVersion)
        assertTrue("the handshake ran", r.handshakeDone)
        rig.session.stop()
    }

    @Test
    fun a41RequestIsAnsweredWith41AndTheSessionStreams() = acceptedAndStreams(4, 1)

    @Test
    fun theBenchs17IsStillAccepted() = acceptedAndStreams(1, 7)

    @Test
    fun majorsBetweenTheKnownOnesAreAccepted() = acceptedAndStreams(2, 0)

    private fun refused(major: Int, minor: Int) = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(protocolMajor = major, protocolMinor = minor))
        rig.start()
        val d = withTimeout(30_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.VERSION_MISMATCH, d.code)
        assertEquals(SessionStage.AWAITING_VERSION, d.stage)
        assertTrue(d.detail.orEmpty(), d.detail.orEmpty().contains("$major.$minor"))
        assertEquals(VersionResponse.STATUS_MISMATCH, rig.sim.record().phoneVersionStatus)
    }

    @Test
    fun majorZeroIsRefused() = refused(0, 0)

    @Test
    fun aGarbageVersionIsRefused() = refused(0x4141, 0x4141)

    @Test
    fun aMajorBeyondTheKnownRangeIsRefused() = refused(5, 0)

    @Test
    fun aTruncatedVersionRequestIsAProtocolErrorNotASilentWait() = runTest {
        val link = MemoryLink.pair()
        val session = CarSession(link.phone, TestIds.phone, clock = MonotonicClock { testScheduler.currentTime })
        session.start(backgroundScope)
        MessageIo(link.headUnit).send(RawMessage(0, ControlId.VERSION_REQUEST, byteArrayOf(0, 4)), encrypt = false)
        val d = withTimeout(30_000) { session.result.await() }
        assertEquals(DiagnosisCode.PROTOCOL_ERROR, d.code)
        assertEquals(SessionStage.AWAITING_VERSION, d.stage)
        assertTrue("well before the 10 s version wait: $d", testScheduler.currentTime < 1_000)
    }
}
