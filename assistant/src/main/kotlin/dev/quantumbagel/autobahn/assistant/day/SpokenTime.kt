// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** When something is wanted, as somebody said it. */
sealed interface SpokenWhen {
    data class In(val ms: Long) : SpokenWhen

    data class At(val at: LocalDateTime) : SpokenWhen

    /** [days]: 1 Monday to 7 Sunday, empty for all. */
    data class Every(val time: LocalTime, val days: List<Int>) : SpokenWhen

    data class On(val event: DayEvent, val always: Boolean) : SpokenWhen

    /** Understood, but it is over: "this morning" in the evening. */
    data object Past : SpokenWhen
}

/**
 * Times and lengths of time in plain English, read by code. What doesn't fit whole is not understood: nothing here guesses at a part of
 * it. An hour that could be in either half of the day is the next one that comes, or the one by day if it repeats, and whoever uses it says which.
 * People are woken in the morning: at seven is then the next seven in the morning.
 */
object SpokenTime {
    private val SMALL = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen",
        "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { (n, w) -> w to n }
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)

    /** Lower case, numbers in digits, no punctuation but the colon of a time and the point of a fraction. */
    fun plain(text: String): String {
        val t = text.lowercase().replace('\u2019', '\'')
            .replace(Regex("\\b([ap])\\.? ?m\\b\\.?"), "$1m").replace(Regex("(\\d)([ap]m)\\b"), "$1 $2")
            .replace("\u00bd", " 1/2").replace("\u00bc", " 1/4").replace("\u00be", " 3/4")
            .replace(Regex("(\\d)[.](\\d{2}) (am|pm)\\b"), "$1:$2 $3")
            .replace(Regex("(\\d),(\\d)"), "$1.$2")
            .replace(Regex("(?<!\\d)[.:]|[.:](?!\\d)|[^\\p{L}\\p{N}'.:/ ]"), " ")
        val out = ArrayList<String>()
        // The last word was one for tens, which still waits for its ones: "twenty five" is one number, "seven thirty" is two.
        var tens = false
        for (w in t.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val small = SMALL[w]
            val ones = tens && small != null && small in 1..9
            tens = w in TENS
            when {
                ones -> out[out.lastIndex] = (out.last().toInt() + small).toString()
                small != null -> out += small.toString()
                tens -> out += TENS.getValue(w).toString()
                w == "oh" && out.lastOrNull()?.toIntOrNull() != null -> out += "0"
                else -> out += w
            }
        }
        return out.joinToString(" ").replace(Regex("(\\d) 0 (\\d)\\b"), "$1:0$2")
    }

    // ---- lengths

    private const val AMOUNT = "(?:\\d+(?:\\.\\d+)?(?: and a half| and a quarter| 1/2| 1/4| 3/4)?|1/2(?: an?)?|half an?|a half|(?:a |1 )?quarter(?: of an?)?|3 quarters of an|" +
            "a couple(?: of)?|an?)"
    private const val UNIT = "(?:seconds?|secs?|s|minutes?|mins?|min|hours?|hrs?|h|days?|weeks?)"
    private const val PIECE = "$AMOUNT ?$UNIT(?: and a half| and a quarter)?"

    /** A whole length of time, for the commands that hold one. Matches only text from [plain]. */
    const val LENGTH: String = "(?:$PIECE(?: (?:and )?$PIECE)*(?: (?:and )?\\d{1,2})?)"
    private val WHOLE = Regex(LENGTH)
    private val ONE = Regex("($AMOUNT) ?($UNIT)( and a half| and a quarter)?")

    /** [text] as a length in milliseconds. */
    fun length(text: String): Long? {
        val t = plain(text)
        if (!WHOLE.matches(t)) return null
        var ms = 0.0
        var unit = 0L
        var end = 0
        for (m in ONE.findAll(t)) {
            val (amount, of, more) = m.destructured
            val next = unitMs(of)
            // "ten minutes and an hour" is said by nobody.
            if (unit != 0L && next >= unit) return null
            unit = next
            ms += (amount(amount) ?: return null) * unit + fraction(more.trim()) * unit
            end = m.range.last + 1
        }
        // "an hour twenty"
        val rest = t.substring(end).trim().removePrefix("and ").trim()
        if (rest.isNotEmpty()) ms += (rest.toIntOrNull() ?: return null) * when (unit) {
            unitMs("hour") -> unitMs("minute")
            unitMs("minute") -> unitMs("second")
            else -> return null
        }
        return ms.toLong().takeIf { it > 0 && ms < MOST }
    }

    private fun unitMs(unit: String): Long = when (unit.first()) {
        's' -> 1_000L
        'm' -> 60_000L
        'h' -> 3_600_000L
        'd' -> 86_400_000L
        else -> 604_800_000L
    }

    private fun fraction(words: String): Double = when {
        words.isEmpty() -> 0.0
        "1/4" in words || "quarter" in words && "3" !in words -> 0.25
        "3/4" in words || "quarter" in words -> 0.75
        else -> 0.5
    }

    private fun amount(words: String): Double? {
        val number = Regex("(\\d+(?:\\.\\d+)?)(?: (.+))?").matchEntire(words)
        return when {
            words == "a" || words == "an" -> 1.0
            words.startsWith("a couple") -> 2.0
            words.startsWith("3 quarters") -> 0.75
            words == "1 quarter" || words == "1 quarter of an" -> 0.25
            number != null -> (number.groupValues[1].toDoubleOrNull() ?: return null) + fraction(number.groupValues[2])
            else -> fraction(words)
        }
    }

    // ---- moments

    private enum class Part(val usual: LocalTime) {
        MORNING(LocalTime.of(8, 0)), AFTERNOON(LocalTime.of(15, 0)), EVENING(LocalTime.of(18, 0)), NIGHT(LocalTime.of(20, 0))
    }

    private const val DAY_NAMES = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private val EVERY = Regex(
        "\\b(?:(?:every|each) (?:single )?(weekday|working day|day|weekend|morning|afternoon|evening|night|(?:$DAY_NAMES)(?:(?: and)? (?:$DAY_NAMES))*)|" +
                "on (weekdays|weekends|(?:(?:$DAY_NAMES)s(?: and)? ?)+)|(daily))\\b",
    )
    private val DAY = Regex("\\b(?:(the day after tomorrow)|(tomorrow)|(today)|(?:(?:on|this|next) )?($DAY_NAMES))\\b")
    private val PART = Regex("\\b(?:(?:in the |this )?(morning|afternoon|evening)|(tonight|at night|this night))\\b")
    private val TIME = Regex(
        "\\b(?:(noon|midday|midnight)|(half|quarter|\\d{1,2}(?: minutes)?) (past|after|to) (\\d{1,2}|noon|midnight)(?: (am|pm)| (o'clock))?|" +
                "(\\d{1,2})(?:[: ](\\d{2}))?(?: (am|pm)| (o'clock))?)\\b",
    )
    private val FILLER = Regex("(?:at|on|by|the|in|around|about|every|for|and| )*")
    private val IN = Regex("(?:in|after) (.+?)(?: (?:from now|time))?|(.+) from now")

    private const val I = "(?:i|we|i've|we've)"
    private val EVENTS = listOf(
        DayEvent.PARKED to "$I(?: next)?(?: have)? (?:park|parked|stop|stopped)(?: the car)?|(?:the car|it) is parked|i'm parked|parking",
        DayEvent.GOT_IN to "$I(?: next)?(?: have)? (?:get|got|am|are|sit)(?: back)?(?: down)? in(?:to|side)?(?: (?:the|my) (?:car|truck|van))?|" +
                "i'm(?: back)? in the car|the car (?:connects|is connected|connected)",
        DayEvent.STARTED_DRIVING to "$I(?: next)?(?: have)? (?:start|started|begin)(?: driving| to drive| the drive)|$I (?:drive|set) off|$I leave the parking (?:lot|spot)",
        DayEvent.TRIP_ENDED to "$I(?: next)?(?: have)? (?:get|got) out(?: of (?:the|my) (?:car|truck|van))?|$I leave (?:the|my) car|(?:the|this|my) (?:trip|drive) (?:ends|is over|is done)|" +
                "the car (?:disconnects|is disconnected)",
    ).map { (event, words) -> event to Regex(words) }
    private val WHEN = Regex("(when|once|as soon as|after|the next time|next time|whenever|every time|each time) (.+)")

    /** The words a time can begin with where it follows something else: "to call Sam **at** five". */
    val STARTS: Set<String> = setOf(
        "at", "in", "on", "by", "after", "tomorrow", "today", "tonight", "this", "next", "every", "each", "daily", "when", "whenever", "once", "as",
        "the", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "noon", "midnight",
    )

    /** [text] as a moment, a repeating one or an event of the car, seen from [now]. [waking]: it is when somebody wants to get up. */
    fun moment(text: String, now: LocalDateTime, waking: Boolean = false): SpokenWhen? {
        val t = plain(text)
        WHEN.matchEntire(t)?.let { m ->
            val event = EVENTS.firstOrNull { it.second.matches(m.groupValues[2]) }?.first
            if (event != null) return SpokenWhen.On(event, always = m.groupValues[1] in setOf("whenever", "every time", "each time"))
        }
        IN.matchEntire(t)?.let { m -> length(m.groupValues[1].ifEmpty { m.groupValues[2] })?.let { return SpokenWhen.In(it) } }

        var rest = t
        fun take(pattern: Regex): MatchResult? = pattern.find(rest)?.also { rest = rest.removeRange(it.range).replace(Regex(" +"), " ").trim() }
        val every = take(EVERY)
        val day = take(DAY)
        // Before the time of day, or "8 in the evening" would leave "8 in".
        val partWord = take(PART) ?: every?.groupValues?.get(1)?.takeIf { it in setOf("morning", "afternoon", "evening", "night") }?.let { Regex(".+").find(it) }
        val part = partWord?.value?.let { w ->
            when {
                "morning" in w -> Part.MORNING
                "afternoon" in w -> Part.AFTERNOON
                "evening" in w -> Part.EVENING
                else -> Part.NIGHT
            }
        }
        val time = take(TIME)
        if (!FILLER.matches(rest) || every == null && day == null && part == null && time == null) return null
        // "five" by itself is no time of day.
        if (time != null && t == time.value && time.groupValues[7].isNotEmpty() && time.groupValues.drop(8).all { it.isEmpty() }) return null
        val hours = (if (time == null) listOf(part?.usual ?: MORNING_AT) else hours(time, part) ?: return null)
            .let { all -> all.filter { waking && it.hour in WAKING }.ifEmpty { all } }

        if (every != null) {
            if (day != null) return null
            // "Every weekday at eight" is about people's days, not about the hour it is said in: eight in the morning, five in the afternoon.
            val at = hours.firstOrNull { it.hour in 6..17 } ?: hours.first()
            return SpokenWhen.Every(at, days(every.value))
        }
        if (day != null) {
            val on = date(day, now.toLocalDate()).let { d -> hours.map { night(d.atTime(it), part) } }
            // "Friday at eight" on a Friday at nine is a week from now.
            return first(on + if (day.groupValues[4].isEmpty()) emptyList() else on.map { it.plusDays(7) }, now)
        }
        val here = hours.map { night(now.toLocalDate().atTime(it), part) }
        val today = partWord?.value?.let { it.startsWith("this") || it == "tonight" } == true
        return first(here + if (today) emptyList() else here.map { it.plusDays(1) }, now)
    }

    private fun first(at: List<LocalDateTime>, now: LocalDateTime): SpokenWhen =
        at.filter { it.isAfter(now) }.minOrNull()?.let(SpokenWhen::At) ?: SpokenWhen.Past

    /** "one at night" is after midnight, which is the next day by the calendar. */
    private fun night(at: LocalDateTime, part: Part?) = if (part == Part.NIGHT && at.hour < 5) at.plusDays(1) else at

    private fun date(day: MatchResult, today: LocalDate): LocalDate = when {
        day.groupValues[1].isNotEmpty() -> today.plusDays(2)
        day.groupValues[2].isNotEmpty() -> today.plusDays(1)
        day.groupValues[3].isNotEmpty() -> today
        else -> DayOfWeek.valueOf(day.groupValues[4].uppercase()).let { d ->
            // On a Friday, "Friday" can still be today.
            today.with(if (day.value.startsWith("next")) TemporalAdjusters.next(d) else TemporalAdjusters.nextOrSame(d))
        }
    }

    private fun days(every: String): List<Int> = when {
        "weekday" in every || "working day" in every -> (1..5).toList()
        "weekend" in every -> listOf(6, 7)
        else -> DayOfWeek.entries.filter { it.name.lowercase() in every }.map { it.value }
    }

    /** The times of day [time] can mean: one, or one in each half of the day. */
    private fun hours(time: MatchResult, part: Part?): List<LocalTime>? {
        val g = time.groupValues
        if (g[1].isNotEmpty()) return listOf(if (g[1] == "midnight") LocalTime.MIDNIGHT else LocalTime.NOON)
        val shift = when {
            g[2].isEmpty() -> 0
            else -> (if (g[2] == "half") 30 else if (g[2] == "quarter") 15 else g[2].substringBefore(' ').toInt()).let { if (g[3] == "to") -it else it }
        }
        if (g[4] == "noon" || g[4] == "midnight") {
            return listOf((if (g[4] == "noon") LocalTime.NOON else LocalTime.MIDNIGHT).plusMinutes(shift.toLong()))
        }
        val written = g[4].ifEmpty { g[7] }
        val hour = written.toInt()
        val minute = g[8].ifEmpty { "0" }.toInt()
        val half = g[5].ifEmpty { g[9] }
        if (hour > 23 || minute > 59 || kotlin.math.abs(shift) > 59) return null
        fun at(h: Int) = LocalTime.of(h % 24, minute).plusMinutes(shift.toLong())
        // 17:30, 07:30 and 0:15 say it themselves.
        if (hour == 0 || hour > 12 || written.length == 2 && written.startsWith("0")) return if (half.isEmpty()) listOf(at(hour)) else null
        val morning = at(hour % 12)
        val afternoon = at(hour % 12 + 12)
        return when {
            half == "am" -> listOf(morning)
            half == "pm" -> listOf(afternoon)
            part == Part.MORNING -> listOf(morning)
            part == Part.AFTERNOON || part == Part.EVENING -> listOf(afternoon)
            part == Part.NIGHT -> listOf(if (hour == 12 || hour < 5) morning else afternoon)
            else -> listOf(morning, afternoon)
        }
    }

    private val MORNING_AT = LocalTime.of(9, 0)

    /** From four on. Before that, and at noon, it is a nap, and the next one that comes. */
    private val WAKING = 4..11

    /** Longer than anything here may be, and far from what a number can hold. */
    private const val MOST = 1e13
}
