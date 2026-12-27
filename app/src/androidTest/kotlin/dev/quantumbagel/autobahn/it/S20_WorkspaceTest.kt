// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.runBlocking
import dev.quantumbagel.autobahn.display.AppAlerts
import dev.quantumbagel.autobahn.display.AppOpenMode
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.windows.ModeState

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in test on the emulator's tile layout with the companion running. Never posts to the system shade. */
@RunWith(AndroidJUnit4::class)
class S20_WorkspaceTest {
    @Test
    fun projectedGuestAndHistoryEndWithReceiver() {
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
                Device.onMain { app.guests.launch(Probe.PACKAGE, "Probe") }
                Device.await("guest interactive on projection", 15_000) { app.guests.state.value?.stage == Stage.LIVE }
                Device.onMain {
                    homeBanners.post("trip-demo", Probe.PACKAGE, true, alerts = AppAlerts.SILENT) { "Trip message" }
                }
                assertEquals(1, homeBanners.unread.value)
                assertEquals(before, Device.home.document!!.layout)
            } finally {
                bench.stop()
                Device.await("receiver released", 15_000) {
                    app.car.state.value.phase == CarLinkPhase.NONE && !Device.home.appsOnCar
                }
            }
            Device.await("no guest or notification carried over") {
                app.guests.state.value == null && homeBanners.history.value.isEmpty()
            }
            assertEquals(before, Device.home.document!!.layout)
        }
    }

    @Test
    fun notificationCenterAndImmersiveGuestLeaveTheDashboardIntact() {
        assumeTrue(Args.flag("workspaceProbe"))
        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        Device.launch().use { scenario ->
            val app = Device.container
            val prefs = DisplayPreferences.get(Device.app)
            val original = prefs.profile(Probe.PACKAGE)
            val chrome = prefs.chrome.value
            val activity = Device.activity(scenario)
            val decor = activity.window.decorView
            Device.await("local Home and App windows", 15_000) {
                Device.home.ready && !Device.home.appsOnCar && app.windows.mode.value is ModeState.On &&
                        Device.onMain { homeBanners.hasHome }
            }
            assumeTrue(Device.home.appPanes.isEmpty() && Device.onMain { !homeBanners.hasData })
            val before = Device.home.document!!
            val home = Device.string(R.string.rail_home)
            val ws = app.phoneWorkspace
            try {
                prefs.updateChrome { it.copy(hideStatus = true, hideNavigation = true, hideHeaders = true) }
                Device.await("both system bars hidden") {
                    Device.onMain {
                        val insets = ViewCompat.getRootWindowInsets(decor) ?: return@onMain false
                        !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                                !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
                    }
                }
                val status = Device.awaitRailStatus(unread = 0)
                val solved = Device.solved()
                val leading = Device.screenRect(activity, solved.rail.clockDp.toPx(solved.profile.density))
                assertTrue("notifications occupy the leading slot", leading.contains(status.centerX(), status.centerY()))
                Device.onMain {
                    homeBanners.post("guest-demo", Probe.PACKAGE, true, alerts = AppAlerts.SILENT) { "Session message" }
                }
                assertNull(homeBanners.visible.value)
                assertEquals(1, homeBanners.unread.value)
                assertEquals("unread badge must not move the status target", status, Device.awaitRailStatus(unread = 1))
                Device.tap(status.exactCenterX(), status.exactCenterY())
                Device.awaitNode(Device.string(R.string.control_center_title))
                // Notifications come after the connection and the quick controls, so a short display has to scroll.
                Device.scrollToText(activity, "Session message")
                Device.scrollToAndTap(activity, Device.string(R.string.home_banner_clear))
                Device.await("history cleared") { homeBanners.history.value.isEmpty() }
                Device.onMain { ws.back() }
                assertEquals(status, Device.awaitRailStatus(unread = 0))
                prefs.updateProfile(Probe.PACKAGE) {
                    it.copy(
                        mode = AppOpenMode.IMMERSIVE,
                        keepAlive = false,
                        preferredFps = 60
                    )
                }
                Device.onMain {
                    ws.route(ShellIntent.OpenApp(Probe.PACKAGE, "Probe"), prefs, app.controller::onIntent)
                }
                Device.await("guest confirmed and rail hidden", 20_000) {
                    app.guests.state.value?.stage == Stage.LIVE && Device.node(home) == null
                }
                val claim = app.guests.state.value!!.claim
                // Virtual-display creation changes focus. Wait for the host's window animations to finish.
                Device.instrumentation.waitForIdleSync()
                Device.ui.waitForIdle(500, 4_000)
                val edge = Device.awaitNode(Device.string(R.string.workspace_reveal))
                // A legacy floating Back button can intercept the middle of the edge before Autobahn gets input.
                // Start within the leading fifth of the long axis instead, without reconfiguring the device.
                val x = if (edge.width() > edge.height()) edge.left + edge.width() * 0.15f else edge.exactCenterX()
                val y = if (edge.height() > edge.width()) edge.top + edge.height() * 0.15f else edge.exactCenterY()
                val (width, height) = Device.onMain { decor.width to decor.height }
                Device.drag(x, y, x + (width / 2f - x) / 3f, y + (height / 2f - y) / 3f, steps = 12)
                Device.awaitNode(home)
                assertTrue(
                    "same guest after reveal: stage=${app.guests.state.value?.stage}, revealed=${ws.reveal}",
                    app.guests.state.value?.claim === claim && ws.reveal
                )
                Device.await("rail auto-hides", 6_000) { Device.node(home) == null }
                Device.instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                Device.await("guest released and rail restored") { app.guests.state.value == null && Device.node(home) != null }
                prefs.updateProfile(Probe.PACKAGE) { it.copy(mode = AppOpenMode.TEMPORARY) }
                Device.onMain { ws.route(ShellIntent.OpenApp(Probe.PACKAGE, "Probe"), prefs, app.controller::onIntent) }
                Device.await("temporary pane ready", 20_000) { app.guests.state.value?.stage == Stage.LIVE }
                Device.tapNode(Device.string(R.string.guest_window_controls))
                Device.tapNode(Device.string(R.string.guest_window_expand))
                Device.await("expanded") { app.guests.state.value?.expanded == true }
                Device.tapNode(Device.string(R.string.guest_window_close))
                Device.await("closed") { !app.guests.active.value }
                assertTrue(Device.home.document == before)
            } finally {
                Device.onMain {
                    app.guests.reset()
                    ws.reset()
                    homeBanners.clearHistory()
                    prefs.updateChrome { chrome }
                    prefs.updateProfile(Probe.PACKAGE) { original }
                }
            }
        }
    }
}
