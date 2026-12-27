// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * F-01 and F-02 as far as the JVM can check them: the pipe's read end stays open until the recognizer is done, and
 * reply audio is read from a completed temporary file in the app's cache. The platform pieces are fakes that behave as
 * the documented contracts say; whether real recognizers and speech engines do is checked on a device (README).
 */
class CarAudioPipelineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Pipe : AudioPipe {
        val bytes = ByteArrayOutputStream()
        var readOpen = true
        var writeOpen = true
        override val write: OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                if (!readOpen) throw java.io.IOException("broken pipe")
                bytes.write(b)
            }
        }

        override fun closeRead() {
            readOpen = false
        }

        override fun closeWrite() {
            writeOpen = false
        }
    }

    /** Like the platform: [listen] returns at once and the service gets the descriptor later; callbacks by the test. */
    private class Platform : SuppliedAudioPlatform {
        override val support = SuppliedAudioSupport.Supported
        override val mode = RecognitionMode.ON_DEVICE
        val pipes = ArrayList<Pipe>()
        var listener: SpeechInputListener? = null
        var stops = 0
        var cancels = 0
        var readOpenWhenDelivered: Boolean? = null

        override fun pipe(): AudioPipe = Pipe().also { pipes += it }

        override fun listen(pipe: AudioPipe, format: PcmFormat, listener: SpeechInputListener): Listening {
            this.listener = listener
            return object : Listening {
                override fun stop() {
                    stops++
                }

                override fun cancel() {
                    cancels++
                }
            }
        }

        /** The service receives the intent after startListening returned, as the platform hands it over. */
        fun deliver() {
            readOpenWhenDelivered = pipes.last().readOpen
        }
    }

    @Test
    fun `the read end stays open until the recognizer is done, and the car microphone then stops`() = runTest {
        val platform = Platform()
        val io = StandardTestDispatcher(testScheduler)
        val recognizer = PipedPcmRecognizer(platform, backgroundScope, io)
        var micOpen = false
        val car = flow {
            micOpen = true
            try {
                emit(byteArrayOf(1, 2))
                emit(byteArrayOf(3))
                awaitCancellation()
            } finally {
                micOpen = false
            }
        }
        val heard = ArrayList<String>()
        recognizer.start(car, PcmFormat(16_000, 1), object : SpeechInputListener {
            override fun onReady() = Unit
            override fun onSpeechBegin() = Unit
            override fun onResult(text: String) {
                heard += text
            }

            override fun onNoSpeech() = Unit
            override fun onError(error: SpeechError) = Unit
        })
        settle()
        platform.deliver()
        assertEquals("the service gets a live descriptor", true, platform.readOpenWhenDelivered)
        assertTrue(micOpen)
        assertArrayEquals(byteArrayOf(1, 2, 3), platform.pipes.single().bytes.toByteArray())

        recognizer.finish() // Talk pressed again: no more audio, results please
        settle()
        assertFalse("end of audio closes the write end", platform.pipes.single().writeOpen)
        assertTrue("but the recognizer still reads", platform.pipes.single().readOpen)
        assertEquals(1, platform.stops)
        platform.listener!!.onResult("open tunes")
        settle()
        assertEquals(listOf("open tunes"), heard)
        assertFalse(platform.pipes.single().readOpen)
        assertFalse(micOpen)
    }

    @Test
    fun `cancel releases the recognizer and both ends and stops the car microphone`() = runTest {
        val platform = Platform()
        val recognizer = PipedPcmRecognizer(platform, backgroundScope, StandardTestDispatcher(testScheduler))
        var micOpen = false
        recognizer.start(flow<ByteArray> {
            micOpen = true; try {
            awaitCancellation()
        } finally {
            micOpen = false
        }
        }, PcmFormat(16_000, 1), Ignore)
        settle()
        assertTrue(micOpen)
        recognizer.cancel()
        settle()
        assertEquals(1, platform.cancels)
        assertFalse(platform.pipes.single().readOpen)
        assertFalse(platform.pipes.single().writeOpen)
        assertFalse(micOpen)
        // A late callback of that recognizer touches nothing.
        platform.listener!!.onResult("late")
        assertEquals(1, platform.cancels)
    }

    @Test
    fun `below Android 13 there is no supplied audio and nothing falls back to the phone microphone`() = runTest {
        val recognizer = PipedPcmRecognizer(null, backgroundScope)
        val unavailable = recognizer.support as SuppliedAudioSupport.Unavailable
        assertTrue(unavailable.reason.contains("Android 13"))
        assertEquals(RecognitionMode.UNAVAILABLE, recognizer.mode)
        val errors = ArrayList<SpeechError>()
        var micOpened = false
        recognizer.start(flow { micOpened = true }, PcmFormat(16_000, 1), object : SpeechInputListener {
            override fun onReady() = Unit
            override fun onSpeechBegin() = Unit
            override fun onResult(text: String) = Unit
            override fun onNoSpeech() = Unit
            override fun onError(error: SpeechError) {
                errors += error
            }
        })
        settle()
        assertEquals(listOf(SpeechError.UNAVAILABLE), errors)
        assertFalse(micOpened)
    }

    /** A speech engine that, like the platform's file synthesis, writes a zero placeholder header and the real one last. */
    private inner class Engine(override val maxInputLength: Int = 4000, private val fail: Boolean = false) :
        SynthesisEngine {
        override val available = true
        val calls = ArrayList<Triple<String, String?, File>>()
        val pending = ArrayList<() -> Unit>()
        var stops = 0

        override fun synthesizeToFile(text: String, voice: String?, file: File, onDone: (Boolean) -> Unit): Boolean {
            calls += Triple(text, voice, file)
            file.writeBytes(ByteArray(44)) // FileSynthesisCallback.start(): a placeholder until done()
            pending += {
                if (fail) {
                    onDone(false)
                } else {
                    file.writeBytes(wav(text.length.toByte()))
                    onDone(true)
                }
            }
            return true
        }

        override fun stop() {
            stops++
        }

        fun completeAll() {
            while (pending.isNotEmpty()) pending.removeAt(0)()
        }
    }

    private fun wav(marker: Byte): ByteArray {
        val b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(40).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(22_050).putInt(44_100).putShort(2)
            .putShort(16)
        b.put("data".toByteArray()).putInt(4).put(byteArrayOf(marker, marker, marker, marker))
        return b.array()
    }

    @Test
    fun `reply audio is read from the completed file, in parts, with the voice, and the files are deleted`() = runTest {
        val dir = tmp.newFolder("assistant-tts")
        val engine = Engine(maxInputLength = 40)
        val synth = FileSynthesizer(engine, { dir }, StandardTestDispatcher(testScheduler))
        val chunks = ArrayList<PcmChunk>()
        val job = backgroundScope.launch {
            synth.synthesize("A first sentence here. A second one here.", "voice-b").toList(chunks)
        }
        settle()
        assertEquals(1, engine.calls.size)
        engine.completeAll()
        settle()
        engine.completeAll()
        settle()
        assertTrue(job.isCompleted)
        assertEquals(2, engine.calls.size)
        assertTrue(engine.calls.all { it.first.length <= 40 && it.second == "voice-b" })
        assertTrue("in the app's cache folder", engine.calls.all { it.third.parentFile == dir })
        assertEquals(PcmChunk.Format(PcmFormat(22_050, 1, 16)), chunks.first())
        assertEquals(1, chunks.count { it is PcmChunk.Format })
        assertEquals(8, chunks.filterIsInstance<PcmChunk.Data>().sumOf { it.bytes.size })
        assertEquals("every temporary file is deleted", 0, dir.listFiles()!!.size)
    }

    @Test
    fun `a failed or cancelled synthesis plays nothing and leaves no file`() = runTest {
        val dir = tmp.newFolder("assistant-tts")
        val failing = Engine(fail = true)
        val chunks = ArrayList<PcmChunk>()
        val a = backgroundScope.launch {
            FileSynthesizer(
                failing,
                { dir },
                StandardTestDispatcher(testScheduler)
            ).synthesize("Hello.", null).toList(chunks)
        }
        settle()
        failing.completeAll()
        settle()
        assertTrue(a.isCompleted)
        assertTrue(chunks.isEmpty())
        assertEquals(0, dir.listFiles()!!.size)

        val slow = Engine()
        val b = backgroundScope.launch {
            FileSynthesizer(
                slow,
                { dir },
                StandardTestDispatcher(testScheduler)
            ).synthesize("Hello.", null).toList(chunks)
        }
        settle()
        b.cancel()
        settle()
        assertEquals(1, slow.stops)
        assertTrue(chunks.isEmpty())
        assertEquals(0, dir.listFiles()!!.size)

        File(dir, "reply-123.wav").writeBytes(ByteArray(3)) // left by a process that died mid-reply
        FileSynthesizer(slow, { dir }).clearLeftovers()
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test
    fun `talk routed to the car never opens the phone microphone when the car's audio is gone`() = runTest {
        val phoneInput = FakeSpeechInput()
        val permission = FakePermission()
        val phone = PhoneAudioPort(phoneInput, FakeSpeechOutput(), FakeFocus(), permission, backgroundScope.poster())
        val routed = RoutedAudioPort(phone, car = { null }, useCar = { true }, poster = backgroundScope.poster())
        val mic = Microphone(routed, Clock { testScheduler.currentTime }, AssistantMetrics())
        routed.events = mic::onAudio
        mic.talk()
        settle()
        assertEquals(MicState.ERROR, mic.state.value)
        assertEquals(AudioProblem.CAR_MICROPHONE_REFUSED, routed.problem.value)
        assertEquals(0, phoneInput.starts)
        assertEquals(0, permission.prompts)
    }

    private object Ignore : SpeechInputListener {
        override fun onReady() = Unit
        override fun onSpeechBegin() = Unit
        override fun onResult(text: String) = Unit
        override fun onNoSpeech() = Unit
        override fun onError(error: SpeechError) = Unit
    }
}
