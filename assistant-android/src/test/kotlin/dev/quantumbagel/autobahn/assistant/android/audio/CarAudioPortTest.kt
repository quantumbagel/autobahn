// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import dev.quantumbagel.autobahn.assistant.android.settle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CarAudioPortTest {
    private class FakePcmRecognizer(override val support: SuppliedAudioSupport, private val scope: CoroutineScope) :
        PcmRecognizer {
        val received = ArrayList<ByteArray>()
        var listener: SpeechInputListener? = null
        var cancels = 0
        var collecting = false

        override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
            this.listener = listener
            scope.launch {
                collecting = true
                try {
                    audio.collect { received += it }
                } finally {
                    collecting = false
                }
            }
        }

        override fun finish() = Unit

        override fun cancel() {
            cancels++
        }
    }

    private class Sink : PcmSink {
        var format: PcmFormat? = null
        val chunks = ArrayList<ByteArray>()
        var ended = false
        var aborted = false

        override fun begin(format: PcmFormat) {
            this.format = format
        }

        override suspend fun write(chunk: ByteArray) {
            chunks += chunk
        }

        override fun end() {
            ended = true
        }

        override fun abort() {
            aborted = true
        }
    }

    private class Synth(private val slow: Boolean = false) : PcmSynthesizer {
        override val available = true

        override fun synthesize(text: String, voice: String?): Flow<PcmChunk> = flow {
            emit(PcmChunk.Format(PcmFormat(24_000, 1)))
            emit(PcmChunk.Data(byteArrayOf(1, 2)))
            if (slow) awaitCancellation()
            emit(PcmChunk.Data(byteArrayOf(3)))
        }
    }

    private val format = PcmFormat(16_000, 1)

    @Test
    fun `without supplied-audio recognition talk fails plainly and the phone microphone is never asked`() = runTest {
        val permission = FakePermission(isGranted = false)
        val recognizer = FakePcmRecognizer(SuppliedAudioSupport.Unavailable("needs Android 13"), backgroundScope)
        var micStarted = false
        val seam = CarAudioSeam({ flow { micStarted = true } }, format, Sink())
        val port = CarAudioPort(seam, recognizer, Synth(), permission, backgroundScope, backgroundScope.poster())
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle()
        assertEquals(MicState.ERROR, mic.state.value)
        assertEquals(AudioProblem.CAR_RECOGNITION_UNAVAILABLE, port.problem.value)
        assertEquals(0, permission.prompts)
        assertFalse(micStarted)
        assertNull(recognizer.listener)
        assertEquals(RecognitionMode.UNAVAILABLE, port.recognition)

        val none = CarAudioPort(seam, null, null, permission, backgroundScope, backgroundScope.poster())
        val events = ArrayList<AudioEvent>()
        none.events = { events += it }
        none.requestPermission()
        settle()
        assertTrue(events.single() is AudioEvent.CaptureError)
    }

    @Test
    fun `car microphone pcm goes to the recognizer and the reply pcm to the sink`() = runTest {
        val recognizer = FakePcmRecognizer(SuppliedAudioSupport.Supported, backgroundScope)
        val sink = Sink()
        val seam = CarAudioSeam(
            { flow { emit(byteArrayOf(9, 9)); delay(10); emit(byteArrayOf(8)); awaitCancellation() } },
            format,
            sink
        )
        val port = CarAudioPort(seam, recognizer, Synth(), FakePermission(), backgroundScope, backgroundScope.poster())
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        val heard = ArrayList<String>()
        mic.onUtterance = { heard += it }
        mic.talk()
        settle()
        recognizer.listener!!.onReady()
        settle()
        assertEquals(MicState.LISTENING, mic.state.value)
        assertEquals(2, recognizer.received.size)
        recognizer.listener!!.onResult("open moonfin")
        settle()
        assertEquals(listOf("open moonfin"), heard)
        assertEquals(MicState.THINKING, mic.state.value)

        mic.reply("Opening it.", null, speak = true)
        settle()
        assertEquals(PcmFormat(24_000, 1), sink.format)
        assertArrayEquals(byteArrayOf(1, 2, 3), sink.chunks.flatMap { it.toList() }.toByteArray())
        assertTrue(sink.ended)
        assertEquals(MicState.OFF, mic.state.value)
    }

    @Test
    fun `stop aborts the reply and late recognizer callbacks are ignored`() = runTest {
        val recognizer = FakePcmRecognizer(SuppliedAudioSupport.Supported, backgroundScope)
        val sink = Sink()
        val port = CarAudioPort(
            CarAudioSeam({ flow { awaitCancellation() } }, format, sink),
            recognizer,
            Synth(slow = true),
            FakePermission(),
            backgroundScope,
            backgroundScope.poster(),
        )
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle()
        val stale = recognizer.listener!!
        mic.stop()
        settle()
        assertEquals(1, recognizer.cancels)
        stale.onReady()
        stale.onResult("late")
        settle()
        assertEquals(MicState.OFF, mic.state.value)
        assertFalse(port.capturing)

        port.speak("A long reply", null)
        settle()
        assertTrue(port.speaking)
        port.stopSpeaking()
        settle()
        assertTrue(sink.aborted)
        assertFalse(sink.ended)
        assertFalse(port.speaking)
    }

    @Test
    fun `wav headers are read to the data chunk and non-pcm is refused`() {
        fun wav(format: Int, rate: Int, channels: Int, bits: Int, extra: Boolean): ByteArray {
            val b = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(0).put("WAVE".toByteArray())
            if (extra) b.put("LIST".toByteArray()).putInt(2).put(byteArrayOf(0, 0))
            b.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
                .putInt(rate).putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort())
                .putShort(bits.toShort())
            b.put("data".toByteArray()).putInt(4).put(byteArrayOf(5, 6, 7, 8))
            return b.array().copyOf(b.position())
        }

        val input = ByteArrayInputStream(wav(1, 22_050, 1, 16, extra = true))
        assertEquals(PcmFormat(22_050, 1, 16), WavHeader.read(input))
        assertEquals(5, input.read())
        assertNull(WavHeader.read(ByteArrayInputStream(wav(3, 22_050, 1, 32, extra = false))))
        assertNull(WavHeader.read(ByteArrayInputStream("not audio".toByteArray())))
    }
}
