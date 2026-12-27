// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a request costs with the standard tools: the bytes the real chat client serializes, and how many requests and tool
 * calls a turn takes. The transport is synthetic and all time is virtual. Bytes are not tokens, and nothing here says how
 * a live model answers. A budget that is exceeded on purpose is raised here, in the change that needs it.
 */
class AssistantEfficiencyTest {
    /** One streamed response: its first event after [firstMs], all others [restMs] later. */
    private class Reply(
        val events: List<JsonObject>,
        val firstMs: Long = 0,
        val restMs: Long = 0,
        val status: Int = 200,
    )

    private class Wire(vararg replies: Reply) : HttpPort {
        private val queue = ArrayDeque(replies.toList())
        val bodies = ArrayList<String>()
        val unused: Int get() = queue.size

        override suspend fun post(request: HttpRequest): HttpResponse = error("only streaming is expected")

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            bodies += request.body
            val reply = queue.removeFirstOrNull() ?: error("a request nobody planned")
            delay(reply.firstMs)
            reply.events.forEachIndexed { i, event ->
                if (i == 1) delay(reply.restMs)
                onLine("data: $event")
                onLine("")
            }
            return reply.status
        }
    }

    private fun usage(prompt: Int, completion: Int, cached: Int? = null): JsonObject = obj(
        *listOfNotNull(
            "prompt_tokens" to prompt, "completion_tokens" to completion,
            cached?.let { "prompt_tokens_details" to obj("cached_tokens" to it) },
        ).toTypedArray(),
    )

    private fun reply(delta: JsonObject, finish: String, usage: JsonObject?, firstMs: Long, restMs: Long) = Reply(
        listOfNotNull(
            obj("choices" to listOf(obj("delta" to delta))),
            obj("choices" to listOf(obj("delta" to obj(), "finish_reason" to finish))),
            usage?.let { obj("choices" to emptyList<Any>(), "usage" to it) },
        ),
        firstMs, restMs,
    )

    private fun says(text: String, usage: JsonObject? = null, firstMs: Long = 0, restMs: Long = 0) =
        reply(obj("content" to text), "stop", usage, firstMs, restMs)

    private fun calls(
        tool: String, vararg args: Pair<String, Any?>, usage: JsonObject? = null, firstMs: Long = 0, restMs: Long = 0,
    ): Reply {
        val function = obj("name" to tool, "arguments" to obj(*args).toString())
        val call = obj("index" to 0, "id" to "call-$tool", "type" to "function", "function" to function)
        return reply(obj("tool_calls" to listOf(call)), "tool_calls", usage, firstMs, restMs)
    }

    private fun TestScope.standard(wire: Wire): AssistantRig {
        val config = ChatCompletionsConfig("https://llm.example.test/v1/chat/completions", "scripted", "test-key", streaming = true)
        return rig(provider = ChatCompletionsProvider(wire, config)).also {
            assertEquals("the budgets are for this registry", STANDARD_TOOLS, it.registry.all.size)
            it.park()
        }
    }

    private fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size
    private fun parsed(body: String): JsonObject = AssistantJson.parseToJsonElement(body) as JsonObject
    private fun encoded(body: JsonObject): String = AssistantJson.encodeToString(JsonElement.serializer(), body)
    private fun JsonObject.messages(): List<JsonObject> = arrOrEmpty("messages").map { it as JsonObject }

    /**
     * [body] with each tool's description in the instructions as well, as the prompt before the change listed them. Only
     * the tool list is put back: the other instructions are today's, so this is not the size of an old release's request.
     */
    private fun describedTwice(body: String, registry: ToolRegistry): String {
        val root = parsed(body)
        val system = root.messages().first()
        val rules = system.str("content")!!.substringBefore("\nTools:\n")
        val tools = registry.all.joinToString("\n") { "- ${it.name}: ${it.description}" + it.guidance?.let { g -> " $g" }.orEmpty() }
        val twice = JsonObject(system + ("content" to JsonPrimitive("$rules\nTools:\n$tools")))
        return encoded(JsonObject(root + ("messages" to JsonArray(listOf(twice) + root.messages().drop(1)))))
    }

    /** The bodies of one turn that looks at the screen and then answers: two requests. */
    private suspend fun TestScope.lookingTurn(prepare: AssistantRig.() -> Unit = {}): List<String> {
        val wire = Wire(calls("layout_describe"), says("A clock and media."))
        val r = standard(wire).apply(prepare)
        val out = r.session.submitAgentTask("Describe what is on the display")
        assertEquals("${out.failure} ${out.report}", TurnStatus.COMPLETED, out.status)
        assertEquals(listOf("layout_describe"), out.executions.map { it.tool })
        assertEquals(2, wire.bodies.size)
        return wire.bodies
    }

    @Test
    fun aRequestStaysWithinItsBudgetAndDescribesEachToolOnce() = runTest {
        val wire = Wire(says("Hello."))
        val r = standard(wire)
        assertEquals(TurnStatus.COMPLETED, r.session.submitAgentTask("Hello").status)
        val body = wire.bodies.single()
        assertEquals(STANDARD_TOOLS, parsed(body).arrOrEmpty("tools").size)
        assertEquals("reading and writing a body does not change its size", body, encoded(parsed(body)))

        val now = bytes(body)
        val twice = bytes(describedTwice(body, r.registry))
        println("AssistantEfficiency: first request $now bytes, $twice with descriptions repeated (reconstructed)")
        assertTrue("$now bytes, budget $FIRST_REQUEST_BYTES", now <= FIRST_REQUEST_BYTES)
        assertTrue("$now bytes against $twice", now * 100L <= twice * 90L)
    }

    @Test
    fun preferencesCostTheirOwnTextInEveryRequestAndNothingElse() = runTest {
        val none = lookingTurn()
        for (n in listOf(10, LongTermMemory.MAX_ENTRIES)) {
            val kept = (1..n).associate { "pref_%02d".format(it) to "Caf\u00e9 $it ".padEnd(100, 'x') }
            val with = lookingTurn { kept.forEach { (key, value) -> memory.remember(key, value) } }
            val text = kept.entries.sumOf { (key, value) -> bytes(key) + bytes(value) }
            val added = with.zip(none) { a, b -> bytes(a) - bytes(b) }
            println("AssistantEfficiency: $n preferences of $text bytes add $added")
            for (cost in added) {
                assertTrue("$n preferences are sent", cost >= text)
                assertTrue("$n: $cost bytes for $text", cost <= text + n * PREFERENCE_SYNTAX_BYTES + PREFERENCES_FIELD_BYTES)
            }
            with.zip(none) { a, b ->
                assertEquals("the instructions are the same", parsed(b).messages().first(), parsed(a).messages().first())
                assertEquals("the tools are the same", parsed(b)["tools"], parsed(a)["tools"])
            }
        }
    }

    @Test
    fun workflowsThatAreNotUsedCostNothing() = runTest {
        val none = lookingTurn { assertTrue(session.workflows.view().isEmpty()) }
        for (n in listOf(1, WorkflowBook.MAX_WORKFLOWS)) {
            val with = lookingTurn {
                val swap = WorkflowStep(WorkflowOp.SWAP, "tile:clock", "tile:media")
                for (i in 1..n) session.workflows.add(Workflow("Bench $i", listOf(swap)))
                assertEquals(n, session.workflows.view().size)
            }
            assertEquals("$n workflows: the same requests, byte for byte", none, with)
        }
    }

    @Test
    fun requestsCallsVirtualTimeAndCacheCoverageAreCounted() = runTest {
        val wire = Wire(
            calls("layout_describe", usage = usage(6_000, 20), firstMs = 300, restMs = 200),
            says("Two windows.", usage(6_200, 10, cached = 5_000), firstMs = 400, restMs = 100),
            says("Hello.", firstMs = 250, restMs = 50),
            says("Bye.", usage(6_300, 5, cached = 0), firstMs = 150, restMs = 50),
        )
        val r = standard(wire)
        for (said in listOf("Describe what is on the display", "Hello", "Goodbye")) {
            assertEquals(said, TurnStatus.COMPLETED, r.session.submitAgentTask(said).status)
        }
        assertEquals(0, wire.unused)

        val seen = r.metrics.snapshot()
        val expected = mapOf(
            Counter.PROVIDER_REQUESTS to 4L,
            Counter.TOOL_CALLS to 1L,
            Counter.PROVIDER_USAGE_REPORTED to 3L,
            Counter.PROVIDER_PROMPT_TOKENS to 18_500L,
            Counter.PROVIDER_PROMPT_TOKENS_REPORTED to 3L,
            Counter.PROVIDER_COMPLETION_TOKENS to 35L,
            // Of four responses one reported a hit and one reported none. The other two are unknown, not uncached.
            Counter.PROVIDER_CACHED_TOKENS to 5_000L,
            Counter.PROVIDER_CACHED_TOKENS_REPORTED to 2L,
        )
        assertEquals(expected, expected.mapValues { (counter, _) -> seen.counter(counter) })

        fun times(h: Histogram) = seen.histograms.getValue(h).let { listOf(it.count, it.sumMs, it.minMs, it.maxMs) }
        // The client hands over tool calls when they are complete, so the first event of the first response is its end.
        assertEquals(listOf(4L, 500L + 400 + 250 + 150, 150L, 500L), times(Histogram.PROVIDER_FIRST_EVENT_MS))
        assertEquals(listOf(4L, 500L + 500 + 300 + 200, 200L, 500L), times(Histogram.PROVIDER_ROUND_MS))
        assertEquals(listOf(3L, 1_000L + 300 + 200, 200L, 1_000L), times(Histogram.TURN_DURATION_MS))
    }

    // ---- without a request

    private fun AssistantRig.touch(id: String, op: EditOp) {
        val done = editor.submit(EditRequest(id, EditSource.TOUCH, editor.live.revision, op))
        assertTrue("$done", done is EditResult.Committed)
    }

    private val swapped = EditOp.SwapPanes(PaneId("p1"), PaneId("p2"))

    /** Local-first, with the first arrangement kept as "Desk" and the windows swapped since. */
    private fun TestScope.desk(wire: Wire): AssistantRig = standard(wire).apply {
        session.localFirst = true
        touch("keep", EditOp.SaveAs("Desk"))
        touch("change", swapped)
    }

    private suspend fun TestScope.takesOneCallAndNoRequest(said: String, tool: String) {
        val wire = Wire()
        val r = desk(wire)
        val before = r.editor.live
        val out = r.session.submitAgentTask(said)
        assertEquals("$said: nothing was sent", 0, wire.bodies.size)
        assertEquals("$said: ${out.failure} ${out.report}", TurnStatus.COMPLETED, out.status)
        assertEquals(said, listOf(tool), out.executions.map { it.tool })
        assertTrue(said, out.executions.single().result.verified)
        assertEquals("$said: one edit", before.revision + 1, r.editor.live.revision)
        assertNotEquals(said, before.layout, r.editor.live.layout)

        val seen = r.metrics.snapshot()
        assertEquals(said, 0L, seen.counter(Counter.PROVIDER_REQUESTS))
        assertEquals(said, 1L, seen.counter(Counter.TOOL_CALLS))
        assertEquals(said, 1L, seen.counter(Counter.LOCAL_TURNS))
        assertFalse(said, Histogram.PROVIDER_FIRST_EVENT_MS in seen.histograms)
    }

    @Test
    fun anExactNamedLayoutTakesOneCallAndNoRequest() = runTest {
        for (said in listOf("Switch to my Desk layout", "Please open the desk screen.", "Load layout Desk")) {
            takesOneCallAndNoRequest(said, "screen_switch")
        }
    }

    @Test
    fun swappingTheTwoWindowsTakesOneCallAndNoRequest() = runTest {
        takesOneCallAndNoRequest("swap the two windows", "layout_swap")
    }

    @Test
    fun aCompleteTwoWindowSequenceRunsLocallyAndUndoesAsOne() = runTest {
        for (said in listOf(
            "Swap the two windows and make the clock bigger",
            "Swap those two windows. Then make Clock wider by one step.",
            "Swap these two windows and show the clock full screen.",
            "Exit full screen, then swap the windows and make Clock bigger.",
        )) {
            val wire = Wire()
            val r = desk(wire)
            if (said.startsWith("Exit")) r.touch("focus", EditOp.Fullscreen(PaneId("p1")))
            val before = r.editor.live
            val out = r.session.submitAgentTask(said)
            assertEquals("$said: ${out.reply}", TurnStatus.COMPLETED, out.status)
            val expected = buildList {
                if (before.fullscreen != null) add("layout_fullscreen")
                add("layout_swap")
                add(if (said.contains("show")) "layout_fullscreen" else "layout_resize")
            }
            assertEquals(expected, out.executions.map { it.tool })
            assertTrue(out.executions.all { it.result.verified && it.result.status == ResultStatus.OK })
            assertEquals(TurnStatus.COMPLETED, r.session.submitAgentTask("Undo that").status)
            assertTrue(said, r.editor.live.sameContentAs(before))
            assertTrue(wire.bodies.isEmpty())
        }
    }

    @Test
    fun anUnresolvedCompoundRequestIsOneWholeInputAndNoPartOfItIsDoneLocally() = runTest {
        for (said in listOf(
            "Swap the two windows and make the clock bigger than the other window",
            "Swap the two windows and make it bigger",
            "Swap those windows and make Clock bigger unless I'm driving",
            "Swap the two windows and make Clock bigger, then play music",
            "swap the two windows, then switch to my Desk layout",
            "Switch to my Desk layout and pause the music",
            "Open my Desk layout and then the clock screen",
        )) {
            val wire = Wire(says("Fine."))
            val r = desk(wire)
            val before = r.editor.live
            val out = r.session.submitAgentTask(said)
            assertEquals(said, "Fine.", out.reply)
            assertTrue(said, out.executions.isEmpty())
            assertEquals(said, before, r.editor.live)

            val people = parsed(wire.bodies.single()).messages().filter { it.str("role") == "user" }.map { it.str("content")!! }
            assertEquals("$said: the context and the words", 2, people.size)
            assertTrue(said, people.first().startsWith("{\"autobahn_context_data\":"))
            assertEquals("the words arrive as they were said", said, people.last())
            assertEquals(said, 0L, r.metrics.snapshot().counter(Counter.LOCAL_TURNS))
        }
    }

    // ---- after a rate limit

    @Test
    fun aRateLimitAfterAChangeRepeatsNeitherTheChangeNorTheRequest() = runTest {
        val wire = Wire(
            calls("layout_swap", "first" to "p1", "second" to "p2"),
            Reply(emptyList(), status = 429),
            says("They are swapped."),
        )
        val r = desk(wire)
        val before = r.editor.live
        val out = r.session.submitAgentTask("Swap the two windows and make the clock bigger than the other window")
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertEquals(TurnFailure(FailureKind.RATE_LIMITED, 429, changedBeforeFailure = true), out.failure)
        assertEquals("The windows changed places.", out.reply)
        assertFalse(dev.quantumbagel.autobahn.assistant.session.PlainResults.of(out)!!.contains("try again", ignoreCase = true))
        assertEquals("the outcome still says what was done", ResultStatus.OK, out.executions.single().result.status)
        val after = r.editor.live
        assertEquals("one edit", before.revision + 1, after.revision)
        assertNotEquals(before.layout, after.layout)

        settle(300_000)
        assertEquals("nothing tries again by itself", 2, wire.bodies.size)
        assertEquals(after, r.editor.live)

        assertEquals(TurnStatus.COMPLETED, r.session.submitAgentTask("What was done so far").status)
        val told = parsed(wire.bodies.last()).messages().single { it.str("role") == "tool" }
        assertEquals("call-layout_swap", told.str("tool_call_id"))
        assertEquals("the model is told that it took effect", "ok", parsed(told.str("content")!!).str("status"))
        assertEquals(after, r.editor.live)

        val seen = r.metrics.snapshot()
        assertEquals(3L, seen.counter(Counter.PROVIDER_REQUESTS))
        assertEquals(1L, seen.counter(Counter.PROVIDER_RATE_LIMITS))
        assertEquals(1L, seen.counter(Counter.TOOL_CALLS))
        assertEquals(1L, seen.counter(Counter.ACTION_SUCCESS))
        assertEquals(0L, seen.counter(Counter.LOCAL_TURNS))
    }

    private companion object {
        const val STANDARD_TOOLS = 36

        const val FIRST_REQUEST_BYTES = 27_500

        /** Four quotes, escaped because the context is JSON inside a JSON string, a colon and a comma. */
        const val PREFERENCE_SYNTAX_BYTES = 10

        /** The `preferences` field around them. */
        const val PREFERENCES_FIELD_BYTES = 18
    }
}
