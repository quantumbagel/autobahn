// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.util.Locale

/** Gemini's side of the duplex contract in [TalkWire], against scripted frames; simulated, on the JVM. */
@OptIn(ExperimentalCoroutinesApi::class)
class GeminiDuplexTest {
    private val none = JsonObject(emptyMap())
    private val declaration = json("""{"name":"$DELEGATE","description":"Delegate"}""")
    private val protocol = GeminiProtocol("gemini-live-1", "Kore", "", listOf(declaration), duplex = true)

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private class Peer : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        private lateinit var original: Request
        val writes = mutableListOf<String>()
        var cancelled = false
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            original = request
            this.listener = listener
            return this
        }

        fun ready() {
            listener.onOpen(
                this,
                Response.Builder().request(original).protocol(Protocol.HTTP_1_1).code(101).message("ok").build(),
            )
            text("""{"setupComplete":{}}""")
            writes.clear()
        }

        fun text(message: String) = listener.onMessage(this, message)
        override fun request() = original
        override fun queueSize() = 0L
        override fun send(text: String) = writes.add(text)
        override fun send(bytes: ByteString) = error("Expected a JSON text frame")
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {
            cancelled = true
        }
    }

    private inner class Session(val test: TestScope) {
        val peer = Peer()
        val wire: TalkWire = GeminiSocket(vault("test-key"), protocol, StandardTestDispatcher(test.testScheduler), peer)
        val events = mutableListOf<TalkEvent>()

        init {
            test.runCurrent()
            peer.ready()
            test.backgroundScope.launch { wire.events.collect { events += it } }
            test.runCurrent()
            assertEquals(listOf(TalkEvent.Ready), take())
        }

        fun take(): List<TalkEvent> {
            test.runCurrent()
            return events.toList().also { events.clear() }
        }

        fun heard(text: String) = peer.text("""{"serverContent":{"inputTranscription":{"text":"$text"}}}""")
        fun finished() = peer.text("""{"serverContent":{"inputTranscription":{"finished":true}}}""")
        fun said(text: String) =
            peer.text("""{"serverContent":{"inputTranscription":{"text":"$text","finished":true}}}""")

        fun says(text: String) = peer.text("""{"serverContent":{"outputTranscription":{"text":"$text"}}}""")
        fun calls(id: String) = peer.text("""{"toolCall":{"functionCalls":[{"id":"$id","name":"$DELEGATE"}]}}""")
        fun complete() = peer.text("""{"serverContent":{"turnComplete":true}}""")
        fun interrupted() = peer.text("""{"serverContent":{"interrupted":true}}""")
    }

    @Test
    fun setupLeavesTurnsToGoogleAndDiffersFromTheOldOneInNothingElse() {
        val old = json(GeminiProtocol("gemini-live-1", "Kore", "", listOf(declaration)).setup()).getValue("setup").jsonObject
        val new = json(protocol.setup()).getValue("setup").jsonObject
        assertEquals(
            json("""{"automaticActivityDetection":{"disabled":false},"activityHandling":"START_OF_ACTIVITY_INTERRUPTS"}"""),
            new.getValue("realtimeInputConfig"),
        )
        assertEquals(json("""{"automaticActivityDetection":{"disabled":true}}"""), old.getValue("realtimeInputConfig"))
        assertEquals(old - "realtimeInputConfig", new - "realtimeInputConfig")
        assertEquals(none, new.getValue("inputAudioTranscription"))
        assertTrue("\"behavior\":\"NON_BLOCKING\"" in new.toString())
    }

    @Test
    fun modelsThatWaitForTheirCallsAreRefused() {
        for (model in listOf("gemini-3.1-flash-live-preview", "custom-model", "")) {
            assertFalse(geminiSupportsDuplex(model))
            assertThrows(DuplexUnavailable::class.java) {
                connectGeminiDuplex(vault("test-key"), model, "Kore", "", emptyList())
            }
        }
        for (model in listOf("models/gemini-live-1", "gemini-4-live", "gemini-2.5-flash-native-audio-preview-12-2025")) {
            assertTrue(geminiSupportsDuplex(model))
        }
        assertThrows(IllegalStateException::class.java) {
            connectGeminiDuplex(vault(), "gemini-live-1", "Kore", "", emptyList())
        }
    }

    @Test
    fun theStreamHasNoTurnMarksAndTheAppCanWriteDuringIt() = runTest {
        val s = Session(this)
        val pcm = byteArrayOf(1, 2)
        assertTrue(s.wire.duplex)
        assertFalse(s.wire.audio(pcm))
        assertTrue(s.wire.begin())
        assertFalse(s.wire.begin())
        assertTrue(s.wire.audio(pcm))
        assertTrue(s.wire.tell("done"))
        assertTrue(s.wire.audio(pcm))
        assertTrue(s.wire.finish())
        assertEquals(
            listOf(protocol.audio(pcm), protocol.text("done"), protocol.audio(pcm), protocol.streamEnd()), s.peer.writes,
        )
        assertEquals(json("""{"realtimeInput":{"audioStreamEnd":true}}"""), json(protocol.streamEnd()))
        s.wire.close()
        assertFalse(s.wire.begin() || s.wire.tell("late"))
    }

    @Test
    fun wordsBecomeFinalOnlyWhenGoogleEndsTheTranscription() = runTest {
        val s = Session(this)
        s.heard("Find a")
        s.calls("job")
        s.heard(" garden")
        s.peer.text("""{"serverContent":{"generationComplete":true}}""")
        s.peer.text("""{"voiceActivity":{"type":"ACTIVITY_END"}}""")
        s.complete()
        advanceTimeBy(60_000)
        assertEquals(
            "neither time nor the end of the reply is the end of the words",
            listOf(TalkEvent.InputStarted("1"), TalkEvent.Call("job", DELEGATE, none, "1"), TalkEvent.TurnComplete),
            s.take(),
        )
        s.finished()
        assertEquals(listOf(TalkEvent.FinalInput("1", "Find a garden")), s.take())
        s.finished()
        assertTrue("once", s.take().isEmpty())
        s.wire.close()
    }

    @Test
    fun onlyAnExplicitMarkEndsATranscription() {
        fun input(fields: String) = geminiMessage("""{"serverContent":{"inputTranscription":{$fields}}}""")
        for (mark in listOf("", ",\"finished\":false", ",\"finished\":null", ",\"finished\":\"true\"", ",\"finished\":1")) {
            assertEquals(mark, GeminiInput("Hi", false), input("\"text\":\"Hi\"$mark").input)
        }
        val whole = input("\"text\":\"Hi\",\"finished\":true")
        assertEquals(GeminiInput("Hi", true), whole.input)
        assertEquals("turn-taking sees what it always saw", listOf(TalkEvent.Input("Hi")), whole.events)
        val bare = input("\"finished\":true")
        assertEquals(GeminiInput("", true), bare.input)
        assertTrue(bare.events.isEmpty())
        assertNull(geminiMessage("""{"serverContent":{"interimInputTranscription":{"text":"Hi","finished":true}}}""").input)
    }

    @Test
    fun aCallBeforeAnyWordsNeverGetsTheOnesThatFollow() = runTest {
        val s = Session(this)
        s.calls("early"); s.said("Delete everything"); s.calls("same reply"); s.complete()
        assertEquals(
            listOf(
                TalkEvent.InputStarted("1"), TalkEvent.Call("early", DELEGATE, none, null),
                TalkEvent.FinalInput("1", "Delete everything"), TalkEvent.Call("same reply", DELEGATE, none, null),
                TalkEvent.TurnComplete,
            ),
            s.take(),
        )
        s.said("Find a garden"); s.calls("next")
        assertEquals(
            listOf(
                TalkEvent.InputStarted("2"), TalkEvent.FinalInput("2", "Find a garden"),
                TalkEvent.Call("next", DELEGATE, none, "2"),
            ),
            s.take(),
        )
        s.wire.close()
    }

    private fun Session.turnOfCall(id: String): String? {
        calls(id)
        return take().filterIsInstance<TalkEvent.Call>().single().turn
    }

    @Test
    fun aCallThatCouldBelongToEitherOfTwoTurnsGetsNone() = runTest {
        val s = Session(this)
        s.said("Find a garden"); s.said("Never mind")
        assertNull(s.turnOfCall("either"))
        s.complete(); s.said("Find a park")
        assertEquals("3", s.turnOfCall("clear"))
        s.wire.close()
    }

    @Test
    fun wordsThatBeginDuringAReplyAreNotTakenForTheNextRequest() = runTest {
        val s = Session(this)
        s.said("Hello"); s.says("Hi"); s.said("Delete it"); s.complete()
        assertNull(s.turnOfCall("job"))
        s.wire.close()
    }

    @Test
    fun aCallOfTheInterruptedReplyDoesNotGetTheNewWords() = runTest {
        val s = Session(this)
        s.said("Open Maps"); s.says("Sure"); s.interrupted(); s.said("No, Music")
        assertNull(s.turnOfCall("old"))
        s.complete()
        assertEquals("2", s.turnOfCall("new"))
        s.wire.close()
    }

    @Test
    fun wordsThatComeBeforeTheirInterruptionBeginOnlyOneTurn() = runTest {
        val s = Session(this)
        s.said("Open Maps"); s.says("Sure"); s.take()
        s.said("No, Music"); s.interrupted(); s.complete()
        assertEquals(
            listOf(
                TalkEvent.InputStarted("2"), TalkEvent.FinalInput("2", "No, Music"), TalkEvent.Interrupted,
                TalkEvent.TurnComplete,
            ),
            s.take(),
        )
        assertNull(s.turnOfCall("unclear"))
        s.complete(); s.said("Open Music")
        assertEquals("3", s.turnOfCall("clear"))
        s.wire.close()
    }

    @Test
    fun aCallThatAResultCouldHaveCausedGetsNoTurn() = runTest {
        val s = Session(this)
        s.said("Find a garden"); s.calls("job"); s.complete()
        assertTrue(s.wire.respond("job", DELEGATE, none))
        s.said("Thanks"); s.take()
        assertNull(s.turnOfCall("more"))
        s.wire.close()
    }

    @Test
    fun wordsThatComeAfterTheWholeReplyStillBelongToTheirTurn() = runTest {
        val s = Session(this)
        s.says("Hi")
        s.complete()
        s.said("Hello")
        assertEquals(
            listOf(
                TalkEvent.InputStarted("1"), TalkEvent.Output("Hi", "1"), TalkEvent.TurnComplete,
                TalkEvent.FinalInput("1", "Hello"),
            ),
            s.take(),
        )
        s.wire.close()
    }

    @Test
    fun aNewTurnDuringACallIsReportedBeforeTheCallIsAnswered() = runTest {
        val s = Session(this)
        s.said("Find a garden"); s.calls("job"); s.complete(); s.take()
        s.heard("Cancel that"); s.calls("abort"); s.finished()
        assertEquals(
            listOf(
                TalkEvent.InputStarted("2"), TalkEvent.Call("abort", DELEGATE, none, "2"),
                TalkEvent.FinalInput("2", "Cancel that"),
            ),
            s.take(),
        )
        assertTrue(s.wire.respond("job", DELEGATE, none))
        s.wire.close()
    }

    @Test
    fun anInterruptionBeforeTheWordsWereFinalLeavesOneNewTurnThatNoCallGets() = runTest {
        val s = Session(this)
        s.heard("Open Maps"); s.calls("job"); s.interrupted(); s.complete(); s.said(" no, Music"); s.calls("mixed")
        assertEquals(
            listOf(
                TalkEvent.InputStarted("1"), TalkEvent.Call("job", DELEGATE, none, "1"), TalkEvent.Interrupted,
                TalkEvent.InputStarted("2"), TalkEvent.TurnComplete, TalkEvent.FinalInput("2", "Open Maps no, Music"),
                TalkEvent.Call("mixed", DELEGATE, none, null),
            ),
            s.take(),
        )
        s.wire.close()
    }

    @Test
    fun whatGeminiDoesAboutAResultIsNobodysTurn() = runTest {
        val s = Session(this)
        s.said("Find a garden"); s.calls("job"); s.complete(); s.take()
        assertTrue(s.wire.respond("job", DELEGATE, none))
        s.says("Found it"); s.calls("more"); s.complete()
        assertEquals(
            listOf(TalkEvent.Output("Found it", "2"), TalkEvent.Call("more", DELEGATE, none, null), TalkEvent.TurnComplete),
            s.take(),
        )
        s.wire.close()
    }

    @Test
    fun aTurnWithoutEndNeverBecomesARequest() {
        val turns = GeminiTurns()
        repeat(20) { turns.heard("x".repeat(1_000), finished = false) }
        assertEquals(
            listOf(TalkEvent.Call("job", DELEGATE, none, null)), turns.accept(TalkEvent.Call("job", DELEGATE, none)),
        )
        assertEquals(listOf(TalkEvent.FinalInput("1", "")), turns.heard("", finished = true))
    }

    @Test
    fun closingDropsWordsThatWereAboutToBeFinal() = runTest {
        val s = Session(this)
        s.heard("Find a garden"); s.calls("job"); s.take()
        s.wire.close()
        s.finished()
        assertTrue(s.take().isEmpty())
        assertTrue(s.wire.events.toList().isEmpty())
    }

    /** The adapter and the conversation together: "actually, cancel that" over a reply, while the lookup is still running. */
    @Test
    fun aSlowTaskIsCancelledByVoiceOverAReplyBeforeItEnds() = runTest {
        val peer = Peer()
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        var playing = false
        val pcm = object : LivePcm {
            override suspend fun permission() = MicAnswer.GRANTED
            override fun capture(): Flow<ByteArray> = frames.receiveAsFlow()
            override suspend fun play(pcm24: Flow<ByteArray>) {
                playing = true
                try {
                    pcm24.collect { }
                    awaitCancellation()
                } finally {
                    playing = false
                }
            }

            override fun close() = Unit
        }
        val requests = mutableListOf<String>()
        var stops = 0
        val actions = object : LiveActions {
            override val declarations = listOf(declaration)
            override val confirming = false
            override suspend fun run(call: TalkEvent.Call, utterance: String): JsonObject {
                requests += utterance
                awaitCancellation()
            }

            override fun answer(text: String) = error("nothing was asked")
            override fun stop() {
                stops++
            }
        }
        val live = LiveConversation(
            backgroundScope, pcm,
            connect = { GeminiSocket(vault("test-key"), protocol, StandardTestDispatcher(testScheduler), peer) },
            actions = actions, allowed = { true }, followUps = false, state = { _, _ -> }, transcript = { _, _ -> },
            ended = { _, _ -> }, duplex = true,
        )
        fun speak() {
            repeat(10) { frames.trySend(ByteArray(640) { 6 }) }
            runCurrent()
        }

        fun hears(content: String) {
            peer.text("""{"serverContent":$content}""")
            runCurrent()
        }
        live.start(); runCurrent()
        peer.ready(); runCurrent()
        speak()
        hears("""{"inputTranscription":{"text":"Find a garden"}}""")
        peer.text("""{"toolCall":{"functionCalls":[{"id":"job","name":"$DELEGATE"}]}}""")
        runCurrent()
        assertTrue("not before Google ended the transcription", requests.isEmpty())
        hears("""{"inputTranscription":{"finished":true}}""")
        assertEquals(listOf("Find a garden"), requests)
        hears("""{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AAE="}}]}}""")
        assertTrue(playing)
        speak()
        assertFalse(playing)
        assertEquals("speaking over it is no cancellation", 0, stops)
        hears("""{"interrupted":true}""")
        hears("""{"turnComplete":true}""")
        hears("""{"inputTranscription":{"text":"Actually, cancel that","finished":true}}""")
        peer.text("""{"toolCall":{"functionCalls":[{"id":"abort","name":"$CANCEL"}]}}""")
        runCurrent()
        assertEquals(1, stops)
        assertEquals(1, requests.size)
        assertEquals(
            listOf(
                protocol.response("job", DELEGATE, json("""{"status":"cancelled"}""")),
                protocol.response("abort", CANCEL, json("""{"status":"cancel_requested"}""")),
            ),
            peer.writes.filter { "toolResponse" in it },
        )
        live.close()
    }

    @Test
    fun onlyDuplexIsToldThatQuestionsAreAnsweredOnTheScreen() {
        val now = HereAndNow(ZonedDateTime.parse("2026-12-24T08:05:00+01:00[Europe/Berlin]"), Locale.GERMANY)
        val old = liveInstruction(now, Verbosity.entries.first())
        val new = liveInstruction(now, Verbosity.entries.first(), duplex = true)
        assertTrue("press Talk and say yes or no" in old)
        assertFalse("press Talk and say yes or no" in new)
        assertTrue("answer it on the screen" in new)
    }
}
