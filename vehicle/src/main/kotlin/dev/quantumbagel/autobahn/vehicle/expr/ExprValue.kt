// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition

/** Kilometres in a mile, exactly (the international mile), both ways, so 450 mi reads back as 450 mi. */
private const val KM_PER_MI: Double = 1.609344

/**
 * What a number measures. Each dimension is kept in one unit (km/h, km, min, percent, °C), so `2 mi + 3 km` is a sum of
 * two distances, and a value is converted to the phone's units (or a tile's own) only when it is shown.
 *
 * @param words the dimension in a sentence: "'+' needs two values of one kind: a distance and a speed".
 * @param baseKey the name of the base unit in a face's numbers (`km`), or null for a plain number.
 */
enum class Dimension(val words: String, val baseKey: String?) {
    SPEED("a speed", "kmh"),
    DISTANCE("a distance", "km"),
    DURATION("a duration", "min"),
    PERCENT("a percentage", "percent"),

    /** A point on a scale, kept in °C: it can be compared, but not added, scaled or flipped ([isScale]). */
    TEMPERATURE("a temperature", "celsius"),
    NONE("a plain number", null),
    ;

    /** The units a number of this dimension may carry ("mph or km/h"); none for a plain number. */
    val units: List<ExprUnit> get() = ExprUnit.entries.filter { it.dimension == this }

    /**
     * A measure of something in the car: a speed, a distance or a duration. A percentage and a plain number are not:
     * in `*` and `/` they scale a measure without changing what it measures (`full_tank_range * fuel_level / 100`).
     */
    val isMeasure: Boolean get() = this == SPEED || this == DISTANCE || this == DURATION

    /**
     * A reading on a scale with its own zero (°C, °F): `-3 °C` is a place on the scale, not an amount, so the language
     * compares temperatures (and takes the least, the greatest or a clamped one) but never adds, subtracts, scales,
     * flips or rounds one: `outside_temp - 5 °F` would not mean what it says, since 5 °F is -15 °C as a place and 2.8 °C
     * as a difference.
     */
    val isScale: Boolean get() = this == TEMPERATURE

    companion object {
        /**
         * What `a * b` measures, or null when the language refuses it. At most one side may be a measure, and that is
         * the result; without one, a percentage scaled by a plain number stays a percentage, and anything else
         * (a percentage of a percentage) is a plain number.
         */
        fun times(a: Dimension, b: Dimension): Dimension? = when {
            a.isScale || b.isScale -> null
            a.isMeasure && b.isMeasure -> null
            a.isMeasure -> a
            b.isMeasure -> b
            a == PERCENT && b == NONE || a == NONE && b == PERCENT -> PERCENT
            else -> NONE
        }

        /**
         * What `a / b` measures, or null when the language refuses it. A measure may be divided by a plain number or a
         * percentage (and stays that measure); nothing may be divided by a measure, since "per kilometre" is not a kind
         * of value the language has. A percentage divided by a plain number stays a percentage.
         */
        fun divide(a: Dimension, b: Dimension): Dimension? = when {
            a.isScale || b.isScale -> null
            b.isMeasure -> null
            a.isMeasure -> a
            a == PERCENT && b == NONE -> PERCENT
            else -> NONE
        }
    }
}

/**
 * A unit written after a number (`60 mph`, `47 %`, `3 °C`) or named by a user's number, and how it converts
 * to its dimension's base unit: the amount plus [zeroShift] (the unit's zero as an amount of its own: -32 for °F), times
 * [basePerUnit].
 */
enum class ExprUnit(
    val symbol: String,
    val dimension: Dimension,
    private val basePerUnit: Double,
    private val zeroShift: Double = 0.0,
) {
    MPH("mph", Dimension.SPEED, KM_PER_MI),
    KMH("km/h", Dimension.SPEED, 1.0),
    PERCENT("%", Dimension.PERCENT, 1.0),
    MI("mi", Dimension.DISTANCE, KM_PER_MI),
    KM("km", Dimension.DISTANCE, 1.0),
    MIN("min", Dimension.DURATION, 1.0),
    CELSIUS("°C", Dimension.TEMPERATURE, 1.0),
    FAHRENHEIT("°F", Dimension.TEMPERATURE, 5.0 / 9.0, zeroShift = -32.0),
    ;

    fun toBase(amount: Double): Double = (amount + zeroShift) * basePerUnit

    fun fromBase(amount: Double): Double = amount / basePerUnit - zeroShift

    companion object {
        /** Every unit, for words: "mph, km/h, %, mi, km, min, °C, °F". */
        val SYMBOLS: String = entries.joinToString(", ") { it.symbol }

        /** The unit written exactly as [symbol] (`mi`, `km/h`), or null for anything else. */
        fun parse(symbol: String?): ExprUnit? = entries.firstOrNull { it.symbol == symbol }
    }
}

/** The kind of value an expression has, known before it runs (`ExprChecker`). */
sealed interface ExprType {
    /** The kind in a sentence: "a distance", "a yes-or-no value". */
    val words: String

    data class Quantity(val dimension: Dimension) : ExprType {
        override val words: String get() = dimension.words
    }

    data object Flag : ExprType {
        override val words: String get() = "a yes-or-no value"
    }

    data object Gear : ExprType {
        override val words: String get() = "a gear"
    }
}

/**
 * Where a value came from, as a face says it: [simulated] when any reading behind it came from the simulator, and
 * [estimate] when any of the user's numbers was used (a full tank's range is the user's guess, not the car's).
 */
data class Provenance(val simulated: Boolean = false, val estimate: Boolean = false) {
    operator fun plus(other: Provenance): Provenance =
        if (other == NONE) this else Provenance(simulated || other.simulated, estimate || other.estimate)

    companion object {
        val NONE: Provenance = Provenance()
        val SIMULATED: Provenance = Provenance(simulated = true)
        val ESTIMATE: Provenance = Provenance(estimate = true)
    }
}

/**
 * A value of the language: a number with its [Dimension], a flag, a gear, or unknown with a reason. Unknown is never
 * a number: a missing, stale, invalid or untrusted input, a division by zero or a number too large to hold is
 * [Unknown], and so is everything computed from it, except where three-valued logic or `first_known` makes the
 * answer certain without it.
 */
sealed interface ExprValue {
    val provenance: Provenance

    /** A number in its dimension's base unit (km/h, km, min, percent); always finite. */
    data class Quantity(val amount: Double, val dimension: Dimension, override val provenance: Provenance = Provenance.NONE) : ExprValue {
        init {
            require(amount.isFinite()) { "a quantity is finite, was $amount" }
        }

        /** The amount in [unit], or null when [unit] measures something else. */
        fun amountIn(unit: ExprUnit): Double? = if (unit.dimension == dimension) unit.fromBase(amount) else null
    }

    data class Flag(val on: Boolean, override val provenance: Provenance = Provenance.NONE) : ExprValue

    data class Gear(val position: GearPosition, override val provenance: Provenance = Provenance.NONE) : ExprValue

    /** No value, and why, in a few words a tile can show under `—` ("No fuel reading", "Divided by zero"). */
    data class Unknown(val reason: String, override val provenance: Provenance = Provenance.NONE) : ExprValue

    val known: Boolean get() = this !is Unknown

    /** This value's kind, or null when it is unknown. */
    val type: ExprType?
        get() = when (this) {
            is Quantity -> ExprType.Quantity(dimension)
            is Flag -> ExprType.Flag
            is Gear -> ExprType.Gear
            is Unknown -> null
        }

    companion object {
        /** [amount] written in [unit], converted to its base unit. */
        fun of(amount: Double, unit: ExprUnit, provenance: Provenance = Provenance.NONE): Quantity =
            Quantity(unit.toBase(amount), unit.dimension, provenance)
    }
}

/**
 * Where the language reads the car, all at one moment: one value for each reading name in [ExprNames.READINGS]
 * (`speed`, `fuel_level`, …), unknown with a reason when there is no current, trusted value. The screen implements it
 * from the signal board, the trip and the driving state; tests from a map. The evaluator asks for each name at most
 * once per evaluation and takes a value of the wrong kind for its name as unknown, never as a number. The user's
 * numbers are not read here: they are the document's, and the evaluator has them.
 */
fun interface ExprInputs {
    fun read(name: String): ExprValue

    companion object {
        /** Nothing known: every reading is unknown with [reason]. */
        fun none(reason: String = "No reading"): ExprInputs = ExprInputs { ExprValue.Unknown(reason) }

        /** The readings in [values]; any other is unknown with [missing]. */
        fun of(values: Map<String, ExprValue>, missing: String = "No reading"): ExprInputs =
            ExprInputs { name -> values[name] ?: ExprValue.Unknown(missing) }
    }
}
