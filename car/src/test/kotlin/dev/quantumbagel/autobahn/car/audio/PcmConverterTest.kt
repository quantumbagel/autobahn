// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmConverterTest {
    private fun cfg(rate: Int, channels: Int, bits: Int = 16) = AudioConfig(rate, bits, channels)

    private fun pcm(vararg samples: Int): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            out[2 * i] = (s and 0xFF).toByte()
            out[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun samples(b: ByteArray): List<Int> =
        List(b.size / 2) { (b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 0xFF) }

    private fun convert(input: ByteArray, from: AudioConfig, to: AudioConfig) = PcmConverter.convert(input, from, to)

    @Test
    fun equalFormatsPassThroughUntouched() {
        val a = cfg(48_000, 2)
        val data = ByteArray(1_001) { it.toByte() } // even an odd length: nothing is looked at
        val c = PcmConverter.create(a, a)!!
        assertSame(data, c.convert(data))
        assertEquals(0, c.finish().size)
    }

    @Test
    fun monoToStereoRepeatsEachSample() {
        val out = convert(pcm(1, -2, 300, -32768, 32767), cfg(16_000, 1), cfg(16_000, 2))
        assertEquals(listOf(1, 1, -2, -2, 300, 300, -32768, -32768, 32767, 32767), samples(out))
    }

    @Test
    fun stereoToMonoAveragesTheChannelsWithoutOverflow() {
        val out = convert(
            pcm(100, 300, -100, -300, 32767, 32767, -32768, -32768, 1000, -1000, 7, 0),
            cfg(16_000, 2), cfg(16_000, 1),
        )
        assertEquals(listOf(200, -200, 32767, -32768, 0, 3), samples(out))
        assertEquals(
            "one channel of silence on the right halves the left",
            listOf(500),
            samples(convert(pcm(1000, 0), cfg(8_000, 2), cfg(8_000, 1)))
        )
    }

    @Test
    fun upsamplingInterpolatesLinearlyAndHoldsTheLastSampleForTheTail() {
        val out = convert(pcm(0, 300, 600, 900), cfg(16_000, 1), cfg(48_000, 1))
        assertEquals(
            "12 frames: four input frames at three times the rate",
            listOf(0, 100, 200, 300, 400, 500, 600, 700, 800, 900, 900, 900),
            samples(out),
        )
    }

    @Test
    fun downsamplingKeepsTheFramesThatLineUpAndInterpolatesBetweenTheOthers() {
        val ramp = IntArray(30) { it * 100 }
        val out = samples(convert(pcm(*ramp), cfg(48_000, 1), cfg(16_000, 1)))
        assertEquals((0 until 10).map { it * 300 }, out)

        // 44.1 kHz down to 16 kHz: every output sits between two inputs; values follow the ramp.
        val odd = samples(convert(pcm(*IntArray(441) { it * 10 }), cfg(44_100, 1), cfg(16_000, 1)))
        odd.forEachIndexed { n, v ->
            assertEquals(
                "frame $n",
                (n * 44_100.0 / 16_000 * 10).roundToInt().toDouble(),
                v.toDouble(),
                1.0
            )
        }
        assertEquals(160, odd.size)
    }

    @Test
    fun theOutputLengthIsTheRoundedRatioOfTheInput() {
        for ((from, to) in listOf(
            16_000 to 48_000,
            48_000 to 16_000,
            44_100 to 48_000,
            22_050 to 48_000,
            48_000 to 44_100,
            8_000 to 16_000
        )) {
            for (frames in listOf(1, 2, 7, 441, 1_000, 4_800)) {
                val out = convert(pcm(*IntArray(frames) { it % 1000 }), cfg(from, 1), cfg(to, 1))
                val ideal = frames * to.toDouble() / from
                assertTrue(
                    "$from->$to, $frames frames: got ${out.size / 2}, ideal $ideal",
                    abs(out.size / 2 - ideal) <= 1.0
                )
            }
        }
        assertEquals(480, convert(pcm(*IntArray(441)), cfg(44_100, 1), cfg(48_000, 1)).size / 2)
    }

    @Test
    fun aSineSurvivesTheTripFromSpeechRateToTheCarsRate() {
        val from = cfg(16_000, 1)
        val to = cfg(48_000, 2)
        val amplitude = 20_000.0
        fun tone(rate: Int, n: Int) = IntArray(n) { (amplitude * sin(2 * PI * 440 * it / rate)).roundToInt() }
        val out = samples(convert(pcm(*tone(16_000, 1_600)), from, to)) // 100 ms
        val ideal = tone(48_000, 4_800)
        assertEquals(2 * 4_800, out.size)
        var worst = 0.0
        for (n in 0 until 4_800 - 3) {
            worst = maxOf(worst, abs(out[2 * n] - ideal[n]).toDouble(), abs(out[2 * n + 1] - ideal[n]).toDouble())
        }
        // Linear interpolation of a 440 Hz tone at 16 kHz is off by about (2*pi*440/16000)^2 / 8 = 0.37 % of the amplitude.
        assertTrue("worst error $worst of amplitude $amplitude", worst < 0.005 * amplitude)
    }

    @Test
    fun streamingGivesTheSameBytesWhateverTheChunking() {
        val random = Random(42)
        val formats = listOf(
            cfg(16_000, 1) to cfg(48_000, 2),
            cfg(24_000, 1) to cfg(44_100, 2),
            cfg(44_100, 2) to cfg(16_000, 1),
            cfg(48_000, 2) to cfg(48_000, 1),
            cfg(8_000, 1) to cfg(48_000, 1),
            cfg(22_050, 2) to cfg(48_000, 2),
        )
        for ((from, to) in formats) {
            val input = ByteArray(2 * from.channels * 5_000).also { random.nextBytes(it) }
            val whole = convert(input, from, to)
            repeat(20) {
                val c = PcmConverter.create(from, to)!!
                val out = java.io.ByteArrayOutputStream()
                var at = 0
                while (at < input.size) {
                    val take = minOf(input.size - at, random.nextInt(1, 700)) // odd sizes split frames and samples
                    out.write(c.convert(input.copyOfRange(at, at + take)))
                    at += take
                }
                out.write(c.finish())
                assertArrayEquals("$from -> $to", whole, out.toByteArray())
            }
        }
    }

    @Test
    fun nothingEverLeavesTheRangeOfItsInputs() {
        val square = pcm(*IntArray(2_000) { if ((it / 7) % 2 == 0) 32767 else -32768 })
        val out = samples(convert(square, cfg(44_100, 1), cfg(48_000, 2)))
        assertTrue(out.all { it in -32768..32767 })
        val extremes = pcm(32767, -32768, 32767, -32768, 32767, -32768)
        assertTrue(samples(convert(extremes, cfg(8_000, 1), cfg(48_000, 1))).all { it in -32768..32767 })
    }

    @Test
    fun emptyInputGivesEmptyOutputAndAPartialLastFrameIsDropped() {
        assertEquals(0, convert(ByteArray(0), cfg(16_000, 1), cfg(48_000, 2)).size)
        val c = PcmConverter.create(cfg(8_000, 2), cfg(8_000, 1))!!
        val body = c.convert(pcm(10, 30, 50, 70) + byteArrayOf(9, 9, 9)) // two frames and 3 stray bytes
        assertEquals(listOf(20, 60), samples(body))
        assertEquals(0, c.finish().size)
    }

    @Test
    fun unsupportedFormatsHaveNoConverter() {
        val good = cfg(48_000, 2)
        assertTrue(PcmConverter.supports(good))
        for (bad in listOf(
            cfg(48_000, 2, bits = 8),
            cfg(48_000, 2, bits = 24),
            cfg(48_000, 3),
            cfg(48_000, 0),
            cfg(0, 2),
            cfg(-5, 1)
        )) {
            assertFalse("$bad", PcmConverter.supports(bad))
            assertNull(PcmConverter.create(bad, good))
            assertNull(PcmConverter.create(good, bad))
            assertFalse(PcmConverter.canConvert(bad, good))
        }
        try {
            PcmConverter.convert(ByteArray(4), cfg(48_000, 2, bits = 8), good)
            fail("an unsupported format must not convert")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("cannot convert"))
        }
    }

    @Test
    fun theFlowOperatorFlushesTheTailAndIsTheIdentityForEqualFormats() = runTest {
        val from = cfg(24_000, 1)
        val to = cfg(48_000, 2)
        val parts = listOf(pcm(0, 100, 200), pcm(300), ByteArray(0), pcm(400, 500))
        val viaFlow = flowOf(*parts.toTypedArray()).convertPcm(from, to).toList().fold(ByteArray(0)) { a, b -> a + b }
        assertArrayEquals(convert(parts.fold(ByteArray(0)) { a, b -> a + b }, from, to), viaFlow)
        assertEquals("six input frames at twice the rate, in stereo", 6 * 2 * 2 * 2, viaFlow.size)

        val same = flowOf(pcm(1, 2, 3))
        assertSame(same, same.convertPcm(to, to))
        assertNotNull(PcmConverter.create(to, to))
    }
}
