// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRecorder
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.without
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PROBE = "com.example.probe"
private const val CALC = "com.example.calculator"
private const val CLOCK = "com.example.clock"
private const val FORM = "com.example.form"
private const val FINDER = "com.example.finder"
private const val PROBE_REF = "app:$PROBE"
private const val CALC_REF = "app:$CALC"
private const val CLOCK_REF = "app:$CLOCK"
private const val FINDER_REF = "app:$FINDER"

@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowRecorderTest {
    // ---- real tools in a real session, watched the way AssistantSession will watch them

    private class Watched(private val tool: Tool, private val starts: (ToolArgs) -> Unit) : Tool by tool {
        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
            starts(args)
            return tool.execute(args, ctx)
        }
    }

    private inner class Desk(scope: TestScope, screen: List<String>) {
        private val provider = ScriptedProvider()
        val rig = AssistantRig(
            now = { 1_000_000L + scope.testScheduler.currentTime }, scope = scope.backgroundScope,
            corpus = RigCorpus(apps = APPS, appUis = UIS), initialScreen = { Screens.row(screen, it) },
            profile = DisplayProfiles.TABLET, provider = provider,
        ).apply {
            park()
            grant(PROBE, Grant.CONTROL)
            grant(FORM, Grant.CONTROL)
            grant(FINDER, Grant.CONTROL)
        }
        private var recorder = WorkflowRecorder()

        /** What each call of the last turn that ran was given. */
        val started = ArrayList<Pair<ToolArgs, ScreenView>>()
        private val session = AssistantSession(
            provider,
            ToolRegistry.of(rig.registry.all.map { tool ->
                Watched(tool) {
                    val view = rig.dashboard.view()
                    started += it to view
                    recorder.before(tool.name, it, view)
                }
            }),
            rig.monitor, rig.confirmations, rig.clock, scope.backgroundScope, rig.dashboard, rig.apps, rig.tiles,
            permissions = rig.permissions,
        ).apply { addToolListener { recorder.after(it, rig.dashboard.view()) } }

        var ran: List<ToolExecution> = emptyList()

        /** Typing anything the person did not say has to be confirmed. */
        var request = "Type Orbit 42, or Lunar 73, or my secret words"

        suspend fun turn(vararg calls: Move): List<WorkflowStep>? = replies(calls.toList())

        /** One turn, with each of [replies] in an answer of its own. */
        suspend fun replies(vararg replies: List<Move>): List<WorkflowStep>? {
            recorder = WorkflowRecorder()
            started.clear()
            replies.forEach { provider.enqueue(step(*it.toTypedArray())) }
            provider.enqueue(say("Done."))
            ran = session.submitAgentTask(request).executions
            assertEquals("every call was made", replies.sumOf { it.size }, ran.size)
            return recorder.steps()
        }

        /** One turn that goes on after a call that did not work. */
        suspend fun each(vararg calls: Move): List<WorkflowStep>? = replies(*calls.map { listOf(it) }.toTypedArray())

        /** The app's [screen] is made of [nodes] from now on. */
        fun shows(screen: String, vararg nodes: UiNode) {
            @Suppress("UNCHECKED_CAST")
            (rig.control.ui(FINDER)!!.screens as MutableMap<String, List<UiNode>>)[screen] = nodes.toList()
        }

        private var edits = 0

        fun edit(op: EditOp) {
            val r = rig.editor.submit(EditRequest("test-${++edits}", EditSource.TOUCH, rig.editor.live.revision, op))
            assertTrue("$r", r is EditResult.Committed)
        }
    }

    private fun TestScope.desk(vararg screen: String = arrayOf(PROBE_REF, CALC_REF)) = Desk(this, screen.toList())

    private fun inspect(app: String = PROBE_REF) = call("app_action", "op" to "inspect", "pane" to app)
    private fun type(text: String = "Orbit 42", node: String = "n7") =
        call("app_action", "op" to "act", "node" to node, "action" to "type", "text" to text)

    private val finish = call("app_action", "op" to "finish")
    private fun swap() = call("layout_swap", "first" to PROBE_REF, "second" to CALC_REF)
    private fun close(pane: String) = call("layout_close", "pane" to pane)
    private val typed = WorkflowStep(WorkflowOp.TYPE, PROBE_REF)

    @Test
    fun theTabletTasksAreRecordedWhole() = runTest {
        val d = desk(PROBE_REF)
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.PLACE, CALC_REF, PROBE_REF, "end"), typed),
            d.replies(
                listOf(call("installed_apps")),
                listOf(call("layout_place", "content" to "Calculator", "beside" to "p1", "side" to "end")),
                listOf(inspect("p1")), listOf(type()), listOf(finish),
            ),
        )
        assertEquals(
            listOf(
                WorkflowStep(WorkflowOp.SWAP, PROBE_REF, CALC_REF),
                WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "bigger"),
            ),
            d.turn(swap(), call("layout_resize", "pane" to CALC_REF, "direction" to "wider")),
        )
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.PLACE, CLOCK_REF, CALC_REF, "bottom"), typed),
            d.turn(
                call("layout_place", "content" to CLOCK_REF, "beside" to CALC_REF, "side" to "bottom"),
                inspect(), type("Lunar 73"), finish,
            ),
        )
        assertEquals(3, d.rig.dashboard.view().panes.size)
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.CLOSE, CLOCK_REF), WorkflowStep(WorkflowOp.FULLSCREEN, PROBE_REF)),
            d.turn(close(CLOCK_REF), call("layout_fullscreen", "pane" to PROBE_REF)),
        )
        assertEquals(
            listOf(
                WorkflowStep(WorkflowOp.RESTORE),
                WorkflowStep(WorkflowOp.SWAP, PROBE_REF, CALC_REF),
                WorkflowStep(WorkflowOp.RESIZE, PROBE_REF, option = "bigger"),
            ),
            d.turn(
                call("layout_fullscreen", "restore" to true), swap(),
                call("layout_resize", "pane" to PROBE_REF, "direction" to "bigger"),
            ),
        )
    }

    @Test
    fun threeWindowsAreRecordedInOneTurn() = runTest {
        val steps = desk(PROBE_REF).turn(
            call("layout_describe"),
            call("layout_place", "content" to CALC_REF, "beside" to PROBE_REF),
            call("layout_place", "content" to CLOCK_REF, "beside" to CALC_REF, "side" to "bottom"),
            inspect(), type(), finish,
        )
        assertEquals(
            listOf(
                WorkflowStep(WorkflowOp.PLACE, CALC_REF, PROBE_REF, "end"),
                WorkflowStep(WorkflowOp.PLACE, CLOCK_REF, CALC_REF, "bottom"),
                typed,
            ),
            steps,
        )
        WorkflowBook().add(Workflow("Workbench", steps!!))
    }

    @Test
    fun replacingAndMovingNameWhatWasThere() = runTest {
        val d = desk(PROBE_REF, "tile:clock")
        assertEquals(
            listOf(
                WorkflowStep(WorkflowOp.REPLACE, CALC_REF, "tile:clock"),
                WorkflowStep(WorkflowOp.PLACE, PROBE_REF, CALC_REF, "end"),
            ),
            d.turn(
                call("layout_place", "content" to CALC_REF, "replace" to "p2"),
                call("layout_place", "content" to PROBE_REF, "beside" to CALC_REF, "side" to "end"),
            ),
        )
        // The other window would then be in two places.
        assertNull(d.turn(call("layout_place", "content" to PROBE_REF, "replace" to CALC_REF)))
    }

    @Test
    fun aMinimizedWindowIsPutBackWithoutASide() = runTest {
        val d = desk()
        d.edit(EditOp.MinimizePane(PaneId("p2")))
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.PLACE, CALC_REF)),
            d.turn(call("layout_place", "content" to CALC_REF, "side" to "top")),
        )
    }

    @Test
    fun aSavedScreenIsNamedAsItWasSaved() = runTest {
        val d = desk()
        d.edit(EditOp.SaveAs("Desk"))
        d.edit(EditOp.ClosePane(PaneId("p2")))
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.SCREEN, "Desk"), WorkflowStep(WorkflowOp.CLOSE, CALC_REF)),
            d.turn(call("screen_switch", "name" to "desk"), close(CALC_REF)),
        )
        assertNull(d.turn(call("screen_switch", "name" to "Nowhere")))
    }

    @Test
    fun whatWasLeftOutIsTakenFromTheScreenBeforeTheChange() = runTest {
        val d = desk()
        // Two windows: the other one is certain. The recorder names it as it was before they changed places.
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.SWAP, PROBE_REF, CALC_REF)),
            d.turn(call("layout_swap", "first" to "p1")),
        )
        d.rig.paneRuntime.focus(PaneId("p2"))
        assertEquals(PaneId("p2"), d.rig.dashboard.view().focused)
        assertEquals(
            listOf(WorkflowStep(WorkflowOp.RESIZE, CALC_REF, option = "smaller")),
            d.turn(call("layout_resize", "direction" to "smaller")),
        )
    }

    @Test
    fun aReferenceThatHasToBeAskedAboutIsNotRecorded() = runTest {
        assertNull(desk(PROBE_REF, CALC_REF, CLOCK_REF).turn(call("layout_swap", "first" to "p1")))
        assertNull(desk().turn(call("layout_resize", "direction" to "bigger")))
    }

    @Test
    fun oneCallThatDidNotWorkSpoilsTheTurn() = runTest {
        // Refused by the editor, already so, and called for twice.
        // A later provider round can recover, but the failed earlier attempt still prevents recording.
        assertNull(desk().replies(listOf(call("layout_fullscreen", "restore" to true)), listOf(swap())))
        assertNull(desk().turn(swap(), call("layout_place", "content" to CALC_REF)))
        assertNull(desk().turn(swap(), swap()))
        // Not a tool, not an argument it takes, and an app that is not there.
        assertNull(desk().turn(swap(), call("no_such_tool")))
        assertNull(desk().turn(swap(), call("layout_resize", "pane" to CALC_REF, "direction" to "sideways")))
        assertNull(desk().turn(swap(), call("layout_place", "content" to "app:com.example.absent")))
    }

    @Test
    fun aWindowThatDidNotAppearIsNotRecorded() = runTest {
        val place = call("layout_place", "content" to CALC_REF, "beside" to PROBE_REF)
        val failed = desk(PROBE_REF).apply { rig.paneHost.failing += CALC }
        assertNull(failed.turn(place))
        assertEquals(ResultStatus.PARTIAL, failed.ran.single().result.status)

        val waiting = desk(PROBE_REF).apply { rig.paneHost.leavePending = true }
        assertNull(waiting.turn(place))
        assertEquals(ResultStatus.OK, waiting.ran.single().result.status)
        assertFalse(waiting.ran.single().result.verified)
    }

    @Test
    fun aWindowThatWentToAnotherSideIsNotRecorded() = runTest {
        val place = call("layout_place", "content" to "tile:places", "side" to "start")
        assertEquals(listOf(WorkflowStep(WorkflowOp.PLACE, "tile:places", option = "start")), desk().turn(place))
        // Five windows of 280 dp don't fit side by side, so the editor puts the fifth where there is room.
        val full = desk(PROBE_REF, CALC_REF, CLOCK_REF, FINDER_REF)
        assertNull(full.turn(place))
        val result = full.ran.single().result
        assertTrue("the tool saw its window appear", result.status == ResultStatus.OK && result.verified)
    }

    @Test
    fun whatIsDoneBehindAFullScreenWindowIsNotRecorded() = runTest {
        for (calls in listOf(listOf(swap()), listOf(inspect(), type()))) {
            val d = desk()
            d.edit(EditOp.Fullscreen(PaneId("p2")))
            assertNull(d.turn(*calls.toTypedArray()))
        }
    }

    @Test
    fun aLayoutChangeWhileTheAppIsOperatedIsNoticed() = runTest {
        val d = desk()
        d.rig.control.onSettle = { d.edit(EditOp.SwapPanes(PaneId("p1"), PaneId("p2"))) }
        assertNull(d.turn(inspect(), type()))
        assertTrue("the tool itself allowed it", d.ran.all { it.result.status == ResultStatus.OK })
    }

    @Test
    fun readsAloneAndOtherToolsAreNotWorkflows() = runTest {
        assertNull(desk().turn(call("installed_apps"), call("layout_describe")))
        assertNull(desk().turn(swap(), call("screen_save", "name" to "Desk")))
        assertNull(desk().turn(swap(), call("layout_reset")))
    }

    @Test
    fun anAppIsOnlyInspectedAndTypedIntoOnce() = runTest {
        assertEquals("finishing is optional", listOf(typed), desk().turn(inspect(), type()))
        assertNull("no type", desk().turn(swap(), inspect()))
        assertNull("no type", desk().turn(inspect(), finish))
        assertNull("two writes", desk().turn(inspect(), type(), type("Lunar 73"), finish))
        assertNull("looked at again", desk().turn(inspect(), type(), inspect()))
        assertNull("a click", desk().turn(inspect(), call("app_action", "op" to "act", "node" to "n3", "action" to "click")))
        assertNull(
            "submitted",
            desk().turn(inspect(), type(), call("app_action", "op" to "act", "node" to "n7", "action" to "submit")),
        )
        assertNull("changed in between", desk().turn(inspect(), swap(), type()))
        assertNull("nothing was inspected", desk().turn(type()))
    }

    @Test
    fun theTextFieldHasToBeTheOnlyOne() = runTest {
        val d = desk(PROBE_REF, "app:$FORM")
        assertNull(d.turn(inspect("app:$FORM"), type(node = "f1"), finish))
        assertTrue("the tool itself allowed it", d.ran.all { it.result.status == ResultStatus.OK })
    }

    @Test
    fun aRunFromAnEarlierTurnIsNotTheWholeStory() = runTest {
        val d = desk()
        assertEquals(listOf(typed), d.turn(inspect(), type()))
        assertNull(d.turn(call("app_action", "op" to "inspect"), type("Lunar 73"), finish))
        assertTrue(d.ran.all { it.result.status == ResultStatus.OK })
    }

    @Test
    fun aTypeThatWasNotSeenToWorkIsNotRecorded() = runTest {
        val stale = desk().apply { rig.control.staleActs = 1 }
        assertNull(stale.replies(listOf(inspect(), type()), listOf(type(), finish)))
        val declined = desk().apply { request = "Fill it in" }
        assertNull(declined.turn(inspect(), type()))
        assertEquals(ResultStatus.DECLINED, declined.ran.last().result.status)
        val d = desk()
        assertEquals(listOf(typed), d.turn(inspect(), type(), finish))
        assertNull("the same text again changes nothing", d.replies(listOf(inspect(), type()), listOf(finish)))
    }

    @Test
    fun nothingPrivateIsKept() = runTest {
        val steps = desk().turn(swap(), inspect(), type("my secret words"), finish)
        val kept = "$steps"
        assertEquals(2, steps!!.size)
        for (word in listOf("secret", "n7", "p1", "p2", "Calculator", "probe (embeddable)")) assertFalse(word, word in kept)
    }

    // ---- searching in an app

    private fun click(node: String) = call("app_action", "op" to "act", "node" to node, "action" to "click")
    private fun submit(node: String = "s2") = call("app_action", "op" to "act", "node" to node, "action" to "submit")
    private fun query() = type(node = "s2")
    private val look = inspect(FINDER_REF)
    private val opened = WorkflowStep(WorkflowOp.SEARCH, FINDER_REF, option = "open")
    private val searched = WorkflowStep(WorkflowOp.SEARCH, FINDER_REF)
    private val opener = UiNode("s1", InAppActions.SEARCH, null, setOf(UiActionKind.CLICK))
    private val queryField = UiNode("s2", InAppActions.SEARCH_FIELD, "", setOf(UiActionKind.TYPE, UiActionKind.SUBMIT))

    /** The app beside another window, on its first page or on the one with the search field. */
    private fun TestScope.finder(screen: String = "home") =
        desk(FINDER_REF, CALC_REF).apply { rig.control.ui(FINDER)!!.screen = screen }

    private fun assertAllWorked(what: String, d: Desk) =
        assertTrue("$what: ${d.ran.map { it.result.status }}", d.ran.all { it.result.status == ResultStatus.OK })

    @Test
    fun aSearchIsRecordedWithHowItBegan() = runTest {
        assertEquals(listOf(opened), finder().turn(look, click("s1"), query(), submit(), finish))
        assertEquals("finishing is optional", listOf(opened), finder().turn(look, click("s1"), query(), submit()))
        val steps = finder("search").turn(look, query(), submit(), finish)
        assertEquals(listOf(searched), steps)
        WorkflowBook().add(Workflow("Lookup", steps!!))
        for (word in listOf("Orbit", "s1", "s2", "p1", "Finder")) assertFalse(word, word in "$steps")
    }

    @Test
    fun aSearchKeepsItsPlaceAmongTheOtherSteps() = runTest {
        val swap = call("layout_swap", "first" to FINDER_REF, "second" to CALC_REF)
        val bigger = call("layout_resize", "pane" to FINDER_REF, "direction" to "bigger")
        assertEquals(
            listOf(
                WorkflowStep(WorkflowOp.SWAP, FINDER_REF, CALC_REF), searched,
                WorkflowStep(WorkflowOp.RESIZE, FINDER_REF, option = "bigger"),
            ),
            finder("search").turn(swap, look, query(), submit(), finish, bigger),
        )
        for (calls in listOf(
            listOf(look, swap, click("s1"), query(), submit()),
            listOf(look, click("s1"), swap, query(), submit()),
            listOf(look, click("s1"), query(), swap, submit()),
        )) {
            val d = finder()
            assertNull(d.turn(*calls.toTypedArray()))
            assertAllWorked("in between", d)
        }
        assertNull(finder("search").turn(look, query(), swap, submit()))
    }

    @Test
    fun typingAQueryWithoutSubmittingIsOnlyTyping() = runTest {
        val type = listOf(WorkflowStep(WorkflowOp.TYPE, FINDER_REF))
        assertEquals(type, finder("search").turn(look, query()))
        assertEquals(type, finder("search").turn(look, query(), finish))
        // Neither a TYPE that forgets the search was opened, nor a search that was not submitted.
        assertNull(finder().turn(look, click("s1"), query()))
        assertNull(finder().turn(look, click("s1"), query(), finish))
        assertNull(finder().turn(look, click("s1")))
        assertNull(finder().turn(look, click("s1"), finish))
        // With another text field there it is no TYPE either, though it can be a search.
        fun both() = finder("search").apply { shows("search", queryField, queryField.copy(id = "s5", role = "text_field")) }
        assertNull(both().turn(look, query(), finish))
        assertEquals(listOf(searched), both().turn(look, query(), submit(), finish))
    }

    @Test
    fun nothingElseDoneInTheAppIsASearch() = runTest {
        for ((what, calls) in mapOf(
            "a tab" to listOf(look, click("s3"), query(), submit(), finish),
            "a result" to listOf(look, click("s1"), query(), submit(), click("r1"), finish),
            "looked at again" to listOf(look, click("s1"), look, query(), submit(), finish),
            "submitted without a query" to listOf(look, click("s1"), submit(), finish),
            "two queries" to listOf(look, click("s1"), query(), type("Lunar 73", "s2"), submit(), finish),
        )) {
            val d = finder()
            assertNull(what, d.turn(*calls.toTypedArray()))
            assertAllWorked(what, d)
        }
    }

    /** The tool does all of it, with the person's yes where it asks: what is not certain is left out by the recorder. */
    @Test
    fun theSearchAndItsFieldHaveToBeCertain() = runTest {
        val yes = Array(6) { ConfirmationAnswer.APPROVED }
        suspend fun runs(what: String, screen: String, vararg nodes: UiNode): List<WorkflowStep>? {
            val d = finder().apply {
                rig.confirmations.answer(*yes)
                shows(screen, *nodes)
            }
            return d.turn(look, click("s1"), query(), submit(), finish).also { assertAllWorked(what, d) }
        }
        assertEquals(listOf(opened), runs("as it is", "home", opener))
        assertNull(runs("two searches", "home", opener, opener.copy(id = "s9")))
        assertNull(runs("behind", "home", opener.copy(behind = true)))
        assertNull(runs("a button", "home", opener.copy(role = "button", label = "Search")))
        assertNull(runs("asks", "home", opener.copy(consequence = ConsequenceKind.SUBMIT_IN_APP)))

        assertEquals(listOf(opened), runs("as it is", "search", queryField))
        assertNull(runs("two fields", "search", queryField, queryField.copy(id = "s9")))
        assertNull(runs("field behind", "search", queryField.copy(behind = true)))
        assertNull(runs("plain field", "search", queryField.copy(role = "text_field")))
        assertNull(runs("field asks", "search", queryField.copy(consequence = ConsequenceKind.SEND_MESSAGE)))
    }

    @Test
    fun aSearchIsNotOpenedWhereAFieldShowsAlready() = runTest {
        // Replay would type into the field that shows, and never press the button.
        val d = finder().apply { shows("home", opener, queryField.copy(id = "s7")) }
        assertNull(d.turn(look, click("s1"), query(), submit(), finish))
        assertAllWorked("both", d)
    }

    @Test
    fun aFieldBehindOrOneThatAsksIsNoTyping() = runTest {
        val plain = queryField.copy(role = "text_field")
        for (field in listOf(plain.copy(behind = true), plain.copy(consequence = ConsequenceKind.SEND_MESSAGE))) {
            val d = finder("search").apply {
                // Refuse screen sharing; approve a separate consequential action only for this fixture.
                rig.confirmations.answer(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)
                shows("search", field)
            }
            assertNull("$field", d.turn(look, query()))
            assertAllWorked("$field", d)
        }
    }

    @Test
    fun theFieldIsLookedAtAgainBeforeItIsSubmitted() = runTest {
        for (now in listOf(
            queryField.copy(role = "text_field"), queryField.copy(behind = true),
            queryField.copy(consequence = ConsequenceKind.SEND_MESSAGE),
        )) {
            val d = finder("search")
            d.rig.confirmations.answer(*Array(4) { ConfirmationAnswer.APPROVED })
            d.rig.control.onSettle = {
                if (d.rig.control.acts.last().second.kind == UiActionKind.TYPE) d.shows("search", now.copy(label = "Orbit 42"))
            }
            assertNull("$now", d.turn(look, query(), submit(), finish))
            assertAllWorked("$now", d)
        }
    }

    @Test
    fun aSearchThatWasNotSeenToWorkIsNotRecorded() = runTest {
        val stale = finder().apply { rig.control.staleActs = 1 }
        assertNull(stale.each(look, click("s1"), click("s1"), query(), submit(), finish))
        assertEquals(ResultStatus.REJECTED, stale.ran[1].result.status)

        // Enter does nothing in this one.
        val idle = finder("search").apply { shows("search", queryField.copy(id = "s8")) }
        assertNull(idle.each(look, type(node = "s8"), submit("s8")))
        assertEquals(ResultStatus.PARTIAL, idle.ran.last().result.status)
    }

    @Test
    fun everyResultHasToReportTheWholeSearchSoFar() = runTest {
        val d = finder()
        assertEquals(listOf(opened), d.turn(look, click("s1"), query(), submit(), finish))
        fun again(at: Int = -1, change: (ToolResult) -> ToolResult = { it }): List<WorkflowStep>? = WorkflowRecorder().apply {
            d.ran.forEachIndexed { i, execution ->
                val (args, view) = d.started[i]
                before(execution.tool, args, view)
                // Nothing in the app changes the layout.
                after(if (i == at) execution.copy(result = change(execution.result)) else execution, view)
            }
        }.steps()

        fun ToolResult.with(key: String, value: JsonElement) = copy(facts = facts + (key to value))
        fun ToolResult.steps() = facts.getValue("steps") as JsonArray
        fun ToolResult.lastStep(key: String, value: JsonElement) =
            with("steps", JsonArray(steps().dropLast(1) + JsonObject((steps().last() as JsonObject) + (key to value))))

        assertEquals("unchanged", listOf(opened), again())
        for (i in d.ran.indices) {
            assertNull("run $i", again(i) { it.with("run_id", JsonPrimitive("run-9")) })
            assertNull("app $i", again(i) { it.with("app", JsonPrimitive(PROBE)) })
            assertNull("pane $i", again(i) { it.with("pane", JsonPrimitive("p2")) })
            assertNull("unverified $i", again(i) { it.copy(verified = false) })
            assertNull("partial $i", again(i) { it.copy(status = ResultStatus.PARTIAL) })
            assertNull("one more $i", again(i) {
                it.with("steps", JsonArray(it.steps() + obj("n" to 9, "action" to "back", "node" to null, "observed" to true)))
            })
            if (i == 0) continue
            assertNull("one less $i", again(i) { it.with("steps", JsonArray(it.steps().dropLast(1))) })
            assertNull("node $i", again(i) { it.lastStep("node", JsonPrimitive("s9")) })
            assertNull("action $i", again(i) { it.lastStep("action", JsonPrimitive("back")) })
            assertNull("unseen $i", again(i) { it.lastStep("observed", JsonPrimitive(false)) })
        }
        // Before each action, the control it is about says that it needs no confirmation.
        for (i in 0..2) assertNull("silent $i", again(i) { r ->
            r.copy(items = r.items.map { it.copy(fields = it.fields - "needs_confirmation") })
        })
        assertNull("not ended", again(4) { it.with("ended", JsonPrimitive("stopped")) })
    }

    // ---- results the fakes cannot be made to give

    private fun TestScope.view(vararg screen: String = arrayOf(PROBE_REF, CALC_REF)): ScreenView = desk(*screen).rig.dashboard.view()

    private fun closing(pane: String) = ToolArgs(obj("pane" to pane), mapOf("pane" to Resolved.Pane(PaneId(pane))))

    private fun closed(
        view: ScreenView,
        pane: String = "p2",
        tool: String = "layout_close",
        verified: Boolean = true,
        blockedAt: GateStage? = null,
        facts: Map<String, JsonElement> = emptyMap(),
    ) = ToolExecution(
        "c1", tool, obj("pane" to pane),
        ToolResult(
            "r1", tool, ResultStatus.OK, "Layout changed.", 0, verified,
            facts = mapOf(
                "pane" to JsonPrimitive(pane), "previous_revision" to JsonPrimitive(view.revision),
                "revision" to JsonPrimitive(view.revision + 1), "outcome" to JsonPrimitive("nothing_to_observe"),
            ) + facts,
        ),
        blockedAt,
    )

    /** The screen that closing [pane] leaves. */
    private fun ScreenView.afterClosing(pane: String = "p2"): ScreenView = copy(
        revision = revision + 1, panes = panes.filterNot { it.id.value == pane },
        arrangement = arrangement.without(PaneId(pane)) ?: arrangement,
    )

    private fun recorded(
        view: ScreenView?,
        execution: ToolExecution,
        args: ToolArgs = closing("p2"),
        left: ScreenView? = view?.afterClosing(),
    ): List<WorkflowStep>? = WorkflowRecorder().apply {
        before("layout_close", args, view)
        after(execution, left)
    }.steps()

    @Test
    fun theResultHasToBeAboutTheCallAndTheScreenThatWasSeen() = runTest {
        val v = view()
        assertEquals(listOf(WorkflowStep(WorkflowOp.CLOSE, CALC_REF)), recorded(v, closed(v)))

        assertNull("no screen", recorded(null, closed(v)))
        assertNull("another pane", recorded(v, closed(v, pane = "p1")))
        assertNull("another tool", recorded(v, closed(v, tool = "layout_swap")))
        assertNull("unverified", recorded(v, closed(v, verified = false)))
        assertNull("blocked", recorded(v, closed(v, blockedAt = GateStage.entries.first())))
        assertNull("another screen", recorded(v, closed(v, facts = mapOf("previous_revision" to JsonPrimitive(v.revision - 1)))))
        assertNull("minimized meanwhile", recorded(v, closed(v, facts = mapOf("outcome" to JsonPrimitive("minimized")))))
        assertNull("unresolved", recorded(v, closed(v), ToolArgs(obj("pane" to "that one"))))
    }

    @Test
    fun theScreenHasToShowWhatTheResultSays() = runTest {
        val v = view(PROBE_REF, CALC_REF, CLOCK_REF)
        val left = v.afterClosing()
        assertEquals(listOf(WorkflowStep(WorkflowOp.CLOSE, CALC_REF)), recorded(v, closed(v), left = left))
        assertNull("not looked at", recorded(v, closed(v), left = null))
        assertNull("still there", recorded(v, closed(v), left = v.copy(revision = v.revision + 1)))
        assertNull("another one is gone too", recorded(v, closed(v), left = left.afterClosing("p3").copy(revision = left.revision)))
        assertNull("changed again since", recorded(v, closed(v), left = left.copy(revision = left.revision + 1)))
        val elsewhere = view(CLOCK_REF, PROBE_REF).copy(revision = left.revision)
        assertNull("another display", recorded(v, closed(v), left = elsewhere))
    }

    @Test
    fun everyCallNeedsItsOwnBeforeAndAfter() = runTest {
        val v = view()
        assertNull("nothing happened", WorkflowRecorder().steps())
        assertNull("never ran", WorkflowRecorder().apply { after(closed(v)) }.steps())
        val r = WorkflowRecorder()
        r.before("layout_close", closing("p2"), v)
        assertNull("still running", r.steps())
        r.after(closed(v), v.afterClosing())
        assertEquals(1, r.steps()!!.size)
        r.after(closed(v))
        assertNull(r.steps())
        r.before("layout_close", closing("p2"), v)
        r.after(closed(v))
        assertNull("a rejected turn stays rejected", r.steps())
    }

    @Test
    fun aChangeBySomebodyElseBetweenTwoCallsIsNoticed() = runTest {
        val v = view(PROBE_REF, CALC_REF, CLOCK_REF)
        val left = v.afterClosing()
        fun second(next: ScreenView): List<WorkflowStep>? = WorkflowRecorder().apply {
            before("layout_close", closing("p2"), v)
            after(closed(v), left)
            before("layout_close", closing("p1"), next)
            after(closed(next, pane = "p1"), next.afterClosing("p1"))
        }.steps()
        assertEquals(2, second(left)!!.size)
        assertNull(second(left.copy(revision = left.revision + 1)))
        // Every display numbers its own revisions.
        assertNull("another display", second(view(PROBE_REF, CALC_REF).copy(revision = left.revision)))
    }

    @Test
    fun aWindowThatIsNotOneOfAKindIsNotNamed() = runTest {
        val twice = view(PROBE_REF, CALC_REF, CALC_REF)
        assertNull(recorded(twice, closed(twice)))
        val empty = view(PROBE_REF, "empty")
        assertNull(recorded(empty, closed(empty)))
    }

    @Test
    fun aTileSetUpInItsOwnWayIsNotReducedToItsId() = runTest {
        val v = view(PROBE_REF)
        val left = view(PROBE_REF, "tile:places").copy(revision = v.revision + 1)
        fun placed(tile: PaneContent.Tile): List<WorkflowStep>? = WorkflowRecorder().apply {
            before("layout_place", ToolArgs(obj("content" to "that one"), mapOf("content" to Resolved.Content(tile, null))), v)
            after(closed(v, tool = "layout_place", facts = mapOf("content" to JsonPrimitive("tile:${tile.tileId}"))), left)
        }.steps()
        assertEquals(listOf(WorkflowStep(WorkflowOp.PLACE, "tile:places")), placed(PaneContent.Tile("places")))
        assertNull(placed(PaneContent.Tile("places", mapOf("place_id" to "private"))))
    }

    @Test
    fun moreThanAWorkflowHoldsIsNotCutShort() = runTest {
        val v = view()
        fun shows(n: Int): List<WorkflowStep>? = WorkflowRecorder().apply {
            var now = v
            repeat(n) {
                val next = now.copy(revision = now.revision + 1, fullscreen = PaneId("p2"))
                before("layout_fullscreen", closing("p2"), now)
                after(closed(now, tool = "layout_fullscreen"), next)
                now = next
            }
        }.steps()
        assertEquals(WorkflowBook.MAX_STEPS, shows(WorkflowBook.MAX_STEPS)!!.size)
        assertNull(shows(WorkflowBook.MAX_STEPS + 1))
    }

    private companion object {
        const val APPS = """{"apps": [
            {"package": "$PROBE", "label": "probe (embeddable)", "modes": ["embedded"], "control": "accessibility"},
            {"package": "$CALC", "label": "Calculator", "modes": ["embedded"]},
            {"package": "$CLOCK", "label": "Clock", "modes": ["embedded"]},
            {"package": "$FORM", "label": "Form", "modes": ["embedded"], "control": "accessibility"},
            {"package": "$FINDER", "label": "Finder", "modes": ["embedded"], "control": "accessibility"}
        ]}"""

        const val UIS = """{"apps": [
            {"package": "$PROBE", "available": true, "start": "home", "screens": {"home": [
                {"id": "n3", "role": "button", "label": "Count 0", "actions": ["click"]},
                {"id": "n7", "role": "text_field", "label": "", "actions": ["type", "submit"]}
            ]}},
            {"package": "$FORM", "available": true, "start": "home", "screens": {"home": [
                {"id": "f1", "role": "text_field", "label": "", "actions": ["type"]},
                {"id": "f2", "role": "text_field", "label": "", "actions": ["type"]}
            ]}},
            {"package": "$FINDER", "available": true, "start": "home", "screens": {
                "home": [
                    {"id": "s1", "role": "search", "actions": ["click"], "to": {"click": "search"}},
                    {"id": "s3", "role": "tab", "label": "Library", "actions": ["click"], "to": {"click": "search"}}
                ],
                "search": [
                    {"id": "s2", "role": "search_field", "label": "", "actions": ["type", "submit"], "to": {"submit": "results"}}
                ],
                "results": [
                    {"id": "r1", "role": "row", "label": "Orbit", "actions": ["click"], "to": {"click": "home"}}
                ]
            }}
        ]}"""
    }
}
