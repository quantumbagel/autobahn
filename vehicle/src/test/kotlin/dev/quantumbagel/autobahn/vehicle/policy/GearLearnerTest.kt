// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure rule: what the car demonstrably does, with margins, and nothing else. */
class GearLearnerTest {
    private val learner = GearLearner()

    /** A little interpreter over [GearLearner]: collects every finding the steps produce. */
    private class Run(private val l: GearLearner) {
        var state = GearLearner.State()
        val findings = ArrayList<Finding>()
        private fun take() {
            state.finding?.let { findings += it }
        }

        fun gear(at: Long, p: GearPosition): Run = apply { state = l.onGear(state, at, p); take() }
        fun other(at: Long): Run = apply { state = l.onTraffic(state, at); take() }
        fun alive(at: Long): Run = apply { state = l.onLiveness(state, at); take() }

        /** Other traffic every second and a liveness tick every half second, [from] to [to]. */
        fun background(from: Long, to: Long): Run = apply {
            var t = from
            while (t <= to) {
                other(t)
                if (t + 500 <= to) alive(t + 500)
                t += 1_000
            }
        }

        val verdicts: List<LearnedDelivery> get() = findings.map { it.delivery }
    }

    private fun run() = Run(learner)

    // ------------------------------------------------------------------ on change

    @Test
    fun aCarIsUndeterminedUntilThereIsPositiveEvidence() {
        val r = run().gear(0, GearPosition.PARK).background(1_000, 600_000)
        assertTrue(r.findings.isEmpty())
    }

    @Test
    fun longSilenceWithALiveLinkAndOtherReadingsThenADifferentValueIsOnChange() {
        val r = run().gear(0, GearPosition.PARK).background(0, 40_000).gear(40_500, GearPosition.DRIVE)
        val f = r.findings.single()
        assertEquals(LearnedDelivery.ON_CHANGE, f.delivery)
        assertEquals(LearnReason.ON_CHANGE_SILENCE, f.evidence.reason)
        assertEquals(40_500L, f.evidence.silenceMs)
        assertEquals(1, f.weight)
    }

    @Test
    fun theSilenceBoundaryIsThirtySecondsExactly() {
        fun at(change: Long) =
            run().gear(0, GearPosition.PARK).background(0, change).gear(change, GearPosition.DRIVE).findings
        assertTrue(at(29_999).isEmpty())
        assertEquals(1, at(30_000).size)
    }

    @Test
    fun thePatternNeedsOtherReadingsNotJustLivenessTicks() {
        val r = run().gear(0, GearPosition.PARK)
        var t = 500L
        while (t < 40_000) {
            r.alive(t); t += 500
        }
        r.gear(40_500, GearPosition.DRIVE)
        assertTrue("the car may have said nothing at all", r.findings.isEmpty())
    }

    @Test
    fun thePatternNeedsALiveLinkNotJustOtherReadings() {
        val r = run().gear(0, GearPosition.PARK)
        var t = 1_000L
        while (t < 40_000) {
            r.other(t); t += 1_000
        }
        // Readings are traffic and so count as alive too: this is the same as having liveness.
        r.gear(40_500, GearPosition.DRIVE)
        assertEquals("a car that keeps sending readings is a live link", 1, r.findings.size)
    }

    @Test
    fun aGapInTheEvidenceBreaksIt() {
        val gappy = run().gear(0, GearPosition.PARK).background(0, 12_000).background(20_000, 41_000)
            .gear(41_500, GearPosition.DRIVE)
        assertTrue("8 s with nothing from the car", gappy.findings.isEmpty())

        val broken = run().gear(0, GearPosition.PARK).background(0, 40_000)
        broken.state = learner.onLinkBreak(broken.state)
        broken.background(40_500, 41_000).gear(41_500, GearPosition.DRIVE)
        assertTrue("a link break forgets the quiet span", broken.findings.isEmpty())
    }

    @Test
    fun theSameValueAgainAfterSilenceIsNotEvidence() {
        val r = run().gear(0, GearPosition.PARK).background(0, 40_000).gear(40_500, GearPosition.PARK)
        assertTrue(r.findings.isEmpty())
    }

    @Test
    fun aCarThatLookedPeriodicNeverQualifiesAsOnChange() {
        val r = run()
        for (i in 0..8) r.gear(i * 1_000L, GearPosition.PARK)
        assertEquals(LearnedDelivery.PERIODIC, r.verdicts.single())
        r.background(9_000, 60_000).gear(60_500, GearPosition.DRIVE)
        assertEquals("a regular run is not silence", listOf(LearnedDelivery.PERIODIC), r.verdicts)
    }

    @Test
    fun evidenceOrderDoesNotMatterWhenTicksArriveLate() {
        // The same ticks, delivered after the gear report that they precede in time.
        val a = run().gear(0, GearPosition.PARK).background(0, 40_000).gear(40_500, GearPosition.DRIVE)
        val b = run().gear(0, GearPosition.PARK).background(0, 39_000).gear(40_500, GearPosition.DRIVE).other(40_000)
            .alive(40_250)
        assertEquals(a.verdicts, b.verdicts)
        assertEquals(1, b.findings.size)
    }

    // ------------------------------------------------------------------ periodic

    @Test
    fun fourRegularRepeatsAfterTheSettlingTimeArePeriodic() {
        val r = run()
        for (i in 0..7) r.gear(i * 1_000L, GearPosition.PARK)
        // counted after the 4 s settling time: 4, 5, 6, 7 s
        val f = r.findings.single()
        assertEquals(LearnedDelivery.PERIODIC, f.delivery)
        assertEquals(4, f.evidence.repeats)
        assertEquals(1_000L, f.evidence.cadenceMs)
        assertEquals(1, f.weight)
    }

    @Test
    fun threeRepeatsAreNotEnoughAndNeitherIsASingleRepeat() {
        val r = run()
        for (i in 0..6) r.gear(i * 1_000L, GearPosition.PARK)
        assertTrue(r.findings.isEmpty())
    }

    @Test
    fun theStartupBurstAndTheResendAreNotACadence() {
        val r = run().gear(0, GearPosition.PARK).gear(40, GearPosition.PARK).gear(150, GearPosition.PARK)
            .gear(230, GearPosition.PARK).gear(3_000, GearPosition.PARK).gear(3_050, GearPosition.PARK)
        assertTrue(r.findings.isEmpty())
        assertTrue(r.background(3_500, 20_000).findings.isEmpty())
    }

    @Test
    fun twoSamplesInOneBatchAndDuplicatesCountOnce() {
        val r = run()
        for (i in 0..9) {
            r.gear(i * 1_000L, GearPosition.PARK)
            r.gear(i * 1_000L + 3, GearPosition.PARK)
            r.gear(i * 1_000L + 120, GearPosition.PARK)
        }
        assertEquals(LearnedDelivery.PERIODIC, r.verdicts.first())
        assertEquals(4, r.findings.first().evidence.repeats)
    }

    @Test
    fun oneLostReportOrAJitteredIntervalDoesNotBreakTheCadence() {
        val times = listOf(0L, 1_100, 1_900, 3_050, 4_000, 5_950, 7_000, 8_100) // one report lost around 5 s
        val r = run()
        times.forEach { r.gear(it, GearPosition.PARK) }
        assertEquals(LearnedDelivery.PERIODIC, r.verdicts.single())
    }

    @Test
    fun irregularOrTooSlowRepeatsAreNotACadence() {
        val irregular = run()
        listOf(0L, 5_000, 5_400, 11_000, 11_300, 12_000, 20_000).forEach { irregular.gear(it, GearPosition.PARK) }
        assertTrue(irregular.findings.isEmpty())
        val tooSlow = run()
        for (i in 0..6) tooSlow.gear(i * 16_000L, GearPosition.PARK)
        assertTrue("one report per 16 s is slower than any cadence called periodic", tooSlow.findings.isEmpty())
        val changing = run()
        for (i in 0..9) changing.gear(i * 1_000L, if (i % 2 == 0) GearPosition.PARK else GearPosition.DRIVE)
        assertTrue("different values are not repeats", changing.findings.isEmpty())
    }

    @Test
    fun aLongRegularRunIsASecondConfirmation() {
        val r = run()
        for (i in 0..16) r.gear(i * 1_000L, GearPosition.PARK)
        assertEquals(2, r.findings.size)
        assertEquals(LearnedDelivery.PERIODIC, r.findings.last().delivery)
        assertTrue(r.findings.last().evidence.repeats >= GearLearner.STRONG_REPEATS)
    }

    @Test
    fun aLinkBreakForgetsTheRunAndTheSpanButNothingElseIsKept() {
        val r = run()
        for (i in 0..3) r.gear(i * 1_000L, GearPosition.PARK)
        r.state = learner.onLinkBreak(r.state)
        assertEquals(GearLearner.State(), r.state)
    }

    @Test
    fun eventsBeforeTheFirstGearReportAreHarmless() {
        val r = run().other(100).alive(200)
        assertNull(r.state.lastValue)
        assertFalse(r.state.alive.spans.isEmpty())
        assertTrue(r.findings.isEmpty())
    }

    // ------------------------------------------------------------------ the record that remembers findings

    private fun periodic(w: Int = 1) =
        Finding(LearnedDelivery.PERIODIC, LearnEvidence(LearnReason.PERIODIC_REPEATS, 4, 1_000), w)

    private fun onChange() =
        Finding(LearnedDelivery.ON_CHANGE, LearnEvidence(LearnReason.ON_CHANGE_SILENCE, silenceMs = 40_000))

    @Test
    fun theFirstFindingSetsTheVerdictAndIsRecordedWithItsReason() {
        val r = CarGearRecord().withFinding(onChange())
        assertEquals(LearnedDelivery.ON_CHANGE, r.learned)
        assertEquals(LearnReason.ON_CHANGE_SILENCE, r.because?.reason)
        assertEquals(listOf(LearnChange(null, LearnedDelivery.ON_CHANGE, onChange().evidence)), r.history)
    }

    @Test
    fun aVerdictChangesOnlyOnStrongContraryEvidenceAndEachChangeIsRecorded() {
        var r = CarGearRecord().withFinding(onChange())
        r = r.withFinding(periodic(1))
        assertEquals("one regular run is not enough against a verdict", LearnedDelivery.ON_CHANGE, r.learned)
        assertEquals(1, r.contrary)
        r = r.withFinding(onChange())
        assertEquals("a supporting finding clears the doubt", 0, r.contrary)
        r = r.withFinding(periodic(2))
        assertEquals(LearnedDelivery.PERIODIC, r.learned)
        assertEquals(listOf(null, LearnedDelivery.ON_CHANGE), r.history.map { it.from })
        assertEquals(listOf(LearnedDelivery.ON_CHANGE, LearnedDelivery.PERIODIC), r.history.map { it.to })
        // and back needs two on-change patterns
        r = r.withFinding(onChange())
        assertEquals(LearnedDelivery.PERIODIC, r.learned)
        r = r.withFinding(onChange())
        assertEquals(LearnedDelivery.ON_CHANGE, r.learned)
        assertEquals(3, r.history.size)
    }

    @Test
    fun theBuiltInTableIsAPriorThatNeedsTheSameStrongEvidence() {
        val prior = LearnedDelivery.ON_CHANGE
        var r = CarGearRecord().withFinding(periodic(1), prior)
        assertNull(r.learned)
        assertEquals(1, r.contrary)
        r = r.withFinding(periodic(2), prior)
        assertEquals(LearnedDelivery.PERIODIC, r.learned)
        assertEquals(LearnedDelivery.ON_CHANGE, r.history.single().from)
        // agreeing with the table records nothing
        assertEquals(CarGearRecord(), CarGearRecord().withFinding(onChange(), prior))
    }

    @Test
    fun theHistoryIsBounded() {
        var r = CarGearRecord()
        repeat(20) {
            r = r.withFinding(if (it % 2 == 0) onChange() else periodic(2))
                .withFinding(if (it % 2 == 0) periodic(2) else onChange().copy(weight = 2))
        }
        assertTrue(r.history.size <= CarGearRecord.HISTORY_LIMIT)
    }

    @Test
    fun evidenceSentencesArePlainLanguage() {
        assertEquals("It repeated the same gear 4 times, about every 1 s.", periodic().evidence.sentence)
        assertEquals(
            "It sent no gear for 40 s while other data kept coming, then a new gear.",
            onChange().evidence.sentence,
        )
        val snake = Regex("[a-z]+_[a-z_]+")
        listOf(periodic().evidence.sentence, onChange().evidence.sentence).forEach {
            assertFalse(
                it,
                snake.containsMatchIn(it)
            )
        }
        assertEquals(listOf("periodic_repeats", "on_change_silence", "recorded"), LearnReason.entries.map { it.wire })
    }
}
