// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 10: what plays without notification access, and "Where to?" while the debug simulated drive moves the car and
 * after it parks.
 */
@RunWith(AndroidJUnit4::class)
class S10_MediaAndPlacesTest {
    private val name = "S10"
    private val c get() = Device.container.controller

    @Test
    fun t1_theEdgeCannotSeeEvenThisProcesssOwnSessionWithoutNotificationAccess() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val feed = Device.container.mediaFeed.state
        Device.await("media looked at") { feed.value != null }
        assertNotEquals("run without notification access", MediaConsent.GRANTED, feed.value!!.consent)

        // A media session of this very process, playing, stands in for a music app: still not visible to the edge,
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
        assertFalse(
            "the edge cannot see the session without notification access",
            Device.texts().any { it.contains("Synthetic Song") })
        Device.onMain { session.release() }
        scenario.close()
    }

    @Test
    fun t2_whereToOpensForTypingWhileTheSimulatedCarDrivesAndWhenParked() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }

        val monitor = Device.container.deviceMonitor
        fun openAndCloseEntry(state: String) {
            // Nothing on the dashboard opens it at present.
            c.onIntent(ShellIntent.OpenSheet(Sheet.Destination))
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
