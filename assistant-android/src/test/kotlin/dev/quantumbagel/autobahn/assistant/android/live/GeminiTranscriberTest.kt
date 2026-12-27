// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

import org.junit.Test
import java.io.IOException
import kotlin.math.PI
import kotlin.math.sin

/**
 * [GeminiSocket] with a [TurnTranscriber]: turns come from the microphone's sound, and words are final once the local
 * recognizer and Google agree. Google never sends its finished mark here. Scripted frames and synthetic sound, on the JVM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GeminiTranscriberTest {
    private val none = JsonObject(emptyMap())
    private val protocol = GeminiProtocol("gemini-live-1", "Kore", "", emptyList(), duplex = true)

    /** 20 ms of a 200 Hz tone, which is a whole number of periods. */
    private val voiced = ByteArray(FRAME).also {
        for (i in 0 until FRAME / 2) {
            val sample = (4_000 * sin(2 * PI * 200 * i / 16_000)).toInt()
            it[2 * i] = sample.toByte()
            it[2 * i + 1] = (sample shr 8).toByte()
        }
    }

    private class Peer : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        private lateinit var original: Request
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
        }

        fun text(message: String) = listener.onMessage(this, message)
        override fun request() = original
        override fun queueSize() = 0L
        override fun send(text: String) = true
        override fun send(bytes: ByteString) = error("Expected a JSON text frame")
        override fun close(code: Int, reason: String?) = true
        override fun cancel() = Unit
    }

    /** [stubborn]: the recognizer ignores cancellation and still gives its result. */
    private inner class Session(val test: TestScope, stubborn: Boolean = false) {
        val peer = Peer()

        /** Copies: the socket wipes a clip when its recognition ends. */
        val clips = mutableListOf<ByteArray>()
        private val results = mutableListOf<CompletableDeferred<String?>>()
        var cancelled = 0
        private val events = mutableListOf<TalkEvent>()
        val wire: TalkWire = GeminiSocket(
            vault("test-key"), protocol, StandardTestDispatcher(test.testScheduler), peer,
            transcriber = TurnTranscriber { pcm ->
                clips += pcm.copyOf()
                val result = CompletableDeferred<String?>()
                results += result
                if (stubborn) {
                    withContext(NonCancellable) { result.await() }
                } else {
                    try {
                        result.await()
                    } catch (e: CancellationException) {
                        cancelled++
                        throw e
                    }
                }
            },
        )

        init {
            test.runCurrent()
            peer.ready()
            test.backgroundScope.launch { wire.events.collect { events += it } }
            assertEquals(listOf(TalkEvent.Ready), take())
            assertTrue(wire.begin())
        }

        fun take(): List<TalkEvent> {
            test.runCurrent()
            return events.toList().also { events.clear() }
        }

        private fun sound(ms: Int, frame: (Int) -> ByteArray) {
            repeat(ms / 20) { assertTrue(wire.audio(frame(it))) }
            test.runCurrent()
        }

        /** With a gap of 100 ms every 2 s, as speech has: a tone that never stops is noise. */
        fun speak(ms: Int = 100) = sound(ms) { if (it % 100 in 90..94) ByteArray(FRAME) else voiced }
        fun quiet(ms: Int = 900) = sound(ms) { ByteArray(FRAME) }
        fun utter() {
            speak()
            quiet()
        }

        fun recognizes(text: String?, clip: Int = results.lastIndex) {
            results[clip].complete(text)
            test.runCurrent()
        }

        fun recognizerBreaks() {
            results.last().completeExceptionally(IllegalStateException("no recognizer"))
            test.runCurrent()
        }

        fun heard(text: String) = peer.text("""{"serverContent":{"inputTranscription":{"text":"$text"}}}""")
        fun says(text: String) = peer.text("""{"serverContent":{"outputTranscription":{"text":"$text"}}}""")
        fun calls(id: String) = peer.text("""{"toolCall":{"functionCalls":[{"id":"$id","name":"$DELEGATE"}]}}""")
        fun complete() = peer.text("""{"serverContent":{"turnComplete":true}}""")
        fun interrupted() = peer.text("""{"serverContent":{"interrupted":true}}""")
    }

    private fun started(turn: String) = TalkEvent.InputStarted(turn)
    private fun final(turn: String, text: String) = TalkEvent.FinalInput(turn, text)
    private fun call(id: String, turn: String?) = TalkEvent.Call(id, DELEGATE, none, turn)

    @Test
    fun googleFirstThenTheRecognizerGivesOneFinal() = runTest {
        val s = Session(this)
        s.speak(); s.heard("Find a"); s.quiet(); s.heard(" garden"); s.calls("job")
        assertEquals(listOf(started("1"), call("job", "1")), s.take())
        s.recognizes("Find a garden")
        assertEquals(listOf(final("1", "Find a garden")), s.take())
        s.heard(" garden"); s.complete(); s.quiet()
        assertEquals("once", listOf(TalkEvent.TurnComplete), s.take())
        assertEquals(1, s.clips.size)
        s.wire.close()
    }

    @Test
    fun theRecognizerFirstThenGoogleGivesOneFinal() = runTest {
        val s = Session(this)
        s.utter(); s.recognizes("Find a garden")
        assertEquals("Google has not agreed yet", listOf(started("1")), s.take())
        s.heard("Find a")
        assertTrue("half of it is not agreement", s.take().isEmpty())
        s.heard(" garden")
        assertTrue("a matching partial can still change", s.take().isEmpty())
        s.calls("job"); s.heard(" garden"); s.complete()
        assertEquals("once", listOf(final("1", "Find a garden"), call("job", "1"), TalkEvent.TurnComplete), s.take())
        s.wire.close()
    }

    @Test
    fun caseSpacingAndPunctuationAfterAWordDoNotMatter() = runTest {
        for ((local, google) in listOf(
            "Find a garden." to " find A  GARDEN?",
            "Set it to 1.5, please" to "set it to 1.5 please!",
        )) {
            val s = Session(this)
            s.utter(); s.heard(google); s.recognizes(" $local ")
            s.calls("job")
            assertEquals("the local words are the ones used", listOf(started("1"), final("1", local), call("job", "1")), s.take())
            s.wire.close()
        }
    }

    @Test
    fun wordsThatDifferAreNeverFinal() = runTest {
        for ((local, google) in listOf(
            "Cancel" to "Cancel that",
            "Cancel that" to "Cancel",
            "Do not call Anna" to "Do call Anna",
            "Set it to 1.5" to "Set it to 15",
        )) {
            for (localFirst in listOf(false, true)) {
                val s = Session(this)
                s.utter()
                if (localFirst) s.recognizes(local)
                s.heard(google)
                if (!localFirst) s.recognizes(local)
                s.calls("job"); s.complete()
                advanceTimeBy(60_000)
                assertEquals(
                    "$local / $google, local first: $localFirst",
                    listOf(started("1"), call("job", "1"), TalkEvent.TurnComplete), s.take(),
                )
                s.wire.close()
            }
        }
    }


    @Test
    fun wordsThatOnlyBeginTheSameAreNotFinal() = runTest {
        for (localFirst in listOf(false, true)) {
            val s = Session(this)
            s.utter()
            if (localFirst) s.recognizes("Cancel")
            s.heard("Cancel")
            if (!localFirst) s.recognizes("Cancel")
            s.heard(" nothing")
            s.calls("job")
            assertEquals("local first: $localFirst", listOf(started("1"), call("job", "1")), s.take())
            s.wire.close()
        }
    }

    @Test
    fun aRecognizerWithoutAResultEndsTheTurnBlank() = runTest {
        val failures = listOf<Session.() -> Unit>(
            { recognizes(null) },
            { recognizes("  ") },
            { recognizerBreaks() },
            { test.advanceTimeBy(4_500) },
        )
        failures.forEachIndexed { i, fail ->
            val s = Session(this)
            s.utter(); s.heard("Find a garden")
            assertEquals("$i", listOf(started("1")), s.take())
            s.fail()
            assertEquals("$i", listOf(final("1", "")), s.take())
            s.recognizes("Find a garden"); s.heard("Find a garden")
            assertTrue("$i: nothing afterwards", s.take().isEmpty())
            s.wire.close()
        }
    }

    @Test
    fun theClipHasTheOnsetAndEndsAfter900MsOfQuiet() = runTest {
        val s = Session(this)
        s.speak(80); s.quiet(200)
        assertTrue("too short for speech", s.take().isEmpty())
        s.wire.finish(); s.wire.begin()

        s.speak()
        assertEquals(listOf(started("1")), s.take())
        s.quiet(880)
        assertTrue(s.clips.isEmpty())
        s.quiet(20)
        val lead = ByteArray(300 * MS)
        val onset = ByteArray(100 * MS) { voiced[it % FRAME] }
        assertArrayEquals(lead + onset + ByteArray(900 * MS), s.clips.single())
        s.wire.close()
    }

    @Test
    fun aShorterPauseStaysInTheSameTurnAndClip() = runTest {
        val s = Session(this)
        s.speak(); s.heard("Do not"); s.quiet(880); s.speak(); s.heard(" call Anna"); s.quiet()
        assertEquals((400 + 880 + 100 + 900) * MS, s.clips.single().size)
        s.recognizes("Do not call Anna")
        s.calls("job")
        assertEquals(listOf(started("1"), final("1", "Do not call Anna"), call("job", "1")), s.take())
        s.wire.close()
    }

    @Test
    fun closingTheMicrophoneDropsTheTurn() = runTest {
        for (stubborn in listOf(false, true)) {
            val s = Session(this, stubborn)
            s.utter(); s.heard("Find a garden")
            assertTrue(s.wire.finish())
            s.recognizes("Find a garden"); s.heard("Find a garden")
            assertEquals("while it was recognized", listOf(started("1")), s.take())

            assertTrue(s.wire.begin())
            s.speak(); s.heard("Find a shop")
            assertTrue(s.wire.finish())
            assertTrue(s.wire.begin())
            s.quiet()
            assertEquals("while it was spoken", listOf(started("2")), s.take())
            assertEquals(1, s.clips.size)

            s.utter(); s.heard("Find a park"); s.recognizes("Find a park")
            s.calls("ambiguous")
            assertEquals(listOf(started("3"), final("3", "Find a park"), call("ambiguous", null)), s.take())
            s.wire.close()
        }
    }

    @Test
    fun aResultFromBeforeTheSpeechResumedIsStale() = runTest {
        for (stubborn in listOf(false, true)) {
            val s = Session(this, stubborn)
            s.utter(); s.heard("Find a garden"); s.speak()
            assertEquals(listOf(started("1"), started("2")), s.take())
            if (!stubborn) assertEquals(1, s.cancelled)
            s.heard("Never mind")
            // Even if it fits what Google heard in the new turn.
            s.recognizes("Never mind", clip = 0)
            assertTrue(s.take().isEmpty())
            s.quiet(); s.recognizes("Never mind", clip = 1); s.calls("either")
            assertEquals(listOf(final("2", "Never mind"), call("either", null)), s.take())
            s.wire.close()
        }
    }

    @Test
    fun closingOrLosingTheConnectionDropsTheResult() = runTest {
        for (stubborn in listOf(false, true)) {
            for (lost in listOf(false, true)) {
                val s = Session(this, stubborn)
                s.utter(); s.heard("Find a garden"); s.take()
                if (lost) s.peer.listener.onFailure(s.peer, IOException("gone"), null) else s.wire.close()
                assertEquals(if (lost) listOf(TalkEvent.Failed) else emptyList<TalkEvent>(), s.take())
                if (!stubborn) assertEquals(1, s.cancelled)
                s.recognizes("Find a garden"); s.heard("Find a garden")
                assertTrue(s.take().isEmpty())
                assertTrue(s.wire.events.toList().isEmpty())
                assertFalse(s.wire.audio(voiced))
            }
        }
    }

    @Test
    fun anUtteranceLongerThanTheClipIsNotRecognizedAtAll() = runTest {
        val s = Session(this)
        // With 400 ms from the onset back and 900 ms of quiet, this is exactly 30 s.
        s.speak(28_800); s.quiet()
        assertEquals(30_000 * MS, s.clips.single().size)
        s.recognizes("All of it"); s.heard("All of it")
        s.calls("job"); s.complete()
        assertEquals(listOf(started("1"), final("1", "All of it"), call("job", "1"), TalkEvent.TurnComplete), s.take())

        s.speak(28_820); s.heard("Do not cancel"); s.quiet()
        assertEquals("not cut to size", 1, s.clips.size)
        assertEquals(listOf(started("2"), final("2", "")), s.take())

        s.utter(); s.heard("Find a park"); s.recognizes("Find a park")
        assertEquals(1_300 * MS, s.clips.last().size)
        s.calls("ambiguous")
        assertEquals(listOf(started("3"), final("3", "Find a park"), call("ambiguous", null)), s.take())
        s.wire.close()
    }

    @Test
    fun lateWordsOfOneTurnAreNotBorrowedByTheNext() = runTest {
        val s = Session(this)
        s.utter(); s.speak(); s.heard("Delete it"); s.quiet()
        s.recognizes("Find a park", clip = 1); s.heard(" Find a park"); s.calls("either"); s.complete()
        assertEquals(
            listOf(started("1"), started("2"), call("either", null), TalkEvent.TurnComplete), s.take(),
        )
        s.utter(); s.heard("Find a garden"); s.recognizes("Find a garden"); s.calls("clear")
        assertEquals(listOf(started("3"), final("3", "Find a garden"), call("clear", "3")), s.take())
        s.wire.close()
    }


    @Test
    fun aRequestSpokenOverAReplyGetsItsCall() = runTest {
        val s = Session(this)
        s.utter(); s.heard("Open Maps"); s.recognizes("Open Maps"); s.says("Sure"); s.take()
        s.speak(); s.interrupted(); s.complete(); s.heard("No, Music"); s.quiet(); s.recognizes("No, Music")
        s.calls("new")
        assertEquals(
            listOf(
                started("2"), TalkEvent.Interrupted, TalkEvent.TurnComplete, final("2", "No, Music"), call("new", "2"),
            ),
            s.take(),
        )
        s.wire.close()
    }


    @Test
    fun aCallThatCouldBeFromBeforeThePauseGetsNoTurn() = runTest {
        val s = Session(this)
        s.utter(); s.heard("Mute the music")
        assertTrue(s.wire.finish())
        assertTrue(s.wire.begin())
        s.speak(); s.heard("Find a garden"); s.calls("late")
        assertEquals(listOf(started("1"), started("2"), call("late", null)), s.take())
        s.wire.close()
    }

    private companion object {
        /** Bytes of 16 kHz mono PCM16 in a millisecond. */
        const val MS = 32
        const val FRAME = 20 * MS
    }
}
