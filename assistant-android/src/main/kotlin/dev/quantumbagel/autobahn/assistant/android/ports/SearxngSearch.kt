// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.core.Clock
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * [SearXNG](https://docs.searxng.org/dev/search_api.html) on a server of the person's own, by its JSON interface. It asks other search engines
 * and has a line or two of each page. Where that doesn't hold the answer, the model has the phone read the page, as with every search.
 */
internal class SearxngSearch(http: HttpPort, endpoint: () -> String, token: CredentialVault, private val clock: Clock) : WebSearchPort {
    private val call = JsonEndpoint(http, { address(endpoint()) }, token, "SearXNG") {
        // A proxy in front of it asks for a name and a password, or for a token.
        mapOf("Authorization" to if (':' in it) "Basic " + Base64.getEncoder().encodeToString(it.toByteArray()) else "Bearer $it")
    }
    override val available get() = call.configured

    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
        val form = listOfNotNull(
            "q" to listOfNotNull(scope.site?.let { "site:$it" }, query).joinToString(" "), "format" to "json",
            // Its few engines for news have the stories. The others have the score of the game they are about.
            "categories" to if (scope.news) "news,general" else "general",
            scope.language?.let { "language" to listOfNotNull(it, scope.country).joinToString("-") },
            scope.days?.let(::range)?.let { "time_range" to it },
        ).toMap()
        val root = when (val out = call.call(form)) {
            JsonEndpoint.Outcome.NotConfigured -> return WebSearchResponse.Unavailable(NOT_SET_UP)
            is JsonEndpoint.Outcome.Failed -> return WebSearchResponse.Unavailable(REFUSALS[out.status] ?: out.reason)
            is JsonEndpoint.Outcome.Ok -> out.root
        }
        val rows = root["results"] as? JsonArray ?: return WebSearchResponse.Unavailable("SearXNG's answer has no results in it")
        val hits = rows.mapNotNull { hit(it as? JsonObject ?: return@mapNotNull null) }.distinctBy { it.url }.take(MOST)
        // An engine that wants to see a person first is left alone for hours. SearXNG doesn't say whether the others found nothing.
        val silent = root.arrOrEmpty("unresponsive_engines").mapNotNull { ((it as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull }.distinct()
        if (hits.isEmpty() && silent.isNotEmpty()) return WebSearchResponse.Unavailable(
            "SearXNG found nothing, and some of its search engines are paused or didn't answer: ${silent.take(5).joinToString(", ").take(120)}",
        )
        return WebSearchResponse.Results(hits, clock.nowMillis(), "SearXNG")
    }

    private fun hit(o: JsonObject): WebHit? {
        val url = httpUrl(o.str("url")) ?: return null
        val title = o.str("title")?.trim()?.ifEmpty { null } ?: return null
        return WebHit(title.take(240), url, o.str("content").orEmpty().trim().take(4_000), WebTimes.parse(o.str("publishedDate")))
    }

    private companion object {
        /** It can be typed as people know it, without the last part. */
        fun address(saved: String) = saved.trim().trimEnd('/').let { if (it.isEmpty() || '?' in it || it.endsWith("/search")) it else "$it/search" }

        /** It knows no others. The tool leaves out what is dated before. */
        fun range(days: Int) = when {
            days <= 1 -> "day"
            days <= 7 -> "week"
            days <= 31 -> "month"
            days <= 366 -> "year"
            else -> null
        }

        val REFUSALS = mapOf(
            401 to "SearXNG wants a name and a password, or a token. Enter it in Assistant settings, Search",
            // Its own answer to a format that isn't in its list, which JSON isn't at first.
            403 to "SearXNG refused. Its JSON answers are probably switched off: in its settings.yml, add json under search, formats",
            404 to "there is no SearXNG at that address",
            429 to "SearXNG's limiter turned Autobahn away. Let it pass there, or turn the limiter off",
        )
        const val MOST = 10
    }
}
