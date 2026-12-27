// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.speech.SpeechRecognizer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One turn's recognition with a fake recognizer. The platform's own is checked by `TurnTranscriberDeviceTest`. */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidTurnTranscriberTest {
    private class Recognizer(private val refuses: Boolean = false) : TurnRecognizer {
        lateinit var events: TurnEvents
        var read = true
        var finished = true
        var releases = 0

        override fun start(events: TurnEvents) {
            this.events = events
            if (refuses) throw UnsupportedOperationException()
        }

        override fun audioRead() = read

        override fun audioFinished() = finished

        override suspend fun release() {
            delay(RELEASE_MS)
            releases++
        }
    }

    private fun TestScope.begin(recognizer: Recognizer): Deferred<TurnRecognition> = async {
        recognizeTurn(recognizer, StandardTestDispatcher(testScheduler), TIMEOUT_MS) { currentTime }
    }.also { runCurrent() }

    /**
     * What a recognizer says: `begin`, `end`, `p3` a partial of three words, `s3` a segment of three words, `+50` that
     * many ms later. The words are numbered through the turn.
     */
    private fun TestScope.say(recognizer: Recognizer, trace: String) {
        var said = 0
        for (step in trace.split(' ')) when {
            step == "begin" -> recognizer.events.speechBegan()
            step == "end" -> recognizer.events.speechEnded()
            step.startsWith("p") -> recognizer.events.partial(words(0, step.drop(1).toInt()))
            step.startsWith("s") -> {
                val count = step.drop(1).toInt()
                recognizer.events.segment(" " + words(said, count))
                said += count
            }

            else -> advanceTimeBy(step.drop(1).toLong())
        }
    }

    private fun words(from: Int, count: Int) = (from until from + count).joinToString(" ") { "w$it" }

    @Test
    fun `all segments are the transcript, once the session ended and the recognizer is released`() = runTest {
        val recognizer = Recognizer()
        val turn = begin(recognizer)
        say(recognizer, "begin p2 end +50 s2 begin p3 end +50 s3")
        runCurrent()
        assertEquals("more can follow", 0, recognizer.releases)
        recognizer.events.sessionEnded()
        recognizer.events.segment("something else")
        recognizer.events.sessionEnded()
        runCurrent()
        assertFalse("still releasing", turn.isCompleted)
        val ended = turn.await()
        assertEquals(TurnStatus.RECOGNIZED, ended.status)
        assertEquals("w0 w1 w2 w3 w4", ended.text)
        assertEquals(1, recognizer.releases)
    }

    /** As a device reported complete turns. */
    @Test
    fun `a second beginning before the segment and noise at the end lose nothing`() = runTest {
        for (trace in listOf(
            "begin p5 end begin p5 +50 s5 begin p4 end +50 s4",
            "begin p5 end p5 +50 s5 begin p4 end +60 s4 begin end +120 s0",
        )) {
            val recognizer = Recognizer()
            val turn = begin(recognizer)
            say(recognizer, trace)
            recognizer.events.sessionEnded()
            val ended = turn.await()
            assertEquals(trace, TurnStatus.RECOGNIZED, ended.status)
            assertEquals(words(0, 9), ended.text)
        }
    }

    /** The first four as an overloaded device reported turns whose second sentence it had dropped. */
    @Test
    fun `words that may not be all of them are refused`() = runTest {
        for (trace in listOf(
            "begin end begin p1 end p5 +100 s5 s0",
            "begin end begin p2 end p5 +100 s5 begin end s0 s0",
            "begin end begin end p5 +100 s5",
            "begin end p1 begin p5 end p9 +100 s9",
            "begin p5 end +301 s5",
            "begin p5 end +50 s4",
            "begin p5 end +50 s5 begin",
            "begin p5 end +50 s5 p1",
            "begin p5 end",
            "begin p5 s5",
        )) {
            val recognizer = Recognizer()
            val turn = begin(recognizer)
            say(recognizer, trace)
            recognizer.events.sessionEnded()
            val ended = turn.await()
            assertEquals(trace, TurnStatus.INCOMPLETE, ended.status)
            assertNull(ended.text)
        }
    }

    @Test
    fun `lost speech ends the turn at once`() = runTest {
        val recognizer = Recognizer()
        val turn = begin(recognizer)
        say(recognizer, "begin end begin end")
        assertEquals(TurnStatus.INCOMPLETE, turn.await().status)
        assertEquals(RELEASE_MS, currentTime)
    }

    @Test
    fun `unread audio and an unsegmented result are refused`() = runTest {
        for (end in listOf<(TurnEvents) -> Unit>({ it.sessionEnded() }, { it.unsegmentedResult("") }, { it.unsegmentedResult("w0") })) {
            val recognizer = Recognizer().apply { finished = false }
            val turn = begin(recognizer)
            say(recognizer, "begin p5 end +50 s5")
            end(recognizer.events)
            val ended = turn.await()
            assertEquals(TurnStatus.INCOMPLETE, ended.status)
            assertNull(ended.text)
        }
    }

    @Test
    fun `a result without reading the supplied audio is refused`() = runTest {
        val recognizer = Recognizer().apply { read = false }
        val turn = begin(recognizer)
        recognizer.events.segment("someone in the room")
        recognizer.events.sessionEnded()
        val ended = turn.await()
        assertEquals(TurnStatus.SOURCE_IGNORED, ended.status)
        assertNull(ended.text)
    }

    @Test
    fun `speech from anywhere else ends the turn at once`() = runTest {
        val recognizer = Recognizer().apply { read = false }
        val turn = begin(recognizer)
        recognizer.events.speechBegan()
        assertEquals(TurnStatus.SOURCE_IGNORED, turn.await().status)
        assertEquals(RELEASE_MS, currentTime)
        assertEquals(1, recognizer.releases)
    }

    @Test
    fun `errors keep their code, and silence is not a failure`() = runTest {
        for ((code, status) in listOf(
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE to TurnStatus.RECOGNIZER_ERROR,
            SpeechRecognizer.ERROR_NO_MATCH to TurnStatus.NO_SPEECH,
        )) {
            val recognizer = Recognizer()
            val turn = begin(recognizer)
            say(recognizer, "begin p5 end +50 s5")
            recognizer.events.error(code)
            recognizer.events.sessionEnded()
            val ended = turn.await()
            assertEquals(status, ended.status)
            assertEquals(code, ended.errorCode)
            assertNull(ended.text)
            assertEquals(1, recognizer.releases)
        }
    }

    @Test
    fun `an ending without words is no speech`() = runTest {
        for (end in listOf<(TurnEvents) -> Unit>({ it.sessionEnded() }, { it.unsegmentedResult(" ") })) {
            val recognizer = Recognizer()
            val turn = begin(recognizer)
            end(recognizer.events)
            val ended = turn.await()
            assertEquals(TurnStatus.NO_SPEECH, ended.status)
            assertNull(ended.text)
        }
    }

    @Test
    fun `a recognizer that never answers is released at the deadline`() = runTest {
        val recognizer = Recognizer()
        val ended = begin(recognizer).await()
        assertEquals(TurnStatus.TIMED_OUT, ended.status)
        assertEquals(TIMEOUT_MS + RELEASE_MS, currentTime)
        assertEquals(1, recognizer.releases)
    }

    @Test
    fun `cancelling waits for the release`() = runTest {
        val recognizer = Recognizer()
        val turn = begin(recognizer)
        turn.cancel()
        turn.join()
        assertTrue(turn.isCancelled)
        assertEquals(1, recognizer.releases)
    }

    @Test
    fun `a refused start fails and is released`() = runTest {
        val recognizer = Recognizer(refuses = true)
        assertEquals(TurnStatus.FAILED, begin(recognizer).await().status)
        assertEquals(1, recognizer.releases)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val RELEASE_MS = 10L
    }
}
