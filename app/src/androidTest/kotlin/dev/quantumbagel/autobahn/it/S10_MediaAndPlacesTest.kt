// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 10: the media tile without notification access, and the Places tile while the debug simulated drive moves
 * the car and after it parks.
 */
@RunWith(AndroidJUnit4::class)
class S10_MediaAndPlacesTest {
    private val name = "S10"
    private val c get() = Device.container.controller

    @Test
    fun t1_theMediaTileExplainsItselfWithoutNotificationAccessAndCannotSeeEvenThisProcesssOwnSession() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Tile(BuiltInTiles.MEDIA)))
        Device.await("media tile placed") {
            Device.home.document!!.layout.content(PaneId("p1")) == PaneContent.Tile(
                BuiltInTiles.MEDIA
            )
        }
        val pane = Device.paneRect(activity, PaneId("p1"))
        Device.awaitNode(Device.string(R.string.media_access_title), within = pane)
        val how = listOf(R.string.media_access_optin, R.string.media_access_android).map { Device.string(it) }
        Device.await("it says how to allow it") { Device.texts().any { it in how } }
        observe(
            name,
            "media tile without access",
            Device.texts().filter { it in how || it == Device.string(R.string.media_access_title) })

        // A media session of this very process, playing, stands in for a music app: still not visible to the tile,
        // because reading other sessions needs notification access, which is not granted. That is the honest result.
        val session = MediaSession(Device.instrumentation.targetContext, "autobahn-it")
        Device.onMain {
            session.setMetadata(
                MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Synthetic Song").build()
            )
            session.setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                    .setActions(PlaybackState.ACTION_PAUSE).build(),
            )
            session.isActive = true
        }
        SystemClock.sleep(3_000)
        observe(
            name,
            "own session active, tile texts",
            Device.texts().filter { it.contains("Synthetic") || it == Device.string(R.string.media_access_title) })
        assertFalse(
            "the tile cannot see the session without notification access",
            Device.texts().any { it.contains("Synthetic Song") })
        Device.awaitNode(Device.string(R.string.media_access_title), within = pane)
        Device.onMain { session.release() }

        // The tile is its own button: a tap opens the consent flow, which ends in Android's notification-access screen.
        Device.tapPane(activity, PaneId("p1"))
        // The window in front on the default display (accessibility windows, not the first `topResumedActivity` line of
        // `dumpsys`, which can belong to another display). Only its package is read, never its content.
        Device.await("Android's notification-access screen in front", 10_000) {
            Device.frontPackage()?.let { it != "dev.quantumbagel.autobahn" } == true
        }
        observe(name, "package in front after tapping the tile", Device.frontPackage())
        Device.ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        Device.await("back in Autobahn") { Device.frontPackage() == "dev.quantumbagel.autobahn" }
        // Nothing was switched on in Android: the tile still explains itself.
        Device.awaitNode(Device.string(R.string.media_access_title))
        scenario.close()
    }

    @Test
    fun t2_thePlacesTileOpensTypingWhileTheSimulatedCarDrivesAndWhenParked() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Tile(BuiltInTiles.PLACES)))
        Device.await("places tile placed") {
            Device.home.document!!.layout.content(PaneId("p1")) == PaneContent.Tile(
                BuiltInTiles.PLACES
            )
        }
        val pane = Device.paneRect(activity, PaneId("p1"))
        val density = Device.home.profile.density
        val headerY = pane.top + (24 * density).toFloat()
        // Whether an installed app opens map locations: without one the tile says so once and offers no field (it
        // would do nothing), so the header checks below apply only where a route can really be started. The destination
        // sheet is asserted either way.
        Device.await("navigation looked up") { Device.container.places.state.value?.available != null }
        val canRoute = Device.container.places.state.value?.available == true
        observe(name, "a navigation app is installed", canRoute)
        if (canRoute) {
            Device.awaitNode(Device.string(R.string.places_enter), within = pane)
        } else {
            Device.awaitNode(Device.string(R.string.places_no_app_title), within = pane)
        }

        val monitor = Device.container.deviceMonitor
        fun openAndCloseEntry(state: String) {
            if (canRoute) {
                Device.awaitNode(Device.string(R.string.places_enter), within = pane)
                Device.tap(pane.exactCenterX(), headerY)
            } else {
                // No field to tap: ask for the sheet the way the tile would.
                c.onIntent(ShellIntent.OpenSheet(Sheet.Destination))
            }
            Device.await("the destination sheet opens $state") { Device.home.sheet == Sheet.Destination }
            Device.awaitNode(Device.string(R.string.places_entry_title))
            observe(name, "places $state", "${Device.home.sheet} / ${monitor.decision.value}")
            assertNotEquals(NoticeKind.EDITING_BLOCKED, Device.home.notice?.kind)
            c.onIntent(ShellIntent.CloseSheet)
            Device.await("the destination sheet closed") { Device.home.sheet == null }
        }

        assertTrue(Device.developer.drive.start())
        Device.await("driving", 20_000) { monitor.decision.value is DrivingDecision.Driving }
        openAndCloseEntry("while driving")
        Device.await("parked again", 40_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        openAndCloseEntry("when parked")
        Device.developer.drive.stop()
        Device.await("off-trip") { monitor.decision.value == DrivingDecision.OffTrip }
        scenario.close()
    }
}
