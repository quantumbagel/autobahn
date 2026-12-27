// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.session.FailureWords
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-10 and F-08: every turn ends in a terminal state with a typed failure, shown and (for a voice turn) said. */
class ProviderFailureTest {
    /** Answers each request with the next behaviour: throw, emit one event, or hang. */
    private class Behaviours(vararg steps: suspend (ModelSink) -> Unit) : ModelProvider {
        private val queue = ArrayDeque(steps.toList())
        var requests = 0

        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            requests++
            queue.removeFirst()(sink)
        }
    }

    private fun say(text: String): suspend (ModelSink) -> Unit = { s ->
        s.emit(ModelEvent.TextDelta(text))
        s.emit(ModelEvent.EndOfTurn)
    }

    private fun fail(kind: FailureKind, status: Int? = null): suspend (ModelSink) -> Unit =
        { s -> s.emit(ModelEvent.Failure(kind, "synthetic", status)) }

    @Test
    fun aProviderClientThatThrowsEndsTheTurnWithATypedFailureAndTalkIsUsableAgain() = runTest {
        val provider = Behaviours({ throw IllegalArgumentException("the endpoint must be https") }, say("Hello."))
        val r = rig(provider = provider)
        val turns = ArrayList<TurnOutcome>()
        r.session.addTurnListener { turns += it }

        val out = r.session.submit(UserInput.Typed("hello"))

        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertEquals(TurnFailure(FailureKind.INTERNAL), out.failure)
        assertEquals("the turn listener heard the end of the turn", listOf(out), turns)
        assertFalse("Talk is not left busy", r.session.busy)
        assertEquals(MicState.OFF, r.session.mic!!.state.value)
        assertEquals(TurnStatus.COMPLETED, r.session.submit(UserInput.Typed("again")).status)
    }

    @Test
    fun aThrowingProviderOnAVoiceTurnReleasesTheMicrophoneAndSaysWhatFailed() = runTest {
        val r = rig(provider = Behaviours({ throw IllegalStateException("parser bug") }))
        voiceTurn(r, "what time is it")
        val out = r.session.lastOutcome!!
        assertEquals(FailureKind.INTERNAL, out.failure?.kind)
        assertFalse(r.audio.captureOpen)
        assertEquals(listOf(FailureWords.spoken(TurnFailure(FailureKind.INTERNAL))), r.audio.spoken)
    }

    @Test
    fun eachProviderFailureKindReachesTheOutcomeAndAVoiceTurnSaysItBriefly() = runTest {
        val kinds = listOf(
            FailureKind.AUTH to 401, FailureKind.NOT_FOUND to 404, FailureKind.RATE_LIMITED to 429,
            FailureKind.SERVER_ERROR to 503, FailureKind.MALFORMED_RESPONSE to null, FailureKind.TOO_LARGE to null,
            FailureKind.NETWORK to null, FailureKind.CANCELLED to 499,
        )
        for ((kind, status) in kinds) {
            val r = rig(provider = Behaviours(fail(kind, status)))
            voiceTurn(r, "find a garden")
            val out = r.session.lastOutcome!!
            assertEquals("$kind", TurnStatus.PROVIDER_FAILED, out.status)
            assertEquals("$kind", TurnFailure(kind, status), out.failure)
            assertEquals("$kind is said aloud", listOf(FailureWords.spoken(TurnFailure(kind, status))), r.audio.spoken)
            assertTrue("$kind: the spoken line is short", r.audio.spoken.single().length <= 80)
            assertEquals(1, (r.provider as Behaviours).requests)
        }
        // Every kind has its own words.
        val words = FailureKind.entries.map { FailureWords.spoken(TurnFailure(it)) }
        assertEquals(FailureKind.entries.size - 1, words.toSet().size) // INTERNAL and SCRIPT_EXHAUSTED share one
    }

    @Test
    fun theSessionsOwnRoundBoundIsATimeoutFailure() = runTest {
        val r = rig(provider = Behaviours({ awaitCancellation() }), limits = SessionLimits(providerTimeoutMs = 2_000))
        voiceTurn(r, "slow question")
        val out = r.session.lastOutcome!!
        assertEquals(TurnStatus.TIMED_OUT, out.status)
        assertEquals(TurnFailure(FailureKind.TIMEOUT), out.failure)
        assertEquals(listOf(FailureWords.spoken(TurnFailure(FailureKind.TIMEOUT))), r.audio.spoken)
    }

    @Test
    fun aTypedTurnThatFailsShowsTheFailureButSpeaksNothing() = runTest {
        val r = rig(provider = Behaviours(fail(FailureKind.AUTH, 401)))
        val out = r.session.submit(UserInput.Typed("hello"))
        assertEquals(FailureKind.AUTH, out.failure?.kind)
        assertTrue(r.audio.spoken.isEmpty())
        assertEquals(MicState.OFF, r.session.mic!!.state.value)
    }

    private fun kotlinx.coroutines.test.TestScope.voiceTurn(
        r: dev.quantumbagel.autobahn.assistant.fake.AssistantRig,
        words: String
    ) {
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded(words))
        settle()
    }
}
