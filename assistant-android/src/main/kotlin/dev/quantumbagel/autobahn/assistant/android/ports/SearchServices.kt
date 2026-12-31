// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.TaskPreset
import dev.quantumbagel.autobahn.assistant.android.settings.WebSearch
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/** Who searches the web, for Talk and for the test on the settings page. Nobody else is asked when that one fails. */
internal class SearchServices(
    http: HttpPort,
    private val settings: () -> AssistantSettings,
    vaults: Map<CredentialField, CredentialVault>,
    clock: Clock,
) {
    private val searxng = SearxngSearch(http, { settings().searchEndpoint }, vaults.getValue(CredentialField.SEARCH_TOKEN), clock)
    private val tavily = Tavily(http, vaults.getValue(CredentialField.TAVILY_KEY), clock)
    private val provider = vaults.getValue(CredentialField.PROVIDER_KEY)
    private val claude = ClaudeSearch(http, provider, clock)
    private val openRouter = OpenRouterSearch(http, provider, clock)

    private fun chosen(): WebSearchPort? = when (settings().takeIf { it.enabled }?.webSearch) {
        null, WebSearch.OFF -> null
        WebSearch.SEARXNG -> searxng
        WebSearch.TAVILY -> tavily
        // The key was given for one address, and goes to that service only.
        WebSearch.AI_KEY -> when (TaskPreset.forEndpoint(settings().provider.endpoint)) {
            TaskPreset.CLAUDE -> claude
            TaskPreset.OPENROUTER -> openRouter
            else -> null
        }
    }

    val web = object : WebSearchPort {
        override val available get() = chosen()?.available == true
        override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
            if (query.isBlank() || query.length > 400) return WebSearchResponse.Unavailable("use a shorter, nonempty query")
            return chosen()?.search(query.trim(), limit.coerceIn(1, 8), scope) ?: WebSearchResponse.Unavailable(NOT_SET_UP)
        }
    }

    /** The text of a page by way of the search service, where that is one that can. The address goes to nobody else. */
    suspend fun extract(url: String): PageResponse? = tavily.takeIf { chosen() === it && it.available }?.extract(url)
}

internal const val NOT_SET_UP = "no web search is set up (Assistant settings, Search)"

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
            JsonEndpoint.Outcome.NotConfigured -> return WebSearchResponse.Unavailable(NOT_SET_UP)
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
