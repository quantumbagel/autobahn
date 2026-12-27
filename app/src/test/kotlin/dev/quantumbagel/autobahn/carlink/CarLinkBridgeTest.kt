// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.vehicle.policy.LinkState as VehicleLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkBridgeTest {
    private val nothing = SurfacePhase.NONE
    private val picture = SurfacePhase.SHOWING

    /** The surface phase given is for [generation] unless [surfaceGeneration] says otherwise. */
    private fun state(
        link: LinkState,
        generation: Int = 1,
        surface: SurfacePhase = picture,
        surfaceGeneration: Int = generation,
        identity: HeadUnitIdentity? = null,
    ) = ProjectionState(
        link = link,
        generation = generation,
        surface = SurfaceStatus(surfaceGeneration, surface, 1),
        carIdentity = identity,
    )

    @Test
    fun projectionStatesReduceToConnectedLostOrNone() {
        fun phase(s: ProjectionState) = CarLinkSnapshot.of(s).phase
        assertEquals(CarLinkPhase.NONE, phase(state(LinkState.Idle, 0, nothing)))
        assertEquals(CarLinkPhase.NONE, phase(state(LinkState.WaitingForAccessory, 0, nothing)))
        assertEquals(CarLinkPhase.CONNECTED, phase(state(LinkState.Connecting(SessionStage.HANDSHAKE), 1, nothing)))
        assertEquals(CarLinkPhase.CONNECTED, phase(state(LinkState.Streaming(videoFocused = true))))
        assertEquals(CarLinkPhase.LOST, phase(state(LinkState.Stopping())))
        assertEquals(
            CarLinkPhase.LOST,
            phase(state(LinkState.Reconnecting(1, 500, Diagnosis(DiagnosisCode.HEAD_UNIT_SILENT)))),
        )
        val ended = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED))
        assertEquals("ended, picture still up", CarLinkPhase.LOST, phase(state(ended, 1, picture)))
        assertEquals("ended, teardown running", CarLinkPhase.LOST, phase(state(ended, 1, SurfacePhase.RELEASING)))
        assertEquals("ended, RELEASED", CarLinkPhase.NONE, phase(state(ended, 1, SurfacePhase.RELEASED)))
        // Only :car's RELEASED for this session counts: the previous session's RELEASED does not.
        assertEquals(CarLinkPhase.LOST, phase(state(ended, 2, SurfacePhase.RELEASED, surfaceGeneration = 1)))
        // Ended with no surface report at all is not taken as released either.
        assertEquals(CarLinkPhase.LOST, phase(state(ended, 1, nothing)))
        // Waiting for the next car while the old picture is still being torn down: not off-trip yet.
        assertEquals(CarLinkPhase.LOST, phase(state(LinkState.WaitingForAccessory, 1, SurfacePhase.RELEASING)))
        assertEquals(CarLinkPhase.NONE, phase(state(LinkState.WaitingForAccessory, 1, SurfacePhase.RELEASED)))
        // The first opening is not a trip yet; a reopening during a reconnect is, even after the
        // dropped session's surface was released.
        assertEquals(CarLinkPhase.NONE, phase(state(LinkState.Opening(), 0, nothing)))
        assertEquals(CarLinkPhase.LOST, phase(state(LinkState.Opening(attempt = 1), 1, SurfacePhase.RELEASED)))
        assertEquals(CarLinkPhase.LOST, phase(state(LinkState.Opening(attempt = 1), 1, nothing)))
    }

    @Test
    fun oneCarKeyForTheMonitorAndThePreferencesForgottenOnRelease() {
        val f = HomeFixtureless()
        val bridge = CarLinkBridge({ f.monitor }, f.clock)
        val acme = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 1, identity = acme)))
        assertEquals("acme/roadster/2026", f.monitor.car)
        val picture = dev.quantumbagel.autobahn.core.geometry.DisplayProfile("car", 800, 480, 160)
        // The same one key for per-car preferences; earlier builds used :car's carKey() there.
        assertEquals("acme/roadster/2026", CarKeysFor.preferences(acme, picture))
        assertEquals("car:make=acme;model=roadster;year=2026", CarKeysFor.legacy(acme))
        assertEquals("picture:800x480@160", CarKeysFor.preferences(null, picture))
        val ended = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED))
        bridge.onState(CarLinkSnapshot.of(state(ended, 1, SurfacePhase.RELEASED)))
        assertEquals(null, f.monitor.car)

        // A head unit that names only itself gets :vehicle's partial key; one that says nothing is not identified.
        val fake = HeadUnitIdentity(headUnitMake = "Fake", headUnitModel = "Bench")
        assertEquals("partial:hu-make=fake;hu-model=bench", CarKeysFor.vehicle(fake))
        assertEquals(CarKeysFor.vehicle(fake), CarKeysFor.preferences(fake, picture))
        assertEquals("car:hu-make=fake;hu-model=bench", CarKeysFor.legacy(fake))
        assertEquals(null, CarKeysFor.vehicle(null))
        assertEquals(null, CarKeysFor.legacy(HeadUnitIdentity()))
    }

    @Test
    fun livenessReachesTheMonitorThrottledAndOnlyWhileTheLinkIsUp() {
        val f = HomeFixtureless()
        val bridge = CarLinkBridge({ f.monitor }, f.clock)
        bridge.onHeardAt(f.clock.nowMs()) // no session: ignored
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 1)))
        bridge.onSensors(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), f.clock.nowMs())
        repeat(20) {
            f.clock.advance(100)
            bridge.onHeardAt(f.clock.nowMs())
        }
        // 2 s of liveness at 10 per second, reported at most every 0.5 s: the Park report is held past its window.
        f.clock.advance(100)
        bridge.onHeardAt(f.clock.nowMs())
        assertTrue(f.monitor.recheck().gear.held)
    }

    @Test
    fun withACarConnectedParkMustBeVerifiedAndOnlyAReleasedSurfaceIsOffTripWhileEditingStaysOpen() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val events = mutableListOf<String>()
        val bridge = CarLinkBridge({ f.localMonitor }, f.vehicleClock, object : CarLinkListener {
            override fun onConnected(generation: Int) {
                events += "connected $generation"
            }

            override fun onDisconnected() {
                events += "disconnected"
            }

            override fun onReconnected() {
                events += "reconnected"
            }

            override fun onReleased() {
                events += "released"
            }
        })

        fun tryEdit(): Boolean {
            f.send(ShellIntent.ExitEdit, ShellIntent.EnterEdit)
            runCurrent()
            return f.state.editing
        }

        fun restricted(): Boolean = f.localMonitor.recheck().decision.restricted

        // No car: off-trip.
        assertEquals(DrivingDecision.OffTrip, f.localMonitor.recheck().decision)
        assertTrue(tryEdit())

        // Connect: nothing proves Park, which Home reports; edit mode stays open and an edit goes through.
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Connecting(SessionStage.DISCOVERY), 1, nothing)))
        runCurrent()
        val id = bridge.current!!.sessionId
        assertEquals(VehicleLink.Connected(id), f.localMonitor.linkState)
        assertTrue(restricted())
        assertTrue(f.state.drive.restricted)
        assertTrue(f.state.editing)
        assertTrue(tryEdit())
        f.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty))
        runCurrent()
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
        assertEquals(PaneContent.Empty, f.state.document!!.layout.content(PaneId("p1")))

        // The head unit reports Park: verified.
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(videoFocused = true))))
        bridge.onSensors(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), f.vehicleClock.nowMs())
        runCurrent()
        assertTrue(f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertFalse(f.state.drive.restricted)

        // The link drops while the car surface is still up: unknown, even with Park the last thing seen.
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Stopping())))
        runCurrent()
        assertEquals(VehicleLink.Lost(id), f.localMonitor.linkState)
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), f.localMonitor.recheck().decision)
        assertTrue(f.state.editing)
        assertTrue(tryEdit())

        // Ended, but the picture has not been torn down yet: still not off-trip.
        val ended = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED))
        bridge.onState(CarLinkSnapshot.of(state(ended, 1, picture)))
        runCurrent()
        assertTrue(restricted())
        bridge.onState(CarLinkSnapshot.of(state(ended, 1, SurfacePhase.RELEASING)))
        runCurrent()
        assertTrue(restricted())

        // Ended and :car says RELEASED: off-trip.
        bridge.onState(CarLinkSnapshot.of(state(ended, 1, SurfacePhase.RELEASED)))
        runCurrent()
        assertEquals(VehicleLink.NoCar, f.localMonitor.linkState)
        assertEquals(DrivingDecision.OffTrip, f.localMonitor.recheck().decision)
        assertFalse(f.state.drive.restricted)
        assertTrue(tryEdit())
        assertEquals(listOf("connected 1", "disconnected", "released"), events)
    }

    @Test
    fun aNewSessionStartsWithoutTheOldSessionsReadings() {
        val f = HomeFixtureless()
        val bridge = CarLinkBridge({ f.monitor }, f.clock)
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 1)))
        bridge.onSensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), f.clock.nowMs())
        assertTrue(f.monitor.recheck().decision is DrivingDecision.VerifiedPark)
        val first = bridge.current!!.sessionId

        // A reconnect is a new generation: the Park reading from session 1 is no evidence for session 2.
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 2)))
        val second = bridge.current!!.sessionId
        assertTrue(first != second)
        assertEquals(VehicleLink.Connected(second), f.monitor.linkState)
        assertTrue(f.monitor.recheck().decision.restricted)
    }

    @Test
    fun theSameSessionComingBackKeepsItsIdAndSaysReconnected() {
        val f = HomeFixtureless()
        val events = mutableListOf<String>()
        val bridge = CarLinkBridge({ f.monitor }, f.clock, object : CarLinkListener {
            override fun onDisconnected() {
                events += "down"
            }

            override fun onReconnected() {
                events += "up again"
            }
        })
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 3)))
        val id = bridge.current!!.sessionId
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Stopping(), 3)))
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 3)))
        assertEquals(VehicleLink.Connected(id), f.monitor.linkState)
        assertEquals(listOf("down", "up again"), events)
    }

    @Test
    fun benchReadingsAreTrustedButMarkedSimulated() {
        val f = HomeFixtureless()
        val bridge = CarLinkBridge({ f.monitor }, f.clock)
        bridge.onState(CarLinkSnapshot.of(state(LinkState.Streaming(true), 1)), simulated = true)
        bridge.onSensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), f.clock.nowMs())
        val reading = f.monitor.view().signals.reading(dev.quantumbagel.autobahn.vehicle.signals.Signals.GEAR)
        assertTrue(reading.source!!.trusted)
        assertTrue(reading.source!!.simulated)
        assertTrue(f.monitor.recheck().decision is DrivingDecision.VerifiedPark)
        val id = f.monitor.linkState.sessionId!!
        assertTrue(id, id.startsWith("bench-") && id.endsWith("-g1"))
    }

    /** A bare monitor on a manual clock, for tests that do not need Home. */
    private class HomeFixtureless {
        val clock = dev.quantumbagel.autobahn.vehicle.time.ManualClock(0)
        val monitor = dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor(
            dev.quantumbagel.autobahn.vehicle.signals.SignalStore(
                dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry.standard(), clock,
            ),
            clock,
        )
    }
}
