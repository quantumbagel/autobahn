// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The verdict about a car depends on what the car demonstrably does, not on scheduling: bounded jitter, batch
 * boundaries, duplicate delivery, interleaved liveness ticks and a startup burst must not flip it.
 */
class GearVerdictDeterminismTest {
    private fun verdictOf(stream: List<Arrival>, until: Long): LearnedDelivery? =
        AppLikeFeeder().also { it.up() }.run(stream, until).verdict()

    // ------------------------------------------------------------------ the reported defect, reproduced

    @Test
    fun theStartupBurstOfOneParkValueMustNotMakeACarPeriodic() {
        // The same car, the same gear behaviour (Park once at connect, a re-send burst, then silence); only the
        // millisecond spacing of the burst differs between runs. Before the fix the first run was "periodic" and the
        // second was not, then it drove away and was "on change".
        val verdicts = (1L..40L).map { seed ->
            verdictOf(GearStreams.onChange(seed = seed, startupBurst = true), until = 210_000)
        }
        assertEquals(
            "every run agrees: $verdicts",
            setOf<LearnedDelivery?>(LearnedDelivery.ON_CHANGE),
            verdicts.toSet()
        )
    }

    @Test
    fun theSameOnChangeCarGivesTheSameVerdictWithAndWithoutTheBurst() {
        val plain = verdictOf(GearStreams.onChange(), until = 210_000)
        val burst = verdictOf(GearStreams.onChange(startupBurst = true), until = 210_000)
        assertEquals(LearnedDelivery.ON_CHANGE, plain)
        assertEquals(plain, burst)
    }

    // ------------------------------------------------------------------ invariance under scheduling

    @Test
    fun aPeriodicCarIsPeriodicWhateverTheSchedulingDoes() {
        val seen = HashSet<LearnedDelivery?>()
        for (cadence in listOf(500L, 1_000L, 2_000L, 5_000L)) for (seed in 1L..12L) {
            val base = GearStreams.periodic(durationMs = 90_000, cadenceMs = cadence, seed = seed, jitterMs = 120)
            for (variant in variants(base)) {
                val v = verdictOf(variant.second, until = 95_000)
                seen += v
                assertEquals("cadence $cadence seed $seed ${variant.first}", LearnedDelivery.PERIODIC, v)
            }
        }
        assertEquals(setOf<LearnedDelivery?>(LearnedDelivery.PERIODIC), seen)
    }

    @Test
    fun aPeriodicCarWithAStartupBurstIsStillPeriodic() {
        for (seed in 1L..20L) {
            val s = GearStreams.periodic(
                durationMs = 90_000,
                cadenceMs = 1_000,
                seed = seed,
                jitterMs = 100,
                startupBurst = true
            )
            assertEquals("seed $seed", LearnedDelivery.PERIODIC, verdictOf(s, 95_000))
        }
    }

    @Test
    fun anOnChangeCarIsOnChangeWhateverTheSchedulingDoes() {
        for (seed in 1L..12L) {
            val base = GearStreams.onChange(seed = seed, jitterMs = 150)
            for (variant in variants(base)) {
                assertEquals(
                    "seed $seed ${variant.first}",
                    LearnedDelivery.ON_CHANGE,
                    verdictOf(variant.second, until = 210_000),
                )
            }
        }
    }

    @Test
    fun thinEvidenceStaysUndeterminedInEveryVariant() {
        // The simulated head unit's SHORT_DRIVE: Park at 0, Drive at 1 s, Park at 5 s, other readings every second.
        for (seed in 1L..20L) {
            val base = GearStreams.background(8_000, java.util.Random(seed), 120) + listOf(
                Arrival.Gear(0, GearPosition.PARK),
                Arrival.Gear(1_000 + seed * 5, GearPosition.DRIVE),
                Arrival.Gear(5_000 - seed * 5, GearPosition.PARK),
            )
            for (variant in variants(base)) assertNull("seed $seed ${variant.first}", verdictOf(variant.second, 9_000))
        }
    }

    @Test
    fun aRestartedReplayOfTheSameDriveDoesNotChangeTheVerdictOfThinEvidence() {
        // Replay restarting: the drive plays twice on one link. Four gear reports 4 s apart is not a cadence.
        val first = listOf(
            Arrival.Gear(0, GearPosition.PARK),
            Arrival.Gear(1_000, GearPosition.DRIVE),
            Arrival.Gear(5_000, GearPosition.PARK),
        )
        val both = first + first.map { (it as Arrival.Gear).copy(atMs = it.atMs + 6_000) }
        val stream = GearStreams.background(13_000, java.util.Random(3), 80) + both
        assertNull(verdictOf(stream, 14_000))
    }

    @Test
    fun aWideJitterSweepNeverFlipsEitherVerdict() {
        var checked = 0
        for (seed in 100L..160L) {
            val rnd = java.util.Random(seed)
            val jitter = 20 + rnd.nextInt(230) // up to 250 ms, a quarter of a 1 s cadence
            val batch = listOf(0L, 100L, 250L, 500L)[rnd.nextInt(4)]
            val burst = rnd.nextBoolean()
            val p = GearStreams.periodic(
                durationMs = 80_000,
                cadenceMs = 1_000,
                seed = seed,
                jitterMs = jitter,
                startupBurst = burst
            )
            val o = GearStreams.onChange(seed = seed, jitterMs = jitter, startupBurst = burst)
            val pp = if (batch == 0L) p else GearStreams.batched(p, batch)
            val oo = if (batch == 0L) o else GearStreams.batched(o, batch)
            assertEquals(
                "periodic seed $seed jitter $jitter batch $batch burst $burst",
                LearnedDelivery.PERIODIC,
                verdictOf(pp, 85_000)
            )
            assertEquals(
                "on-change seed $seed jitter $jitter batch $batch burst $burst",
                LearnedDelivery.ON_CHANGE,
                verdictOf(oo, 210_000)
            )
            checked += 2
        }
        assertEquals(122, checked)
    }

    @Test
    fun otherTrustedReadingsAreEvidenceTheCarWasTalkingWithoutAnyLivenessTicks() {
        // No Heard ticks at all: the readings every second are the only sign of life. Learning still works...
        val noTicks = GearStreams.onChange().filterNot { it is Arrival.Heard }
        val f = AppLikeFeeder(reportLiveness = false).also { it.up() }
        f.run(noTicks.filterNot { it is Arrival.Gear && it.atMs > 0 }, until = 59_000)
        f.feed(Arrival.Gear(60_000, GearPosition.DRIVE))
        assertEquals(LearnedDelivery.ON_CHANGE, f.verdict())

        // ... but a Park report is held only on reported link liveness, as before: readings alone never keep it.
        val g = AppLikeFeeder(carKey = "held/1/1", reportLiveness = false).also { it.up() }
        g.feed(Arrival.Gear(0, GearPosition.PARK))
        for (t in 1_000L..10_000L step 1_000L) g.feed(Arrival.Other(t))
        g.monitor.refresh()
        assertEquals(GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS, g.monitor.recheck().gear.hold)
        assertTrue(g.monitor.recheck().decision.restricted)
    }

    @Test
    fun theSimulatedHeadUnitsDriveIsUndeterminedHoweverItIsDelivered() {
        // SensorTimeline.SHORT_DRIVE batches: Park (with speed, brake, restriction) at 0, Drive at 1 s, speed every second,
        // Park at 5 s. App tests also send one Park first, and a replay can run twice.
        fun drive(offset: Long, rnd: java.util.Random, jitter: Int): List<Arrival> {
            fun j(t: Long) = offset + t + rnd.nextInt(2 * jitter + 1) - jitter
            return listOf(
                Arrival.Gear(j(0).coerceAtLeast(0), GearPosition.PARK), Arrival.Other(j(0).coerceAtLeast(0)),
                Arrival.Gear(j(1_000), GearPosition.DRIVE), Arrival.Other(j(1_000)),
                Arrival.Other(j(2_000)), Arrival.Other(j(3_000)), Arrival.Other(j(4_000)),
                Arrival.Gear(j(5_000), GearPosition.PARK), Arrival.Other(j(5_000)),
            )
        }

        val seen = HashSet<LearnedDelivery?>()
        for (seed in 1L..40L) {
            val rnd = java.util.Random(seed)
            val prelude = if (seed % 2 == 0L) listOf(Arrival.Gear(0, GearPosition.PARK)) else emptyList()
            val twice = if (seed % 3 == 0L) drive(8_000, rnd, 90) else emptyList()
            val stream = prelude + drive(if (prelude.isEmpty()) 0 else 40, rnd, 90) + twice +
                    GearStreams.background(20_000, rnd, 90)
            seen += verdictOf(stream, 22_000)
        }
        assertEquals(setOf<LearnedDelivery?>(null), seen)
    }

    // ------------------------------------------------------------------ persisted verdicts are sticky

    @Test
    fun aPersistedVerdictDoesNotChangeAcrossManyJitteredRunsOfTheSameCar() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE)
        for (seed in 1L..25L) {
            AppLikeFeeder(carKey = "same/car/1", resolver = resolver).also { it.up() }
                .run(
                    GearStreams.onChange(
                        seed = seed,
                        jitterMs = 100 + (seed % 5).toInt() * 30,
                        startupBurst = seed % 2 == 0L
                    ), 210_000
                )
        }
        assertEquals(LearnedDelivery.ON_CHANGE, resolver.learned("same/car/1"))
        assertEquals("recorded once, never churned", 1, resolver.history("same/car/1").size)
        assertEquals(LearnReason.ON_CHANGE_SILENCE, resolver.learnedBecause("same/car/1")?.reason)
    }

    @Test
    fun aPersistedOnChangeVerdictSurvivesAShortRegularRunAndChangesOnALongOneWithItsReason() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE)
        AppLikeFeeder(carKey = "c/d/1", resolver = resolver).also { it.up() }.run(GearStreams.onChange(), 210_000)
        assertEquals(LearnedDelivery.ON_CHANGE, resolver.learned("c/d/1"))

        // Seven seconds of Park every second (four counted repeats): one confirmation against the verdict, no change.
        AppLikeFeeder(carKey = "c/d/1", resolver = resolver).also { it.up() }
            .run(GearStreams.periodic(durationMs = 8_000), 9_000)
        assertEquals(LearnedDelivery.ON_CHANGE, resolver.learned("c/d/1"))
        assertEquals(1, resolver.record("c/d/1").contrary)

        // A long regular run is the second confirmation.
        AppLikeFeeder(carKey = "c/d/1", resolver = resolver).also { it.up() }
            .run(GearStreams.periodic(durationMs = 20_000), 21_000)
        assertEquals(LearnedDelivery.PERIODIC, resolver.learned("c/d/1"))
        val change = resolver.history("c/d/1").last()
        assertEquals(LearnedDelivery.ON_CHANGE, change.from)
        assertEquals(LearnedDelivery.PERIODIC, change.to)
        assertEquals(LearnReason.PERIODIC_REPEATS, change.because.reason)
        assertTrue(change.because.sentence, "about every 1 s" in change.because.sentence)
    }

    /** The same stream, five ways: as is, snapped to batch grids, duplicated, and with liveness ticks moved around. */
    private fun variants(base: List<Arrival>): List<Pair<String, List<Arrival>>> = listOf(
        "as is" to base,
        "batched 250 ms" to GearStreams.batched(base, 250),
        "batched 400 ms" to GearStreams.batched(base, 400),
        "duplicates" to base.map { if (it is Arrival.Gear) it.copy(copies = 2) else it },
        "duplicated twice in the stream" to base.flatMap {
            if (it is Arrival.Gear) listOf(
                it,
                it.copy(atMs = it.atMs + 3)
            ) else listOf(it)
        },
        "ticks late" to base.map { if (it is Arrival.Heard) it.copy(atMs = it.atMs + 400) else it },
        "ticks early" to base.map { if (it is Arrival.Heard) it.copy(atMs = maxOf(0, it.atMs - 400)) else it },
    )
}
