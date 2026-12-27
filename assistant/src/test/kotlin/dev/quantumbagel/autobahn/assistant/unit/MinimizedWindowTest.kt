// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A minimized window stays attached, but the assistant never takes it for one that is on screen or can be operated. */
class MinimizedWindowTest {
    private val tunes = "com.example.tunes"
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")
    private var edits = 0

    private fun ScreenEditor.run(op: EditOp) {
        val r = submit(EditRequest("test-${++edits}", EditSource.TOUCH, live.revision, op))
        assertTrue("$r", r is EditResult.Committed)
    }

    /** [app] | clock | trip, with the app's window p1 minimized. */
    private fun TestScope.minimizedApp(
        provider: ScriptedProvider = ScriptedProvider(),
        app: String = tunes,
    ): AssistantRig = rig(screen = listOf("app:$app", "tile:clock", "tile:trip"), provider = provider).also {
        it.park()
        it.editor.run(EditOp.MinimizePane(p1))
    }

    private suspend fun AssistantRig.say(text: String): List<ToolResult> =
        session.submit(UserInput.Typed(text)).executions.map { it.result }

    @Test
    fun theViewTheContextAndTheDescriptionSayItIsOffScreen() = runTest {
        val r = minimizedApp(ScriptedProvider(listOf(step(call("layout_describe")), say("Two."))))
        val v = r.dashboard.view()
        assertEquals("still attached", listOf(p1, p2, p3), v.panes.map { it.id })
        assertEquals(listOf(p2, p3), v.shownPanes.map { it.id })
        assertTrue(v.pane(p1)!!.minimized)
        assertFalse(v.pane(p1)!!.visible)
        assertEquals(PaneState.INTERACTIVE, r.paneRuntime.status(p1)!!.state)

        val context = Disclosure.context(v, SelectionContext(), r.memory.view(), r.permissions)
        val told = ((context["screen"] as JsonObject)["panes"] as JsonArray).map { it as JsonObject }
        assertEquals(listOf(true, false, false).map(::JsonPrimitive), told.map { it["minimized"] })
        assertEquals(listOf(false, true, true).map(::JsonPrimitive), told.map { it["visible"] })

        val described = r.say("what is on my screen").single()
        assertEquals("2 windows on your layout. 1 more is minimized.", described.message)
        assertEquals(JsonPrimitive(true), described.items.first { it.id == "p1" }.fields["minimized"])
        assertEquals(JsonPrimitive(false), described.items.first { it.id == "p1" }.fields["visible"])

        r.editor.run(EditOp.Fullscreen(p2))
        assertEquals("full screen hides the rest as before", listOf(p2), r.dashboard.view().panes.filter { it.visible }.map { it.id })
        r.editor.run(EditOp.RestorePane(p1))
        assertTrue(r.dashboard.view().panes.all { it.visible && !it.minimized })
    }

    @Test
    fun focusOnAMinimizedWindowIsNotFocus() = runTest {
        val r = minimizedApp()
        assertTrue(r.paneRuntime.focus(p1))
        assertNull(r.dashboard.view().focused)
        r.editor.run(EditOp.RestorePane(p1))
        assertEquals(p1, r.dashboard.view().focused)
    }

    @Test
    fun wordsAboutTheScreenNeverMeanItButItsNameDoes() = runTest {
        val r = minimizedApp()
        val sel = SelectionContext()
        val res = ReferenceResolver(sel, r.dashboard, r.apps, r.tiles)
        fun pane(words: String, anchor: PaneId? = null) =
            ((res.resolve(RefKind.PANE, words, anchor) as Resolution.Ok).value as Resolved.Pane).pane

        assertEquals(p2, pane("the first one"))
        assertEquals(p3, pane("the last one"))
        assertEquals(p2, pane("left"))
        assertEquals("two windows are shown, so there is one other side", p3, pane("the other side", p2))
        assertTrue(res.resolve(RefKind.PANE, "the other side", p1) is Resolution.NeedsClarification)
        val asked = res.resolve(RefKind.PANE, "focused") as Resolution.NeedsClarification
        assertEquals("never offered as a choice", listOf("p2", "p3"), asked.candidates.map { it.ref })

        assertEquals(p1, pane("Tunes"))
        assertEquals(p1, pane("p1"))
        val content = (res.resolve(RefKind.CONTENT, "Tunes") as Resolution.Ok).value as Resolved.Content
        assertEquals(p1, content.existingPane)
    }

    @Test
    fun aSelectionThatWasMinimizedIsAskedAboutAndATapCannotSelectIt() = runTest {
        val r = rig(screen = listOf("app:$tunes", "tile:clock", "tile:trip"))
        r.park()
        val sel = SelectionContext()
        val res = ReferenceResolver(sel, r.dashboard, r.apps, r.tiles)
        assertTrue(sel.select(Selection.Pane(p1), SelectedBy.TAP, r.dashboard.view()) is SelectOutcome.Selected)
        r.editor.run(EditOp.MinimizePane(p1))
        val that = res.resolve(RefKind.PANE, "that one") as Resolution.NeedsClarification
        assertTrue(that.stale)
        assertEquals(listOf("p2", "p3"), that.candidates.map { it.ref })
        assertTrue(r.session.tapPane(p1) is SelectOutcome.Refused)
    }

    @Test
    fun askingForItRestoresItsWindowInsteadOfSayingItIsShowing() = runTest {
        val place = call("layout_place", "content" to "app:$tunes")
        val r = minimizedApp(ScriptedProvider(listOf(step(place), say("Back."), step(place), say("There."))))
        val before = r.editor.live.layout.panes
        val restored = r.say("show tunes").single()
        assertEquals(restored.message, ResultStatus.OK, restored.status)
        assertEquals(JsonPrimitive("p1"), restored.facts["restored"])
        assertNull(r.editor.live.layout.minimized)
        assertEquals("no second window", before, r.editor.live.layout.panes)
        assertEquals("on screen now", ResultStatus.EMPTY, r.say("show tunes").single().status)
    }

    @Test
    fun liveOpenAppRestoresItWhileDriving() = runTest {
        val r = minimizedApp()
        val seen = mutableListOf<ToolResult>()
        r.session.addToolListener { seen += it.result }
        r.drive()
        val opened = r.session.liveDirect("open_app", obj("app" to tunes))
        assertEquals("${seen.last().facts}", JsonPrimitive("ok"), opened["status"])
        assertNull(r.editor.live.layout.minimized)
        assertTrue(r.monitor.decision.value.restricted)
    }

    @Test
    fun arrangingItIsRefusedWithoutAnEdit() = runTest {
        val r = minimizedApp(
            ScriptedProvider(
                listOf(
                    step(
                        call("layout_resize", "pane" to "Tunes", "direction" to "bigger"),
                        call("layout_swap", "first" to "Tunes"),
                        call("layout_place", "content" to "tile:media", "beside" to "p1"),
                    ),
                    say("It is minimized."),
                ),
            ),
        )
        val before = r.editor.live
        for (result in r.say("make tunes bigger")) {
            assertEquals(result.message, ResultStatus.REJECTED, result.status)
            assertTrue(result.message, result.message.contains("minimized"))
        }
        assertEquals(before, r.editor.live)
    }

    @Test
    fun itsAppIsNotOperatedAndItsGrantsAreKeptForWhenItIsBack() = runTest {
        val inspect = call("app_action", "op" to "inspect", "app" to "Tunes")
        val r = minimizedApp(ScriptedProvider(listOf(step(inspect), say("No."), step(inspect), say("Yes."))))
        r.grant(tunes, Grant.CONTROL, Grant.SHARE_SCREEN)
        val refused = r.say("open the library in tunes").single()
        assertEquals(ResultStatus.REJECTED, refused.status)
        assertTrue(refused.message, refused.message.contains("minimized"))
        assertTrue("nothing was read from it", refused.items.isEmpty())

        assertTrue(r.permissions.controlGranted(tunes))
        assertTrue(r.permissions.shareGranted(tunes))
        r.editor.run(EditOp.RestorePane(p1))
        assertEquals("no new grant is needed", ResultStatus.OK, r.say("open the library in tunes").single().status)
    }

    @Test
    fun minimizingTheWindowEndsARunBeforeItsNextStep() = runTest {
        lateinit var r: AssistantRig
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                ScriptedProvider.react { _ ->
                    r.editor.run(EditOp.MinimizePane(p1))
                    listOf(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
                },
                say("It was minimized."),
            ),
        )
        r = rig(screen = listOf("app:$tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant(tunes, Grant.CONTROL)
        val generation = r.paneRuntime.status(p1)!!.generation
        val act = r.say("open the library in tunes")[1]
        assertEquals(JsonPrimitive("pane_minimized"), act.facts["ended"])
        assertTrue(r.control.acts.isEmpty())
        assertEquals("the attempt itself did not change", generation, r.paneRuntime.status(p1)!!.generation)
        assertTrue(r.permissions.controlGranted(tunes))
    }

    @Test
    fun aStepDuringWhichTheWindowIsMinimizedIsNotReportedAsSeen() = runTest {
        val r = rig(
            screen = listOf("app:$tunes", "tile:clock"),
            provider = ScriptedProvider(
                listOf(
                    step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                    step(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click")),
                    say("It was minimized."),
                ),
            ),
        )
        r.park()
        r.grant(tunes, Grant.CONTROL, Grant.SHARE_SCREEN)
        r.control.beforeAct = { _, _ -> r.editor.run(EditOp.MinimizePane(p1)) }
        val act = r.say("open the library in tunes")[1]
        assertEquals(JsonPrimitive("pane_minimized"), act.facts["ended"])
        assertEquals(JsonPrimitive(0), act.facts["observed_successes"])
        assertTrue("its screen is not read", act.items.isEmpty())
    }

    @Test
    fun aWindowMinimizedWhileItIsAwaitedIsNotReportedAsAppeared() = runTest {
        val r = rig(screen = listOf("tile:clock", "tile:trip"))
        r.park()
        val dashboard = DashboardHost(r.editor, r.tiles, { r.profile }, r.paneRuntime, OutcomeWatcher { editor, id, panes ->
            editor.run(EditOp.MinimizePane(panes.single()))
            editor.outcome(id)
        })
        val session = AssistantSession(
            ScriptedProvider(listOf(step(call("layout_place", "content" to "app:$tunes")), say("Ok."))),
            StandardTools.registry(StandardPorts(apps = r.apps, today = r.today), r.clock, r.monitor, dashboard, null, null),
            r.monitor, r.confirmations, r.clock, backgroundScope, dashboard, r.apps,
        )
        val placed = session.submit(UserInput.Typed("open tunes")).exec("layout_place").result
        assertEquals(JsonPrimitive("minimized"), placed.facts["outcome"])
        assertTrue(placed.message, placed.message.contains("minimized"))
    }

    @Test
    fun retryDoesNotClaimAMinimizedWindowAppeared() = runTest {
        val r = rig(
            screen = listOf("tile:clock"),
            provider = ScriptedProvider(
                listOf(
                    step(call("layout_place", "content" to "app:$tunes", "beside" to "p1")), say("It failed."),
                    step(call("layout_recover", "action" to "retry")), say("It is minimized."),
                ),
            ),
        )
        r.park()
        r.paneHost.failing += tunes
        assertEquals(ResultStatus.PARTIAL, r.say("open tunes").single().status)
        r.editor.run(EditOp.MinimizePane(p2))
        r.paneHost.failing.clear()
        val retry = r.say("try again").single()
        assertEquals(ResultStatus.REJECTED, retry.status)
        assertTrue(retry.message, retry.message.contains("minimized"))
    }

    @Test
    fun anOpenAppAutomationRestoresItsWindow() = runTest {
        suspend fun open(r: AssistantRig, pkg: String, run: Int) = r.executor.execute(
            ActionSpec("open_app", mapOf("package" to pkg, "label" to "The app", "mode" to "shortcut")),
            ActionContext(RunKey("on-park", "car-1", run), "car-1", r.monitor.recheck().decision, 0),
        )

        val embedded = minimizedApp(app = "com.example.probe")
        val before = embedded.editor.live.layout.panes
        assertEquals(ActionResult.Done("Layout changed."), open(embedded, "com.example.probe", 1))
        assertNull(embedded.editor.live.layout.minimized)
        assertEquals("the window it had, in the mode it had", before, embedded.editor.live.layout.panes)
        val again = open(embedded, "com.example.probe", 2)
        assertTrue("$again", again is ActionResult.Done && again.detail.contains("already on your layout"))

        val shortcut = minimizedApp(app = "com.example.notes")
        val result = open(shortcut, "com.example.notes", 1)
        assertTrue("$result", result is ActionResult.Partial && result.detail.endsWith("is back on your layout as a shortcut."))
        assertNull(shortcut.editor.live.layout.minimized)

        val driving = minimizedApp(app = "com.example.probe")
        driving.drive()
        assertEquals(ActionResult.Done("Layout changed."), open(driving, "com.example.probe", 1))
        assertNull(driving.editor.live.layout.minimized)
    }
}
