// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.integration

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTester
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.HttpLimits
import dev.quantumbagel.autobahn.assistant.android.provider.ProviderTarget
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.UrlConnectionHttpPort
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.android.settings.ProviderSettings
import dev.quantumbagel.autobahn.assistant.android.settings.TaskPreset
import dev.quantumbagel.autobahn.assistant.android.settings.retirement
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.DONE
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.delta
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.finish
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.sse
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.text
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Companion.toolCalls
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Full
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Part
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Silent
import dev.quantumbagel.autobahn.assistant.fake.LoopbackServer.Stream
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The production provider path end to end on this machine only: `VaultChatProvider` over `ChatCompletionsProvider` over
 * `UrlConnectionHttpPort`, against [LoopbackServer] on 127.0.0.1, inside the real session, tools, `:core` and `:vehicle`
 * of `:assistant`'s rig. The fakes are limited to the Android ports a JVM cannot have (audio, packages, intents). Real
 * time with small bounds, because the waits are real socket I/O; every wait is bounded.
 *
 * Not covered here, because the JVM cannot host it: Android's cleartext policy (it applies on a device only; the
 * debug config is checked by `CleartextPolicyTest` and on a device by the README's check) and TLS to a real provider.
 */
class ProviderLoopbackTest {
    private class Live(val server: LoopbackServer, val rig: AssistantRig, val scope: CoroutineScope)

    private fun loopback(
        streaming: Boolean = false,
        limits: SessionLimits = SessionLimits(providerTimeoutMs = 8_000, turnTimeoutMs = 15_000),
        http: HttpLimits = HttpLimits(connectTimeoutMs = 2_000, readTimeoutMs = 5_000),
        key: CredentialVault = vault(TEST_KEY),
        endpoint: (LoopbackServer) -> String = { it.url() },
        screen: List<String> = listOf("tile:clock", "tile:media"),
        model: String = "test-model",
        block: suspend Live.() -> Unit,
    ) = runBlocking {
        LoopbackServer().use { server ->
            val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
            try {
                val provider = VaultChatProvider(UrlConnectionHttpPort(http), { ProviderTarget(endpoint(server), model, streaming) }, key)
                val rig = AssistantRig(
                    now = System::currentTimeMillis, scope = scope, provider = provider, limits = limits,
                    initialScreen = { Screens.row(screen, it) },
                )
                rig.park()
                withTimeout(20_000) { Live(server, rig, scope).block() }
            } finally {
                scope.cancel()
            }
        }
    }

    private suspend fun Live.ask(words: String): TurnOutcome = rig.session.submit(UserInput.Typed(words))

    private fun messages(r: LoopbackServer.Request): JsonArray = r.json["messages"] as JsonArray

    // 1
    @Test
    fun nonStreamedTextReplyReachesTheTurnWithTheKeyToolsAndContext() = loopback {
        server.enqueue(Full(200, text("Hello from the loopback model.")))
        val out = ask("hello")
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("Hello from the loopback model.", out.reply)
        val r = server.requests.single()
        assertEquals("POST", r.method)
        assertEquals("/v1/chat/completions", r.path)
        assertEquals("Bearer $TEST_KEY", r.headers["authorization"])
        assertEquals("test-model", r.json["model"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), r.json["stream"])
        assertEquals(JsonPrimitive("auto"), r.json["tool_choice"])
        assertNull("some servers refuse a field they don't know", r.json["reasoning_effort"])
        val tools = (r.json["tools"] as JsonArray).map { ((it as JsonObject)["function"] as JsonObject)["name"]!!.jsonPrimitive.content }
        assertTrue(tools.toString(), "window_place" in tools && "automation_propose" in tools && "more_tools" !in tools)
        val m = messages(r)
        val contextIndex = m.indexOfFirst { (it as JsonObject)["content"]?.jsonPrimitive?.content?.contains("autobahn_context_data") == true }
        assertEquals("the context message is right before the newest user message", m.size - 2, contextIndex)
        assertEquals("hello", (m.last() as JsonObject)["content"]!!.jsonPrimitive.content)
    }

    // 2 and the full turn: question, tool call, tool result, answer
    @Test
    fun aToolCallRunsTheRealToolAndItsOutputIsSentBack() = loopback(screen = listOf("tile:clock")) {
        server.enqueue(
            Full(200, toolCalls(Triple("call_a1", "window_place", """{"app":"tile:trip","beside":"p1"}"""))),
            Full(200, text("The trip is next to the clock.")),
        )
        val out = ask("put the trip next to the clock")
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("The trip is next to the clock.", out.reply)
        assertTrue(rig.editor.live.layout.panes.any { (it.content as? PaneContent.Tile)?.tileId == "trip" })
        val second = messages(server.requests[1])
        val tool = second.map { it as JsonObject }.single { it["role"]?.jsonPrimitive?.content == "tool" }
        assertEquals("call_a1", tool["tool_call_id"]!!.jsonPrimitive.content)
        val content = dev.quantumbagel.autobahn.assistant.json.AssistantJson.parseToJsonElement(tool["content"]!!.jsonPrimitive.content) as JsonObject
        assertEquals("ok", content["status"]!!.jsonPrimitive.content)
        assertEquals(rig.editor.live.revision.toString(), (content["facts"] as JsonObject)["revision"]!!.jsonPrimitive.content)
    }

    // 3
    @Test
    fun streamedTextArrivesWhileTheStreamIsStillOpen() = loopback(streaming = true) {
        val firstSeen = CountDownLatch(1)
        rig.session.addReplyTextListener { firstSeen.countDown() }
        server.enqueue(Stream(listOf(Part(delta("Checking ")), Part(delta("the map.") + finish("stop") + DONE, after = firstSeen))))
        val out = ask("what is on the map")
        assertEquals("Checking the map.", out.reply)
        assertEquals(0L, firstSeen.count)
    }

    // 4
    @Test
    fun utf8SplitAcrossWritesArrivesExactly() = loopback(streaming = true) {
        val bytes = (delta("Grüße 🚗") + finish("stop")).toByteArray(Charsets.UTF_8)
        val u = bytes.indexOfFirst { it == 0xC3.toByte() } + 1 // inside ü
        val car = bytes.indexOfFirst { it == 0xF0.toByte() } + 2 // inside the four bytes of 🚗
        server.enqueue(Stream(listOf(Part(bytes.copyOfRange(0, u)), Part(bytes.copyOfRange(u, car)), Part(bytes.copyOfRange(car, bytes.size)))))
        assertEquals("Grüße 🚗", ask("greet me").reply)
    }

    // 5
    @Test
    fun commentsEventLinesAndCrlfAreIgnored() = loopback(streaming = true) {
        val body = ": ping\r\nevent: completion\r\n" + delta("A").replace("\n", "\r\n") + ": keep-alive\r\n\r\n" +
            finish("stop").replace("\n", "\r\n") + DONE.replace("\n", "\r\n")
        server.enqueue(Stream(listOf(Part(body))))
        assertEquals("A", ask("letter").reply)
    }

    // 6
    @Test
    fun streamedToolCallFragmentsWrittenSevenBytesAtATimeAssembleAndRunOnce() = loopback(streaming = true, screen = listOf("tile:clock")) {
        val stream = sse("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_s1","type":"function","function":{"name":"window_place","arguments":""}}]}}]}""") +
            sse("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"app\":\"tile:"}}]}}]}""") +
            sse("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"trip\",\"beside\":\"p1\"}"}}]}}]}""") +
            finish("tool_calls") + DONE
        val bytes = stream.toByteArray()
        server.enqueue(
            Stream((bytes.indices step 7).map { Part(bytes.copyOfRange(it, minOf(it + 7, bytes.size))) }),
            Stream(listOf(Part(delta("Done.") + finish("stop")))),
        )
        val out = ask("add the trip")
        assertEquals(1, out.executions.size)
        assertEquals(1, rig.editor.live.layout.panes.count { (it.content as? PaneContent.Tile)?.tileId == "trip" })
    }

    // 7
    @Test
    fun aStreamCutWithoutAnyTerminatorFailsAndRunsNoToolButAFinishWithoutDoneSucceeds() = loopback(streaming = true, screen = listOf("tile:clock")) {
        val before = rig.editor.live.revision
        server.enqueue(
            Stream(
                listOf(Part(delta("Let me ") + sse("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"window_close","arguments":"{\"window\":"}}]}}]}"""))),
                end = LoopbackServer.End.CUT,
            ),
        )
        val cut = ask("close it")
        assertEquals(TurnStatus.PROVIDER_FAILED, cut.status)
        assertEquals(FailureKind.NETWORK, cut.failure?.kind)
        assertEquals(before, rig.editor.live.revision)

        server.enqueue(Stream(listOf(Part(delta("Fine.") + finish("stop")))))
        assertEquals(TurnStatus.COMPLETED, ask("hello").status)
    }

    // 8
    @Test
    fun aMidStreamErrorObjectFailsWithItsKind() = loopback(streaming = true) {
        server.enqueue(Stream(listOf(Part(delta("Wor") + sse("""{"error":{"type":"server_error","message":"overloaded"}}"""))), end = LoopbackServer.End.CUT))
        val out = ask("work")
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertEquals(FailureKind.SERVER_ERROR, out.failure?.kind)
    }

    // 9
    @Test
    fun eachErrorStatusAndMalformedJsonIsTypedAndSentOnce() {
        val cases = listOf(
            Full(401, """{"error":{"type":"invalid_api_key"}}""") to FailureKind.AUTH,
            Full(403, "{}") to FailureKind.AUTH,
            Full(404, "{}") to FailureKind.NOT_FOUND,
            Full(429, "{}") to FailureKind.RATE_LIMITED,
            Full(500, "{}") to FailureKind.SERVER_ERROR,
            Full(503, "{}") to FailureKind.SERVER_ERROR,
            Full(400, "{}") to FailureKind.HTTP_STATUS,
            Full(200, "<html>not json</html>") to FailureKind.MALFORMED_RESPONSE,
            Full(200, """{"object":"list","data":[]}""") to FailureKind.MALFORMED_RESPONSE,
            Full(302, "", mapOf("Location" to "https://elsewhere.example.test/v1")) to FailureKind.HTTP_STATUS,
        )
        for ((reply, kind) in cases) loopback {
            server.enqueue(reply)
            val out = ask("hello")
            assertEquals("${reply.status}", TurnStatus.PROVIDER_FAILED, out.status)
            assertEquals("${reply.status}", kind, out.failure?.kind)
            assertEquals("${reply.status}: sent once, no retry and no redirect followed", 1, server.requests.size)
        }
    }

    // 10
    @Test
    fun stopDuringAStreamClosesTheSocketAndNothingArrivesAfterIt() = loopback(streaming = true) {
        val firstSeen = CountDownLatch(1)
        val texts = ArrayList<String>()
        rig.session.addReplyTextListener { texts += it; firstSeen.countDown() }
        server.enqueue(Stream(listOf(Part(delta("Thinking"))), end = LoopbackServer.End.HOLD))
        val turn = scope.async { ask("think hard") }
        assertTrue(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { firstSeen.await(3, TimeUnit.SECONDS) })
        rig.session.stop()
        assertEquals(TurnStatus.STOPPED, turn.await().status)
        assertTrue("the server saw the client close", kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.awaitClientClose() })
        assertEquals(listOf("Thinking"), texts)
    }

    // 11
    @Test
    fun theRoundBoundCancelsTheCallAndClosesTheSocket() = loopback(limits = SessionLimits(providerTimeoutMs = 500, turnTimeoutMs = 15_000)) {
        server.enqueue(Silent)
        val out = ask("are you there")
        assertEquals(TurnStatus.TIMED_OUT, out.status)
        assertEquals(FailureKind.TIMEOUT, out.failure?.kind)
        assertTrue(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.awaitClientClose() })
    }

    @Test
    fun theReadTimeoutIsATypedTimeoutBeforeTheRoundBound() = loopback(http = HttpLimits(connectTimeoutMs = 2_000, readTimeoutMs = 300)) {
        server.enqueue(Silent)
        val out = ask("slow")
        assertEquals(TurnStatus.TIMED_OUT, out.status)
        assertEquals(FailureKind.TIMEOUT, out.failure?.kind)
    }

    @Test
    fun theTurnBoundEndsATurnWhoseRoundsKeepGoing() = loopback(limits = SessionLimits(providerTimeoutMs = 5_000, turnTimeoutMs = 600), screen = listOf("tile:clock")) {
        repeat(2) { server.enqueue(Full(200, toolCalls(Triple("d$it", "windows_describe", "{}")))) }
        server.enqueue(Silent)
        val out = ask("describe forever")
        assertEquals(TurnStatus.TIMED_OUT, out.status)
        assertEquals(FailureKind.TIMEOUT, out.failure?.kind)
    }

    // 12
    @Test
    fun anOversizedBodyIsATypedFailureNotACrash() = loopback {
        server.enqueue(Full(200, ByteArray(5 * 1024 * 1024) { 'a'.code.toByte() }))
        val out = ask("big")
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertEquals(FailureKind.TOO_LARGE, out.failure?.kind)
    }

    // 13
    @Test
    fun anUpperCaseSchemeOrAnUnusableEndpointEndsTheTurnTyped() = loopback(
        endpoint = { "HTTPS://127.0.0.1:${it.port}/v1/chat/completions" },
        http = HttpLimits(connectTimeoutMs = 2_000, readTimeoutMs = 500),
    ) {
        server.enqueue(Silent)
        // Normalised to https (no exception escapes); a plain-http server never completes the TLS handshake.
        val out = ask("hello")
        assertTrue("${out.status}", out.status == TurnStatus.PROVIDER_FAILED || out.status == TurnStatus.TIMED_OUT)
        assertTrue("${out.failure}", out.failure?.kind == FailureKind.NETWORK || out.failure?.kind == FailureKind.TIMEOUT)
        assertFalse(rig.session.busy)
    }

    // 14
    @Test
    fun blankToolCallIdsDoNotCollide() = loopback(screen = listOf("tile:media", "tile:weather")) {
        server.enqueue(
            Full(200, toolCalls(Triple("", "window_place", """{"app":"tile:trip","beside":"p1"}"""), Triple("", "window_place", """{"app":"tile:clock","beside":"p2"}"""))),
            Full(200, text("Both added.")),
        )
        val out = ask("add the trip and the clock")
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals(4, rig.editor.live.layout.panes.size)
        val ids = messages(server.requests[1]).map { it as JsonObject }.filter { it["role"]?.jsonPrimitive?.content == "tool" }
            .map { it["tool_call_id"]!!.jsonPrimitive.content }
        assertEquals(2, ids.toSet().size)
        assertTrue(ids.none { it.isBlank() })
    }

    // 15
    @Test
    fun theConnectionTesterAgainstLoopback() = runBlocking {
        LoopbackServer().use { server ->
            val tester = ConnectionTester(UrlConnectionHttpPort(HttpLimits(connectTimeoutMs = 2_000, readTimeoutMs = 300)))
            val target = ProviderTarget(server.url(), "test-model", streaming = false)
            server.enqueue(
                Full(200, text("pong")), Full(401, "{}"), Full(404, "{}"), Full(200, "{}"),
                Full(400, """{"error":{"message":"tools are not supported by this model","param":"tools"}}"""),
                Full(400, """{"error":{"message":"Unsupported value","param":"reasoning_effort"}}"""),
                Full(404, """{"error":{"message":"No endpoints found that support tool use.","code":404}}"""), Silent,
            )
            withTimeout(15_000) {
                assertEquals(ConnectionTestResult.Ok, tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.Unauthorized(401), tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.UnexpectedStatus(404), tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.Malformed, tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.ToolsRefused(400), tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.ToolsRefused(400), tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.ToolsRefused(404), tester.test(target, vault(TEST_KEY)))
                assertEquals(ConnectionTestResult.Unreachable(Unreachable.TIMED_OUT), tester.test(target, vault(TEST_KEY)))
            }
            assertTrue((server.requests.first().json["tools"] as JsonArray).isNotEmpty())
        }
    }

    // Luna refuses tools on this endpoint without its effort. The test has to send what a turn sends, or it proves nothing.
    @Test
    fun theEffortAModelNeedsGoesWithTheConnectionTestAndTheTurn() {
        val dated = "openai/gpt-6-luna-20260922"
        loopback(model = dated) {
            server.enqueue(Full(200, text("pong")), Full(200, text("Hello.")))
            val tester = ConnectionTester(UrlConnectionHttpPort())
            assertEquals(ConnectionTestResult.Ok, tester.test(ProviderTarget(server.url(), dated, streaming = false), vault(TEST_KEY)))
            assertEquals(TurnStatus.COMPLETED, ask("hello").status)
            assertEquals(List(2) { JsonPrimitive("none") }, server.requests.map { it.json["reasoning_effort"] })
        }
    }

    @Test
    fun aRetiredModelHasASuccessorAtItsOwnServiceAndNoOtherModelIsCalledRetired() {
        fun successor(preset: TaskPreset, model: String) =
            ProviderSettings(preset.endpoint ?: "https://models.example/v1/chat/completions", model).retirement?.replacement

        assertEquals("gpt-6-luna", successor(TaskPreset.OPENAI, "gpt-4.1-2025-04-14"))
        assertEquals("openai/gpt-6-luna", successor(TaskPreset.OPENROUTER, "openai/gpt-4.1-mini"))
        assertEquals("gemini-helium", successor(TaskPreset.GEMINI, "models/gemini-2.5-pro"))
        assertEquals("gemini-3.5-flash-lite", successor(TaskPreset.GEMINI, "gemini-2.5-flash"))
        assertNull("still running", successor(TaskPreset.GEMINI, "gemini-2.5-flash-lite"))
        assertNull("the maker's date says nothing about another server", successor(TaskPreset.CUSTOM, "gpt-4.1"))
        TaskPreset.entries.forEach { preset -> preset.suggestions.forEach { assertNull(it, successor(preset, it)) } }
        assertNull("nobody but the person chooses a service", TaskPreset.forEndpoint(""))
    }

    // credentials
    @Test
    fun theKeyIsInTheAuthorizationHeaderOnlyAndNeverInToStringsOrErrors() = loopback {
        server.enqueue(Full(401, """{"error":{"message":"bad key $TEST_KEY"}}"""))
        val out = ask("hello")
        assertEquals("Bearer $TEST_KEY", server.requests.single().headers["authorization"])
        assertFalse(server.requests.single().body.contains(TEST_KEY))
        assertFalse(out.toString().contains(TEST_KEY))
        assertFalse(HttpRequest(server.url(), mapOf("Authorization" to "Bearer $TEST_KEY"), "{}").toString().contains(TEST_KEY))
        assertFalse(rig.session.messages.toString().contains(TEST_KEY))
    }

    @Test
    fun aKeyThatCannotBeOpenedSendsNothing() {
        val cipher = FakeCipher()
        val broken = CredentialVault(MemoryStorage(), cipher).also { it.set(TEST_KEY) }
        cipher.broken = true
        loopback(key = broken) {
            val out = ask("hello")
            assertEquals(FailureKind.AUTH, out.failure?.kind)
            assertTrue(server.requests.isEmpty())
            assertEquals(0, server.connections.get())
        }
    }

    // F-27
    @Test
    fun consecutiveRoundsReuseTheConnection() = loopback(screen = listOf("tile:clock")) {
        server.enqueue(
            Full(200, toolCalls(Triple("c1", "windows_describe", "{}"))),
            Full(200, text("It shows the clock.")),
        )
        assertEquals(TurnStatus.COMPLETED, ask("what is on screen").status)
        assertEquals(2, server.requests.size)
        assertEquals("keep-alive: one connection for both rounds", 1, server.connections.get())
        assertNull(null)
    }
}
