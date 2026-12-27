// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SearchMode
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

internal fun garden(id: String, periods: String) = """{
    "id":"$id","displayName":{"text":"Garden $id"},"formattedAddress":"Test Square",
    "googleMapsUri":"https://maps.example.test/$id","regularOpeningHours":{"periods":$periods}
}"""

internal fun saturday(close: Int) = """[{"open":{"day":6,"hour":9,"minute":0},"close":{"day":6,"hour":$close,"minute":0}}]"""

class SearchServicesTest {
    private val clock = Clock { 123L }
    private val vaults = CredentialField.entries.associateWith { vault(TEST_KEY + it.name) }
    private val http = RecordingHttp()
    private var settings = AssistantSettings(enabled = true, webMode = SearchMode.DIRECT, placesMode = SearchMode.DIRECT)
    private val services = SearchServices(http, { settings }, vaults, clock)

    @Test
    fun `blank installs are off, legacy addresses stay custom and switching off survives reload`() = runTest {
        val kv = InMemoryKeyValueStore()
        assertEquals(SearchMode.OFF, AssistantSettingsStore(kv).state.value.webMode)
        kv.put("search.endpoint", "https://web.example.test/v1")
        val store = AssistantSettingsStore(kv)
        settings = store.state.value.copy(enabled = true)
        assertEquals(SearchMode.CUSTOM, settings.webMode)
        assertEquals(SearchMode.OFF, settings.placesMode)
        http.respond = { HttpResponse(200, """{"results":[]}""") }
        services.web.search("test", 1)
        assertEquals(settings.searchEndpoint, http.requests.single().url)
        assertEquals("Bearer " + TEST_KEY + "SEARCH_TOKEN", http.requests.single().headers["Authorization"])
        store.update { settings.copy(webMode = SearchMode.OFF) }
        settings = AssistantSettingsStore(kv).state.value
        assertFalse(services.web.available)
        assertTrue(services.web.search("test", 1) is WebSearchResponse.Unavailable)
        assertEquals(1, http.requests.size)
    }

    @Test
    fun `Tavily bounds text and hits, deduplicates and uses its own credential`() = runTest {
        val row = obj("title" to "A", "content" to "a".repeat(1400), "url" to "https://example.test/a")
        http.respond = { HttpResponse(200, obj("results" to listOf(
            obj("title" to "bad", "url" to "https:opaque"), obj("title" to "bad", "url" to "https://a@b.test"), row, row,
        )).toString()) }
        val result = services.web.search("clouds", Int.MAX_VALUE) as WebSearchResponse.Results
        assertEquals(800, result.hits.single().snippet.length)
        assertEquals(123L, result.retrievedAtMs)
        val request = http.requests.single()
        assertEquals("https://api.tavily.com/search", request.url)
        assertEquals("Bearer " + TEST_KEY + "TAVILY_KEY", request.headers["Authorization"])
        assertEquals(obj("query" to "clouds", "search_depth" to "basic", "max_results" to 8,
            "include_answer" to false, "include_raw_content" to false), AssistantJson.parseToJsonElement(request.body))
        assertFalse(request.toString().contains(TEST_KEY))
        assertFalse(request.body.contains(TEST_KEY))
    }

    @Test
    fun `places sends text and page size only, maps week rollover, always open and invalid periods`() = runTest {
        val midnight = """[{"open":{"day":6,"hour":22,"minute":0},"close":{"day":0,"hour":1,"minute":30}}]"""
        val always = """[{"open":{"day":0,"hour":0,"minute":0}}]"""
        val rows = listOf(garden("late", midnight), garden("all", always), garden("bad", saturday(25)),
            garden("normal", saturday(17)), garden("late", always), "{}")
        http.respond = { HttpResponse(200, """{"places":[${rows.joinToString()}]}""") }
        val result = services.places.search("gardens", "Test City", 30) as PlacesResponse.Results
        val request = http.requests.single()
        assertEquals("https://places.googleapis.com/v1/places:searchText", request.url)
        assertEquals(TEST_KEY + "GOOGLE_PLACES_KEY", request.headers["X-Goog-Api-Key"])
        assertNull(request.headers["Authorization"])
        assertEquals("places.id,places.displayName,places.formattedAddress,places.googleMapsUri,places.regularOpeningHours.periods",
            request.headers["X-Goog-FieldMask"])
        assertEquals(obj("textQuery" to "gardens in Test City", "pageSize" to 20), AssistantJson.parseToJsonElement(request.body))
        assertFalse(request.toString().contains(TEST_KEY))
        assertEquals(listOf("late", "all", "bad", "normal"), result.places.map { it.id })
        fun closes(index: Int, day: DayOfWeek) = (result.places[index].hours!!.on(day) as DayHours.Open).closesMin
        assertEquals(1530, closes(0, DayOfWeek.SATURDAY))
        assertEquals(90, closes(0, DayOfWeek.SUNDAY))
        assertEquals(1440, closes(1, DayOfWeek.WEDNESDAY))
        assertNull(result.places[2].hours)
        assertEquals(DayHours.Closed, result.places[3].hours!!.on(DayOfWeek.SUNDAY))
        assertEquals(1020, closes(3, DayOfWeek.SATURDAY))
    }

    @Test
    fun `errors are not empty results or fallbacks and error bodies stay private`() = runTest {
        settings = settings.copy(searchEndpoint = "https://custom.example.test/", placesEndpoint = "https://other.example.test/")
        for (status in listOf(401, 403, 429, 503, 200)) {
            http.respond = { HttpResponse(status, """{"error":"$TEST_KEY"}""") }
            val failure = services.web.search("test", 1) as WebSearchResponse.Unavailable
            assertFalse(failure.reason.contains(TEST_KEY))
            assertTrue(services.places.search("test", null, 1) is PlacesResponse.Unavailable)
        }
        assertEquals(10, http.requests.size)
        assertTrue(http.requests.none { it.url.contains("example.test") })
        http.respond = { HttpResponse(200, "{}") }
        assertTrue((services.places.search("test", null, 1) as PlacesResponse.Results).places.isEmpty())
    }

    @Test
    fun `missing keys and excessive queries cannot send`() = runTest {
        services.web.search("w".repeat(401), 1)
        services.places.search("gardens", "x".repeat(161), 1)
        services.places.search(" ", null, 1)
        vaults.getValue(CredentialField.TAVILY_KEY).remove()
        vaults.getValue(CredentialField.GOOGLE_PLACES_KEY).remove()
        assertFalse(services.web.available)
        assertFalse(services.places.available)
        services.web.search("test", 1)
        services.places.search("test", null, 1)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `a stalled exchange times out and caller cancellation is not swallowed`() = runTest {
        val stalled = object : HttpPort by http {
            override suspend fun post(request: HttpRequest): HttpResponse = awaitCancellation()
        }
        val bounded = SearchServices(stalled, { settings }, vaults, clock)
        assertTrue((bounded.web.search("test", 1) as WebSearchResponse.Unavailable).reason.contains("timed out"))
        http.respond = { throw CancellationException() }
        assertTrue(runCatching { services.places.search("test", null, 1) }.exceptionOrNull() is CancellationException)
    }
}
