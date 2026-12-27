// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.resource
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import java.time.DayOfWeek

class JsonEndpointsTest {
    private val clock = Clock { 1_800_000_000_000 }
    private val endpoint = "https://search.example.test/api"

    @Test
    fun `web search parses the documented answer and drops what it cannot trust`() = runTest {
        val http = RecordingHttp { HttpResponse(200, resource("/fixtures/web-ok.json")) }
        val web = JsonWebSearch(http, { endpoint }, null, clock)
        assertTrue(web.available)
        val r = web.search("why do leaves turn red", 5) as WebSearchResponse.Results
        assertEquals("example-metasearch", r.service)
        assertEquals(clock.nowMillis(), r.retrievedAtMs)
        assertEquals(
            listOf("https://botany.example.org/leaves", "https://plants.example.net/pigments"),
            r.hits.map { it.url })
        assertEquals(1_790_000_000_000, r.hits[1].publishedAtMs)
        assertEquals(java.time.Instant.parse("2026-10-01T08:00:00Z").toEpochMilli(), r.hits[0].publishedAtMs)
        assertEquals("", r.hits[1].snippet)

        val sent = http.requests.single()
        assertEquals(endpoint, sent.url)
        val body = AssistantJson.parseToJsonElement(sent.body) as JsonObject
        assertEquals(JsonPrimitive("why do leaves turn red"), body["query"])
        assertEquals(JsonPrimitive(5), body["limit"])
        assertNull("no token configured, no header", sent.headers["Authorization"])
    }

    @Test
    fun `nothing configured is a plain not-configured answer and no request`() = runTest {
        val http = RecordingHttp()
        val web = JsonWebSearch(http, { "" }, null, clock)
        assertFalse(web.available)
        assertEquals(WebSearchResponse.Unavailable(JsonWebSearch.NOT_CONFIGURED), web.search("q", 3))
        val places = JsonPlaces(http, { null }, null, clock)
        assertFalse(places.available)
        assertEquals(PlacesResponse.Unavailable(JsonPlaces.NOT_CONFIGURED), places.search("q", null, 3))
        val insecure = JsonWebSearch(http, { "http://search.example.test/" }, null, clock)
        assertFalse(insecure.available)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `failures and malformed answers say what went wrong`() = runTest {
        fun web(respond: () -> HttpResponse) = JsonWebSearch(RecordingHttp { respond() }, { endpoint }, null, clock)
        assertEquals(
            WebSearchResponse.Unavailable("the web search service answered with an error"),
            web { HttpResponse(502, "") }.search("q", 3),
        )
        assertEquals(
            WebSearchResponse.Unavailable("the web search service's answer wasn't in the expected format"),
            web { HttpResponse(200, resource("/fixtures/web-malformed.txt")) }.search("q", 3),
        )
        assertEquals(
            WebSearchResponse.Unavailable("the web search service's answer has no results"),
            web { HttpResponse(200, resource("/fixtures/web-no-results.json")) }.search("q", 3),
        )
        assertEquals(
            WebSearchResponse.Unavailable("couldn't reach the web search service (the address wasn't found)"),
            web { throw UnknownHostException("search.example.test") }.search("q", 3),
        )
    }

    @Test
    fun `an optional token is sent as a bearer header and never in the body`() = runTest {
        val http = RecordingHttp { HttpResponse(200, """{"places":[]}""") }
        JsonPlaces(http, { endpoint }, vault(TEST_KEY), clock).search("gardens", "Columbus, Ohio", 4)
        val sent = http.requests.single()
        assertEquals("Bearer $TEST_KEY", sent.headers["Authorization"])
        assertFalse(sent.body.contains(TEST_KEY))
        val body = AssistantJson.parseToJsonElement(sent.body) as JsonObject
        assertEquals(JsonPrimitive("Columbus, Ohio"), body["near"])
    }

    @Test
    fun `places parse structured hours, keep unknown days unknown and drop records without id or source`() = runTest {
        val http = RecordingHttp { HttpResponse(200, resource("/fixtures/places-ok.json")) }
        val r = JsonPlaces(http, { endpoint }, null, clock).search(
            "botanical gardens",
            "Columbus, Ohio",
            10
        ) as PlacesResponse.Results
        assertEquals("example-places-proxy", r.service)
        assertEquals(listOf("garden-a", "garden-b", "garden-c"), r.places.map { it.id })

        val a = r.places[0]
        assertEquals(39.96, a.latitude!!, 0.0)
        assertEquals(-83.00, a.longitude!!, 0.0)
        assertEquals("garden", a.category)
        assertEquals(DayHours.Open(listOf(OpenInterval(540, 1020))), a.hours!!.on(DayOfWeek.SATURDAY))
        assertEquals(DayHours.Closed, a.hours!!.on(DayOfWeek.SUNDAY))
        assertNull("\"unknown\" stays unknown", a.hours!!.on(DayOfWeek.MONDAY))
        assertNull("absent stays unknown", a.hours!!.on(DayOfWeek.TUESDAY))

        val b = r.places[1].hours!!
        assertEquals(DayHours.Open(listOf(OpenInterval(600, 1200), OpenInterval(1260, 1500))), b.on(DayOfWeek.SATURDAY))
        assertNull("an interval ending before it starts (no +1) is malformed: unknown", b.on(DayOfWeek.FRIDAY))
        assertNull("opening at 24:00 is malformed: unknown", b.on(DayOfWeek.THURSDAY))
        assertNull("open with no interval: unknown", b.on(DayOfWeek.WEDNESDAY))
        assertNull("a bare string is not the contract: unknown", b.on(DayOfWeek.TUESDAY))
        assertNull(r.places[1].latitude)

        val c = r.places[2]
        assertNull("no hours object at all", c.hours)
        assertNull("an out-of-range latitude is dropped with its longitude", c.latitude)
        assertNull(c.longitude)
        assertEquals("", c.address)
    }

    @Test
    fun `the limit is honoured`() = runTest {
        val http = RecordingHttp { HttpResponse(200, resource("/fixtures/places-ok.json")) }
        val r = JsonPlaces(http, { endpoint }, null, clock).search("gardens", null, 1) as PlacesResponse.Results
        assertEquals(1, r.places.size)
    }
}
