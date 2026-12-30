// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.web

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The dates pages and search services write, and how old something is. */
object WebTimes {
    private val LONG = DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH)
    private val SHORT = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)

    /** "+0100" for "+01:00". */
    private val OFFSET = Regex("([+-]\\d{2})(\\d{2})$")
    private const val LONGEST = 40
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    /** Without an offset it is taken as UTC, and a day alone as its beginning. Null for anything else. */
    fun parse(text: String?): Long? {
        val t = text?.trim()?.takeIf { it.length in 8..LONGEST } ?: return null
        fun day(format: DateTimeFormatter) = LocalDate.parse(t, format).atStartOfDay().toInstant(ZoneOffset.UTC)
        val ways = listOf<() -> Instant>(
            { OffsetDateTime.parse(t.replace(' ', 'T').replace(OFFSET, "$1:$2")).toInstant() },
            { LocalDateTime.parse(t.replace(' ', 'T')).toInstant(ZoneOffset.UTC) },
            { day(DateTimeFormatter.ISO_LOCAL_DATE) },
            { OffsetDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() },
            { day(LONG) },
            { day(SHORT) },
        )
        return ways.firstNotNullOfOrNull { runCatching(it).getOrNull() }?.toEpochMilli()
    }

    private const val MONTH = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private val MONTHS = "jan feb mar apr may jun jul aug sep oct nov dec".split(' ')
    private val MONTH_FIRST = Regex("(?<!\\p{L})($MONTH)\\.? (\\d{1,2})(?!\\d)(?:st|nd|rd|th)?(?:,? (20\\d\\d))?", RegexOption.IGNORE_CASE)
    private val DAY_FIRST = Regex("(?<!\\d)(\\d{1,2})(?:\\.|st|nd|rd|th)? ($MONTH)(?!\\p{L})\\.?(?:,? (20\\d\\d))?", RegexOption.IGNORE_CASE)

    /**
     * The one day that [words] name, as "Dec. 24" or "24 December 2026"; null for several or none. One without a year is the last such day
     * before [written], and none at all without that.
     */
    fun day(words: String, written: LocalDate?): LocalDate? = (MONTH_FIRST.findAll(words).map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) } +
            DAY_FIRST.findAll(words).map { Triple(it.groupValues[2], it.groupValues[1], it.groupValues[3]) }).mapNotNull { (month, day, year) ->
        fun date(y: Int) = runCatching { LocalDate.of(y, MONTHS.indexOf(month.take(3).lowercase()) + 1, day.toInt()) }.getOrNull()
        when {
            year.isNotEmpty() -> date(year.toInt())
            written == null -> null
            else -> date(written.year)?.let { if (it.isAfter(written.plusDays(1))) date(written.year - 1) else it }
        }
    }.distinct().singleOrNull()

    /** A date in the future says nothing about age: a clock is wrong, or it is the date of the event. */
    fun Long.known(nowMs: Long): Long? = takeIf { it in 1..nowMs + DAY }

    /** To the minute, in UTC. */
    fun written(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.MINUTES).toString()

    /** "20 minutes", "3 hours", "2 days", "5 months". */
    fun age(ms: Long, nowMs: Long): String {
        val old = (nowMs - ms).coerceAtLeast(0)
        fun of(count: Long, unit: String) = if (count == 1L) "1 $unit" else "$count ${unit}s"
        return when {
            old < HOUR -> of((old / MINUTE).coerceAtLeast(1), "minute")
            old < 2 * DAY -> of(old / HOUR, "hour")
            old < 60 * DAY -> of(old / DAY, "day")
            old < 730 * DAY -> of(old / (30 * DAY), "month")
            else -> of(old / (365 * DAY), "year")
        }
    }
}
