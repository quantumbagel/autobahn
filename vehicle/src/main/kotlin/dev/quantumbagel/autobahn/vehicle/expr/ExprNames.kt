// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import java.util.Locale

/**
 * A number the user gives an expression a name for (`tank_size = 55 km`). A value computed from one carries
 * [Provenance.estimate], since it is the user's figure, not the car's.
 */
data class ExprConstant(val name: String, val value: Double, val unit: String? = null)

/**
 * The names an expression may use: the vehicle's readings, read through [ExprInputs] when it runs, and the user's
 * [ExprConstant]s. A reading's name always means the reading; a constant whose name is taken ([reservedWhy]) or whose
 * unit the language does not know is not usable, and the checker says why.
 *
 * Build one from the signal registry with [ExprNames.of]: every registered signal is readable by its
 * [SignalDescriptor.exprName], so a new signal needs no change here.
 */
class ExprNames(readings: List<Reading> = emptyList(), constants: List<ExprConstant> = emptyList()) {

    /** One reading: its [name] in an expression, its [type], and [about] it for the user and the assistant. */
    data class Reading(val name: String, val type: ExprType, val about: String)

    val readings: List<Reading> = readings

    private val readingByName: Map<String, Reading> = readings.associateBy { it.name }

    /** The usable constants by name, the first of a name winning. */
    private val usable: Map<String, ExprConstant>

    /** Constants whose unit the language does not know, by name. */
    private val badUnit: Map<String, ExprConstant>

    init {
        val byName = LinkedHashMap<String, ExprConstant>()
        constants.forEach { byName.putIfAbsent(it.name, it) }
        val named = byName.filterKeys { reservedWhy(it) == null }
        usable = named.filterValues { it.unit == null || ExprUnit.parse(it.unit) != null }
        badUnit = named.filterValues { it.unit != null && ExprUnit.parse(it.unit) == null }
    }

    /** Every name this expression may use: the readings, then the user's numbers. */
    val all: List<String> get() = readings.map { it.name } + usable.keys

    fun reading(name: String): Reading? = readingByName[name]

    /** The kind of [name], or null when it is neither a reading nor a usable constant. */
    fun typeOf(name: String): ExprType? =
        readingByName[name]?.type ?: usable[name]?.let { ExprType.Quantity(dimensionOf(it)) }

    /** The user's number [name] as a value: in its base unit, and always a [Provenance.estimate]. */
    fun constant(name: String): ExprValue? {
        val c = usable[name] ?: return null
        val unit = ExprUnit.parse(c.unit)
        val amount = unit?.toBase(c.value) ?: c.value
        return if (amount.isFinite()) {
            ExprValue.Quantity(amount, dimensionOf(c), Provenance.ESTIMATE)
        } else {
            ExprValue.Unknown(NOT_A_NUMBER, Provenance.ESTIMATE)
        }
    }

    /** The constant [name] whose unit the language does not know, if there is one. */
    fun withUnknownUnit(name: String): ExprConstant? = badUnit[name]

    private fun dimensionOf(c: ExprConstant): Dimension = ExprUnit.parse(c.unit)?.dimension ?: Dimension.NONE

    /** Why [name] cannot be one of the user's numbers, or null when it can. */
    fun reservedWhy(name: String): String? = when {
        name in readingByName -> "'$name' is already the name of a reading. Give your number another name."
        name in KEYWORDS -> "'$name' is a reserved word. Give your number another name."
        name in GEARS -> "'$name' is a gear. Give your number another name."
        name in ExprFunction.NAMES -> "'$name' is a function. Give your number another name."
        name in UNIT_WORDS -> "'$name' is a unit. Give your number another name."
        else -> null
    }

    companion object {
        /** A user's number that is not a finite number (a damaged file): unknown, never 0. */
        const val NOT_A_NUMBER: String = "Not a number"

        /** The operator words and the two flags. */
        val KEYWORDS: List<String> = listOf("and", "or", "not", "true", "false")

        /** The gears by the word an expression writes for each. */
        val GEARS: Map<String, GearPosition> = GearPosition.entries.associateBy { it.name.lowercase(Locale.ROOT) }

        /** The words of units that are also names (`mph`, `mi`, `km`, `min`); `%` and `km/h` cannot be names. */
        private val UNIT_WORDS: List<String> =
            ExprUnit.entries.map { it.symbol }.filter { s -> s.all { it.isLetter() } }

        /** Not a signal: whether the driving policy currently says verified Park. Always known. */
        val IS_PARKED: Reading =
            Reading("is_parked", ExprType.Flag, "the driving policy says verified Park (fresh, trusted evidence)")

        /** The reading for a registered signal. */
        fun readingOf(descriptor: SignalDescriptor): Reading = Reading(
            descriptor.exprName,
            when (descriptor.kind) {
                ValueKind.NUMBER -> ExprType.Quantity(descriptor.unit?.let { exprUnitOf(it).dimension }
                    ?: Dimension.NONE)

                ValueKind.GEAR -> ExprType.Gear
                ValueKind.FLAG -> ExprType.Flag
            },
            descriptor.label,
        )

        /** The expression unit that measures what [unit] measures. */
        fun exprUnitOf(unit: SignalUnit): ExprUnit = when (unit) {
            SignalUnit.KM_PER_H -> ExprUnit.KMH
            SignalUnit.PERCENT -> ExprUnit.PERCENT
            SignalUnit.KM -> ExprUnit.KM
            SignalUnit.CELSIUS -> ExprUnit.CELSIUS
        }

        /** Every signal in [registry] by its expression name, plus [IS_PARKED], and the user's [constants]. */
        fun of(registry: SignalRegistry, constants: List<ExprConstant> = emptyList()): ExprNames =
            ExprNames(registry.all.map(::readingOf) + IS_PARKED, constants)
    }
}
