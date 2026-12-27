// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecInfo.EncoderCapabilities
import dev.quantumbagel.autobahn.link.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EncoderPlannerTest {
    private val wide = Size(1920, 1080)
    private val compact = Size(800, 480)

    private fun candidate(
        name: String,
        hardware: Boolean = true,
        size: Boolean = true,
        fps: Set<Int> = setOf(30, 60),
        maxLevel: AvcLevel? = AvcLevel.L52,
        baseline: Boolean = true,
        bitrate: IntRange = 1..100_000_000,
        constrained: Boolean = false,
        vbr: Boolean = true,
        cbr: Boolean = true,
    ) = EncoderCandidate(
        name, hardware, size, fps, bitrate, baseline, if (baseline) maxLevel else null,
        constrainedBaselineSupported = constrained, maxConstrainedBaselineLevel = if (constrained) maxLevel else null,
        vbrSupported = vbr, cbrSupported = cbr,
    )

    @Test
    fun levelValuesAreThePlatformOnes() {
        assertEquals(CodecProfileLevel.AVCLevel31, AvcLevel.L31.mediaCodecValue)
        assertEquals(CodecProfileLevel.AVCLevel4, AvcLevel.L4.mediaCodecValue)
        assertEquals(CodecProfileLevel.AVCLevel42, AvcLevel.L42.mediaCodecValue)
        assertEquals(CodecProfileLevel.AVCLevel52, AvcLevel.L52.mediaCodecValue)
        assertEquals(CodecProfileLevel.AVCProfileBaseline, EncoderPlanner.AVC_PROFILE_BASELINE)
        assertEquals(CodecProfileLevel.AVCProfileConstrainedBaseline, EncoderPlanner.AVC_PROFILE_CONSTRAINED_BASELINE)
        assertEquals(EncoderCapabilities.BITRATE_MODE_CBR, EncoderPlanner.BITRATE_MODE_CBR)
    }

    @Test
    fun theLevelFollowsFrameSizeAndRate() {
        assertEquals(AvcLevel.L4, EncoderPlanner.levelFor(wide, 30))
        assertEquals(AvcLevel.L42, EncoderPlanner.levelFor(wide, 60))
        assertEquals(AvcLevel.L31, EncoderPlanner.levelFor(compact, 30))
        assertEquals(AvcLevel.L31, EncoderPlanner.levelFor(Size(1280, 720), 30))
        assertEquals(AvcLevel.L32, EncoderPlanner.levelFor(Size(1280, 720), 60))
        assertEquals(null, EncoderPlanner.levelFor(Size(8192, 8192), 60))
    }

    @Test
    fun aWarmPhoneGetsThirtyPicturesAtALowerBitrateFromTheSameEncoder() {
        val usual = EncoderRequest(wide, headUnitFps = 60)
        val warm = usual.copy(slower = true)
        val encoder = listOf(candidate("hw"))
        assertEquals(60, EncoderPlanner.attempts(usual, encoder).first().fps)
        val slower = EncoderPlanner.attempts(warm, encoder)
        assertTrue("$slower", slower.isNotEmpty() && slower.all { it.fps == 30 && it.bitrate == 3_600_000 && it.codecName == "hw" })
        assertEquals("a small picture stays readable", 1_000_000, EncoderPlanner.attempts(warm.copy(frame = compact), encoder).first().bitrate)
        assertEquals("a car at 24 stays there", 24, EncoderPlanner.wantedFps(warm.copy(headUnitFps = 24)))
    }

    @Test
    fun bitrateIsSixMegabitsForTenEightyThirtyScaledAndClamped() {
        assertEquals(6_000_000, EncoderPlanner.bitrateFor(wide, 30))
        assertEquals(1_111_111, EncoderPlanner.bitrateFor(compact, 30))
        assertEquals(12_000_000, EncoderPlanner.bitrateFor(wide, 60))
        assertEquals(1_000_000, EncoderPlanner.bitrateFor(Size(320, 240), 30))
    }

    @Test
    fun sixtyOnlyWhenOfferedAndAllowed() {
        assertTrue(CarOutputOptions().allowSixtyFps)
        assertEquals(60, EncoderPlanner.wantedFps(EncoderRequest(wide, 60)))
        assertEquals(30, EncoderPlanner.wantedFps(EncoderRequest(wide, 60, allowSixty = false)))
        assertEquals(60, EncoderPlanner.wantedFps(EncoderRequest(wide, 60, allowSixty = true)))
        assertEquals(30, EncoderPlanner.wantedFps(EncoderRequest(wide, 30, allowSixty = true)))
    }

    @Test
    fun everyAttemptKeepsBaselineAndTheLadderOnlyDropsTheLevel() {
        val a = EncoderPlanner.attempts(
            EncoderRequest(wide, 30),
            listOf(candidate("sw", hardware = false), candidate("hw-small", size = false), candidate("hw")),
        )
        assertTrue(
            "no attempt lets the codec choose the profile: $a",
            a.all { it.profile == EncoderPlanner.AVC_PROFILE_BASELINE })
        assertEquals("hw", a[0].codecName)
        assertEquals(AvcLevel.L4, a[0].level)
        assertEquals(null, a[1].level)
        assertEquals(listOf("hw", "sw", "hw-small"), a.map { it.codecName }.distinct())
        assertTrue(a.all { it.fps == 30 && it.keyframeSeconds == 2f && it.width == 1920 && it.height == 1080 })
    }

    @Test
    fun constrainedBaselineComesFirstWhereTheEncoderOffersIt() {
        val a = EncoderPlanner.attempts(EncoderRequest(compact, 30), listOf(candidate("hw", constrained = true)))
        assertEquals(
            listOf(
                EncoderPlanner.AVC_PROFILE_CONSTRAINED_BASELINE to AvcLevel.L31,
                EncoderPlanner.AVC_PROFILE_CONSTRAINED_BASELINE to null,
                EncoderPlanner.AVC_PROFILE_BASELINE to AvcLevel.L31,
                EncoderPlanner.AVC_PROFILE_BASELINE to null,
            ),
            a.map { it.profile to it.level },
        )
    }

    @Test
    fun anEncoderWithoutBaselineIsNeverTriedSoNoneLeftIsATypedFailure() {
        assertTrue(
            EncoderPlanner.attempts(
                EncoderRequest(compact, 30),
                listOf(candidate("high-only", baseline = false))
            ).isEmpty()
        )
        assertTrue(EncoderPlanner.attempts(EncoderRequest(compact, 30), emptyList()).isEmpty())
    }

    @Test
    fun capabilityDecidesTheOrderHardwareFirstAmongThoseThatFit() {
        val a = EncoderPlanner.attempts(
            EncoderRequest(wide, 30),
            listOf(
                candidate("sw-fits", hardware = false),
                candidate("hw-cq-only", vbr = false, cbr = false),
                candidate("hw-no-30", fps = setOf(60)),
                candidate("hw-fits"),
            ),
        )
        assertEquals(listOf("hw-fits", "hw-no-30", "sw-fits", "hw-cq-only"), a.map { it.codecName }.distinct())
    }

    @Test
    fun cbrIsAskedForOnlyFromAnEncoderThatHasNoVbr() {
        val vbr = EncoderPlanner.attempts(EncoderRequest(compact, 30), listOf(candidate("hw")))
        assertTrue(vbr.all { it.bitrateMode == null })
        val cbrOnly = EncoderPlanner.attempts(EncoderRequest(compact, 30), listOf(candidate("hw", vbr = false)))
        assertTrue(cbrOnly.all { it.bitrateMode == EncoderPlanner.BITRATE_MODE_CBR })
    }

    @Test
    fun sixtyFallsBackToThirtyAndIsSkippedWhenTheCodecSaysNo() {
        val yes = EncoderPlanner.attempts(EncoderRequest(wide, 60, allowSixty = true), listOf(candidate("hw")))
        assertEquals(listOf(60, 60, 30, 30), yes.map { it.fps })
        assertEquals(AvcLevel.L42, yes[0].level)
        assertEquals(AvcLevel.L4, yes[2].level)
        val no = EncoderPlanner.attempts(
            EncoderRequest(wide, 60, allowSixty = true),
            listOf(candidate("hw", fps = setOf(30)))
        )
        assertTrue(no.all { it.fps == 30 })
    }

    @Test
    fun sixtyNeedsPositiveRateSizeAndLevelSupport() {
        val candidates = listOf(
            candidate("unknown", fps = emptySet()), candidate("bad-size", size = false),
            candidate("limited", maxLevel = AvcLevel.L4), candidate("fast"),
        )
        val attempts = EncoderPlanner.attempts(EncoderRequest(wide, 60), candidates)
        assertEquals("fast", attempts.first().codecName)
        assertEquals(60, attempts.first().fps)
        assertEquals(setOf("fast"), attempts.filter { it.fps == 60 }.map { it.codecName }.toSet())
        assertTrue(attempts.any { it.fps == 30 })
    }

    @Test
    fun theLevelIsCappedByTheCodecAndBitrateByItsRange() {
        val a = EncoderPlanner.attempts(
            EncoderRequest(wide, 30),
            listOf(candidate("hw", maxLevel = AvcLevel.L31, bitrate = 100_000..4_000_000)),
        )
        assertEquals(AvcLevel.L31, a[0].level)
        assertEquals(4_000_000, a[0].bitrate)
    }
}
