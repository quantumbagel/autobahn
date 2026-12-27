// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

/**
 * Everything the rest of `:vehicle` needs to know about one signal. Adding a signal is adding one descriptor to a
 * [SignalRegistry]: the store validates and ages its samples, expressions can read it by [exprName], and automation
 * triggers can watch it, without any change to the evaluator, the policy or the engine.
 *
 * @param label human name, for previews and explanations.
 * @param kind the shape of its value.
 * @param unit the unit of a [ValueKind.NUMBER] signal; null for a plain number, and for gear and flag signals.
 * @param freshnessMs how old a sample may be (inclusive) and still count. Per signal and configurable; see
 *   [DEFAULT_FRESHNESS_MS] and [SAFETY_FRESHNESS_MS].
 * @param safetyRelevant true for the signals the driving policy decides Park from. Their freshness may not exceed
 *   [MAX_SAFETY_FRESHNESS_MS], so no configuration can let a stale speed or gear keep a car "parked".
 * @param exprName the name an expression uses for it; defaults to the id.
 * @param onChange true for a reading cars send only when it changes. While the car's sensor channel is healthy its last
 *   value from the car counts for the whole session: silence then means "unchanged". [freshnessMs] still applies when
 *   the channel is not healthy, and to any other source. Never for a signal Park is decided from.
 */
data class SignalDescriptor(
    val id: SignalId,
    val label: String,
    val kind: ValueKind,
    val unit: SignalUnit? = null,
    val freshnessMs: Long = DEFAULT_FRESHNESS_MS,
    val safetyRelevant: Boolean = false,
    val exprName: String = id.value,
    val onChange: Boolean = false,
) {
    init {
        require(label.isNotBlank()) { "label must not be blank" }
        require(freshnessMs > 0) { "$id: freshnessMs must be positive" }
        require(!safetyRelevant || freshnessMs <= MAX_SAFETY_FRESHNESS_MS) {
            "$id: a safety-relevant signal cannot stay fresh longer than $MAX_SAFETY_FRESHNESS_MS ms"
        }
        require(!safetyRelevant || !onChange) { "$id: a safety-relevant signal always ages" }
        require(kind == ValueKind.NUMBER || unit == null) { "$id: only numeric signals have a unit" }
        require(EXPR_NAME.matches(exprName)) { "$id: exprName must be lower-case snake case, was '$exprName'" }
    }

    /** Null if [value] is acceptable for this signal, else why not. An explicit unknown is always acceptable. */
    fun problemWith(value: SignalValue): String? = when (value) {
        is SignalValue.Unknown -> null
        is SignalValue.Numeric ->
            if (kind != ValueKind.NUMBER) "$id is not numeric"
            else if (value.unit != unit) "$id is measured in ${unit?.symbol ?: "plain numbers"}, not ${value.unit?.symbol ?: "plain numbers"}"
            else null

        is SignalValue.Gear -> if (kind == ValueKind.GEAR) null else "$id is not a gear"
        is SignalValue.Flag -> if (kind == ValueKind.FLAG) null else "$id is not an on/off signal"
    }

    companion object {
        /** Freshness of an ordinary signal: 10 s. */
        const val DEFAULT_FRESHNESS_MS: Long = 10_000

        /** Freshness of the signals Park is decided from: 2 s, as the earlier project used. */
        const val SAFETY_FRESHNESS_MS: Long = 2_000

        /** The most a safety-relevant signal may be configured to: 5 s. */
        const val MAX_SAFETY_FRESHNESS_MS: Long = 5_000

        private val EXPR_NAME = Regex("[a-z][a-z0-9_]{0,39}")
    }
}

/** Ids of the signals that ship in [StandardSignals]. */
object Signals {
    val SPEED = SignalId("speed")
    val GEAR = SignalId("gear")
    val PARKING_BRAKE = SignalId("parking_brake")
    val DRIVING_RESTRICTED = SignalId("driving_restricted")
    val NIGHT = SignalId("night")
    val IGNITION = SignalId("ignition")
    val FUEL_LEVEL = SignalId("fuel_level")
    val FUEL_LOW = SignalId("fuel_low")
    val FUEL_RANGE = SignalId("fuel_range")
    val BATTERY_LEVEL = SignalId("battery_level")
    val OUTSIDE_TEMP = SignalId("outside_temp")
    val ODOMETER = SignalId("odometer")
    val TRIP_DISTANCE = SignalId("trip_distance")
}

/**
 * The signals the product ships with. Freshness defaults, all overridable by building a different registry:
 * - speed, gear, parking brake, driving-restricted: 2 s (safety relevant), whatever the car does;
 * - ignition and night: 30 s; trip distance: 10 s;
 * - fuel, battery, range, outside temperature, odometer: 120 s.
 * Everything but the safety-relevant four is sent on change by many cars, so it is kept for the session while the car's
 * sensor channel is healthy ([SignalDescriptor.onChange]).
 */
object StandardSignals {
    val descriptors: List<SignalDescriptor> = listOf(
        SignalDescriptor(
            Signals.SPEED,
            "Speed",
            ValueKind.NUMBER,
            SignalUnit.KM_PER_H,
            SignalDescriptor.SAFETY_FRESHNESS_MS,
            safetyRelevant = true
        ),
        SignalDescriptor(
            Signals.GEAR,
            "Gear",
            ValueKind.GEAR,
            freshnessMs = SignalDescriptor.SAFETY_FRESHNESS_MS,
            safetyRelevant = true
        ),
        SignalDescriptor(
            Signals.PARKING_BRAKE,
            "Parking brake",
            ValueKind.FLAG,
            freshnessMs = SignalDescriptor.SAFETY_FRESHNESS_MS,
            safetyRelevant = true
        ),
        SignalDescriptor(
            Signals.DRIVING_RESTRICTED, "Driving restrictions", ValueKind.FLAG,
            freshnessMs = SignalDescriptor.SAFETY_FRESHNESS_MS, safetyRelevant = true,
        ),
        onChange(Signals.NIGHT, "Night mode", ValueKind.FLAG, null, 30_000),
        onChange(Signals.IGNITION, "Ignition", ValueKind.FLAG, null, 30_000),
        onChange(Signals.FUEL_LEVEL, "Fuel level", ValueKind.NUMBER, SignalUnit.PERCENT, 120_000),
        onChange(Signals.FUEL_LOW, "Low-fuel warning", ValueKind.FLAG, null, 120_000),
        onChange(Signals.FUEL_RANGE, "Fuel range", ValueKind.NUMBER, SignalUnit.KM, 120_000),
        onChange(Signals.BATTERY_LEVEL, "Battery level", ValueKind.NUMBER, SignalUnit.PERCENT, 120_000),
        onChange(Signals.OUTSIDE_TEMP, "Outside temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, 120_000),
        onChange(Signals.ODOMETER, "Odometer", ValueKind.NUMBER, SignalUnit.KM, 120_000),
        onChange(Signals.TRIP_DISTANCE, "Trip distance", ValueKind.NUMBER, SignalUnit.KM, 10_000),
    )

    private fun onChange(id: SignalId, label: String, kind: ValueKind, unit: SignalUnit?, freshnessMs: Long) =
        SignalDescriptor(id, label, kind, unit, freshnessMs, onChange = true)
}

/**
 * An immutable set of [SignalDescriptor]s. Adding a signal returns a new registry; nothing else needs to change.
 */
class SignalRegistry private constructor(private val byId: Map<SignalId, SignalDescriptor>) {
    val all: List<SignalDescriptor> get() = byId.values.toList()

    operator fun get(id: SignalId): SignalDescriptor? = byId[id]

    fun byExprName(name: String): SignalDescriptor? = byId.values.firstOrNull { it.exprName == name }

    /** A registry with [descriptor] added. Ids and expression names are unique; a clash is a programming error. */
    fun with(descriptor: SignalDescriptor): SignalRegistry {
        require(descriptor.id !in byId) { "signal ${descriptor.id} is already registered" }
        require(byExprName(descriptor.exprName) == null) { "expression name '${descriptor.exprName}' is already used" }
        return SignalRegistry(byId + (descriptor.id to descriptor))
    }

    /** The same registry with [id]'s freshness changed (safety-relevant signals keep their ceiling). */
    fun withFreshness(id: SignalId, freshnessMs: Long): SignalRegistry {
        val old = requireNotNull(byId[id]) { "signal $id is not registered" }
        return SignalRegistry(byId + (id to old.copy(freshnessMs = freshnessMs)))
    }

    companion object {
        fun of(descriptors: List<SignalDescriptor>): SignalRegistry =
            descriptors.fold(SignalRegistry(emptyMap())) { registry, d -> registry.with(d) }

        /** The registry with every [StandardSignals] descriptor. */
        fun standard(): SignalRegistry = of(StandardSignals.descriptors)
    }
}
