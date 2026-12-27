// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A head unit that never acknowledges the codec configuration (the earlier project's car: "1 codec configuration and
 * 9 frames, acknowledged 9"). The configuration does not take a place in the window or start the acknowledgement
 * timer, so a still picture is not a stall, and the first picture's acknowledgement is the picture's.
 */
class CodecConfigAckTest {
    private val noConfigAck = HeadUnitProfile.WIDE.copy(
        behavior = HeadUnitBehavior.BENCH_LIKE.copy(ackCodecConfig = false),
    )

    @Test
    fun aStillScreenIsNotAStallWhenTheCarDoesNotAcknowledgeTheConfiguration() = runTest {
        val rig = Rig(this, noConfigAck)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() && it.acksSent >= 1 } }
        // Nothing changes on the dashboard: no frame for 30 s.
        delay(30_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertTrue(rig.session.state.value is LinkState.Streaming)
        rig.session.stop()
    }

    @Test
    fun theFirstPicturesAcknowledgementMarksTheFirstFrame() = runTest {
        val rig = Rig(this, noConfigAck)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= 1 } }
        delay(100)
        val picture = rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED)
        assertNotNull("the keyframe's acknowledgement is the picture's", picture)
        assertEquals(
            "the car's first acknowledgement after the configuration shows it took the configuration",
            picture, rig.timeline.at(Mark.CODEC_CONFIG_ACKNOWLEDGED)
        )
        assertEquals(1L, rig.session.videoAcknowledged)
        rig.session.stop()
    }

    @Test
    fun aWindowOfOneStillCarriesTheKeyframeAfterTheConfiguration() = runTest {
        val rig = Rig(this, noConfigAck.copy(ackWindow = 1))
        rig.start()
        rig.awaitStreaming()
        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = 0)
        )
        val key = withTimeout(1_000) {
            rig.session.offerVideo(SyntheticEncoder.frame("k", true), isConfig = false, isKeyframe = true, timestampMicros = 1)
        }
        assertEquals(VideoResult.Sent, key)
        withTimeout(1_000) { rig.sim.awaitRecord { it.acksSent >= 1 } }
        assertEquals(VideoResult.Sent, withTimeout(1_000) {
            rig.session.offerVideo(SyntheticEncoder.frame("d", false), isConfig = false, isKeyframe = false, timestampMicros = 2)
        })
        rig.session.stop()
    }
}
