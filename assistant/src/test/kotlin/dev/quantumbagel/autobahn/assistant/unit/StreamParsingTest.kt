// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-22 (and the streaming half of F-14): the SSE parser decides by rule, not by what one provider happens to send. */
class StreamParsingTest {
    /** Hands exactly these lines to the parser, as the transport would after splitting on `\n` and dropping `\r`. */
    private class Lines(private val lines: List<String>, private val status: Int = 200) : HttpPort {
        override suspend fun post(request: HttpRequest): HttpResponse = error("streaming only")

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            lines.forEach { onLine(it) }
            return status
        }
    }

    private val config =
        ChatCompletionsConfig("https://llm.example.test/v1/chat/completions", "m", "test-key", streaming = true)
    private val request = ModelRequest("system", emptyList(), emptyList(), ReplySettings(), JsonObject(emptyMap()))

    private suspend fun events(vararg lines: String, status: Int = 200): List<ModelEvent> {
        val out = ArrayList<ModelEvent>()
        ChatCompletionsProvider(Lines(lines.toList(), status), config).respond(request) { out += it }
        return out
    }

    private fun delta(content: String) = """data: {"choices":[{"index":0,"delta":{"content":"$content"}}]}"""

    private fun finish(reason: String) = """data: {"choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}"""

    private val call =
        """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"web_search","arguments":"{\"query\":\"x\"}"}}]}}]}"""

    @Test
    fun aFinishReasonEndsTheTurnEvenWithoutDone() = runTest {
        assertEquals(
            listOf(ModelEvent.ToolCall("c1", "web_search", """{"query":"x"}"""), ModelEvent.EndOfTurn),
            events(call, "", finish("tool_calls"), ""),
        )
        assertEquals(listOf(ModelEvent.TextDelta("Hi"), ModelEvent.EndOfTurn), events(delta("Hi"), "", "data: [DONE]"))
    }

    @Test
    fun aStreamThatEndsWithoutAnyTerminatorIsANetworkFailureAndRunsNoTool() = runTest {
        val e = events(delta("Let me "), "", call, "")
        assertTrue(e.none { it is ModelEvent.ToolCall })
        assertEquals(FailureKind.NETWORK, (e.last() as ModelEvent.Failure).kind)
    }

    @Test
    fun lengthAndContentFilterAreTypedPartialOutcomesAndRunNoTool() = runTest {
        val cut = events(delta("Half a "), "", call, "", finish("length"), "", "data: [DONE]")
        assertEquals(ModelEvent.TextDelta("Half a "), cut.first())
        assertTrue(cut.none { it is ModelEvent.ToolCall })
        assertEquals(FailureKind.TRUNCATED, (cut.last() as ModelEvent.Failure).kind)
        val filtered = events(delta("No"), "", finish("content_filter"), "")
        assertEquals(FailureKind.CONTENT_FILTERED, (filtered.last() as ModelEvent.Failure).kind)
    }

    @Test
    fun aMidStreamErrorObjectEndsTheStreamWithItsKind() = runTest {
        val e = events(
            delta("Wor"),
            "",
            """data: {"error":{"type":"server_error","message":"overloaded"}}""",
            "",
            delta("king"),
            ""
        )
        assertEquals(listOf(ModelEvent.TextDelta("Wor")), e.dropLast(1))
        assertEquals(FailureKind.SERVER_ERROR, (e.last() as ModelEvent.Failure).kind)
        val rate = events("""data: {"error":{"code":"rate_limit_exceeded"}}""", "")
        assertEquals(FailureKind.RATE_LIMITED, (rate.single() as ModelEvent.Failure).kind)
    }

    @Test
    fun commentsEventLinesFieldsWithoutASpaceAndMultiLineDataAreRead() = runTest {
        val e = events(
            ": keep-alive",
            "event: completion",
            "id: 7",
            "retry: 1000",
            """data:{"choices":[{"index":0,"delta":{"content":"A"}}]}""",
            "",
            """data: {"choices":[{"index":0,""",
            """data:  "delta":{"content":"B"}}]}""",
            "",
            ": ping",
            finish("stop"),
            "",
        )
        assertEquals(listOf(ModelEvent.TextDelta("A"), ModelEvent.TextDelta("B"), ModelEvent.EndOfTurn), e)
    }

    @Test
    fun dataLinesWithoutBlankSeparatorsStillDispatchOneEventEach() = runTest {
        assertEquals(
            listOf(ModelEvent.TextDelta("A"), ModelEvent.TextDelta("B"), ModelEvent.EndOfTurn),
            events(delta("A"), delta("B"), "data: [DONE]"),
        )
    }

    @Test
    fun toolCallsWithoutIndexAreNotMergedAndArgumentFragmentsJoinTheCallBeforeThem() = runTest {
        val e = events(
            """data: {"choices":[{"delta":{"tool_calls":[{"id":"a","function":{"name":"layout_place","arguments":"{\"content\":"}}]}}]}""",
            "",
            """data: {"choices":[{"delta":{"tool_calls":[{"function":{"arguments":"\"tile:trip\"}"}}]}}]}""",
            "",
            """data: {"choices":[{"delta":{"tool_calls":[{"id":"b","function":{"name":"layout_place","arguments":"{\"content\":\"tile:clock\"}"}}]}}]}""",
            "",
            finish("tool_calls"),
            "",
        )
        assertEquals(
            listOf(
                ModelEvent.ToolCall("a", "layout_place", """{"content":"tile:trip"}"""),
                ModelEvent.ToolCall("b", "layout_place", """{"content":"tile:clock"}"""),
                ModelEvent.EndOfTurn,
            ),
            e,
        )
    }

    @Test
    fun aNameRepeatedInEveryChunkIsNotDoubled() = runTest {
        val e = events(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"web_search","arguments":"{\"query\""}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"web_search","arguments":":\"y\"}"}}]}}]}""",
            finish("tool_calls"),
        )
        assertEquals(ModelEvent.ToolCall("a", "web_search", """{"query":"y"}"""), e.first())
    }

    @Test
    fun anErrorStatusOnAStreamIsTypedByItsStatus() = runTest {
        assertEquals(FailureKind.NOT_FOUND, (events("{}", status = 404).single() as ModelEvent.Failure).kind)
        assertEquals(FailureKind.SERVER_ERROR, (events("{}", status = 502).single() as ModelEvent.Failure).kind)
    }
}
