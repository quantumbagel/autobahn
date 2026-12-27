// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-15, F-16, F-17 and F-29's permission order, on the phone and car ports with fakes for the platform pieces. */
class PhoneAudioFixesTest {
    /** As the Android permission behaves with no Activity in front: no prompt can be shown, so the answer is no. */
    private class NoScreenPermission : MicPermission {
        override fun granted() = false
        override fun request(onResult: (Boolean) -> Unit) = onResult(false)
        override fun requestAnswer(onResult: (MicAnswer) -> Unit) = onResult(MicAnswer.NEEDS_PHONE)
    }

    private fun TestScope.mic(port: ManagedAudioPort): Microphone =
        Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics()).also { port.events = it::onAudio }

    @Test
    fun `talk with no phone screen to ask on says the phone must allow it, not denied`() = runTest {
        val phone = PhoneAudioPort(
            FakeSpeechInput(),
            FakeSpeechOutput(),
            FakeFocus(),
            NoScreenPermission(),
            backgroundScope.poster()
        )
        val m = mic(phone)
        m.talk()
        settle()
        assertEquals(MicState.ERROR, m.state.value)
        assertEquals(AudioProblem.PERMISSION_NEEDS_PHONE, phone.problem.value)

        val recognizer = object : PcmRecognizer {
            override val support = SuppliedAudioSupport.Supported
            override fun start(
                audio: kotlinx.coroutines.flow.Flow<ByteArray>,
                format: PcmFormat,
                listener: SpeechInputListener
            ) = Unit

            override fun finish() = Unit
            override fun cancel() = Unit
        }
        val car = CarAudioPort(
            CarAudioSeam({ flow { } }, PcmFormat(16_000, 1), NullSink), recognizer, null, NoScreenPermission(),
            backgroundScope, backgroundScope.poster(),
        )
        val c = mic(car)
        c.talk()
        settle()
        assertEquals(MicState.ERROR, c.state.value)
        assertEquals(AudioProblem.PERMISSION_NEEDS_PHONE, car.problem.value)
    }

    @Test
    fun `an on-device recognizer without the language falls back to the recognition service and says so`() = runTest {
        val onDevice = FakeSpeechInput(RecognitionMode.ON_DEVICE)
        val service = FakeSpeechInput(RecognitionMode.RECOGNIZER_SERVICE)
        val input = FallbackSpeechInput(onDevice, service)
        val phone = PhoneAudioPort(input, FakeSpeechOutput(), FakeFocus(), FakePermission(), backgroundScope.poster())
        val m = mic(phone)
        val heard = ArrayList<String>()
        m.onUtterance = { heard += it }
        assertEquals(RecognitionMode.ON_DEVICE, phone.recognition)
        m.talk()
        settle()
        onDevice.error(SpeechError.UNAVAILABLE) // ERROR_LANGUAGE_NOT_SUPPORTED / _UNAVAILABLE
        settle()
        assertEquals("the same Talk goes on with the service", 1, service.starts)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, phone.recognition)
        service.ready()
        settle()
        assertEquals(MicState.LISTENING, m.state.value)
        service.result("open tunes")
        settle()
        assertEquals(listOf("open tunes"), heard)

        // From then on the service is used directly, and the Talk surface keeps saying so.
        m.reply("ok", null, speak = false)
        m.talk()
        settle()
        assertEquals(1, onDevice.starts)
        assertEquals(2, service.starts)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, input.mode)
    }

    @Test
    fun `other recognizer errors do not fall back`() = runTest {
        val onDevice = FakeSpeechInput(RecognitionMode.ON_DEVICE)
        val service = FakeSpeechInput(RecognitionMode.RECOGNIZER_SERVICE)
        val phone = PhoneAudioPort(
            FallbackSpeechInput(onDevice, service),
            FakeSpeechOutput(),
            FakeFocus(),
            FakePermission(),
            backgroundScope.poster()
        )
        val m = mic(phone)
        m.talk()
        settle()
        onDevice.error(SpeechError.AUDIO)
        settle()
        assertEquals(0, service.starts)
        assertEquals(MicState.ERROR, m.state.value)
        assertEquals(RecognitionMode.ON_DEVICE, phone.recognition)
    }

    @Test
    fun `no recognizer means no permission prompt`() = runTest {
        val permission = FakePermission(isGranted = false)
        val phone = PhoneAudioPort(
            FakeSpeechInput(RecognitionMode.UNAVAILABLE),
            FakeSpeechOutput(),
            FakeFocus(),
            permission,
            backgroundScope.poster()
        )
        val m = mic(phone)
        m.talk()
        settle()
        assertEquals(0, permission.prompts)
        assertEquals(MicState.ERROR, m.state.value)
        assertEquals(AudioProblem.RECOGNIZER_UNAVAILABLE, phone.problem.value)
    }

    @Test
    fun `long replies are split at sentence boundaries under the engine's limit`() {
        val sentence = "This sentence is exactly fifty characters long ok. "
        val text = sentence.repeat(10).trim()
        val parts = SpeechChunks.split(text, 120)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 120 })
        assertTrue("cut after a sentence", parts.dropLast(1).all { it.endsWith(".") })
        assertEquals(text.replace(" ", ""), parts.joinToString("").replace(" ", ""))
        // A single sentence longer than the limit is cut at a word, and a word longer than it is cut hard.
        val long = SpeechChunks.split("word ".repeat(50).trim(), 32)
        assertTrue(long.all { it.length <= 32 && !it.startsWith(" ") })
        assertTrue(SpeechChunks.split("x".repeat(70), 32).all { it.length <= 32 })
        assertEquals(listOf("Short."), SpeechChunks.split("Short.", 4000))
    }

    @Test
    fun `a long reply is spoken in parts and ends once, after the last`() = runTest {
        val engine = ChunkingEngine(max = 60)
        val output = ChunkedSpeechOutput(engine)
        var done = 0
        output.speak("First sentence is here. Second sentence is here. Third sentence is here.", "voice-a") { done++ }
        assertEquals(2, engine.spoken.size)
        assertTrue(engine.spoken.all { it.first.length <= 60 && it.second == "voice-a" })
        engine.finishNext()
        assertEquals(0, done)
        engine.finishNext()
        assertEquals(1, done)
    }

    /** A speech engine fake that, like TextToSpeech, refuses anything over its limit. */
    private class ChunkingEngine(max: Int) : ChunkEngine {
        override val maxInputLength = max
        val spoken = ArrayList<Pair<String, String?>>()
        private val done = ArrayDeque<(Boolean) -> Unit>()
        override val available = true
        override fun voices() = emptyList<String>()
        override fun speakChunk(text: String, voice: String?, first: Boolean, onDone: (Boolean) -> Unit): Boolean {
            if (text.length > maxInputLength) return false
            spoken += text to voice
            done += onDone
            return true
        }

        override fun stop() = Unit
        override fun shutdown() = Unit
        fun finishNext() = done.removeFirst()(true)
    }

    private object NullSink : PcmSink {
        override fun begin(format: PcmFormat) = Unit
        override suspend fun write(chunk: ByteArray) = Unit
        override fun end() = Unit
        override fun abort() = Unit
    }
}
