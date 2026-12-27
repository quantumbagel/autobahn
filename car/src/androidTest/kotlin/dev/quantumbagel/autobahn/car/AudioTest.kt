// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.audio.InterruptReason
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Simulated receiver, in-memory link, emulator: the two audio paths, separately. */
@RunWith(AndroidJUnit4::class)
class AudioTest {
    @Test
    fun microphonePcmArrivesIntactAndClosingTheCollectorReleasesIt() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            val pcm = ByteArray(6_400) { (it * 7 + 3).toByte() }
            val got = ByteArrayOutputStream()
            val mic = h.scope.launch { h.host.openMicrophone().collect { synchronized(got) { got.write(it.pcm) } } }
            eventually(what = "receiver mic open") { h.sim.record().microphoneOpen }
            assertEquals(1, CarResources.microphones.get())
            assertEquals(10, h.sim.injectMicrophone(pcm, chunkBytes = 640))
            eventually(what = "all PCM") { synchronized(got) { got.size() } == pcm.size }
            assertArrayEquals(pcm, synchronized(got) { got.toByteArray() })

            mic.cancel()
            mic.join()
            eventually(what = "receiver mic closed") { !h.sim.record().microphoneOpen }
            assertFalse(h.host.currentSession!!.microphoneOpen.value)
            assertEquals(0, CarResources.microphones.get())

            // Stop while the microphone is open: the flow completes and nothing stays open.
            val again = h.scope.launch { h.host.openMicrophone().collect { } }
            eventually(what = "mic open again") { h.sim.record().microphoneOpen }
            h.bench.stop()
            assertEquals(DiagnosisCode.STOPPED_BY_USER, h.awaitEnded())
            again.join()
            assertFalse(h.sim.record().microphoneOpen)
            h.assertReleased()
        }
    }

    @Test
    fun aReplyInAnyOtherSixteenBitFormatIsConvertedAndDelivered() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            val car = h.host.replyFormat!!
            assertEquals(AudioConfig(48_000, 16, 2), car)
            val speech = AudioConfig(24_000, 16, 1)
            assertTrue(h.host.canPlayReply(speech))
            assertTrue(h.host.canPlayReply(car))
            assertTrue(h.host.canPlayReply(AudioConfig(8_000, 16, 2)))

            // One second of a synthesiser's 24 kHz mono becomes one second of the car's 48 kHz stereo.
            val oneSecond = ByteArray(24_000 * 2) { if (it % 2 == 0) 0xE8.toByte() else 0x03 } // 1000, little-endian
            assertEquals(ReplyOutcome.Completed(48_000L * 2 * 2), h.host.playReply(oneSecond, speech))
            eventually(what = "receiver got the converted reply") { h.sim.record().audioBytes == 192_000L }
            eventually(what = "audio stream stopped") { !h.sim.record().audioStarted }
            assertEquals(0, CarResources.replies.get())

            // A reply that already matches is sent as it is, through the same overload.
            val before = h.sim.record().audioBytes
            val matching = ByteArray(car.sampleRate * car.channels * 2 / 10)
            assertEquals(ReplyOutcome.Completed(matching.size.toLong()), h.host.playReply(matching, car))
            eventually(what = "receiver got the matching reply") { h.sim.record().audioBytes == before + matching.size }

            // A format with no converter is refused before audio focus is even asked for.
            val unsupported = AudioConfig(24_000, 8, 1)
            assertFalse(h.host.canPlayReply(unsupported))
            val messages = h.sim.record().audioMessages
            assertEquals(ReplyOutcome.Refused, h.host.playReply(ByteArray(2_400), unsupported))
            delay(200)
            assertEquals(messages, h.sim.record().audioMessages)
            assertFalse(h.sim.record().audioStarted)

            // And a streamed reply, in odd-sized pieces, converts to the same total.
            val pieces = flow { oneSecond.toList().chunked(1_001).forEach { emit(it.toByteArray()) } }
            val before2 = h.sim.record().audioBytes
            assertEquals(ReplyOutcome.Completed(192_000L), h.host.playReply(pieces, speech))
            eventually(what = "receiver got the streamed reply") { h.sim.record().audioBytes == before2 + 192_000L }
        }
    }

    @Test
    fun replyPcmArrivesAndANewReplyInterruptsTheOld() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.connectAndStream()
            val fmt = h.host.replyFormat!!
            assertEquals(48_000, fmt.sampleRate)
            val half = ByteArray(fmt.sampleRate * fmt.channels * 2 / 2) { (it % 251).toByte() }
            val done = h.host.playReply(half)
            assertEquals(ReplyOutcome.Completed(half.size.toLong()), done)
            eventually(what = "receiver got the reply") { h.sim.record().audioBytes == half.size.toLong() }
            eventually(what = "audio stream stopped") { !h.sim.record().audioStarted }
            assertEquals(0, CarResources.replies.get())

            val slow = flow {
                repeat(100) {
                    emit(ByteArray(3_840))
                    delay(20)
                }
            }
            val first = h.scope.async { h.host.playReply(slow) }
            eventually(what = "first reply streaming") { h.sim.record().audioBytes > half.size + 3_840L }
            val second = h.host.playReply(ByteArray(3_840 * 5))
            val firstOutcome = first.await()
            assertTrue(
                "first: $firstOutcome",
                firstOutcome is ReplyOutcome.Interrupted && firstOutcome.reason == InterruptReason.NEWER_REPLY
            )
            assertEquals(ReplyOutcome.Completed(3_840L * 5), second)
            eventually(what = "audio stream stopped after both") { !h.sim.record().audioStarted }
            assertEquals(0, CarResources.replies.get())

            // Stop during a reply: it ends as interrupted and the sink is closed.
            val third = h.scope.async { h.host.playReply(slow) }
            eventually(what = "third streaming") { h.host.state.value.replyPlaying || CarResources.replies.get() == 1 }
            h.bench.stop()
            val t = third.await()
            assertTrue("third: $t", t is ReplyOutcome.Interrupted)
            h.awaitEnded()
            h.assertReleased()
            assertEquals(ReplyOutcome.NoSession, h.host.playReply(ByteArray(4)))
        }
    }
}
