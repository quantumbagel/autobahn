// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.MediaId
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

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
        val audio = CarReplyAudio(session, backgroundScope, AudioConfig(48_000, 16, 2), nanos = { testScheduler.currentTime * 1_000_000 })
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
        val cut = long.await() as ReplyOutcome.Interrupted
        assertEquals(InterruptReason.FOCUS_LOST, cut.reason)
        // What the car has, it goes on playing. So it has little more than what was heard in this half second.
        assertTrue("${cut.bytesSent / 192} ms sent in 500", cut.bytesSent / 192 in 500..800)
    }

    @Test
    fun aCarThatGivesNoSoundAtAllRefuses() = runTest {
        val audio = replies(lower = AudioFocusNotification.LOSS, pause = AudioFocusNotification.LOSS)
        assertEquals(ReplyOutcome.Refused, audio.play(ByteArray(3_840)))
    }

    /** What the phone's apps play: one level, and a block a millisecond instead of every twenty. */
    private class Apps : PhoneSound {
        override val access = MutableStateFlow<Int?>(null)
        override val allowedGeneration get() = access.value
        val closed = AtomicInteger()

        @Volatile
        var level: Byte = 0
        val blocks = AtomicInteger()

        override fun open(format: AudioConfig) = object : InputStream() {
            override fun close() { closed.incrementAndGet() }
            override fun read() = error("in blocks")
            override fun read(into: ByteArray, off: Int, len: Int): Int {
                Thread.sleep(1)
                into.fill(level, off, off + len)
                blocks.incrementAndGet()
                return len
            }
        }

        override fun onCarTookOver() = error("nobody chose another source")
    }

    @Test
    fun theAppsSoundPlaysUntilTheyAreQuietAndOneReplyDoesNotStopIt() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            withTimeout(20_000) {
                val link = MemoryLink.pair()
                val profile = unit.profile.copy(behavior = unit.behavior.copy(audioFocusGrant = AudioFocusNotification.GAIN))
                val car = SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), MonotonicClock.SYSTEM)
                car.start(scope)
                val session = CarSession(link.phone, phone, SessionConfig(touchConvention = profile.touchConvention), MonotonicClock.SYSTEM)
                session.start(scope)
                val format = AudioConfig(48_000, 16, 2)
                val speakers = CarSpeakers()
                val reply = CarReplyAudio(session, scope, format, speakers)
                val apps = Apps()
                val sound = CarAppSound(session, scope, format, apps, speakers, reply.playing)
                val streaming = CompletableDeferred<Unit>()
                scope.launch {
                    session.events.collect {
                        if (it is CarEvent.VideoReady) streaming.complete(Unit)
                        if (it is CarEvent.AudioFocus) {
                            reply.onFocusChange(it.gained)
                            sound.onFocusChange(it.gained)
                        }
                    }
                }
                streaming.await()
                suspend fun until(happened: () -> Boolean) {
                    while (!happened()) delay(5)
                }

                apps.access.value = session.generation - 1
                sound.start()
                until { apps.access.subscriptionCount.value > 0 }
                assertEquals("the previous car's permission doesn't open capture", 0, apps.blocks.get())
                apps.access.value = session.generation
                until { apps.blocks.get() > 60 }
                assertFalse("silence doesn't take the speakers", car.record().audioStarted)

                apps.level = 1
                until { car.record().let { it.audioStarted && it.audioMessages > 10 } }
                assertEquals(ReplyOutcome.Completed(3_840), reply.play(ByteArray(3_840)))
                val after = car.record().audioMessages
                until { car.record().audioMessages > after + 10 }
                assertEquals(
                    "the reply didn't stop the stream", 0,
                    car.record().messages.count { !it.outgoing && it.channel == profile.audioService && it.id == MediaId.STOP },
                )

                apps.level = 0
                until { !car.record().audioStarted }
                apps.level = 1
                until { car.record().audioStarted }
                apps.access.value = null
                until { apps.closed.get() > 0 && !car.record().audioStarted }
                val stopped = car.record().audioMessages
                apps.access.value = session.generation
                until { car.record().audioStarted && car.record().audioMessages > stopped }
                sound.close()
                until { !car.record().audioStarted }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aReplyOverMusicIsAddedToItAndNeverWrapsAround() = runTest {
        val speakers = CarSpeakers().apply { held = true }
        fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { (samples[it / 2] shr (8 * (it % 2))).toByte() }
        speakers.layOver(pcm(100, -200, 30_000, -30_000))
        val apps = pcm(5, -5, 10_000, -10_000, 7)
        speakers.mixInto(apps)
        assertArrayEquals(pcm(105, -205, 32_767, -32_768, 7), apps)
        speakers.held = false
        assertFalse("the car took its speakers back", speakers.layOver(pcm(1)))
    }
}
