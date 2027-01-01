// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on an unlocked device with a saved app layout. No edits, third-party input or listener grant. */
@RunWith(AndroidJUnit4::class)
class S18_SimulatorHomeTest {
    @Test
    fun labelsInteractionAndSyntheticBannersWhileTheSimulatedCarDrives() {
        assumeTrue(Args.flag("simulatorHome"))
        DeviceLock.requireUnlocked()
        Device.launch().use {
            val app = Device.container
            val bench = Device.developer.bench
            val destination = Device.string(R.string.app_pane_simulator)
            val generic = Device.string(R.string.home_banner_new)
            val message = "Synthetic dashboard check"
            fun banner(previews: Boolean) = Device.onMain {
                homeBanners.post("fixture", Probe.PACKAGE, if (previews) BannerDetail.TEXT else BannerDetail.APP) { message }
            }
            Device.await("dashboard ready") { Device.home.ready && Device.onMain { homeBanners.hasHome } }
            assertEquals(CarLinkPhase.NONE, app.car.state.value.phase)
            val expected = Args.string("panes")?.toInt() ?: 2
            fun interactive() = Device.home.appPanes.values.count { it.state == PaneState.INTERACTIVE }
            Device.await("$expected interactive apps before handover", 30_000) { interactive() == expected }
            val original = Device.home.document!!.layout
            val generations = Device.home.appPanes.mapValues { it.value.generation }
            try {
                Device.forgetCarLayouts()
                assertTrue(bench.connect(HeadUnitProfile.WIDE))
                val session = checkNotNull(bench.active)
                Device.await("simulator showing", 30_000) {
                    session.host.state.value.surface.phase == SurfacePhase.SHOWING && Device.home.appsOnCar &&
                            app.car.state.value.simulated && (session.sim?.record()?.acksSent ?: 0) > 0
                }
                fun awaitLabels() = Device.await("$expected matching simulator labels", 20_000) {
                    Device.texts().count { it == destination } == expected && interactive() == expected
                }
                awaitLabels()
                assertFalse(Device.string(R.string.app_pane_elsewhere) in Device.texts())
                Device.observe("S18", "matching simulator labels", expected)
                // Visiting the phone companion during projection leaves the apps with the simulator.
                Device.openPhoneCompanion()
                Device.openPhoneDashboard()
                awaitLabels()
                runBlocking {
                    session.sim!!.sendSensors(
                        SensorBatch(
                            speedE3 = listOf(14_000),
                            gear = listOf(SensorBatch.GEAR_DRIVE)
                        )
                    )
                }
                Device.await("Drive") {
                    app.deviceMonitor.decision.value is DrivingDecision.Driving
                }
                // The dashboard says only that something came, whatever may be shown of it.
                banner(previews = true)
                Device.await("the alert is over", 6_000) { Device.onMain { homeBanners.visible.value == null } }
                assertTrue(Device.texts().none { message in it })
                assertEquals(1, homeBanners.unread.value)

                Device.openNotifications()
                Device.await("synthetic preview while driving", 4_000) { Device.texts().any { message in it } }
                assertTrue(app.deviceMonitor.decision.value.restricted)
                Device.onMain { homeBanners.clear() }
                Device.await("list cleared") { Device.texts().none { message in it } }

                // With previews off the text stays private there too. A clickable Surface may merge the app and the message
                // into one node.
                Device.await("generic notification", 4_000) {
                    banner(previews = false)
                    Device.texts().any { generic in it }
                }
                assertTrue(Device.texts().none { message in it })
                Device.closeNotifications()
                Device.observe("S18", "private on the edge, preview and generic on its page", true)
            } finally {
                Device.onMain { homeBanners.clear() }
                bench.stop()
                Device.await("receiver released", 15_000) {
                    app.car.state.value.phase == CarLinkPhase.NONE && !Device.home.appsOnCar
                }
            }
            Device.await(
                "apps back on local Home",
                30_000
            ) { interactive() == expected && destination !in Device.texts() }
            assertEquals(generations, Device.home.appPanes.mapValues { it.value.generation })
            assertEquals(original, Device.home.document!!.layout)
            Device.observe("S18", "layout and generations preserved", true)
        }
    }
}
