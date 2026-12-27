// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Synthetic sound and a scripted provider; simulated, on the JVM. */
@OptIn(ExperimentalCoroutinesApi::class)
class DuplexConversationTest {
    private class Wire(override val duplex: Boolean) : TalkWire {
        val server = Channel<TalkEvent>(Channel.UNLIMITED)
        override val events = server.receiveAsFlow()
        var open = false
        var begins = 0
        var finishes = 0
        var sound = 0
        var closed = false
        val replies = mutableListOf<Pair<String, String>>()
        val news = mutableListOf<String>()
        val told = mutableListOf<String>()
        val interrupted = mutableListOf<String>()

        /** Calls the provider gave up. */
        val gone = mutableSetOf<String>()
        override fun begin(): Boolean {
            open = true
            begins++
            return true
        }

        override fun audio(pcm16: ByteArray): Boolean {
            check(open)
            sound += pcm16.size
            return !closed
        }

        override fun finish(): Boolean {
            open = false
            finishes++
            return true
        }

        override fun respond(id: String, name: String, result: JsonObject): Boolean {
            if (id in gone) return false
            replies += id to result.getValue("status").toString().trim('"')
            return true
        }

        override fun progress(id: String, name: String, result: JsonObject) = news.add(id)
        override fun tell(text: String) = told.add(text)
        override fun interrupt(response: String) = interrupted.add(response)
        override fun close() {
            closed = true
        }
    }

    private class Rig(val test: TestScope, private val duplexWire: Boolean = true) : LivePcm, LiveActions {
        val wires = mutableListOf<Wire>()
        val wire get() = wires.last()
        var frames = Channel<ByteArray>(Channel.UNLIMITED)
        var permission = MicAnswer.GRANTED
        var capturing = false
        var captures = 0
        var overlapped = false
        val heard = mutableListOf<Byte>()
        var playing = 0
        var cut = 0
        var audioClosed = false
        var failures = 0
        var speakerFails = false

        /** The speaker finishes a reply only then. */
        var drain = CompletableDeferred<Unit>()

        override val declarations = emptyList<JsonObject>()
        override var confirming = false
        override var busy = false
        val requests = mutableListOf<String>()
        val answers = mutableListOf<String>()
        var stops = 0
        var result = CompletableDeferred<JsonObject>()

        var visible = true
        val states = mutableListOf<Pair<MicState, Boolean>>()
        val mic get() = states.last().first
        val working get() = states.last().second
        val lines = mutableListOf<Pair<String, String>>()
        val said = mutableListOf<TalkNotice>()
        var endings = 0
        var notice: TalkNotice? = null
        var problem: AudioProblem? = null
        val handles = mutableListOf<String?>()

        val live = LiveConversation(
            test.backgroundScope, this,
            connect = { handles += it; Wire(duplexWire).also(wires::add) },
            actions = this, allowed = { visible }, followUps = false,
            state = { m, w -> states += m to w },
            transcript = { a, b -> lines += a to b },
            ended = { n, p -> endings++; notice = n; problem = p },
            notify = { said += it },
            duplex = true,
        )

        override suspend fun permission() = permission
        override fun capture() = flow {
            captures++
            capturing = true
            try {
                for (b in frames) emit(b)
            } finally {
                capturing = false
            }
        }

        override suspend fun play(pcm24: Flow<ByteArray>) {
            playing++
            var whole = false
            try {
                pcm24.collect {
                    if (speakerFails) throw IOException("speaker")
                    if (capturing) overlapped = true
                    heard += it[0]
                }
                drain.await()
                whole = true
            } finally {
                if (!whole) cut++
                playing--
            }
        }

        override fun failed() {
            failures++
        }

        override fun close() {
            audioClosed = true
        }

        override suspend fun run(call: TalkEvent.Call, utterance: String): JsonObject {
            requests += utterance
            return result.await()
        }

        override fun answer(text: String): Boolean = answers.add(text)
        override fun stop() {
            stops++
        }

        fun send(vararg events: TalkEvent) {
            events.forEach { wire.server.trySend(it).getOrThrow() }
            test.runCurrent()
        }

        fun start(): Rig {
            live.start()
            test.runCurrent()
            send(TalkEvent.Ready)
            assertTrue(capturing)
            hush()
            return this
        }

        fun mic(ms: Int, loud: Boolean) {
            repeat(ms / 20) { frames.trySend(ByteArray(640) { if (loud) 6 else 0 }).getOrThrow() }
            test.runCurrent()
        }

        fun speak(ms: Int = 300) = mic(ms, loud = true)
        fun hush(ms: Int = 1_000) = mic(ms, loud = false)

        /** A whole user turn, as the provider reports it. */
        fun turn(id: String, words: String) {
            speak(); hush()
            send(TalkEvent.InputStarted(id), TalkEvent.FinalInput(id, words))
        }

        fun pcm(response: String?, mark: Int = 1) = send(TalkEvent.Pcm(byteArrayOf(mark.toByte(), 0), response))
        fun delegate(id: String, turn: String?) = send(TalkEvent.Call(id, DELEGATE, obj(), turn))
        fun cancel(id: String, turn: String?) = send(TalkEvent.Call(id, CANCEL, obj(), turn))
    }

    // ------------------------------------------------------------------ sound both ways

    @Test
    fun theMicrophoneStaysOpenAndStreamsWhileAReplyPlays() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Tell a story")
        r.pcm("r1")
        r.pcm("r1", 2)
        assertEquals(1, r.playing)
        assertTrue(r.capturing)
        val before = r.wire.sound
        r.hush(200)
        assertTrue("sound goes out during the reply", r.wire.sound > before)
        assertEquals("one opening for all of it", 1, r.wire.begins)
        assertEquals(0, r.wire.finishes)
        assertEquals(MicState.LISTENING, r.mic)
        r.pcm("r1", 3)
        assertTrue(r.overlapped)
        assertEquals(listOf<Byte>(1, 2, 3), r.heard)
        assertEquals(1, r.captures)
        r.live.close()
    }

    @Test
    fun speakingOverAReplySilencesItAtOnceWithoutTheServerAndKeepsTheTask() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.pcm("r1")
        r.speak(100)
        assertEquals("nothing came from the server", 0, r.playing)
        assertEquals(1, r.cut)
        assertEquals(listOf("r1"), r.wire.interrupted)
        assertTrue(r.working)
        assertEquals(0, r.stops)
        assertEquals(MicState.HEARING_SPEECH, r.mic)
        r.pcm("r1", 9)
        r.send(TalkEvent.TurnComplete)
        r.pcm("r1", 9)
        assertEquals("nothing more of that reply", listOf<Byte>(1), r.heard)
        r.pcm("r2", 5)
        assertEquals("the next one is heard", listOf<Byte>(1, 5), r.heard)
        r.live.close()
    }

    @Test
    fun aClickDoesNotInterruptAndSpeechDoesAfterTheProviderIsDoneSending() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Tell a story")
        r.pcm("r1")
        r.send(TalkEvent.TurnComplete)
        r.speak(60)
        r.hush(200)
        assertEquals(1, r.playing)
        r.speak(120)
        assertEquals(0, r.playing)
        assertEquals(listOf("r1"), r.wire.interrupted)
        assertEquals(0, r.endings)
        r.live.close()
    }

    @Test
    fun roadNoiseAndBumpsDoNotInterruptAReplyAndSpeechOverThemDoes() = runTest {
        val r = Rig(this).start()
        fun hear(sound: DoubleArray) {
            with(Sound) { sound.pcm().packets(640) }.forEach { r.frames.trySend(it).getOrThrow() }
            runCurrent()
        }
        // The noise is known before the reply.
        hear(Sound.road(6_000, 800))
        assertEquals(MicState.LISTENING, r.mic)
        r.pcm("r1")
        hear(Sound.road(20_000, 800, seed = 2))
        repeat(10) { hear(with(Sound) { Sound.bump(20) over Sound.road(300, 800, seed = 3) }) }
        assertEquals(1, r.playing)
        assertTrue(r.wire.interrupted.isEmpty())
        hear(with(Sound) { Sound.speech(180, 3_200) over Sound.road(180, 800, seed = 4) })
        assertEquals(0, r.playing)
        assertEquals(listOf("r1"), r.wire.interrupted)
        assertEquals(MicState.HEARING_SPEECH, r.mic)
        r.live.close()
    }

    @Test
    fun theServersInterruptionStopsSoundOnly() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.pcm("r1")
        r.send(TalkEvent.Interrupted)
        r.pcm("r1", 9)
        assertEquals(0, r.playing)
        assertEquals(listOf<Byte>(1), r.heard)
        assertTrue(r.working && r.capturing)
        assertEquals(0, r.stops)
        r.live.close()
    }

    @Test
    fun soundOfNoKnownReplyIsNotPlayedAndRepliesQueueInOrder() = runTest {
        val r = Rig(this).start()
        r.pcm(null)
        assertEquals(0, r.playing)
        r.pcm("r1", 1)
        r.send(TalkEvent.TurnComplete)
        r.pcm("r2", 2)
        assertEquals("the first one is still being heard", listOf<Byte>(1), r.heard)
        r.drain.complete(Unit); runCurrent()
        assertEquals(listOf<Byte>(1, 2), r.heard)
        r.live.close()
    }

    @Test
    fun soundThatIsNeverPlayedIsBounded() = runTest {
        val r = Rig(this).start()
        r.pcm("r1")
        r.send(TalkEvent.TurnComplete)
        repeat(5) { r.send(TalkEvent.Pcm(ByteArray(1_000_000), "r2")) }
        assertEquals(TalkNotice.LIVE_AUDIO, r.notice)
        assertTrue(r.audioClosed && r.wire.closed)
    }

    // ------------------------------------------------------------------ turns and tasks

    @Test
    fun aTaskNeedsTheFinalWordsOfItsOwnTurn() = runTest {
        val r = Rig(this).start()
        r.speak(); r.hush()
        r.send(TalkEvent.InputStarted("u1"), TalkEvent.Input("Find"))
        r.delegate("job", "u1")
        assertTrue("words that are not final start nothing", r.requests.isEmpty())
        r.send(TalkEvent.FinalInput("u1", " Find a garden "))
        assertEquals(listOf("Find a garden"), r.requests)
        assertTrue(r.working)
        r.result.complete(obj("status" to "completed")); runCurrent()
        assertEquals(listOf("job" to "completed"), r.wire.replies)
        assertFalse(r.working)
        r.live.close()
    }

    @Test
    fun unboundStaleRepeatedAndWordlessCallsDoNothing() = runTest {
        val r = Rig(this).start()
        r.delegate("early", null)
        r.delegate("guess", "u1")
        r.turn("u1", "Hello")
        r.delegate("unbound", null)
        r.delegate("wrong", "u7")
        r.turn("u2", "What a day")
        r.delegate("stale", "u1")
        r.turn("u3", "")
        r.delegate("wordless", "u3")
        assertTrue(r.requests.isEmpty())
        assertEquals(
            listOf("early", "guess", "unbound", "wrong", "stale").map { it to "not_permitted" } + ("wordless" to "please_repeat"),
            r.wire.replies,
        )
        r.turn("u4", "Find a garden")
        r.delegate("job", "u4")
        r.delegate("job", "u4")
        r.delegate("twice", "u4")
        assertEquals(1, r.requests.size)
        assertEquals("a repeated name is not answered in place of the real one", listOf("twice" to "not_permitted"), r.wire.replies.drop(6))
        r.live.close()
    }

    @Test
    fun aRequestThatWasRefusedIsNotTriedAgainFromTheSameTurn() = runTest {
        val r = Rig(this).start()
        r.busy = true
        r.turn("u1", "Find a garden")
        r.delegate("a", "u1")
        r.busy = false
        r.delegate("b", "u1")
        assertTrue(r.requests.isEmpty())
        assertEquals(listOf("a" to "busy", "b" to "not_permitted"), r.wire.replies)
        r.live.close()
    }

    @Test
    fun aCallWhoseWordsNeverComeIsAnsweredAndNotRunLater() = runTest {
        val r = Rig(this).start()
        r.speak(); r.hush()
        r.send(TalkEvent.InputStarted("u1"))
        r.delegate("job", "u1")
        advanceTimeBy(5_001); runCurrent()
        assertEquals(listOf("job" to "please_repeat"), r.wire.replies)
        r.send(TalkEvent.FinalInput("u1", "Find a garden"))
        r.delegate("retry", "u1")
        assertTrue(r.requests.isEmpty())
        r.live.close()
    }

    @Test
    fun aDelayedCallAfterPausingIsNotANewRequest() = runTest {
        val r = Rig(this).start()
        r.turn("before", "Open Maps")
        r.live.press()
        runCurrent()
        assertFalse(r.capturing)
        r.delegate("late", "before")
        r.send(TalkEvent.InputStarted("closed"), TalkEvent.FinalInput("closed", "Open Music"))
        r.delegate("closedCall", "closed")
        r.live.press()
        runCurrent()
        r.delegate("stale", "before")
        assertTrue(r.requests.isEmpty())
        assertEquals(listOf("late", "closedCall", "stale").map { it to "not_permitted" }, r.wire.replies)
        r.turn("new", "Open Clock")
        r.delegate("fresh", "new")
        assertEquals(listOf("Open Clock"), r.requests)
        r.live.close()
    }

    @Test
    fun correctionsWithinOneClipCannotAuthorizeAnEarlierCall() = runTest {
        for (serverInterrupted in listOf(true, false)) {
            val r = Rig(this).start()
            r.speak(); r.hush(400)
            r.send(TalkEvent.InputStarted("u1"))
            r.delegate("old", "u1")
            if (serverInterrupted) r.send(TalkEvent.Interrupted) else r.speak()
            r.send(TalkEvent.FinalInput("u1", "Open Maps, no, Music"))
            r.delegate("late", "u1")
            assertEquals(listOf("old" to "please_repeat", "late" to "not_permitted"), r.wire.replies)
            assertTrue(r.requests.isEmpty())
            r.live.close()
        }
    }

    @Test
    fun aCorrectionBeforeTheWordsAreFinalReplacesTheRequest() = runTest {
        val r = Rig(this).start()
        r.speak(); r.hush()
        r.send(TalkEvent.InputStarted("u1"))
        r.delegate("old", "u1")
        r.speak(); r.hush()
        r.send(TalkEvent.InputStarted("u2"), TalkEvent.FinalInput("u1", "Open Maps"))
        assertTrue(r.requests.isEmpty())
        assertEquals(listOf("old" to "please_repeat"), r.wire.replies)
        r.send(TalkEvent.FinalInput("u2", "No, open Music"))
        r.delegate("new", "u2")
        assertEquals(listOf("No, open Music"), r.requests)
        r.live.close()
    }

    @Test
    fun aRunningTaskBlocksNeitherTheNextTurnNorItsCancellation() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.turn("u2", "How are you?")
        r.pcm("r2")
        assertEquals("talking goes on during the task", 1, r.playing)
        assertTrue(r.working)
        r.turn("u3", "Actually, cancel that and find a park")
        val old = r.result
        r.result = CompletableDeferred()
        r.cancel("abort", "u3")
        r.delegate("other", "u3")
        assertEquals(1, r.stops)
        assertEquals(listOf("job" to "cancelled", "abort" to "cancel_requested"), r.wire.replies)
        assertEquals(2, r.requests.size)
        r.cancel("self", "u3")
        assertEquals("a turn does not cancel its own request", 1, r.stops)
        old.complete(obj("status" to "late")); runCurrent()
        assertFalse("the late result is dropped", r.wire.replies.any { it.second == "late" })
        r.result.complete(obj("status" to "completed")); runCurrent()
        assertEquals("other" to "completed", r.wire.replies.last())
        r.live.close()
    }

    @Test
    fun nothingButACancelRequestOfItsOwnTurnStopsATask() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.cancel("unbound", null)
        r.wire.gone += "job"
        r.send(TalkEvent.Cancel(setOf("job")))
        r.live.press(); runCurrent()
        assertFalse("Talk closes the microphone", r.capturing)
        assertTrue("and not the task", r.working)
        assertEquals(0, r.stops)
        r.result.complete(obj("status" to "completed")); runCurrent()
        assertEquals(listOf(lateResult(obj("status" to "completed"))), r.wire.told)
        r.live.close()
    }

    // ------------------------------------------------------------------ questions

    @Test
    fun nothingHeardAnswersAWaitingQuestion() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Delete my playlist")
        r.delegate("job", "u1")
        r.confirming = true
        r.live.question(ConsequenceKind.DELETE_CONTENT)
        assertEquals(listOf("job"), r.wire.news)
        r.turn("u2", "Yes")
        r.delegate("sneaky", "u2")
        r.live.press(); runCurrent()
        r.live.press(); runCurrent()
        assertTrue(r.capturing)
        r.hush()
        assertTrue(TalkNotice.CONFIRMATION_PENDING in r.said)
        r.turn("u3", "Yes")
        assertTrue(r.answers.isEmpty())
        assertTrue(r.confirming && r.working)
        assertEquals(1, r.requests.size)
        assertEquals("sneaky" to "busy", r.wire.replies.single())
        assertEquals(0, r.stops)
        r.live.close()
    }

    // ------------------------------------------------------------------ Talk, Stop and what ends it

    @Test
    fun talkSilencesThenClosesThenOpensTheMicrophone() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Tell a story")
        r.pcm("r1")
        r.live.press(); runCurrent()
        assertEquals(0, r.playing)
        assertTrue(r.capturing)
        r.live.press(); runCurrent()
        assertFalse(r.capturing)
        assertFalse(r.live.capturing)
        assertEquals(1, r.wire.finishes)
        assertEquals(MicState.OFF, r.mic)
        r.pcm("r2")
        assertEquals(MicState.SPEAKING, r.mic)
        r.live.press(); runCurrent()
        assertEquals(0, r.playing)
        assertTrue(r.capturing)
        r.hush(20)
        assertEquals(2, r.wire.begins)
        assertEquals(1, r.wires.size)
        assertEquals(0, r.endings)
        r.live.close()
    }

    @Test
    fun stopIsLocalAndFinalAndLateEventsDoNothing() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.pcm("r1")
        r.live.close()
        assertEquals(1, r.stops)
        assertTrue(r.wire.closed && r.audioClosed)
        runCurrent()
        assertFalse(r.capturing)
        assertEquals(0, r.playing)
        assertEquals(null, r.notice)
        r.send(TalkEvent.InputStarted("u2"), TalkEvent.FinalInput("u2", "Open Maps"))
        r.delegate("late", "u2")
        r.pcm("r2")
        r.result.complete(obj("status" to "completed")); runCurrent()
        r.live.press(); r.live.close(); runCurrent()
        assertEquals(1, r.requests.size)
        assertTrue(r.wire.replies.isEmpty())
        assertEquals(1, r.endings)
        assertEquals(1, r.captures)
    }

    @Test
    fun hidingTalkClosesTheMicrophoneOnTheNextSound() = runTest {
        val r = Rig(this).start()
        val before = r.wire.sound
        r.visible = false
        r.speak(20)
        assertFalse(r.capturing)
        assertEquals("not even that sound leaves", before, r.wire.sound)
        assertEquals(1, r.endings)
    }

    @Test
    fun deniedPermissionConnectsNowhere() = runTest {
        for ((answer, problem) in listOf(
            MicAnswer.DENIED to AudioProblem.PERMISSION_DENIED, MicAnswer.NEEDS_PHONE to AudioProblem.PERMISSION_NEEDS_PHONE,
        )) {
            val r = Rig(this)
            r.permission = answer
            r.live.start(); runCurrent()
            assertEquals(problem, r.problem)
            assertTrue(r.wires.isEmpty())
            assertEquals(0, r.captures)
        }
    }

    @Test
    fun aWireThatTakesTurnsIsRefusedAndNotUsedInstead() = runTest {
        val r = Rig(this, duplexWire = false)
        r.live.start(); runCurrent()
        assertEquals(TalkNotice.LIVE_SETUP, r.notice)
        assertTrue(r.wire.closed)
        assertEquals(1, r.wires.size)
        assertEquals(0, r.captures)
    }

    @Test
    fun anUnreachableProviderIsNotReportedAsAReasonToListenOtherwise() = runTest {
        for (event in listOf(TalkEvent.Failed, TalkEvent.Refused)) {
            val r = Rig(this)
            r.live.start(); runCurrent()
            r.send(event)
            assertEquals(TalkNotice.LIVE_CONNECTION, r.notice)
        }
    }

    @Test
    fun brokenSoundEndsTheTalkingAndNotTheTask() = runTest {
        val speaker = Rig(this).start()
        speaker.turn("u1", "Find a garden")
        speaker.delegate("job", "u1")
        speaker.speakerFails = true
        speaker.pcm("r1")
        val microphone = Rig(this).start()
        microphone.turn("u1", "Find a garden")
        microphone.delegate("job", "u1")
        microphone.frames.close(IOException("microphone")); runCurrent()
        for (r in listOf(speaker, microphone)) {
            assertEquals(TalkNotice.LIVE_AUDIO, r.notice)
            assertEquals(1, r.failures)
            assertEquals(0, r.stops)
            assertFalse(r.capturing)
        }
    }

    @Test
    fun aSilentMicrophoneStreamAndASilentPersonAreBothBounded() = runTest {
        val stalled = Rig(this).start()
        advanceTimeBy(20_001); runCurrent()
        assertEquals("it delivers nothing at all", TalkNotice.LIVE_AUDIO, stalled.notice)

        val quiet = Rig(this).start()
        repeat(46) { quiet.hush(); advanceTimeBy(1_000); runCurrent() }
        assertEquals(TalkNotice.LIVE_NO_SPEECH, quiet.notice)
        assertFalse(quiet.capturing)
    }

    @Test
    fun aConversationEndsAfterFiveMinutesAndItsTaskDoesNot() = runTest {
        val r = Rig(this).start()
        r.turn("u0", "Find a garden")
        r.delegate("job", "u0")
        repeat(299) { r.speak(100); r.hush(); advanceTimeBy(1_000); runCurrent() }
        assertEquals(0, r.endings)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(TalkNotice.LIVE_TIMED_OUT, r.notice)
        assertEquals(0, r.stops)
    }

    // ------------------------------------------------------------------ connections

    @Test
    fun aLostConnectionClosesTheMicrophoneReplaysNothingAndTellsTheResultLater() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.send(TalkEvent.Resumable("h-1"))
        r.delegate("job", "u1")
        r.send(TalkEvent.Failed)
        assertEquals(TalkNotice.LIVE_RECONNECTING, r.said.last())
        assertFalse(r.capturing)
        assertTrue(r.working)
        r.send(TalkEvent.Ready)
        assertEquals(listOf(null, "h-1"), r.handles)
        assertEquals(TalkNotice.LIVE_RESUMED, r.said.last())
        assertEquals("the microphone stays closed", 1, r.captures)
        r.send(TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "Find a garden"))
        r.delegate("again", "u1")
        assertEquals("nobody spoke on this connection", 1, r.requests.size)
        assertEquals(listOf("again" to "not_permitted"), r.wire.replies)
        r.result.complete(obj("status" to "completed")); runCurrent()
        assertEquals(listOf(lateResult(obj("status" to "completed"))), r.wire.told)
        assertEquals(0, r.stops)

        r.live.press(); runCurrent()
        r.result = CompletableDeferred()
        r.turn("u1", "Open Maps")
        r.delegate("job", "u1")
        assertEquals("names of calls are not reused in a conversation", 1, r.requests.size)
        r.delegate("job-2", "u1")
        assertEquals(listOf("Find a garden", "Open Maps"), r.requests)
        r.live.close()
    }

    @Test
    fun aProviderThatStaysAwayEndsTheTalkingOnly() = runTest {
        val r = Rig(this).start()
        r.turn("u1", "Find a garden")
        r.delegate("job", "u1")
        r.send(TalkEvent.Failed)
        repeat(20) { r.wire.server.trySend(TalkEvent.Failed); runCurrent(); advanceTimeBy(3_000); runCurrent() }
        assertEquals(TalkNotice.LIVE_CONNECTION, r.notice)
        assertEquals(1, r.endings)
        assertEquals(0, r.stops)
        assertTrue(r.wires.size in 5..14)
    }

    // ------------------------------------------------------------------ captions

    @Test
    fun captionsPairWordsWithTheirReplyAndLeaveOutWhatWasCutOff() = runTest {
        val r = Rig(this).start()
        r.speak(); r.hush()
        r.send(TalkEvent.InputStarted("u1"), TalkEvent.Output("Hi", "r1"), TalkEvent.TurnComplete)
        assertTrue("the words come first", r.lines.isEmpty())
        r.send(TalkEvent.FinalInput("u1", "Hello"))
        assertEquals(listOf("Hello" to "Hi"), r.lines)
        r.turn("u2", "Tell a story")
        r.send(TalkEvent.Output("Once upon", "r2"))
        r.pcm("r2")
        r.speak()
        r.send(TalkEvent.Output(" a time", "r2"), TalkEvent.Interrupted)
        assertEquals(listOf("Hello" to "Hi", "Tell a story" to ""), r.lines)
        r.live.close()
    }

    @Test
    fun theVoiceDetectorMeasuresSamplesAndNotPackets() {
        for (size in listOf(64, 640, 3_200, 32_000)) {
            val detector = VoiceDetector()
            fun feed(ms: Int, level: Int) {
                var left = ms * 32
                while (left > 0) {
                    detector.accept(ByteArray(minOf(size, left)) { level.toByte() })
                    left -= size
                }
            }
            feed(1_000, 0)
            assertFalse("$size", detector.speaking)
            feed(200, 6)
            assertTrue("$size", detector.speaking)
            feed(800, 0)
            assertTrue("$size", detector.speaking)
            feed(200, 0)
            assertFalse("$size", detector.speaking)
        }
    }
}
