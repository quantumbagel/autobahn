// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.Pointer
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.AudioResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Something is broken off in the middle: a reply that is being sent, the whole session, or the car's input. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class InterruptedLinkTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun aReplyInterruptedWhileItIsSentLeavesTheConnectionWhole() = runTest {
        val link = MemoryLink.pair()
        val phone = StallingLink(link.phone)
        val rig = Rig(this, flavor.profile, link = link, phone = phone).start()
        rig.awaitStreaming()
        assertTrue(rig.session.startAudio())
        assertEquals(AudioResult.Sent, rig.session.offerAudio(ByteArray(1_920), 0))

        phone.stall()
        val reply = backgroundScope.launch { rig.session.offerAudio(ByteArray(1_920), 20_000) }
        runCurrent()
        reply.cancel()
        runCurrent()
        phone.resume()
        rig.session.stopAudio()
        delay(1_000)

        val frame = SyntheticEncoder.frame("after", keyframe = true)
        assertEquals(VideoResult.Sent, rig.session.offerVideo(frame, isConfig = false, isKeyframe = true, timestampMicros = 1))
        delay(1_000)
        assertFalse("ended: ${rig.session.state.value}", rig.session.result.isCompleted)
        assertTrue("the car can still read it", rig.sim.record().videoFrames.any { "after" in it.userData.joinToString() })
        rig.session.stop()
    }

    @Test
    fun aSessionCancelledDuringABlockedWriteClosesTheLinkAtOnce() = runTest {
        val link = MemoryLink.pair()
        val phone = StallingLink(link.phone)
        val owner: CoroutineScope = backgroundScope + Job()
        val rig = Rig(this, flavor.profile, link = link, phone = phone).start(owner)
        rig.awaitStreaming()
        phone.stall()
        backgroundScope.launch { rig.session.startAudio() }
        runCurrent()
        rig.sessionJob.cancel()
        runCurrent()
        assertTrue(rig.sessionJob.isCompleted)
        assertTrue(phone.isClosed)
        assertTrue(rig.session.result.isCompleted)
        owner.cancel()
    }

    @Test
    fun aCarThatClosesItsInputIsSaidToHaveNone() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        rig.sim.touch(TouchAction.DOWN, 0, listOf(Pointer(400, 300, 0)))
        delay(100)
        assertEquals(1, rig.log.ofType<CarEvent.Touch>().size)
        assertEquals(null, (rig.session.state.value as LinkState.Streaming).hint)

        rig.sim.sendMessage(flavor.profile.inputService, ControlId.CHANNEL_CLOSE_NOTIFICATION, ByteArray(0), control = true)
        delay(100)
        assertEquals(DiagnosisCode.INPUT_NOT_WORKING, (rig.session.state.value as LinkState.Streaming).hint?.code)
        assertEquals(1, rig.log.ofType<CarEvent.Hint>().size)
        assertFalse("the picture goes on", rig.session.result.isCompleted)
        rig.session.stop()
    }
}
