// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** H1: a port that throws while the microphone is released cannot leave it open or skip the speaker. */
class MicrophoneReleaseTest {
    private class ThrowingPort : AudioPort {
        var closes = 0
        var stops = 0
        override fun requestPermission() = Unit
        override fun openCapture() = Unit
        override fun closeCapture() {
            closes++
            throw RuntimeException("SpeechRecognizer should be used only from the application's main thread")
        }

        override fun finishUtterance() = Unit
        override fun speak(text: String, voice: String?) = Unit
        override fun stopSpeaking() {
            stops++
            throw IllegalStateException("the speech engine is gone")
        }
    }

    @Test
    fun releaseRunsEveryStepAndEndsClosedWhenThePortThrows() {
        for (release in listOf<(Microphone) -> Unit>({ it.stop() }, { it.disconnect() }, { it.setPolicyMuted(true) })) {
            val port = ThrowingPort()
            val metrics = AssistantMetrics()
            val mic = Microphone(port, Clock { 0 }, metrics)
            mic.talk()
            mic.onAudio(AudioEvent.PermissionGranted)
            mic.onAudio(AudioEvent.CaptureStarted)
            assertTrue(mic.captureOpen)
            release(mic)
            assertFalse("closed even though the port threw", mic.captureOpen)
            assertTrue(mic.state.value == MicState.OFF || mic.state.value == MicState.MUTED_BY_POLICY)
            assertEquals(1, port.closes)
            assertEquals(1L, metrics.snapshot().counter(Counter.AUDIO_RELEASE_FAILURES))
        }
    }

    @Test
    fun aThrowingCloseDoesNotSkipStoppingTheReply() {
        val port = ThrowingPort()
        val metrics = AssistantMetrics()
        val mic = Microphone(port, Clock { 0 }, metrics)
        mic.thinking()
        mic.reply("A reply.", null, speak = true)
        assertEquals(MicState.SPEAKING, mic.state.value)
        mic.stop()
        assertEquals(MicState.OFF, mic.state.value)
        assertEquals("the speaker was still told to stop", 1, port.stops)
        mic.talk()
        assertEquals("Talk still works afterwards", MicState.REQUESTING, mic.state.value)
    }
}
