// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.Signals

/**
 * How a car delivers one signal.
 *
 * - [PERIODIC] (the default for every signal): the car repeats the value, so a reading is only as good as its age and
 *   goes stale after the signal's freshness window (2 s for gear). Nothing about this has changed.
 * - [ON_CHANGE]: the car sends the value once, when it changes. Only the gear signal supports this, and only through
 *   the strict hold described on [VehicleProfile].
 */
enum class SignalDelivery { PERIODIC, ON_CHANGE }

/**
 * What is stated about one particular car, as far as the driving policy cares. The default profile states nothing; the
 * gear is then resolved automatically per car (see below).
 *
 * ### Held gear (on-change cars, and cars not yet known)
 *
 * Some cars send the gear once, when it changes. With the default 2 s freshness window a verified Park would then lapse
 * 2 s after shifting into Park. A profile may declare `Signals.GEAR` as [SignalDelivery.ON_CHANGE] (or
 * [SignalDelivery.PERIODIC] to forbid this), and without such an entry [GearDeliveryResolver] decides (a per-car setting,
 * the built-in table, what was learned, else "undetermined", which is treated like on-change until the car is seen
 * repeating its gear). Either way the newest gear
 * reading, if it is a **trusted Park**, then stays valid beyond its freshness window only while **all** of these hold:
 *
 * 1. the car link has been continuously up since that reading (a link drop, even one that comes back with the same
 *    session id, or a new session, ends it: the car must send the gear again);
 * 2. the link itself is alive: the caller has reported traffic or a keepalive with
 * [DrivingMonitor.onLinkAlive] within the gear's freshness window, and not before the link came up. Without these
 * reports nothing is held and the car behaves as a periodic one;
 * 3. nothing showed movement since: no speed above zero, driving-restricted flag or other gear, from any source, was
 *    received at or after the reading, even one that has since gone stale;
 * 4. the car's movement stayed observable: a trusted speed or driving-status reading arrived at least every
 *    [GearDeliveryResolver.movementRequirement] (10 s by default) from the reading until now.
 *
 * The full list, with the sensor-channel conditions, is [DrivingPolicy.holdStatus].
 *
 * Anything else (silence beyond the window, a link gap, a new session) drops back to `Unknown`, like a periodic car
 * whose gear went stale. Declaring a car on-change by hand should still be backed by an observation from that car; the
 * automatic mode learns it from the car's own gear stream ([GearLearner]) and keeps the hold for a car not yet known
 * only until that car is seen repeating its gear.
 */
data class VehicleProfile(
    val name: String = "default",
    val delivery: Map<SignalId, SignalDelivery> = emptyMap(),
) {
    init {
        delivery.forEach { (id, mode) ->
            require(mode == SignalDelivery.PERIODIC || id in ON_CHANGE_SUPPORTED) {
                "$id cannot be declared on-change; only ${ON_CHANGE_SUPPORTED.joinToString()} can"
            }
        }
    }

    fun deliveryOf(id: SignalId): SignalDelivery = delivery[id] ?: SignalDelivery.PERIODIC

    /** The signals this profile declares on-change. */
    val onChangeSignals: Set<SignalId> get() = delivery.filterValues { it == SignalDelivery.ON_CHANGE }.keys

    /** This profile with the gear declared on-change. */
    fun withOnChangeGear(): VehicleProfile = copy(delivery = delivery + (Signals.GEAR to SignalDelivery.ON_CHANGE))

    /** This profile with the gear declared periodic: the strict behaviour, whatever the car turns out to do. */
    fun withPeriodicGear(): VehicleProfile = copy(delivery = delivery + (Signals.GEAR to SignalDelivery.PERIODIC))

    /**
     * What this profile states about the gear as a setting: [GearDeliverySetting.ON_CHANGE] or [GearDeliverySetting.PERIODIC]
     * when it has an entry, [GearDeliverySetting.AUTOMATIC] when it says nothing (the default), in which case the gear
     * delivery is resolved per car ([GearDeliveryResolver]).
     */
    val gearSetting: GearDeliverySetting
        get() = when (delivery[Signals.GEAR]) {
            SignalDelivery.ON_CHANGE -> GearDeliverySetting.ON_CHANGE
            SignalDelivery.PERIODIC -> GearDeliverySetting.PERIODIC
            null -> GearDeliverySetting.AUTOMATIC
        }

    companion object {
        /**
         * Says nothing about any signal. Every signal but the gear is periodic; the gear is **automatic**: worked out per
         * car ([GearDeliveryResolver]). (Before automatic mode this meant a periodic gear; ask for that with
         * [withPeriodicGear] or a per-car setting.)
         */
        val DEFAULT: VehicleProfile = VehicleProfile()

        /** The signals that may be declared on-change. Speed, parking brake and the restriction flag may not. */
        val ON_CHANGE_SUPPORTED: Set<SignalId> = setOf(Signals.GEAR)
    }
}

/**
 * What the policy needs, besides the readings, to decide whether an on-change signal still holds: which signals are
 * on-change, when the link last came up (null unless connected), when the caller last reported the link alive, and
 * when the car's movement readings arrived.
 */
data class OnChangeContext(
    val signals: Set<SignalId>,
    val connectedSinceMs: Long?,
    val linkAliveAtMs: Long?,
    /**
     * Whether movement can be seen: the car has declared, or demonstrably delivered, speed or the driving-restricted
     * status on a live sensor channel in this connection. Without it nothing is held (a held Park is only as good as
     * the ability to see the car start moving).
     */
    val movementObservable: Boolean = true,
    /**
     * True when movement was observable in this connection and no longer is (every movement sensor that was providing
     * failed). Only changes which stable reason is given when [movementObservable] is false.
     */
    val movementLost: Boolean = false,
    /**
     * A gear report received before this time is never held: movement became observable again after a loss, and the
     * gear must be reported afresh (a report may still count while it is fresh, as for any car). Null: no restriction.
     */
    val heldFromMs: Long? = null,
    /**
     * The receipt time of the latest positive movement evidence (speed above zero, the restriction flag on, a gear other
     * than Park; any source), or null. A gear report received at or before it is never held, however old that evidence
     * is by now.
     */
    val movementEvidenceAtMs: Long? = null,
    /**
     * When this connection's trusted speed and driving-status readings were received, as spans of receipts closer than
     * [GearDeliveryResolver.MIN_MOVEMENT_WITHIN_MS], oldest first (see `MovementCoverage`).
     */
    val movementReadings: List<LongRange> = emptyList(),
    /** A held Park needs no gap longer than this in [movementReadings], from the Park report until now. */
    val movementWithinMs: Long = GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS,
)
