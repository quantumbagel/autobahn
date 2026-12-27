// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.AppActionTool
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRun
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRunner
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowRunnerTest {
    /** Real tools behind the real gate of a session; each call is made in a turn of its own. */
    private class Desk(scope: TestScope, screen: List<String>) {
        private val provider = ScriptedProvider()
        val rig = AssistantRig(
            now = { 1_000_000L + scope.testScheduler.currentTime }, scope = scope.backgroundScope,
            corpus = RigCorpus(apps = APPS, appUis = UIS), initialScreen = { Screens.row(screen, it) },
            profile = DisplayProfiles.TABLET, provider = provider,
        ).apply {
            park()
            grant(PROBE, Grant.CONTROL)
            grant(FINDER, Grant.CONTROL)
        }
        val calls = ArrayList<Pair<String, JsonObject>>()
        val questions = ArrayList<String>()

        /** Called around the nth call. */
        var before: (Int) -> Unit = {}
        var after: (Int) -> Unit = {}
        var seen: (ToolExecution) -> ToolExecution = { it }
        var approve: () -> Boolean = { true }

        /** What the person said: typing other words is confirmed by the tool as well. */
        // The fake provider supplies a single tool here, not another workflow invocation.
        var request = "Use the supplied text Orbit 42"

        val tools: List<String> get() = calls.map { it.first }
        val ops: List<String?> get() = calls.filter { it.first == "app_action" }.map { it.second.str("op") }
        val acts: List<UiAction> get() = rig.control.acts.map { it.second }
        val shown: List<String> get() = rig.dashboard.view().panes.map { it.descriptor }

        suspend fun run(
            vararg steps: WorkflowStep,
            text: String? = null,
            dashboard: DashboardHost = rig.dashboard,
            apps: AppCatalogPort? = rig.apps,
            registry: ToolRegistry = rig.registry,
            limits: SessionLimits = SessionLimits(),
        ): WorkflowRun = WorkflowRunner(dashboard, apps, rig.permissions, registry, limits).run(
            Workflow("Workbench", steps.toList()), text,
            execute = { tool, args ->
                calls += tool to args
                val n = calls.size
                before(n)
                provider.enqueue(step(Move.Call(tool, args)), say("Done."))
                val execution = rig.session.submitAgentTask(request).executions.single()
                after(n)
                seen(execution)
            },
            approveTyping = {
                questions += it
                approve()
            },
        )

        private var edits = 0

        fun edit(op: EditOp) {
            val r = rig.editor.submit(EditRequest("test-${++edits}", EditSource.TOUCH, rig.editor.live.revision, op))
            assertTrue("$r", r is EditResult.Committed)
        }

        fun shows(vararg nodes: UiNode, app: String = PROBE, page: String = "home") {
            (rig.control.ui(app)!!.screens as MutableMap<String, List<UiNode>>)[page] = nodes.toList()
        }
    }

    private fun TestScope.desk(vararg screen: String = arrayOf(PROBE_REF, CALC_REF)) = Desk(this, screen.toList())

    private val swap = WorkflowStep(WorkflowOp.SWAP, PROBE_REF, CALC_REF)
    private val type = WorkflowStep(WorkflowOp.TYPE, PROBE_REF)
    private fun place(target: String, other: String = "", side: String = "") =
        WorkflowStep(WorkflowOp.PLACE, target, other, side)

    private fun close(target: String) = WorkflowStep(WorkflowOp.CLOSE, target)
    private fun textField(id: String = "n7", label: String = "", behind: Boolean = false) =
        UiNode(id, "text_field", label, setOf(UiActionKind.TYPE, UiActionKind.SUBMIT), behind = behind)

    private val typed = listOf(UiAction(UiActionKind.TYPE, "n7", "Orbit 42"))

    // ---- what works

    @Test
    fun everyStepIsDoneInOrder() = runTest {
        val d = desk(PROBE_REF)
        val run = d.run(
            place(CALC_REF, PROBE_REF, "end"), type, swap,
            WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "bigger"),
            WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "smaller"),
            WorkflowStep(WorkflowOp.FULLSCREEN, PROBE_REF), WorkflowStep(WorkflowOp.RESTORE), close(CALC_REF),
            text = "Orbit 42",
        )
        assertEquals(WorkflowRun(true, "All 8 steps were done. The text was typed, not submitted."), run)
        assertEquals(
            listOf(
                "layout_place", "app_action", "app_action", "app_action", "app_action", "layout_swap", "layout_resize",
                "layout_resize", "layout_fullscreen", "layout_fullscreen", "layout_close",
            ),
            d.tools,
        )
        assertEquals(typed, d.acts)
        assertEquals(listOf(PROBE_REF), d.shown)
    }

    @Test
    fun windowsAreFoundWhereTheyAreNow() = runTest {
        for ((screen, pane) in listOf(arrayOf(PROBE_REF, CALC_REF) to "p2", arrayOf(CALC_REF, PROBE_REF) to "p1")) {
            val d = desk(*screen)
            val revision = d.rig.editor.live.revision
            assertTrue(d.run(close(CALC_REF)).completed)
            assertEquals(pane, d.calls.single().second.str("pane"))
            assertEquals(revision, d.calls.single().second.long("base_revision"))
        }
    }

    @Test
    fun theSameStepTwiceIsTwoChanges() = runTest {
        val d = desk()
        assertTrue(d.run(swap, swap).completed)
        assertEquals(2, d.calls.map { it.second }.distinct().size)
    }

    @Test
    fun aWindowIsReplacedAndASavedLayoutShown() = runTest {
        val d = desk(PROBE_REF, "tile:clock")
        d.edit(EditOp.SaveAs("Desk"))
        assertTrue(d.run(WorkflowStep(WorkflowOp.REPLACE, CALC_REF, "tile:clock")).completed)
        assertEquals(listOf(PROBE_REF, CALC_REF), d.shown)
        assertTrue(d.run(WorkflowStep(WorkflowOp.SCREEN, "desk"), close("tile:clock")).completed)
        assertEquals(listOf(PROBE_REF), d.shown)
        assertEquals("Desk", d.calls[1].second.str("name"))
    }

    @Test
    fun placingDependsOnWhatIsThere() = runTest {
        val fresh = desk(PROBE_REF)
        assertTrue(fresh.run(place(CALC_REF, side = "start")).completed)
        assertEquals("start", fresh.calls.single().second.str("side"))
        assertFalse("beside" in fresh.calls.single().second)

        val open = desk()
        assertEquals(WorkflowRun(true, "The step was done."), open.run(place(CALC_REF)))
        assertFalse(open.run(place(CALC_REF, side = "start")).completed)
        open.edit(EditOp.Fullscreen(PaneId("p1")))
        assertFalse("behind the full screen one", open.run(place(CALC_REF)).completed)
        assertTrue(open.calls.isEmpty())

        val away = desk()
        away.edit(EditOp.MinimizePane(PaneId("p2")))
        assertFalse("not beside anything while minimized", away.run(place(CALC_REF, PROBE_REF)).completed)
        assertTrue(away.calls.isEmpty())
        assertTrue(away.run(place(CALC_REF)).completed)
        assertTrue(away.rig.dashboard.view().panes.none { it.minimized })
    }

    // ---- prerequisites

    private fun assertNothingDone(d: Desk, run: WorkflowRun, why: String = "") {
        assertFalse(why, run.completed)
        assertTrue("$why: ${run.message}", run.message.startsWith("Nothing was done. "))
        assertTrue(why, d.calls.isEmpty() && d.questions.isEmpty())
    }

    @Test
    fun nothingStartsWithoutWhatTheWorkflowNeeds() = runTest {
        val d = desk()
        assertNothingDone(d, d.run(), "no steps")
        assertNothingDone(d, d.run(swap, WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "huge")), "no such size")
        assertNothingDone(d, d.run(swap, place("app:com.example.absent")), "not installed")
        assertNothingDone(d, d.run(swap, close("app:com.example.Calculator")), "another package")
        assertNothingDone(d, d.run(swap, apps = null), "no catalog")
        assertNothingDone(d, d.run(swap, place("tile:nothing")), "no such tile")
        assertNothingDone(d, d.run(swap, WorkflowStep(WorkflowOp.SCREEN, "Nowhere")), "no such layout")
        val fewer = ToolRegistry.of(d.rig.registry.all.filter { it.name != "layout_close" })
        assertNothingDone(d, d.run(swap, close(CALC_REF), registry = fewer), "no such tool")
        assertNothingDone(d, d.run(swap, swap, limits = SessionLimits(maxToolCallsPerTurn = 1)), "too many calls")
        val gone = DashboardHost({ d.rig.editor }, d.rig.tiles, { d.rig.profile }, isOpen = { false })
        assertNothingDone(d, d.run(swap, dashboard = gone), "no display")
    }

    @Test
    fun nothingStartsWithoutWhatTypingNeeds() = runTest {
        val d = desk()
        for (text in listOf(null, "", "  ", "x".repeat(201), "one\ntwo", "one\u2028two", "one\u202Etwo", "one\u2067two")) {
            assertNothingDone(d, d.run(swap, type, text = text), "text of ${text?.length}")
        }
        assertNothingDone(d, d.run(type, text = "Orbit 42", limits = SessionLimits(maxAppCallsPerTurn = 3)), "too many calls")
        d.rig.grant(CALC, Grant.CONTROL)
        assertNothingDone(d, d.run(swap, WorkflowStep(WorkflowOp.TYPE, CALC_REF), text = "Orbit 42"), "can't be operated")
        d.rig.permissions.revoke(PROBE, Grant.CONTROL)
        assertNothingDone(d, d.run(swap, type, text = "Orbit 42"), "not allowed")
        assertTrue("nobody was asked to allow it", d.rig.confirmations.asked.isEmpty())
    }

    @Test
    fun theLongestTextAndTheFewestCallsAreEnough() = runTest {
        val d = desk().apply { request = "x".repeat(200) }
        assertTrue(d.run(type, text = d.request, limits = SessionLimits(maxAppCallsPerTurn = 4)).completed)
        assertEquals(d.request, d.acts.single().text)
    }

    // ---- stopping part way

    @Test
    fun aMissingWindowStopsTheRest() = runTest {
        val d = desk()
        assertEquals(
            WorkflowRun(
                false,
                "Stopped at step 3 of 4. A window it needs isn't open. The step changed nothing. " +
                    "Steps 1 to 2 were done and stay.",
            ),
            d.run(swap, swap, close(CLOCK_REF), swap),
        )
        assertEquals(2, d.calls.size)
    }

    @Test
    fun aWindowThatCannotBeToldApartIsLeftAlone() = runTest {
        val d = desk(PROBE_REF, CALC_REF, CALC_REF)
        assertFalse(d.run(close(CALC_REF)).completed)
        assertFalse(d.run(place(CALC_REF, PROBE_REF)).completed)
        assertFalse("it would be open twice", d.run(WorkflowStep(WorkflowOp.REPLACE, PROBE_REF, CALC_REF)).completed)
        assertTrue(d.calls.isEmpty())
    }

    @Test
    fun aRefusedStepIsNotTriedAgain() = runTest {
        val d = desk()
        val run = d.run(WorkflowStep(WorkflowOp.RESTORE), swap)
        assertEquals("Stopped at step 1 of 2. The step was refused. The step changed nothing.", run.message)
        assertEquals(1, d.calls.size)
    }

    @Test
    fun aWindowThatWasNotSeenToAppearStopsTheRest() = runTest {
        val failed = desk(PROBE_REF).apply { rig.paneHost.failing += CLOCK }
        val waiting = desk(PROBE_REF).apply { rig.paneHost.leavePending = true }
        for (d in listOf(failed, waiting)) {
            val run = d.run(place(CLOCK_REF, PROBE_REF), close(PROBE_REF))
            assertFalse(run.completed)
            assertTrue(run.message, "The layout changed" in run.message)
            assertEquals(1, d.calls.size)
            assertEquals(listOf(PROBE_REF, CLOCK_REF), d.shown)
        }
    }

    @Test
    fun aResultThatIsNotCertainIsNotSuccess() = runTest {
        val changes = listOf<(ToolExecution) -> ToolExecution>(
            { it.copy(result = it.result.copy(verified = false)) },
            { it.copy(blockedAt = GateStage.CONFIRMATION) },
            { it.copy(tool = "layout_close") },
            { it.copy(result = it.result.copy(facts = it.result.facts - "revision")) },
            { it.copy(result = it.result.copy(facts = it.result.facts - "first")) },
        )
        for ((i, change) in changes.withIndex()) {
            val d = desk().apply { seen = change }
            assertFalse("change $i", d.run(swap, swap).completed)
            assertEquals("change $i", 1, d.calls.size)
        }
    }

    @Test
    fun aChangeBySomebodyElseIsNeverBuiltOn() = runTest {
        val turn = EditOp.SwapPanes(PaneId("p1"), PaneId("p2"))
        val between = desk().apply { after = { edit(turn) } }
        assertTrue("changed meanwhile" in between.run(swap, swap).message)
        assertEquals(1, between.calls.size)

        val overtaken = desk().apply { before = { edit(turn) } }
        val revision = overtaken.rig.editor.live.revision
        assertFalse(overtaken.run(swap, swap).completed)
        assertEquals(1, overtaken.calls.size)
        assertEquals("only the other change was made", revision + 1, overtaken.rig.editor.live.revision)
    }

    @Test
    fun aWindowThatWentToAnotherSideIsNotSuccess() = runTest {
        // Five windows of 280 dp don't fit side by side, so the editor puts the fifth where there is room.
        val d = desk(PROBE_REF, CALC_REF, CLOCK_REF, FINDER_REF)
        val run = d.run(place("tile:places", side = "start"), close(CALC_REF))
        assertFalse(run.completed)
        assertTrue(run.message, "The layout changed, but" in run.message)
        assertEquals(listOf("layout_place"), d.tools)
        assertTrue("it is there, and stays", "tile:places" in d.shown && CALC_REF in d.shown)
    }

    @Test
    fun everySideNextToAWindowIsSeen() = runTest {
        for (side in listOf("", "start", "end", "top", "bottom")) {
            val fresh = desk(PROBE_REF, CALC_REF)
            assertTrue("new, $side", fresh.run(place(CLOCK_REF, PROBE_REF, side)).completed)
            val moved = desk(PROBE_REF, CALC_REF, CLOCK_REF)
            assertTrue("moved, $side", moved.run(place(CLOCK_REF, PROBE_REF, side)).completed)
        }
    }

    @Test
    fun nothingIsArrangedBehindAFullScreenWindow() = runTest {
        val d = desk().apply { edit(EditOp.Fullscreen(PaneId("p1"))) }
        for (step in listOf(
            swap, WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "bigger"), place(PROBE_REF, CALC_REF),
            WorkflowStep(WorkflowOp.REPLACE, "tile:places", CALC_REF),
        )) {
            val run = d.run(step)
            assertFalse("$step", run.completed)
            assertTrue(run.message, "The step changed nothing" in run.message)
        }
        assertTrue(d.calls.isEmpty())
    }

    @Test
    fun aStepIsNotSeenOnAnotherDisplay() = runTest {
        val d = desk()
        val other = desk().rig.editor
        var editor = d.rig.editor
        val host = DashboardHost({ editor }, d.rig.tiles, { d.rig.profile }, d.rig.paneRuntime)
        d.after = { editor = other }
        val run = d.run(swap, swap, dashboard = host)
        assertFalse(run.completed)
        assertTrue(run.message, "changed meanwhile" in run.message)
        assertEquals(1, d.calls.size)
    }

    // ---- typing

    @Test
    fun typingIsAskedAboutAndNothingIsSubmitted() = runTest {
        val d = desk()
        val run = d.run(type, text = " Orbit 42 ")
        assertTrue(run.message, run.completed)
        assertEquals(
            listOf(
                "Type \"Orbit 42\" into the only text field of probe (embeddable), replacing what's in it. " +
                    "It won't be submitted.",
            ),
            d.questions,
        )
        assertEquals(listOf("inspect", "inspect", "act", "finish"), d.ops)
        assertEquals(typed, d.acts)
        assertFalse("Orbit" in "$run")
        assertNull((d.rig.registry["app_action"] as AppActionTool).activeBinding)
    }

    @Test
    fun aNoTypesNothing() = runTest {
        val d = desk().apply { approve = { false } }
        val run = d.run(swap, type, swap, text = "Orbit 42")
        assertEquals(
            WorkflowRun(false, "Stopped at step 2 of 3. You said no, so nothing was typed. Step 1 was done and stays.", true),
            run,
        )
        assertEquals("the run in the app is ended", listOf("inspect", "finish"), d.ops)
        assertTrue(d.acts.isEmpty())
    }

    @Test
    fun aNoToTheToolsOwnQuestionCountsToo() = runTest {
        val d = desk().apply { request = "Run it" }
        val run = d.run(type, text = "Orbit 42")
        assertTrue(run.declined && !run.completed)
        assertTrue(d.acts.isEmpty())
    }

    @Test
    fun nothingIsTypedWhenSomethingChangedDuringTheQuestion() = runTest {
        val p1 = PaneId("p1")
        val changes = mapOf<String, (Desk) -> Unit>(
            "layout" to { d: Desk -> d.edit(EditOp.SwapPanes(p1, PaneId("p2"))) },
            "grant" to { d: Desk -> d.rig.permissions.revoke(PROBE, Grant.CONTROL) },
            "another field" to { d: Desk -> d.shows(textField("n8")) },
            "a second field" to { d: Desk -> d.shows(textField(), textField("n8")) },
            "no field" to { d: Desk -> d.shows() },
            "touched" to { d: Desk -> d.rig.session.manualTakeover(p1) },
            "another window" to { d: Desk -> d.rig.control.replaceWindow(p1) },
        )
        for ((what, change) in changes) {
            val d = desk()
            d.approve = {
                change(d)
                true
            }
            val run = d.run(type, close(CALC_REF), text = "Orbit 42")
            assertFalse(what, run.completed || run.declined)
            assertTrue(what, d.acts.isEmpty())
            assertFalse(what, "act" in d.ops || "layout_close" in d.tools)
            assertTrue(what, d.rig.confirmations.asked.none { "Let the assistant use" in it.whatWillHappen })
        }
    }

    @Test
    fun nothingIsTypedOnceAnotherDisplayIsAskedFrom() = runTest {
        val d = desk()
        val other = desk().rig.editor
        var editor = d.rig.editor
        val host = DashboardHost({ editor }, d.rig.tiles, { d.rig.profile }, d.rig.paneRuntime)
        d.approve = {
            editor = other
            true
        }
        assertTrue("changed meanwhile" in d.run(type, text = "Orbit 42", dashboard = host).message)
        assertTrue(d.acts.isEmpty())
    }

    @Test
    fun theTextFieldHasToBeTheOnlyOneInFront() = runTest {
        val password = UiNode("n9", "text_field", null, setOf(UiActionKind.TYPE), SensitiveKind.PASSWORD)
        val screens = mapOf(
            "none" to emptyList<UiNode>(),
            "two" to listOf(textField(), textField("n8")),
            "behind" to listOf(textField(behind = true)),
            "password" to listOf(textField(), password),
            "asks" to listOf(textField().copy(consequence = ConsequenceKind.SEND_MESSAGE)),
        )
        for ((what, nodes) in screens) {
            val d = desk().apply { shows(*nodes.toTypedArray()) }
            assertFalse(what, d.run(type, text = "Orbit 42").completed)
            assertTrue(what, d.questions.isEmpty() && d.acts.isEmpty())
        }
        val front = desk().apply { shows(textField(), textField("n8", behind = true)) }
        assertTrue(front.run(type, text = "Orbit 42").completed)
        assertEquals(typed, front.acts)
    }

    @Test
    fun aHiddenWindowIsNotTypedInto() = runTest {
        val covered = desk().apply { edit(EditOp.Fullscreen(PaneId("p2"))) }
        val away = desk().apply { edit(EditOp.MinimizePane(PaneId("p1"))) }
        for (d in listOf(covered, away)) {
            assertFalse(d.run(type, text = "Orbit 42").completed)
            assertTrue(d.calls.isEmpty())
        }
    }

    @Test
    fun typingThatWasNotSeenToWorkIsNotRepeated() = runTest {
        val same = desk().apply { shows(textField(label = "Orbit 42")) }
        val unseen = same.run(type, close(CALC_REF), text = "Orbit 42")
        assertTrue(unseen.message, "may have been typed" in unseen.message)
        assertFalse("Orbit" in unseen.message)

        val stale = desk().apply { rig.control.staleActs = 1 }
        val refused = stale.run(type, close(CALC_REF), text = "Orbit 42")
        assertTrue(refused.message, "changed nothing" in refused.message)
        assertTrue(stale.acts.isEmpty())

        for (d in listOf(same, stale)) {
            assertEquals(listOf("inspect", "inspect", "act", "finish"), d.ops)
            assertFalse("layout_close" in d.tools)
        }
    }

    @Test
    fun anEndThatWasNotSeenStopsTheRestAndIsNotAskedForAgain() = runTest {
        val d = desk()
        d.seen = { if (d.ops.last() == "finish") it.copy(result = it.result.copy(verified = false)) else it }
        val run = d.run(type, close(CALC_REF), text = "Orbit 42")
        assertFalse(run.completed)
        assertTrue(run.message, "The text was typed and not submitted" in run.message)
        assertEquals(listOf("inspect", "inspect", "act", "finish"), d.ops)
        assertFalse("layout_close" in d.tools)
    }

    @Test
    fun aLayoutChangeBeforeTheEndStopsTheRest() = runTest {
        val d = desk()
        d.after = { if (d.ops.lastOrNull() == "finish") d.edit(EditOp.SwapPanes(PaneId("p1"), PaneId("p2"))) }
        assertFalse(d.run(type, text = "Orbit 42").completed)
        assertEquals(typed, d.acts)
    }

    @Test
    fun aFieldThatShowsOtherTextWasNotTypedInto() = runTest {
        val same = desk().apply { rig.grant(PROBE, Grant.SHARE_SCREEN) }
        assertTrue(same.run(type, text = "Orbit 42").completed)

        val cut = desk().apply { rig.grant(PROBE, Grant.SHARE_SCREEN) }
        cut.rig.control.onSettle = { cut.shows(textField(label = "Orbit")) }
        val run = cut.run(type, close(CALC_REF), text = "Orbit 42")
        assertFalse(run.completed)
        assertTrue(run.message, "may have been typed" in run.message)
        assertFalse("layout_close" in cut.tools)
    }

    // ---- searching

    private val opening = WorkflowStep(WorkflowOp.SEARCH, FINDER_REF, option = "open")
    private val searching = WorkflowStep(WorkflowOp.SEARCH, FINDER_REF)
    private val click = UiAction(UiActionKind.CLICK, "s1")
    private val query = UiAction(UiActionKind.TYPE, "s2", "Orbit 42")
    private val submit = UiAction(UiActionKind.SUBMIT, "s2")

    private fun opener(
        id: String = "s1", role: String = InAppActions.SEARCH, consequence: ConsequenceKind? = null, behind: Boolean = false,
    ) = UiNode(id, role, "Search", setOf(UiActionKind.CLICK), consequence = consequence, behind = behind)

    private fun searchField(
        id: String = "s2",
        role: String = InAppActions.SEARCH_FIELD,
        actions: Set<UiActionKind> = setOf(UiActionKind.TYPE, UiActionKind.SUBMIT),
        consequence: ConsequenceKind? = null,
        behind: Boolean = false,
    ) = UiNode(id, role, "", actions, consequence = consequence, behind = behind)

    /** The app beside another window, on its first page or on the one with the search field. */
    private fun TestScope.finder(page: String = "home") =
        desk(FINDER_REF, CALC_REF).apply { rig.control.ui(FINDER)!!.screen = page }

    @Test
    fun aSearchIsOpenedTypedAndSubmittedOnce() = runTest {
        val d = finder()
        val run = d.run(opening, text = " Orbit 42 ", limits = SessionLimits(maxAppCallsPerTurn = 6))
        assertEquals(
            WorkflowRun(true, "The step was done. The query was submitted and the app changed. Results were not checked."), run,
        )
        assertEquals(listOf(click, query, submit), d.acts)
        assertEquals(listOf("inspect", "act", "inspect", "act", "act", "finish"), d.ops)
        assertEquals(
            listOf(
                "Search for \"Orbit 42\" in Finder ($FINDER). This replaces what's in the search field and " +
                    "submits the search once. No result will be chosen.",
            ),
            d.questions,
        )
        assertEquals("no result was opened", "results", d.rig.control.ui(FINDER)!!.screen)
        assertNull((d.rig.registry["app_action"] as AppActionTool).activeBinding)
    }

    @Test
    fun aSearchFieldThatShowsIsUsedAsItIs() = runTest {
        for (step in listOf(opening, searching)) {
            val d = finder("search")
            // Another button for the search, and a field of another kind, don't matter then.
            d.shows(opener(), searchField(), textField(), app = FINDER, page = "search")
            assertTrue(d.run(step, text = "Orbit 42").completed)
            assertEquals(listOf(query, submit), d.acts)
        }
        val closed = finder()
        assertFalse("only an open step opens it", closed.run(searching, text = "Orbit 42").completed)
        assertTrue(closed.acts.isEmpty() && closed.questions.isEmpty())
    }

    @Test
    fun onlyOneCertainSearchControlIsUsed() = runTest {
        val pages = mapOf(
            "nothing" to emptyList<UiNode>(),
            "two buttons" to listOf(opener(), opener("s5")),
            "a button behind" to listOf(opener(behind = true)),
            "a button that asks" to listOf(opener(consequence = ConsequenceKind.SUBMIT_IN_APP)),
            "a disabled button" to listOf(opener().copy(actions = emptySet())),
            "a button only called search" to listOf(opener(role = "button")),
            "a tab" to listOf(opener(role = InAppActions.TAB)),
            "two fields" to listOf(opener(), searchField(), searchField("s5")),
            "an ordinary field" to listOf(searchField(role = "text_field")),
            "a field behind" to listOf(searchField(behind = true)),
            "a disabled field" to listOf(opener(), searchField(actions = emptySet())),
            "a field without submit" to listOf(opener(), searchField(actions = setOf(UiActionKind.TYPE))),
            "a field that asks" to listOf(opener(), searchField(consequence = ConsequenceKind.SEND_MESSAGE)),
        )
        for ((what, nodes) in pages) for (step in listOf(opening, searching)) {
            val d = finder().apply { shows(*nodes.toTypedArray(), app = FINDER) }
            assertFalse(what, d.run(step, close(CALC_REF), text = "Orbit 42").completed)
            assertTrue(what, d.acts.isEmpty() && d.questions.isEmpty())
            assertFalse(what, "layout_close" in d.tools)
        }
    }

    @Test
    fun anOpenedSearchWithoutAFieldIsLeftThere() = runTest {
        val d = finder().apply { shows(searchField(role = "text_field"), app = FINDER, page = "search") }
        val run = d.run(opening, text = "Orbit 42")
        assertFalse(run.completed)
        assertTrue(run.message, "was opened, but nothing was typed" in run.message)
        assertFalse(run.message, "changed nothing" in run.message)
        assertEquals(listOf(click), d.acts)
        assertTrue(d.questions.isEmpty())
    }

    @Test
    fun aNoSearchesNothing() = runTest {
        val opened = finder().apply { approve = { false } }
        assertEquals(
            WorkflowRun(false, "Stopped at step 1 of 1. You said no. The app's search was opened, but nothing was typed.", true),
            opened.run(opening, text = "Orbit 42"),
        )
        assertEquals(listOf(click), opened.acts)
        val open = finder("search").apply { approve = { false } }
        assertEquals(
            WorkflowRun(false, "Stopped at step 1 of 1. You said no. Nothing was typed.", true),
            open.run(searching, text = "Orbit 42"),
        )
        assertTrue(open.acts.isEmpty())
    }

    @Test
    fun nothingIsSearchedWhenSomethingChangedDuringTheQuestion() = runTest {
        val p1 = PaneId("p1")
        fun page(vararg nodes: UiNode): (Desk) -> Unit = { it.shows(*nodes, app = FINDER, page = "search") }
        val changes = mapOf<String, (Desk) -> Unit>(
            "another id" to page(searchField("s4")),
            "another role" to page(searchField(role = "text_field")),
            "a second field" to page(searchField(), searchField("s4")),
            "no submit" to page(searchField(actions = setOf(UiActionKind.TYPE))),
            "asks now" to page(searchField(consequence = ConsequenceKind.SUBMIT_IN_APP)),
            "layout" to { d: Desk -> d.edit(EditOp.SwapPanes(p1, PaneId("p2"))) },
            "grant" to { d: Desk -> d.rig.permissions.revoke(FINDER, Grant.CONTROL) },
            "touched" to { d: Desk -> d.rig.session.manualTakeover(p1) },
        )
        for ((what, change) in changes) {
            val d = finder()
            d.approve = {
                change(d)
                true
            }
            val run = d.run(opening, text = "Orbit 42")
            assertFalse(what, run.completed || run.declined)
            assertEquals(what, listOf(click), d.acts)
        }
    }

    @Test
    fun aQueryIsNotSubmittedWhenTypingChangedMoreThanItsText() = runTest {
        val changes = mapOf<String, (Desk) -> Unit>(
            "another id" to { d: Desk -> d.shows(searchField("s4").copy(label = query.text), app = FINDER, page = "search") },
            "another role" to { d: Desk -> d.shows(searchField(role = "text_field").copy(label = query.text), app = FINDER, page = "search") },
            "asks now" to { d: Desk ->
                d.shows(searchField(consequence = ConsequenceKind.SEND_MESSAGE).copy(label = query.text), app = FINDER, page = "search")
            },
        )
        for ((what, change) in changes) {
            val d = finder()
            d.rig.control.onSettle = { if (d.acts.last() == query) change(d) }
            val run = d.run(opening, text = "Orbit 42")
            assertTrue("$what: ${run.message}", "typed, but not submitted" in run.message)
            assertEquals(what, listOf(click, query), d.acts)
        }
        val revoked = finder()
        revoked.after = { if (revoked.acts.lastOrNull() == query) revoked.rig.permissions.revoke(FINDER, Grant.CONTROL) }
        assertTrue("typed, but not submitted" in revoked.run(opening, text = "Orbit 42").message)
        assertEquals(listOf(click, query), revoked.acts)
    }

    @Test
    fun anotherQueryThanTheOneApprovedIsNotSubmitted() = runTest {
        val same = finder().apply { rig.grant(FINDER, Grant.SHARE_SCREEN) }
        assertTrue(same.run(opening, text = "Orbit 42").completed)

        val d = finder().apply { rig.grant(FINDER, Grant.SHARE_SCREEN) }
        d.rig.control.onSettle = {
            if (d.acts.last() == query) d.shows(searchField().copy(label = "Orbit 42 near me"), app = FINDER, page = "search")
        }
        val run = d.run(opening, text = "Orbit 42")
        assertFalse(run.completed)
        assertTrue(run.message, "Nothing was submitted" in run.message)
        assertEquals(listOf(click, query), d.acts)
    }

    @Test
    fun aSubmitIsNeverRepeated() = runTest {
        val unseen = finder()
        (unseen.rig.control.ui(FINDER)!!.transitions as MutableMap<String, String>).remove("search/s2/submit")
        val run = unseen.run(opening, close(CALC_REF), text = "Orbit 42")
        assertFalse(run.completed)
        assertTrue(run.message, "may have been submitted" in run.message)
        assertFalse("Orbit" in run.message)
        assertEquals(listOf(click, query, submit), unseen.acts)

        val stale = finder()
        stale.after = { if (stale.acts.lastOrNull() == query) stale.rig.control.staleActs = 1 }
        val refused = stale.run(opening, close(CALC_REF), text = "Orbit 42")
        assertTrue(refused.message, "typed, but not submitted" in refused.message)
        assertEquals(listOf(click, query), stale.acts)

        for (d in listOf(unseen, stale)) {
            assertEquals(listOf("inspect", "act", "inspect", "act", "act", "finish"), d.ops)
            assertFalse("layout_close" in d.tools)
        }
    }

    @Test
    fun everyReportOfASearchHasToBeCertain() = runTest {
        val changes = listOf<(ToolExecution) -> ToolExecution>(
            { it.copy(result = it.result.copy(verified = false)) },
            { it.copy(result = it.result.copy(facts = it.result.facts - "run_id")) },
        )
        // How many actions had been made when the nth call was the one in doubt.
        val made = listOf(0, 1, 1, 2, 3, 3)
        for (change in changes) for (n in 1..6) {
            val d = finder()
            d.seen = { if (d.calls.size == n) change(it) else it }
            assertFalse("call $n", d.run(opening, close(CALC_REF), text = "Orbit 42").completed)
            assertEquals("call $n", listOf(click, query, submit).take(made[n - 1]), d.acts)
            assertFalse("call $n", "layout_close" in d.tools)
        }
    }

    @Test
    fun nothingStartsWithoutWhatASearchNeeds() = runTest {
        val d = finder()
        assertNothingDone(d, d.run(opening), "no text")
        assertNothingDone(d, d.run(opening, text = "x".repeat(201)), "too long")
        assertNothingDone(d, d.run(opening, text = "Orbit 42", limits = SessionLimits(maxAppCallsPerTurn = 5)), "too many calls")
        assertNothingDone(d, d.run(searching, text = "Orbit 42", limits = SessionLimits(maxAppCallsPerTurn = 4)), "too many calls")
        d.rig.permissions.revoke(FINDER, Grant.CONTROL)
        assertNothingDone(d, d.run(opening, text = "Orbit 42"), "not allowed")
    }

    private companion object {
        const val PROBE = "com.example.probe"
        const val FINDER = "com.example.finder"
        const val CALC = "com.example.calculator"
        const val CLOCK = "com.example.clock"

        const val PROBE_REF = "app:$PROBE"
        const val CALC_REF = "app:$CALC"
        const val CLOCK_REF = "app:$CLOCK"
        const val FINDER_REF = "app:$FINDER"

        const val APPS = """{"apps": [
            {"package": "$PROBE", "label": "probe (embeddable)", "modes": ["embedded"], "control": "accessibility"},
            {"package": "$CALC", "label": "Calculator", "modes": ["embedded"]},
            {"package": "$CLOCK", "label": "Clock", "modes": ["embedded"]},
            {"package": "$FINDER", "label": "Finder", "modes": ["embedded"], "control": "accessibility"}
        ]}"""

        const val UIS = """{"apps": [
            {"package": "$PROBE", "available": true, "start": "home", "screens": {"home": [
                {"id": "n3", "role": "button", "label": "Count 0", "actions": ["click"]},
                {"id": "n7", "role": "text_field", "label": "", "actions": ["type", "submit"]}
            ]}},
            {"package": "$FINDER", "available": true, "start": "home", "screens": {
                "home": [{"id": "s1", "role": "search", "actions": ["click"], "to": {"click": "search"}}],
                "search": [
                    {"id": "s2", "role": "search_field", "label": "", "actions": ["type", "submit"], "to": {"submit": "results"}}
                ],
                "results": [{"id": "r1", "role": "row", "label": "Orbit", "actions": ["click"], "to": {"click": "home"}}]
            }}
        ]}"""
    }
}
