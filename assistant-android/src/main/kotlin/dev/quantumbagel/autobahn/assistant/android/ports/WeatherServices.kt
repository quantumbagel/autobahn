// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.Forecast
import dev.quantumbagel.autobahn.assistant.port.SourceName
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.port.WeatherDay
import dev.quantumbagel.autobahn.assistant.port.WeatherHour
import dev.quantumbagel.autobahn.assistant.port.WeatherPort
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.core.Clock
import java.io.IOException
import java.net.URLEncoder
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * How Autobahn names itself to the services that have the weather and the map, and to no other: the app, its version, and where to find its
 * makers. Nothing of the person, the phone or its language.
 */
internal fun clientName(version: String): String =
    "Autobahn/${version.filter { it.isLetterOrDigit() && it.code < 128 || it in ".-" }.ifEmpty { "dev" }} (+https://github.com/quantumbagel/autobahn)"

/**
 * The forecast and the names of towns from Open-Meteo, and official warnings from the US National Weather Service. Neither needs a key.
 *
 * Their terms, read on 2026-12-30 ([Open-Meteo](https://open-meteo.com/en/terms), [its licence](https://open-meteo.com/en/licence),
 * [NWS](https://www.weather.gov/documentation/services-web-api)):
 * - Open-Meteo is free for apps without advertising or subscriptions, up to 600 calls a minute, 5,000 an hour and 10,000 a day. It is to be named,
 *   with a link, wherever its data is shown ([source]). Its logs can hold coordinates for 90 days.
 * - The NWS asks for a User-Agent and has no published limit. Its data may be used for anything.
 *
 * So positions go out rounded to two decimals, about a kilometre, and an answer is kept for a while and only in memory. They learn
 * which app asks, in which version and where to find its makers, as the NWS wants it, and nothing of the person or the phone, which Android's own
 * User-Agent would tell.
 */
internal class WeatherServices(private val http: () -> HttpPort, private val clock: Clock, private val client: String) : WeatherPort {
    override val source = SourceName("Weather data by Open-Meteo.com", "https://open-meteo.com/")

    private class Kept(val atMs: Long, val answer: Any)

    private val kept = object : LinkedHashMap<String, Kept>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > MOST_KEPT
    }

    /** What [url] was answered with, or an earlier answer to the same that is not older than [forMs]. A failure isn't kept. */
    private suspend fun <T : Any> ask(url: String, forMs: Long, accept: String = "application/json", read: (JsonObject) -> T?): WeatherAnswer<T> {
        synchronized(kept) { kept[url] }?.takeIf { clock.nowMillis() - it.atMs in 0 until forMs }?.let {
            @Suppress("UNCHECKED_CAST") // One address is always read the same way.
            return WeatherAnswer.Found(it.answer as T)
        }
        val response = try {
            withTimeoutOrNull(TIMEOUT_MS) { http().get(url, mapOf("User-Agent" to client, "Accept" to accept)) }
        } catch (_: IOException) {
            return WeatherAnswer.Unavailable("the weather service couldn't be reached")
        } ?: return WeatherAnswer.Unavailable("the weather service didn't answer in time")
        if (response.status == 429) return WeatherAnswer.Unavailable("the weather service has too many requests right now")
        if (response.status !in 200..299) return WeatherAnswer.Unavailable("the weather service answered with an error")
        val root = runCatching { AssistantJson.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
        val found = root?.let { runCatching { read(it) }.getOrNull() } ?: return WeatherAnswer.Unavailable("the weather service's answer couldn't be read")
        synchronized(kept) { kept[url] = Kept(clock.nowMillis(), found) }
        return WeatherAnswer.Found(found)
    }

    override suspend fun find(name: String): WeatherAnswer<List<Spot>> {
        val asked = name.trim().take(MOST_NAME)
        if (asked.length < 2) return WeatherAnswer.Found(emptyList())
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(asked, "UTF-8").replace("+", "%20")}&count=5&language=en&format=json"
        return ask(url, NAMES_MS) { root ->
            // Without a match there is no list at all.
            (root["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
                val town = o.str("name")?.take(MOST_NAME) ?: return@mapNotNull null
                val (lat, lon) = (o.number("latitude") ?: return@mapNotNull null) to (o.number("longitude") ?: return@mapNotNull null)
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
                val region = (if (o.str("country_code") in WITH_STATES) o.str("admin1") else null) ?: o.str("country")
                Spot(listOfNotNull(town, region?.take(MOST_NAME)?.takeIf { it != town }).joinToString(", "), lat, lon)
            }
        }
    }

    override suspend fun forecast(at: Spot): WeatherAnswer<Forecast> {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${rounded(at.latitude)}&longitude=${rounded(at.longitude)}" +
                "&current=temperature_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m,wind_gusts_10m" +
                "&hourly=temperature_2m,apparent_temperature,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,wind_gusts_10m_max" +
                "&timeformat=unixtime&timezone=auto&forecast_days=8"
        return ask(url, FORECAST_MS, read = ::read)
    }

    private fun read(root: JsonObject): Forecast? {
        val zone = try {
            ZoneId.of(root.str("timezone") ?: return null)
        } catch (_: DateTimeException) {
            return null
        }
        val current = root.objOrNull("current") ?: return null
        val now = WeatherHour(
            (current.number("time") ?: return null).toLong() * 1_000, current.number("temperature_2m") ?: return null,
            current.number("apparent_temperature") ?: current.number("temperature_2m")!!, null, current.number("precipitation") ?: 0.0,
            current.number("weather_code")?.toInt() ?: -1, current.number("wind_speed_10m") ?: 0.0, current.number("wind_gusts_10m") ?: 0.0,
        )
        val hourly = root.objOrNull("hourly") ?: return null
        val hours = hourly.rows { i ->
            val temperature = number("temperature_2m", i) ?: return@rows null
            WeatherHour(
                (number("time", i) ?: return@rows null).toLong() * 1_000, temperature, number("apparent_temperature", i) ?: temperature,
                number("precipitation_probability", i)?.toInt(), number("precipitation", i) ?: 0.0, number("weather_code", i)?.toInt() ?: -1,
                number("wind_speed_10m", i) ?: 0.0, number("wind_gusts_10m", i) ?: 0.0,
            )
        }.filter { it.atMs > now.atMs - HOUR_MS }
        val days = (root.objOrNull("daily") ?: return null).rows { i ->
            WeatherDay(
                Instant.ofEpochSecond((number("time", i) ?: return@rows null).toLong()).atZone(zone).toLocalDate(),
                number("temperature_2m_min", i) ?: return@rows null, number("temperature_2m_max", i) ?: return@rows null,
                number("precipitation_probability_max", i)?.toInt(), number("precipitation_sum", i) ?: 0.0, number("weather_code", i)?.toInt() ?: -1,
                number("wind_gusts_10m_max", i) ?: 0.0,
            )
        }
        if (hours.isEmpty() || days.isEmpty()) return null
        return Forecast(zone, now, hours, days, clock.nowMillis())
    }

    override suspend fun warnings(at: Spot, zone: ZoneId): WeatherAnswer<List<WeatherWarning>>? {
        if (zone.id !in US_ZONES && US_AREAS.none { zone.id.startsWith(it) }) return null
        val url = "https://api.weather.gov/alerts/active?status=actual&message_type=alert,update&point=${rounded(at.latitude)},${rounded(at.longitude)}"
        return ask(url, WARNINGS_MS, "application/geo+json") { root ->
            (root["features"] as? JsonArray ?: return@ask null).mapNotNull { (it as? JsonObject)?.objOrNull("properties") }.mapNotNull { p ->
                val event = p.str("event")?.trim()?.take(MOST_NAME)?.ifEmpty { null } ?: return@mapNotNull null
                val until = time(p.str("ends")) ?: time(p.str("expires"))
                if (until != null && until < clock.nowMillis()) return@mapNotNull null
                WeatherWarning(event, p.str("severity") in SEVERE, time(p.str("onset")) ?: time(p.str("effective")), until)
            }.distinctBy { it.event }.sortedByDescending { it.severe }
        }
    }

    private fun time(text: String?): Long? = try {
        text?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

    private fun rounded(degrees: Double) = String.format(Locale.ROOT, "%.2f", degrees)

    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.number(key: String, i: Int): Double? =
        ((this[key] as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    /** One value for every time in the block; null leaves that time out. */
    private fun <T : Any> JsonObject.rows(row: JsonObject.(Int) -> T?): List<T> =
        (0 until ((this["time"] as? JsonArray)?.size ?: 0).coerceAtMost(MOST_ROWS)).mapNotNull { row(it) }

    private companion object {
        const val TIMEOUT_MS = 12_000L
        const val HOUR_MS = 3_600_000L
        const val FORECAST_MS = 20 * 60_000L
        const val WARNINGS_MS = 2 * 60_000L
        const val NAMES_MS = 24 * HOUR_MS
        const val MOST_KEPT = 40
        const val MOST_NAME = 80
        const val MOST_ROWS = 400
        val SEVERE = setOf("Severe", "Extreme")

        /** Where a town is told from its namesake by the state. */
        val WITH_STATES = setOf("US", "CA", "AU", "DE", "BR", "MX", "IN")

        /** The time zones of the US and its territories. Its weather service refuses points outside its area, and is asked for none. */
        val US_ZONES = setOf(
            "America/New_York", "America/Detroit", "America/Chicago", "America/Menominee", "America/Denver", "America/Boise", "America/Phoenix",
            "America/Los_Angeles", "America/Anchorage", "America/Juneau", "America/Sitka", "America/Metlakatla", "America/Yakutat", "America/Nome",
            "America/Adak", "Pacific/Honolulu", "America/Puerto_Rico", "America/St_Thomas", "Pacific/Guam", "Pacific/Saipan", "Pacific/Pago_Pago",
        )
        val US_AREAS = listOf("America/Indiana/", "America/Kentucky/", "America/North_Dakota/")
    }
}
