// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dropped link or silence must never unlock a car UI that is still visible. */
class SessionSafetyTest {

    @Test
    fun disconnectMidDriveStaysRestrictedUntilTheSurfaceIsExplicitlyReleased() = runTest {
        val session = ReplaySession(fixture("disconnect-mid-drive"))

        session.runTo("dropped")
        assertEquals(LinkState.Lost("s1"), session.monitor.linkState)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), session.monitor.decision.value)

        session.runTo("silent")
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), session.monitor.decision.value)
        assertTrue(session.monitor.decision.value.restricted)

        session.runTo("a-minute-later")
        assertEquals(LinkState.Lost("s1"), session.monitor.linkState)
        assertTrue("a minute of silence is not a release", session.monitor.decision.value.restricted)
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), session.monitor.decision.value)

        session.runTo("released")
        assertEquals(LinkState.NoCar, session.monitor.linkState)
        assertEquals(DrivingDecision.OffTrip, session.monitor.decision.value)
        assertFalse(session.monitor.decision.value.restricted)
    }

    @Test
    fun stalenessMidDriveStaysRestricted() {
        val rig = Rig().also { it.connect() }
        rig.gear(GearPosition.DRIVE)
        rig.speed(60.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.decision())

        rig.advance(10_000)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), rig.decision())
        assertTrue(rig.decision().restricted)
        assertEquals(DecisionCode.UNKNOWN_NO_FRESH_DATA, rig.decision().code)
    }

    @Test
    fun silenceAloneNeverEndsASession() {
        val rig = Rig().also { it.connect() }
        rig.advance(24 * 3_600_000L)
        assertEquals(LinkState.Connected("s1"), rig.monitor.linkState)
        assertTrue(rig.decision().restricted)
    }

    @Test
    fun aDropWhileParkedAlsoStopsCountingAsPark() {
        val rig = Rig().also { it.connect() }
        rig.gear(GearPosition.PARK)
        assertFalse(rig.decision().restricted)
        rig.link(LinkEvent.LinkDown("s1"))
        assertEquals(
            "a still-fresh Park sample is not enough once the link is gone",
            DrivingDecision.Unknown(UnknownCause.LINK_LOST),
            rig.decision()
        )
    }

    @Test
    fun aDropWhileMovingStillSaysDrivingWhileTheEvidenceIsFresh() {
        val rig = Rig().also { it.connect() }
        rig.speed(40.0)
        rig.link(LinkEvent.LinkDown("s1"))
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.decision())
    }

    @Test
    fun reconnectingNeedsNewEvidenceBeforeAnythingIsUnlocked() {
        val rig = Rig().also { it.connect("s1") }
        rig.gear(GearPosition.PARK)
        rig.link(LinkEvent.LinkDown("s1"))
        rig.link(LinkEvent.LinkUp("s2"))
        assertEquals(LinkState.Connected("s2"), rig.monitor.linkState)
        // The old Park sample was well within its 2 s, but it belongs to another session and is dropped.
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), rig.decision())
        rig.gear(GearPosition.PARK)
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
    }

    @Test
    fun theLinkStateTransitionsOnlyAsDocumented() {
        val none = LinkState.NoCar
        // NoCar
        assertEquals(LinkState.Connected("a"), none.after(LinkEvent.LinkUp("a")))
        assertEquals(none, none.after(LinkEvent.LinkDown("a")))
        assertEquals(none, none.after(LinkEvent.SurfaceReleased("a")))
        // Connected
        val up = LinkState.Connected("a")
        assertEquals(up, up.after(LinkEvent.LinkUp("a")))
        assertEquals(LinkState.Connected("b"), up.after(LinkEvent.LinkUp("b")))
        assertEquals(LinkState.Lost("a"), up.after(LinkEvent.LinkDown("a")))
        assertEquals("another session's drop is not ours", up, up.after(LinkEvent.LinkDown("b")))
        assertEquals(LinkState.NoCar, up.after(LinkEvent.SurfaceReleased("a")))
        assertEquals(up, up.after(LinkEvent.SurfaceReleased("b")))
        // Lost
        val lost = LinkState.Lost("a")
        assertEquals(LinkState.Connected("a"), lost.after(LinkEvent.LinkUp("a")))
        assertEquals(LinkState.Connected("b"), lost.after(LinkEvent.LinkUp("b")))
        assertEquals(lost, lost.after(LinkEvent.LinkDown("a")))
        assertEquals(LinkState.NoCar, lost.after(LinkEvent.SurfaceReleased("a")))
        assertEquals(lost, lost.after(LinkEvent.SurfaceReleased("b")))
    }

    @Test
    fun noEventSequenceReachesNoCarWithoutASurfaceRelease() {
        val events = listOf(
            LinkEvent.LinkUp("a"), LinkEvent.LinkDown("a"), LinkEvent.LinkUp("b"), LinkEvent.LinkDown("b"),
            LinkEvent.LinkDown("a"), LinkEvent.LinkUp("a"),
        )
        var state: LinkState = LinkState.NoCar
        events.forEach {
            state = state.after(it)
            assertTrue("after $it: $state", state != LinkState.NoCar)
        }
    }
}
