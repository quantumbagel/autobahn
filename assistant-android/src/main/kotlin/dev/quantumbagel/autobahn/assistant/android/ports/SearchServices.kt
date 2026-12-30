// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.SearchMode
import dev.quantumbagel.autobahn.assistant.android.settings.TaskPreset
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/** Live routing for both Talk and the explicit settings probes. Never fall back to a different recipient. */
internal class SearchServices(
    http: HttpPort,
    private val settings: () -> AssistantSettings,
    vaults: Map<CredentialField, CredentialVault>,
    clock: Clock,
    private val open: PlacesPort,
) {
    private val customWeb = JsonWebSearch(http, { settings().searchEndpoint }, vaults[CredentialField.SEARCH_TOKEN], clock)
    private val customPlaces = JsonPlaces(http, { settings().placesEndpoint }, vaults[CredentialField.PLACES_TOKEN], clock)
    private val tavily = Tavily(http, vaults.getValue(CredentialField.TAVILY_KEY), clock)
    private val provider = vaults.getValue(CredentialField.PROVIDER_KEY)
    private val claude = ClaudeSearch(http, { settings().provider.model.trim() }, provider, clock)
    private val openRouter = OpenRouterSearch(http, { settings().provider.model.trim() }, provider, clock)
    private val google = GooglePlaces(http, vaults.getValue(CredentialField.GOOGLE_PLACES_KEY), clock)

    private fun webPort(): WebSearchPort? = when (settings().takeIf { it.enabled }?.webMode ?: SearchMode.OFF) {
        SearchMode.OFF, SearchMode.OPEN -> null
        SearchMode.CUSTOM -> customWeb
        SearchMode.DIRECT -> tavily
        // The key was given for one address, and goes to that service only.
        SearchMode.SERVICE -> when (TaskPreset.forEndpoint(settings().provider.endpoint)) {
            TaskPreset.CLAUDE -> claude
            TaskPreset.OPENROUTER -> openRouter
            else -> null
        }
    }

    private fun placesPort(): PlacesPort? = when (settings().takeIf { it.enabled }?.placesMode ?: SearchMode.OFF) {
        SearchMode.OFF, SearchMode.SERVICE -> null
        SearchMode.CUSTOM -> customPlaces
        SearchMode.DIRECT -> google
        SearchMode.OPEN -> open
    }

    val web = object : WebSearchPort {
        override val available get() = webPort()?.available == true
        override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
            if (query.isBlank() || query.length > 400) return WebSearchResponse.Unavailable("use a shorter, nonempty query")
            return webPort()?.search(query.trim(), limit.coerceIn(1, 8), scope)
                ?: WebSearchResponse.Unavailable(JsonWebSearch.NOT_CONFIGURED)
        }
    }

    /** The text of a page by way of the search service, where that is one that can. The address goes to nobody else. */
    suspend fun extract(url: String): PageResponse? = tavily.takeIf { webPort() === it && it.available }?.extract(url)

    val places = object : PlacesPort {
        override val available get() = placesPort()?.available == true
        override val needsArea get() = placesPort()?.needsArea == true
        override suspend fun search(query: String, near: String?, limit: Int, here: Here.At?, openNow: Boolean, towards: NavDestination?): PlacesResponse {
            if (query.isBlank() || query.length > 400 || (near?.length ?: 0) > 160) {
                return PlacesResponse.Unavailable("use a shorter, nonempty query and area")
            }
            return placesPort()?.search(query.trim(), near?.trim()?.ifEmpty { null }, limit.coerceIn(1, 30), here, openNow, towards)
                ?: PlacesResponse.Unavailable(JsonPlaces.NOT_CONFIGURED)
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

private class Tavily(http: HttpPort, key: CredentialVault, private val clock: Clock) : WebSearchPort {
    private val call = JsonEndpoint(http, { "https://api.tavily.com/search" }, key, "Tavily", requiresKey = true)
    private val pages = JsonEndpoint(http, { "https://api.tavily.com/extract" }, key, "Tavily", requiresKey = true, timeoutMs = 8_000)
    override val available get() = call.configured

    /** One page, for a fifth of a credit. https://docs.tavily.com/documentation/api-reference/endpoint/extract */
    suspend fun extract(url: String): PageResponse {
        val out = pages.call(obj("urls" to listOf(url), "format" to "text", "include_published_date" to true, "timeout" to 7.0))
        val page = (out as? JsonEndpoint.Outcome.Ok)?.root?.arrOrEmpty("results")?.firstOrNull() as? JsonObject
        val text = page?.text("raw_content") ?: return PageResponse.Unreadable("neither this phone nor Tavily could read it")
        return PageResponse.Read(WebPages.extracted(url, page.text("title"), text, WebTimes.parse(page.text("published_date"))), "Tavily")
    }

    /** https://docs.tavily.com/documentation/api-reference/endpoint/search */
    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
        // A country only counts for searches that aren't for news.
        val country = scope.country?.takeIf { !scope.news }?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH).lowercase() }
        val since = scope.days?.let { Instant.ofEpochMilli(clock.nowMillis()).atZone(ZoneOffset.UTC).toLocalDate().minusDays(it.toLong()).toString() }
        // More cost nothing, and the tool leaves out some.
        val body = JsonObject(obj("query" to query, "max_results" to (limit + SPARE).coerceAtMost(MOST), "search_depth" to "basic",
            "include_answer" to false, "include_raw_content" to false, "include_published_date" to true,
            "topic" to "news".takeIf { scope.news }, "start_date" to since, "include_domains" to scope.site?.let { listOf(it) },
        ).filterValues { it !is JsonNull })
        // Given a language alone, it hardly minds. With the filter it finds pages in it, also when a model searched in English.
        val wished = obj("country" to country, "language" to scope.language, "filter_by_language" to true.takeIf { scope.language != null }).filterValues { it !is JsonNull }
        val out = call.call(JsonObject(body + wished))
        // It has lists of countries and languages, and this one isn't on them.
        if (wished.isNotEmpty() && (out as? JsonEndpoint.Outcome.Failed)?.status in setOf(400, 422)) return answer(call.call(body))
        val found = answer(out)
        // A festival in a small town is in the news there, in the language spoken there.
        if (scope.language == null || found !is WebSearchResponse.Results || found.hits.size >= FEW) return found
        val more = answer(call.call(body)) as? WebSearchResponse.Results ?: return found
        return more.copy(hits = (found.hits + more.hits).distinctBy { it.url })
    }

    private fun answer(out: JsonEndpoint.Outcome): WebSearchResponse {
        val malformed = WebSearchResponse.Unavailable("Tavily did not return usable web results")
        val results = when (out) {
            JsonEndpoint.Outcome.NotConfigured -> return WebSearchResponse.Unavailable(JsonWebSearch.NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> return WebSearchResponse.Unavailable(out.reason)
            is JsonEndpoint.Outcome.Ok -> out.root["results"] as? JsonArray ?: return malformed
        }
        val hits = results.asSequence().take(32).mapNotNull { raw ->
            val o = raw as? JsonObject ?: return@mapNotNull null
            val title = o.text("title") ?: return@mapNotNull null
            val url = httpUrl(o.text("url")) ?: return@mapNotNull null
            WebHit(title.take(240), url, o.text("content").orEmpty().take(4_000), WebTimes.parse(o.text("published_date")))
        }.distinctBy { it.url }.toList()
        if (results.isNotEmpty() && hits.isEmpty()) return malformed
        return WebSearchResponse.Results(hits, clock.nowMillis(), "Tavily")
    }

    private companion object {
        const val SPARE = 3
        const val FEW = 3
        const val MOST = 10
    }
}

private class GooglePlaces(http: HttpPort, key: CredentialVault, private val clock: Clock) : PlacesPort {
    private val call = JsonEndpoint(http, { "https://places.googleapis.com/v1/places:searchText" }, key,
        "Google Places", requiresKey = true) {
        mapOf("X-Goog-Api-Key" to it, "X-Goog-FieldMask" to
            "places.id,places.displayName,places.formattedAddress,places.googleMapsUri,places.regularOpeningHours.periods")
    }
    override val available get() = call.configured

    override suspend fun search(query: String, near: String?, limit: Int, here: Here.At?, openNow: Boolean, towards: NavDestination?): PlacesResponse {
        val size = limit.coerceAtMost(20)
        val around = here?.let {
            obj("circle" to obj("center" to obj("latitude" to it.latitude.rounded(), "longitude" to it.longitude.rounded()), "radius" to AROUND_M))
        }
        val body = JsonObject(
            obj("textQuery" to listOfNotNull(query, near).joinToString(" in "), "pageSize" to size) +
                    (if (openNow) obj("openNow" to true) else emptyMap()) + (around?.let { obj("locationBias" to it) } ?: emptyMap()),
        )
        val malformed = PlacesResponse.Unavailable("Google Places did not return usable places")
        val root = when (val out = call.call(body)) {
            JsonEndpoint.Outcome.NotConfigured -> return PlacesResponse.Unavailable(JsonPlaces.NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> return PlacesResponse.Unavailable(out.reason)
            is JsonEndpoint.Outcome.Ok -> out.root
        }
        // Proto JSON omits an empty repeated field, so an empty object can mean zero matches.
        val rows = if (root.isEmpty()) JsonArray(emptyList()) else root["places"] as? JsonArray ?: return malformed
        val places = rows.asSequence().take(20).mapNotNull { raw ->
            val o = raw as? JsonObject ?: return@mapNotNull null
            val id = o.text("id")?.takeIf { it.length <= 256 } ?: return@mapNotNull null
            val name = o.objOrNull("displayName")?.text("text") ?: return@mapNotNull null
            val source = httpUrl(o.text("googleMapsUri")) ?: return@mapNotNull null
            PlaceRecord(id, name.take(240), o.text("formattedAddress").orEmpty().take(400),
                hours = regularHours(o.objOrNull("regularOpeningHours")?.get("periods")), sourceUrl = source)
        }.distinctBy { it.id }.take(size).toList()
        if (rows.isNotEmpty() && places.isEmpty()) return malformed
        return PlacesResponse.Results(places, clock.nowMillis(), "Google Maps")
    }
}

/** Where the person is goes to a places service only to about a kilometre, which is enough to look around it. */
internal fun Double.rounded(): Double = Math.rint(this * 100) / 100

/** A drive of some minutes in a town. */
private const val AROUND_M = 5_000.0

private data class Point(val day: DayOfWeek, val minutes: Int)

private fun JsonObject.point(key: String): Point? {
    val p = objOrNull(key) ?: return null
    fun number(name: String, range: IntRange) = (p[name] as? JsonPrimitive)?.takeUnless { it.isString }
        ?.intOrNull?.takeIf { it in range }
    val day = number("day", 0..6) ?: return null
    val hour = number("hour", 0..23) ?: return null
    val minute = number("minute", 0..59) ?: return null
    return Point(DayOfWeek.of(if (day == 0) 7 else day), hour * 60 + minute)
}

/** Local regular hours, not holiday exceptions. A partial/broken schedule cannot establish a closing time. */
private fun regularHours(raw: JsonElement?): WeeklyHours? {
    val periods = raw as? JsonArray ?: return null
    if (periods.size !in 1..56) return null
    val days = mutableMapOf<DayOfWeek, MutableList<OpenInterval>>()
    for (entry in periods) {
        val period = entry as? JsonObject ?: return null
        val start = period.point("open") ?: return null
        if (periods.size == 1 && "close" !in period && start == Point(DayOfWeek.SUNDAY, 0)) {
            return WeeklyHours(DayOfWeek.entries.associateWith { DayHours.Open(listOf(OpenInterval(0, 1440))) })
        }
        val end = period.point("close") ?: return null
        val close = when (end.day) {
            start.day -> end.minutes
            start.day.plus(1) -> end.minutes + 1440
            else -> return null
        }
        if (close <= start.minutes) return null
        days.getOrPut(start.day) { mutableListOf() }.add(OpenInterval(start.minutes, close))
        if (close > 1440) days.getOrPut(end.day) { mutableListOf() }.add(OpenInterval(0, end.minutes))
    }
    return WeeklyHours(DayOfWeek.entries.associateWith { day ->
        days[day]?.let { DayHours.Open(it.sortedBy { interval -> interval.opensMin }) } ?: DayHours.Closed
    })
}
