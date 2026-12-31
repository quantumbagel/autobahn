// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock

val CAR: SignalSource = SignalSource.headUnit()
val PHONE: SignalSource = SignalSource("phone", trusted = false)

/** A store, a monitor and a fake clock, with one-line helpers to put samples at "now". */
class Rig(val registry: SignalRegistry = SignalRegistry.standard()) {
    val clock = ManualClock(0)
    val store = SignalStore(registry, clock)
    val monitor = DrivingMonitor(store, clock, gearDelivery = inMemoryGearDelivery())

    fun put(id: SignalId, value: SignalValue, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(id, value, source, clock.nowMs()))

    fun speed(kmh: Double, source: SignalSource = CAR) =
        put(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), source)

    fun gear(position: GearPosition, source: SignalSource = CAR) = put(Signals.GEAR, SignalValue.Gear(position), source)

    fun gearNotReported(source: SignalSource = CAR) =
        put(Signals.GEAR, SignalValue.Unknown(UnknownReason.NOT_REPORTED), source)

    fun brake(on: Boolean, source: SignalSource = CAR) = put(Signals.PARKING_BRAKE, SignalValue.Flag(on), source)

    fun restricted(on: Boolean, source: SignalSource = CAR) =
        put(Signals.DRIVING_RESTRICTED, SignalValue.Flag(on), source)

    fun link(event: LinkEvent) = monitor.onLink(event)

    fun connect(session: String = "s1") = monitor.onLink(LinkEvent.LinkUp(session))

    fun advance(ms: Long) = clock.advance(ms)

    fun decision(): DrivingDecision = monitor.recheck().decision
}
