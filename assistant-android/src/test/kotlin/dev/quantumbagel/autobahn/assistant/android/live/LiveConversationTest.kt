// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveConversationTest {
    private class Rig(val test: TestScope, follow: Boolean = false) : LivePcm, TalkWire, LiveActions {
        val server = Channel<TalkEvent>(Channel.UNLIMITED)
        private val frames = Channel<ByteArray>(Channel.UNLIMITED)
        override val events = server.receiveAsFlow()
        override val declarations = emptyList<JsonObject>()
        override var confirming = false
        var visible = true
        var captures = 0
        var playing = false
        var capturing = false
        var connections = 0
        var stops = 0
        var mic = MicState.OFF
        var working = false
        var closed = false
        var notice: TalkNotice? = null
        val spoken = mutableListOf<String>()
        val replies = mutableMapOf<String, JsonObject>()
        val answer = CompletableDeferred<JsonObject>()
        val drain = CompletableDeferred<Unit>()
        val lines = mutableListOf<Pair<String, String>>()
        val live = LiveConversation(
            test.backgroundScope,
            this,
            { handles += it; connections++; this },
            this,
            { visible },
            follow,
            { m, active -> mic = m; working = active },
            { a, b -> lines.add(a to b) },
            { n, _ -> notice = n; closed = true },
            { said += it })

        /** The handle each connection was made with, and what was said about the conversation meanwhile. */
        val handles = mutableListOf<String?>()
        val said = mutableListOf<TalkNotice>()
        val told = mutableListOf<String>()
        override fun tell(text: String): Boolean = told.add(text)
        var failures = 0
        override fun failed() {
            failures++
        }

        override suspend fun permission() = MicAnswer.GRANTED
        override fun capture() = flow {
            assertFalse(playing)
            captures++
            capturing = true
            try {
                for (b in frames) emit(b)
            } finally {
                capturing = false
            }
        }

        override suspend fun play(pcm24: Flow<ByteArray>) {
            assertFalse(capturing)
            playing = true
            try {
                pcm24.collect { }; drain.await()
            } finally {
                playing = false
            }
        }

        override fun begin() = true
        override fun audio(pcm16: ByteArray) = true
        override fun finish() = true
        override fun respond(id: String, name: String, result: JsonObject): Boolean {
            replies[id] = result
            return true
        }

        val news = mutableListOf<Pair<String, JsonObject>>()
        override fun progress(id: String, name: String, result: JsonObject) = news.add(id to result)

        override fun close() = Unit
        override fun stop() {
            stops++
        }

        val answers = mutableListOf<String>()
        override fun answer(text: String): Boolean {
            answers.add(text)
            confirming = false
            return true
        }

        override suspend fun run(call: TalkEvent.Call, utterance: String): JsonObject {
            spoken.add(utterance)
            return answer.await()
        }

        fun send(vararg events: TalkEvent) {
            events.forEach { server.trySend(it).getOrThrow() }
            test.runCurrent()
        }

        fun start() {
            live.start()
            send(TalkEvent.Ready)
            assertTrue(capturing)
        }

        fun hear(sound: DoubleArray) {
            with(Sound) { sound.pcm().packets(640) }.forEach { frames.trySend(it).getOrThrow() }
            test.runCurrent()
        }

        fun say(text: String) {
            frames.trySend(ByteArray(3200) { 6 })
            frames.trySend(ByteArray(28800))
            test.runCurrent()
            assertFalse(capturing)
            send(TalkEvent.Input(text))
        }
    }

    @Test
    fun ordinarySpeechDoesNotContactAgentAndWaitsForPlaybackDrain() = runTest {
        val r = Rig(this, follow = true)
        r.start()
        r.say("Hello")
        r.send(TalkEvent.Output("Hi"), TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertEquals(MicState.SPEAKING, r.mic)
        assertTrue(r.playing)
        assertFalse(r.capturing)
        assertTrue(r.spoken.isEmpty())
        r.drain.complete(Unit)
        runCurrent()
        assertEquals(listOf("Hello" to "Hi"), r.lines)
        assertEquals(2, r.captures)
        assertEquals(1, r.connections)
        r.live.close()
    }

    @Test
    fun steadyNoiseAloneCannotOpenAToolTurn() = runTest {
        val r = Rig(this)
        r.start()
        r.hear(Sound.road(7_000, 800))
        assertEquals(TalkNotice.LIVE_NO_SPEECH, r.notice)
        assertFalse(r.capturing)
        r.send(TalkEvent.Input("Swap the windows"), TalkEvent.Call("noise", DELEGATE, obj()))
        assertTrue(r.spoken.isEmpty())
        assertTrue(r.closed)
    }

    @Test
    fun aRequestEndsDespiteBumpsButNotInAPause() = runTest {
        val r = Rig(this)
        r.start()
        r.hear(Sound.speech(1_430, 3_000) + Sound.quiet(700))
        assertTrue(r.capturing)
        assertEquals(MicState.HEARING_SPEECH, r.mic)
        r.hear(Sound.speech(1_430, 3_000) + Sound.quiet(700))
        assertTrue(r.capturing)
        repeat(2) { r.hear(Sound.bump(20)) }
        assertFalse(r.capturing)
        r.send(TalkEvent.Input("Find a garden"), TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        assertEquals(listOf("Find a garden"), r.spoken)
        r.live.close()
    }

    @Test
    fun manualModeLeavesMicOffAndIgnoresLateCallbacksAfterStop() = runTest {
        val r = Rig(this)
        r.start(); r.say("hello")
        r.drain.complete(Unit)
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertEquals(MicState.OFF, r.mic)
        r.live.close()
        r.send(TalkEvent.Ready, TalkEvent.Call("late", DELEGATE, obj()))
        assertTrue(r.spoken.isEmpty())
        assertEquals(1, r.captures)
    }

    @Test
    fun speculativeSpeechCannotBecomeTheResultEvenWhenTheTaskEndsMidSentence() = runTest {
        val r = Rig(this)
        r.start(); r.say("Check the schedule")
        r.send(TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.Output("I'm looking"), TalkEvent.Pcm(byteArrayOf(1, 2)))
        assertFalse(r.playing)
        r.answer.complete(obj("status" to "not_done")); runCurrent()
        r.send(TalkEvent.Output(" it up"), TalkEvent.Pcm(byteArrayOf(3, 4)), TalkEvent.TurnComplete)
        assertFalse(r.playing)
        assertEquals(listOf("Check the schedule" to ""), r.lines)
        r.send(TalkEvent.Output("Search isn't available."), TalkEvent.Pcm(byteArrayOf(5, 6)), TalkEvent.TurnComplete)
        assertTrue(r.playing)
        assertEquals("" to "Search isn't available.", r.lines.last())
        r.live.close()
    }

    @Test
    fun conversationContinuesWhileAgentRunsAndCancelStopsOnlyItsTask() = runTest {
        val r = Rig(this)
        r.start(); r.say("Find a garden")
        r.send(TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        assertTrue(r.working)
        assertEquals(listOf("Find a garden"), r.spoken)
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.say("Never mind")
        r.send(TalkEvent.Call("abort", CANCEL, obj()))
        assertFalse(r.working)
        assertEquals(1, r.stops)
        assertEquals(obj("status" to "cancelled"), r.replies["job"])
        assertEquals(obj("status" to "cancel_requested"), r.replies["abort"])
        r.answer.complete(obj("status" to "late")); runCurrent()
        assertFalse(r.closed)
        assertEquals(obj("status" to "cancelled"), r.replies["job"])
        r.live.close()
    }

    @Test
    fun remoteCancellationInvalidatesOneCallAndNoAudioMeansNoActions() = runTest {
        val r = Rig(this)
        r.start()
        r.send(TalkEvent.Call("unsolicited", DELEGATE, obj()))
        assertTrue(r.spoken.isEmpty())
        r.say("Look it up")
        r.send(TalkEvent.Call("first", DELEGATE, obj()), TalkEvent.Call("second", DELEGATE, obj()))
        assertEquals(1, r.spoken.size)
        r.send(TalkEvent.Cancel(setOf("first")))
        assertEquals(1, r.stops)
        assertFalse(r.replies.containsKey("first"))
        r.live.close()
    }

    @Test
    fun interruptReleasesSpeakerBeforeStartingAnotherCapture() = runTest {
        val r = Rig(this)
        r.start(); r.say("Tell a story")
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)))
        assertTrue(r.playing)
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        assertFalse(r.playing)
        r.send(TalkEvent.Pcm(byteArrayOf(3, 4)), TalkEvent.Interrupted)
        assertTrue(r.capturing)
        r.live.close()
    }

    @Test
    fun lossOfVisibilityOrConfirmationPreventsAutomaticReopening() = runTest {
        for (hidden in listOf(true, false)) {
            val r = Rig(this, follow = true)
            r.start(); r.say("Hello")
            r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
            r.confirming = !hidden
            r.visible = !hidden
            r.drain.complete(Unit); runCurrent()
            assertEquals(1, r.captures)
            assertFalse(r.capturing)
            r.live.close()
        }
    }

    /** A task runs and its question waits, with the microphone closed. */
    private fun TestScope.asking(follow: Boolean = false): Rig {
        val r = Rig(this, follow)
        r.start(); r.say("Delete my playlist")
        r.send(TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        r.confirming = true
        assertTrue(r.working)
        return r
    }

    @Test
    fun aSpokenAnswerIsMatchedByItsTranscriptAndNothingTheModelSaysCounts() = runTest {
        val r = asking()
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.say("Ye")
        r.send(
            TalkEvent.Input("s"), TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.Output("Deleted!"),
            TalkEvent.Call("sneaky", DELEGATE, obj()),
        )
        assertFalse("its reply is not played", r.playing)
        assertEquals(obj("status" to "not_permitted"), r.replies["sneaky"])
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf("Yes"), r.answers)
        assertEquals("Yes" to "", r.lines.last())
        assertTrue("the task goes on", r.working)
        r.send(TalkEvent.TurnComplete)
        r.answer.complete(obj("status" to "completed")); runCurrent()
        assertEquals(obj("status" to "completed"), r.replies["job"])
        assertEquals("once", 1, r.answers.size)
        r.live.close()
    }

    @Test
    fun aWaitingQuestionIsToldWhileTheTaskGoesOn() = runTest {
        val r = asking()
        r.live.question(ConsequenceKind.DELETE_CONTENT)
        assertEquals(listOf("job" to questionResponse(ConsequenceKind.DELETE_CONTENT)), r.news)
        assertFalse("the call itself is not answered yet", "job" in r.replies)
        assertTrue(r.working)
        r.live.close()
        r.live.question(ConsequenceKind.DELETE_CONTENT)
        assertEquals(1, r.news.size)
    }

    @Test
    fun aServerThatDropsTheCallDuringAnAnswerDoesNotStopTheTask() = runTest {
        val r = asking()
        r.live.press(); runCurrent()
        r.send(TalkEvent.Cancel(setOf("job")))
        r.say("yes")
        r.send(TalkEvent.TurnComplete)
        assertEquals(listOf("yes"), r.answers)
        assertEquals(0, r.stops)
        r.answer.complete(obj("status" to "completed")); runCurrent()
        assertFalse("nothing is sent for a call it forgot", "job" in r.replies)
        assertFalse(r.closed)
        r.live.close()
    }

    @Test
    fun aQuestionThatComesUpMidSentenceDropsTheSentenceAndKeepsTheTask() = runTest {
        val r = Rig(this, follow = true)
        r.start(); r.say("Delete my playlist")
        r.send(TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.confirming = true
        r.say("and then")
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertFalse(r.closed)
        assertFalse(r.playing)
        assertTrue(r.answers.isEmpty())
        assertEquals(0, r.stops)
        assertTrue(r.working)
        assertEquals("only a press listens for the answer", 2, r.captures)
        r.live.close()
    }

    @Test
    fun aSecondPressEndsListeningForTheAnswerAndSilenceLeavesTheQuestion() = runTest {
        val r = asking()
        r.live.press(); runCurrent()
        r.live.press(); runCurrent()
        assertFalse(r.capturing)
        assertFalse(r.closed)
        assertTrue(r.working)
        r.live.press(); runCurrent()
        r.say("")
        advanceTimeBy(5_001); runCurrent()
        assertTrue(r.answers.isEmpty())
        assertTrue(r.confirming)
        assertEquals(MicState.OFF, r.mic)
        r.live.close()
    }

    @Test
    fun lateTranscriptForDelegationSurvivesTheTurnBoundary() = runTest {
        val r = Rig(this)
        r.start(); r.say("")
        r.send(TalkEvent.Call("before", DELEGATE, obj()))
        r.send(TalkEvent.Input("Search for gardens"), TalkEvent.TurnComplete)
        advanceTimeBy(351)
        assertEquals(listOf("Search for gardens"), r.spoken)
        r.live.close()
    }

    @Test
    fun serverCannotRearmCaptureOrIssueActionsAfterTheReply() = runTest {
        val r = Rig(this, follow = true)
        r.start(); r.say("Hello")
        r.confirming = true
        r.drain.complete(Unit)
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        r.confirming = false
        r.send(TalkEvent.Call("late", DELEGATE, obj()), TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertEquals(1, r.captures)
        assertTrue(r.spoken.isEmpty())
        r.live.close()
    }

    @Test
    fun aDroppedConnectionIsResumedWithoutTheMicrophoneAndItsTaskIsReportedLater() = runTest {
        val r = Rig(this, follow = true)
        r.start(); r.say("Put Maps beside Music")
        r.send(TalkEvent.Resumable("h-1"), TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        r.send(TalkEvent.Failed)
        assertEquals(listOf(TalkNotice.LIVE_RECONNECTING), r.said)
        assertTrue("the task goes on", r.working)
        assertEquals(0, r.stops)
        r.live.press(); runCurrent()
        assertFalse("a press while it reconnects ends nothing", r.closed)
        r.send(TalkEvent.Ready)
        assertEquals(listOf(null, "h-1"), r.handles)
        assertEquals("the microphone stays closed", 1, r.captures)
        assertEquals(MicState.OFF, r.mic)
        assertFalse("nothing the person said is lost", TalkNotice.LIVE_RESUMED in r.said)

        r.answer.complete(obj("status" to "completed")); runCurrent()
        assertFalse("its call went with the old connection", "job" in r.replies)
        assertEquals(listOf(lateResult(obj("status" to "completed"))), r.told)
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertTrue("and Gemini says it", r.playing)
        r.drain.complete(Unit); runCurrent()
        assertEquals(1, r.captures)
        assertFalse(r.closed)
        r.live.close()
    }

    @Test
    fun whatWasBeingSaidWhenItDroppedIsAskedForAgain() = runTest {
        val r = Rig(this)
        r.start()
        r.send(TalkEvent.Resumable("h-1"), TalkEvent.Failed)
        assertFalse(r.capturing)
        assertEquals(1, r.failures)
        r.send(TalkEvent.Ready)
        assertEquals(TalkNotice.LIVE_RESUMED, r.said.last())
        assertEquals(1, r.captures)
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.say("Hello")
        r.send(TalkEvent.Failed)
        r.send(TalkEvent.Ready)
        assertEquals("nothing had come of it yet", TalkNotice.LIVE_RESUMED, r.said.last())
        assertEquals(2, r.said.count { it == TalkNotice.LIVE_RESUMED })
        r.live.close()
    }

    @Test
    fun aConnectionGoogleEndsIsReplacedOnceNobodySpeaks() = runTest {
        val r = Rig(this)
        r.start()
        r.send(TalkEvent.Resumable("h-1"), TalkEvent.GoAway)
        assertEquals(1, r.connections)
        r.say("Hello")
        r.send(TalkEvent.Pcm(byteArrayOf(1, 2)), TalkEvent.TurnComplete)
        assertTrue(r.playing)
        assertEquals(1, r.connections)
        r.drain.complete(Unit); runCurrent()
        r.send(TalkEvent.Ready)
        assertEquals(listOf(null, "h-1"), r.handles)
        assertEquals(MicState.OFF, r.mic)
        assertTrue("nothing to tell the person", r.said.isEmpty())
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.live.close()
    }

    @Test
    fun aConversationGoogleForgotStartsAnewAndOneThatStaysAwayEndsWithoutItsTask() = runTest {
        val r = Rig(this)
        r.start(); r.say("Look it up")
        r.send(TalkEvent.Resumable("old"), TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        r.send(TalkEvent.Failed)
        r.send(TalkEvent.Refused)
        advanceTimeBy(1_001); runCurrent()
        assertEquals(listOf(null, "old", null), r.handles)
        r.send(TalkEvent.Ready)
        assertFalse(r.closed)

        r.send(TalkEvent.Failed)
        repeat(20) { r.send(TalkEvent.Failed); advanceTimeBy(3_000); runCurrent() }
        assertTrue(r.closed)
        assertEquals(TalkNotice.LIVE_CONNECTION, r.notice)
        assertEquals("the person did not stop it", 0, r.stops)
        assertTrue(r.connections in 6..14)
    }

    @Test
    fun talkPressedWhileNobodyAnswersLeavesGeminiAndKeepsTheTask() = runTest {
        val r = Rig(this)
        r.start(); r.say("Look it up")
        r.send(TalkEvent.Call("job", DELEGATE, obj()), TalkEvent.TurnComplete)
        r.send(TalkEvent.Failed)
        r.live.press(); runCurrent()
        assertFalse("the first try is still out", r.closed)
        r.send(TalkEvent.Failed)
        r.live.press(); runCurrent()
        assertEquals(TalkNotice.LIVE_UNREACHABLE, r.notice)
        assertEquals(0, r.stops)
    }

    @Test
    fun aRefusedOrMissingServerAtTheStartEndsAtOnceAndIsToldApart() = runTest {
        for ((event, notice) in listOf(
            TalkEvent.Refused to TalkNotice.LIVE_CONNECTION, TalkEvent.Failed to TalkNotice.LIVE_UNREACHABLE,
        )) {
            val r = Rig(this)
            r.live.start()
            r.send(event)
            assertEquals(notice, r.notice)
            assertEquals(1, r.connections)
            assertEquals(0, r.captures)
        }
    }

    @Test
    fun stalledSetupIsBoundedAndCannotRestart() = runTest {
        val r = Rig(this)
        r.live.start(); runCurrent()
        advanceTimeBy(20_001)
        r.send(TalkEvent.Ready)
        assertEquals(TalkNotice.LIVE_UNREACHABLE, r.notice)
        assertEquals(0, r.captures)
    }
}
