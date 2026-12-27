// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Talk's sounds, and what the car's reply channel does around them, on virtual time. */
class TalkSoundsTest {
    /** One output for sounds, replies and the microphone, in the order a person would hear them. */
    private val heard = ArrayList<String>()
    private var on = true

    private inner class Speaker(private val fails: Boolean = false, private val stuck: Boolean = false) : LiveOutput {
        private var name = "?"
        override fun start() = check(!fails)

        override suspend fun write(bytes: ByteArray) {
            name = nameOf(bytes)
            heard += "$name starts"
        }

        override suspend fun drain() = if (stuck) awaitCancellation() else delay(100)

        override fun release(drained: Boolean) {
            heard += if (drained) "$name heard" else "$name cut"
        }
    }

    private fun nameOf(pcm: ByteArray) =
        TalkSound.entries.firstOrNull { TalkTones.pcm(it).contentEquals(pcm) }?.name ?: "reply"

    private fun TestScope.sounds(output: () -> LiveOutput = { Speaker() }) = RouteSounds(backgroundScope, { on }, output = output)

    /** The car's reply channel: a playback lasts 100 ms after its last packet. */
    private inner class Channel : PcmSink {
        private var name = "?"
        var broken = false
        override fun begin(format: PcmFormat) = Unit

        override suspend fun write(chunk: ByteArray) {
            name = nameOf(chunk)
            heard += "$name starts"
        }

        override fun end() = error("ended without waiting for the car")

        override suspend fun drain() {
            check(!broken) { "Car reply unavailable" }
            delay(100)
            heard += "$name heard"
        }

        override fun abort() {
            heard += "$name cut"
        }
    }

    private inner class Recognizer : PcmRecognizer {
        override val support = SuppliedAudioSupport.Supported
        var listener: SpeechInputListener? = null
        override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
            heard += "microphone opens"
            this.listener = listener
            listener.onReady()
        }

        override fun finish() = Unit
        override fun cancel() = Unit
    }

    private object Synth : PcmSynthesizer {
        override val available = true
        override fun synthesize(text: String, voice: String?): Flow<PcmChunk> =
            flowOf(PcmChunk.Format(PcmFormat(24_000, 1)), PcmChunk.Data(byteArrayOf(1, 2)))
    }

    private inner class Car(scope: TestScope, sounds: Boolean = true) {
        val focus = FakeFocus()
        val channel = Channel()
        val recognizer = Recognizer()
        val port = CarAudioPort(
            CarAudioSeam({ flow { awaitCancellation() } }, PcmFormat(16_000, 1), channel),
            recognizer, Synth, FakePermission(), scope.backgroundScope, scope.backgroundScope.poster(), focus,
            if (sounds) with(scope) { sounds { CarOutput(channel) } } else TalkSounds.NONE,
        )
        val mic = Microphone(port, Clock { scope.testScheduler.currentTime }, AssistantMetrics())

        init {
            port.events = mic::onAudio
        }
    }

    @Test
    fun `sounds of different routes are one after another, and closing never covers an opening`() = runTest {
        val order = SoundOrder()
        val phone = RouteSounds(backgroundScope, { on }, order) { Speaker() }
        val car = RouteSounds(backgroundScope, { on }, order) { Speaker() }
        phone.play(TalkSound.CLOSE)
        settle(50)
        car.play(TalkSound.OPEN)
        settle(50)
        assertNull("a reply by voice ended because Talk listens now", phone.play(TalkSound.CLOSE))
        settle()
        assertEquals(listOf("CLOSE starts", "CLOSE cut", "OPEN starts", "OPEN heard"), heard)
        heard.clear()
        assertTrue("once it is over, closing is heard again", phone.play(TalkSound.CLOSE) != null)
        settle(50)
        car.quiet()
        assertEquals("speech on any route has the channel first", listOf("CLOSE starts", "CLOSE cut"), heard)
    }

    @Test
    fun `the sounds are computed, short, quiet and different, and fade in and out`() {
        val seen = TalkSound.entries.map { sound ->
            val pcm = TalkTones.pcm(sound)
            assertEquals(TalkTones.millis(sound) * LIVE_REPLY.sampleRate / 1_000 * 2, pcm.size)
            assertTrue("$sound lasts ${TalkTones.millis(sound)} ms", TalkTones.millis(sound) in 100..350)
            val samples = List(pcm.size / 2) { i -> (pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 255) }
            assertEquals(0, samples.first())
            assertTrue(abs(samples.last()) < 200)
            assertTrue(samples.maxOf { abs(it) } in 6_000..8_000)
            samples
        }
        assertEquals(TalkSound.entries.size, seen.toSet().size)
    }

    @Test
    fun `a newer sound replaces one still playing, a failing or stuck one is over by itself, and off is silent`() = runTest {
        val sounds = sounds()
        sounds.play(TalkSound.OPEN)
        settle(50)
        sounds.play(TalkSound.FAILURE)
        settle()
        assertEquals(listOf("OPEN starts", "OPEN cut", "FAILURE starts", "FAILURE heard"), heard)

        val failing = sounds { Speaker(fails = true) }.play(TalkSound.OPEN)
        settle(1)
        assertTrue("a sound that cannot play holds nothing up", failing!!.isCompleted)
        val stuck = sounds { Speaker(stuck = true) }.play(TalkSound.OPEN)
        settle(TalkSounds.LONGEST_MS - 1)
        assertFalse(stuck!!.isCompleted)
        settle(2)
        assertTrue(stuck.isCompleted)

        on = false
        heard.clear()
        assertNull(sounds.play(TalkSound.OPEN))
        settle()
        assertTrue(heard.isEmpty())
    }

    @Test
    fun `on the phone the recognizer starts after the opening sound and closing it is heard`() = runTest {
        val input = FakeSpeechInput()
        val focus = FakeFocus()
        val port = PhoneAudioPort(input, FakeSpeechOutput(), focus, FakePermission(), backgroundScope.poster(), sounds())
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle(50)
        assertEquals("music has paused for the sound already", FocusPurpose.CAPTURE, focus.held)
        assertEquals("the microphone would hear the sound", 0, input.starts)
        assertEquals(MicState.REQUESTING, mic.state.value)
        settle(100)
        assertEquals(1, input.starts)
        input.ready()
        settle(1)
        input.result("open maps")
        settle()
        assertEquals(listOf("OPEN starts", "OPEN heard", "CLOSE starts", "CLOSE heard"), heard)

        heard.clear()
        mic.stop()
        mic.talk()
        settle(200)
        input.error(SpeechError.AUDIO)
        settle()
        assertEquals(listOf("OPEN starts", "OPEN heard", "FAILURE starts", "FAILURE heard"), heard)
        assertEquals(MicState.ERROR, mic.state.value)
    }

    @Test
    fun `Talk pressed again during the opening sound never opens the microphone`() = runTest {
        val input = FakeSpeechInput()
        val port = PhoneAudioPort(input, FakeSpeechOutput(), FakeFocus(), FakePermission(), backgroundScope.poster(), sounds())
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle(50)
        mic.talk()
        settle()
        assertEquals(0, input.starts)
        assertEquals(MicState.OFF, mic.state.value)
        assertTrue(port.captureClosed)
    }

    @Test
    fun `a call takes the audio and ends the capture without a sound of ours`() = runTest {
        val input = FakeSpeechInput()
        val focus = FakeFocus()
        val port = PhoneAudioPort(input, FakeSpeechOutput(), focus, FakePermission(), backgroundScope.poster(), sounds())
        val mic = Microphone(port, Clock { testScheduler.currentTime }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle()
        heard.clear()
        focus.lose()
        settle()
        assertEquals(MicState.ERROR, mic.state.value)
        assertFalse(input.open)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun `in the car the sounds and the reply share one channel and the reply counts until it was heard`() = runTest {
        val car = Car(this)
        car.mic.talk()
        settle(50)
        assertEquals("the phone's music pauses", FocusPurpose.CAPTURE, car.focus.held)
        settle(100)
        car.recognizer.listener!!.onResult("what is the range")
        settle(20)
        assertNull("the music comes back while the assistant works", car.focus.held)
        car.mic.reply("Two hundred kilometres.", null, speak = true)
        settle(50)
        assertEquals("the phone's music is lowered", FocusPurpose.SPEECH, car.focus.held)
        assertEquals("the car is still playing it", MicState.SPEAKING, car.mic.state.value)
        settle(100)
        assertEquals(MicState.OFF, car.mic.state.value)
        assertNull(car.focus.held)
        assertEquals(
            listOf(
                "OPEN starts", "OPEN heard", "microphone opens", "CLOSE starts", "CLOSE cut", "reply starts", "reply heard",
            ),
            heard,
        )
    }

    @Test
    fun `a call ends the car's capture and its reply, and one in progress refuses both`() = runTest {
        val car = Car(this, sounds = false)
        car.mic.talk()
        settle()
        assertEquals(MicState.LISTENING, car.mic.state.value)
        car.focus.lose()
        settle()
        assertEquals(MicState.ERROR, car.mic.state.value)
        assertEquals(AudioProblem.FOCUS_LOST, car.port.problem.value)
        assertTrue(car.port.captureClosed)

        car.port.speak("A reply", null)
        settle(50)
        assertTrue(car.port.speaking)
        car.focus.lose()
        settle(1)
        assertFalse(car.port.speaking)
        assertTrue("reply cut" in heard)

        heard.clear()
        car.focus.grant = false
        car.mic.talk()
        settle()
        assertEquals(AudioProblem.FOCUS_DENIED, car.port.problem.value)
        assertEquals(MicState.ERROR, car.mic.state.value)
        car.port.speak("A reply", null)
        settle()
        assertFalse(car.port.speaking)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun `a reply the car cannot play ends instead of failing Talk`() = runTest {
        val car = Car(this, sounds = false)
        car.channel.broken = true
        car.mic.thinking()
        car.mic.reply("A reply", null, speak = true)
        settle()
        assertEquals(MicState.OFF, car.mic.state.value)
        assertNull(car.focus.held)
    }

    @Test
    fun `Gemini's microphone opens after the sound, and a broken conversation is heard after it closed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val focus = FakeFocus()
        var spoken = CompletableDeferred<Unit>()
        val pcm = LivePcmSession(
            { true }, { null }, focus, null,
            { flow { heard += "microphone opens"; emit(ByteArray(640)); spoken.await(); emit(ByteArray(640)) } },
            { Speaker() }, dispatcher, dispatcher, sounds = sounds(),
        )
        val listening = launch { pcm.capture().collect { } }
        settle(50)
        assertEquals(listOf("OPEN starts"), heard)
        settle(100)
        assertEquals(listOf("OPEN starts", "OPEN heard", "microphone opens"), heard)
        spoken.complete(Unit)
        listening.join()
        settle(50)
        pcm.play(flowOf(ByteArray(960)))
        assertEquals(
            listOf("CLOSE starts", "CLOSE cut", "reply starts", "reply heard"),
            heard.drop(3),
        )

        heard.clear()
        spoken = CompletableDeferred()
        val capture = launch { runCatching { pcm.capture().collect { } } }
        settle(150)
        pcm.failed()
        capture.cancelAndJoin()
        settle()
        heard.clear()
        val again = launch { runCatching { pcm.capture().collect { } } }
        settle(150)
        again.cancelAndJoin()
        settle()
        assertEquals(
            "after a connection that came back the sounds are as before",
            listOf("OPEN starts", "OPEN heard", "microphone opens", "CLOSE starts", "CLOSE heard"), heard,
        )

        heard.clear()
        val last = launch { runCatching { pcm.capture().collect { } } }
        settle(150)
        pcm.failed()
        pcm.close()
        last.join()
        settle()
        assertEquals(listOf("OPEN starts", "OPEN heard", "microphone opens", "FAILURE starts", "FAILURE heard"), heard)

        heard.clear()
        val called = LivePcmSession(
            { true }, { null }, focus, null, { flow { emit(ByteArray(640)); awaitCancellation() } }, { Speaker() },
            dispatcher, dispatcher, sounds = sounds(),
        )
        val first = launch { runCatching { called.capture().first { false } } }
        settle(150)
        focus.lose()
        first.join()
        called.failed()
        settle()
        assertEquals("a call has the audio", listOf("OPEN starts", "OPEN heard"), heard)
    }
}
