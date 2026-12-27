// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.link.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the encoder actually produced is checked before anything reaches the car: its codec configuration must hold an
 * SPS and a PPS, the SPS must say Baseline (profile_idc 66; constrained Baseline is 66 with constraint_set1) and the
 * frame size the car asked for. Synthetic parameter sets ([TestStreams]).
 */
class StreamCheckTest {
    private fun sps(profile: Int, constraints: Int, level: Int, widthMbs: Int, heightMbs: Int, cropBottom: Int): ByteArray =
        TestStreams.sps(profile, constraints, level, widthMbs, heightMbs, cropBottom)

    private val pps = TestStreams.pps

    private fun config(vararg nals: ByteArray): ByteArray = TestStreams.annexB(*nals)

    @Test
    fun aBaselineTenEightyConfigurationPasses() {
        val sps = sps(66, 0xC0, 40, 120, 68, cropBottom = 8)
        val facts = StreamCheck.sps(config(sps, pps))!!
        assertEquals(66, facts.profileIdc)
        assertTrue("constraint_set1: constrained Baseline", facts.constrainedBaseline)
        assertEquals(40, facts.levelIdc)
        assertEquals(1920 to 1080, facts.width to facts.height)
        assertNull(StreamCheck.verify(config(sps, pps), Size(1920, 1080)))
        assertNull(StreamCheck.verify(config(sps(66, 0x00, 31, 50, 30, 0), pps), Size(800, 480)))
    }

    @Test
    fun aHighProfileStreamIsRefusedBeforeTheCarSeesIt() {
        val high = sps(100, 0x00, 40, 120, 68, cropBottom = 8)
        val problem = StreamCheck.verify(config(high, pps), Size(1920, 1080))
        assertEquals(StreamProblem.Kind.NOT_BASELINE, problem?.kind)
        assertTrue(problem!!.detail, "100" in problem.detail)
    }

    @Test
    fun theWrongSizeAndMissingParameterSetsAreRefused() {
        val padded = sps(66, 0xC0, 40, 120, 68, cropBottom = 0) // 1920x1088: no crop
        assertEquals(StreamProblem.Kind.WRONG_SIZE, StreamCheck.verify(config(padded, pps), Size(1920, 1080))?.kind)
        assertEquals(StreamProblem.Kind.NO_SPS, StreamCheck.verify(config(pps), Size(1920, 1080))?.kind)
        assertEquals(StreamProblem.Kind.NO_PPS, StreamCheck.verify(config(padded), Size(1920, 1088))?.kind)
        assertEquals(
            StreamProblem.Kind.UNREADABLE_SPS,
            StreamCheck.verify(config(byteArrayOf(0x67, 66)), Size(1, 1))?.kind
        )
        assertTrue(StreamCheck.hasBoth(config(padded, pps)))
        assertTrue(!StreamCheck.hasBoth(config(padded)))
    }
}
