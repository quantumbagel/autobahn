// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A car that has not switched to projection yet (reverse camera at plug-in, its own screen showing) is waited for: the
 * session stays up, sends no picture and keeps the link alive until the car grants video focus, however late.
 */
class VideoFocusWaitTest {
    @Test
    fun aCarThatGrantsFocusMinutesLaterIsWaitedFor() = runTest {
        val rig = Rig(this, faults = HeadUnitFaults(grantFocus = false))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        withTimeout(10_000) { rig.sim.awaitRecord { r -> r.messages.any { !it.outgoing && it.name == "Start/InputReport" } } }
        delay(120_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertEquals(LinkState.Connecting(SessionStage.DISPLAY), rig.session.state.value)
        assertTrue("the phone says it waits for the car", rig.session.awaitingVideoFocus.value)
        assertTrue("no picture without focus", rig.sim.record().frames.isEmpty())
        val pings = rig.sim.record().messages.count { !it.outgoing && it.name == "PingRequest" }
        assertTrue("the link is kept alive while waiting: $pings pings", pings >= 5)

        rig.sim.setVideoFocus(true)
        withTimeout(5_000) { rig.awaitStreaming() }
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() } }
        assertFalse(rig.session.awaitingVideoFocus.value)
        rig.session.stop()
    }

    @Test
    fun aFocusGrantedAfterADelayStreams() = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(behavior = HeadUnitBehavior.BENCH_LIKE.copy(focusDelayMillis = 30_000)))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        withTimeout(60_000) { rig.awaitStreaming() }
        assertTrue("streamed after the car's delay: ${testScheduler.currentTime}", testScheduler.currentTime >= 30_000)
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() } }
        rig.session.stop()
    }

    @Test
    fun focusTakenAwayAndGivenBackAsksForAKeyframe() = runTest {
        val rig = Rig(this)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() } }
        rig.sim.setVideoFocus(false)
        withTimeout(1_000) { rig.log.await { it == CarEvent.VideoFocusLost } }
        assertTrue(rig.session.awaitingVideoFocus.value)
        delay(60_000)
        assertFalse(rig.session.result.isCompleted)
        val before = rig.sim.record().frames.size
        rig.sim.setVideoFocus(true)
        withTimeout(1_000) { rig.log.await { it == CarEvent.VideoFocusGained } }
        assertFalse(rig.session.awaitingVideoFocus.value)
        val r = withTimeout(5_000) { rig.sim.awaitRecord { rec -> rec.frames.drop(before).any { it.kind == FrameKind.KEYFRAME } } }
        assertEquals("the first picture after the regain is a keyframe", FrameKind.KEYFRAME, r.videoFrames.last().kind)
        assertEquals(2, rig.log.ofType<CarEvent.KeyframeRequested>().size)
        rig.session.stop()
    }

    @Test
    fun aMissingDisplayConfigIsStillL09() = runTest {
        val rig = Rig(this, faults = HeadUnitFaults(answerDisplaySetup = false))
        rig.start()
        val d = withTimeout(30_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.DISPLAY_NEVER_READY, d.code)
        assertEquals("no display config", d.detail)
    }
}
