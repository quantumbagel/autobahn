// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.SpokenAnswer
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A question is never cancelled by Talk: it is answered by touch or by a spoken yes or no, matched in code. */
class PendingConfirmationTest {
    private val route = listOf(
        step(call("places_search", "query" to "garden", "near" to "Columbus")), say("Found some."),
        step(call("navigate", "destination" to "first")), say("Going."),
    )

    /** A spoken turn whose model starts a route nobody asked for, waiting at the question. */
    private suspend fun TestScope.asked(): AssistantRig {
        val r = rig(provider = ScriptedProvider(route))
        r.session.submit(UserInput.Typed("gardens in columbus"))
        r.confirmations.hold = true
        speak(r, "what about the first one?")
        assertEquals(1, r.session.pendingConfirmations)
        return r
    }

    private fun TestScope.speak(r: AssistantRig, words: String) {
        assertTrue(r.session.talk())
        val mic = r.session.mic!!
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        assertEquals(MicState.LISTENING, mic.state.value)
        mic.onAudio(AudioEvent.SpeechStarted)
        mic.onAudio(AudioEvent.SpeechEnded(words))
        runCurrent()
    }

    @Test
    fun theQuestionIsSaidAloudAndASpokenYesAnswersIt() = runTest {
        val r = asked()
        assertTrue(r.audio.spoken.single(), r.audio.spoken.single().endsWith("Yes or no?"))
        assertEquals(MicState.SPEAKING, r.session.mic!!.state.value)
        val requests = (r.provider as ScriptedProvider).requests.size

        speak(r, "Yes, please.")
        assertEquals(1, r.navigation.requests.size)
        assertEquals(0, r.session.pendingConfirmations)
        assertEquals("the reply is spoken as after any turn", "Going.", r.audio.spoken.last())
        assertEquals("the answer is no message to the model", requests + 1, (r.provider as ScriptedProvider).requests.size)
        assertFalse(r.session.messages.toString().contains("please"))
        assertFalse(r.audio.captureOpen)
    }

    @Test
    fun aSpokenNoDeclines() = runTest {
        val r = asked()
        speak(r, "no, don't do that")
        assertTrue(r.navigation.requests.isEmpty())
        assertEquals(TurnStatus.COMPLETED, r.session.lastOutcome!!.status)
        assertEquals(ResultStatus.DECLINED, r.session.lastOutcome!!.executions.single().result.status)
    }

    @Test
    fun anythingElseIsNeitherAndTheQuestionStays() = runTest {
        val r = asked()
        for (words in listOf("yes but take the scenic route", "what does that mean", "yesterday")) {
            speak(r, words)
            assertEquals(words, 1, r.session.pendingConfirmations)
            assertEquals("Please say yes or no.", r.audio.spoken.last())
            assertTrue(r.navigation.requests.isEmpty())
        }
        r.confirmations.release(ConfirmationAnswer.APPROVED)
        runCurrent()
        assertEquals("a touch still answers it", 1, r.navigation.requests.size)
    }

    @Test
    fun aTouchWhileTheAnswerIsListenedForClosesTheMicrophone() = runTest {
        val r = asked()
        assertTrue(r.session.talk())
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        assertTrue(r.audio.captureOpen)
        r.confirmations.release(ConfirmationAnswer.DECLINED)
        runCurrent()
        assertFalse(r.audio.captureOpen)
        assertEquals("Not confirmed. Nothing was done.", r.audio.spoken.last())
    }

    @Test
    fun nothingButTalkOpensTheMicrophoneForAnAnswer() = runTest {
        val r = asked()
        val before = r.audio.permissionRequests
        r.session.mic!!.onAudio(AudioEvent.PlaybackFinished)
        runCurrent()
        assertEquals("the question was said; now it waits", MicState.THINKING, r.session.mic!!.state.value)
        assertEquals(before, r.audio.permissionRequests)
        assertFalse(r.audio.captureOpen)

        // Talk twice: it listens, then stops, and the question still waits.
        assertTrue(r.session.talk())
        assertTrue(r.session.talk())
        assertEquals(MicState.THINKING, r.session.mic!!.state.value)
        assertEquals(1, r.session.pendingConfirmations)
        r.session.stop()
        runCurrent()
        assertEquals(MicState.OFF, r.session.mic!!.state.value)
        assertEquals(0, r.session.pendingConfirmations)
        assertTrue(r.navigation.requests.isEmpty())
    }

    @Test
    fun aTypedTurnsQuestionIsNotSaidAloud() = runTest {
        val r = rig(provider = ScriptedProvider(route))
        r.session.submit(UserInput.Typed("gardens in columbus"))
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Typed("what about the first one?")) }
        runCurrent()
        assertTrue(r.audio.spoken.isEmpty())
        speak(r, "yes")
        assertEquals("but it can be answered so", TurnStatus.COMPLETED, turn.await().status)
        assertEquals(1, r.navigation.requests.size)
    }

    @Test
    fun yesAndNoAreWholeAnswersInSeveralLanguages() {
        for (yes in listOf("Yes", "yeah sure", "OK", "okay, please", "go ahead", "Ja, bitte", "oui", "S\u00ed, por favor", "sim", "\u306f\u3044")) {
            assertEquals(yes, true, SpokenAnswer.of(yes))
        }
        for (no in listOf("No", "nope", "no thanks", "don't", "cancel that", "Nein danke", "non merci", "n\u00e3o", "\u3044\u3044\u3048")) {
            assertEquals(no, false, SpokenAnswer.of(no))
        }
        for (neither in listOf("", "please", "yes and no", "yes to the other one", "okay but wait", "maybe", "yesterday", "now")) {
            assertEquals(neither, null, SpokenAnswer.of(neither))
        }
    }
}
