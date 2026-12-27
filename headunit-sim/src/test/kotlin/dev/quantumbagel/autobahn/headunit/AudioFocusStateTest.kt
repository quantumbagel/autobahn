// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.AudioFocusRequest
import dev.quantumbagel.autobahn.link.session.AudioResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's media audio plays only on a focus state that allows media: not on "guidance only" (7). */
class AudioFocusStateTest {
    private fun answeredWith(state: Int, plays: Boolean) = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(behavior = HeadUnitBehavior.BENCH_LIKE.copy(audioFocusGrant = state)))
        rig.start()
        rig.awaitStreaming()
        assertEquals("startAudio after focus state $state", plays, rig.session.startAudio())
        val focus = rig.log.ofType<CarEvent.AudioFocus>().last()
        assertEquals(state, focus.state)
        assertEquals(plays, focus.gained)
        val r = rig.session.offerAudio(ByteArray(1920), 0)
        if (plays) assertEquals(AudioResult.Sent, r) else assertEquals(AudioResult.NotStarted, r)
        rig.session.stop()
    }

    @Test
    fun guidanceOnlyIsNotLeaveToPlayMedia() = answeredWith(AudioFocusNotification.GAIN_TRANSIENT_GUIDANCE_ONLY, plays = false)

    @Test
    fun mediaOnlyIsLeaveToPlayMedia() = answeredWith(AudioFocusNotification.GAIN_MEDIA_ONLY, plays = true)

    @Test
    fun gainIsLeaveToPlayMedia() = answeredWith(AudioFocusNotification.GAIN, plays = true)

    @Test
    fun aReplyAsksTheCarToLowerItsAudioAndGivesThatBack() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.awaitStreaming()
        assertTrue(rig.session.startAudio())
        rig.session.stopAudio()
        rig.sim.awaitRecord { AudioFocusRequest.RELEASE in it.audioFocusRequests }
        assertEquals(
            listOf(AudioFocusRequest.GAIN_TRANSIENT_MAY_DUCK, AudioFocusRequest.RELEASE),
            rig.sim.record().audioFocusRequests,
        )
        rig.session.stop()
    }

    @Test
    fun aCarThatWouldOnlyLowerItsAudioForGuidanceIsAskedOnceToPauseIt() = runTest {
        val behavior = HeadUnitBehavior.BENCH_LIKE.copy(
            duckingFocusGrant = AudioFocusNotification.GAIN_TRANSIENT_GUIDANCE_ONLY,
            audioFocusGrant = AudioFocusNotification.GAIN_TRANSIENT,
        )
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(behavior = behavior))
        rig.start()
        rig.awaitStreaming()
        assertTrue(rig.session.startAudio())
        assertEquals(
            listOf(AudioFocusRequest.GAIN_TRANSIENT_MAY_DUCK, AudioFocusRequest.GAIN_TRANSIENT),
            rig.sim.record().audioFocusRequests,
        )
        rig.session.stop()
    }

    @Test
    fun theStatesMeanings() {
        assertTrue(AudioFocusNotification(1).isGain)
        assertTrue(AudioFocusNotification(2).isGain)
        assertTrue(AudioFocusNotification(6).isGain)
        for (s in listOf(0, 3, 4, 5, 7)) assertFalse("state $s", AudioFocusNotification(s).isGain)
    }
}
