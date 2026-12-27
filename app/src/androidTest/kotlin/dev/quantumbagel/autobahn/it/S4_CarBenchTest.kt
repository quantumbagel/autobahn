// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SensorTimeline
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.Locale

/**
 * Scenario 4: `:car`'s in-process bench (simulated head unit, in-memory link, real session, encoder, presentation and
 * input) with the real dashboard as the car content. A simulated receiver on an emulator, not a car.
 */
@RunWith(AndroidJUnit4::class)
class S4_CarBenchTest {
    private val name = "S4"
    private val replay = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** A failure must not leave the bench connected (or a gear setting behind) for the next test. */
    @org.junit.After
    fun cleanUp() {
        replay.cancel()
        val key = Device.container.car.state.value.carKey
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        if (key != null) {
            Device.container.gearSettings.set(key, GearDeliverySetting.AUTOMATIC)
            Device.container.gearSettings.forget(key)
        }
    }

    @Test
    fun theSimulatedHeadUnitSeesRealFramesTapsKeysAndSensorsReachTheSameHomeAndStopReleasesFirst() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val profile = HeadUnitProfile.WIDE
        Device.forgetCarLayouts()
        assertTrue("bench starts (no USB car)", Device.developer.bench.connect(profile))
        val bench = Device.developer.bench.active!!
        Device.await("car picture composed and showing", 30_000) {
            Device.container.car.state.value.profile != null && bench.host.state.value.surface.phase == SurfacePhase.SHOWING
        }
        val sim = bench.sim!!
        Device.await("frames acknowledged", 15_000) {
            val r = sim.record()
            r.frames.any { it.kind == FrameKind.KEYFRAME } && r.acksSent > 0
        }
        val car = Device.container.car.state.value.profile!!
        observe(name, "car profile", car)
        observe(name, "frames received", sim.record().videoFrames.size)
        observe(
            name,
            "car key / name",
            "${Device.container.car.state.value.carKey} / ${Device.container.car.state.value.carName}"
        )

        // A tap the head unit sends at the counter tile's coordinates, on the car's own solved layout.
        val counterPane = Device.paneOf(PaneContent.Tile(BuiltInTiles.COUNTER))
        val slot = Device.container.solver.solve(Device.onCar.document!!, car).pane(counterPane)!!
        val vis = profile.visible
        val fx = vis.x + (slot.boundsPx.left + slot.boundsPx.right) / 2
        val fy = vis.y + (slot.boundsPx.top + slot.boundsPx.bottom) / 2
        val before = Device.container.counters.count(counterPane)
        runBlocking { sim.tapFrame(fx, fy) }
        Device.await("counter +1 from the car") { Device.container.counters.count(counterPane) == before + 1 }
        observe(
            name,
            "counter from car tap at frame ($fx, $fy)",
            "$before -> ${Device.container.counters.count(counterPane)}"
        )
        // The phone shows the same counter.
        Device.awaitNode("${before + 1}", within = Device.paneRect(activity, counterPane))
        SystemClock.sleep(600)
        assertEquals("exactly one increment", before + 1, Device.container.counters.count(counterPane))

        // Home opens Apps on the car; the voice key opens Talk directly.
        runBlocking { sim.key(KeyCode.HOME) }
        Device.await("Apps on the car") { Device.onCar.sheet == Sheet.HomeMenu }
        runBlocking { sim.key(KeyCode.BACK) }
        Device.await("car Back closes it") { Device.onCar.sheet == null }
        runBlocking { sim.key(KeyCode.SEARCH) }
        Device.await("voice key opens Talk on the car") { Device.container.assistant.openOn.value == TalkSurfaceKind.CAR }
        observe(name, "keys", "HOME -> Apps, BACK -> closed, SEARCH -> Talk on car")
        Device.container.assistant.closeTalk()

        // Sensor replay from the head unit: the vehicle tile and the driving gate follow it.
        val monitor = Device.container.deviceMonitor
        replay.launch { sim.replay(SensorTimeline.SHORT_DRIVE) }
        Device.await("driving from the car's speed", 10_000) { monitor.decision.value is DrivingDecision.Driving }
        Device.await("the car's 30 or 50 km/h on the vehicle tile", 10_000) {
            val v = Device.container.vehicleFeed.frames.value.view.signals.reading(Signals.SPEED).value
            (v as? SignalValue.Numeric)?.amount?.let { it >= 29.0 } == true
        }
        val speed = Device.container.vehicleFeed.frames.value.view.signals.reading(Signals.SPEED)
        observe(name, "speed reading while driving", "${speed.value} from ${speed.source}")
        val vehiclePane = Device.home.document!!.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.VEHICLE }.id
        val unit = DisplayPreferences.get(Device.app).units.value.units(Locale.getDefault()).symbol(SignalUnit.KM_PER_H)
        val shown = Device.texts().filter { it.contains(unit) }
        observe(name, "vehicle tile texts with a unit", shown)
        assertTrue("the vehicle tile shows the car's speed with its unit: $shown", shown.isNotEmpty())
        observe(name, "vehicle pane", vehiclePane)
        Device.container.controller.onIntent(ShellIntent.EnterEdit)
        Device.await("edit mode opens while driving") { Device.home.editing }
        Device.container.controller.onIntent(ShellIntent.ExitEdit)
        Device.await("parked again from the car", 15_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        // The simulated car sends its gear only when it changes; with Automatic (no setting) Park is kept while the
        // link is heard.
        val key = Device.container.car.state.value.carKey
        assertEquals(GearDeliverySetting.AUTOMATIC, Device.container.gearSettings.view(key).setting)
        SystemClock.sleep(4_000)
        val gear = monitor.recheck().gear
        observe(name, "Automatic, 4 s after the last gear report", "${gear.hold} / ${gear.sentence} / ${gear.deliverySentence} / ${gear.learnedSentence}")
        assertTrue(monitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertTrue(gear.held)
        Device.container.controller.onIntent(ShellIntent.EnterEdit)
        Device.await("edit allowed at verified Park") { Device.home.editing }
        runBlocking { sim.tapFrame(fx, fy) }
        Device.await("car tap is still a counter tap during phone editing") {
            Device.container.counters.count(counterPane) == before + 2
        }
        assertEquals(null, Device.home.sheet)
        Device.container.controller.onIntent(ShellIntent.ExitEdit)
        Device.awaitDashboard()
        val clock = Device.awaitRailStatus()
        Device.tap(clock.exactCenterX(), clock.exactCenterY())
        val linkLabel = Device.string(R.string.control_center_open_companion)
        Device.await("car connection on phone") { Device.control(linkLabel) != null }
        val link = checkNotNull(Device.control(linkLabel))
        Device.tap(link.exactCenterX(), link.exactCenterY())
        Device.awaitNode(Device.string(R.string.car_companion_stop))
        Device.screenshot("native-connected", activity)
        Device.scrollToAndTap(activity, Device.string(R.string.car_companion_edit))
        Device.await("phone edits at the negotiated car size") {
            Device.home.editingOn(onCar = false) && Device.home.arranging.profile == car
        }
        Device.awaitEditTools()
        Device.tapNode(Device.string(R.string.action_done))
        Device.awaitNode(Device.string(R.string.car_companion_stop))
        replay.cancel()
        // Leave the car as a fresh install would know it.
        Device.container.gearSettings.set(key, GearDeliverySetting.AUTOMATIC)
        Device.container.gearSettings.forget(key)

        // Stop: local editing returns only after :car says RELEASED.
        val events = Collections.synchronizedList(mutableListOf<Pair<String, Long>>())
        val watch = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        watch.launch { bench.host.surfaceEvents.collect { events += it.phase.name to SystemClock.elapsedRealtimeNanos() } }
        watch.launch {
            monitor.decision.collect { d -> if (d == DrivingDecision.OffTrip) events += "OFF_TRIP" to SystemClock.elapsedRealtimeNanos() }
        }
        SystemClock.sleep(200)
        Device.tapNode(Device.string(R.string.car_companion_stop))
        Device.await("released and off-trip", 15_000) {
            Device.container.car.state.value.phase == CarLinkPhase.NONE && monitor.decision.value == DrivingDecision.OffTrip
        }
        SystemClock.sleep(300)
        watch.cancel()
        val order = events.toList()
        observe(name, "surface events and off-trip, in order", order.map { it.first })
        val released = order.indexOfFirst { it.first == SurfacePhase.RELEASED.name }
        val offTrip = order.indexOfFirst { it.first == "OFF_TRIP" }
        assertTrue("RELEASED seen: $order", released >= 0)
        assertTrue("off-trip only after RELEASED: $order", offTrip > released)
        Device.container.controller.onIntent(ShellIntent.EnterEdit)
        Device.await("local editing back") { Device.home.editing }
        Device.container.controller.onIntent(ShellIntent.ExitEdit)
        scenario.close()
    }
}
