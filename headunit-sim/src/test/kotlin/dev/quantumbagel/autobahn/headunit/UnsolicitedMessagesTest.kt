// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.CONTROL_CHANNEL
import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.MediaId
import dev.quantumbagel.autobahn.link.message.NavFocus
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Messages the phone has no use for never end a session: unknown ids on known channels, notifications it did not ask
 * for, "unexpected message" answers and bodies that do not parse are counted in `CarSession.ignored` and passed over.
 */
class UnsolicitedMessagesTest {
    @Test
    fun unknownAndUnsolicitedMessagesAreCountedAndIgnored() = runTest {
        val rig = Rig(this)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        withTimeout(5_000) { rig.sim.awaitRecord { it.videoFrames.isNotEmpty() } }
        testScheduler.advanceTimeBy(100)
        val p = rig.sim.profile
        val before = rig.session.ignored.value

        // Unknown ids on every channel the phone opened (bodies are small protobuf, as a real notification's).
        val body = byteArrayOf(0x08, 0x01)
        rig.sim.sendMessage(CONTROL_CHANNEL, 0x0018, body)
        rig.sim.sendMessage(CONTROL_CHANNEL, 0x001A, ByteArray(0))
        rig.sim.sendMessage(p.displayService, 0x8009, body)
        rig.sim.sendMessage(p.displayService, MediaId.VIDEO_FOCUS_REQUEST, body) // a head unit's own focus request
        rig.sim.sendMessage(p.inputService, 0x8004, body)
        rig.sim.sendMessage(p.audioService, 0x8009, body)
        rig.sim.sendMessage(p.microphoneService, 0x8009, body)
        rig.sim.sendMessage(p.sensorService, 0x8009, body)
        // "Unexpected message" (Google's receiver: it had no use for something) on control and on the display.
        rig.sim.sendMessage(CONTROL_CHANNEL, ControlId.UNEXPECTED_MESSAGE, ByteArray(0))
        rig.sim.sendMessage(p.displayService, ControlId.UNEXPECTED_MESSAGE, ByteArray(0))
        // Notifications nobody asked for.
        rig.sim.sendMessage(p.audioService, MediaId.AUDIO_UNDERFLOW, byteArrayOf(0x08, 0x00))
        rig.sim.sendMessage(CONTROL_CHANNEL, ControlId.AUDIO_FOCUS_NOTIFICATION, AudioFocusNotification(AudioFocusNotification.LOSS, unsolicited = true).encode())
        rig.sim.sendMessage(CONTROL_CHANNEL, ControlId.NAV_FOCUS_NOTIFICATION, NavFocus(ControlId.NAV_FOCUS_NOTIFICATION, NavFocus.NATIVE).encode())
        // Known ids whose bodies do not parse.
        rig.sim.sendMessage(p.displayService, MediaId.VIDEO_FOCUS_NOTIFICATION, byteArrayOf(0x0A, 0x7F))
        rig.sim.sendMessage(p.inputService, 0x8001, byteArrayOf(0x1A, 0x7F))
        rig.sim.sendMessage(p.sensorService, 0x8003, byteArrayOf(0x1A, 0x7F))
        testScheduler.advanceTimeBy(100)

        val after = rig.session.ignored.value
        assertEquals("unknown ids and unexpected-message answers: $after", before.unhandled + 10, after.unhandled)
        assertEquals("bodies that do not parse: $after", before.malformed + 3, after.malformed)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertTrue(rig.session.state.value is LinkState.Streaming)
        // And the picture still flows.
        val frames = rig.sim.record().frames.size
        assertEquals(VideoResult.Sent, rig.session.offerVideo(SyntheticEncoder.frame("after", true), false, true, 9_000_000))
        withTimeout(1_000) { rig.sim.awaitRecord { it.frames.size > frames } }
        rig.session.stop()
    }

    @Test
    fun anUnknownControlMessageBeforeTheVersionRequestIsIgnored() = runTest {
        val rig = Rig(this, faults = HeadUnitFaults(unknownBeforeVersion = true))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        withTimeout(30_000) { rig.awaitStreaming() }
        assertEquals(1, rig.session.ignored.value.unhandled)
        rig.session.stop()
    }
}
