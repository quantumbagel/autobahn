// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session's side of the Talk lifecycle: work that was asked for but had not started yet when Stop, End or a
 * disconnect came (a finished utterance whose turn is still queued on the session's dispatcher, a typed message
 * queued the same way) must never start afterwards, and nothing reopens the microphone.
 */
class CaptureLifecycleTest {
    private fun TestScope.listeningRig(provider: ScriptedProvider): AssistantRig {
        val r = rig(provider = provider)
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        return r
    }

    private val releases: Map<String, AssistantRig.() -> Unit> = mapOf(
        "stop" to { session.stop() },
        "end" to { session.end() },
        "disconnect" to { session.onDisconnect() },
    )

    @Test
    fun anUtteranceWhoseTurnHadNotStartedWhenStopEndOrDisconnectCameNeverReachesTheProvider() = runTest {
        for ((how, release) in releases) {
            val provider = ScriptedProvider(listOf(say("It is noon.")))
            val r = listeningRig(provider)
            // The recognizer's result: the microphone closes and the turn is queued on the session's dispatcher.
            r.session.mic!!.onAudio(AudioEvent.SpeechEnded("what time is it"))
            r.release()
            settle()
            assertEquals("$how: the queued voice turn reached the provider", 0, provider.requests.size)
            assertFalse("$how: busy", r.session.busy)
            assertFalse("$how: capture", r.audio.captureOpen)
            assertTrue("$how: nothing spoken", r.audio.spoken.isEmpty())
            assertEquals(MicState.OFF, r.session.mic!!.state.value)
        }
    }

    @Test
    fun aTypedTurnStartedBeforeStopEndOrDisconnectButNotYetRunNeverReachesTheProvider() = runTest {
        for ((how, release) in releases) {
            val provider = ScriptedProvider(listOf(say("Done.")))
            val r = rig(provider = provider)
            r.session.startTurn(UserInput.Typed("put the clock left"))
            r.release()
            settle()
            assertEquals("$how: the queued typed turn reached the provider", 0, provider.requests.size)
        }
    }

    @Test
    fun releasingCaptureDropsAPendingOrOpenCaptureButKeepsTheTurnAndItsReply() = runTest {
        // Listening: dropped, nothing interrupted.
        val provider = ScriptedProvider(listOf(say("It is noon.")))
        val r = listeningRig(provider)
        r.session.releaseCapture()
        assertFalse(r.audio.captureOpen)
        assertEquals(MicState.OFF, r.session.mic!!.state.value)
        // A late capture start of the dropped request is closed again; a late grant opens nothing.
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        assertFalse(r.audio.captureOpen)

        // Requesting: the abandoned request is closed at the port too.
        r.session.talk()
        val closes = r.audio.log.count { it == "close" }
        r.session.releaseCapture()
        assertEquals(closes + 1, r.audio.log.count { it == "close" })
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        assertFalse(r.audio.captureOpen)

        // Thinking: the turn and its spoken reply are kept.
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("what time is it"))
        r.session.releaseCapture()
        settle()
        assertEquals(1, provider.requests.size)
        assertEquals(listOf("It is noon."), r.audio.spoken)
    }

    @Test
    fun whileCaptureIsNotAllowedTalkIsRefusedAndALatePermissionAnswerOpensNothing() = runTest {
        val r = rig()
        val mic = r.session.mic!!
        var allowed = false
        mic.captureAllowed = { allowed }
        assertFalse("Talk refused while the surface is off screen", r.session.talk())
        assertEquals(MicState.OFF, mic.state.value)
        assertEquals(0, r.audio.permissionRequests)

        allowed = true
        assertTrue(r.session.talk())
        allowed = false
        mic.onAudio(AudioEvent.PermissionGranted)
        assertFalse("opened while not allowed", r.audio.captureOpen)
        assertEquals(MicState.OFF, mic.state.value)

        allowed = true
        r.session.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        allowed = false
        mic.onAudio(AudioEvent.CaptureStarted)
        assertFalse("a capture that starts while not allowed is closed at once", r.audio.captureOpen)
        assertEquals(MicState.OFF, mic.state.value)
    }

    @Test
    fun aNewTurnAfterStopStillRuns() = runTest {
        val provider = ScriptedProvider(listOf(say("It is noon.")))
        val r = listeningRig(provider)
        r.session.stop()
        r.session.startTurn(UserInput.Typed("what time is it"))
        settle()
        assertEquals(1, provider.requests.size)
    }
}
