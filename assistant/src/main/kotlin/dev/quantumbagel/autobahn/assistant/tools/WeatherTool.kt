// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.Forecast
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.port.WeatherDay
import dev.quantumbagel.autobahn.assistant.port.WeatherHour
import dev.quantumbagel.autobahn.assistant.port.WeatherPort
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SourceLink
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.WordsOut
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

private val WEATHER = ToolGroup("weather", "the weather now, by the hour and for a week, and official warnings")

/**
 * The weather where the person is, in a town they name, at a place they keep or where their route goes. The sentence that answers what
 * was asked is made here, from the numbers.
 */
class WeatherTool(
    private val port: WeatherPort,
    private val here: HerePort?,
    private val places: SavedPlacesPort?,
    private val route: RoutePort?,
    private val units: () -> Units,
    /** What the car measures outside, in °C. Null where it doesn't tell. */
    private val outside: () -> Double? = { null },
) : Tool {
    override val name = "weather"
    override val group = WEATHER
    override val sayings = Sayings(Topic.NEWS, "Will it rain tonight?")
    override val plain = PlainWords("The weather was looked up.", "looking up the weather")
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.LOCATION, PrivateData.CALENDAR, PrivateData.PLACES_AND_ROUTE)
    override val wordsOut = WordsOut("Look up the weather for", "place")
    override val description =
        "The weather and official warnings, now and for a week. The result's message answers the question that was asked, in the person's units."
    override val guidance =
        "Where it has no official warnings, search the web for them. Say whose page it is and from when, and that it isn't the official service's word."
    override val params = listOf(
        Param("place", ParamType.STRING, "A town, a saved place such as home, or $DESTINATION for where the route goes. Leave it out for where the person is.", required = false),
        Param("at", ParamType.STRING, "Instead of place: a calendar event, for the weather there on its day, or a place that was found.", required = false, ref = RefKind.ITEM),
        Param("when", ParamType.STRING, "Default: today, or the event's day.", required = false, allowed = WHEN),
        Param("about", ParamType.STRING, "What was asked. clothes: whether to take a jacket.", required = false, allowed = WeatherTopic.entries.map { it.name.lowercase() }),
    )
    override val capability = ToolCapability("weather")
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("time", "date", "temperature", "feels_like", "low", "high", "rain_chance", "sky", "gusts", "unit", "speed_unit", "when", "at_destination")
    override val outsideFields = setOf("place", "warnings")
    override val ownMessages = true

    override fun told(result: ToolResult): String = result.message

    /** A place the weather is asked for. [phrase] follows a statement, [title] stands over the card. */
    private class Place(val spot: Spot, val phrase: String, val title: String)

    private sealed interface Where {
        class There(val place: Place) : Where
        class Nowhere(val status: ResultStatus, val words: String, val outside: Boolean = false) : Where
    }

    override suspend fun suggestion(): Suggestion = Suggestion("Will it rain today?")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val whenWords = args.string("when")?.lowercase() ?: "today"
        val topic = WeatherTopic.entries.firstOrNull { it.name.equals(args.string("about"), ignoreCase = true) } ?: WeatherTopic.GENERAL
        val at = args.item("at")?.item
        /** Whoever only wants to know how cold it is has that from their car, and [why] there is no more. */
        fun byCar(why: String): ToolResult? {
            val degrees = outside().takeIf { at == null && args.string("place") == null && whenWords in NOW && topic in BY_CAR } ?: return null
            val shown = "${units().number(degrees, SignalUnit.CELSIUS)} ${units().symbol(SignalUnit.CELSIUS)}"
            return ctx.result(
                this, ResultStatus.OK, "It's $shown outside, as your car measures it. More than that isn't known: $why",
                facts = mapOf("temperature" to JsonPrimitive(shown), "when" to JsonPrimitive("now")), outsideWords = false,
            )
        }
        // One of the person's own places is known by its name.
        val asked = if (at?.kind == SAVED_PLACE) ReferenceResolver.label(at) else args.string("place")
        val trip = route?.trip()
        var instead = ""
        val place = when (val where = if (at != null && at.kind != SAVED_PLACE) at(at) else where(asked, trip, ctx)) {
            is Where.There -> where.place
            is Where.Nowhere -> {
                // Nobody can see where the person is, but it is known where they are going.
                val goal = if (asked == null && at == null && trip != null) destination(trip) else null
                if (goal != null) instead = " This is for your destination, because ${where.words.replaceFirstChar { it.lowercase() }}"
                goal ?: return (if (where.outside) null else byCar(where.words)) ?: ctx.result(
                    this, where.status, where.words + if (asked == null && at == null) " Or name a town." else "", verified = false, unverifiedReason = where.words, outsideWords = where.outside,
                )
            }
        }
        val forecast = when (val f = port.forecast(place.spot)) {
            is WeatherAnswer.Found -> f.value
            is WeatherAnswer.Unavailable -> return byCar(sentenceOf(f.reason)) ?: ctx.result(
                this, ResultStatus.UNAVAILABLE, "I couldn't get the weather. ${sentenceOf(f.reason)}", verified = false, unverifiedReason = sentenceOf(f.reason),
            )
        }
        val words = WeatherWords(units(), forecast)
        val day = at?.eventDay()
        val span = (if (day != null) words.on(day) else words.span(whenWords))
            ?: return ctx.result(this, ResultStatus.EMPTY, "The forecast doesn't reach that far.")
        val warnings = port.warnings(place.spot, forecast.zone)
        val found = (warnings as? WeatherAnswer.Found)?.value.orEmpty()
        val answer = if (topic == WeatherTopic.WARNINGS) warned(warnings, found, words, place.phrase, forecast.zone)
        else words.answer(topic, span, place.phrase) +
                // Whatever was asked, a storm is worth a word.
                found.filter { it.severe }.take(2).joinToString("") { " Official warning: ${words.warning(it)}." }
        val further = if (asked == null && at == null && instead.isEmpty() && trip != null && topic in ON_THE_WAY && !span.several) atDestination(trip, place.spot, whenWords) else null
        val items = if (span.several) span.days.map { it.item(words) } else span.hours.filter { it.atMs + HOUR_MS > forecast.now.atMs }.take(MOST_HOURS).map { it.item(words) }
        val facts = linkedMapOf<String, JsonElement>(
            "when" to JsonPrimitive(if (day != null) span.words else whenWords), "place" to JsonPrimitive(place.title), "unit" to JsonPrimitive(units().symbol(SignalUnit.CELSIUS)),
            "speed_unit" to JsonPrimitive(units().symbol(SignalUnit.KM_PER_H)),
        )
        if (found.isNotEmpty()) facts["warnings"] = JsonArray(found.take(MOST_WARNINGS).map { JsonPrimitive(words.warning(it)) })
        further?.let { facts["at_destination"] = JsonPrimitive(it) }
        return ctx.result(
            this, ResultStatus.OK, answer + further?.let { " At your destination: $it." }.orEmpty() + instead,
            items = items, facts = facts, sources = listOf(SourceLink(port.source.url, port.source.words)), outsideWords = true,
            card = card(place, forecast, words, span, found, further),
        )
    }

    private fun warned(answer: WeatherAnswer<List<WeatherWarning>>?, found: List<WeatherWarning>, words: WeatherWords, where: String, zone: ZoneId): String = when {
        // Both are official: the European services together, and what countries send to the World Meteorological Organization.
        answer == null -> "I only get official warnings for the US. " +
                if (zone.id.startsWith("Europe/")) "Those for most of Europe are at meteoalarm.org." else "The country's weather service has them, and many are at severeweather.wmo.int."
        answer is WeatherAnswer.Unavailable -> "I couldn't check for warnings. ${sentenceOf(answer.reason)}"
        found.isEmpty() -> "There are no official warnings$where now."
        else -> "Yes$where: ${found.take(MOST_WARNINGS).joinToString(", and ") { words.warning(it) }}."
    }

    private suspend fun where(asked: String?, trip: NavDestination?, ctx: ToolContext): Where {
        if (asked == null) return when (val now = here.look(ctx, precise = false)) {
            is Here.At -> Where.There(Place(Spot(null, now.latitude, now.longitude), "", "Weather here"))
            is Here.Unknown -> Where.Nowhere(ResultStatus.UNAVAILABLE, now.why.words)
        }
        if (asked.lowercase() == DESTINATION) return trip?.let { destination(it) }?.let { Where.There(it) }
            ?: Where.Nowhere(ResultStatus.REJECTED, "Autobahn doesn't know which town your route goes to. Name the town.")
        SavedPlaces.match(asked, places?.list().orEmpty()).singleOrNull()?.let { kept ->
            val spot = town(kept.latitude, kept.longitude, kept.address)
                ?: return Where.Nowhere(ResultStatus.REJECTED, "I can't tell which town ${kept.name} is in. Name the town.", outside = true)
            return Where.There(Place(spot, " at ${kept.name}", kept.name))
        }
        // The model may pass an address it read somewhere. The street doesn't leave the phone.
        val town = if ((EventPlace.of(asked) as? EventPlace.There)?.address != true) asked
        else Towns.of(asked) ?: return Where.Nowhere(ResultStatus.REJECTED, "I can't tell which town that is in. Name the town.")
        return when (val found = find(town)) {
            is WeatherAnswer.Unavailable -> Where.Nowhere(ResultStatus.UNAVAILABLE, "I couldn't look up that town. ${sentenceOf(found.reason)}")
            is WeatherAnswer.Found -> found.value.firstOrNull()?.let { Where.There(Place(it, " in ${it.name}", it.name ?: town)) }
                ?: Where.Nowhere(ResultStatus.REJECTED, "I don't know a town called \"$asked\".", outside = true)
        }
    }

    /** Where an event or a found place is. */
    private suspend fun at(item: ResultItem): Where {
        val to = item.destination() ?: return Where.Nowhere(ResultStatus.REJECTED, "That event doesn't say where it is. Name the town.")
        val spot = town(to.latitude, to.longitude, to.address) ?: return Where.Nowhere(ResultStatus.REJECTED, "I can't tell which town that is in. Name the town.")
        return Where.There(Place(spot, " ${spot.name?.let { "in $it" } ?: "there"}", spot.name ?: "Weather there"))
    }

    private fun ResultItem.eventDay(): LocalDate? =
        if (eventPlace() == null) null else (fields["starts"] as? JsonPrimitive)?.content?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    private suspend fun destination(trip: NavDestination): Place? =
        town(trip.latitude, trip.longitude, trip.address ?: trip.label.takeIf { ',' in it })?.let { Place(it, " at your destination", "At your destination") }

    /** A position, or else the town in an address. The street doesn't leave the phone. */
    private suspend fun town(latitude: Double?, longitude: Double?, address: String?): Spot? =
        if (latitude != null && longitude != null) Spot(null, latitude, longitude)
        else address?.let(Towns::of)?.let { (find(it) as? WeatherAnswer.Found)?.value?.firstOrNull() }

    /** The service wants a comma before a state. People don't say one. */
    private suspend fun find(name: String): WeatherAnswer<List<Spot>> {
        val found = port.find(name)
        if (found !is WeatherAnswer.Found || found.value.isNotEmpty() || ',' in name || ' ' !in name.trim()) return found
        return port.find("${name.trim().substringBeforeLast(' ')}, ${name.trim().substringAfterLast(' ')}")
    }

    /** The small rule for a trip: whoever asks about the weather on the way to somewhere hears about both ends. */
    private suspend fun atDestination(trip: NavDestination, here: Spot, whenWords: String): String? {
        val goal = destination(trip)?.spot ?: return null
        if (metres(here.latitude, here.longitude, goal.latitude, goal.longitude) < NEAR_M) return null
        val forecast = (port.forecast(goal) as? WeatherAnswer.Found)?.value ?: return null
        val words = WeatherWords(units(), forecast)
        return words.span(whenWords)?.let(words::brief)
    }

    private fun card(place: Place, forecast: Forecast, words: WeatherWords, span: WeatherSpan, warnings: List<WeatherWarning>, further: String?): Card {
        fun chance(percent: Int?) = percent?.takeIf { it >= 10 }?.let { ", $it %" }.orEmpty()
        val now = forecast.now
        val large = if (span.words == "today") Fact(words.degrees(now.temperature), WeatherWords.sky(now.code))
        else Fact(words.lowHigh(span), span.words.replaceFirstChar { it.uppercase() })
        val more = if (span.several) span.days.map { d ->
            Fact("${words.degrees(d.low)} / ${words.degrees(d.high)}", "${d.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}, ${WeatherWords.sky(d.code).lowercase()}${chance(d.rainChance)}")
        } else {
            val coming = span.hours.filter { it.atMs > now.atMs }
            // Few enough to read at a glance, evenly over the time.
            val every = (coming.size + HOURS_SHOWN - 1) / HOURS_SHOWN
            coming.filterIndexed { i, _ -> i % every.coerceAtLeast(1) == 0 }
                .map { Fact(words.degrees(it.temperature), "${words.clock(it.atMs)}, ${WeatherWords.sky(it.code).lowercase()}${chance(it.rainChance)}") }
        }
        return Card(
            place.title, Card.Facts(listOf(large), warnings.take(2).map { Fact(it.event, "Official warning") } + more + listOfNotNull(further?.let { Fact(it, "At your destination") })),
            source = port.source.words, sourceUrl = port.source.url, asOfMs = forecast.retrievedAtMs, note = "Warnings by the US National Weather Service.".takeIf { warnings.isNotEmpty() }, about = "weather",
        )
    }

    private fun WeatherHour.item(words: WeatherWords) = ResultItem(
        "hour-$atMs", "weather_hour",
        buildMap {
            put("time", JsonPrimitive(words.clock(atMs)))
            put("temperature", JsonPrimitive(words.degrees(temperature)))
            put("feels_like", JsonPrimitive(words.degrees(feelsLike)))
            rainChance?.let { put("rain_chance", JsonPrimitive(it)) }
            put("sky", JsonPrimitive(WeatherWords.sky(code)))
            put("gusts", JsonPrimitive(units().number(gustKmh, SignalUnit.KM_PER_H)))
        },
    )

    private fun WeatherDay.item(words: WeatherWords) = ResultItem(
        "day-$date", "weather_day",
        buildMap {
            put("date", JsonPrimitive("${date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $date"))
            put("low", JsonPrimitive(words.degrees(low)))
            put("high", JsonPrimitive(words.degrees(high)))
            rainChance?.let { put("rain_chance", JsonPrimitive(it)) }
            put("sky", JsonPrimitive(WeatherWords.sky(code)))
            put("gusts", JsonPrimitive(units().number(gustKmh, SignalUnit.KM_PER_H)))
        },
    )

    private companion object {
        const val DESTINATION = "destination"
        val WHEN = listOf("now", "today", "tonight", "tomorrow", "weekend", "week") + DayOfWeek.entries.map { it.name.lowercase() }
        val NOW = setOf("now", "today")
        val BY_CAR = setOf(WeatherTopic.GENERAL, WeatherTopic.TEMPERATURE)
        val ON_THE_WAY = setOf(WeatherTopic.GENERAL, WeatherTopic.RAIN, WeatherTopic.SNOW)
        const val HOUR_MS = 3_600_000L
        const val MOST_HOURS = 12
        const val MOST_WARNINGS = 3
        const val HOURS_SHOWN = 5

        /** Nearer than this it is the same weather. */
        const val NEAR_M = 30_000.0
    }
}

/** The town in an address as people write it, with its state. Null where it can't be told from the street. */
object Towns {
    private val COUNTRIES = setOf("usa", "us", "u.s.", "united states", "united states of america", "uk", "united kingdom", "canada")

    /** "Springfield, IL" of "12 Main Street, Springfield, IL 62701". */
    fun of(address: String): String? {
        val parts = address.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        // House numbers and postcodes tell nothing about the weather.
        fun words(part: String) = part.split(' ').filter { w -> w.isNotEmpty() && w.none(Char::isDigit) }.joinToString(" ")
        if (parts.size == 1) return parts[0].takeIf { it.none(Char::isDigit) }
        // A name can come before the street: "Dental Arts, 12 Main Street, Springfield".
        val rest = parts.drop(parts.indexOfFirst(EventPlace::isStreet).coerceAtLeast(0) + 1).map(::words).filter { it.isNotEmpty() }
            .let { if (it.size > 1 && it.last().lowercase() in COUNTRIES) it.dropLast(1) else it }
        return when (rest.size) {
            0 -> null
            1 -> rest[0]
            else -> "${rest[rest.size - 2]}, ${rest.last()}"
        }
    }
}
