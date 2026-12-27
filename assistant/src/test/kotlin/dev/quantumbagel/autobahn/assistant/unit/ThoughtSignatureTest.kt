// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini's `extra_content.google.thought_signature` goes back with its call, to where it came from and nowhere else. */
class ThoughtSignatureTest {
    /** Answers each request with the next body, for a stream line by line. */
    private class Replies(vararg bodies: String) : HttpPort {
        private val left = ArrayDeque(bodies.toList())
        val sent = ArrayList<HttpRequest>()

        override suspend fun post(request: HttpRequest): HttpResponse {
            sent += request
            return HttpResponse(200, left.removeFirst())
        }

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            sent += request
            left.removeFirst().lines().forEach { onLine(it) }
            return 200
        }
    }

    private fun config(endpoint: String = ENDPOINT, model: String = MODEL, streaming: Boolean = false) =
        ChatCompletionsConfig(endpoint, model, "test-key", streaming)

    private fun google(signature: Any?) = obj("google" to obj("thought_signature" to signature))

    private fun place(id: String, tile: String, beside: String, extra: JsonObject?): JsonObject {
        val call = obj(
            "id" to id,
            "type" to "function",
            "function" to obj("name" to "layout_place", "arguments" to """{"content":"$tile","beside":"$beside"}"""),
        )
        return if (extra == null) call else JsonObject(call + ("extra_content" to extra))
    }

    private fun reply(streaming: Boolean, vararg calls: JsonObject): String =
        if (streaming) {
            calls.joinToString("") { "data: ${choice("delta", obj("tool_calls" to listOf(it)))}\n\n" } +
                "data: ${choice("delta", obj(), "tool_calls")}\n\ndata: [DONE]\n"
        } else {
            choice("message", obj("tool_calls" to calls.toList()), "tool_calls").toString()
        }

    private fun words(streaming: Boolean): String =
        if (streaming) "data: ${choice("delta", obj("content" to "Done."), "stop")}\n\ndata: [DONE]\n"
        else choice("message", obj("content" to "Done."), "stop").toString()

    private fun choice(key: String, value: JsonObject, finish: String? = null): JsonObject =
        obj("choices" to listOf(obj("index" to 0, key to value, "finish_reason" to finish)))

    private fun sentCalls(request: HttpRequest): List<JsonObject> =
        ((AssistantJson.parseToJsonElement(request.body) as JsonObject)["messages"] as JsonArray)
            .flatMap { (it as JsonObject)["tool_calls"] as? JsonArray ?: JsonArray(emptyList()) }
            .map { it as JsonObject }

    private suspend fun calls(streaming: Boolean, vararg calls: JsonObject): List<ModelEvent.ToolCall> {
        val out = ArrayList<ModelEvent>()
        ChatCompletionsProvider(Replies(reply(streaming, *calls)), config(streaming = streaming))
            .respond(request()) { out += it }
        assertEquals(ModelEvent.EndOfTurn, out.last())
        return out.filterIsInstance<ModelEvent.ToolCall>()
    }

    private fun request(vararg messages: ModelMessage) =
        ModelRequest("system", messages.toList(), emptyList(), ReplySettings(), obj())

    private suspend fun TestScope.followUp(streaming: Boolean, ids: List<String>) {
        val http = Replies(
            reply(
                streaming,
                place(ids[0], "tile:trip", "p1", google(FIRST)),
                place(ids[1], "tile:clock", "p2", google(SECOND)),
            ),
            words(streaming),
        )
        val r = rig(
            screen = listOf("tile:media", "tile:weather"),
            provider = ChatCompletionsProvider(http, config(streaming = streaming)),
        )
        r.park()
        val out = r.session.submit(UserInput.Typed("add the trip and the clock"))

        assertEquals("Done.", out.reply)
        assertEquals(listOf(ResultStatus.OK, ResultStatus.OK), out.executions.map { it.result.status })
        assertEquals(2, http.sent.size)
        assertFalse("extra_content" in http.sent[0].body)
        val back = sentCalls(http.sent[1])
        assertEquals(listOf(google(FIRST), google(SECOND)), back.map { it["extra_content"] })
        assertEquals(
            listOf("""{"content":"tile:trip","beside":"p1"}""", """{"content":"tile:clock","beside":"p2"}"""),
            back.map { (it["function"] as JsonObject).str("arguments") },
        )
        assertEquals(out.executions.map { it.callId }, back.map { it.str("id") })
        for (shown in listOf(out.toString(), r.session.messages.toString(), http.sent.toString())) {
            assertFalse(shown, FIRST in shown || SECOND in shown)
        }
    }

    @Test
    fun parallelCallsGoBackWithTheirOwnSignatures() = runTest { followUp(streaming = false, listOf("a", "b")) }

    @Test
    fun streamedParallelCallsWithoutAnIndexGoBackWithTheirOwnSignatures() =
        runTest { followUp(streaming = true, listOf("a", "b")) }

    @Test
    fun aCallGivenAnotherIdKeepsItsSignature() = runTest { followUp(streaming = false, listOf("", "")) }

    @Test
    fun aSignatureInALaterFragmentBelongsToItsCall() = runTest {
        val late = obj("id" to "a", "extra_content" to google(FIRST))
        val out = calls(true, place("a", "tile:trip", "p1", null), place("b", "tile:clock", "p2", null), late)
        assertEquals(listOf("a", "b"), out.map { it.id })
        assertEquals(FIRST, out[0].signature?.valueFor(ENDPOINT, MODEL))
        assertNull(out[1].signature)
    }

    @Test
    fun onlyTheEndpointAndModelThatSentItGetItBack() = runTest {
        val e = calls(false, place("a", "tile:trip", "p1", google(FIRST))).single()
        val history = request(
            ModelMessage.User("add the trip", InputMode.TYPED),
            ModelMessage.Assistant("", listOf(ToolCallRequest(e.id, e.name, e.argumentsJson, e.signature))),
        )
        fun body(config: ChatCompletionsConfig) = ChatCompletionsProvider(Replies(), config).body(history).toString()
        assertTrue(FIRST in body(config()))
        assertTrue(FIRST in body(config(streaming = true)))
        for (other in listOf(config(endpoint = "https://llm.example.test/v1/chat/completions"), config(model = "other"))) {
            val body = body(other)
            assertFalse(body, FIRST in body || "extra_content" in body)
        }
    }

    @Test
    fun aConversationThatMovesToAnotherProviderDoesNotTakeSignaturesAlong() = runTest {
        val gemini = Replies(reply(false, place("a", "tile:trip", "p1", google(FIRST))), words(false), words(false))
        val other = Replies(words(false))
        var provider = ChatCompletionsProvider(gemini, config())
        val r = rig(
            screen = listOf("tile:media", "tile:weather"),
            provider = object : ModelProvider {
                override suspend fun respond(request: ModelRequest, sink: ModelSink) = provider.respond(request, sink)
            },
        )
        r.park()
        r.session.submit(UserInput.Typed("add the trip"))
        provider = ChatCompletionsProvider(other, config(endpoint = "https://llm.example.test/v1/chat/completions"))
        r.session.submit(UserInput.Typed("what is a comet"))
        val moved = other.sent.single()
        assertEquals(1, sentCalls(moved).size)
        assertFalse("extra_content" in moved.body || FIRST in moved.body)

        provider = ChatCompletionsProvider(gemini, config())
        r.session.submit(UserInput.Typed("what is a star"))
        assertEquals(google(FIRST), sentCalls(gemini.sent.last()).single()["extra_content"])
    }

    @Test
    fun nothingIsMadeUpForAMissingWrongOrOversizedSignature() = runTest {
        val limit = ChatCompletionsProvider.MAX_SIGNATURE_CHARS
        val unusable = listOf(
            null, obj(), obj("google" to "x"), google(null), google(7), google(""), google(obj("a" to 1)),
            google("x".repeat(limit + 1)), obj("other" to obj("thought_signature" to FIRST)),
        )
        for (streaming in listOf(false, true)) {
            for (extra in unusable) {
                val e = calls(streaming, place("a", "tile:trip", "p1", extra)).single()
                assertEquals(ModelEvent.ToolCall("a", "layout_place", """{"content":"tile:trip","beside":"p1"}"""), e)
            }
            val longest = calls(streaming, place("a", "tile:trip", "p1", google("x".repeat(limit)))).single()
            assertNotNull(longest.signature)
        }
    }

    @Test
    fun otherExtraContentIsNotSentBack() = runTest {
        val extra = obj("google" to obj("thought_signature" to FIRST, "note" to "n"), "vendor" to obj("k" to "v"))
        val http = Replies(reply(false, place("a", "tile:trip", "p1", extra)), words(false))
        val r = rig(screen = listOf("tile:media", "tile:weather"), provider = ChatCompletionsProvider(http, config()))
        r.park()
        r.session.submit(UserInput.Typed("add the trip"))
        assertEquals(google(FIRST), sentCalls(http.sent[1]).single()["extra_content"])
    }

    @Test
    fun aSignatureIsNeverPrinted() = runTest {
        val e = calls(false, place("a", "tile:trip", "p1", google(FIRST))).single()
        val call = ToolCallRequest(e.id, e.name, e.argumentsJson, e.signature)
        val response = HttpResponse(200, reply(false, place("a", "tile:trip", "p1", google(FIRST))))
        for (shown in listOf(e, call, ModelMessage.Assistant("", listOf(call)), response)) {
            assertFalse(shown.toString(), FIRST in shown.toString())
        }
    }

    private companion object {
        const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        const val MODEL = "gemini-test"
        const val FIRST = "  EpoBCpcB+/first==  "
        const val SECOND = "EpoBCpcB+/second=="
    }
}
