// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Kilometres in a mile, exactly (the international mile). */
private const val KM_PER_MI: Double = 1.609344

/**
 * A unit a person reads or says, for what signals measure in [of]: an amount in [of] is the amount in this unit plus
 * [zeroShift] (this unit's zero as an amount of its own: -32 for °F), times [perUnit].
 */
enum class PersonUnit(val symbol: String, val of: SignalUnit, private val perUnit: Double = 1.0, private val zeroShift: Double = 0.0) {
    KMH("km/h", SignalUnit.KM_PER_H),
    MPH("mph", SignalUnit.KM_PER_H, KM_PER_MI),
    KM("km", SignalUnit.KM),
    MI("mi", SignalUnit.KM, KM_PER_MI),
    CELSIUS("°C", SignalUnit.CELSIUS),
    FAHRENHEIT("°F", SignalUnit.CELSIUS, 5.0 / 9.0, zeroShift = -32.0),
    PERCENT("%", SignalUnit.PERCENT),

    /** An eagle is its wingspan of 2 m, and a cheeseburger the 3 minutes it takes to eat one. */
    EAGLES_PER_CHEESEBURGER("eagles per cheeseburger", SignalUnit.KM_PER_H, 0.04),
    EAGLES("eagles", SignalUnit.KM, 0.002),

    /** From a frozen patty at 0 °C to one that is safe to eat at 160 °F. */
    COOKED("% cooked", SignalUnit.CELSIUS, (160 - 32) * 5.0 / 9.0 / 100),
    ;

    /** [amount] of this unit in the signal's own. */
    fun toSignal(amount: Double): Double = (amount + zeroShift) * perUnit

    /** What [amount], in the signal's own unit, is in this one. */
    fun fromSignal(amount: Double): Double = amount / perUnit - zeroShift
}

/** The units a person reads speed, distance and temperature in. */
enum class UnitSystem(private val speed: PersonUnit, private val distance: PersonUnit, private val temperature: PersonUnit) {
    METRIC(PersonUnit.KMH, PersonUnit.KM, PersonUnit.CELSIUS),
    US(PersonUnit.MPH, PersonUnit.MI, PersonUnit.FAHRENHEIT),
    UK(PersonUnit.MPH, PersonUnit.MI, PersonUnit.CELSIUS),

    /** An Easter egg. No region has it. */
    FREEDOM(PersonUnit.EAGLES_PER_CHEESEBURGER, PersonUnit.EAGLES, PersonUnit.COOKED),
    ;

    /** What something measured in [unit] is read in. */
    fun reads(unit: SignalUnit): PersonUnit = when (unit) {
        SignalUnit.KM_PER_H -> speed
        SignalUnit.KM -> distance
        SignalUnit.CELSIUS -> temperature
        SignalUnit.PERCENT -> PersonUnit.PERCENT
    }

    companion object {
        /** Miles and Fahrenheit. */
        private val US_REGIONS = setOf("US", "PR", "GU", "VI", "AS", "MP", "UM", "LR", "BS", "BZ", "KY", "PW", "FM", "MH")

        /** Miles on the road and Celsius. */
        private val UK_REGIONS = setOf("GB", "IM", "JE", "GG", "AG", "AI", "DM", "FK", "GD", "KN", "LC", "MS", "SH", "TC", "VC", "VG")

        /** The system of a country by its ISO 3166 code. Metric where it is not known. */
        fun of(region: String): UnitSystem = when (region.uppercase(Locale.ROOT)) {
            in US_REGIONS -> US
            in UK_REGIONS -> UK
            else -> METRIC
        }
    }
}

/**
 * Vehicle values as a person reads them: in [system]'s units, with [locale]'s numbers. For showing and saying only.
 * Signals, the rules over them and everything stored keep the units they are measured in.
 */
data class Units(
    val system: UnitSystem,
    val locale: Locale,
    /** False: the person reads 8:05 PM, not 20:05. */
    val hour24: Boolean = true,
) {
    /** [minuteOfDay] on the person's clock. */
    fun time(minuteOfDay: Int): String =
        LocalTime.of(minuteOfDay / 60, minuteOfDay % 60).format(DateTimeFormatter.ofPattern(if (hour24) "HH:mm" else "h:mm a", locale))

    /** [amount] of [unit] in this system, unrounded. */
    fun convert(amount: Double, unit: SignalUnit): Double = system.reads(unit).fromSignal(amount)

    /** The other way: what [shown], a number a person wrote in this system, is in the signal's own [unit]. */
    fun toSignal(shown: Double, unit: SignalUnit): Double = system.reads(unit).toSignal(shown)

    /** [convert], to a tenth when that changed the number: for a reader that wants a number and not words. */
    fun rounded(amount: Double, unit: SignalUnit): Double =
        convert(amount, unit).let { if (it == amount) amount else Math.rint(it * 10) / 10 }

    fun symbol(unit: SignalUnit): String = system.reads(unit).symbol

    /** The number alone, as precise as it is worth reading: a speed is whole, a long distance too. */
    fun number(amount: Double, unit: SignalUnit?): String {
        if (unit == null) return format(amount, 1, locale)
        val shown = convert(amount, unit)
        return format(shown, decimals(shown, system.reads(unit)), locale)
    }

    /**
     * A sentence of the automation engine with the measures and times in it in this system: "When the speed rises above
     * 50 mph". Only a number compared with or said to be something is one, so a name with a number in it ("Couch to 5 km")
     * stays as it is.
     */
    fun say(text: String): String = if (hour24) measures(text) else CLOCK.replace(measures(text)) { m ->
        "${m.groupValues[1]} ${time(m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt())}"
    }

    private fun measures(text: String): String = MEASURE.replace(text) { m ->
        val unit = PersonUnit.entries.first { it.symbol == m.groupValues[2] }
        val shown = system.reads(unit.of)
        if (shown == unit) return@replace m.value
        "${format(shown.fromSignal(unit.toSignal(m.groupValues[1].toDouble())), 1, locale)} ${shown.symbol}"
    }

    /** [preview] with its trigger and conditions in this system. What is approved is still the rule's fingerprint. */
    fun say(preview: RulePreview): RulePreview =
        preview.copy(trigger = say(preview.trigger), conditions = preview.conditions.map(::say))

    companion object {
        /** [amount] with at most [decimals] places, and none that say nothing: `46`, `4.5`, `12,346`. */
        fun format(amount: Double, decimals: Int, locale: Locale): String = NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = if (abs(amount) >= 1000) 0 else decimals
            roundingMode = RoundingMode.HALF_UP
        }.format(if (abs(amount - Math.rint(amount)) < 0.05) Math.rint(amount) + 0.0 else amount)

        private fun decimals(amount: Double, unit: PersonUnit): Int = when (unit) {
            PersonUnit.KMH, PersonUnit.MPH, PersonUnit.FAHRENHEIT, PersonUnit.EAGLES_PER_CHEESEBURGER, PersonUnit.EAGLES, PersonUnit.COOKED -> 0
            else -> if (abs(amount) >= 1000) 0 else 1
        }

        /** A time of day as the engine writes it: "At 20:05 on weekdays", "between 18:00 and 20:00". */
        private val CLOCK = Regex("""\b([Aa]t|between|and|before) ([01]\d|2[0-3]):([0-5]\d)\b""")

        private val MEASURE = Regex("""(?<=\b(?:is|above|below) )(-?\d+(?:\.\d+)?)\s*(km/h|mph|km|mi|°C|°F)(?![A-Za-z/])""")
    }
}
