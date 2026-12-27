// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import java.util.Random

/**
 * What the car delivered and when, as the phone saw it. [atMs] is the **arrival** time: the app stamps samples with its
 * own clock when the batch arrives, so scheduling jitter is jitter in these times.
 */
sealed interface Arrival {
    val atMs: Long

    /** A batch carrying [position] (and [copies] of it, if the transport delivered it more than once). */
    data class Gear(override val atMs: Long, val position: GearPosition, val copies: Int = 1) : Arrival

    /** A batch carrying another sensor reading (speed 0 or the given km/h). */
    data class Other(override val atMs: Long, val kmh: Double = 0.0) : Arrival

    /** `:car` heard something on an idle link (the app throttles these to one per 0.5 s). */
    data class Heard(override val atMs: Long) : Arrival
}

/**
 * Drives a [DrivingMonitor] exactly the way `CarVehicleLink` does: samples are stamped with the arrival clock, one
 * sample per signal per batch (two gear values in one batch collapse to the last), and link liveness is reported
 * through a 500 ms throttle on every message heard.
 */
class AppLikeFeeder(
    val carKey: String? = "test/car/2026",
    val resolver: GearDeliveryResolver = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE),
    val baseMs: Long = 1_000_000,
    /** False: never report link liveness (only readings arrive), to show what readings alone do and do not prove. */
    private val reportLiveness: Boolean = true,
) {
    val clock = ManualClock(baseMs)
    val monitor =
        DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock, carKey = carKey, gearDelivery = resolver)
    private var lastAlive: Long? = null

    fun up(session: String = "car-1") {
        lastAlive = null
        monitor.onLink(LinkEvent.LinkUp(session))
    }

    private fun alive() {
        if (!reportLiveness) return
        val now = clock.nowMs()
        val last = lastAlive
        if (last != null && now - last < 500) return
        lastAlive = now
        monitor.onLinkAlive(now)
    }

    fun feed(a: Arrival) {
        if (a.atMs + baseMs > clock.nowMs()) clock.set(baseMs + a.atMs)
        alive()
        when (a) {
            is Arrival.Gear -> monitor.onSample(
                SignalSample(
                    Signals.GEAR,
                    SignalValue.Gear(a.position),
                    CAR,
                    clock.nowMs()
                )
            )

            is Arrival.Other -> monitor.onSample(
                SignalSample(Signals.SPEED, SignalValue.Numeric(a.kmh, SignalUnit.KM_PER_H), CAR, clock.nowMs()),
            )

            is Arrival.Heard -> Unit
        }
    }

    fun run(arrivals: List<Arrival>, until: Long? = null): AppLikeFeeder {
        arrivals.sortedBy { it.atMs }.forEach { feed(it) }
        until?.let { if (baseMs + it > clock.nowMs()) clock.set(baseMs + it) }
        monitor.refresh()
        return this
    }

    /** What has been learned about this car, persisted: null while undetermined. */
    fun verdict(): LearnedDelivery? = resolver.learned(carKey)

    fun mode(): DeliveryMode = monitor.recheck().gear.mode
}

/** Stream generators and the jitter that must not change a verdict. Everything is seeded: the same seed, the same stream. */
object GearStreams {
    /** Other sensor traffic once a second, and an idle-link message every half second, for [durationMs]. */
    fun background(durationMs: Long, rnd: Random, jitterMs: Int, speedEveryMs: Long = 1_000): List<Arrival> =
        buildList {
            var t = 0L
            while (t <= durationMs) {
                add(Arrival.Other(jit(t, rnd, jitterMs)))
                t += speedEveryMs
            }
            t = 250
            while (t <= durationMs) {
                add(Arrival.Heard(jit(t, rnd, jitterMs)))
                t += 500
            }
        }

    private fun jit(t: Long, rnd: Random, j: Int): Long = if (j == 0) t else maxOf(0L, t + rnd.nextInt(2 * j + 1) - j)

    /** A car that repeats its gear every [cadenceMs] (Park, then Drive halfway: the value is irrelevant to cadence). */
    fun periodic(
        durationMs: Long = 60_000,
        cadenceMs: Long = 1_000,
        seed: Long = 1,
        jitterMs: Int = 0,
        copies: Int = 1,
        startupBurst: Boolean = false,
    ): List<Arrival> {
        val rnd = Random(seed)
        val out = ArrayList<Arrival>(background(durationMs, rnd, jitterMs))
        if (startupBurst) out += burst(rnd)
        var t = if (startupBurst) cadenceMs else 0L
        while (t <= durationMs) {
            out += Arrival.Gear(jit(t, rnd, jitterMs), GearPosition.PARK, copies)
            t += cadenceMs
        }
        return out
    }

    /** The values a head unit sends as the sensor channel starts: the same gear a few times within ~0.2 s, once more at 3 s. */
    fun burst(rnd: Random): List<Arrival> = listOf(
        Arrival.Gear(0, GearPosition.PARK),
        Arrival.Gear(30L + rnd.nextInt(40), GearPosition.PARK),
        Arrival.Gear(110L + rnd.nextInt(90), GearPosition.PARK),
        Arrival.Gear(3_000L + rnd.nextInt(60), GearPosition.PARK),
    )

    /** A car that says its gear once when it changes: Park at 0, Drive at [driveAtMs], Park at [parkAtMs]. */
    fun onChange(
        driveAtMs: Long = 60_000,
        parkAtMs: Long = 200_000,
        seed: Long = 1,
        jitterMs: Int = 0,
        copies: Int = 1,
        startupBurst: Boolean = false,
    ): List<Arrival> {
        val rnd = Random(seed)
        val out = ArrayList<Arrival>(background(parkAtMs + 5_000, rnd, jitterMs))
        if (startupBurst) out += burst(rnd) else out += Arrival.Gear(jit(0, rnd, jitterMs), GearPosition.PARK, copies)
        out += Arrival.Gear(jit(driveAtMs, rnd, jitterMs), GearPosition.DRIVE, copies)
        out += Arrival.Gear(jit(parkAtMs, rnd, jitterMs), GearPosition.PARK, copies)
        return out
    }

    /**
     * Applies the scheduling effects that must not matter: arrivals snapped to a batch grid of [batchMs] (several
     * messages landing together), and every gear arrival duplicated.
     */
    fun batched(stream: List<Arrival>, batchMs: Long): List<Arrival> = stream.map { a ->
        val at = (a.atMs / batchMs) * batchMs
        when (a) {
            is Arrival.Gear -> a.copy(atMs = at)
            is Arrival.Other -> a.copy(atMs = at)
            is Arrival.Heard -> a.copy(atMs = at)
        }
    }
}
