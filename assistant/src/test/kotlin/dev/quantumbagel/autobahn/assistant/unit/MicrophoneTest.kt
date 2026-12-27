// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.FakeAudio
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneTest {
    private var now = 0L
    private val audio = FakeAudio()
    private val metrics = AssistantMetrics()
    private val mic = Microphone(audio, Clock { now }, metrics)
    private val interrupts = ArrayList<CancelCause>()

    init {
        mic.onInterrupt = { interrupts += it }
    }

    private fun listening() {
        mic.talk()
        now += 120
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
    }

    private fun hearing() {
        listening()
        mic.onAudio(AudioEvent.SpeechStarted)
    }

    private fun speaking() {
        hearing()
        mic.onAudio(AudioEvent.SpeechEnded("hello"))
        mic.reply("hi there", null, speak = true)
    }

    private fun requesting() {
        mic.talk()
    }

    @Test
    fun noPathLeavesTheMicrophoneOpen() {
        val reach = mapOf<String, Microphone.() -> Unit>(
            "requesting" to { requesting() },
            "listening" to { listening() },
            "hearing" to { hearing() },
            "speaking" to { speaking() },
        )
        val release = mapOf<String, Microphone.() -> Unit>(
            "stop" to { stop() },
            "disconnect" to { disconnect() },
            "permission lost" to { onAudio(AudioEvent.PermissionLost) },
            "capture error" to { onAudio(AudioEvent.CaptureError("device busy")) },
            "policy mute" to { setPolicyMuted(true) },
        )
        for ((reached, r) in reach) for ((how, rel) in release) {
            val a = FakeAudio()
            val m = Microphone(a, Clock { 0 }, AssistantMetrics())
            m.r()
            m.rel()
            assertFalse("capture open after $how while $reached", a.captureOpen)
            assertFalse("still speaking after $how while $reached", a.speaking)
            assertTrue(
                "$how while $reached left ${m.state.value}",
                m.state.value in setOf(MicState.OFF, MicState.ERROR, MicState.MUTED_BY_POLICY)
            )
            // Late platform callbacks can never reopen it.
            m.onAudio(AudioEvent.PermissionGranted)
            m.onAudio(AudioEvent.CaptureStarted)
            assertFalse("late callbacks reopened capture after $how while $reached", a.captureOpen)
        }
    }

    @Test
    fun talkListensAndRecordsTalkToMicTime() {
        listening()
        assertEquals(MicState.LISTENING, mic.state.value)
        assertTrue(audio.captureOpen)
        assertEquals(120L, metrics.snapshot().histograms.getValue(Histogram.TALK_TO_MIC_MS).maxMs)
    }

    @Test
    fun talkAgainWhileListeningTogglesOffAndWhileHearingFinishesTheUtterance() {
        listening()
        mic.talk()
        assertEquals(MicState.OFF, mic.state.value)
        assertFalse(audio.captureOpen)

        val words = ArrayList<String>()
        mic.onUtterance = { words += it }
        hearing()
        mic.talk()
        assertTrue(audio.log.last() == "finish")
        mic.onAudio(AudioEvent.SpeechEnded("put the clock left"))
        assertEquals(listOf("put the clock left"), words)
        assertEquals(MicState.THINKING, mic.state.value)
        assertFalse("capture closes at the end of the utterance", audio.captureOpen)
    }

    @Test
    fun aReplyIsInterruptedByTalkOrNewInputOrStop() {
        speaking()
        mic.talk()
        assertFalse(audio.speaking)
        assertEquals(listOf(CancelCause.TALK_BARGE_IN), interrupts)
        mic.stop()

        speaking()
        mic.interruptReply()
        assertFalse(audio.speaking)
        assertEquals(MicState.OFF, mic.state.value)

        speaking()
        mic.stop()
        assertFalse(audio.speaking)
    }

    @Test
    fun afterAReconnectTheMicrophoneStaysClosedUntilAFreshTalk() {
        listening()
        mic.disconnect()
        mic.reconnect()
        assertEquals(MicState.OFF, mic.state.value)
        val requests = audio.permissionRequests
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        assertFalse(audio.captureOpen)
        assertEquals(requests, audio.permissionRequests)

        mic.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        assertTrue("only a fresh Talk opens it", audio.captureOpen)
    }

    @Test
    fun policyMuteRefusesTalkAndPermissionDenialIsAnError() {
        mic.setPolicyMuted(true)
        assertFalse(mic.talk())
        assertEquals(MicState.MUTED_BY_POLICY, mic.state.value)
        mic.setPolicyMuted(false)
        mic.talk()
        mic.onAudio(AudioEvent.PermissionDenied)
        assertEquals(MicState.ERROR, mic.state.value)
        assertFalse(audio.captureOpen)
    }

    @Test
    fun stateIsAFlowForTheIndicator() = runTest {
        val seen = ArrayList<MicState>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { mic.state.toList(seen) }
        hearing()
        mic.stop()
        job.cancel()
        assertEquals(
            listOf(
                MicState.OFF,
                MicState.REQUESTING,
                MicState.LISTENING,
                MicState.HEARING_SPEECH,
                MicState.OFF
            ), seen
        )
    }
}
