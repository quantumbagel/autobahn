// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

/** The receipt spans behind the movement-data limit: exact gaps, the same in any order, bounded conservatively. */
class MovementCoverageTest {
    @Test
    fun receiptsCloserThanTheMergeDistanceAreOneSpanAndLongerGapsAreKept() {
        val c = MovementCoverage(mergeWithinMs = 3_000)
        listOf(0L, 1_000, 2_000, 9_000, 10_000, 30_000).forEach(c::add)
        assertEquals(listOf(0L..2_000L, 9_000L..10_000L, 30_000L..30_000L), c.snapshot())
        c.add(5_000) // 3 s after the first span: joins it; still 4 s short of the second
        assertEquals(listOf(0L..5_000L, 9_000L..10_000L, 30_000L..30_000L), c.snapshot())
        c.add(7_000) // bridges the two
        assertEquals(listOf(0L..10_000L, 30_000L..30_000L), c.snapshot())
        assertEquals(30_000L, c.latestMs)
    }

    @Test
    fun anyProcessingOrderGivesTheSameSpans() {
        val times = (0L..120_000L step 700).filter { it !in 40_000L..55_000L } + listOf(80_100L, 80_100L)
        val reference = MovementCoverage().also { c -> times.sorted().forEach(c::add) }.snapshot()
        val rnd = Random(3)
        repeat(50) {
            val c = MovementCoverage()
            times.shuffled(rnd).forEach(c::add)
            assertEquals(reference, c.snapshot())
        }
    }

    @Test
    fun theGapCheckStartsAtTheParkReportAndEndsNow() {
        val spans = listOf(0L..20_000L, 35_000L..50_000L)
        assertEquals(MovementGap.NONE, movementGap(spans, fromMs = 36_000, nowMs = 55_000, withinMs = 10_000))
        assertEquals(MovementGap.INTERRUPTED, movementGap(spans, fromMs = 10_000, nowMs = 55_000, withinMs = 10_000))
        assertEquals(MovementGap.NONE, movementGap(spans, fromMs = 10_000, nowMs = 55_000, withinMs = 15_000))
        assertEquals(MovementGap.QUIET, movementGap(spans, fromMs = 36_000, nowMs = 60_001, withinMs = 10_000))
        assertEquals("the report is a reading", MovementGap.NONE, movementGap(emptyList(), 0, 10_000, 10_000))
        assertEquals(MovementGap.QUIET, movementGap(emptyList(), 0, 10_001, 10_000))
    }

    @Test
    fun pastTheCapTheOldestSpanIsDroppedWhichCanOnlyEndAHold() {
        val c = MovementCoverage(mergeWithinMs = 3_000, maxSpans = 3)
        listOf(0L, 5_000, 10_000, 15_000).forEach(c::add)
        assertEquals(listOf(5_000L..5_000L, 10_000L..10_000L, 15_000L..15_000L), c.snapshot())
        // From a report at 0 the dropped span leaves a 5 s hole: with a 4 s limit that is a gap (stricter, never looser).
        assertEquals(MovementGap.INTERRUPTED, movementGap(c.snapshot(), 0, 15_000, 4_000))
        c.pruneBefore(10_000)
        assertEquals(listOf(10_000L..10_000L, 15_000L..15_000L), c.snapshot())
    }
}
