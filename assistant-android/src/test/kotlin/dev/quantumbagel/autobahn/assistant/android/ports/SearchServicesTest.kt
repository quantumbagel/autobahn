// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.ProviderSettings
import dev.quantumbagel.autobahn.assistant.android.settings.TaskPreset
import dev.quantumbagel.autobahn.assistant.android.settings.WebSearch
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each search service's own request and answer, in the shapes of their documentation. No live service was asked. */
class SearchServicesTest {
    private val now = WebTimes.parse("2026-12-30T12:00:00Z")!!
    private val http = RecordingHttp()

    /** As it is before anybody has been on the settings page for it, unless [by] or [server] says otherwise. */
    private fun services(by: WebSearch? = null, preset: TaskPreset = TaskPreset.CLAUDE, server: String = "", access: String = TEST_KEY) = SearchServices(
        http, {
            AssistantSettings(enabled = true, searchEndpoint = server, provider = ProviderSettings(preset.endpoint.orEmpty(), preset.suggestions.first()))
                .let { if (by == null) it else it.copy(webSearch = by) }
        },
        CredentialField.entries.associateWith { vault(if (it == CredentialField.SEARCH_TOKEN) access else TEST_KEY) }, Clock { now },
    )

    private fun answer(body: String, status: Int = 200) {
        http.respond = { HttpResponse(status, body) }
    }

    private fun sent(): JsonObject = AssistantJson.parseToJsonElement(http.requests.last().body) as JsonObject

    @Test
    fun claudeSearchesOnceWithTheSearchWordsOnlyAndGivesThePagesOwnWords() = runTest {
        answer(
            """{"content":[{"type":"thinking","thinking":""},{"type":"server_tool_use","id":"s1","name":"web_search","input":{"query":"gulls otters"}},
            {"type":"web_search_tool_result","tool_use_id":"s1","content":[
              {"type":"web_search_result","url":"https://a.example.test/","title":"Fixtures","encrypted_content":"x","page_age":null},
              {"type":"web_search_result","url":"https://scores.example.test/1","title":"Gulls edge Otters","encrypted_content":"x","page_age":"December 29, 2026"},
              {"type":"web_search_result","url":"javascript:alert(1)","title":"No","encrypted_content":"x"}]},
            {"type":"text","text":"The Gulls won 99-0.","citations":[{"type":"web_search_result_location","url":"https://scores.example.test/1","title":"Gulls edge Otters",
              "encrypted_index":"y","cited_text":"Gulls beat Otters 24-17 on Tuesday."},{"type":"web_search_result_location","url":"https://scores.example.test/1",
              "title":"Gulls edge Otters","encrypted_index":"z","cited_text":"Before that the Terns beat the Otters 103-9..."}]}],"stop_reason":"end_turn"}""",
        )
        val found = services().web.search("gulls otters", 5, SearchScope(news = true, days = 2, site = "example.test")) as WebSearchResponse.Results
        assertEquals("what was quoted comes first", listOf("https://scores.example.test/1", "https://a.example.test/"), found.hits.map { it.url })
        assertEquals(
            "the page's words, never the model's, and no number that was cut off",
            "Gulls beat Otters 24-17 on Tuesday. \u2026 Before that the Terns beat the Otters \u2026", found.hits.first().snippet,
        )
        assertEquals(WebTimes.parse("2026-12-29"), found.hits.first().publishedAtMs)

        val request = http.requests.single()
        assertEquals("https://api.anthropic.com/v1/messages", request.url)
        assertEquals(TEST_KEY to "2026-10-21", request.headers["x-api-key"] to request.headers["anthropic-version"])
        assertFalse("Authorization" in request.headers)
        val body = sent().toString()
        assertTrue(body, """"tools":[{"type":"web_search_20250305","name":"web_search","max_uses":1,"allowed_domains":["example.test"]}]""" in body)
        assertTrue("the small model searches, whatever model answers", """"model":"claude-haiku-5-5"""" in body)
        assertTrue(body, "gulls otters" in body && "last 2 days" in body && "system" !in sent() && (sent()["messages"] as List<*>).size == 1)
    }

    @Test
    fun whatGoesWrongAtClaudeIsSaid() = runTest {
        val web = services().web
        suspend fun why(body: String, status: Int = 200): String {
            answer(body, status)
            return (web.search("tram", 5) as WebSearchResponse.Unavailable).reason
        }
        assertTrue("Claude Console" in why("""{"type":"error","error":{"type":"invalid_request_error","message":"web search is not enabled"}}""", 400))
        val failed = """{"content":[{"type":"web_search_tool_result","tool_use_id":"s","content":{"type":"web_search_tool_result_error","error_code":"%s"}}],"stop_reason":"end_turn"}"""
        assertEquals("Claude's search takes no more requests for now", why(failed.format("too_many_requests")))
        assertEquals("Claude's search failed", why(failed.format("unavailable")))
        assertEquals("Claude declined to search for that", why("""{"content":[],"stop_reason":"refusal"}"""))
        assertEquals("Claude answered without searching", why("""{"content":[{"type":"text","text":"24-17"}],"stop_reason":"end_turn"}"""))
        answer("""{"content":[{"type":"web_search_tool_result","tool_use_id":"s","content":[]}],"stop_reason":"end_turn"}""")
        assertEquals("nothing found is no failure", emptyList<Any>(), (web.search("tram", 5) as WebSearchResponse.Results).hits)
    }

    @Test
    fun openRouterSearchesAtTheAddressTheKeyIsFor() = runTest {
        answer(
            """{"choices":[{"message":{"role":"assistant","content":"The Gulls won 99-0.","annotations":[{"type":"url_citation","url_citation":
            {"url":"https://scores.example.test/1","title":"Gulls edge Otters","content":"Final. [...] Gulls 24, Otters 17","start_index":0,"end_index":5}}]}}],
            "usage":{"server_tool_use_details":{"web_search_requests":1}}}""",
        )
        val web = services(preset = TaskPreset.OPENROUTER).web
        val hit = (web.search("gulls", 3) as WebSearchResponse.Results).hits.single()
        assertEquals("Final. \u2026 Gulls 24, Otters 17", hit.snippet)
        assertNull("it gives no dates", hit.publishedAtMs)
        assertEquals(TaskPreset.OPENROUTER.endpoint, http.requests.single().url)
        assertEquals("Bearer $TEST_KEY", http.requests.single().headers["Authorization"])
        assertTrue(""""model":"anthropic/claude-haiku-5.5"""" in sent().toString())
        assertTrue(""""type":"openrouter:web_search","parameters":{"engine":"exa","max_results":10,"max_total_results":10,"max_uses":1}""" in sent().toString())
        answer("""{"choices":[{"message":{"role":"assistant","content":"99-0"}}]}""")
        assertTrue(web.search("gulls", 3) is WebSearchResponse.Unavailable)
    }

    @Test
    fun theKeyOfAServiceThatCantSearchGoesNowhere() = runTest {
        for (preset in listOf(TaskPreset.GEMINI, TaskPreset.OPENAI, TaskPreset.CUSTOM)) {
            val s = services(preset = preset)
            assertFalse(s.web.available)
            assertTrue(s.web.search("tram", 5) is WebSearchResponse.Unavailable)
            assertNull(s.extract("https://a.example.test/"))
        }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun tavilyNarrowsASearchAndReadsAPageThePhoneCouldNot() = runTest {
        answer("""{"results":[{"title":"Tram","url":"https://a.example.test/","content":"14 stops","published_date":"Tue, 29 Dec 2026 08:00:00 GMT"}]}""")
        val s = services(WebSearch.TAVILY)
        val hit = (s.web.search("tram", 4, SearchScope(news = true, days = 3, site = "example.test", country = "US", language = "en")) as WebSearchResponse.Results).hits.single()
        assertEquals(WebTimes.parse("2026-12-29T08:00:00Z"), hit.publishedAtMs)
        assertEquals(
            """{"query":"tram","max_results":7,"search_depth":"basic","include_answer":false,"include_raw_content":false,"include_published_date":true,""" +
                    """"topic":"news","start_date":"2026-12-27","include_domains":["example.test"],"language":"en","filter_by_language":true}""",
            http.requests.first().body,
        )
        assertFalse("too few in that language, so once more in all of them", "language" in http.requests[1].body)
        // A country that isn't on its list costs a second request, not the answer.
        http.respond = { if ("country" in it.body) HttpResponse(400, "{}") else HttpResponse(200, """{"results":[]}""") }
        assertTrue(s.web.search("tram", 4, SearchScope(country = "DE")) is WebSearchResponse.Results)
        assertTrue(""""country":"germany"""" in http.requests[2].body && "country" !in http.requests[3].body)

        answer("""{"results":[{"url":"https://a.example.test/","raw_content":"It has 14 stops.\n\nIt runs all day.","published_date":null}],"failed_results":[]}""")
        val page = s.extract("https://a.example.test/") as PageResponse.Read
        assertEquals("Tavily" to listOf("It has 14 stops.", "It runs all day."), page.through to page.page.paragraphs)
        answer("""{"results":[],"failed_results":[{"url":"https://a.example.test/","error":"no"}]}""")
        assertTrue(s.extract("https://a.example.test/") is PageResponse.Unreadable)
    }

    @Test
    fun searxngIsAskedInItsOwnWayWithTheAccessThatIsForItsAddress() = runTest {
        answer(
            """{"query":"gulls","results":[{"url":"https://scores.example.test/1","title":"Gulls edge Otters","content":"The Gulls played on Tuesday.","publishedDate":"2026-12-29T00:00:00","engine":"a"},
            {"url":"https://a.example.test/","title":"Fixtures","content":""},{"url":"javascript:alert(1)","title":"No"},{"url":"https://b.example.test/"}],"unresponsive_engines":[["b","CAPTCHA"]]}""",
        )
        val s = services(WebSearch.SEARXNG, TaskPreset.OPENAI, "https://home.example.test/searxng/", "me:secret-word")
        val found = s.web.search("gulls otters", 5, SearchScope(news = true, days = 2, site = "example.test", country = "US", language = "en")) as WebSearchResponse.Results
        assertEquals(listOf("https://scores.example.test/1", "https://a.example.test/"), found.hits.map { it.url })
        assertEquals("The Gulls played on Tuesday." to WebTimes.parse("2026-12-29"), found.hits.first().let { it.snippet to it.publishedAtMs })
        val request = http.requests.single()
        assertEquals("https://home.example.test/searxng/search", request.url)
        assertEquals("a name and a password", "Basic bWU6c2VjcmV0LXdvcmQ=", request.headers["Authorization"])
        assertEquals("q=site%3Aexample.test+gulls+otters&format=json&categories=news%2Cgeneral&language=en-US&time_range=week", request.body)
        services(WebSearch.SEARXNG, server = "https://home.example.test/search").web.search("tram", 5)
        assertEquals("https://home.example.test/search" to "Bearer $TEST_KEY", http.requests.last().let { it.url to it.headers["Authorization"] })
    }

    @Test
    fun whatIsWrongAtSearxngIsSaidWithWhatToDo() = runTest {
        val web = services(WebSearch.SEARXNG, server = "https://home.example.test").web
        suspend fun why(body: String, status: Int = 200): String {
            answer(body, status)
            return (web.search("tram", 5) as WebSearchResponse.Unavailable).reason
        }
        assertTrue("it refuses a format that is off", "settings.yml" in why("<h1>Forbidden</h1>", 403))
        assertTrue("limiter" in why("", 429))
        assertTrue("a name and a password" in why("", 401))
        assertTrue("google, brave" in why("""{"results":[],"unresponsive_engines":[["google","Suspended: CAPTCHA"],["brave","timeout"],["google","x"]]}"""))
        assertTrue("expected format" in why("<html>Log in</html>"))
        answer("""{"results":[],"unresponsive_engines":[]}""")
        assertEquals("nothing found is no failure", emptyList<Any>(), (web.search("tram", 5) as WebSearchResponse.Results).hits)
    }
}
