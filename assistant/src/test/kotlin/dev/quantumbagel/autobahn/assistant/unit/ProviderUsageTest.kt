// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Buckets
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.metrics.HistogramSnapshot
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Token counts are what the provider reported, once per response; what it left out stays unknown. */
class ProviderUsageTest {
    private class Reply(val body: String, val status: Int = 200, val cut: Boolean = false) : HttpPort {
        var sent = ""

        override suspend fun post(request: HttpRequest): HttpResponse {
            sent = request.body
            return HttpResponse(status, body)
        }

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            sent = request.body
            body.lines().forEach { onLine(it) }
            if (cut) throw IOException("cut")
            return status
        }
    }

    /** Everything a sink was told, in order. */
    private class Seen : ModelSink {
        val all = ArrayList<Any>()
        val events get() = all.filterIsInstance<ModelEvent>()
        val usages get() = all.filterIsInstance<ModelUsage>()

        override fun emit(event: ModelEvent) {
            all += event
        }

        override fun usage(usage: ModelUsage) {
            all += usage
        }
    }

    private val request = ModelRequest(
        "system", listOf(ModelMessage.User("hello", InputMode.TYPED)), emptyList(), ReplySettings(), obj(),
    )

    private suspend fun seen(http: Reply, streaming: Boolean): Seen = Seen().also {
        val config = ChatCompletionsConfig("https://llm.example.test/v1/chat/completions", "m", "test-key", streaming)
        ChatCompletionsProvider(http, config).respond(request, it)
    }

    private suspend fun single(usage: String?, finish: String = "stop"): Seen {
        val field = usage?.let { ""","usage":$it""" }.orEmpty()
        return seen(
            Reply("""{"choices":[{"message":{"content":"Hi."},"finish_reason":"$finish"}]$field}"""),
            streaming = false,
        )
    }

    private suspend fun stream(vararg chunks: String, cut: Boolean = false, status: Int = 200): Seen =
        seen(Reply(chunks.joinToString("") { "data: $it\n\n" }, status, cut), streaming = true)

    private fun text(usage: String? = null): String =
        """{"choices":[{"delta":{"content":"Hi."}}]${usage?.let { ""","usage":$it""" }.orEmpty()}}"""

    private fun end(usage: String? = null, finish: String = "stop"): String =
        """{"choices":[{"delta":{},"finish_reason":"$finish"}]${usage?.let { ""","usage":$it""" }.orEmpty()}}"""

    private fun only(usage: String): String = """{"choices":[],"usage":$usage}"""

    @Test
    fun aSingleReplyReportsItsUsageBeforeItEnds() = runTest {
        val seen = single(FULL)
        assertEquals(listOf(ModelUsage(120, 30, 100)), seen.usages)
        assertEquals(listOf(ModelEvent.TextDelta("Hi."), ModelEvent.EndOfTurn), seen.events)
        assertEquals(ModelEvent.EndOfTurn, seen.all.last())
    }

    @Test
    fun aUsageChunkWithEmptyChoicesAfterTheFinishIsReported() = runTest {
        val seen = stream(text("null"), end("null"), only(FULL), "[DONE]")
        assertEquals(listOf(ModelUsage(120, 30, 100)), seen.usages)
        assertEquals(listOf(ModelEvent.TextDelta("Hi."), ModelEvent.EndOfTurn), seen.events)
        assertEquals(ModelEvent.EndOfTurn, seen.all.last())
    }

    @Test
    fun repeatedAndRunningTotalsAreNotAddedUp() = runTest {
        assertEquals(listOf(ModelUsage(120, 30, 100)), stream(text(FULL), end(FULL), only(FULL), "[DONE]").usages)
        val running = stream(
            text("""{"prompt_tokens":120,"completion_tokens":4,"prompt_tokens_details":{"cached_tokens":100}}"""),
            text("""{"prompt_tokens":120,"completion_tokens":9}"""),
            end("""{"completion_tokens":30}"""),
        )
        assertEquals(listOf(ModelUsage(120, 30, 100)), running.usages)
    }

    @Test
    fun whatWasNotReportedIsUnknownAndAReportedZeroIsZero() = runTest {
        assertEquals(
            listOf(ModelUsage(promptTokens = 7, completionTokens = 0)),
            single("""{"prompt_tokens":7,"completion_tokens":0,"prompt_tokens_details":null}""").usages,
        )
        for (nothing in listOf(null, "null", "{}", "[]", "5", """{"total_tokens":9}""")) {
            assertEquals("$nothing", emptyList<ModelUsage>(), single(nothing).usages)
            assertEquals("$nothing", emptyList<ModelUsage>(), stream(text(nothing), end(nothing), "[DONE]").usages)
        }
    }

    @Test
    fun implausibleCountsAreUnknownAndNeverBreakTheReply() = runTest {
        for (bad in listOf("-1", "1.5", "\"12\"", "true", "[]", "{}", "100000001", "99999999999999999999999")) {
            val seen = single("""{"prompt_tokens":$bad,"completion_tokens":3}""")
            assertEquals(bad, listOf(ModelUsage(completionTokens = 3)), seen.usages)
            assertEquals(bad, ModelEvent.EndOfTurn, seen.all.last())
        }
        assertEquals(
            listOf(ModelUsage(promptTokens = 5)),
            single("""{"prompt_tokens":5,"prompt_tokens_details":{"cached_tokens":6}}""").usages,
        )
    }

    @Test
    fun aReplyThatWasCutOffByTheProviderStillReportsItsUsage() = runTest {
        for (seen in listOf(single(FULL, "length"), stream(text(), end(FULL, "length"), "[DONE]"))) {
            assertEquals(listOf(ModelUsage(120, 30, 100)), seen.usages)
            assertEquals(FailureKind.TRUNCATED, (seen.all.last() as ModelEvent.Failure).kind)
        }
    }

    @Test
    fun aRunningTotalFromABrokenStreamIsNotReported() = runTest {
        for (seen in listOf(stream(text(FULL)), stream(text(FULL), cut = true))) {
            assertEquals(emptyList<ModelUsage>(), seen.usages)
            assertEquals(FailureKind.NETWORK, (seen.all.last() as ModelEvent.Failure).kind)
        }
        val finished = stream(end(FULL), cut = true)
        assertEquals("the reply had finished", 1, finished.usages.size)
        assertEquals(FailureKind.NETWORK, (finished.all.last() as ModelEvent.Failure).kind)
        assertEquals("not a reply", emptyList<ModelUsage>(), stream(end(FULL), status = 429).usages)
    }

    @Test
    fun noEndpointIsAskedForUsage() = runTest {
        for (streaming in listOf(false, true)) {
            val http = Reply("")
            seen(http, streaming)
            assertTrue(http.sent.isNotEmpty())
            assertFalse(http.sent, "stream_options" in http.sent || "include_usage" in http.sent)
        }
    }

    @Test
    fun aSinkWrittenAsALambdaIgnoresUsage() {
        val events = ArrayList<ModelEvent>()
        val sink = ModelSink { events += it }
        sink.usage(ModelUsage(1, 2, 3))
        sink.emit(ModelEvent.EndOfTurn)
        assertEquals(listOf<ModelEvent>(ModelEvent.EndOfTurn), events)
    }

    @Test
    fun totalsKeepTheirCoverageAndMissingCountsStayAbsent() {
        val metrics = AssistantMetrics()
        metrics.usage(ModelUsage())
        metrics.usage(ModelUsage(promptTokens = -1))
        assertTrue(metrics.snapshot().counters.isEmpty())

        metrics.usage(ModelUsage(promptTokens = 100, completionTokens = 0))
        metrics.usage(ModelUsage(promptTokens = 20))
        assertEquals(
            mapOf(
                Counter.PROVIDER_USAGE_REPORTED to 2L,
                Counter.PROVIDER_PROMPT_TOKENS to 120L,
                Counter.PROVIDER_PROMPT_TOKENS_REPORTED to 2L,
                Counter.PROVIDER_COMPLETION_TOKENS to 0L,
                Counter.PROVIDER_COMPLETION_TOKENS_REPORTED to 1L,
            ),
            metrics.snapshot().counters,
        )

        metrics.usage(ModelUsage(cachedTokens = 8))
        assertEquals(8L, metrics.snapshot().counter(Counter.PROVIDER_CACHED_TOKENS))
        assertEquals(1L, metrics.snapshot().counter(Counter.PROVIDER_CACHED_TOKENS_REPORTED))
    }

    @Test
    fun aHistogramKeepsItsNumbersWithoutKeepingSamples() {
        val metrics = AssistantMetrics()
        for (ms in listOf(-5L, 50L, 51L, 70_000L)) metrics.record(Histogram.PROVIDER_ROUND_MS, ms)
        val before = metrics.snapshot().histograms.getValue(Histogram.PROVIDER_ROUND_MS)
        val buckets = MutableList(Buckets.UPPER_BOUNDS_MS.size + 1) { 0L }
        buckets[0] = 2
        buckets[1] = 1
        buckets[buckets.lastIndex] = 1
        assertEquals(HistogramSnapshot(4, 70_101, 0, 70_000, buckets), before)

        metrics.record(Histogram.PROVIDER_ROUND_MS, 10)
        assertEquals("a snapshot does not change afterwards", buckets, before.buckets)
    }

    private companion object {
        const val FULL =
            """{"prompt_tokens":120,"completion_tokens":30,"total_tokens":150,"prompt_tokens_details":{"cached_tokens":100}}"""
    }
}
