// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.integration

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.integration.LoopbackServer.Full
import dev.quantumbagel.autobahn.assistant.android.integration.LoopbackServer.Silent
import dev.quantumbagel.autobahn.assistant.android.ports.JsonPlaces
import dev.quantumbagel.autobahn.assistant.android.ports.JsonWebSearch
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.HttpLimits
import dev.quantumbagel.autobahn.assistant.android.provider.UrlConnectionHttpPort
import dev.quantumbagel.autobahn.assistant.android.resource
import dev.quantumbagel.autobahn.assistant.fake.FixedToday
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

/**
 * The production search and places clients (`JsonWebSearch`, `JsonPlaces`) over the production `UrlConnectionHttpPort`,
 * against [LoopbackServer] on 127.0.0.1. The contract they speak is Autobahn's own (assistant-android README); no
 * public service speaks it, so these fixtures are synthetic.
 */
class SearchLoopbackTest {
    private val clock = Clock { 1_000_000L }
    private val token = "synthetic-search-token-0000"

    private fun loopback(block: suspend CoroutineScope.(LoopbackServer) -> Unit) = runBlocking {
        LoopbackServer().use { server -> withTimeout(15_000) { block(server) } }
    }

    private fun http(read: Int = 3_000) = UrlConnectionHttpPort(HttpLimits(connectTimeoutMs = 2_000, readTimeoutMs = read))

    private fun tokenVault(): CredentialVault = CredentialVault(MemoryStorage(), FakeCipher()).also { it.set(token) }

    @Test
    fun webBodyHeadersAndMappingAndTheDisclosedOutputKeepsOutsideTextInData() = loopback { server ->
        server.enqueue(Full(200, resource("/fixtures/web-ok.json")), Full(200, resource("/fixtures/web-ok.json")))
        val plain = JsonWebSearch(http(), { server.url("/search") }, null, clock).search("why do leaves turn red", 5)
        assertTrue(plain is WebSearchResponse.Results)
        val first = server.requests[0]
        assertEquals("/search", first.path)
        assertEquals(setOf("query", "limit"), first.json.keys)
        assertEquals("application/json", first.headers["content-type"])
        assertEquals("application/json", first.headers["accept"])
        assertNull("no token, no Authorization", first.headers["authorization"])

        // Through the real session and tool: titles and snippets go to the provider inside a data envelope only.
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), VehicleClock { 0 }), VehicleClock { 0 })
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
        try {
            val session = AssistantSession(
                ScriptedProvider().enqueue(
                    ScriptedProvider.call("web_search", obj("query" to "leaves red")), ScriptedProvider.say("Found."),
                ),
                StandardTools.registry(
                    StandardPorts(web = JsonWebSearch(http(), { server.url("/search") }, tokenVault(), clock), today = FixedToday(DayOfWeek.SATURDAY)),
                    clock, monitor, null, null, null,
                ),
                monitor, ScriptedConfirmations(), clock, scope,
            )
            val out = session.submit(UserInput.Typed("why do leaves turn red"))
            assertEquals(ResultStatus.OK, out.executions.single().result.status)
            assertEquals("Bearer $token", server.requests[1].headers["authorization"])
            val disclosed = session.messages.filterIsInstance<ModelMessage.ToolOutput>().single().content
            val item = (disclosed["items"] as JsonArray).first() as JsonObject
            val data = item["data"] as JsonObject
            assertTrue(data.keys.containsAll(setOf("title", "url", "notice")))
            assertFalse("outside text is not in trusted fields", (item["fields"] as? JsonObject)?.keys.orEmpty().contains("title"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun placesBodyHasNoLocationAndHoursAreParsed() = loopback { server ->
        server.enqueue(Full(200, resource("/fixtures/places-ok.json")), Full(200, resource("/fixtures/places-ok.json")))
        val places = JsonPlaces(http(), { server.url("/places") }, null, clock)
        val r = places.search("botanical gardens", "Columbus, Ohio", 10) as PlacesResponse.Results
        assertTrue(r.places.isNotEmpty())
        assertTrue(r.places.any { it.hours != null })
        places.search("garden", null, 10)
        for (req in server.requests) {
            assertEquals(setOf("query", "near", "limit"), req.json.keys)
            val body = req.body.lowercase()
            assertFalse("never coordinates", body.contains("lat") || body.contains("lon"))
        }
        assertEquals(JsonPrimitive("Columbus, Ohio"), server.requests[0].json["near"])
        assertEquals(JsonNull, server.requests[1].json["near"])
    }

    @Test
    fun errorsAreUnavailableWithAReasonAndSentOnce() {
        val cases = listOf(
            Full(500, "{}"), Full(200, "not json"), Full(200, """{"service":"x"}"""), Silent,
            Full(200, ByteArray(5 * 1024 * 1024) { ' '.code.toByte() }),
        )
        for (reply in cases) loopback { server ->
            server.enqueue(reply)
            val web = JsonWebSearch(http(read = 300), { server.url("/search") }, null, clock).search("q", 5)
            assertTrue("$reply: $web", web is WebSearchResponse.Unavailable && web.reason.isNotBlank())
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun notConfiguredOrAnUnreadableTokenMakesNoConnection() = loopback { server ->
        assertTrue(JsonWebSearch(http(), { "" }, null, clock).search("q", 5) is WebSearchResponse.Unavailable)
        assertTrue(JsonPlaces(http(), { null }, null, clock).search("q", null, 5) is PlacesResponse.Unavailable)
        assertTrue("remote plain http is refused", JsonWebSearch(http(), { "http://search.example.test/x" }, null, clock).search("q", 5) is WebSearchResponse.Unavailable)
        val cipher = FakeCipher()
        val broken = CredentialVault(MemoryStorage(), cipher).also { it.set(token) }
        cipher.broken = true
        broken.use { it.reveal() } // the vault now knows it cannot be opened
        val r = JsonWebSearch(http(), { server.url("/search") }, broken, clock).search("q", 5)
        assertTrue(r is WebSearchResponse.Unavailable && r.reason.contains("token"))
        assertEquals(0, server.connections.get())
    }

    @Test
    fun cancellingASlowSearchClosesTheSocket() = loopback { server ->
        server.enqueue(Silent)
        val search = async(Dispatchers.Default) { JsonWebSearch(http(read = 10_000), { server.url("/search") }, null, clock).search("q", 5) }
        assertTrue(withContext(Dispatchers.IO) { server.awaitRequest() })
        search.cancel()
        assertTrue("the server saw the client close", withContext(Dispatchers.IO) { server.awaitClientClose() })
    }

    @Suppress("unused")
    private fun json(text: String): JsonObject = AssistantJson.parseToJsonElement(text) as JsonObject
}
