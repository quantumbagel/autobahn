// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ConnectionTestTest {
    private val target = ProviderTarget("https://llm.example.test/v1/chat/completions", "model-x", streaming = false)

    private fun result(respond: () -> HttpResponse): Pair<ConnectionTestResult, RecordingHttp> {
        val http = RecordingHttp { respond() }
        var r: ConnectionTestResult? = null
        runTest { r = ConnectionTester(http).test(target, vault(TEST_KEY)) }
        return r!! to http
    }

    @Test
    fun `status and shape map to typed results`() {
        assertEquals(
            ConnectionTestResult.Ok,
            result { HttpResponse(200, """{"choices":[{"message":{"content":"pong"}}]}""") }.first
        )
        assertEquals(ConnectionTestResult.Malformed, result { HttpResponse(200, "<html>hello</html>") }.first)
        assertEquals(ConnectionTestResult.Malformed, result { HttpResponse(200, """{"data":[]}""") }.first)
        assertEquals(ConnectionTestResult.Unauthorized(401), result { HttpResponse(401, "{}") }.first)
        assertEquals(ConnectionTestResult.Unauthorized(403), result { HttpResponse(403, "{}") }.first)
        assertEquals(ConnectionTestResult.UnexpectedStatus(404), result { HttpResponse(404, "") }.first)
        assertEquals(ConnectionTestResult.UnexpectedStatus(429), result { HttpResponse(429, "") }.first)
    }

    @Test
    fun `network failures map to unreachable with a reason`() {
        assertEquals(
            ConnectionTestResult.Unreachable(Unreachable.NO_SUCH_HOST),
            result { throw UnknownHostException("llm.example.test") }.first
        )
        assertEquals(
            ConnectionTestResult.Unreachable(Unreachable.REFUSED),
            result { throw ConnectException("refused") }.first
        )
        assertEquals(
            ConnectionTestResult.Unreachable(Unreachable.TIMED_OUT),
            result { throw SocketTimeoutException() }.first
        )
        assertEquals(
            ConnectionTestResult.Unreachable(Unreachable.TLS),
            result { throw SSLHandshakeException("bad cert") }.first
        )
        assertEquals(ConnectionTestResult.Malformed, result { throw ResponseTooLargeException(10) }.first)
    }

    @Test
    fun `the result never echoes the key even when the server does`() {
        val (r, http) = result { HttpResponse(401, """{"error":"bad key $TEST_KEY"}""") }
        assertFalse(r.toString().contains(TEST_KEY))
        val sent = http.requests.single()
        assertEquals("Bearer $TEST_KEY", sent.headers["Authorization"])
        assertFalse(sent.toString().contains(TEST_KEY))
        assertFalse(sent.body.contains(TEST_KEY))
    }

    @Test
    fun `nothing is sent until endpoint, model and key are all there`() = runTest {
        val http = RecordingHttp()
        assertEquals(ConnectionTestResult.NotConfigured, ConnectionTester(http).test(null, vault(TEST_KEY)))
        assertEquals(
            ConnectionTestResult.NotConfigured,
            ConnectionTester(http).test(target.copy(model = ""), vault(TEST_KEY))
        )
        assertEquals(
            ConnectionTestResult.NotConfigured,
            ConnectionTester(http).test(target.copy(endpoint = "http://llm.example.test/"), vault(TEST_KEY))
        )
        assertEquals(ConnectionTestResult.NotConfigured, ConnectionTester(http).test(target, vault()))
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `the session's provider opens the key per request and fails plainly without one`() = runTest {
        val request = ModelRequest("system", emptyList(), emptyList(), ReplySettings(), JsonObject(emptyMap()))
        val http = RecordingHttp { HttpResponse(200, """{"choices":[{"message":{"content":"hello"}}]}""") }
        val events = ArrayList<ModelEvent>()
        VaultChatProvider(http, { target }, vault(TEST_KEY)).respond(request) { events += it }
        assertEquals(listOf(ModelEvent.TextDelta("hello"), ModelEvent.EndOfTurn), events)
        assertEquals("Bearer $TEST_KEY", http.requests.single().headers["Authorization"])

        val none = ArrayList<ModelEvent>()
        VaultChatProvider(http, { target }, vault()).respond(request) { none += it }
        assertEquals(FailureKind.AUTH, (none.single() as ModelEvent.Failure).kind)
        val unset = ArrayList<ModelEvent>()
        VaultChatProvider(http, { null }, vault(TEST_KEY)).respond(request) { unset += it }
        assertEquals(FailureKind.NOT_CONFIGURED, (unset.single() as ModelEvent.Failure).kind)
        assertEquals(1, http.requests.size)
    }
}
