// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-25: "Test connection" tests what turns need: a request with a tool. */
class ConnectionToolsTest {
    private val target = ProviderTarget("https://llm.example.test/v1/chat/completions", "model-x", streaming = false)

    private fun test(respond: HttpResponse): Pair<ConnectionTestResult, RecordingHttp> {
        val http = RecordingHttp { respond }
        var r: ConnectionTestResult? = null
        runTest { r = ConnectionTester(http).test(target, vault(TEST_KEY)) }
        return r!! to http
    }

    @Test
    fun `the test request declares a tool`() {
        val (r, http) = test(HttpResponse(200, """{"choices":[{"message":{"content":"pong"}}]}"""))
        assertEquals(ConnectionTestResult.Ok, r)
        val body = AssistantJson.parseToJsonElement(http.requests.single().body) as JsonObject
        assertEquals(1, (body["tools"] as JsonArray).size)
    }

    @Test
    fun `a model that refuses tools is reported as such, other refusals are not`() {
        val refused = """{"error":{"message":"This model does not support tools","type":"invalid_request_error","param":"tools"}}"""
        assertEquals(ConnectionTestResult.ToolsRefused(400), test(HttpResponse(400, refused)).first)
        assertEquals(ConnectionTestResult.ToolsRefused(422), test(HttpResponse(422, """{"error":"function calling is not enabled"}""")).first)
        assertEquals(ConnectionTestResult.UnexpectedStatus(400), test(HttpResponse(400, """{"error":{"message":"bad model id"}}""")).first)
        assertEquals(ConnectionTestResult.UnexpectedStatus(404), test(HttpResponse(404, """{"error":{"message":"no such tool route"}}""")).first)
        assertTrue(test(HttpResponse(401, "{}")).first is ConnectionTestResult.Unauthorized)
    }
}
