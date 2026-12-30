// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import java.time.DayOfWeek

/**
 * Reads the plain part of OpenStreetMap's [opening_hours](https://wiki.openstreetmap.org/wiki/Key:opening_hours/specification): days and times,
 * `24/7`, `off`. Months, weeks, sunrise, "every second Tuesday" and words in quotes are more than a week can say. Then nothing is known, rather
 * than nearly the right thing. Holidays are left out, as everywhere here.
 */
internal object OsmHours {
    fun read(text: String?): WeeklyHours? = text?.takeIf { it.length <= MOST }?.let { t ->
        runCatching { week(t.trim()) }.getOrNull()
    }

    private fun week(text: String): WeeklyHours? {
        if (text == "24/7") return WeeklyHours(DayOfWeek.entries.associateWith { DayHours.Open(listOf(OpenInterval(0, DAY))) })
        val days = HashMap<DayOfWeek, List<OpenInterval>>()
        // A comma before a day begins a rule too: "Mo-Fr 08:00-18:00, Sa 09:00-14:00".
        for (rule in text.split(';').flatMap { it.split(NEXT_DAY) }.map { it.trim() }.filter { it.isNotEmpty() }) {
            val (on, at) = RULE.matchEntire(rule)?.destructured ?: return null
            val which = if (on.isBlank()) DayOfWeek.entries.toList() else days(on) ?: return null
            val hours = when (at.trim()) {
                "off", "closed" -> emptyList()
                "24/7" -> listOf(OpenInterval(0, DAY))
                else -> at.split(',').map { span(it.trim()) ?: return null }
            }
            // A later rule takes the place of an earlier one for its days.
            which.forEach { days[it] = hours }
        }
        if (days.isEmpty()) return null
        return WeeklyHours(DayOfWeek.entries.associateWith { d -> days[d]?.takeIf { it.isNotEmpty() }?.let { DayHours.Open(it.sortedBy { i -> i.opensMin }) } ?: DayHours.Closed })
    }

    /** "Mo-We,Fr,PH": the days, without the holidays. Null for anything else. */
    private fun days(text: String): List<DayOfWeek>? = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.flatMap { part ->
        if (part == "PH" || part == "SH") return@flatMap emptyList()
        val ends = part.split('-').map { NAMES.indexOf(it.trim()) }
        if (ends.any { it < 0 } || ends.size > 2) return null
        val from = ends.first()
        val to = ends.last()
        (0..(to - from).mod(7)).map { DayOfWeek.of((from + it) % 7 + 1) }
    }

    private fun span(text: String): OpenInterval? {
        val (h1, m1, h2, m2) = SPAN.matchEntire(text)?.destructured ?: return null
        if (m1.toInt() > 59 || m2.toInt() > 59) return null
        val from = h1.toInt() * 60 + m1.toInt()
        val to = h2.toInt() * 60 + m2.toInt()
        return OpenInterval(from, if (to <= from) to + DAY else to)
    }

    private const val MOST = 300
    private const val DAY = 1_440
    private val NAMES = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
    private const val ONE = "(?:Mo|Tu|We|Th|Fr|Sa|Su|PH|SH)"
    private val NEXT_DAY = Regex("(?<=\\d|off|closed)\\s*,\\s*(?=$ONE(?:\\s*[-,]\\s*$ONE)*\\s+(?:\\d|off|closed))")
    private val RULE = Regex("((?:$ONE\\s*[-,]?\\s*)*)((?:\\d|off|closed).*)")
    private val SPAN = Regex("(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})")
}
