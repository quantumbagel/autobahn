// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Times and lengths in words. English, as all of the assistant's own sentences are. */
internal object DayWords {
    fun clock(at: LocalDateTime, hour24: Boolean): String =
        at.format(DateTimeFormatter.ofPattern(if (hour24) "HH:mm" else "h:mm a", Locale.US))

    fun name(day: DayOfWeek): String = day.getDisplayName(TextStyle.FULL, Locale.US)

    /** "every day", "every weekday", "every Monday and Friday". */
    fun days(days: List<DayOfWeek>): String = when (days.map { it.value }.sorted()) {
        (1..7).toList() -> "every day"
        (1..5).toList() -> "every weekday"
        listOf(6, 7) -> "every weekend day"
        else -> days.sorted().map(::name).let { all -> "every " + (listOfNotNull(all.dropLast(1).joinToString(", ").ifEmpty { null }) + all.last()).joinToString(" and ") }
    }

    /** "1 hour 30 minutes", "45 seconds". */
    fun length(seconds: Long): String = listOf(seconds / 3600 to "hour", seconds / 60 % 60 to "minute", seconds % 60 to "second")
        .filter { it.first > 0 }.joinToString(" ") { (n, unit) -> if (n == 1L) "1 $unit" else "$n ${unit}s" }
}
