// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalReading
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSnapshot
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason

/**
 * The driving policy: a pure function from the link state and a [SignalSnapshot] (which already carries "now") to a
 * [DrivingDecision]. No clock, no I/O, no state.
 *
 * ### Decision table
 *
 * Only *fresh* readings count; a reading is fresh when it is younger than its signal's freshness limit (2 s for the
 * signals used here). "Trusted" is a property of the source, set by whoever wired the provider.
 *
 * | # | Link | Fresh evidence (first match wins)                                                     | Decision                                   |
 * |---|------|----------------------------------------------------------------------------------------|--------------------------------------------|
 * | 1 | none | (signals are ignored)                                                                  | `OffTrip`                                  |
 * | 2 | lost | speed above zero, restriction flag on, or gear not Park (any source)                   | `Driving`                                  |
 * | 3 | lost | anything else                                                                          | `Unknown(LINK_LOST)`                       |
 * | 4 | up   | speed above zero, from any source                                                      | `Driving(SPEED_ABOVE_ZERO)`                |
 * | 5 | up   | head unit's driving-restricted flag on, from any source                                | `Driving(CAR_RESTRICTS)`                   |
 * | 6 | up   | any gear other than Park, from any source (also if a trusted source says Park)         | `Driving(GEAR_NOT_PARK)`                   |
 * | 7 | up   | a trusted source reports gear Park (received after [decide]'s `parkNotBeforeMs`)        | `VerifiedPark(TRUSTED_GEAR_PARK)`          |
 * | 8 | up   | a trusted source says the gear is *not reported*, a trusted parking brake is on, and a trusted speed is zero (brake and speed received after `parkNotBeforeMs`) | `VerifiedPark(TRUSTED_BRAKE_AND_ZERO_SPEED)` |
 * | 9 | up   | nothing usable at all                                                                  | `Unknown(NO_FRESH_DATA)`                   |
 * |10 | up   | speed zero without 7 or 8                                                              | `Unknown(ZERO_SPEED_ONLY)`                 |
 * |11 | up   | anything else (e.g. gear Park only from an untrusted source)                           | `Unknown(NO_TRUSTED_PARK_EVIDENCE)`        |
 *
 * Why this and nothing more:
 * - **Contrary evidence is accepted from any source and positive evidence only from trusted ones.** More restrictive
 *   wins whenever two readings disagree.
 * - **Missing gear, stale data and zero speed never establish Park, alone or together.** A missing or stale gear is
 *   never "no gear": only a *fresh*, explicit `NOT_REPORTED` from a trusted source says the vehicle has no gear
 *   signal (row 8). A connected car that has sent nothing is `Unknown(NO_FRESH_DATA)`, not parked.
 * - **The brake path (row 8) exists for vehicles that send no gear.** It needs a parking brake *and* a zero speed,
 *   both fresh and trusted, because either alone is weaker than a gear (a brake can be left on, a stop is not Park).
 * - **A dropped link never yields Park (rows 2-3)**, and [LinkState.NoCar] is the only way to `OffTrip`.
 * - **Park evidence must be newer than any movement** (rows 7-8): the monitor passes `parkNotBeforeMs`, the later of
 *   when this connection began and just after the latest positive movement evidence (speed above zero, the
 *   restriction flag, a gear other than Park, from any source) was received. A Park report received at or before that
 *   evidence never counts again, fresh or held, even once the evidence itself is stale: the car must report Park anew.
 *
 * The decision is `restricted` for everything except `VerifiedPark` and `OffTrip`.
 *
 * ### On-change gear
 *
 * Only when [onChange] is given and declares the gear on-change (see [GearDeliveryResolver]), row 7 also accepts the
 * newest gear reading when it is a trusted Park that has gone stale and [holdStatus] says it is held. Without
 * [onChange] (the default) this function is exactly the table above.
 */
/** The answer of [DrivingPolicy.holdStatus]: the sample that is held (null when none), and the stable reason. */
data class HoldStatus(val sample: SignalSample?, val code: GearHoldCode)

object DrivingPolicy {

    /**
     * [sensorsLost]: the car's sensor channel is lost. Whatever the car said before is not evidence and nothing it says
     * next can be seen, so a connected car is `Unknown(SENSORS_LOST)`, never Park, whatever the store holds; contrary
     * evidence (speed, the restriction flag, a gear) from any source still reads `Driving`.
     */
    fun decide(
        link: LinkState,
        signals: SignalSnapshot,
        onChange: OnChangeContext? = null,
        sensorsLost: Boolean = false,
        /** Park evidence (rows 7 and 8) received before this time does not count; see the class documentation. */
        parkNotBeforeMs: Long = Long.MIN_VALUE,
    ): DrivingDecision =
        when (link) {
            is LinkState.NoCar -> DrivingDecision.OffTrip
            is LinkState.Lost -> contraryEvidence(signals)?.let { DrivingDecision.Driving(it) }
                ?: DrivingDecision.Unknown(UnknownCause.LINK_LOST)

            is LinkState.Connected -> decideConnected(signals, onChange, sensorsLost, parkNotBeforeMs)
        }

    private fun decideConnected(
        signals: SignalSnapshot,
        onChange: OnChangeContext?,
        sensorsLost: Boolean,
        notBefore: Long,
    ): DrivingDecision {
        contraryEvidence(signals)?.let { return DrivingDecision.Driving(it) }
        if (sensorsLost) return DrivingDecision.Unknown(UnknownCause.SENSORS_LOST)

        fun SignalReading.recentEnough() = (observedAtMs ?: Long.MIN_VALUE) >= notBefore
        val gears = signals.readings(Signals.GEAR)
        if (gears.any { it.isUsable && it.isTrusted && it.gear == GearPosition.PARK && it.recentEnough() } ||
            holdStatus(signals, onChange).sample != null
        ) {
            return DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)
        }

        val gearNotReported = gears.any { it.isTrustedNotReported() }
        val brakeOn = signals.readings(Signals.PARKING_BRAKE)
            .any { it.isUsable && it.isTrusted && it.flag == true && it.recentEnough() }
        val trustedSpeeds = signals.readings(Signals.SPEED).filter { it.isUsable && it.isTrusted }
        if (gearNotReported && brakeOn && trustedSpeeds.isNotEmpty() &&
            trustedSpeeds.all { it.number == 0.0 && it.recentEnough() }
        ) {
            return DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED)
        }

        val anyEvidence = listOf(Signals.SPEED, Signals.GEAR, Signals.PARKING_BRAKE, Signals.DRIVING_RESTRICTED)
            .any { id -> signals.readings(id).any { it.isUsable } } || gearNotReported
        val zeroSpeed = signals.readings(Signals.SPEED).any { it.isUsable && it.number == 0.0 }
        return DrivingDecision.Unknown(
            when {
                !anyEvidence -> UnknownCause.NO_FRESH_DATA
                zeroSpeed -> UnknownCause.ZERO_SPEED_ONLY
                else -> UnknownCause.NO_TRUSTED_PARK_EVIDENCE
            },
        )
    }

    /**
     * Whether the newest gear reading is a trusted Park that may be **held** beyond its freshness window, and if not,
     * why not (first failing condition wins):
     *
     * 1. it is the newest gear reading from any source, and a trusted Park ([GearHoldCode.NO_PARK_REPORT]);
     * 2. the car is not periodic ([GearHoldCode.NOT_HELD_PERIODIC]);
     * 3. it was received in this connection ([GearHoldCode.NOT_HELD_LINK_INTERRUPTED]);
     * 4. it was received strictly after the latest positive movement evidence, from any source, fresh or long stale
     *    ([GearHoldCode.NOT_HELD_MOVED_SINCE_PARK]);
     * 5. the link was reported alive within the gear's freshness window ([GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS],
     *    [GearHoldCode.NOT_HELD_LINK_SILENT]);
     * 6. a movement sensor is available and was not lost since ([GearHoldCode.NOT_HELD_MOVEMENT_LOST],
     *    [GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL], [GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED]);
     * 7. from the report until now, trusted speed or driving-status readings never left a gap longer than
     *    [OnChangeContext.movementWithinMs] ([GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE] while the gap is still open,
     *    [GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED] once readings came back: only a new Park report holds again).
     *
     * Link liveness and other sensor traffic never satisfy 7. Fresh contrary evidence is ruled out separately, before
     * this is asked. [onChange] null (or without the gear) means the car is treated as periodic: nothing is held.
     */
    fun holdStatus(signals: SignalSnapshot, onChange: OnChangeContext?): HoldStatus {
        val newest = signals.heldSamples(Signals.GEAR).firstOrNull()
        val now = signals.atMs
        if (newest == null || !newest.source.trusted ||
            (newest.value as? SignalValue.Gear)?.position != GearPosition.PARK || newest.observedAtMs > now
        ) {
            return HoldStatus(null, GearHoldCode.NO_PARK_REPORT)
        }
        if (onChange == null || Signals.GEAR !in onChange.signals) return HoldStatus(
            null,
            GearHoldCode.NOT_HELD_PERIODIC
        )
        val since = onChange.connectedSinceMs
        if (since == null || newest.observedAtMs < since) return HoldStatus(
            null,
            GearHoldCode.NOT_HELD_LINK_INTERRUPTED
        )
        onChange.movementEvidenceAtMs?.let { moved ->
            if (newest.observedAtMs <= moved) return HoldStatus(null, GearHoldCode.NOT_HELD_MOVED_SINCE_PARK)
        }
        val alive = onChange.linkAliveAtMs ?: return HoldStatus(null, GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS)
        val window = signals.registry[Signals.GEAR]?.freshnessMs ?: SignalDescriptor.DEFAULT_FRESHNESS_MS
        if (alive < since || alive > now || now - alive > window) {
            return HoldStatus(null, GearHoldCode.NOT_HELD_LINK_SILENT)
        }
        // Link liveness says the link is up; it says nothing about the car's data. A hold is only as good as our ability
        // to see the car start moving, so movement must be observable (declared or delivered) on the sensor channel.
        if (!onChange.movementObservable) return HoldStatus(
            null,
            if (onChange.movementLost) GearHoldCode.NOT_HELD_MOVEMENT_LOST else GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL,
        )
        // After a loss of movement the hold only resumes on a gear report made once movement could be seen again.
        onChange.heldFromMs?.let { from ->
            if (newest.observedAtMs < from) return HoldStatus(null, GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED)
        }
        return when (movementGap(onChange.movementReadings, newest.observedAtMs, now, onChange.movementWithinMs)) {
            MovementGap.NONE -> HoldStatus(newest, GearHoldCode.HELD)
            MovementGap.QUIET -> HoldStatus(null, GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE)
            MovementGap.INTERRUPTED -> HoldStatus(null, GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED)
        }
    }

    /**
     * Whether [sample] is positive movement evidence: speed above zero, the restriction flag on, or a gear other than
     * Park, whatever its source and age. The monitor latches its receipt time; see [decide].
     */
    fun showsMovement(sample: SignalSample): Boolean = when (val v = sample.value) {
        is SignalValue.Numeric -> sample.id == Signals.SPEED && v.amount > 0.0
        is SignalValue.Flag -> sample.id == Signals.DRIVING_RESTRICTED && v.on
        is SignalValue.Gear -> sample.id == Signals.GEAR && v.position != GearPosition.PARK
        is SignalValue.Unknown -> false
    }

    /** Fresh evidence that the car is in use, from any source (it can only make things stricter). */
    private fun contraryEvidence(signals: SignalSnapshot): DrivingReason? = when {
        signals.readings(Signals.SPEED)
            .any { it.isUsable && (it.number ?: 0.0) > 0.0 } -> DrivingReason.SPEED_ABOVE_ZERO

        signals.readings(Signals.DRIVING_RESTRICTED)
            .any { it.isUsable && it.flag == true } -> DrivingReason.CAR_RESTRICTS

        signals.readings(Signals.GEAR)
            .any { it.isUsable && it.gear != null && it.gear != GearPosition.PARK } -> DrivingReason.GEAR_NOT_PARK

        else -> null
    }

    private fun SignalReading.isTrustedNotReported(): Boolean =
        isTrusted && freshness == Freshness.FRESH &&
                (value as? SignalValue.Unknown)?.reason == UnknownReason.NOT_REPORTED
}
