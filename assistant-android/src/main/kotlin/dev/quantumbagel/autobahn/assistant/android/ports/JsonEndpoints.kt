// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTester
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str

import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.tools.PlaceHours
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI

import java.time.Instant

/** One POST of a JSON body to a user-configured endpoint, with an optional bearer token from its own vault. */
internal class JsonEndpoint(
    private val http: HttpPort,
    private val endpoint: () -> String?,
    private val token: CredentialVault?,
    private val what: String,
    private val requiresKey: Boolean = false,
    private val timeoutMs: Long = 15_000,
    /** The settings page its key is on. */
    private val page: String = "Search",
    private val headers: (String) -> Map<String, String> = { mapOf("Authorization" to "Bearer $it") },
) {
    sealed interface Outcome {
        data object NotConfigured : Outcome

        data class Failed(val reason: String, val status: Int? = null) : Outcome

        data class Ok(val root: JsonObject) : Outcome
    }

    val configured: Boolean get() = endpoint()?.let(EndpointPolicy::isAllowed) == true &&
        (!requiresKey || token?.isConfigured == true)

    suspend fun call(body: JsonObject): Outcome =
        withTimeoutOrNull(timeoutMs) { exchange(body) } ?: Outcome.Failed("the $what service timed out")

    private suspend fun exchange(body: JsonObject): Outcome {
        val url = endpoint()?.trim()?.takeIf(EndpointPolicy::isAllowed) ?: return Outcome.NotConfigured
        val text = AssistantJson.encodeToString(JsonElement.serializer(), body)
        val base = mapOf("Content-Type" to "application/json", "Accept" to "application/json")
        // A token the person stored but that can no longer be opened fails the call; it is never silently left out.
        val broken =
            Outcome.Failed("the access token for $what can no longer be opened. Enter it again in Assistant settings, $page")
        if (token?.state?.value is VaultState.Unreadable || token?.state?.value is VaultState.RemovalUnverified) return broken
        val response: HttpResponse = try {
            if (token?.isConfigured == true) {
                token.use { secret ->
                    http.post(HttpRequest(url, base + headers(secret.reveal()), text))
                } ?: return broken
            } else {
                if (requiresKey) return Outcome.NotConfigured
                http.post(HttpRequest(url, base, text))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome.Failed("couldn't reach the $what service (${unreachableWords(ConnectionTester.classify(e))})")
        }
        when (response.status) {
            401, 403 -> return Outcome.Failed("the $what service refused access. Check the credential and API access", response.status)
            429 -> return Outcome.Failed("the $what service reached a rate or quota limit", response.status)
            !in 200..299 -> return Outcome.Failed("the $what service answered with an error", response.status)
        }
        val root = runCatching { AssistantJson.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
            ?: return Outcome.Failed("the $what service's answer wasn't in the expected format")
        return Outcome.Ok(root)
    }
}

/** Why a service could not be reached, in words (the enum name is not for people). */
internal fun unreachableWords(why: Unreachable): String = when (why) {
    Unreachable.NO_SUCH_HOST -> "the address wasn't found"
    Unreachable.REFUSED -> "the connection was refused"
    Unreachable.TIMED_OUT -> "it didn't answer in time"
    Unreachable.TLS -> "a secure connection failed"
    Unreachable.NETWORK -> "no connection"
}

internal fun httpUrl(text: String?): String? {
    val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (t.length > 2048) return null
    val uri = runCatching { URI(t) }.getOrNull() ?: return null
    return t.takeIf { uri.host != null && uri.rawUserInfo == null && uri.scheme?.lowercase() in setOf("http", "https") }
}

/**
 * [WebSearchPort] against a user-configured endpoint (for example a self-hosted metasearch behind a small proxy).
 * Contract in assistant-android/README.md: POST `{"query", "limit", "news"?, "days"?, "site"?, "country"?, "language"?}`, answer `{"service"?, "results": [{"title",
 * "url", "snippet"?, "published"? (ISO-8601) | "published_at_ms"?}]}`. Results without a title or an http(s) URL
 * are dropped, never repaired. **Unverified against any live service**: tested with synthetic fixtures only.
 */
class JsonWebSearch(
    http: HttpPort,
    endpoint: () -> String?,
    token: CredentialVault?,
    private val clock: Clock,
) : WebSearchPort {
    private val call = JsonEndpoint(http, endpoint, token, "web search")

    override val available: Boolean get() = call.configured

    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse =
        when (val o = call.call(JsonObject(obj("query" to query, "limit" to limit) + narrowing(scope)))) {
            JsonEndpoint.Outcome.NotConfigured -> WebSearchResponse.Unavailable(NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> WebSearchResponse.Unavailable(o.reason)
            is JsonEndpoint.Outcome.Ok -> {
                val results = o.root["results"] as? JsonArray
                if (results == null) {
                    WebSearchResponse.Unavailable("the web search service's answer has no results")
                } else {
                    val hits = results.asSequence().mapNotNull { hit(it) }.take(limit).toList()
                    WebSearchResponse.Results(hits, clock.nowMillis(), o.root.str("service") ?: "Custom service")
                }
            }
        }

    /** Only what is asked for, so that a server from before these fields sees what it always did. */
    private fun narrowing(scope: SearchScope) = obj(
        "news" to true.takeIf { scope.news }, "days" to scope.days, "site" to scope.site, "country" to scope.country, "language" to scope.language,
    ).filterValues { it !is JsonNull }

    private fun hit(e: JsonElement): WebHit? {
        val o = e as? JsonObject ?: return null
        val title = o.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = httpUrl(o.str("url")) ?: return null
        val published = (o["published_at_ms"] as? JsonPrimitive)?.longOrNull
            ?: o.str("published")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        return WebHit(title, url, o.str("snippet").orEmpty(), published)
    }

    companion object {
        const val NOT_CONFIGURED: String =
            "no web search service is set up (Assistant settings, Search)"
    }
}

/**
 * [PlacesPort] against a user-configured endpoint (for example a places API proxy). Contract in the README: POST
 * `{"query", "near"?, "limit"}`, with `"latitude"` and `"longitude"` (two decimals) if the person wants what is near them and `"open_now": true`
 * if it should be open; answer `{"service"?, "places": [{"id", "name", "address"?, "latitude"?,
 * "longitude"?, "category"?, "source_url", "hours"?}]}` where `hours` uses `:assistant`'s weekday form
 * (`{"saturday": {"status": "open", "intervals": [{"opens": "09:00", "closes": "17:00"}]}}`). A weekday that is
 * missing, malformed or `"unknown"` stays unknown. **Unverified against any live service.**
 */
class JsonPlaces(
    http: HttpPort,
    endpoint: () -> String?,
    token: CredentialVault?,
    private val clock: Clock,
) : PlacesPort {
    private val call = JsonEndpoint(http, endpoint, token, "places")

    override val available: Boolean get() = call.configured

    override suspend fun search(query: String, near: String?, limit: Int, here: Here.At?, openNow: Boolean, towards: NavDestination?): PlacesResponse =
        when (val o = call.call(body(query, near, limit, here, openNow))) {
            JsonEndpoint.Outcome.NotConfigured -> PlacesResponse.Unavailable(NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> PlacesResponse.Unavailable(o.reason)
            is JsonEndpoint.Outcome.Ok -> {
                val places = o.root["places"] as? JsonArray
                if (places == null) {
                    PlacesResponse.Unavailable("the places service's answer has no places")
                } else {
                    PlacesResponse.Results(
                        places.asSequence().mapNotNull { place(it) }.take(limit).toList(),
                        clock.nowMillis(),
                        o.root.str("service") ?: "Custom service"
                    )
                }
            }
        }

    private fun body(query: String, near: String?, limit: Int, here: Here.At?, openNow: Boolean) = JsonObject(
        obj("query" to query, "near" to near, "limit" to limit) +
                (here?.let { obj("latitude" to it.latitude.rounded(), "longitude" to it.longitude.rounded()) } ?: emptyMap()) +
                if (openNow) obj("open_now" to true) else emptyMap(),
    )

    private fun place(e: JsonElement): PlaceRecord? {
        val o = e as? JsonObject ?: return null
        val id = o.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val source = httpUrl(o.str("source_url")) ?: return null
        val lat = (o["latitude"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in -90.0..90.0 }
        val lon = (o["longitude"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in -180.0..180.0 }
        return PlaceRecord(
            id = id, name = name, address = o.str("address").orEmpty(),
            latitude = lat?.takeIf { lon != null }, longitude = lon?.takeIf { lat != null },
            hours = PlaceHours.fromJson(o["hours"]), sourceUrl = source, category = o.str("category"),
        )
    }

    companion object {
        const val NOT_CONFIGURED: String = "no places service is set up (Assistant settings, Search)"
    }
}

/**
 * Weekday hours. `:assistant`'s [PlaceHours.fromJson] now reads one weekday at a time (a bad day is unknown, the rest
 * survive), so this is only a name kept for existing callers.
 */
object Hours {
    @Deprecated("PlaceHours.fromJson reads one weekday at a time now", ReplaceWith("PlaceHours.fromJson(json)"))
    fun parse(json: JsonElement?): WeeklyHours? = PlaceHours.fromJson(json)
}
