// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalSnapshot
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** What a detector sees at each engine step. [sessionId] is null when there is no car session. */
internal data class Observation(
    val atMs: Long,
    val sessionId: String?,
    val decision: DrivingDecision,
    val signals: SignalSnapshot,
    /** The car was already moving in this session when the rule was turned on: that start is not one it saw. */
    val movedBeforeRule: Boolean = false,
    /** This session had already begun when the rule was turned on. */
    val connectedBeforeRule: Boolean = false,
    val surroundings: Surroundings = Surroundings.UNKNOWN,
)

internal sealed interface Edge {
    data object None : Edge

    /** The trigger fired; [why] says what was seen, in words. [sessionId] is the session it is about, if not this one. */
    data class Fired(val why: String, val sessionId: String? = null) : Edge

    /** It should have fired and nobody was there to see it; [detail] says so to the person. */
    data class Missed(val why: String, val detail: String) : Edge
}

/** Why a trigger is not armed. */
enum class NotArmedCause {
    /** There is no car session; triggers only watch a car session. */
    NO_SESSION,

    /** Driving has not been observed in this session since the rule last fired (or since it started). */
    DRIVING_NOT_OBSERVED,

    /** Verified Park has not been observed in this session since the rule last fired. */
    PARK_NOT_OBSERVED,

    /** The signal has not been seen on the other side of the threshold in this session. */
    OTHER_SIDE_NOT_OBSERVED,

    /** The rule fired and has not been re-armed yet. */
    ALREADY_FIRED,
}

/** Where a trigger stands, for explanations. */
sealed interface TriggerStatus {
    data class NotArmed(val cause: NotArmedCause) : TriggerStatus

    /** Armed: the next matching edge fires. */
    data object Armed : TriggerStatus

    /** The Park (or parked-before-driving) evidence has started but has not yet persisted for the dwell. */
    data class DwellPending(val remainingMs: Long) : TriggerStatus
}

/** The state machine for one trigger of one rule. Not thread-safe; owned by the engine. */
internal interface EdgeDetector {
    fun observe(o: Observation): Edge

    fun reset()

    fun status(nowMs: Long): TriggerStatus

    companion object {
        fun of(trigger: Trigger): EdgeDetector = when (trigger) {
            is Trigger.BecameParked -> BecameParkedDetector(trigger.dwellMs)
            is Trigger.StartedDriving -> StartedDrivingDetector(trigger.parkedDwellMs)
            is Trigger.SignalCrossed -> SignalCrossedDetector(
                SignalId(trigger.signal),
                trigger.direction,
                trigger.threshold
            )

            is Trigger.SignalSwitched -> SignalSwitchedDetector(SignalId(trigger.signal), trigger.on)
            Trigger.CarConnected -> CarConnectedDetector()
            Trigger.CarDisconnected -> CarDisconnectedDetector()
            is Trigger.TimeOfDay -> TimeOfDayDetector(trigger)
            is Trigger.LightChanged -> LightChangedDetector(trigger.dark)
        }
    }
}

/** See [Trigger.CarConnected]. */
internal class CarConnectedDetector : EdgeDetector {
    private var session: String? = null

    override fun reset() {
        session = null
    }

    override fun observe(o: Observation): Edge {
        val before = session
        session = o.sessionId
        if (o.sessionId == null || o.sessionId == before || o.connectedBeforeRule) return Edge.None
        return Edge.Fired("when your car connected")
    }

    override fun status(nowMs: Long): TriggerStatus =
        if (session == null) TriggerStatus.Armed else TriggerStatus.NotArmed(NotArmedCause.ALREADY_FIRED)
}

/** See [Trigger.CarDisconnected]. */
internal class CarDisconnectedDetector : EdgeDetector {
    private var session: String? = null

    override fun reset() {
        session = null
    }

    override fun observe(o: Observation): Edge {
        val before = session
        session = o.sessionId
        // Also when the next car is there before anybody looked.
        if (before == null || before == o.sessionId) return Edge.None
        return Edge.Fired("when your car disconnected", before)
    }

    override fun status(nowMs: Long): TriggerStatus =
        if (session != null) TriggerStatus.Armed else TriggerStatus.NotArmed(NotArmedCause.NO_SESSION)
}

/** See [Trigger.TimeOfDay]. */
internal class TimeOfDayDetector(private val trigger: Trigger.TimeOfDay) : EdgeDetector {
    private var last: LocalDateTime? = null

    /** The day it last came: a clock set back, or the hour that comes twice in autumn, does not bring it again. */
    private var cameOn: LocalDate? = null

    override fun reset() {
        last = null
    }

    override fun observe(o: Observation): Edge {
        val now = o.surroundings.now ?: return Edge.None
        val before = last
        last = now
        if (before == null || !now.isAfter(before)) return Edge.None
        // The latest one that lies between the two looks; a phone that slept for days still has one to answer for.
        val due = generateSequence(now.toLocalDate()) { it.minusDays(1) }.takeWhile { !it.isBefore(before.toLocalDate()) }
            .take(LOOK_BACK_DAYS).filter { trigger.days.isEmpty() || it.dayOfWeek.value in trigger.days }
            .map { it.atStartOfDay().plusMinutes(trigger.minuteOfDay.toLong()) }
            .firstOrNull { it.isAfter(before) && !it.isAfter(now) } ?: return Edge.None
        if (due.toLocalDate() == cameOn) return Edge.None
        cameOn = due.toLocalDate()
        val at = "at ${RuleWords.time(trigger.minuteOfDay)}"
        if (ChronoUnit.MINUTES.between(due, now) > Trigger.TimeOfDay.GRACE_MINUTES) {
            return Edge.Missed(at, "The phone was asleep at ${RuleWords.time(trigger.minuteOfDay)}.")
        }
        return Edge.Fired(at)
    }

    override fun status(nowMs: Long): TriggerStatus = TriggerStatus.Armed

    private companion object {
        const val LOOK_BACK_DAYS = 8
    }
}

/** See [Trigger.LightChanged]. */
internal class LightChangedDetector(private val dark: Boolean) : EdgeDetector {
    private var was: Boolean? = null

    override fun reset() {
        was = null
    }

    override fun observe(o: Observation): Edge {
        val now = o.signals.reading(Signals.NIGHT).flag ?: o.surroundings.dark ?: return Edge.None
        val before = was
        was = now
        if (before == null || before == now || now != dark) return Edge.None
        return Edge.Fired(if (dark) "when it got dark" else "when it got light")
    }

    override fun status(nowMs: Long): TriggerStatus =
        if (was == dark) TriggerStatus.NotArmed(NotArmedCause.ALREADY_FIRED) else TriggerStatus.Armed
}

/** See [Trigger.SignalSwitched]. */
internal class SignalSwitchedDetector(private val signal: SignalId, private val on: Boolean) : EdgeDetector {
    private var session: String? = null
    private var armed = false
    private var cause = NotArmedCause.NO_SESSION

    override fun reset() {
        session = null
        armed = false
        cause = NotArmedCause.NO_SESSION
    }

    override fun observe(o: Observation): Edge {
        if (o.sessionId == null) {
            reset()
            return Edge.None
        }
        if (o.sessionId != session) {
            reset()
            session = o.sessionId
            cause = NotArmedCause.OTHER_SIDE_NOT_OBSERVED
        }
        val value = o.signals.reading(signal).flag ?: return Edge.None
        if (value != on) {
            armed = true
            return Edge.None
        }
        if (!armed) return Edge.None
        armed = false
        cause = NotArmedCause.ALREADY_FIRED
        return Edge.Fired("when ${RuleWords(o.signals.registry).switchedTo(signal.value, on, past = true)}")
    }

    override fun status(nowMs: Long): TriggerStatus = when {
        session == null -> TriggerStatus.NotArmed(NotArmedCause.NO_SESSION)
        armed -> TriggerStatus.Armed
        else -> TriggerStatus.NotArmed(cause)
    }
}

/** See [Trigger.BecameParked] for the rule this implements. */
internal class BecameParkedDetector(private val dwellMs: Long) : EdgeDetector {
    private var session: String? = null
    private var armed = false
    private var cause = NotArmedCause.NO_SESSION
    private var dwellStartMs: Long? = null

    override fun reset() {
        session = null
        armed = false
        cause = NotArmedCause.NO_SESSION
        dwellStartMs = null
    }

    override fun observe(o: Observation): Edge {
        if (o.sessionId == null) {
            reset()
            return Edge.None
        }
        if (o.sessionId != session) {
            reset()
            session = o.sessionId
            cause = NotArmedCause.DRIVING_NOT_OBSERVED
        }
        when (val d = o.decision) {
            is DrivingDecision.Driving -> {
                armed = true
                dwellStartMs = null
            }
            // A gap (or a dropped link) is neither driving nor parked: keep the arming, restart the dwell.
            is DrivingDecision.Unknown, is DrivingDecision.OffTrip -> dwellStartMs = null
            is DrivingDecision.VerifiedPark -> {
                if (!armed) return Edge.None
                val start = dwellStartMs ?: o.atMs.also { dwellStartMs = it }
                if (o.atMs - start >= dwellMs) {
                    armed = false
                    cause = NotArmedCause.ALREADY_FIRED
                    dwellStartMs = null
                    return Edge.Fired("when you parked")
                }
            }
        }
        return Edge.None
    }

    override fun status(nowMs: Long): TriggerStatus = when {
        session == null -> TriggerStatus.NotArmed(NotArmedCause.NO_SESSION)
        !armed -> TriggerStatus.NotArmed(cause)
        dwellStartMs != null -> TriggerStatus.DwellPending((dwellMs - (nowMs - dwellStartMs!!)).coerceAtLeast(0))
        else -> TriggerStatus.Armed
    }
}

/** See [Trigger.StartedDriving]. */
internal class StartedDrivingDetector(private val parkedDwellMs: Long) : EdgeDetector {
    private var session: String? = null

    /** Park was confirmed: any sign of driving is a start, the gear leaving Park included. */
    private var armed = false

    /** No start seen in this session yet: movement itself is one, for a car that never confirms Park. */
    private var firstStart = false
    private var cause = NotArmedCause.NO_SESSION
    private var dwellStartMs: Long? = null

    override fun reset() {
        session = null
        armed = false
        firstStart = false
        cause = NotArmedCause.NO_SESSION
        dwellStartMs = null
    }

    override fun observe(o: Observation): Edge {
        if (o.sessionId == null) {
            reset()
            return Edge.None
        }
        if (o.sessionId != session) {
            reset()
            session = o.sessionId
            firstStart = !o.movedBeforeRule
            cause = NotArmedCause.PARK_NOT_OBSERVED
        }
        when (val d = o.decision) {
            is DrivingDecision.VerifiedPark -> {
                if (!armed) {
                    val start = dwellStartMs ?: o.atMs.also { dwellStartMs = it }
                    if (o.atMs - start >= parkedDwellMs) armed = true
                }
            }

            is DrivingDecision.Driving -> {
                dwellStartMs = null
                if (armed || (firstStart && d.reason != DrivingReason.GEAR_NOT_PARK)) {
                    armed = false
                    firstStart = false
                    cause = NotArmedCause.ALREADY_FIRED
                    return Edge.Fired("when you started driving")
                }
            }

            is DrivingDecision.Unknown, is DrivingDecision.OffTrip -> if (!armed) dwellStartMs = null
        }
        return Edge.None
    }

    override fun status(nowMs: Long): TriggerStatus = when {
        session == null -> TriggerStatus.NotArmed(NotArmedCause.NO_SESSION)
        armed || firstStart -> TriggerStatus.Armed
        dwellStartMs != null -> TriggerStatus.DwellPending((parkedDwellMs - (nowMs - dwellStartMs!!)).coerceAtLeast(0))
        else -> TriggerStatus.NotArmed(cause)
    }
}

/** See [Trigger.SignalCrossed]. */
internal class SignalCrossedDetector(
    private val signal: SignalId,
    private val direction: Trigger.Direction,
    private val threshold: Double,
) : EdgeDetector {
    private var session: String? = null
    private var armed = false
    private var cause = NotArmedCause.NO_SESSION

    override fun reset() {
        session = null
        armed = false
        cause = NotArmedCause.NO_SESSION
    }

    override fun observe(o: Observation): Edge {
        if (o.sessionId == null) {
            reset()
            return Edge.None
        }
        if (o.sessionId != session) {
            reset()
            session = o.sessionId
            cause = NotArmedCause.OTHER_SIDE_NOT_OBSERVED
        }
        val reading = o.signals.reading(signal)
        val value = reading.number ?: return Edge.None
        val across = when (direction) {
            Trigger.Direction.ABOVE -> value > threshold
            Trigger.Direction.BELOW -> value < threshold
        }
        if (!across) {
            armed = true
            return Edge.None
        }
        if (!armed) return Edge.None
        armed = false
        cause = NotArmedCause.ALREADY_FIRED
        val unit = reading.unit?.let { " ${it.symbol}" } ?: ""
        val word = if (direction == Trigger.Direction.ABOVE) "rose above" else "fell below"
        val name = RuleWords(o.signals.registry).signal(signal.value)
        return Edge.Fired("when $name $word ${RuleWords.number(threshold)}$unit")
    }

    override fun status(nowMs: Long): TriggerStatus = when {
        session == null -> TriggerStatus.NotArmed(NotArmedCause.NO_SESSION)
        armed -> TriggerStatus.Armed
        else -> TriggerStatus.NotArmed(cause)
    }
}
