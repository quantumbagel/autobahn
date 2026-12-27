// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.drive.GearSettings
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.DeliveryMode
import dev.quantumbagel.autobahn.vehicle.policy.DeliverySource
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A car that reports its gear only when it changes keeps its Park reading while the link is heard (the owner's
 * decision), through the app's real path: `:car`'s state and liveness into [CarLinkBridge], into the device's monitor,
 * into Home's driving status. Losing Park closes nothing in Home: editing stays open throughout.
 */
class GearDeliveryEditingTest {
    private val acme = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")

    private class Rig(scope: TestScope) {
        val f = HomeFixture(scope)
        val bridge = CarLinkBridge({ f.localMonitor }, f.vehicleClock)
        val scope = scope

        fun tryEdit(): Boolean {
            f.send(ShellIntent.ExitEdit, ShellIntent.EnterEdit)
            scope.runCurrent()
            return f.state.editing
        }

        /**
         * [ms] of time with the link heard every 250 ms (as `:car` hears an idle link) and the app's 500 ms ticker; with
         * [speedZero], the car also sends speed 0 once a second (and nothing about its gear).
         */
        fun heardFor(ms: Long, heard: Boolean = true, speedZero: Boolean = false) {
            var t = 0L
            while (t < ms) {
                f.vehicleClock.advance(250)
                t += 250
                if (heard) bridge.onHeardAt(f.vehicleClock.nowMs())
                if (speedZero && t % 1_000 == 0L) bridge.onSensors(
                    SensorBatch(speedE3 = listOf(0)),
                    f.vehicleClock.nowMs()
                )
                bridge.refresh()
            }
            scope.runCurrent()
        }
    }

    private fun Rig.connectAndReportParkOnce() {
        f.controller.start()
        scope.runCurrent()
        bridge.onState(
            CarLinkSnapshot.of(
                ProjectionState(
                    link = LinkState.Streaming(true),
                    generation = 1,
                    surface = SurfaceStatus(1, SurfacePhase.SHOWING, 2),
                    carIdentity = acme,
                ),
            ),
        )
        // The car says Park and zero speed once, then only keepalives arrive.
        bridge.onSensors(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), f.vehicleClock.nowMs())
        scope.runCurrent()
    }

    @Test
    fun anOnChangeCarStaysInVerifiedParkWhileItsSpeedKeepsArriving() = runTest {
        val r = Rig(this)
        r.connectAndReportParkOnce()
        assertTrue(r.tryEdit())
        // A minute with no gear report, the link heard and speed 0 every second: Park is held, editing stays open.
        repeat(12) {
            r.heardFor(5_000, speedZero = true)
            val view = r.f.localMonitor.recheck()
            assertTrue("after ${(it + 1) * 5} s: ${view.decision}", view.decision is DrivingDecision.VerifiedPark)
            assertEquals(GearHoldCode.HELD, view.gear.hold)
            assertTrue(r.f.state.editing)
        }
        assertTrue(r.tryEdit())
        assertEquals(DeliveryMode.UNDETERMINED, r.f.localMonitor.recheck().gear.mode)
    }

    @Test
    fun keepalivesAloneKeepParkForTenSecondsAtMostThenItIsUnknownAndEditingGoesOn() = runTest {
        val r = Rig(this)
        r.connectAndReportParkOnce()
        assertTrue(r.tryEdit())
        r.heardFor(10_000)
        assertTrue("within the default limit", r.f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertFalse(r.f.state.drive.restricted)
        r.heardFor(250)
        val view = r.f.localMonitor.recheck()
        assertTrue(view.decision.restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, view.gear.hold)
        assertTrue("Home's status follows", r.f.state.drive.restricted)
        assertTrue("edit mode stays open", r.f.state.editing)
        // Speed resumes without a new gear report: the car was not observable meanwhile, so still no Park.
        r.heardFor(5_000, speedZero = true)
        val resumed = r.f.localMonitor.recheck()
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, resumed.gear.hold)
        assertTrue(resumed.decision.restricted)
        assertTrue(r.tryEdit())
    }

    @Test
    fun whenLivenessStopsParkIsNoLongerKeptAndEditingGoesOn() = runTest {
        val r = Rig(this)
        r.connectAndReportParkOnce()
        r.heardFor(10_000)
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertTrue(r.tryEdit())
        // The link goes quiet (no message heard): within the 2 s window Park is no longer kept.
        r.heardFor(2_500, heard = false)
        val view = r.f.localMonitor.recheck()
        assertTrue(view.decision.restricted)
        assertEquals(GearHoldCode.NOT_HELD_LINK_SILENT, view.gear.hold)
        assertTrue("Home's status follows", r.f.state.drive.restricted)
        assertTrue("edit mode stays open", r.f.state.editing)
        assertTrue(r.tryEdit())
        assertNull(r.f.state.notice)
    }

    @Test
    fun speedRisingIsDrivingAtOnceEvenWithParkHeldAndEditingGoesOn() = runTest {
        val r = Rig(this)
        r.connectAndReportParkOnce()
        r.heardFor(10_000)
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertTrue(r.tryEdit())
        // No time passes: the first fresh speed above zero overrides the held Park.
        r.bridge.onSensors(SensorBatch(speedE3 = listOf(3_000)), r.f.vehicleClock.nowMs())
        runCurrent()
        assertTrue(r.f.localMonitor.recheck().decision is DrivingDecision.Driving)
        assertTrue("Home's status follows", r.f.state.drive.restricted)
        assertTrue(r.f.state.editing)
        assertTrue(r.tryEdit())
    }

    @Test
    fun reportsContinuouslyMakesAnOldParkStaleAndTheSettingIsPerCar() = runTest {
        val r = Rig(this)
        r.connectAndReportParkOnce()
        val settings = GearSettings(r.f.localMonitor)
        val key = r.bridge.carKey
        assertEquals("acme/roadster/2026", key)
        assertTrue(settings.set(key, GearDeliverySetting.PERIODIC))
        r.heardFor(2_500)
        val view = settings.view(key)
        assertEquals(GearDeliverySetting.PERIODIC, view.setting)
        assertEquals(DeliverySource.USER_SETTING, view.explanation.source)
        assertEquals(GearHoldCode.NOT_HELD_PERIODIC, view.explanation.hold)
        assertTrue(r.f.localMonitor.recheck().decision.restricted)

        // Another car has its own (default) setting; with no key nothing can be set.
        assertEquals(GearDeliverySetting.AUTOMATIC, settings.view("other/car/2020").setting)
        assertFalse(settings.set(null, GearDeliverySetting.ON_CHANGE))
        assertFalse(settings.view(null).canChange)
    }
}
