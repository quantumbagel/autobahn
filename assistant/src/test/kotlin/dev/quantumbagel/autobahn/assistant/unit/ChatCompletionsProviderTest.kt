// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.support.resource
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The chat-completions adapter against synthetic fixtures only. These tests prove the mapping this module wrote; they
 * say nothing about a live service, which has not been tried.
 */
class ChatCompletionsProviderTest {
    private class FakeHttp(private val status: Int, private val body: String, private val throws: Boolean = false) :
        HttpPort {
        val sent = ArrayList<HttpRequest>()

        override suspend fun post(request: HttpRequest): HttpResponse {
            sent += request
            if (throws) throw IOException("connection reset")
            return HttpResponse(status, body)
        }

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            sent += request
            body.lines().forEach { onLine(it) }
            return status
        }
    }

    private val config =
        ChatCompletionsConfig("https://llm.example.test/v1/chat/completions", "user-chosen-model", "test-key")

    private val request = ModelRequest(
        system = "You are the assistant of Autobahn.",
        messages = listOf(
            ModelMessage.User("Find gardens", InputMode.SPEECH),
            ModelMessage.Assistant("", listOf(ToolCallRequest("call_1", "places_search", """{"query":"garden"}"""))),
            ModelMessage.ToolOutput("call_1", "places_search", obj("status" to "ok", "items" to emptyList<Any>())),
            ModelMessage.Assistant("Found none."),
            ModelMessage.User("Put the clock next to Tunes", InputMode.TYPED),
        ),
        tools = listOf(
            ToolDeclaration(
                "layout_place",
                "Put content on the screen.",
                obj("type" to "object", "properties" to obj())
            )
        ),
        settings = ReplySettings(),
        context = obj("notice" to "data", "screen" to obj("revision" to 4)),
    )

    private suspend fun events(provider: ChatCompletionsProvider): List<ModelEvent> {
        val out = ArrayList<ModelEvent>()
        provider.respond(request) { out += it }
        return out
    }

    @Test
    fun requestMapsMessagesToolsAndTheContextAsSeparateData() = runTest {
        val http = FakeHttp(200, resource("/provider/text.json"))
        events(ChatCompletionsProvider(http, config))
        val sent = http.sent.single()
        assertEquals("https://llm.example.test/v1/chat/completions", sent.url)
        assertEquals("Bearer test-key", sent.headers["Authorization"])
        assertFalse("the key never shows in a printed request", sent.toString().contains("test-key"))
        val body = AssistantJson.parseToJsonElement(sent.body) as JsonObject
        assertEquals(JsonPrimitive("user-chosen-model"), body["model"])
        val messages = (body["messages"] as JsonArray).map { it as JsonObject }
        assertEquals(
            listOf("system", "user", "assistant", "tool", "assistant", "user", "user"),
            messages.map { (it["role"] as JsonPrimitive).content })
        assertEquals(JsonPrimitive("You are the assistant of Autobahn."), messages[0]["content"])
        assertEquals(JsonNull, messages[2]["content"])
        val call = ((messages[2]["tool_calls"] as JsonArray)[0] as JsonObject)
        assertEquals(JsonPrimitive("call_1"), call["id"])
        assertEquals(JsonPrimitive("""{"query":"garden"}"""), (call["function"] as JsonObject)["arguments"])
        assertEquals(JsonPrimitive("call_1"), messages[3]["tool_call_id"])
        assertTrue(
            "context sits before the newest user message, as data",
            (messages[5]["content"] as JsonPrimitive).content.startsWith("{\"autobahn_context_data\"")
        )
        assertFalse((messages[0]["content"] as JsonPrimitive).content.contains("revision"))
        val tool = (body["tools"] as JsonArray)[0] as JsonObject
        assertEquals(JsonPrimitive("function"), tool["type"])
        assertEquals(JsonPrimitive("layout_place"), (tool["function"] as JsonObject)["name"])
    }

    @Test
    fun anAnswerOnlyRequestKeepsTheToolsDeclaredAndForbidsCallingThem() {
        val provider = ChatCompletionsProvider(FakeHttp(200, "{}"), config)
        fun choice(answerOnly: Boolean) = provider.body(request.copy(answerOnly = answerOnly)).let { b ->
            assertEquals(1, (b["tools"] as JsonArray).size)
            (b["tool_choice"] as JsonPrimitive).content
        }
        assertEquals("auto", choice(answerOnly = false))
        assertEquals("none", choice(answerOnly = true))
    }

    @Test
    fun aTextReplyBecomesADeltaAndAnEnd() = runTest {
        val e = events(ChatCompletionsProvider(FakeHttp(200, resource("/provider/text.json")), config))
        assertEquals(
            listOf(
                ModelEvent.TextDelta("Leaves turn red when they make anthocyanins as chlorophyll fades."),
                ModelEvent.EndOfTurn
            ), e
        )
    }

    @Test
    fun toolCallsKeepTheirIdsNamesAndRawArguments() = runTest {
        val e = events(ChatCompletionsProvider(FakeHttp(200, resource("/provider/tool-call.json")), config))
        assertEquals(
            listOf(
                ModelEvent.ToolCall(
                    "call_a1",
                    "layout_place",
                    """{"content":"tile:clock","beside":"app:com.example.tunes"}"""
                ),
                ModelEvent.ToolCall("call_a2", "media_search", """{"app":"Tunes","query":"Twenty One Pilots"}"""),
                ModelEvent.EndOfTurn,
            ),
            e,
        )
    }

    @Test
    fun aStreamedToolCallIsReassembledFromFragments() = runTest {
        val streaming = ChatCompletionsConfig(config.endpoint, config.model, config.apiKey, streaming = true)
        val e = events(ChatCompletionsProvider(FakeHttp(200, resource("/provider/stream-tool-call.sse")), streaming))
        assertEquals(
            listOf(
                ModelEvent.TextDelta("Checking "),
                ModelEvent.TextDelta("the gardens."),
                ModelEvent.ToolCall(
                    "call_s1",
                    "places_search",
                    """{"query":"botanical garden","near":"Columbus","open_on":"saturday"}"""
                ),
                ModelEvent.EndOfTurn,
            ),
            e,
        )
    }

    @Test
    fun aCutStreamIsAFailureAndItsHalfToolCallIsNeverEmitted() = runTest {
        val streaming = ChatCompletionsConfig(config.endpoint, config.model, config.apiKey, streaming = true)
        val e = events(ChatCompletionsProvider(FakeHttp(200, resource("/provider/stream-cut.sse")), streaming))
        assertTrue(e.none { it is ModelEvent.ToolCall })
        assertEquals(FailureKind.NETWORK, (e.last() as ModelEvent.Failure).kind)
    }

    @Test
    fun httpAndNetworkErrorsAreTypedAndNeverEchoTheBody() = runTest {
        val auth = events(
            ChatCompletionsProvider(
                FakeHttp(401, resource("/provider/error-401.json")),
                config
            )
        ).single() as ModelEvent.Failure
        assertEquals(FailureKind.AUTH, auth.kind)
        assertFalse(auth.detail.contains("credentials"))
        assertEquals(
            FailureKind.RATE_LIMITED,
            (events(ChatCompletionsProvider(FakeHttp(429, "{}"), config)).single() as ModelEvent.Failure).kind
        )
        assertEquals(
            FailureKind.NETWORK,
            (events(
                ChatCompletionsProvider(
                    FakeHttp(200, "", throws = true),
                    config
                )
            ).single() as ModelEvent.Failure).kind
        )
        assertEquals(
            FailureKind.MALFORMED_RESPONSE,
            (events(ChatCompletionsProvider(FakeHttp(200, "not json"), config)).single() as ModelEvent.Failure).kind
        )
    }

    @Test
    fun configurationHasNoDefaultsAndRedactsTheKey() {
        assertFalse(config.toString().contains("test-key"))
        for (bad in listOf(
            { ChatCompletionsConfig("https://x.test/v1", "", "k") },
            { ChatCompletionsConfig("https://x.test/v1", "m", " ") },
            { ChatCompletionsConfig("http://remote.test/v1", "m", "k") },
        )) {
            assertTrue(runCatching { bad() }.isFailure)
        }
    }
}
