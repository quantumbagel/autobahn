// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `FIRST_FRAME_ACKNOWLEDGED` means a picture was acknowledged; the codec configuration has its own mark. */
class AcknowledgementMarksTest {
    @Test
    fun theConfigurationAcknowledgementDoesNotMarkTheFirstFrame() = runTest {
        val rig = Rig(this).start()
        rig.awaitStreaming()

        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = 0)
        )
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= 1 } }
        delay(100)
        assertNotNull("the configuration was acknowledged", rig.timeline.at(Mark.CODEC_CONFIG_ACKNOWLEDGED))
        assertNull("no picture yet", rig.timeline.at(Mark.FIRST_FRAME_SENT))
        assertNull("no picture was acknowledged", rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED))
        assertNull(rig.timeline.usableHomeAt())

        delay(250)
        assertEquals(
            VideoResult.Sent,
            rig.session.offerVideo(
                SyntheticEncoder.frame("a=0", keyframe = true),
                isConfig = false,
                isKeyframe = true,
                timestampMicros = 33_000
            )
        )
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= 2 } }
        delay(100)
        val config = rig.timeline.at(Mark.CODEC_CONFIG_ACKNOWLEDGED)!!
        val sent = rig.timeline.at(Mark.FIRST_FRAME_SENT)!!
        val picture = rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED)!!
        assertTrue("the picture is acknowledged after the configuration: $config vs $picture", picture > config)
        assertTrue("and not before it was sent: $sent vs $picture", picture >= sent)
        assertEquals(2L, rig.session.videoAcknowledged)
    }

    @Test
    fun configurationAndPictureSentTogetherAreToldApartInOrder() = runTest {
        val rig = Rig(this).start()
        rig.awaitStreaming()
        rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = 0)
        rig.session.offerVideo(
            SyntheticEncoder.frame("a=0", true),
            isConfig = false,
            isKeyframe = true,
            timestampMicros = 1
        )
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= 2 } }
        delay(100)
        val config = rig.timeline.at(Mark.CODEC_CONFIG_ACKNOWLEDGED)!!
        val picture = rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED)!!
        assertTrue("config $config, picture $picture", config <= picture)
        assertNotNull(rig.timeline.usableHomeAt().takeIf { rig.timeline.at(Mark.INPUT_BOUND) != null })
    }

    @Test
    fun anUnacknowledgedPictureLeavesTheFrameMarkUnset() = runTest {
        val rig = Rig(this).start()
        rig.awaitStreaming()
        rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = 0)
        withTimeout(5_000) { rig.sim.awaitRecord { it.acksSent >= 1 } }
        delay(100)
        rig.sim.stopAcknowledging()
        rig.session.offerVideo(
            SyntheticEncoder.frame("a=0", true),
            isConfig = false,
            isKeyframe = true,
            timestampMicros = 1
        )
        delay(1_000)
        assertNotNull(rig.timeline.at(Mark.CODEC_CONFIG_ACKNOWLEDGED))
        assertNotNull(rig.timeline.at(Mark.FIRST_FRAME_SENT))
        assertNull(rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED))
        assertNull("the car is not usable on a configuration alone", rig.timeline.usableHomeAt())
    }
}
