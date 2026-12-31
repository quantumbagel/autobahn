// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.settings.TaskPreset
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.reasoningEffort
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// Searching with the key of the AI service the person has. One request of its own that holds the search words, the day and what
// narrows the search, and nothing of the conversation. What the service's model writes is thrown away: only the pages it found and their own
// words are kept, so that a score or a number can be checked against them.
//
// Read on 30 December 2026. Not here, and why (assistant-android/README.md has more): Google's search isn't in the free tier, and its terms want
// the results shown unchanged with Google's own suggestions. OpenAI's returns its model's words and no words of the pages, and wants links that can be
// pressed, which the car display doesn't have.

private const val MODEL_MS = 18_000L
private const val MOST_SNIPPET = 4_000
private const val MOST_PAGES = 10

private fun question(query: String, limit: Int, scope: SearchScope, clock: Clock): String {
    val day = Instant.ofEpochMilli(clock.nowMillis()).atZone(ZoneId.systemDefault()).toLocalDate()
    return listOfNotNull(
        "Today is $day. Use the web search tool once, to search for: $query",
        "Search for news.".takeIf { scope.news },
        scope.days?.let { "Only what was published in the last $it days." },
        scope.country?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }?.let { "Prefer pages from $it." },
        scope.language?.let { "Prefer pages in ${Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH)}." },
        // Asked to quote, a model writes for up to 17 s. What counts is what it cites, and that follows from what it says.
        "Then take the results that fit best, at most $limit. For each, write one short line that says what it has on that, with the scores, numbers " +
                "and dates, and cite the page. Nothing else.",
    ).joinToString("\n")
}

/** Pages in the order they were named, each with the words of it that were quoted. */
private class Finds {
    private class Find(var title: String, val words: LinkedHashSet<String> = LinkedHashSet(), var at: Long? = null)

    private val pages = LinkedHashMap<String, Find>()

    fun page(url: String?, title: String?, words: String? = null, at: Long? = null) {
        val address = httpUrl(url) ?: return
        val find = pages.getOrPut(address) { Find(title.orEmpty()) }
        if (find.title.isBlank()) find.title = title.orEmpty()
        words?.trim()?.takeIf { it.isNotEmpty() }?.let { find.words += it }
        if (at != null) find.at = at
    }

    /** Those with words first: the others are only addresses. */
    fun hits(): List<WebHit> = pages.entries.sortedBy { it.value.words.isEmpty() }.take(MOST_PAGES).map { (url, f) ->
        WebHit(f.title.trim().ifEmpty { url }.take(240), url, f.words.joinToString(" \u2026 ").take(MOST_SNIPPET), f.at)
    }
}

/**
 * Anthropic's web search tool, over the Messages API at the address of the person's own setup. The chat completions address the
 * assistant uses otherwise has no such tool. The basic version of it runs with every model and starts nothing else.
 * https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool
 */
internal class ClaudeSearch(http: HttpPort, private val model: () -> String, key: CredentialVault, private val clock: Clock) : WebSearchPort {
    private val call = JsonEndpoint(
        http, { "https://api.anthropic.com/v1/messages" }, key, "Claude", requiresKey = true, timeoutMs = MODEL_MS, page = "Provider",
    ) { mapOf("x-api-key" to it, "anthropic-version" to "2026-10-21") }
    override val available get() = call.configured && model().isNotBlank()

    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
        val tool = obj("type" to "web_search_20250305", "name" to "web_search", "max_uses" to 1) + scope.site?.let { obj("allowed_domains" to listOf(it)) }.orEmpty()
        val body = JsonObject(
            obj(
                "model" to model(), "max_tokens" to 4_096, "tools" to JsonArray(listOf(JsonObject(tool))),
                "messages" to JsonArray(listOf(obj("role" to "user", "content" to question(query, limit, scope, clock)))),
                // Only for models known to take it.
            ) + if (model() in TaskPreset.CLAUDE.suggestions) obj("output_config" to obj("effort" to "low")) else obj(),
        )
        val root = when (val out = call.call(body)) {
            JsonEndpoint.Outcome.NotConfigured -> return WebSearchResponse.Unavailable(JsonWebSearch.NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> return WebSearchResponse.Unavailable(
                if (out.status == 400) "Claude didn't take the search. Web search may be turned off for your organization in the Claude Console" else out.reason,
            )

            is JsonEndpoint.Outcome.Ok -> out.root
        }
        val now = clock.nowMillis()
        val finds = Finds()
        var searched = false
        var error: String? = null
        for (block in root.arrOrEmpty("content")) {
            val o = block as? JsonObject ?: continue
            when (o.str("type")) {
                "web_search_tool_result" -> when (val found = o["content"]) {
                    is JsonArray -> {
                        searched = true
                        found.forEach { r -> (r as? JsonObject)?.let { finds.page(it.str("url"), it.str("title"), at = age(it.str("page_age"), now)) } }
                    }

                    is JsonObject -> error = found.str("error_code")
                    else -> Unit
                }

                "text" -> o.arrOrEmpty("citations").forEach { c -> (c as? JsonObject)?.let { finds.page(it.str("url"), it.str("title"), whole(it.str("cited_text"))) } }
            }
        }
        return when {
            searched -> WebSearchResponse.Results(finds.hits(), now, "Claude web search")
            error == "too_many_requests" -> WebSearchResponse.Unavailable("Claude's search takes no more requests for now")
            error != null -> WebSearchResponse.Unavailable("Claude's search failed")
            root.str("stop_reason") == "refusal" -> WebSearchResponse.Unavailable("Claude declined to search for that")
            else -> WebSearchResponse.Unavailable("Claude answered without searching")
        }
    }

    /** It gives the first 150 characters of a passage and then "...", also in the middle of a number: "103-9..." isn't a score of 103-9. */
    private fun whole(cited: String?): String? = if (cited?.endsWith("...") != true) cited else
        cited.removeSuffix("...").dropLastWhile { !it.isWhitespace() }.trimEnd().ifEmpty { null }?.plus(" \u2026")

    /** "April 30, 2025", or "3 days ago". */
    private fun age(text: String?, now: Long): Long? = WebTimes.parse(text) ?: text?.let(AGO::matchEntire)?.let { m ->
        now - m.groupValues[1].toLong() * UNITS.getValue(m.groupValues[2].lowercase()) * 3_600_000L
    }

    private companion object {
        val AGO = Regex("(\\d{1,3}) (hour|day|week|month|year)s? ago", RegexOption.IGNORE_CASE)
        val UNITS = mapOf("hour" to 1L, "day" to 24L, "week" to 168L, "month" to 720L, "year" to 8_760L)
    }
}

/**
 * OpenRouter's search tool, at the address and with the model the assistant uses. Its Exa engine works with every model there, has one price and returns
 * excerpts of the pages, but no dates. The tool is in beta; the web plugin before it is deprecated.
 * https://openrouter.ai/docs/guides/features/server-tools/web-search
 */
internal class OpenRouterSearch(http: HttpPort, private val model: () -> String, key: CredentialVault, private val clock: Clock) : WebSearchPort {
    private val call = JsonEndpoint(http, { TaskPreset.OPENROUTER.endpoint }, key, "OpenRouter", requiresKey = true, timeoutMs = MODEL_MS, page = "Provider")
    override val available get() = call.configured && model().isNotBlank()

    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
        val narrow = obj("engine" to "exa", "max_results" to MOST_PAGES, "max_total_results" to MOST_PAGES, "max_uses" to 1) + scope.site?.let { obj("allowed_domains" to listOf(it)) }.orEmpty()
        val body = JsonObject(
            obj(
                "model" to model(), "stream" to false, "max_tokens" to 4_096,
                "tools" to JsonArray(listOf(obj("type" to "openrouter:web_search", "parameters" to JsonObject(narrow)))),
                "messages" to JsonArray(listOf(obj("role" to "user", "content" to question(query, limit, scope, clock)))),
            ) + reasoningEffort(model())?.let { obj("reasoning_effort" to it) }.orEmpty(),
        )
        val root = when (val out = call.call(body)) {
            JsonEndpoint.Outcome.NotConfigured -> return WebSearchResponse.Unavailable(JsonWebSearch.NOT_CONFIGURED)
            is JsonEndpoint.Outcome.Failed -> return WebSearchResponse.Unavailable(out.reason)
            is JsonEndpoint.Outcome.Ok -> out.root
        }
        val message = (root.arrOrEmpty("choices").firstOrNull() as? JsonObject)?.objOrNull("message")
            ?: return WebSearchResponse.Unavailable("OpenRouter's answer wasn't in the expected format")
        val finds = Finds()
        message.arrOrEmpty("annotations").forEach { a ->
            val o = a as? JsonObject ?: return@forEach
            val page = o.objOrNull("url_citation") ?: o
            if (o.str("type") == "url_citation") finds.page(page.str("url"), page.str("title"), page.str("content")?.replace("[...]", "\u2026"))
        }
        val hits = finds.hits()
        val searches = root.objOrNull("usage")?.objOrNull("server_tool_use_details")?.long("web_search_requests")
        if (hits.isEmpty() && (searches ?: 0L) == 0L) return WebSearchResponse.Unavailable("OpenRouter's model answered without searching")
        return WebSearchResponse.Results(hits, clock.nowMillis(), "Exa through OpenRouter")
    }
}
