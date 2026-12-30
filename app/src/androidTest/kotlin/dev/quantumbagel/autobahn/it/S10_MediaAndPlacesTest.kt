// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.media.MediaConsent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Scenario 10: what plays without notification access. */
@RunWith(AndroidJUnit4::class)
class S10_MediaAndPlacesTest {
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
}
