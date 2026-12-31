// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/** What a rule waits for and asks, in the words a person uses. The ids of readings (`fuel_level`) never reach a person. */
class RuleWords(private val registry: SignalRegistry) {
    /** A reading by its id, as it stands in a sentence: "fuel level". */
    fun signal(id: String): String = registry[id]?.label?.replaceFirstChar { it.lowercase() } ?: id.replace('_', ' ')

    /** The change of an on/off reading, after "when": "the parking brake turns on", "fuel gets low". */
    fun switchedTo(id: String, on: Boolean, past: Boolean = false): String {
        val turns = if (past) "turned" else "turns"
        val gets = if (past) "got" else "gets"
        return when (id) {
            Signals.NIGHT.value -> "the car's display $turns to ${if (on) "night" else "day"}"
            Signals.FUEL_LOW.value -> if (on) "fuel $gets low" else "fuel ${if (past) "was" else "is"} no longer low"
            Signals.DRIVING_RESTRICTED.value -> "the car ${if (past) "said" else "says"} it's ${if (on) "moving" else "standing"}"
            else -> "the ${signal(id)} $turns ${if (on) "on" else "off"}"
        }
    }

    /** A condition as it follows "it runs": "only while you're parked", "only if the fuel level is below 20 %". */
    fun condition(condition: Condition): String = when (condition) {
        is Condition.While -> if (condition.state == CarState.PARKED) "only while you're parked" else "only while you're driving"
        is Condition.Between -> "only " + listOfNotNull(span(condition), daysOf(condition)).joinToString(" ")
        is Condition.Level -> {
            val side = if (condition.direction == Trigger.Direction.ABOVE) "above" else "below"
            "only if the ${signal(condition.signal)} is $side ${level(condition.signal, condition.level)}"
        }
    }

    /** [value] of the reading [id] with its unit: "20 %". */
    fun level(id: String, value: Double): String = number(value) + registry[id]?.unit?.let { " ${it.symbol}" }.orEmpty()

    private fun span(b: Condition.Between): String? = when {
        b.allDay -> null
        b.fromMinute == 0 -> "before ${time(b.untilMinute)}"
        b.untilMinute == Condition.Between.MIDNIGHT -> "between ${time(b.fromMinute)} and midnight"
        else -> "between ${time(b.fromMinute)} and ${time(b.untilMinute)}"
    }

    private fun daysOf(b: Condition.Between): String? =
        if (b.days.isEmpty()) null else if (b.passesMidnight) "starting ${days(b.days)}" else days(b.days)

    companion object {
        /** A minute of the day on the 24-hour clock: "08:05". [dev.quantumbagel.autobahn.vehicle.signals.Units] says it the person's way. */
        fun time(minuteOfDay: Int): String = "%02d:%02d".format(Locale.ROOT, minuteOfDay / 60, minuteOfDay % 60)

        /** "every day", "on weekdays", "on weekends", "on Monday and Friday". */
        fun days(days: List<Int>): String {
            val chosen = days.toSortedSet()
            return when {
                chosen.isEmpty() || chosen.size == 7 -> "every day"
                chosen == sortedSetOf(1, 2, 3, 4, 5) -> "on weekdays"
                chosen == sortedSetOf(6, 7) -> "on weekends"
                else -> {
                    val names = chosen.map { DayOfWeek.of(it).getDisplayName(TextStyle.FULL, Locale.ENGLISH) }
                    "on " + if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
                }
            }
        }

        /** Without the ".0" of a whole number. */
        fun number(value: Double): String = if (value == Math.rint(value)) value.toLong().toString() else value.toString()
    }
}
