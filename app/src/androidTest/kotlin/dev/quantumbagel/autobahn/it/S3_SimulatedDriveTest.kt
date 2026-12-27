// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4

import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent

import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Scenario 3: the debug simulated drive (`:vehicle`'s TimelinePlayer on the live monitor) and edit mode by touch. */
@RunWith(AndroidJUnit4::class)
class S3_SimulatedDriveTest {
    private val name = "S3"


    @Test
    fun editModeOpensWhileDrivingAndStaysOpenAtVerifiedPark() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready }
        val monitor = Device.container.deviceMonitor
        assertTrue(Device.developer.drive.start())
        Device.await("driving", timeoutMs = 20_000) { monitor.decision.value is DrivingDecision.Driving }
        observe(name, "decision while driving", monitor.decision.value.sentence)

        Device.requestEdit()
        Device.await("edit mode while driving") { Device.home.editing }
        observe(name, "edit mode while driving", monitor.decision.value.sentence)
        assertTrue("Home still reports the drive", Device.home.drive.restricted)
        assertNotEquals(NoticeKind.EDITING_BLOCKED, Device.home.notice?.kind)

        // The stop at the light and the parking close nothing either.
        Device.await("parked again", timeoutMs = 40_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        observe(name, "decision after the drive", monitor.decision.value.sentence)
        assertTrue("edit mode stayed open", Device.home.editing)
        Device.container.controller.onIntent(ShellIntent.ExitEdit)
        Device.await("edit mode closed") { !Device.home.editing }
        Device.developer.drive.stop()
        Device.await("off-trip after the drive stops") { monitor.decision.value == DrivingDecision.OffTrip }
        scenario.close()
    }
}
