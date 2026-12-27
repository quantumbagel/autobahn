// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** A lost ping answer or a gap in the acknowledgements is survived; a link that is really dead still ends. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class HealthySessionTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private val timeouts = SessionTimeouts.withLivenessKeepalive()

    /** Streaming with the app's keepalive, and a picture every 100 ms: a keyframe whenever one was asked for. */
    private suspend fun TestScope.streaming(video: Boolean = true): Rig {
        val profile = flavor.profile
        val rig = Rig(this, profile, config = SessionConfig(touchConvention = profile.touchConvention, timeouts = timeouts))
        var keyframe = false
        rig.start(react = { if (it == CarEvent.KeyframeRequested) keyframe = true })
        rig.awaitStreaming()
        if (video) backgroundScope.launch { pictures(rig) { keyframe.also { keyframe = false } } }
        delay(2_000)
        return rig
    }

    private suspend fun CoroutineScope.pictures(rig: Rig, takeKeyframe: () -> Boolean) {
        var n = 0L
        while (isActive) {
            val key = takeKeyframe()
            if (key) rig.session.offerVideo(SyntheticEncoder.config(), isConfig = true, isKeyframe = false, timestampMicros = n)
            val r = rig.session.offerVideo(SyntheticEncoder.frame("p$n", key), isConfig = false, isKeyframe = key, timestampMicros = n)
            if (r == VideoResult.SessionEnded) return
            n += 100_000
            delay(100)
        }
    }

    @Test
    fun lostPingAnswersDoNotEndASessionThatIsHeardFrom() = runTest {
        val rig = streaming(video = false)
        rig.sim.stopAnsweringPings()
        repeat(20) {
            delay(3_000) // longer than the keepalive's silence, shorter than its patience
            rig.sim.sendSensors(SensorBatch(speedE3 = listOf(it)))
        }
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        val pings = rig.sim.record().messages.count { !it.outgoing && it.name == "PingRequest" }
        assertTrue("it keeps asking after each silence: $pings", pings >= 20)

        rig.sim.resumeAnsweringPings()
        delay(3_000)
        rig.sim.stopAnsweringPings()
        val quietFrom = testScheduler.currentTime
        val d = withTimeout(30_000) { rig.session.result.await() }
        assertEquals("nothing at all arrives any more", DiagnosisCode.HEAD_UNIT_SILENT, d.code)
        val took = testScheduler.currentTime - quietFrom
        assertTrue("$took ms", took in timeouts.keepaliveAnswer..timeouts.keepaliveAnswer + 1_500)
    }

    @Test
    fun anAcknowledgementGapAsksForAKeyframeAndGoesOn() = runTest {
        val rig = streaming()
        val asked = rig.log.ofType<CarEvent.KeyframeRequested>().size
        val before = rig.sim.record().frames.size
        rig.sim.stopAcknowledging()
        delay(8_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertEquals(asked + 1, rig.log.ofType<CarEvent.KeyframeRequested>().size)
        assertEquals(1, rig.session.acknowledgementGaps)
        val sent = rig.sim.record().frames.drop(before).map { it.kind }
        val window = flavor.profile.ackWindow
        val expected = List(window) { FrameKind.DELTA } + FrameKind.CONFIG + FrameKind.KEYFRAME
        assertEquals("the window, then one keyframe and nothing more", expected, sent)

        rig.sim.resumeAcknowledging()
        delay(60_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        val gaps = rig.session.acknowledgementGaps
        val count = rig.sim.record().videoFrames.size
        delay(10_000)
        assertEquals("acknowledgements are back", gaps, rig.session.acknowledgementGaps)
        assertTrue("pictures flow at full rate", rig.sim.record().videoFrames.size - count >= 95)
        rig.session.stop()
    }

    @Test
    fun acknowledgementsThatNeverComeBackEndItLater() = runTest {
        val rig = streaming()
        rig.sim.stopAcknowledging()
        val from = testScheduler.currentTime
        val d = withTimeout(60_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED, d.code)
        val took = testScheduler.currentTime - from
        assertTrue("$took ms", took in timeouts.videoAckLost..timeouts.videoAckLost + timeouts.videoAck + 1_000)
    }

    @Test
    fun aDeadLinkUnderVideoEndsAsSilentLongBeforeThat() = runTest {
        val rig = streaming(video = false)
        delay(2_000) // it has answered pings
        backgroundScope.launch { pictures(rig) { true } }
        delay(1_000)
        rig.sim.goSilent()
        val from = testScheduler.currentTime
        val d = withTimeout(60_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.HEAD_UNIT_SILENT, d.code)
        val took = testScheduler.currentTime - from
        assertTrue("$took ms", took <= timeouts.keepaliveAnswer + 1_500)
    }

    @Test
    fun losingFocusDuringAGapForgetsIt() = runTest {
        val rig = streaming()
        rig.sim.stopAcknowledging()
        delay(12_000)
        rig.sim.setVideoFocus(false)
        rig.sim.resumeAcknowledging()
        delay(40_000)
        rig.sim.setVideoFocus(true)
        delay(5_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertTrue(rig.sim.record().videoFrames.last().receivedAtMillis > testScheduler.currentTime - 500)
        rig.session.stop()
    }
}
