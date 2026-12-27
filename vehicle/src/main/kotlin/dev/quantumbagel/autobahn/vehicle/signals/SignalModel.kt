// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import kotlinx.serialization.Serializable

/**
 * A stable, wire-visible signal id: lower-case snake case, at most 40 characters (`speed`, `parking_brake`).
 * Ids are never reused for a different meaning; they appear in expressions, saved automations and timelines.
 */
@Serializable
@JvmInline
value class SignalId(val value: String) {
    init {
        require(PATTERN.matches(value)) { "a signal id is lower-case snake case, 1 to 40 characters, was '$value'" }
    }

    override fun toString(): String = value

    private companion object {
        val PATTERN = Regex("[a-z][a-z0-9_]{0,39}")
    }
}

/** A gear selector position. */
enum class GearPosition(val wire: String) {
    PARK("park"),
    REVERSE("reverse"),
    NEUTRAL("neutral"),
    DRIVE("drive"),
    ;

    companion object {
        fun parse(text: String): GearPosition? = entries.firstOrNull { it.wire == text.lowercase() }
    }
}

/** The units a numeric signal may be measured in. A numeric signal with no unit is a plain number. */
enum class SignalUnit(val symbol: String) {
    KM_PER_H("km/h"),
    PERCENT("%"),
    KM("km"),
    CELSIUS("°C"),
}

/** The shape of a signal's value. */
enum class ValueKind { NUMBER, GEAR, FLAG }

/**
 * Why a value is unknown. A source can say the first four itself; the store adds [MISSING], [STALE] and
 * [FROM_FUTURE] when it reads.
 */
enum class UnknownReason {
    /** The source is live and says the vehicle does not provide this signal at all. */
    NOT_REPORTED,

    /** The source is live and provides it, but has no value just now. */
    NO_VALUE,

    /** The source flagged the reading as invalid. */
    INVALID,

    /** The source lost its connection to the thing that measures this. */
    DISCONNECTED,

    /** No sample has ever been received. */
    MISSING,

    /** The latest sample is older than the signal's freshness limit. */
    STALE,

    /** The latest sample is dated after "now"; it cannot be trusted. */
    FROM_FUTURE,
}

/** A signal value: a number (with its unit), a gear, on/off, or explicitly unknown. There is no default number. */
sealed interface SignalValue {
    data class Numeric(val amount: Double, val unit: SignalUnit? = null) : SignalValue {
        init {
            require(amount.isFinite()) { "amount must be finite, was $amount" }
        }
    }

    data class Gear(val position: GearPosition) : SignalValue

    data class Flag(val on: Boolean) : SignalValue

    data class Unknown(val reason: UnknownReason) : SignalValue
}

/**
 * Where a sample came from.
 *
 * @param provider names the provider (`head-unit`, `phone`, `synthetic`).
 * @param trusted whether this source may establish Park. The code that wires a provider decides this, never the
 *   vehicle's data; untrusted sources can still show a car is moving, because that only makes things stricter.
 * @param simulated true for synthetic data, so a UI or an assistant can say so.
 */
data class SignalSource(val provider: String, val trusted: Boolean, val simulated: Boolean = false) {
    init {
        require(provider.isNotBlank()) { "provider must not be blank" }
    }

    companion object {
        /** The car's own head unit over the projection link. */
        fun headUnit(): SignalSource = SignalSource("head-unit", trusted = true)

        /** Scripted data for simulated drives and tests. */
        fun synthetic(trusted: Boolean = true): SignalSource = SignalSource("synthetic", trusted, simulated = true)
    }
}

/** One observation of one signal, as the source reports it. [observedAtMs] is on the [dev.quantumbagel.autobahn.vehicle.time.VehicleClock] timeline. */
data class SignalSample(
    val id: SignalId,
    val value: SignalValue,
    val source: SignalSource,
    val observedAtMs: Long,
)
