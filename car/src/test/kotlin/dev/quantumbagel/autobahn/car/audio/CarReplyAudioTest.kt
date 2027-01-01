// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** A reply and the car's audio focus: a first no isn't the last word, and a loss while it plays is. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class CarReplyAudioTest(private val unit: SimulatedUnit) {
    companion object {
        private val phone by lazy { throwawayPhone("Autobahn car audio test") }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    /** The reply player on a session with a car that answers so: first to lowering its own sound, then to pausing it. */
    private suspend fun TestScope.replies(lower: Int, pause: Int): CarReplyAudio {
        val clock = MonotonicClock { testScheduler.currentTime }
        val link = MemoryLink.pair()
        val profile = unit.profile.copy(behavior = unit.behavior.copy(audioFocusGrant = pause, duckingFocusGrant = lower))
        SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), clock).start(backgroundScope)
        val session = CarSession(link.phone, phone, SessionConfig(touchConvention = profile.touchConvention), clock)
        session.start(backgroundScope)
        val audio = CarReplyAudio(session, backgroundScope, AudioConfig(48_000, 16, 2))
        val streaming = CompletableDeferred<Unit>()
        backgroundScope.launch {
            session.events.collect {
                if (it is CarEvent.VideoReady) streaming.complete(Unit)
                if (it is CarEvent.AudioFocus) audio.onFocusChange(it.gained) // as the host does
            }
        }
        streaming.await()
        return audio
    }

    @Test
    fun aCarThatOnlyPausesItsOwnSoundPlaysTheReplyUntilItTakesTheSoundBack() = runTest {
        val audio = replies(lower = AudioFocusNotification.LOSS, pause = AudioFocusNotification.GAIN)
        // Twice: the answer to the first one's release must not end the second.
        repeat(2) { assertEquals(ReplyOutcome.Completed(3_840), audio.play(ByteArray(3_840))) }

        // Two seconds of sound.
        val long = async { audio.play(ByteArray(384_000)) }
        delay(500)
        audio.onFocusChange(gained = false)
        assertEquals(ReplyOutcome.Interrupted(InterruptReason.FOCUS_LOST, 384_000), long.await())
    }

    @Test
    fun aCarThatGivesNoSoundAtAllRefuses() = runTest {
        val audio = replies(lower = AudioFocusNotification.LOSS, pause = AudioFocusNotification.LOSS)
        assertEquals(ReplyOutcome.Refused, audio.play(ByteArray(3_840)))
    }
}
