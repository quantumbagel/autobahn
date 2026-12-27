// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** F-26: one car audio seam per stated microphone format, so the assistant keeps its car audio port. */
class CarAudioBridgeTest {
    private class Link(var formats0: CarAudioFormats) : CarAudioLink {
        override val formats: CarAudioFormats get() = formats0
        override fun microphone(): Flow<ByteArray> = emptyFlow()
        override fun canPlay(source: AudioConfig) = true
        override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig) = Unit
    }

    @Test
    fun theSameSeamIsReturnedWhileTheMicrophoneFormatStaysTheSame() = runTest {
        val link = Link(CarAudioFormats(microphone = AudioConfig(16_000, 16, 1)))
        val bridge = CarAudioBridge(link, backgroundScope)
        val first = bridge.seam()
        assertSame(first, bridge.seam())
        link.formats0 = CarAudioFormats(microphone = AudioConfig(8_000, 16, 1))
        val other = bridge.seam()
        assertNotSame(first, other)
        link.formats0 = CarAudioFormats()
        assertNull("a car without a microphone gives no seam", bridge.seam())
    }

    /** A car that plays a reply only once [go] completes, counting what it was given. */
    private class SlowLink : CarAudioLink {
        val go = CompletableDeferred<Unit>()
        var played = 0
        override val formats = CarAudioFormats(microphone = AudioConfig(16_000, 16, 1))
        override fun microphone(): Flow<ByteArray> = emptyFlow()
        override fun canPlay(source: AudioConfig) = true
        override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig) {
            go.await()
            pcm.collect { played++ }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aReplyFasterThanTheCarIsHeldBackNotBufferedWhole() = runTest {
        val link = SlowLink()
        val sink = CarAudioBridge(link, backgroundScope).seam()!!.replies
        sink.begin(PcmFormat(24_000, 1))
        var written = 0
        val synth = backgroundScope.launch {
            repeat(1_000) {
                sink.write(ByteArray(960))
                written++
            }
            sink.end()
        }
        runCurrent()
        assertTrue("buffered $written chunks of a reply the car has not taken", written <= CarAudioBridge.REPLY_BUFFER_CHUNKS + 1)
        link.go.complete(Unit)
        runCurrent()
        assertTrue(synth.isCompleted)
        assertEquals(1_000, link.played)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aPlaybackThatEndsEarlyNeverLeavesTheReplyWaiting() = runTest {
        val link = object : CarAudioLink {
            override val formats = CarAudioFormats(microphone = AudioConfig(16_000, 16, 1))
            override fun microphone(): Flow<ByteArray> = emptyFlow()
            override fun canPlay(source: AudioConfig) = true
            override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig) = Unit // the car stopped it
        }
        val sink = CarAudioBridge(link, backgroundScope).seam()!!.replies
        sink.begin(PcmFormat(24_000, 1))
        val synth = backgroundScope.launch {
            repeat(1_000) { sink.write(ByteArray(960)) }
            sink.end()
        }
        runCurrent()
        assertTrue("the reply's writer was left waiting", synth.isCompleted && !synth.isCancelled)
    }
}
