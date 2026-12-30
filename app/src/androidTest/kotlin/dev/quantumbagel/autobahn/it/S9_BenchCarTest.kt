// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.home.EditIntent

import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 9, on `:car`'s in-process bench (simulated head unit, in-memory link) with the real dashboard: the per-car
 * default screen at connect, parked and while the simulated car drives; and the sensor channel closing.
 * A simulated receiver on an emulator, not a car.
 */
@RunWith(AndroidJUnit4::class)
class S9_BenchCarTest {
    private val name = "S9"
    private val c get() = Device.container.controller
    private val monitor get() = Device.container.deviceMonitor

    @org.junit.After
    fun cleanUp() {
        // An earlier version of this test tapped the "Car screen" start choice by mistake; S1 chose This device.
        Device.container.prefs.startChoice = StartChoice.THIS_DEVICE
        val key = Device.container.car.state.value.carKey
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        if (key != null) {
            Device.container.gearSettings.set(key, GearDeliverySetting.AUTOMATIC)
            Device.container.gearSettings.forget(key)
        }
    }

    /**
     * Forgets what is remembered for the bench's car (its screen, theme and default), so connecting it restores
     * nothing that an earlier test left behind.
     */
    private fun forgetBenchCar() {
        val key = CarKeysFor.of(HeadUnitProfile.WIDE.identity)!!
        Device.container.carPreferences.put(key, dev.quantumbagel.autobahn.carlink.CarPreference())
    }

    private fun connect(): SimulatedHeadUnit {
        assertTrue("bench starts (no USB car)", Device.developer.bench.connect(HeadUnitProfile.WIDE))
        val bench = Device.developer.bench.active!!
        Device.await("car picture showing", 30_000) {
            Device.container.car.state.value.profile != null && bench.host.state.value.surface.phase == SurfacePhase.SHOWING
        }
        val s = bench.host.state.value
        observe(
            name, "connected: generation / link / identity / app's car",
            "${s.generation} / ${s.link} / ${s.carIdentity} / ${Device.container.car.state.value}",
        )
        return bench.sim!!
    }

    private fun stopBench() {
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
    }

    private fun send(sim: SimulatedHeadUnit, batch: SensorBatch) = runBlocking { sim.sendSensors(batch) }

    private val parked = SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK))
    private val driving = SensorBatch(speedE3 = listOf(14_000), gear = listOf(SensorBatch.GEAR_DRIVE))

    @Test
    fun t1_theCarsDefaultScreenComesBackAtConnectAndOneThatNeedsParkWaitsForIt() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        forgetBenchCar()
        c.onIntent(EditIntent.SaveAs("Bench start"))
        c.onIntent(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty))
        c.onIntent(EditIntent.SaveAs("Bench driving"))
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.SaveAs("Phone"))
        Device.await("three screens") {
            Device.home.namedScreens.containsAll(
                listOf(
                    "Bench start",
                    "Bench driving",
                    "Phone"
                )
            )
        }

        // Learn this bench car's key, then choose its default screen (the Car screen page's per-car choice).
        connect()
        Device.await("the car identified itself", 10_000) { Device.container.car.state.value.carKey != null }
        val status = Device.container.car.state.value
        val key = CarKeysFor.preferences(status.identity, status.profile!!)
        observe(name, "bench car preference key", key)
        stopBench()
        Device.container.carPreferences.setDefaultScreen(key, "Bench start")
        Device.await("phone screen") { Device.home.document!!.activeScreen == "Phone" }

        // Connect: which screen the car shows is a display choice, restored at once.
        connect()
        Device.await(
            "the car's default screen at connect",
            10_000
        ) { Device.onCar.document?.activeScreen == "Bench start" }
        assertEquals("the phone keeps its own", "Phone", Device.home.document!!.activeScreen)
        observe(
            name,
            "connect: active screen / decision",
            "${Device.onCar.document?.activeScreen} / ${monitor.decision.value}"
        )
        stopBench()

        // Another default screen, connecting while the simulated car drives.
        Device.container.carPreferences.setDefaultScreen(key, "Bench driving")
        Device.await("phone screen again") { Device.home.document!!.activeScreen == "Phone" }
        val sim = connect()
        val feed = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        feed.launch {
            while (isActive) {
                sim.sendSensors(driving); delay(300)
            }
        }
        Device.await("driving", 10_000) { monitor.decision.value is DrivingDecision.Driving }
        Device.await("the car's screen is restored without waiting for Park", 10_000) {
            Device.onCar.document?.activeScreen == "Bench driving"
        }
        assertTrue(monitor.decision.value is DrivingDecision.Driving)
        assertEquals("Phone", Device.home.document!!.activeScreen)
        feed.cancel()
        stopBench()
        Device.container.carPreferences.setDefaultScreen(key, null)
        scenario.close()
    }

    private fun openCarPage(activity: Activity) {
        val choice = Device.container.prefs.startChoice
        Device.openSettings()
        Device.awaitNode(Device.string(R.string.settings_appearance))
        observe(name, "settings list", Device.texts())
        // From the list: Dashboard & rail has a start choice with the same words, which must not be tapped.
        Device.openSettingsPage(activity, R.string.settings_page_car)
        Device.awaitNode(Device.string(R.string.car_link_title))
        assertEquals("the start choice was not tapped", choice, Device.container.prefs.startChoice)
        observe(name, "car page (top)", Device.texts())
    }

    @Test
    fun t2_theHeadUnitClosingItsSensorChannelRestrictsAtOnceAndSaysWhy() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        val sim = connect()
        Device.await("the car identified itself", 10_000) { Device.container.car.state.value.carKey != null }
        SystemClock.sleep(1_000)
        val start = monitor.recheck()
        observe(
            name, "t2 at connect: decision / hold / lost / provided / :car status",
            "${start.decision} / ${start.gear.hold} / ${monitor.sensorLoss} / ${monitor.sensorsProvided} / " +
                    Device.developer.bench.active!!.host.sensorStatus.value,
        )
        send(sim, parked)
        SystemClock.sleep(300)
        val gearNow = monitor.recheck().signals.reading(dev.quantumbagel.autobahn.vehicle.signals.Signals.GEAR)
        observe(
            name, "t2 after one Park batch: gear reading / car data at / clock now / decision",
            "$gearNow / ${Device.developer.bench.active!!.host.lastCarDataAtMs.value} / " +
                    "${Device.container.vehicleClock.nowMs()} / ${monitor.decision.value}",
        )
        Device.await("verified Park", 10_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        SystemClock.sleep(3_500)
        val before = monitor.recheck()
        observe(
            name,
            "before: hold / movement / sensors",
            "${before.gear.hold} / ${before.gear.movementObservable} / ${monitor.sensorsProvided}"
        )
        assertTrue("held on the bench before the loss: ${before.gear.sentence}", before.gear.held)

        val closedAt = SystemClock.elapsedRealtime()
        runBlocking { sim.closeSensorChannel() }
        Device.await("restricted by the loss", 5_000) {
            monitor.decision.value == DrivingDecision.Unknown(UnknownCause.SENSORS_LOST)
        }
        observe(name, "close to restricted, ms", SystemClock.elapsedRealtime() - closedAt)
        assertEquals(SensorLossReason.CHANNEL_CLOSED, monitor.recheck().gear.sensorsLost)
        Device.await("Home restricted") { Device.home.drive.restricted }
        val lostText = Device.string(R.string.car_data_lost, SensorLossReason.CHANNEL_CLOSED.sentence)
        // The windows can still be changed, and liveness alone does not bring Park back.
        Device.changeWindows("without car data")
        SystemClock.sleep(3_000)
        assertTrue(monitor.recheck().decision.restricted)
        // The Car screen page shows the reason too.
        openCarPage(activity)
        Device.scrollTo(activity, lostText)
        observe(name, "car page texts", Device.texts().filter { it.contains("sensor") || it.contains("Park") })
        scenario.close()
    }
}
