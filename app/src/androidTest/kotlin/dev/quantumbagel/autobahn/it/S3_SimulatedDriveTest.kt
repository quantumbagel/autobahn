// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.NoticeKind

import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Scenario 3: the debug simulated drive (`:vehicle`'s TimelinePlayer on the live monitor) and a window opened by touch. */
@RunWith(AndroidJUnit4::class)
class S3_SimulatedDriveTest {
    private val name = "S3"


    @Test
    fun aWindowOpensWhileDrivingAndStaysOpenAtVerifiedPark() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        // Without Trip, so that opening it is a change.
        Device.reset()
        val before = Device.home.document!!.layout
        val monitor = Device.container.deviceMonitor
        assertTrue(Device.developer.drive.start())
        Device.await("driving", timeoutMs = 20_000) { monitor.decision.value is DrivingDecision.Driving }
        observe(name, "decision while driving", monitor.decision.value.sentence)

        Device.openFromApps(PaneContent.Tile(BuiltInTiles.TRIP), Device.string(R.string.tile_trip))
        Device.await("Trip opened while driving") { trip() != null }
        val opened = Device.home.document!!.layout
        observe(name, "window opened while driving", monitor.decision.value.sentence)
        assertTrue("Home still reports the drive", Device.home.drive.restricted)
        assertNotEquals(NoticeKind.EDITING_BLOCKED, Device.home.notice?.kind)

        // The stop at the light and the parking close nothing either.
        Device.await("parked again", timeoutMs = 40_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        observe(name, "decision after the drive", monitor.decision.value.sentence)
        assertEquals("the window stayed open", opened, Device.home.document!!.layout)
        Device.container.controller.onIntent(EditIntent.Undo)
        Device.await("the layout from before") { Device.home.document!!.layout == before }
        Device.developer.drive.stop()
        Device.await("off-trip after the drive stops") { monitor.decision.value == DrivingDecision.OffTrip }
        scenario.close()
    }

    private fun trip() =
        Device.home.document!!.layout.panes.firstOrNull { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.TRIP }
}
