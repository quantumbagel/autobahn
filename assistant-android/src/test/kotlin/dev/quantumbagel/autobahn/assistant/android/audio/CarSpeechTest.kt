// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import kotlin.math.abs

/** The car's microphone through the port and the pipe to a recognizer the test plays. Synthetic sound, virtual time. */
class CarSpeechTest {
    /** Sends 20 ms of sound every 20 ms: [script] as milliseconds of speech and, negative, of none, then none for good. */
    private class Microphone(private val noise: Int, private vararg val script: Int) {
        var opens = 0
        var open = false

        /** The car opened it and sends nothing. */
        var stalled = false

        /** Nothing comes any more after [script], though the microphone stays open. */
        var breaksOff = false

        /** Once after so many milliseconds of [script], the sound is late by [LATE_MS]. */
        var lateAt = -1
        private val random = Random(1)

        private fun packet(level: Int) = ByteArray(640).also { bytes ->
            for (i in bytes.indices step 2) {
                val sample = (random.nextInt(2 * level + 1) - level)
                bytes[i] = sample.toByte()
                bytes[i + 1] = (sample shr 8).toByte()
            }
        }

        fun sound(): Flow<ByteArray> = flow {
            opens++
            open = true
            try {
                if (stalled) awaitCancellation()
                var sent = 0
                for (ms in script) for (at in 0 until abs(ms) step 20) {
                    if (sent == lateAt) delay(LATE_MS)
                    sent += 20
                    // Words have gaps between them.
                    send(if (ms > 0 && at % 400 < 280) 8_000 else noise)
                }
                if (breaksOff) awaitCancellation()
                while (true) send(noise)
            } finally {
                open = false
            }
        }

        private suspend fun FlowCollector<ByteArray>.send(level: Int) {
            emit(packet(level))
            delay(20)
        }

        companion object {
            const val LATE_MS = 2_000L
        }
    }

    private class Pipe(private val phone: Phone) : AudioPipe {
        override val write = ByteArrayOutputStream()
        var ended = false
        override fun unread() = if (phone.reads) 0 else write.size()
        override fun closeRead() = Unit
        override fun closeWrite() {
            ended = true
        }
    }

    private class Recognizer(val mode: RecognitionMode, val pipe: Pipe, val says: SegmentListener) {
        var released = false

        fun stretch(words: String) {
            says.onSpeechBegin()
            says.onSpeechEnd()
            says.onSegment(words)
        }
    }

    private class Phone(vararg val modes: RecognitionMode) : SuppliedAudioPlatform {
        var reads = true
        val started = ArrayList<Recognizer>()
        override fun has(mode: RecognitionMode) = mode in modes
        override fun pipe() = Pipe(this)
        override fun listen(mode: RecognitionMode, pipe: AudioPipe, format: PcmFormat, listener: SegmentListener): Listening {
            val r = Recognizer(mode, pipe as Pipe, listener)
            started += r
            return Listening { r.released = true }
        }
    }

    private class Talk(scope: TestScope, val car: Microphone, val phone: Phone = Phone(RecognitionMode.ON_DEVICE)) {
        val events = ArrayList<AudioEvent>()
        private val post = scope.backgroundScope.poster()
        private val sink = object : PcmSink {
            override fun begin(format: PcmFormat) = Unit
            override suspend fun write(chunk: ByteArray) = Unit
            override fun end() = Unit
            override fun abort() = Unit
        }
        val port = CarAudioPort(
            CarAudioSeam(car::sound, PcmFormat(16_000, 1), sink),
            PipedPcmRecognizer(phone, scope.backgroundScope, post, StandardTestDispatcher(scope.testScheduler)),
            null, FakePermission(), scope.backgroundScope, post, FakeFocus(),
        ).also { it.events = events::add }
        val recognizer get() = phone.started.last()

        fun press() {
            port.requestPermission()
            port.openCapture()
        }

        fun assertReleased() {
            assertTrue(port.captureClosed)
            assertFalse("the car's microphone is open", car.open)
            assertTrue("a recognizer is still held", phone.started.all { it.released })
        }
    }

    @Test
    fun `a pause inside a request keeps the microphone, and the end of it closes the microphone before any answer`() = runTest {
        // In a parked car, and over the noise of a road.
        for (noise in listOf(60, 1_400)) {
            val talk = Talk(this, Microphone(noise, -800, 1_600, -1_200, 1_000))
            talk.press()
            settle(4_600)
            assertTrue("noise $noise: cut off while speaking", talk.car.open)
            assertEquals("noise $noise: the pause wasn't told, or not its end", listOf(false, true, false), talk.events.filterIsInstance<AudioEvent.Quiet>().map { it.now })
            talk.recognizer.stretch("take me to")
            settle(2_600)
            assertFalse("noise $noise: still open after the request", talk.car.open)
            settle(400)
            assertTrue("noise $noise: the recognizer was not told that this is all", talk.recognizer.pipe.ended)
            assertFalse(talk.port.captureClosed)
            talk.recognizer.stretch("Kowalczyk Street")
            talk.recognizer.says.onSessionEnd()
            settle()
            assertEquals(AudioEvent.SpeechEnded("take me to Kowalczyk Street"), talk.events.last())
            talk.assertReleased()
        }
    }

    @Test
    fun `final words that came during the pause are used as it ends, unless something was heard since`() = runTest {
        for (more in listOf(false, true)) {
            val talk = Talk(this, Microphone(60, -400, 1_600))
            talk.press()
            settle(2_600)
            talk.recognizer.stretch("take me to Kowalczyk Street")
            if (more) talk.recognizer.says.onHearing("and")
            settle(700)
            assertTrue("the pause got shorter", talk.car.open && talk.events.none { it is AudioEvent.SpeechEnded })
            settle(400)
            assertFalse(talk.car.open)
            assertEquals(!more, talk.events.last() == AudioEvent.SpeechEnded("take me to Kowalczyk Street"))
            if (more) {
                talk.recognizer.stretch("and call Sam")
                talk.recognizer.says.onSessionEnd()
                settle()
                assertEquals(AudioEvent.SpeechEnded("take me to Kowalczyk Street and call Sam"), talk.events.last())
            }
            talk.assertReleased()
        }
    }

    @Test
    fun `nobody speaking ends without words, also over noise`() = runTest {
        for (noise in listOf(60, 1_400)) {
            val talk = Talk(this, Microphone(noise))
            talk.press()
            settle(6_500)
            assertTrue("noise $noise", talk.car.open)
            settle(1_000)
            assertFalse("noise $noise", talk.car.open)
            talk.recognizer.says.onSessionEnd()
            settle()
            assertEquals(AudioEvent.SpeechEnded(""), talk.events.last())
            talk.assertReleased()
        }
    }

    @Test
    fun `a missing language hands the same capture to the installed service from its beginning, and later ones at once`() = runTest {
        val phone = Phone(RecognitionMode.ON_DEVICE, RecognitionMode.RECOGNIZER_SERVICE)
        val talk = Talk(this, Microphone(60, 2_000), phone)
        talk.press()
        settle(900)
        val first = talk.recognizer
        assertEquals(RecognitionMode.ON_DEVICE, first.mode)
        first.says.onError(SpeechError.UNAVAILABLE)
        settle(3_600)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, talk.recognizer.mode)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, talk.port.recognition)
        assertTrue(first.released)
        assertEquals("the microphone was opened again", 1, talk.car.opens)
        val heardFirst = first.pipe.write.toByteArray()
        assertEquals(
            "the service missed the beginning", heardFirst.toList(), talk.recognizer.pipe.write.toByteArray().take(heardFirst.size),
        )
        // What the first one still says is late.
        first.stretch("wrong")
        first.says.onSessionEnd()
        talk.recognizer.stretch("open Maps")
        talk.recognizer.says.onSessionEnd()
        settle()
        assertEquals(AudioEvent.SpeechEnded("open Maps"), talk.events.last())
        talk.assertReleased()

        talk.press()
        settle(100)
        assertEquals(3, phone.started.size)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, talk.recognizer.mode)
    }

    @Test
    fun `nothing keeps the microphone - no endless request, no recognizer that never answers or never reads`() = runTest {
        fun timedOut(talk: Talk) {
            assertTrue(talk.events.last() is AudioEvent.CaptureError)
            assertEquals(AudioProblem.TIMED_OUT, talk.port.problem.value)
            talk.assertReleased()
        }

        val endless = Talk(this, Microphone(60, 60_000))
        endless.press()
        settle(20_000)
        endless.recognizer.stretch("call")
        settle(10_100)
        timedOut(endless)

        val stalled = Talk(this, Microphone(60).also { it.stalled = true })
        stalled.press()
        settle(30_100)
        timedOut(stalled)

        for (reads in listOf(true, false)) {
            val silent = Talk(this, Microphone(60, 1_000))
            silent.phone.reads = reads
            silent.press()
            settle(3_500)
            assertFalse("held by a recognizer that reads: $reads", silent.car.open)
            settle(10_000)
            timedOut(silent)
        }
    }

    @Test
    fun `sound that stops coming ends the request by the clock, and sound that is late does not`() = runTest {
        // Something was said and a pause began, in which the car sends no more.
        val done = Talk(this, Microphone(60, -400, 1_600, -600).also { it.breaksOff = true })
        done.press()
        settle(2_600)
        done.recognizer.stretch("take me to Kowalczyk Street")
        settle(1_500)
        assertTrue("cut off in a pause", done.car.open)
        settle(1_500)
        assertEquals(AudioEvent.SpeechEnded("take me to Kowalczyk Street"), done.events.last())
        done.assertReleased()

        // In the middle of a word nobody knows what else was said, so nothing is done with it.
        val cut = Talk(this, Microphone(60, -400, 1_480).also { it.breaksOff = true })
        cut.press()
        settle(1_900)
        cut.recognizer.stretch("call")
        settle(3_200)
        assertEquals(AudioProblem.TIMED_OUT, cut.port.problem.value)
        assertTrue(cut.events.none { it is AudioEvent.SpeechEnded })
        cut.assertReleased()

        val never = Talk(this, Microphone(60).also { it.stalled = true })
        never.press()
        settle(9_000)
        assertTrue("the car had no time to begin", never.car.open)
        settle(1_200)
        assertEquals(AudioProblem.TIMED_OUT, never.port.problem.value)
        never.assertReleased()

        val late = Talk(this, Microphone(60, -400, 3_000).also { it.lateAt = 1_600 })
        late.press()
        settle(5_300)
        assertTrue("cut off while speaking", late.car.open && late.events.none { it is AudioEvent.SpeechEnded || it is AudioEvent.CaptureError })
    }

    @Test
    fun `words that did not come from the car, or not all of them, are not used`() = runTest {
        val elsewhere = Talk(this, Microphone(60, 1_000))
        elsewhere.phone.reads = false
        elsewhere.press()
        settle(500)
        elsewhere.recognizer.says.onSpeechBegin()
        settle(100)
        elsewhere.assertReleased()

        val behind = Talk(this, Microphone(60, 1_000))
        behind.press()
        settle(3_000)
        val says = behind.recognizer.says
        repeat(2) {
            says.onSpeechBegin()
            says.onSpeechEnd()
        }
        says.onSegment("delete the layout")
        says.onSegment("")
        says.onSessionEnd()
        settle()
        behind.assertReleased()
        for (talk in listOf(elsewhere, behind)) {
            assertEquals(AudioProblem.RECOGNIZER_ERROR, talk.port.problem.value)
            assertTrue(talk.events.none { it is AudioEvent.SpeechEnded })
        }
    }

    @Test
    fun `stop releases everything at once, and what comes later is dropped`() = runTest {
        val talk = Talk(this, Microphone(60, 5_000))
        talk.press()
        settle(1_000)
        talk.recognizer.says.onReady()
        settle(100)
        assertEquals(AudioEvent.CaptureStarted, talk.events.last())
        talk.port.closeCapture()
        testScheduler.runCurrent()
        talk.assertReleased()
        val seen = talk.events.size
        talk.recognizer.stretch("late")
        talk.recognizer.says.onSessionEnd()
        talk.recognizer.says.onError(SpeechError.UNAVAILABLE)
        settle(60_000)
        assertEquals(seen, talk.events.size)
        assertEquals(1, talk.car.opens)
        assertEquals(1, talk.phone.started.size)
    }
}
