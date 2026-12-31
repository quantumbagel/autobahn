// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Now, by the clock on the wall, which people and networks set, and by [upMs], which counts from the phone's start and which nobody can
 * set. [boot] tells one run of the phone from another; null when that isn't known.
 */
data class Moment(val wallMs: Long, val upMs: Long, val boot: String?, val zone: ZoneId) {
    val local: LocalDateTime get() = local(wallMs)

    fun local(wallMs: Long): LocalDateTime = Instant.ofEpochMilli(wallMs).atZone(zone).toLocalDateTime()

    /** A time that the clocks skip in spring comes as much later as they skip. One that comes twice in autumn is the first of the two. */
    fun wall(local: LocalDateTime): Long = local.atZone(zone).toInstant().toEpochMilli()
}

/** The end of a length of time. Setting the clock, or going to another time zone, makes it neither shorter nor longer. */
@Serializable
data class Deadline(val wallMs: Long, val upMs: Long, val boot: String? = null) {
    /** When that is by the wall clock as it is set now. After a restart only the wall clock can tell. */
    fun wall(now: Moment): Long = if (boot != null && boot == now.boot) now.wallMs + (upMs - now.upMs) else wallMs

    fun later(ms: Long) = copy(wallMs = wallMs + ms, upMs = upMs + ms)

    companion object {
        fun after(ms: Long, now: Moment) = Deadline(now.wallMs + ms, now.upMs + ms, now.boot)
    }
}

/** Times and lengths in words. English, as all of the assistant's own sentences are. */
object DayWords {
    fun clock(at: LocalDateTime, hour24: Boolean): String =
        at.format(DateTimeFormatter.ofPattern(if (hour24) "HH:mm" else "h:mm a", Locale.US))

    /** "at 5:00 PM", "tomorrow at 7:30 AM", "on Friday at 8:00 AM", "on March 3 at noon". Always says which half of the day. */
    fun at(at: LocalDateTime, now: LocalDateTime, hour24: Boolean): String {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
        val day = when {
            days == 0L -> ""
            days == 1L -> "tomorrow "
            days == -1L -> "yesterday "
            days in 2..6 -> "on ${name(at.dayOfWeek)} "
            else -> "on ${at.format(DateTimeFormatter.ofPattern(if (at.year == now.year) "MMMM d" else "MMMM d, yyyy", Locale.US))} "
        }
        return "${day}at ${clock(at, hour24)}"
    }

    fun name(day: DayOfWeek): String = day.getDisplayName(TextStyle.FULL, Locale.US)

    /** "every day", "every weekday", "every Monday and Friday". */
    fun days(days: List<Int>): String = when (days.sorted()) {
        emptyList<Int>(), (1..7).toList() -> "every day"
        (1..5).toList() -> "every weekday"
        listOf(6, 7) -> "every weekend day"
        else -> "every " + and(days.sorted().map { name(DayOfWeek.of(it)) })
    }

    fun and(parts: List<String>): String =
        if (parts.size < 2) parts.joinToString() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()

    /** "1 hour 30 minutes", "45 seconds". */
    fun length(ms: Long): String {
        val s = (ms + 500) / 1000
        val parts = listOf(s / 86_400 to "day", s / 3600 % 24 to "hour", s / 60 % 60 to "minute", s % 60 to "second")
            .filter { it.first > 0 }.map { (n, unit) -> if (n == 1L) "1 $unit" else "$n ${unit}s" }
        return parts.joinToString(" ").ifEmpty { "0 seconds" }
    }

    /** What is left, as exactly as somebody wants to hear it. */
    fun left(ms: Long): String = when {
        ms < 2 * MINUTE -> length((ms + 999) / 1000 * 1000)
        // Nobody says "7 minutes 59 seconds".
        ms < 10 * MINUTE -> length((ms + 5_000) / 10_000 * 10_000)
        else -> length((ms + MINUTE - 1) / MINUTE * MINUTE)
    }

    /** "10-minute", to stand before "timer". */
    fun lengthBefore(ms: Long): String = length(ms).let { if (it.count { c -> c == ' ' } == 1) it.removeSuffix("s").replace(' ', '-') else it }

    private const val MINUTE = 60_000L
}
