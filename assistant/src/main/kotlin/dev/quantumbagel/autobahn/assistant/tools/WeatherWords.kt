// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.Forecast
import dev.quantumbagel.autobahn.assistant.port.WeatherDay
import dev.quantumbagel.autobahn.assistant.port.WeatherHour
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToInt

/** What was asked about the weather. */
internal enum class WeatherTopic { GENERAL, RAIN, SNOW, CLOTHES, WIND, TEMPERATURE, WARNINGS }

/** The time that was asked about: [hours] of it, or whole [days] where it is more than one. [words] follow what is said: "tomorrow". */
internal class WeatherSpan(val words: String, val hours: List<WeatherHour>, val days: List<WeatherDay>) {
    val several: Boolean get() = days.size > 1
}

/** A forecast as an answer to what was asked: yes or no first, then from when. The numbers are the person's units. */
internal class WeatherWords(private val units: Units, private val forecast: Forecast) {
    private val now = Instant.ofEpochMilli(forecast.now.atMs).atZone(forecast.zone)
    private val today: LocalDate = now.toLocalDate()

    private fun hours(from: LocalDate, fromHour: Int, to: LocalDate, toHour: Int): List<WeatherHour> {
        val start = from.atTime(fromHour, 0).atZone(forecast.zone).toInstant().toEpochMilli()
        val end = to.atStartOfDay(forecast.zone).plusHours(toHour.toLong()).toInstant().toEpochMilli()
        return forecast.hours.filter { it.atMs in start until end }
    }

    private fun day(date: LocalDate, words: String): WeatherSpan? = forecast.days.firstOrNull { it.date == date && date >= today }
        ?.let { WeatherSpan(words, hours(date, if (date == today) 0 else 6, date, 24), listOf(it)) }

    /** One day, today or later. Null as in [span]. */
    fun on(date: LocalDate): WeatherSpan? = when (date) {
        today -> span("today")
        today.plusDays(1) -> span("tomorrow")
        else -> day(date, "on ${DayWords.name(date.dayOfWeek)}")
    }

    /** Null for a day that the forecast doesn't reach. */
    fun span(whenWords: String): WeatherSpan? = when (whenWords) {
        "now", "today" -> day(today, "today")
        // After midnight it is still that night.
        "tonight" -> if (now.hour < NIGHT_ENDS) WeatherSpan("tonight", hours(today, 0, today, NIGHT_ENDS), emptyList())
        else WeatherSpan("tonight", hours(today, EVENING, today.plusDays(1), NIGHT_ENDS), emptyList())

        "tomorrow" -> day(today.plusDays(1), "tomorrow")
        "weekend" -> {
            val days = forecast.days.filter { it.date.dayOfWeek in WEEKEND }.take(if (today.dayOfWeek == DayOfWeek.SUNDAY) 1 else 2)
            WeatherSpan("this weekend", emptyList(), days).takeIf { days.isNotEmpty() }
        }

        "week" -> WeatherSpan("this week", emptyList(), forecast.days.take(7))
        else -> DayOfWeek.entries.firstOrNull { it.name.lowercase() == whenWords }?.let { d ->
            forecast.days.firstOrNull { it.date.dayOfWeek == d }?.let { day(it.date, if (it.date == today) "today" else "on ${DayWords.name(d)}") }
        }
    }?.takeIf { it.hours.isNotEmpty() || it.days.isNotEmpty() }

    /** [where] follows a statement: " in Columbus, Ohio", or nothing for here. */
    fun answer(topic: WeatherTopic, span: WeatherSpan, where: String): String = when (topic) {
        WeatherTopic.RAIN -> falls(span, where, snow = false)
        WeatherTopic.SNOW -> falls(span, where, snow = true)
        WeatherTopic.CLOTHES -> clothes(span, where)
        WeatherTopic.WIND -> wind(span, where)
        WeatherTopic.TEMPERATURE -> if (span.several) days(span, where, sky = false) else temperature(span, where) + "."
        WeatherTopic.GENERAL, WeatherTopic.WARNINGS -> general(span, where)
    }

    /** In few words, for a second place in the same answer: "10°, rain from about 9 PM". */
    fun brief(span: WeatherSpan): String =
        (if (span.words == "today") "${degrees(forecast.now.temperature)} now" else lowHigh(span)) + (later(span)?.let { ", $it" } ?: ", dry")

    private fun falls(span: WeatherSpan, where: String, snow: Boolean): String {
        val noun = if (snow) "snow" else "rain"
        fun counts(code: Int) = if (snow) frozen(code) else true
        if (span.several) {
            val wet = span.days.filter { wet(it) && counts(it.code) }
            if (wet.isEmpty()) return span.days.maxOf { it.rainChance ?: 0 }.let { most ->
                if (most >= MAYBE && !snow) "Probably not$where: at most $most % on any day." else "No, no $noun$where ${span.words}."
            }
            return "Yes$where, ${wet.joinToString(" and ") { "on ${DayWords.name(it.date.dayOfWeek)}" }}."
        }
        val hours = span.hours
        val first = hours.indexOfFirst { wet(it) && counts(it.code) }
        val falling = span.words == "today" && forecast.now.let { (it.rainMm > 0 || it.code in WET) && counts(it.code) }
        if (falling) {
            val dry = hours.firstOrNull { it.atMs > forecast.now.atMs && !wet(it) }
            return "Yes, it's ${verb(forecast.now.code)}$where now" + (dry?.let { ", until about ${clock(it.atMs)}." } ?: ", and it doesn't stop today.")
        }
        if (first < 0) {
            val most = hours.maxOfOrNull { it.rainChance ?: 0 } ?: 0
            return if (!snow && most >= MAYBE) "Probably not$where ${span.words}: at most $most %." else "No, no $noun$where ${span.words}."
        }
        val from = hours[first]
        val what = if (!snow && frozen(from.code)) "Yes, snow" else "Yes"
        val chance = from.rainChance?.takeIf { it < SURE }?.let { ", probably" }.orEmpty()
        return if (first == 0 && span.words != "today") "$what$where ${span.words}$chance." else "$what$chance, from about ${clock(from.atMs)}$where."
    }

    private fun clothes(span: WeatherSpan, where: String): String {
        val low = span.hours.minOfOrNull { it.feelsLike } ?: span.days.minOf { it.low }
        val high = span.hours.maxOfOrNull { it.feelsLike } ?: span.days.maxOf { it.high }
        val feels = if (degrees(low) == degrees(high)) "it feels like ${degrees(low)}" else "it feels like ${degrees(low)} to ${degrees(high)}"
        val wear = when {
            low < 2 -> "Yes, a warm coat"
            low < 10 -> "Yes, a warm jacket"
            low < 17 -> "A light jacket is a good idea"
            else -> "No, you won't need a jacket"
        }
        val wet = later(span)?.let { " Expect $it." }.orEmpty()
        return "$wear: $feels$where ${span.words}.$wet"
    }

    private fun wind(span: WeatherSpan, where: String): String {
        val gust = (span.hours.maxOfOrNull { it.gustKmh } ?: span.days.maxOf { it.gustKmh })
        val steady = span.hours.maxOfOrNull { it.windKmh }
        fun speed(kmh: Double) = "${units.number(kmh, SignalUnit.KM_PER_H)} ${units.symbol(SignalUnit.KM_PER_H)}"
        val strength = when {
            gust >= 75 -> "Yes, very windy"
            gust >= 50 -> "Yes, windy"
            gust >= 30 -> "A little"
            else -> "No, not much wind"
        }
        return "$strength$where ${span.words}: ${steady?.let { "up to ${speed(it)}, " }.orEmpty()}gusts up to ${speed(gust)}."
    }

    private fun temperature(span: WeatherSpan, where: String): String =
        if (span.words == "today") "It's ${degrees(forecast.now.temperature)}$where now, and between ${lowHigh(span, " and ")} today"
        else "${span.words.replaceFirstChar { it.uppercase() }}$where ${lowHigh(span)}"

    private fun general(span: WeatherSpan, where: String): String {
        if (span.several) return days(span, where, sky = true)
        val rain = later(span)
        if (span.words != "today") return "${temperature(span, where)}, ${rain ?: sky(span).lowercase()}."
        return "It's ${degrees(forecast.now.temperature)} and ${sky(forecast.now.code).lowercase()}$where. Today ${lowHigh(span)}${rain?.let { ", with $it" } ?: ", and it stays dry"}."
    }

    private fun days(span: WeatherSpan, where: String, sky: Boolean): String {
        if (span.days.size <= 2) return span.days.joinToString(" ") { d ->
            "${DayWords.name(d.date.dayOfWeek)}${where.takeIf { d == span.days.first() }.orEmpty()} ${degrees(d.low)} to ${degrees(d.high)}${if (sky) ", ${sky(d.code).lowercase()}" else ""}."
        }
        val wet = span.days.filter(::wet).map { if (it.date == today) "today" else "on ${DayWords.name(it.date.dayOfWeek)}" }
        val rain = if (!sky) "" else if (wet.isEmpty()) " It stays dry." else " Rain or snow ${wet.joinToString(" and ")}."
        return "${span.words.replaceFirstChar { it.uppercase() }}$where ${lowHigh(span)}.$rain"
    }

    /** "rain from about 9 PM"; null when it stays dry. */
    private fun later(span: WeatherSpan): String? {
        val at = span.hours.indexOfFirst(::wet)
        if (at < 0) return span.days.singleOrNull()?.takeIf { span.hours.isEmpty() && wet(it) }?.let { noun(it.code) } ?: if (span.several && span.days.any(::wet)) "rain" else null
        val hour = span.hours[at]
        return if (at == 0) noun(hour.code) else "${noun(hour.code)} from about ${clock(hour.atMs)}"
    }

    /** "Winter Storm Warning until Tuesday 6 PM". */
    fun warning(w: WeatherWarning): String = w.event + when {
        w.fromMs != null && w.fromMs > forecast.now.atMs + HOUR_MS -> " from ${moment(w.fromMs)}"
        else -> ""
    } + w.untilMs?.let { " until ${moment(it)}" }.orEmpty()

    private fun moment(ms: Long): String {
        val at = Instant.ofEpochMilli(ms).atZone(forecast.zone)
        return when (at.toLocalDate()) {
            today -> clock(ms)
            today.plusDays(1) -> "tomorrow at ${clock(ms)}"
            else -> "${DayWords.name(at.dayOfWeek)} at ${clock(ms)}"
        }
    }

    /** On the hour as people say it: "9 PM". */
    fun clock(ms: Long): String {
        val at = Instant.ofEpochMilli(ms).atZone(forecast.zone)
        val said = units.time(at.hour * 60 + at.minute)
        return if (units.hour24 || at.minute != 0) said else said.replaceFirst(":00", "")
    }

    fun degrees(celsius: Double): String =
        "${units.convert(celsius, SignalUnit.CELSIUS).roundToInt()}${if (units.system == UnitSystem.FREEDOM) units.symbol(SignalUnit.CELSIUS) else "\u00b0"}"

    fun lowHigh(span: WeatherSpan, between: String = " to "): String {
        val low = span.days.minOfOrNull { it.low } ?: span.hours.minOf { it.temperature }
        val high = span.days.maxOfOrNull { it.high } ?: span.hours.maxOf { it.temperature }
        return "${degrees(low)}$between${degrees(high)}"
    }

    private fun sky(span: WeatherSpan) = sky(span.days.singleOrNull()?.code ?: span.hours.groupingBy { it.code }.eachCount().maxBy { it.value }.key)

    companion object {
        private const val EVENING = 18
        private const val NIGHT_ENDS = 6
        private const val HOUR_MS = 3_600_000L

        /** In percent: from here on it is likely, sure, or at least worth a word. */
        private const val LIKELY = 50
        private const val SURE = 70
        private const val MAYBE = 20
        private val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

        /** The WMO's codes for what falls. */
        private val WET = (51..67) + (71..77) + (80..86) + (95..99)

        fun wet(h: WeatherHour): Boolean = (h.rainChance ?: if (h.rainMm >= 0.1) 100 else 0) >= LIKELY

        fun wet(d: WeatherDay): Boolean = (d.rainChance ?: if (d.rainMm >= 0.5) 100 else 0) >= LIKELY

        private fun frozen(code: Int) = code in 71..77 || code == 85 || code == 86

        private fun noun(code: Int): String = when {
            code >= 95 -> "thunderstorms"
            frozen(code) -> "snow"
            code in setOf(56, 57, 66, 67) -> "freezing rain"
            else -> "rain"
        }

        private fun verb(code: Int) = if (frozen(code)) "snowing" else "raining"

        fun sky(code: Int): String = when (code) {
            0 -> "Clear"
            1 -> "Mostly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            56, 57, 66, 67 -> "Freezing rain"
            61 -> "Light rain"
            63 -> "Rain"
            65 -> "Heavy rain"
            71 -> "Light snow"
            73, 77 -> "Snow"
            75 -> "Heavy snow"
            80, 81 -> "Rain showers"
            82 -> "Heavy showers"
            85, 86 -> "Snow showers"
            95, 97 -> "Thunderstorms"
            96, 99 -> "Thunderstorms with hail"
            else -> "Mixed"
        }
    }
}
