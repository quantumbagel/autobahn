// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ReplyInterruptionTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    @Test fun lossDuringPlaybackAndStopBeforeGrantCannotRestartAudio() = runTest {
        val wire = MemoryLink.pair()
        val clock = MonotonicClock { testScheduler.currentTime }
        val phone = throwawayPhone("audio interruptions")
        val session = CarSession(wire.phone, phone, clock = clock)
        val car = SimulatedHeadUnit(wire.headUnit, unit.profile, clock = clock)
        var audio: CarReplyAudio? = null
        backgroundScope.launch {
            session.events.collect { event ->
                if (event is CarEvent.ServicesDiscovered) {
                    val format = event.services.mediaAudio?.mediaSink?.audioConfigs?.firstOrNull()
                    audio = CarReplyAudio(session, backgroundScope, format)
                }
                if (event is CarEvent.AudioFocus) audio?.onFocusChange(event.gained)
            }
        }
        try {
            session.start(backgroundScope)
            car.start(backgroundScope)
            withTimeout(10_000) { session.state.first { it is LinkState.Streaming } }
            runCurrent()
            val player = checkNotNull(audio)
            val chunk = ByteArray(1920)
            val reply = async { player.play(flow { emit(chunk); awaitCancellation() }) }
            withTimeout(3_000) { car.awaitRecord { it.audioBytes == chunk.size.toLong() } }
            car.interruptAudio()
            assertEquals(ReplyOutcome.Interrupted(InterruptReason.FOCUS_LOST, 1920), withTimeout(2_000) { reply.await() })
            runCurrent()
            assertFalse(car.record().audioStarted)
            assertFalse(player.playing.value)
            assertEquals(0, CarResources.replies.get())

            // Stop after the request went out but before the car's gain reaches the phone.
            wire.toPhone.pause()
            val waiting = async { player.play(chunk) }
            testScheduler.advanceTimeBy(600)
            runCurrent()
            assertTrue(player.playing.value)
            player.stop()
            assertEquals(ReplyOutcome.Interrupted(InterruptReason.STOPPED, 0), waiting.await())
            runCurrent()
            wire.toPhone.resume()
            runCurrent()
            assertFalse(car.record().audioStarted)
            assertEquals(1920L, car.record().audioBytes)
            assertEquals(ReplyOutcome.Completed(1920), player.play(chunk))
            runCurrent()
            assertEquals(3840L, car.record().audioBytes)
            assertFalse(car.record().audioStarted)

            // The car takes a second of speech at once and plays it for a second: only then is the reply over.
            val format = checkNotNull(player.format)
            val second = ByteArray(format.sampleRate * format.channels * format.bitsPerSample / 8)
            val began = testScheduler.currentTime
            val long = async { player.play(second) }
            withTimeout(500) { car.awaitRecord { it.audioBytes == 3840L + second.size } }
            testScheduler.advanceTimeBy(500)
            assertTrue("stopped with half of it unheard", car.record().audioStarted)
            assertEquals(ReplyOutcome.Completed(second.size.toLong()), long.await())
            assertTrue("over after ${testScheduler.currentTime - began} ms", testScheduler.currentTime - began >= 1_000)
            player.close()
            assertEquals(ReplyOutcome.NoSession, player.play(chunk))
            assertEquals(0, CarResources.replies.get())
            assertFalse(session.microphoneOpen.value)
        } finally {
            session.detached()
            runCurrent()
            phone.destroy()
        }
    }
}
