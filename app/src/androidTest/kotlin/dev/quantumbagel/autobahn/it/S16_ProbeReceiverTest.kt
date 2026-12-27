// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with -e probeReceiver true on the developer tile layout, after turning on App windows. */
@RunWith(AndroidJUnit4::class)
class S16_ProbeReceiverTest {
    private fun probeState(pid: String): Map<String, Int> {
        val state = Device.shell("logcat -d -v raw -s AutobahnProbe:I").lineSequence()
            .lastOrNull { it.startsWith("state ") && " pid=$pid " in it } ?: return emptyMap()
        return Regex(" (count|boundsWidthPx|boundsHeightPx|tapCenterX|tapCenterY|tapWidthPx|tapHeightPx)=(\\d+)(?= |$)").findAll(
            state
        )
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
    }

    private fun receiverView(): AppPaneView? = Device.onMain {
        val views = mutableListOf<AppPaneView>()
        fun walk(view: View) {
            if (view is AppPaneView && !view.isShownElsewhere) views.add(view)
            if (view is ViewGroup) repeat(view.childCount) { walk(view.getChildAt(it)) }
        }
        WindowInspector.getGlobalWindowViews().forEach { walk(it) }
        views.singleOrNull()
    }

    @Test
    fun receiverTapReachesTheSameProbeAcrossHandover() = checkHandover(HeadUnitProfile.WIDE)

    @Test
    fun compactReceiverTapReachesTheSameProbeAcrossHandover() = checkHandover(HeadUnitProfile.COMPACT)

    private fun checkHandover(profile: HeadUnitProfile) {
        assumeTrue(Args.flag("probeReceiver"))
        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        Device.launch().use { scenario ->
            val app = Device.container
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            Device.await("App windows on", 15_000) { app.windows.mode.value is ModeState.On }
            val original = Device.home.document!!
            assumeTrue(original.fullscreen == null && original.layout.panes.all { it.content is PaneContent.Tile })
            assumeTrue(app.car.state.value.phase == CarLinkPhase.NONE)
            val id = Device.paneOf(PaneContent.Tile(BuiltInTiles.COUNTER))
            val probe = PaneContent.App(Probe.PACKAGE, HostingMode.EMBEDDED, "Probe")

            val bench = Device.developer.bench
            fun interactive() = Device.home.appPanes[id]?.state == PaneState.INTERACTIVE
            fun pid() = Device.shell("pidof ${Probe.PACKAGE}").trim()
            try {
                app.controller.onIntent(EditIntent.ChooseContent(id, probe))
                Device.await("probe on tablet", 30_000) { interactive() }
                val process = pid()
                assertTrue(process.isNotBlank())
                val generation = Device.home.appPanes.getValue(id).generation
                val tablet = Device.paneRect(Device.activity(scenario), id)
                Device.await("local probe has a nonempty tap area") { (probeState(process)["tapHeightPx"] ?: 0) > 0 }
                val local = probeState(process)
                Device.tap(
                    tablet.left + local.getValue("tapCenterX").toFloat(),
                    tablet.top + local.getValue("tapCenterY").toFloat(),
                )
                val expected = local.getValue("count") + 1
                Device.await("local tap counted in probe") { probeState(process)["count"] == expected }
                Device.observe("S16", "tablet tap counted", expected)
                Device.forgetCarLayouts()
                assertTrue(bench.connect(profile))
                val session = bench.active!!
                Device.await("dashboard showing", 30_000) {
                    session.host.state.value.surface.phase == SurfacePhase.SHOWING && Device.home.appsOnCar
                }
                val sim = session.sim!!
                Device.await("interactive on receiver", 30_000) { interactive() && sim.record().acksSent > 0 }
                val doc = Device.home.document!!
                assertEquals(probe, doc.layout.content(id))
                val display = checkNotNull(app.car.state.value.profile)
                val rect = app.solver.solve(doc, display).pane(id)!!.boundsPx
                // The probe's button occupies less of a short car window than of the tablet window.
                Device.await("probe laid out at receiver size") {
                    val state = probeState(process)
                    state["boundsWidthPx"] == rect.width && state["boundsHeightPx"] == rect.height &&
                            state["tapWidthPx"] == rect.width && state["tapCenterY"] in 1 until rect.height
                }
                Device.await("interactive after handover") { interactive() && receiverView() != null }
                val view = checkNotNull(receiverView())
                val target = probeState(process)
                Device.observe("S16", "receiver tap region (px)", "${target["tapWidthPx"]} x ${target["tapHeightPx"]}")
                val minimumPx = 48 * display.densityDpi / 160
                assertTrue(
                    "receiver tap region smaller than 48 dp: $target",
                    target.getValue("tapHeightPx") >= minimumPx
                )
                assertEquals(expected, target.getValue("count"))
                val parked = SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK))
                fun park() {
                    runBlocking { sim.sendSensors(parked) }
                    Device.await("verified Park") {
                        app.deviceMonitor.decision.value is DrivingDecision.VerifiedPark && Device.home.appInteraction
                    }
                }
                park()
                val x = profile.visible.x + rect.left + target.getValue("tapCenterX")
                val y = profile.visible.y + rect.top + target.getValue("tapCenterY")
                fun tap() {
                    assertEquals(probe, Device.home.document!!.layout.content(id))
                    runBlocking { sim.tapFrame(x, y) }
                }
                tap()
                Device.await("receiver tap counted") { probeState(process)["count"] == expected + 1 }

                val declined = Device.onMain { view.gesturesDeclined }
                runBlocking {
                    sim.sendSensors(
                        SensorBatch(
                            speedE3 = listOf(14_000),
                            gear = listOf(SensorBatch.GEAR_DRIVE)
                        )
                    )
                }
                Device.await("driving") { app.deviceMonitor.decision.value is DrivingDecision.Driving }
                tap()
                Device.await("moving tap counted") { probeState(process)["count"] == expected + 2 }
                assertEquals(declined, Device.onMain { view.gesturesDeclined })
                park()
                val frames = sim.record().acksSent
                Device.await("receiver shows Park", 1_500) { sim.record().acksSent >= frames + 2 }
                val seen = Device.onMain { view.gesturesSeen }
                tap()
                Device.await("first parked tap reaches the pane") { Device.onMain { view.gesturesSeen } == seen + 1 }
                Device.await("parked tap counted") { probeState(process)["count"] == expected + 3 }
                Device.observe(
                    "S16",
                    "tablet, Park, Drive, Park",
                    listOf(expected, expected + 1, expected + 2, expected + 3)
                )
                bench.stop()
                Device.await("back on tablet", 15_000) {
                    app.car.state.value.phase == CarLinkPhase.NONE && !Device.home.appsOnCar && interactive()
                }
                assertEquals(process, pid())
                assertEquals(generation, Device.home.appPanes.getValue(id).generation)
                assertEquals(expected + 3, probeState(process).getValue("count"))
            } finally {
                bench.stop()
                Device.await("receiver released", 15_000) { app.car.state.value.phase == CarLinkPhase.NONE }
                if (Device.home.document?.layout?.content(id) == probe) {
                    app.controller.onIntent(EditIntent.Undo)
                    Device.await("original layout restored") { Device.home.document?.layout == original.layout }
                }
            }
        }
    }
}
