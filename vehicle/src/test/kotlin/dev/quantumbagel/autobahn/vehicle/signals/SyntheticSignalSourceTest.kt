// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntheticSignalSourceTest {
    private val clock = ManualClock(0)
    private val store = SignalStore(SignalRegistry.standard(), clock)
    private val delivered = ArrayList<Pair<Long, SignalSample>>()

    private fun kmh(x: Double) = SignalValue.Numeric(x, SignalUnit.KM_PER_H)

    private fun source(vararg samples: ScriptedSample) =
        SyntheticSignalSource(samples.toList(), clock) { sample ->
            delivered += clock.nowMs() to sample
            store.accept(sample)
        }

    @Test
    fun samplesAreDeliveredAtTheirTimeInOrderOnTheFakeClock() {
        val source = source(
            ScriptedSample(2_000, Signals.SPEED, kmh(20.0), CAR),
            ScriptedSample(1_000, Signals.SPEED, kmh(10.0), CAR),
        )
        assertEquals(1, source.advanceTo(1_500))
        assertEquals(listOf(1_000L), delivered.map { it.first })
        assertEquals(1_500L, clock.nowMs())
        assertEquals(1, source.advanceTo(5_000))
        assertEquals(listOf(1_000L, 2_000L), delivered.map { it.first })
        assertEquals(listOf(1_000L, 2_000L), delivered.map { it.second.observedAtMs })
        assertTrue(source.isFinished)
        assertEquals(5_000L, clock.nowMs())
    }

    @Test
    fun theStoreAgesTheReplayedSamplesAgainstTheFakeClock() {
        val source = source(ScriptedSample(1_000, Signals.SPEED, kmh(10.0), CAR))
        source.advanceTo(2_000)
        assertEquals(Freshness.FRESH, store.snapshot().reading(Signals.SPEED).freshness)
        source.advanceTo(3_001)
        assertEquals(Freshness.STALE, store.snapshot().reading(Signals.SPEED).freshness)
    }

    @Test
    fun replayingBackwardsIsRefused() {
        val source = source()
        source.advanceTo(1_000)
        assertThrows(IllegalArgumentException::class.java) { source.advanceTo(500) }
    }

    @Test
    fun steadyMakesASampleEverySecondInclusive() {
        val script = SyntheticSignalSource.steady(Signals.SPEED, kmh(0.0), SignalSource.synthetic(), 0, 3_000)
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L), script.map { it.atMs })
        assertTrue(script.all { it.source.simulated })
    }
}
