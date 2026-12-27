// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.VideoResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A head unit that acknowledges video under another session number than the phone's start named (0, as a proto3 unit
 * that leaves out a zero does). A display has one stream, so the number says nothing: every acknowledgement counts.
 */
class VideoAckSessionTest {
    @Test
    fun acknowledgementsUnderAnotherSessionNumberStillCount() = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(behavior = HeadUnitBehavior.BENCH_LIKE.copy(videoAckSessionId = 0)))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        for (i in 1..20) {
            assertEquals(
                VideoResult.Sent,
                withTimeout(1_000) { rig.session.offerVideo(SyntheticEncoder.frame("d$i", false), false, false, i * 33_000L) }
            )
            delay(33)
        }
        delay(10_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertTrue("acks counted: ${rig.session.videoAcknowledged}", rig.session.videoAcknowledged >= 21)
        assertTrue(rig.session.videoAcksForOtherSession > 0)
        rig.session.stop()
    }
}
