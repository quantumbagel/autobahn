// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.day.DayWords
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The days of a calendar as they come in a call and as a person is told them, seen from [now] where the person is. */
internal class CalendarWords(private val now: ZonedDateTime, private val hour24: Boolean) {
    val today: LocalDate = now.toLocalDate()

    /** [first] to [last], both included. [name] follows a noun: "on Friday", "this weekend". */
    class Days(val first: LocalDate, val last: LocalDate, val name: String)

    /** "today", "tomorrow", a weekday (the next one, today included) or a date. Null for anything else. */
    fun day(text: String): LocalDate? = when (val t = text.trim().lowercase(Locale.ROOT)) {
        "today", "tonight" -> today
        "tomorrow" -> today.plusDays(1)
        "yesterday" -> today.minusDays(1)
        else -> weekday(t)?.let { today.plusDays(((it.value - today.dayOfWeek.value + 7) % 7).toLong()) }
            ?: runCatching { LocalDate.parse(t) }.getOrNull()
    }

    /** [day], or several at once: "weekend", "week". */
    fun days(text: String): Days? = when (text.trim().lowercase(Locale.ROOT)) {
        "week" -> Days(today, today.plusDays(6), "in the next 7 days")
        "weekend" -> {
            val saturday = if (today.dayOfWeek == DayOfWeek.SUNDAY) today.minusDays(1) else day("saturday")!!
            Days(saturday, saturday.plusDays(1), "this weekend")
        }

        else -> day(text)?.let { Days(it, it, say(it)) }
    }

    /** "today", "tomorrow", "on Friday", "on Friday, January 8". */
    fun say(day: LocalDate): String {
        val away = ChronoUnit.DAYS.between(today, day)
        val name = DayWords.name(day.dayOfWeek)
        return when {
            away == 0L -> "today"
            away == 1L -> "tomorrow"
            away == -1L -> "yesterday"
            away in 2..6 -> "on $name"
            else -> "on $name, " + DateTimeFormatter.ofPattern(if (day.year == today.year) "MMMM d" else "MMMM d, yyyy", Locale.ENGLISH).format(day)
        }
    }

    fun time(at: LocalDateTime): String = DayWords.clock(at, hour24)

    /** "3:00 to 4:00 PM", "11:00 AM to 12:00 PM". A later day is named. */
    fun span(from: LocalDateTime, to: LocalDateTime): String {
        val start = time(from)
        val end = time(to) + if (to.toLocalDate() == from.toLocalDate() || to == from.toLocalDate().plusDays(1).atStartOfDay()) "" else " ${say(to.toLocalDate())}"
        val half = start.takeLast(3)
        return if (half in HALVES && end.endsWith(half)) "${start.removeSuffix(half)} to $end" else "$start to $end"
    }

    companion object {
        private val HALVES = setOf(" AM", " PM")

        private fun weekday(text: String): DayOfWeek? =
            DayOfWeek.entries.firstOrNull { text.length >= 3 && it.name.lowercase(Locale.ROOT).startsWith(text) }

        /** "15:00", "9:30", "15". */
        fun clock(text: String?): LocalTime? = text?.trim()?.let { t ->
            runCatching { LocalTime.parse(if (':' in t) t.padStart(5, '0') else "${t.padStart(2, '0')}:00") }.getOrNull()
        }
    }
}
