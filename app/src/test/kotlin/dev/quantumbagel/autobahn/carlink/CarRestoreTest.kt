// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.changedFrom
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A car's own screen comes back at connect, once per session and whatever the car is doing: a screen with an app pane does not
 * wait for verified Park. It is never overwritten with the phone's, only with what the person picks while the car is connected.
 */
class CarRestoreTest {
    private val acme = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")
    private val music = "com.example.music"

    private class Rig(val scope: TestScope, val f: HomeFixture) {
        val projection = MutableStateFlow(ProjectionState())
        val sensors = MutableSharedFlow<TimedSensorBatch>(extraBufferCapacity = 16)
        val coordinator = CarCoordinator(
            scope = scope.backgroundScope,
            sources = MutableStateFlow(
                CarSource(
                    "test",
                    projection,
                    sensors,
                    MutableStateFlow(null),
                    simulated = false
                )
            ),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            home = f.controller.carState,
            send = f.controller::onIntent,
            refreshMs = 60_000,
        ).also { it.start() }

        fun release() {
            val generation = projection.value.generation
            projection.value = ProjectionState(generation = generation, surface = SurfaceStatus(generation, SurfacePhase.RELEASED, 2))
            coordinator.onCarProfile(null)
            scope.runCurrent()
        }

        fun connect(identity: HeadUnitIdentity) {
            val generation = projection.value.generation + 1
            projection.value = ProjectionState(
                link = LinkState.Streaming(true), generation = generation,
                surface = SurfaceStatus(generation, SurfacePhase.SHOWING, 1), carIdentity = identity,
            )
            coordinator.onCarProfile(DisplayProfiles.WIDE_CAR)
            scope.runCurrent()
        }

        fun car(speedE3: Int, gear: Int) {
            f.vehicleClock.advance(250)
            sensors.tryEmit(
                TimedSensorBatch(
                    SensorBatch(speedE3 = listOf(speedE3), gear = listOf(gear)),
                    f.vehicleClock.nowMs()
                )
            )
            scope.runCurrent()
        }
    }

    /** "Apps" (an app running in a pane) and "Work" (tiles only) are saved; "Work" is on the phone; the car was left with "Apps". */
    private fun TestScope.rig(): Rig {
        val f = HomeFixture(this, appWindowsOn = true)
        f.controller.start()
        runCurrent()
        f.send(
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(music, HostingMode.EMBEDDED, "Music")),
            EditIntent.SaveAs("Apps")
        )
        runCurrent()
        // The first time a car starts with what the phone shows.
        val rig = Rig(this, f)
        rig.connect(acme)
        rig.release()
        f.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty), EditIntent.SaveAs("Work"))
        runCurrent()
        assertEquals("Work", f.state.document!!.activeScreen)
        return rig
    }

    @Test
    fun connectingWhileDrivingRestoresTheCarsAppScreenOnceAndKeepsItsMemory() = runTest {
        val r = rig()
        r.connect(acme)
        r.car(speedE3 = 14_000, gear = SensorBatch.GEAR_DRIVE) // driving
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.Driving)
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        assertTrue(r.f.onCar.notice?.kind != NoticeKind.REJECTED_DRIVING)
        val revision = r.f.onCar.document!!.revision
        repeat(8) { r.car(speedE3 = 14_000, gear = SensorBatch.GEAR_DRIVE) }

        // A stop at a light, then verified Park: the restore is over, nothing is submitted again.
        r.car(speedE3 = 0, gear = SensorBatch.GEAR_DRIVE)
        assertTrue(r.f.localMonitor.recheck().decision.restricted)
        r.car(speedE3 = 0, gear = SensorBatch.GEAR_PARK)
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        assertEquals("not submitted again", revision, r.f.onCar.document!!.revision)
        r.release()
        r.connect(acme)
        assertEquals("the phone shows another, and the car keeps its own", "Apps", r.f.onCar.document!!.activeScreen)
    }

    @Test
    fun onARealSourceManualEditsGoThroughWhileDrivingOnTheRestoredScreen() = runTest {
        val r = rig()
        r.connect(acme)
        r.car(speedE3 = 14_000, gear = SensorBatch.GEAR_DRIVE)
        assertTrue(r.f.localMonitor.decision.value is DrivingDecision.Driving)
        assertTrue(r.f.state.drive.restricted)
        assertEquals(false, r.f.state.drive.homeRestricted)
        assertTrue(r.f.interactions.allowed())
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        r.f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty)))
        runCurrent()
        assertEquals(PaneContent.Empty, r.f.onCar.document!!.layout.content(PaneId("p1")))
        assertEquals(NoticeKind.CHANGED, r.f.onCar.notice!!.kind)
    }

    @Test
    fun connectingRestoresTheAppScreenBeforeAnyParkReport() = runTest {
        val r = rig()
        r.connect(acme)
        // Nothing is parked at connect, by design, and the app screen does not wait for the first Park report.
        assertTrue(r.f.localMonitor.recheck().decision.restricted)
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        val revision = r.f.onCar.document!!.revision
        r.car(speedE3 = 0, gear = SensorBatch.GEAR_PARK)
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertEquals(revision, r.f.onCar.document!!.revision)
    }

    @Test
    fun aScreenOfGlanceableTilesIsRestoredAtConnectEvenWhileDriving() = runTest {
        val r = rig()
        r.connect(acme)
        r.f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.SwitchTo("Work")))
        runCurrent()
        r.release()
        r.f.send(EditIntent.SwitchTo("Apps"))
        runCurrent()
        r.connect(acme)
        r.car(speedE3 = 14_000, gear = SensorBatch.GEAR_DRIVE)
        assertEquals(
            "switching to a saved screen of tiles is a display choice",
            "Work",
            r.f.onCar.document!!.activeScreen
        )
    }

    @Test
    fun aScreenThePersonPicksWhileDrivingReplacesTheRestoredOneAndIsRemembered() = runTest {
        val r = rig()
        r.f.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Tile("clock")), EditIntent.SaveAs("Trip"))
        runCurrent()
        r.f.send(EditIntent.SwitchTo("Work"))
        runCurrent()
        r.connect(acme)
        r.car(speedE3 = 14_000, gear = SensorBatch.GEAR_DRIVE)
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        r.f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.SwitchTo("Trip")))
        runCurrent()
        assertEquals("Trip", r.f.onCar.document!!.activeScreen)
        r.car(speedE3 = 0, gear = SensorBatch.GEAR_PARK)
        assertEquals("the restore does not come back at Park", "Trip", r.f.onCar.document!!.activeScreen)
    }

    @Test
    fun whatWasPickedStaysAfterADropAndOnTheNextDriveAndThePhoneStaysAsItWas() = runTest {
        val r = rig()
        r.f.send(EditIntent.SwitchTo("Apps"))
        runCurrent()
        val phone = r.f.state.document!!
        r.connect(acme)
        assertEquals("Apps", r.f.onCar.document!!.activeScreen)
        r.f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.SwitchTo("Work")))
        runCurrent()

        // The link drops and comes back: the same session goes on with what was picked.
        r.projection.value = r.projection.value.copy(link = LinkState.Reconnecting(1, 0, Diagnosis(DiagnosisCode.DETACHED)))
        r.coordinator.onCarProfile(null)
        runCurrent()
        r.projection.value = r.projection.value.copy(link = LinkState.Streaming(true), generation = 2)
        r.coordinator.onCarProfile(DisplayProfiles.WIDE_CAR)
        runCurrent()
        assertEquals("Work", r.f.onCar.document!!.activeScreen)

        r.release()
        assertNull(r.f.onCar.document)
        r.connect(acme)
        assertEquals("Work", r.f.onCar.document!!.activeScreen)
        assertEquals(phone, r.f.state.document)
    }

    @Test
    fun theCarIsAsItWasLeftAlsoWithChangesNobodySaved() = runTest {
        val r = rig()
        r.connect(acme)
        r.f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.ChooseContent(PaneId("p1"), PaneContent.Tile("clock"))))
        runCurrent()
        val left = r.f.onCar.document!!.layout
        r.release()
        r.f.send(EditIntent.Reset)
        runCurrent()
        r.connect(acme)
        assertEquals(left, r.f.onCar.document!!.layout)
        assertEquals("Apps", r.f.onCar.document!!.changedFrom(r.f.onCar.savedScreens)?.name)
    }
}
