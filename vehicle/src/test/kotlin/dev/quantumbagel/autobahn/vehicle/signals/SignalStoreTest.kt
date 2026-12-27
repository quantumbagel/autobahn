// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalStoreTest {
    private val clock = ManualClock(10_000)
    private val store = SignalStore(SignalRegistry.standard(), clock)

    private fun speed(kmh: Double, at: Long = clock.nowMs(), source: SignalSource = CAR) =
        SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), source, at)

    @Test
    fun aReadingCarriesValueUnitSourceObservationTimeAndAge() {
        store.accept(speed(42.5, at = 9_700))
        val reading = store.snapshot().reading(Signals.SPEED)
        assertEquals(SignalValue.Numeric(42.5, SignalUnit.KM_PER_H), reading.value)
        assertEquals(SignalUnit.KM_PER_H, reading.unit)
        assertEquals(CAR, reading.source)
        assertTrue(reading.isTrusted)
        assertEquals(9_700L, reading.observedAtMs)
        assertEquals(300L, reading.ageMs)
        assertEquals(Freshness.FRESH, reading.freshness)
        assertTrue(reading.isUsable)
    }

    @Test
    fun aSignalNeverReceivedIsExplicitlyMissingNotZero() {
        val reading = store.snapshot().reading(Signals.SPEED)
        assertEquals(Freshness.MISSING, reading.freshness)
        assertEquals(SignalValue.Unknown(UnknownReason.MISSING), reading.value)
        assertNull(reading.number)
        assertNull(reading.source)
        assertNull(reading.ageMs)
        assertFalse(reading.isUsable)
    }

    @Test
    fun freshnessIsInclusiveAtTheLimitAndStaleOneMillisecondLater() {
        store.accept(speed(30.0, at = 10_000))
        clock.advance(2_000)
        assertEquals(Freshness.FRESH, store.snapshot().reading(Signals.SPEED).freshness)
        clock.advance(1)
        val stale = store.snapshot().reading(Signals.SPEED)
        assertEquals(Freshness.STALE, stale.freshness)
        assertEquals(SignalValue.Unknown(UnknownReason.STALE), stale.value)
        assertEquals(2_001L, stale.ageMs)
        assertEquals("the old number is not shown", null, stale.number)
    }

    @Test
    fun aSourceCanSayUnknownAndItStaysUnknown() {
        store.accept(SignalSample(Signals.GEAR, SignalValue.Unknown(UnknownReason.NOT_REPORTED), CAR, clock.nowMs()))
        val reading = store.snapshot().reading(Signals.GEAR)
        assertEquals(Freshness.FRESH, reading.freshness)
        assertEquals(SignalValue.Unknown(UnknownReason.NOT_REPORTED), reading.value)
        assertFalse(reading.isUsable)
    }

    @Test
    fun unregisteredSignalsAndWrongValueKindsAreRejected() {
        val unregistered =
            store.accept(SignalSample(SignalId("warp_factor"), SignalValue.Flag(true), CAR, clock.nowMs()))
        assertEquals(RejectReason.UNREGISTERED_SIGNAL, (unregistered as AcceptResult.Rejected).reason)

        val wrongKind = store.accept(SignalSample(Signals.GEAR, SignalValue.Flag(true), CAR, clock.nowMs()))
        assertEquals(RejectReason.WRONG_VALUE_KIND, (wrongKind as AcceptResult.Rejected).reason)

        val wrongUnit =
            store.accept(SignalSample(Signals.SPEED, SignalValue.Numeric(5.0, SignalUnit.KM), CAR, clock.nowMs()))
        assertEquals(RejectReason.WRONG_VALUE_KIND, (wrongUnit as AcceptResult.Rejected).reason)
        val noUnit = store.accept(SignalSample(Signals.SPEED, SignalValue.Numeric(5.0), CAR, clock.nowMs()))
        assertTrue(noUnit is AcceptResult.Rejected)
        assertEquals(Freshness.MISSING, store.snapshot().reading(Signals.SPEED).freshness)
    }

    @Test
    fun aSampleDatedInTheFutureIsRejected() {
        val result = store.accept(speed(10.0, at = clock.nowMs() + 1))
        assertEquals(RejectReason.FROM_FUTURE, (result as AcceptResult.Rejected).reason)
    }

    @Test
    fun aSnapshotTakenBeforeTheSampleSeesItAsFromTheFuture() {
        store.accept(speed(10.0, at = 10_000))
        val earlier = store.snapshot(atMs = 9_000).reading(Signals.SPEED)
        assertEquals(Freshness.FROM_FUTURE, earlier.freshness)
        assertEquals(SignalValue.Unknown(UnknownReason.FROM_FUTURE), earlier.value)
    }

    @Test
    fun aLateOlderSampleFromTheSameProviderNeverReplacesANewerOne() {
        store.accept(speed(50.0, at = 10_000))
        assertEquals(AcceptResult.Superseded, store.accept(speed(0.0, at = 9_000)))
        assertEquals(50.0, store.snapshot().reading(Signals.SPEED).number)
        assertEquals(AcceptResult.Accepted, store.accept(speed(55.0, at = 10_000)))
        assertEquals(55.0, store.snapshot().reading(Signals.SPEED).number)
    }

    @Test
    fun providersAreKeptSeparatelyAndTheBestReadingPrefersUsableThenTrusted() {
        store.accept(speed(0.0, source = CAR))
        store.accept(speed(7.0, source = PHONE))
        val snapshot = store.snapshot()
        assertEquals(2, snapshot.readings(Signals.SPEED).size)
        assertEquals("trusted wins among usable readings", CAR, snapshot.reading(Signals.SPEED).source)

        clock.advance(3_000)
        store.accept(speed(9.0, source = PHONE))
        val later = store.snapshot()
        assertEquals("a usable reading beats a stale trusted one", PHONE, later.reading(Signals.SPEED).source)
        assertEquals(9.0, later.reading(Signals.SPEED).number)
        assertEquals(Freshness.STALE, later.readings(Signals.SPEED).first { it.source == CAR }.freshness)
    }

    @Test
    fun freshnessIsPerSignalAndConfigurable() {
        val registry = SignalRegistry.standard().withFreshness(Signals.FUEL_LEVEL, 500)
        val local = SignalStore(registry, clock)
        local.accept(
            SignalSample(
                Signals.FUEL_LEVEL,
                SignalValue.Numeric(60.0, SignalUnit.PERCENT),
                CAR,
                clock.nowMs()
            )
        )
        local.accept(SignalSample(Signals.ODOMETER, SignalValue.Numeric(1234.0, SignalUnit.KM), CAR, clock.nowMs()))
        clock.advance(501)
        val snapshot = local.snapshot()
        assertEquals(Freshness.STALE, snapshot.reading(Signals.FUEL_LEVEL).freshness)
        assertEquals("the odometer keeps its own 120 s", Freshness.FRESH, snapshot.reading(Signals.ODOMETER).freshness)
        assertEquals(500L, snapshot.reading(Signals.FUEL_LEVEL).freshnessLimitMs)
    }

    @Test
    fun safetyRelevantSignalsUseTwoSecondsAndCannotBeConfiguredPastTheCeiling() {
        val registry = SignalRegistry.standard()
        listOf(Signals.SPEED, Signals.GEAR, Signals.PARKING_BRAKE, Signals.DRIVING_RESTRICTED).forEach {
            assertEquals("$it", SignalDescriptor.SAFETY_FRESHNESS_MS, registry[it]!!.freshnessMs)
            assertTrue(registry[it]!!.safetyRelevant)
        }
        registry.withFreshness(Signals.SPEED, SignalDescriptor.MAX_SAFETY_FRESHNESS_MS)
        assertThrows(IllegalArgumentException::class.java) {
            registry.withFreshness(Signals.SPEED, SignalDescriptor.MAX_SAFETY_FRESHNESS_MS + 1)
        }
    }

    @Test
    fun clearForgetsEverything() {
        store.accept(speed(10.0))
        store.clear()
        assertEquals(Freshness.MISSING, store.snapshot().reading(Signals.SPEED).freshness)
    }

    @Test
    fun describeSaysWhyAReadingIsNotUsable() {
        assertEquals("no speed data yet", store.snapshot().reading(Signals.SPEED).describe())
        store.accept(speed(10.0, at = 10_000))
        clock.advance(4_200)
        assertEquals(
            "speed is too old, last seen 4.2 s ago",
            store.snapshot().reading(Signals.SPEED).describe()
        )
    }
}
