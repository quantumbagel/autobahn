// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.BannerStamp
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in test on the emulator's test layout with the companion running. Never posts to the system shade. */
@RunWith(AndroidJUnit4::class)
class S20_WorkspaceTest {
    @Test
    fun anAppOpenedOnTheCarAndTheHistoryEndWithReceiver() {
        assumeTrue(Args.flag("workspaceProbe"))
        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        Device.launch().use {
            val app = Device.container
            val bench = Device.developer.bench
            Device.await("local dashboard ready", 15_000) {
                Device.home.ready && app.windows.mode.value is ModeState.On && Device.onMain { homeBanners.hasHome }
            }
            assumeTrue(Device.home.appPanes.isEmpty() && Device.onMain { !homeBanners.hasData })
            assumeTrue(app.car.state.value.phase == CarLinkPhase.NONE)
            val before = Device.home.document!!.layout
            Device.forgetCarLayouts()
            assertTrue(bench.connect(HeadUnitProfile.COMPACT))
            try {
                val session = checkNotNull(bench.active)
                Device.await("compact receiver showing", 25_000) {
                    Device.home.appsOnCar && (session.sim?.record()?.acksSent ?: 0) > 0
                }
                val sim = checkNotNull(session.sim)
                runBlocking { sim.sendSensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK), speedE3 = listOf(0))) }
                Device.await("parked and allowed") {
                    app.deviceMonitor.decision.value is DrivingDecision.VerifiedPark && Device.home.appInteraction
                }
                val car = checkNotNull(app.car.state.value.profile)
                app.controller.onIntent(OnDisplay(car, ShellIntent.OpenApp(Probe.PACKAGE, "Probe")))
                Device.await("app interactive on projection", 15_000) {
                    Device.onCar.appPanes.values.any {
                        it.content.packageName == Probe.PACKAGE && it.state == PaneState.INTERACTIVE
                    }
                }
                Device.onMain {
                    homeBanners.post("trip-demo", Probe.PACKAGE, BannerDetail.TEXT, stamp = BannerStamp(silent = true)) { "Trip message" }
                }
                assertEquals(1, homeBanners.unread.value)
                assertEquals(before, Device.home.document!!.layout)
            } finally {
                bench.stop()
                Device.await("receiver released", 15_000) {
                    app.car.state.value.phase == CarLinkPhase.NONE && !Device.home.appsOnCar
                }
            }
            Device.await("no app or notification carried over") {
                Device.home.appPanes.isEmpty() && homeBanners.history.value.isEmpty()
            }
            assertEquals(before, Device.home.document!!.layout)
        }
    }

    @Test
    fun theNotificationsPageLeavesTheDashboardIntact() {
        assumeTrue(Args.flag("workspaceProbe"))
        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        Device.launch().use { scenario ->
            val app = Device.container
            val prefs = DisplayPreferences.get(Device.app)
            val chrome = prefs.chrome.value
            val activity = Device.activity(scenario)
            val decor = activity.window.decorView
            Device.await("local Home and App windows", 15_000) {
                Device.home.ready && !Device.home.appsOnCar && app.windows.mode.value is ModeState.On &&
                        Device.onMain { homeBanners.hasHome }
            }
            assumeTrue(Device.home.appPanes.isEmpty() && Device.onMain { !homeBanners.hasData })
            val before = Device.home.document!!
            val ws = app.phoneWorkspace
            try {
                prefs.updateChrome { it.copy(hideStatus = true, hideNavigation = true) }
                Device.await("both system bars hidden") {
                    Device.onMain {
                        val insets = ViewCompat.getRootWindowInsets(decor) ?: return@onMain false
                        !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                                !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
                    }
                }
                val status = Device.awaitNotificationsPlace()
                val leading = Device.edgeRect(activity, EdgePlace.NOW)
                assertTrue("notifications occupy the leading place", leading.contains(status.centerX(), status.centerY()))
                Device.onMain {
                    homeBanners.post("page-demo", Probe.PACKAGE, BannerDetail.TEXT, stamp = BannerStamp(silent = true)) { "Session message" }
                }
                assertNull(homeBanners.visible.value)
                assertEquals(1, homeBanners.unread.value)
                assertEquals("an unread message must not move its place", status, Device.awaitNotificationsPlace())
                Device.openNotifications()
                assertTrue("the page is out", ws.center)
                val row = Device.scrollToText(activity, "Session message")
                Device.await("what was seen is read") { homeBanners.unread.value == 0 }
                Device.swipeAway(row)
                Device.await("dismissed") { homeBanners.history.value.isEmpty() }
                Device.onMain { ws.back() }
                Device.awaitDashboard()
                assertEquals(status, Device.awaitNotificationsPlace())
                assertTrue(Device.home.document == before)
            } finally {
                Device.onMain {
                    ws.reset()
                    homeBanners.clearHistory()
                    prefs.updateChrome { chrome }
                }
            }
        }
    }
}
