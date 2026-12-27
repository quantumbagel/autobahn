// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest

import dev.quantumbagel.autobahn.assistant.provider.ScriptView
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.AppActionTool
import dev.quantumbagel.autobahn.assistant.tools.InstalledAppsTool
import dev.quantumbagel.autobahn.assistant.tools.LayoutCloseTool
import dev.quantumbagel.autobahn.assistant.tools.LayoutFullscreenTool
import dev.quantumbagel.autobahn.assistant.tools.LayoutPlaceTool
import dev.quantumbagel.autobahn.assistant.tools.LayoutRecoveryLog
import dev.quantumbagel.autobahn.assistant.tools.LayoutResizeTool
import dev.quantumbagel.autobahn.assistant.tools.LayoutSwapTool
import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Offline research: how many model requests the five S27 tablet tasks need when calls whose inputs are already known
 * share a reply. Only the reply boundaries differ between arrangements; calls, arguments and order do not. The live run
 * recorded request counts, not call lists, so the serial sequences are the ones that fit those counts.
 *
 * Every id a scripted call uses is looked up in the request the model was sent, so a call that needs an earlier result
 * cannot be scripted before it. This measures what the session allows, not what a live model would choose.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowRoundTripTest {
    /** [readsResult]: an argument comes from an earlier call of the same turn, so this one needs a new reply. */
    private class Planned(
        val tool: String,
        val readsResult: Boolean = false,
        val args: (ScriptView) -> List<Pair<String, Any?>> = { emptyList() },
    )

    private class Task(
        val name: String,
        val request: String,
        val calls: List<Planned>,
        val types: String? = null,
        val achieved: (ScreenView) -> Boolean,
    )

    private enum class Arrangement(val newReply: (before: Planned, next: Planned) -> Boolean) {
        SERIAL({ _, _ -> true }),

        /** The catalog is read before anything is placed, as a model that asks for it may insist on. */
        CATALOG_FIRST({ before, next -> next.readsResult || before.tool == "installed_apps" }),
        GROUPED({ _, next -> next.readsResult });

        fun replies(calls: List<Planned>): List<List<Planned>> {
            val out = mutableListOf(mutableListOf(calls.first()))
            calls.zipWithNext { before, next ->
                if (newReply(before, next)) out += mutableListOf(next) else out.last() += next
            }
            return out
        }
    }

    private data class Did(val tool: String, val arguments: JsonObject?, val status: ResultStatus)

    /** What must not depend on the arrangement. */
    private data class Effects(
        val did: List<Did>,
        val screen: ScreenView,
        val fieldText: String?,
        val writes: List<String?>,
        val asked: List<ConsequenceKind>,
    )

    private class Measured(val effects: Effects, val rounds: Int, val requestBytes: Int)

    // ---- what the model can know, read only from the request it was sent

    private fun pane(view: ScriptView, pkg: String): String =
        checkNotNull(view.request.context.objOrNull("screen")).arrOrEmpty("panes").map { it as JsonObject }
            .single { it.str("content") == "app:$pkg" }.str("pane")!!

    private fun listedApp(view: ScriptView, label: String): String =
        checkNotNull(view.lastOutput("installed_apps")).arrOrEmpty("items").map { it as JsonObject }
            .single { it.objOrNull("data")?.str("label") == label }.str("id")!!

    private fun said(view: ScriptView, words: String): String = words.also { check(it in view.lastUserText.orEmpty()) }

    private fun editableField(view: ScriptView): String? =
        view.lastOutput("app_action")?.arrOrEmpty("items")?.map { it as JsonObject }?.singleOrNull { item ->
            item.objOrNull("fields")!!.arrOrEmpty("actions").any { (it as JsonPrimitive).content == "type" }
        }?.str("id")

    // ---- the tasks

    private fun typeInProbe(text: String) = listOf(
        Planned("app_action") { listOf("op" to "inspect", "pane" to pane(it, PROBE)) },
        Planned("app_action", readsResult = true) {
            listOf("op" to "act", "node" to checkNotNull(editableField(it)), "action" to "type", "text" to said(it, text))
        },
        Planned("app_action") { listOf("op" to "finish") },
    )

    private fun swap() = Planned("layout_swap") { listOf("first" to pane(it, PROBE), "second" to pane(it, CALC)) }

    private fun widen(pkg: String) =
        Planned("layout_resize") { listOf("pane" to pane(it, pkg), "direction" to "bigger") }

    private fun ScreenView.of(pkg: String): PaneView? = panes.singleOrNull { it.descriptor == "app:$pkg" }
    private fun ScreenView.box(pkg: String) = of(pkg)!!.boundsDp
    private fun ScreenView.shows(vararg pkgs: String) =
        panes.map { it.descriptor }.toSet() == pkgs.map { "app:$it" }.toSet() && panes.all { it.visible }

    private val tasks = listOf(
        Task(
            "split + type",
            "Open Calculator in a new window on the right of the probe. Then type Orbit 42 into the probe's editable field. Don't press Enter or submit it.",
            listOf(
                Planned("installed_apps"),
                Planned("layout_place") {
                    listOf("content" to said(it, "Calculator"), "beside" to pane(it, PROBE), "side" to "end")
                },
            ) + typeInProbe("Orbit 42"),
            types = "Orbit 42",
        ) { it.shows(PROBE, CALC) && it.box(PROBE).x < it.box(CALC).x },
        Task(
            "swap + widen",
            "Swap those two windows. Then make Calculator wider by one step, without closing either window.",
            listOf(swap(), widen(CALC)),
        ) {
            it.shows(PROBE, CALC) && it.box(CALC).x < it.box(PROBE).x && it.box(CALC).width > it.box(PROBE).width
        },
        Task(
            "third + type",
            "Put the installed Clock app, not the clock tile, below Calculator. Leave the probe where it is. Replace the text in the probe's editable field with Lunar 73, without submitting it.",
            listOf(
                Planned("installed_apps"),
                // "Clock" alone is also a tile, so this takes the id from a catalog. The first task's is still in the history.
                Planned("layout_place") {
                    listOf("content" to listedApp(it, "Clock"), "beside" to pane(it, CALC), "side" to "bottom")
                },
            ) + typeInProbe("Lunar 73"),
            types = "Lunar 73",
        ) {
            it.shows(PROBE, CALC, CLOCK) && it.box(CLOCK).y > it.box(CALC).y && it.box(PROBE).x > it.box(CALC).x
        },
        Task(
            "close + fullscreen",
            "Close just the Clock app window, then show the probe full screen. Keep Calculator open behind it.",
            listOf(
                Planned("layout_close") { listOf("pane" to pane(it, CLOCK)) },
                Planned("layout_fullscreen") { listOf("pane" to pane(it, PROBE)) },
            ),
        ) { it.of(CLOCK) == null && it.of(CALC) != null && it.fullscreen == it.of(PROBE)!!.id },
        Task(
            "restore + swap + widen",
            "Exit full screen. Swap the two remaining windows again and make the probe wider than Calculator.",
            listOf(Planned("layout_fullscreen") { listOf("restore" to true) }, swap(), widen(PROBE)),
        ) {
            it.fullscreen == null && it.shows(PROBE, CALC) && it.box(PROBE).x < it.box(CALC).x &&
                    it.box(PROBE).width > it.box(CALC).width
        },
    )

    // ---- the runs

    private fun TestScope.newRig(provider: ScriptedProvider) = AssistantRig(
        now = { 1_000_000L + testScheduler.currentTime }, scope = backgroundScope,
        corpus = RigCorpus(apps = APPS, appUis = PROBE_UI),
        initialScreen = { Screens.row(listOf("app:$PROBE"), it) },
        profile = DisplayProfiles.TABLET, provider = provider,
    ).apply {
        park()
        // As on the tablet: the probe may be operated, and its text is not shared with the model.
        grant(PROBE, Grant.CONTROL)
    }

    /** The seven tools and the round limits of the live run. */
    private fun TestScope.liveLikeSession(r: AssistantRig, workflows: WorkflowBook = WorkflowBook()): AssistantSession {
        val log = LayoutRecoveryLog()
        val tools = ToolRegistry.of(
            listOf(
                InstalledAppsTool(r.apps), LayoutPlaceTool(r.dashboard, log), LayoutSwapTool(r.dashboard, log),
                LayoutResizeTool(r.dashboard, log), LayoutCloseTool(r.dashboard, log),
                LayoutFullscreenTool(r.dashboard, log), AppActionTool(r.control, r.dashboard, r.clock),
            ),
        )
        return AssistantSession(
            r.provider, tools, r.monitor, r.confirmations, r.clock, backgroundScope, r.dashboard, r.apps,
            permissions = r.permissions, limits = SessionLimits(maxToolRounds = 4, maxAppRounds = 5), workflows = workflows,
        )
    }

    private fun ScriptedProvider.plan(task: Task, arrangement: Arrangement) {
        for (reply in arrangement.replies(task.calls)) {
            enqueue(ScriptedProvider.react { view -> reply.map { call(it.tool, *it.args(view).toTypedArray()) } })
        }
        enqueue(say("Done."))
    }

    private suspend fun TestScope.run(arrangement: Arrangement): List<Measured> {
        val provider = ScriptedProvider()
        val r = newRig(provider)
        val session = liveLikeSession(r)
        return tasks.map { task ->
            val at = "$arrangement, ${task.name}"
            provider.plan(task, arrangement)
            val sentBefore = provider.requests.size
            val actsBefore = r.control.acts.size
            val askedBefore = r.confirmations.asked.size

            val out = session.submitAgentTask(task.request)

            val sent = provider.requests.drop(sentBefore)
            val acts = r.control.acts.drop(actsBefore).map { it.second }
            assertEquals("$at: ${out.failure} ${out.report}", TurnStatus.COMPLETED, out.status)
            assertEquals("$at: the whole script ran", 0, provider.remainingSteps)
            assertEquals("$at: every call ran, in order", task.calls.map { it.tool }, out.executions.map { it.tool })
            out.executions.forEach {
                assertEquals("$at, ${it.tool}: ${it.result.message}", ResultStatus.OK, it.result.status)
                assertTrue("$at, ${it.tool}: ${it.result.unverifiedReason}", it.result.verified)
            }
            // Sharing the probe's text is offered and declined, as in the live run. No action needs confirming.
            val asked = r.confirmations.asked.drop(askedBefore).map { it.kind }
            assertTrue("$at: $asked", asked.all { it == ConsequenceKind.ALLOW_APP })
            assertEquals("$at: one write per requested text", listOfNotNull(task.types), acts.map { it.text })
            assertTrue("$at: nothing but typing", acts.all { it.kind == UiActionKind.TYPE })
            if (task.types != null) {
                assertNull("$at: no field is known before it is inspected", editableField(ScriptView(sent.first())))
            }
            val screen = r.dashboard.view()
            assertTrue("$at: $screen", task.achieved(screen))
            val field = r.control.ui(PROBE)!!.screens.getValue("home").single { it.id == FIELD }.label
            task.types?.let { assertEquals(at, it, field) }
            Measured(
                Effects(
                    out.executions.map { Did(it.tool, it.arguments, it.result.status) },
                    screen, field, acts.map { it.text }, asked,
                ),
                sent.size, sent.sumOf(::bodyBytes),
            )
        }
    }

    /** The request body the real chat client would post, in UTF-8 bytes. Nothing is sent. */
    private fun bodyBytes(request: ModelRequest): Int = client.body(request).toString().toByteArray().size

    private val client = ChatCompletionsProvider(
        object : HttpPort {
            override suspend fun post(request: HttpRequest): HttpResponse = error("offline")
            override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int = error("offline")
        },
        ChatCompletionsConfig("https://llm.example.test/v1/chat/completions", "scripted", { error("offline") }),
    )

    @Test
    fun groupingKnownCallsSavesRequestsAndChangesNothingElse() = runTest {
        val runs = Arrangement.entries.associateWith { run(it) }
        val serial = runs.getValue(Arrangement.SERIAL)
        for ((arrangement, measured) in runs) tasks.forEachIndexed { i, task ->
            assertEquals("$arrangement, ${task.name}", serial[i].effects, measured[i].effects)
        }
        println(table(runs))

        fun rounds(a: Arrangement) = runs.getValue(a).map { it.rounds }
        assertEquals("as counted on the tablet", listOf(6, 3, 6, 3, 4), rounds(Arrangement.SERIAL))
        assertEquals(listOf(4, 2, 4, 2, 2), rounds(Arrangement.CATALOG_FIRST))
        assertEquals(listOf(3, 2, 3, 2, 2), rounds(Arrangement.GROUPED))
    }

    @Test
    fun restoringTheNamedLayoutDoesNotReplayPreviousTextEntry() = runTest {
        val provider = ScriptedProvider()
        val r = newRig(provider)
        val initial = r.editor.live.layout
        val session = r.session
        session.localFirst = true
        // Recreate the three windows, including the two fixture writes, before saving the arrangement.
        for (task in tasks.take(3)) {
            provider.plan(task, Arrangement.CATALOG_FIRST)
            assertEquals(TurnStatus.COMPLETED, session.submitAgentTask(task.request).status)
        }
        val desk = r.editor.live.layout
        assertTrue(tasks[2].achieved(r.dashboard.view()))
        assertEquals(2, r.control.acts.size)
        fun edit(id: String, op: EditOp) {
            val request = EditRequest(id, EditSource.TOUCH, r.editor.live.revision, op)
            assertTrue(r.editor.submit(request) is EditResult.Committed)
        }
        edit("keep", EditOp.SaveAs("Desk"))
        session.end()
        suspend fun restore(id: String): Int {
            edit(id, EditOp.ReplaceScreen(initial))
            val before = provider.requests.size
            val result = session.submitAgentTask("Switch to my Desk layout")
            assertEquals(TurnStatus.COMPLETED, result.status)
            assertEquals("screen_switch", result.executions.single().tool)
            assertTrue(result.executions.single().result.verified)
            assertEquals(desk, r.editor.live.layout)
            assertEquals("the layout never retypes anything", 2, r.control.acts.size)
            return provider.requests.size - before
        }
        assertEquals(0, restore("online"))
        assertEquals(0, restore("again"))
        session.close()
    }

    @Test
    fun aWholeWorkflowSurvivesReopeningAndUsesFreshInputWithoutAModel() = runTest {
        val store = InMemoryWorkflowStore()
        val provider = ScriptedProvider()
        val r = newRig(provider)
        val session = liveLikeSession(r, WorkflowBook(store))
        session.submitAgentTask("Start recording workflow Workbench")
        for (task in tasks.take(2)) {
            provider.plan(task, Arrangement.CATALOG_FIRST)
            assertEquals(TurnStatus.COMPLETED, session.submitAgentTask(task.request).status)
        }
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        val saved = session.submitAgentTask("Finish recording")
        assertEquals(saved.reply, TurnStatus.COMPLETED, saved.status)
        val steps = store.load().single().steps
        assertEquals(listOf(WorkflowOp.PLACE, WorkflowOp.TYPE, WorkflowOp.SWAP, WorkflowOp.RESIZE), steps.map { it.op })
        assertTrue("no original text or transient ids", listOf("Orbit", FIELD, "p1", "p2").none { it in steps.toString() })
        session.close()

        val silent = ScriptedProvider()
        val fresh = newRig(silent)
        val restored = liveLikeSession(fresh, WorkflowBook(store))
        // No sharing question for local execution: approve only the fresh typing step.
        fresh.confirmations.answer(ConfirmationAnswer.APPROVED)
        val ran = restored.submitAgentTask("Run Workbench with Lunar 73")
        assertEquals(ran.reply, TurnStatus.COMPLETED, ran.status)
        assertEquals(ConsequenceKind.UNCLASSIFIED_APP_ACTION, fresh.confirmations.asked.single().kind)
        assertEquals(listOf("Lunar 73"), fresh.control.acts.map { it.second.text })
        assertEquals(r.dashboard.view().panes, fresh.dashboard.view().panes)
        assertTrue(restored.messages.isEmpty())
        assertTrue(silent.requests.isEmpty())
        assertEquals(1L, restored.metrics.snapshot().counter(Counter.WORKFLOW_RUNS))
        assertEquals(0L, restored.metrics.snapshot().counter(Counter.PROVIDER_REQUESTS))
        println("Workbench: ${provider.requests.size} scripted requests during training, ${silent.requests.size} on replay")
        restored.close()
    }

    @Test
    fun theFiveLearnedRequestsReproduceEveryWindowWithoutSendingAnyModelRequests() = runTest {
        val store = InMemoryWorkflowStore()
        val model = ScriptedProvider()
        val teaching = newRig(model)
        val first = liveLikeSession(teaching, WorkflowBook(store))
        val snapshots = tasks.mapIndexed { i, task ->
            model.plan(task, Arrangement.SERIAL)
            val outcome = first.submitAgentTask(task.request)
            assertEquals(task.name, TurnStatus.COMPLETED, outcome.status)
            assertTrue(task.name, task.achieved(teaching.dashboard.view()))
            teaching.confirmations.answer(ConfirmationAnswer.APPROVED)
            val saved = first.submitAgentTask("Remember that as Arrangement $i")
            assertEquals("${task.name}: ${saved.reply}", TurnStatus.COMPLETED, saved.status)
            teaching.dashboard.view().panes
        }
        assertEquals(22, model.requests.size)
        assertEquals(tasks.size, store.load().size)
        assertTrue(tasks.mapNotNull { it.types }.none { it in store.load().toString() })
        first.close()

        val silent = ScriptedProvider()
        val fresh = newRig(silent)
        val replay = liveLikeSession(fresh, WorkflowBook(store))
        val expectedWrites = mutableListOf<String>()
        tasks.forEachIndexed { i, task ->
            val suffix = if (task.types == null) "" else {
                fresh.confirmations.answer(ConfirmationAnswer.APPROVED)
                expectedWrites.add("Updated $i")
                " with ${expectedWrites.last()}"
            }
            val outcome = replay.submitAgentTask("Run workflow Arrangement $i$suffix")
            assertEquals("${task.name}: ${outcome.reply}", TurnStatus.COMPLETED, outcome.status)
            assertTrue(task.name, task.achieved(fresh.dashboard.view()))
            assertEquals(task.name, snapshots[i], fresh.dashboard.view().panes)
            assertEquals(task.name, expectedWrites, fresh.control.acts.map { it.second.text })
            assertTrue(task.name, silent.requests.isEmpty() && replay.messages.isEmpty())
        }
        val metrics = replay.metrics.snapshot()
        assertEquals(5L, metrics.counter(Counter.WORKFLOW_RUNS))
        assertEquals(0L, metrics.counter(Counter.PROVIDER_REQUESTS))
        assertEquals(2, fresh.confirmations.asked.size)
        println("Five learned tasks: ${model.requests.size} scripted training requests, ${silent.requests.size} replay requests, " +
                "${metrics.counter(Counter.TOOL_CALLS)} local calls, ${fresh.control.acts.size} fresh writes")
        replay.close()
    }

    @Test
    fun aFailedPrerequisiteMustNotBeReportedAsCompleted() = runTest {
        val model = ScriptedProvider()
        val rig = newRig(model)
        val session = liveLikeSession(rig)
        model.enqueue(
            step(
                call("layout_resize", "pane" to "p1", "direction" to "bigger"),
                call("layout_place", "content" to "Calculator", "beside" to "p1", "side" to "end"),
            ),
            say("Finished."),
        )
        val outcome = session.submitAgentTask("If you can make the only window wider, then open Calculator beside it.")
        assertEquals(ResultStatus.REJECTED, outcome.executions.first().result.status)
        assertEquals(TurnStatus.NOT_DONE, outcome.status)
        assertEquals("the dependent placement was skipped", 1, outcome.executions.size)
        assertEquals(1, rig.editor.live.layout.panes.size)
        println("Failure probe: ${outcome.executions.map { it.tool to it.result.status }}; " +
                "panes=${rig.editor.live.layout.panes.size}, status=${outcome.status}")
        session.close()
    }

    private fun table(runs: Map<Arrangement, List<Measured>>): String = buildString {
        appendLine("WindowRoundTrip: scripted requests / total request body bytes (offline, not a live model)")
        tasks.forEachIndexed { i, task ->
            appendLine("${task.name} (${task.calls.size} calls): " + runs.entries.joinToString { (a, m) -> "$a ${m[i].rounds} / ${m[i].requestBytes}" })
        }
        append("total (${tasks.sumOf { it.calls.size }} calls): " + runs.entries.joinToString { (a, m) ->
            "$a ${m.sumOf { it.rounds }} / ${m.sumOf { it.requestBytes }}"
        })
    }

    private companion object {
        const val PROBE = "com.example.probe"
        const val CALC = "com.example.calculator"
        const val CLOCK = "com.example.clock"
        const val FIELD = "n7"

        const val APPS = """{"apps": [
            {"package": "$PROBE", "label": "probe (embeddable)", "modes": ["embedded"], "control": "accessibility"},
            {"package": "$CALC", "label": "Calculator", "modes": ["embedded"]},
            {"package": "$CLOCK", "label": "Clock", "modes": ["embedded"]}
        ]}"""

        const val PROBE_UI = """{"apps": [{"package": "$PROBE", "available": true, "start": "home", "screens": {"home": [
            {"id": "n3", "role": "button", "label": "Count 0", "actions": ["click"]},
            {"id": "$FIELD", "role": "text_field", "label": "", "actions": ["type", "submit"]},
            {"id": "n9", "role": "button", "label": "Submit", "actions": ["click"]}
        ]}}]}"""
    }
}
