// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** Synthetic 16 kHz sound. Says nothing about a real cabin. */
internal object Sound {
    fun quiet(ms: Int) = DoubleArray(ms * 16)

    /** Low-passed noise with a little hiss that swells by 1.5 dB, of [level] mean amplitude. */
    fun road(ms: Int, level: Int, seed: Long = 1): DoubleArray {
        val random = Random(seed)
        val keep = exp(-2 * PI * 150 / 16_000)
        var low = 0.0
        val sound = DoubleArray(ms * 16) {
            low = keep * low + (1 - keep) * random.nextGaussian()
            (low + 0.03 * random.nextGaussian()) * (1 + 0.19 * sin(2 * PI * 0.23 * it / 16_000))
        }
        return sound.scaledTo(level)
    }

    /** Syllables of 180 ms, 70 ms apart, of a voice at 140 Hz; [level] is the mean amplitude within them. */
    fun speech(ms: Int, level: Int): DoubleArray = DoubleArray(ms * 16) {
        val at = it % (250 * 16)
        if (at >= 180 * 16) 0.0 else {
            val t = 2 * PI * 140 * it / 16_000
            minOf(1.0, at / 160.0, (180 * 16 - at) / 160.0) * (sin(t) + sin(2 * t) / 2 + sin(3 * t) / 3) * level * 1.35
        }
    }

    /** A bump of [ms] in the middle of 300 ms of quiet. */
    fun bump(ms: Int) = quiet(150) + DoubleArray(ms * 16) { if (it / 20 % 2 == 0) 9_000.0 else -9_000.0 } + quiet(150 - ms)

    infix fun DoubleArray.over(noise: DoubleArray) = DoubleArray(noise.size) { noise[it] + if (it < size) this[it] else 0.0 }

    private fun DoubleArray.scaledTo(level: Int): DoubleArray {
        val mean = sumOf { abs(it) } / size
        return DoubleArray(size) { this[it] * level / mean }
    }

    fun DoubleArray.pcm() = ByteArray(size * 2).also {
        forEachIndexed { i, value ->
            val sample = value.toInt().coerceIn(-32_768, 32_767)
            it[2 * i] = sample.toByte()
            it[2 * i + 1] = (sample shr 8).toByte()
        }
    }

    fun ByteArray.packets(size: Int) = indices.step(size).map { copyOfRange(it, minOf(it + size, this.size)) }
}

class SpeechDetectorTest {
    private fun DoubleArray.packets(size: Int = 640) = with(Sound) { pcm().packets(size) }
    private infix fun DoubleArray.over(noise: DoubleArray) = with(Sound) { this@over over noise }

    /** The times in ms at which speech began and ended, alternating. */
    private fun changes(sound: DoubleArray, detector: VoiceDetector = VoiceDetector()): List<Int> {
        var was = detector.speaking
        return sound.packets().mapIndexedNotNull { i, packet ->
            detector.accept(packet)
            if (detector.speaking == was) null else ((i + 1) * 20).also { was = !was }
        }
    }

    /** The time in ms at which the request ended. */
    private fun end(sound: DoubleArray): Int? {
        val pointer = EndPointer()
        val packets = sound.packets()
        for ((i, packet) in packets.withIndex()) {
            pointer.accept(packet)
            if (pointer.done) return (i + 1) * 20
        }
        return null
    }

    @Test
    fun silenceAndFaintNoiseAreNotSpeech() {
        for (sound in listOf(Sound.quiet(10_000), Sound.road(10_000, 200))) {
            assertEquals(emptyList<Int>(), changes(sound))
            assertEquals("as before", 7_000, end(sound))
        }
    }

    @Test
    fun steadyRoadNoiseStopsCountingAsSpeechOnceItIsKnown() {
        for (seed in 1L..4L) for (level in listOf(600, 1_500)) {
            val changes = changes(Sound.road(60_000, level, seed))
            assertEquals("$seed, $level: $changes", 2, changes.size)
            assertTrue("$seed, $level: $changes", changes[1] in 3_900..4_500)
        }
    }

    @Test
    fun noiseThatStartsLaterIsNotSpeechForever() {
        val changes = changes(Sound.quiet(5_000) + Sound.road(20_000, 1_500))
        assertEquals("$changes", 2, changes.size)
        assertTrue("$changes", changes[1] in 8_900..9_500)
    }

    @Test
    fun speechOverRoadNoiseIsHeardFromItsStartToItsEnd() {
        for (seed in 1L..4L) {
            val sound = (Sound.quiet(8_000) + Sound.speech(2_930, 3_200)) over Sound.road(16_000, 800, seed)
            val changes = changes(sound).drop(2)
            assertEquals("$seed: $changes", 2, changes.size)
            assertTrue("$seed: $changes", changes[0] in 8_100..8_160)
            assertTrue("$seed: $changes", changes[1] in 11_780..12_100)
        }
    }

    @Test
    fun softAndNormalSpeechBeginAndEndAsWithoutNoiseHandling() {
        for (level in listOf(700, 3_000)) {
            // The last syllable ends at 5 930 ms.
            val sound = Sound.quiet(4_000) + Sound.speech(1_930, level) + Sound.quiet(2_000)
            val changes = changes(sound)
            assertEquals("$level: $changes", 2, changes.size)
            assertTrue("$level: $changes", changes[0] in 4_100..4_140)
            assertTrue("$level: $changes", changes[1] in 6_800..6_840)
        }
    }

    @Test
    fun longSpeechWithoutPausesIsNotTakenForNoise() {
        for (level in listOf(700, 3_000)) {
            assertEquals("$level", 1, changes(Sound.speech(25_000, level)).size)
            assertEquals("$level", null, end(Sound.speech(25_000, level)))
        }
    }

    @Test
    fun aPauseForThoughtDoesNotEndTheRequest() {
        for (noise in listOf(0, 800)) for (level in listOf(700, 3_200)) for (pause in listOf(400, 500, 600, 700)) {
            if (noise > 0 && level < 2 * noise) continue
            val said = Sound.quiet(6_000) + Sound.speech(1_430, level) + Sound.quiet(pause) + Sound.speech(1_430, level)
            val length = said.size / 16
            val sound = said over if (noise == 0) Sound.quiet(length + 2_000) else Sound.road(length + 2_000, noise)
            val changes = changes(sound).takeLast(2)
            val which = "noise $noise, speech $level, pause $pause: $changes"
            assertTrue(which, changes[0] in 6_100..6_200)
            assertTrue(which, changes[1] in length + 840..length + 1_200)
            assertTrue(which, end(sound)!! in length + 840..length + 1_200)
        }
    }

    @Test
    fun bumpsNeitherBeginSpeechNorKeepItOpen() {
        for (ms in listOf(5, 20, 40)) {
            val bumps = (1..20).map { Sound.bump(ms) }.reduce(DoubleArray::plus)
            assertEquals("$ms", emptyList<Int>(), changes(bumps))
            // Windows with a bump in them are not quiet, so they can come on top of the 900 ms.
            val sound = Sound.speech(1_430, 3_000) + bumps
            val ended = changes(sound)[1]
            assertTrue("$ms: $ended", ended in 2_320..2_600)
            assertEquals("$ms", ended, end(sound))
        }
    }

    @Test
    fun aShortWordAfterAPauseStartsThePauseAgain() {
        val word = DoubleArray(80 * 16) { 3_000 * sin(2 * PI * 200 * it / 16_000) }
        val sound = Sound.speech(1_430, 3_000) + Sound.quiet(700) + word + Sound.quiet(2_000)
        assertTrue("${changes(sound)}", changes(sound)[1] in 3_100..3_140)
        assertTrue("${end(sound)}", end(sound)!! in 3_100..3_140)
    }

    @Test
    fun aRequestInNoiseEndsAndALateOneIsWaitedFor() {
        val early = Sound.speech(1_930, 3_200) over Sound.road(20_000, 800)
        assertTrue("${end(early)}", end(early)!! in 3_900..4_300)
        val noise = Sound.road(20_000, 800)
        assertTrue("as long as in silence: ${end(noise)}", end(noise)!! in 7_000..7_020)
        val late = (Sound.quiet(5_500) + Sound.speech(2_930, 3_200)) over noise
        assertTrue("${end(late)}", end(late)!! in 9_280..9_700)
    }

    @Test
    fun howPacketsAreSplitChangesNothing() {
        val said = Sound.quiet(990) + Sound.speech(1_430, 1_000) + Sound.quiet(500) + Sound.bump(20) +
                Sound.speech(1_430, 3_000) + Sound.quiet(1_500) + Sound.speech(680, 3_000) + Sound.quiet(1_500)
        fun clips(size: Int): List<ByteArray> {
            val clips = mutableListOf<ByteArray>()
            var begun = 0
            val audio = TurnAudio({ begun++ }, { clips += it })
            said.packets(size).forEach(audio::accept)
            assertEquals(clips.size, begun)
            return clips
        }

        val whole = with(Sound) { said.pcm() }
        val expected = clips(640)
        assertEquals(2, expected.size)
        // The clip is exactly the microphone's sound, with what came before the onset.
        val at = (0..whole.size - expected[0].size step 640).first { from ->
            expected[0].indices.all { whole[from + it] == expected[0][it] }
        }
        assertTrue("$at", at / 32 in 600..990)
        for (size in listOf(2, 62, 638, 1_000, 3_200, 32_000)) {
            val clips = clips(size)
            assertEquals("$size", 2, clips.size)
            for (i in clips.indices) assertArrayEquals("$size", expected[i], clips[i])

            val detector = VoiceDetector()
            val pointer = EndPointer()
            said.packets(size).forEach { detector.accept(it); if (!pointer.done) pointer.accept(it) }
            assertFalse("$size", detector.speaking)
            assertTrue("$size", pointer.heard && pointer.done)
        }
    }

    @Test
    fun clearingForgetsTheSoundBefore() {
        val clips = mutableListOf<ByteArray>()
        val audio = TurnAudio({}, { clips += it })
        Sound.speech(1_000, 3_000).packets(3_200).forEach(audio::accept)
        audio.clear()
        Sound.quiet(2_000).packets(3_200).forEach(audio::accept)
        assertTrue(clips.isEmpty())
        val tone = DoubleArray(100 * 16) { 2_000.0 }
        (tone + Sound.quiet(900)).packets(3_200).forEach(audio::accept)
        assertArrayEquals(with(Sound) { (Sound.quiet(300) + tone + Sound.quiet(900)).pcm() }, clips.single())
    }
}
