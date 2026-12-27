// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real-shaped preset end to end: everything it does differently from the bench-like simulator at once, through
 * the real session. Simulated only; the preset is derived from the earlier project's evidence about one car.
 */
class RealShapedProfileTest {
    private val profile = HeadUnitProfile.REAL_SHAPED

    @Test
    fun itsServiceListHasTheRealShape() {
        val sdr = ServiceDiscoveryResponse.decode(profile.serviceListBytes())
        val sink = sdr.display!!.mediaSink!!
        assertEquals("the codec is on the formats, not the sink", 0, sink.codecType)
        assertEquals(3, sink.videoConfigs.size)
        assertEquals(listOf(0, 1, 2), sink.h264FormatIndices)
        assertEquals(profile.displayService, sdr.display!!.id)
        assertTrue("services Autobahn does not use are there", sdr.services.size > 6)
        assertNotNull(sdr.headUnitInfo)
        assertFalse(KeyCode.HOME in sdr.input!!.inputSource!!.keycodes)
    }

    @Test
    fun aWholeSessionAgainstIt() = runTest {
        val rig = Rig(this, profile)
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)

        // Version 4.1 echoed; auth complete came encrypted; focus came late.
        val ready = withTimeoutOrNull(30_000) { rig.awaitStreaming() }
        assertNotNull("did not stream: ${rig.session.state.value}", ready)
        assertEquals("4.1", rig.sim.record().phoneVersion)
        assertTrue("focus came after its delay", rig.timeline.at(Mark.DISPLAY_READY)!! >= profile.behavior.focusDelayMillis)
        assertEquals(Size(1920, 1080), ready!!.format.frame)
        assertEquals(Rect(88, 180, 1744, 720), ready.format.picture)

        // The picture is acknowledged although the configuration never is.
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() && it.acksSent >= 1 } }
        delay(100)
        assertNotNull(rig.timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED))
        assertTrue("acks carry another session number", rig.session.videoAcksForOtherSession > 0)

        // A still screen for 30 s is not a stall.
        delay(30_000)
        assertTrue(rig.session.state.value is LinkState.Streaming)

        // Talk arrives as a press alone, and is delivered as such.
        rig.sim.key(KeyCode.SEARCH)
        delay(50)
        val talk = rig.log.ofType<CarEvent.Key>().filter { it.keycode == KeyCode.SEARCH }
        assertEquals(listOf(true), talk.map { it.down })

        // The microphone flows under the car's own number.
        val opened = rig.session.openMicrophone() as MicrophoneResult.Opened
        assertEquals(5, opened.sessionId)
        withTimeout(1_000) { rig.sim.awaitRecord { it.microphoneOpen } }
        assertEquals(50, rig.sim.injectMicrophone(ByteArray(640 * 50)))
        rig.session.closeMicrophone()

        // Audio, with the underflow notice the car sends.
        assertTrue(rig.session.startAudio())
        rig.session.offerAudio(ByteArray(1920), 0)
        delay(100)

        // Focus taken away and given back: a keyframe follows.
        rig.sim.setVideoFocus(false)
        delay(5_000)
        val before = rig.sim.record().frames.size
        rig.sim.setVideoFocus(true)
        withTimeout(5_000) { rig.sim.awaitRecord { r -> r.frames.drop(before).any { it.kind == FrameKind.KEYFRAME } } }

        val ignored = rig.session.ignored.value
        assertTrue("the unknown ids were counted: $ignored", ignored.unhandled >= 2)
        assertEquals("no body failed to parse: $ignored", 0, ignored.malformed)
        assertFalse(rig.session.result.isCompleted)
        assertNull(rig.sim.record().ended)
        rig.session.stop()
    }
}
