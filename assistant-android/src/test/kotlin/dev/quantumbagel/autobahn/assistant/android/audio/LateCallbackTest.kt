// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics

import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every asynchronous completion of the audio ports belongs to one capture (or one reply) and is dropped once that one
 * was closed: a recognizer start or a reply still queued for the main thread, a permission answer, a car microphone
 * that fails after it was asked for. Each test delivers the callback late and checks what a person could notice: the
 * microphone (phone or car) opened again, something was spoken, or a stale message appeared.
 */
class LateCallbackTest {
    /** The platform's main thread: calls queue here until the test lets them run. */
    private class MainQueue {
        private val queue = ArrayDeque<() -> Unit>()
        val poster = Poster { queue.addLast(it) }
        val pending: Int get() = queue.size

        fun run() {
            while (queue.isNotEmpty()) queue.removeFirst().invoke()
        }
    }

    /** A permission prompt whose answer the test delivers when it wants. */
    private class HeldPermission(var isGranted: Boolean = false) : MicPermission {
        val answers = ArrayList<(Boolean) -> Unit>()
        override fun granted() = isGranted
        override fun request(onResult: (Boolean) -> Unit) {
            answers += onResult
        }
    }

    /** Recognition of car audio that, like the platform's pump, collects the car microphone until cancelled. */
    private class CollectingPcm(private val scope: CoroutineScope) : PcmRecognizer {
        override val support: SuppliedAudioSupport = SuppliedAudioSupport.Supported
        var starts = 0
        var cancels = 0
        var listener: SpeechInputListener? = null
        val escaped = ArrayList<Throwable>()
        private var job: Job? = null
        val collecting: Boolean get() = job?.isActive == true

        override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
            starts++
            this.listener = listener
            job = scope.launch {
                // A failure here reached the app's exception handler (a notice), not the recognizer.
                try {
                    audio.collect { }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    escaped += e
                }
            }
        }

        override fun finish() = Unit

        override fun cancel() {
            cancels++
            job?.cancel()
            job = null
        }
    }

    private val format = PcmFormat(16_000, 1)

    private class Phone(
        scope: TestScope,
        val input: FakeSpeechInput = FakeSpeechInput(),
        val output: FakeSpeechOutput = FakeSpeechOutput(),
        val permission: MicPermission = FakePermission(),
        val main: MainQueue = MainQueue(),
    ) {
        val port = PhoneAudioPort(
            OwnerThreadSpeechInput(input, main.poster),
            OwnerThreadSpeechOutput(output, main.poster),
            FakeFocus(),
            permission,
            scope.backgroundScope.poster(),
        )
        val mic = Microphone(port, Clock { scope.testScheduler.currentTime }, AssistantMetrics()).also {
            port.events = it::onAudio
        }
    }

    private val releases: Map<String, Microphone.() -> Unit> = mapOf(
        "stop" to { stop() },
        "disconnect" to { disconnect() },
        "talk again" to { talk() },
        "policy mute" to { setPolicyMuted(true) },
    )

    @Test
    fun `a recognizer start still queued for the main thread when capture closes never opens the microphone`() =
        runTest {
            for ((how, release) in releases) {
                val p = Phone(this)
                p.mic.talk()
                settle()
                assertEquals("$how: the start is queued for the main thread", 1, p.main.pending)
                p.mic.release()
                settle()
                p.main.run()
                settle()
                assertEquals("$how: the recognizer was started after the capture closed", 0, p.input.starts)
                assertFalse("$how: microphone open", p.input.open)
                assertTrue("$how: port", p.port.captureClosed)
            }
        }

    @Test
    fun `a reply still queued for the main thread when speech stops is never spoken`() = runTest {
        val p = Phone(this)
        p.mic.talk()
        settle()
        p.main.run()
        p.input.ready()
        settle()
        p.input.result("what time is it")
        settle()
        assertEquals(MicState.THINKING, p.mic.state.value)
        p.mic.reply("It is noon.", null, speak = true)
        p.mic.stop()
        settle()
        p.main.run()
        settle()
        assertTrue("spoken after Stop: ${p.output.spoken}", p.output.spoken.isEmpty())
        assertEquals(MicState.OFF, p.mic.state.value)
    }

    @Test
    fun `a car recognizer start still queued for the main thread when capture closes never opens the car microphone`() =
        runTest {
            for ((how, release) in releases) {
                val main = MainQueue()
                var carMicOpens = 0
                val recognizer = CollectingPcm(backgroundScope)
                val seam = CarAudioSeam({ flow { carMicOpens++; awaitCancellation() } }, format, NoSink)
                val port = CarAudioPort(
                    seam, OwnerThreadPcmRecognizer(recognizer, main.poster), null, FakePermission(),
                    backgroundScope, backgroundScope.poster(),
                )
                val mic = Microphone(port, Clock { 0 }, AssistantMetrics())
                port.events = mic::onAudio
                mic.talk()
                settle()
                assertEquals("$how: queued", 1, main.pending)
                mic.release()
                settle()
                main.run()
                settle()
                assertEquals("$how: the car recognizer was started after the capture closed", 0, recognizer.starts)
                assertEquals("$how: the car microphone was asked to open", 0, carMicOpens)
                assertTrue("$how: port", port.captureClosed)
            }
        }

    @Test
    fun `a permission answer that arrives after Stop changes nothing`() = runTest {
        for (answer in listOf(true, false)) {
            val permission = HeldPermission()
            val p = Phone(this, permission = permission)
            p.mic.talk()
            settle()
            assertEquals(MicState.REQUESTING, p.mic.state.value)
            p.mic.stop()
            settle()
            permission.answers.single().invoke(answer)
            settle()
            p.main.run()
            settle()
            assertEquals("answer $answer: microphone", 0, p.input.starts)
            assertEquals("answer $answer: state", MicState.OFF, p.mic.state.value)
            assertNull("answer $answer: a stale problem is shown after Stop", p.port.problem.value)
            assertTrue("answer $answer: the port is still armed for a capture after Stop", p.port.captureClosed)
        }
    }

    @Test
    fun `a SecurityException when the recognizer starts ends in a plain permission message and no retry`() = runTest {
        val input = object : SpeechInput {
            var attempts = 0
            override val mode = RecognitionMode.ON_DEVICE
            override fun start(listener: SpeechInputListener) {
                attempts++
                throw SecurityException("not allowed to record audio")
            }

            override fun finish() = Unit
            override fun cancel() = Unit
        }
        val main = MainQueue()
        val port = PhoneAudioPort(
            OwnerThreadSpeechInput(input, main.poster), FakeSpeechOutput(), FakeFocus(), FakePermission(),
            backgroundScope.poster(),
        )
        val mic = Microphone(port, Clock { 0 }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle()
        main.run()
        settle()
        main.run()
        settle(60_000)
        assertEquals(MicState.ERROR, mic.state.value)
        assertTrue(port.captureClosed)
        assertEquals(AudioProblem.PERMISSION_REVOKED, port.problem.value)
        assertEquals("no retry loop", 1, input.attempts)
    }

    @Test
    fun `a car microphone the car refuses ends the capture cleanly`() = runTest {
        val recognizer = CollectingPcm(backgroundScope)
        val seam = CarAudioSeam(
            { flow<ByteArray> { throw IllegalStateException("the car refused its microphone") } }, format, NoSink,
        )
        val port = CarAudioPort(seam, recognizer, null, FakePermission(), backgroundScope, backgroundScope.poster())
        val mic = Microphone(port, Clock { 0 }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        settle()
        assertEquals("the refusal must not escape as an internal problem", emptyList<Throwable>(), recognizer.escaped)
        assertEquals(MicState.ERROR, mic.state.value)
        assertTrue(port.captureClosed)
        assertFalse("the recognizer is cancelled", recognizer.collecting)
        assertTrue(recognizer.cancels >= 1)
        settle(60_000)
        assertEquals("no retry loop", 1, recognizer.starts)
    }

    private object NoSink : PcmSink {
        override fun begin(format: PcmFormat) = Unit
        override suspend fun write(chunk: ByteArray) = Unit
        override fun end() = Unit
        override fun abort() = Unit
    }

    @Test
    fun `late recognizer events of a closed capture are dropped`() = runTest {
        for ((how, release) in releases) {
            val p = Phone(this)
            p.mic.talk()
            settle()
            p.main.run()
            val stale = p.input.listener!!
            p.mic.release()
            settle()
            p.main.run()
            stale.onReady()
            stale.onSpeechBegin()
            stale.onResult("late words")
            stale.onError(SpeechError.PERMISSION)
            settle()
            assertTrue("$how", p.mic.state.value in setOf(MicState.OFF, MicState.MUTED_BY_POLICY))
            assertTrue("$how", p.port.captureClosed)
            assertEquals("$how", 1, p.input.starts)
            assertFalse(p.input.open)
        }
    }

    @Test
    fun `a late end of a reply that was stopped does not touch the next one`() = runTest {
        val p = Phone(this)
        p.port.speak("first", null)
        p.main.run()
        val first = p.output.pending!!
        p.port.stopSpeaking()
        p.main.run()
        p.port.speak("second", null)
        p.main.run()
        settle()
        first.invoke()
        settle()
        assertTrue("the second reply is still playing: the first one's end was dropped by its token", p.port.speaking)
    }
}
