// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate `:windows` asks at every event forwarded into a hosted app. It lets input through in every driving state
 * (decided 2026-12-23), while the monitor behind it still says whether Park is verified.
 */
class InteractionGateTest {
    private val clock = ManualClock(0)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val gate = AppInteractionGate { monitor }

    @Test
    fun allowedInEveryDrivingStateWhileOnlyOffTripAndVerifiedParkAreUnrestrictedAndHomeStartsClosed() {
        assertEquals(DrivingDecision.OffTrip, monitor.view().decision)
        assertTrue("no car: the phone's own panes take touches", gate.allowed())
        monitor.onLink(LinkEvent.LinkUp("s"))
        assertTrue("connected, nothing proves Park", monitor.view().decision.restricted)
        assertTrue(gate.allowed())
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.PARK), SignalSource.headUnit(), 0))
        assertTrue(monitor.view().decision is DrivingDecision.VerifiedPark)
        assertTrue(gate.allowed())
        monitor.onLink(LinkEvent.LinkDown("s"))
        assertEquals("a drop is never Park", DrivingDecision.Unknown(UnknownCause.LINK_LOST), monitor.view().decision)
        assertTrue(gate.allowed())
        assertFalse("nothing is allowed before the first decision", HomeUiState(DisplayProfiles.TABLET).appInteraction)
    }

    @Test
    fun aParkThatWentStaleSinceTheLastTickIsSeenWithoutWaitingForTheTickerAndStopsNoInput() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.PARK), SignalSource.headUnit(), 0))
        assertTrue(monitor.decision.value is DrivingDecision.VerifiedPark)
        // No refresh has run since (the worker that ticks is busy): the published decision still says Park.
        clock.advance(2_500)
        assertTrue(monitor.decision.value is DrivingDecision.VerifiedPark)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), monitor.view().decision)
        assertTrue(gate.allowed())
        // Neither published anything: asking changes nobody's state.
        assertTrue(monitor.decision.value is DrivingDecision.VerifiedPark)
    }
}
