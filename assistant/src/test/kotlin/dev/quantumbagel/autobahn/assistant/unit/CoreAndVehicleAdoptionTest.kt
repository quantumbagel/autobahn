// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.select.ResultSet
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tools.ScreenDeleteTool
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.code
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `:core` and `:vehicle` now provide, adopted in `:assistant`: delete a saved screen, stable codes, action positions. */
class CoreAndVehicleAdoptionTest {
    private fun AssistantRig.save(name: String) {
        val r = editor.submit(EditRequest("setup-$name", EditSource.TOUCH, editor.live.revision, EditOp.SaveAs(name)))
        assertTrue("$r", r is EditResult.Committed)
    }

    private fun deleteScript(name: String) =
        ScriptedProvider(listOf(step(call("screen_delete", "name" to name)), say("Done.")))

    // ------------------------------------------------------------------------------------- screen_delete

    @Test
    fun anApprovedDeleteRemovesTheSavedScreenAfterAskingWithItsName() = runTest {
        val r = rig(
            provider = deleteScript("weekend"),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED),
        )
        r.park()
        r.save("Weekend")
        r.save("Work")
        val layoutBefore = r.editor.live.layout

        val turn = r.session.submit(UserInput.Speech("Delete my weekend screen."))

        assertEquals(TurnStatus.COMPLETED, turn.status)
        val asked = r.confirmations.asked.single()
        assertEquals(ConsequenceKind.DELETE_NAMED_SCREEN, asked.kind)
        assertTrue(
            "it names the screen as saved, and says it cannot be undone: ${asked.whatWillHappen}",
            asked.whatWillHappen.contains("\"Weekend\"") && asked.whatWillHappen.contains("can't be undone")
        )
        val result = turn.exec("screen_delete").result
        assertEquals(result.message, ResultStatus.OK, result.status)
        assertEquals(JsonPrimitive("weekend"), result.facts["name"])
        assertEquals(listOf("Work"), r.editor.namedScreens)
        assertEquals("deleting a screen leaves what is on screen alone", layoutBefore, r.editor.live.layout)
    }

    @Test
    fun deletingTheActiveScreenKeepsTheLayoutAndForgetsTheName() = runTest {
        val r =
            rig(provider = deleteScript("Weekend"), confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        r.park()
        r.save("Weekend")
        assertEquals("Weekend", r.editor.live.activeScreen)
        val layout = r.editor.live.layout

        r.session.submit(UserInput.Speech("Delete Weekend."))

        assertEquals(emptyList<String>(), r.editor.namedScreens)
        assertEquals(null, r.editor.live.activeScreen)
        assertEquals(layout, r.editor.live.layout)
    }

    @Test
    fun aDeclinedDeleteDeletesNothing() = runTest {
        val r =
            rig(provider = deleteScript("Weekend"), confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED))
        r.park()
        r.save("Weekend")

        val turn = r.session.submit(UserInput.Speech("Delete Weekend."))

        assertEquals(GateStage.CONFIRMATION, turn.exec("screen_delete").blockedAt)
        assertEquals(ResultStatus.DECLINED, turn.exec("screen_delete").result.status)
        assertEquals(listOf("Weekend"), r.editor.namedScreens)
    }

    @Test
    fun aNameThatIsNotASavedScreenAsksNothingAndSaysWhy() = runTest {
        val r = rig(
            provider = deleteScript("Nonexistent"),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED)
        )
        r.park()
        r.save("Weekend")

        val turn = r.session.submit(UserInput.Speech("Delete Nonexistent."))

        assertEquals("nothing to confirm", emptyList<Any>(), r.confirmations.asked)
        val result = turn.exec("screen_delete").result
        assertEquals(ResultStatus.REJECTED, result.status)
        assertEquals(listOf("Weekend"), r.editor.namedScreens)
    }

    @Test
    fun whileDrivingTheDeleteIsStillAskedAboutAndThenDone() = runTest {
        val r =
            rig(provider = deleteScript("Weekend"), confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        r.park()
        r.save("Weekend")
        r.drive(50.0)

        val turn = r.session.submit(UserInput.Speech("Delete Weekend."))

        val exec = turn.exec("screen_delete")
        assertNull(exec.blockedAt)
        assertEquals(exec.result.message, ResultStatus.OK, exec.result.status)
        assertEquals(ConsequenceKind.DELETE_NAMED_SCREEN, r.confirmations.asked.single().kind)
        assertEquals(emptyList<String>(), r.editor.namedScreens)
        assertEquals("driving_speed", r.monitor.recheck().decision.code.wire)
    }

    /** A call context outside a session, so a test can act between the gate's question and the tool's execution. */
    private class BareContext(override val callId: String) : ToolContext {
        override val requestId: String = "req-$callId"
        override val nowMs: Long = 0
        override val userText: String = ""
        override val selection: SelectionView = object : SelectionView {
            override val activeSet: ResultSet? = null
            override val selected: Selection? = null
            override val recentSets: List<ResultSet> = emptyList()
            override fun set(resultId: String): ResultSet? = null
            override fun findItem(itemId: String): Pair<ResultSet, ResultItem>? = null
        }
        override val permissions: PermissionView = object : PermissionView {
            override fun controlGranted(packageName: String) = false
            override fun shareGranted(packageName: String) = false
        }
        private var n = 0
        override fun newResultId(): String = "r${++n}"
        override fun isCurrent(): Boolean = true
        override suspend fun confirm(consequence: Consequence): Boolean = false
    }

    private fun nameArgs(name: String) = ToolArgs(buildJsonObject { put("name", name) })

    /** The gate asked nothing (no such screen), then a screen of that name was saved. */
    @Test
    fun aScreenSavedBetweenTheQuestionAndTheDeleteIsNotDeletedUnconfirmed() = runTest {
        val r = rig(provider = deleteScript("Late"))
        r.park()
        val tool = ScreenDeleteTool(r.dashboard)
        val ctx = BareContext("c1")
        assertNull("nothing to confirm yet", tool.assess(nameArgs("Late"), ctx).consequence)
        r.save("Late")

        val result = tool.execute(nameArgs("Late"), ctx)

        assertEquals(result.message, ResultStatus.REJECTED, result.status)
        assertEquals(listOf("Late"), r.editor.namedScreens)
    }

    @Test
    fun theScreenTheConfirmationNamedIsDeletedAndOnlyForThatCall() = runTest {
        val r = rig(provider = deleteScript("Weekend"))
        r.park()
        r.save("Weekend")
        val tool = ScreenDeleteTool(r.dashboard)
        val asked = BareContext("c1")
        assertNotNull(tool.assess(nameArgs("weekend"), asked).consequence)

        // Another call that was never assessed deletes nothing.
        assertEquals(ResultStatus.REJECTED, tool.execute(nameArgs("Weekend"), BareContext("c2")).status)
        assertEquals(listOf("Weekend"), r.editor.namedScreens)

        assertEquals(ResultStatus.OK, tool.execute(nameArgs("weekend"), asked).status)
        assertEquals(emptyList<String>(), r.editor.namedScreens)
    }

    @Test
    fun theToolBuiltWithoutAScreenEditorStaysUnavailable() = runTest {
        val tool = ScreenDeleteTool()
        assertTrue(tool.availability().toString().contains("Unavailable"))
        assertEquals("screen_delete", tool.name)
    }

    // ------------------------------------------------------------------------ action positions as request ids

    private val key = RunKey("on-park", "s1", 1)
    private val context = ActionContext(key, "s1", DrivingDecision.OffTrip, 0)

    private fun open(pkg: String) =
        ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to pkg, "mode" to "shortcut"))

    private fun AssistantRig.apps() =
        editor.live.layout.panes.mapNotNull { (it.content as? PaneContent.App)?.packageName }

    @Test
    fun aRuleThatUsesOneCommandTwiceMakesTwoEditsAndAnExecutedTwiceFiringStillMakesOne() = runTest {
        val r = rig(screen = listOf("tile:clock"))
        r.park()
        val executor = ScreenEditorActionExecutor { r.dashboard }

        val first = executor.execute(open("com.example.tunes"), context, ActionPosition(key, 0, 2))
        val second = executor.execute(open("com.example.moonfin"), context, ActionPosition(key, 1, 2))
        // Both are shortcut panes (the mode in `open`), so each is carried out in a reduced form.
        assertTrue("$first", first is ActionResult.Partial)
        assertTrue("$second", second is ActionResult.Partial)
        assertEquals(listOf("com.example.tunes", "com.example.moonfin"), r.apps())

        val revision = r.editor.live.revision
        val again = executor.execute(open("com.example.moonfin"), context, ActionPosition(key, 1, 2))
        assertTrue("a second execution of the same position is a no-op: $again", again is ActionResult.Done)
        assertEquals(revision, r.editor.live.revision)
        assertEquals(2, r.apps().size)

        // The request ids the editor saw are the positions', not run key + command (which both actions would share).
        assertEquals("on-park/s1#1/0", ActionPosition(key, 0, 2).requestId)
        assertNotNull(r.editor.outcome("on-park/s1#1/0"))
        assertNotNull(r.editor.outcome("on-park/s1#1/1"))
        assertEquals(null, r.editor.outcome("auto:$key:open_app"))
    }

    @Test
    fun withoutAPositionTheOlderRequestIdIsStillUsed() = runTest {
        val r = rig(screen = listOf("tile:clock"))
        r.park()
        val executor = ScreenEditorActionExecutor { r.dashboard }

        assertTrue(executor.execute(open("com.example.tunes"), context) is ActionResult.Partial)

        assertNotNull(r.editor.outcome("auto:$key:open_app"))
        assertEquals(listOf("com.example.tunes"), r.apps())
    }

    // ------------------------------------------------------------------------------- stable codes

    @Test
    fun theDrivingMonitorsCodeRidesOnAGuardedDenialAndTheVehicleReading() = runTest {
        val provider = ScriptedProvider(listOf(step(call("vehicle_reading", "signal" to "all")), say("ok")))
        val r = rig(provider = provider)
        r.drive(40.0)
        val turn: TurnOutcome = r.session.submit(UserInput.Typed("what is the car doing?"))
        val facts = turn.exec("vehicle_reading").result.facts
        assertEquals(JsonPrimitive(r.monitor.recheck().decision.code.wire), facts["driving_code"])
    }

    // ------------------------------------------------------------------------ the editor's own waiting

    @Test
    fun theEditorsOwnWaitingIsAnOutcomeWatcherForARendererThatReports() = runTest {
        val r = rig()
        r.park()
        val watcher = OutcomeWatcher.fromEditor(timeoutMillis = 60_000)
        val committed = r.editor.submit(
            EditRequest(
                "w1",
                EditSource.VOICE,
                r.editor.live.revision,
                EditOp.ReplaceContent(PaneId("p1"), PaneContent.Tile("trip"))
            ),
        ) as EditResult.Committed
        assertEquals(setOf(PaneId("p1")), committed.affectedPanes)

        val waiting = async { watcher.await(r.editor, "w1", committed.affectedPanes) }
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue("still waiting for the renderer", waiting.isActive)

        r.editor.report("w1", PaneId("p1"), PaneObservation.Appeared)
        testScheduler.runCurrent()
        assertTrue(waiting.await() is EditOutcome.AllAppeared)

        // A host in the same file can be built on it with no watcher of its own.
        val host = DashboardHost(r.editor, r.tiles, { r.profile }, r.paneRuntime, OutcomeWatcher.fromEditor())
        assertNotNull(host.view())
    }
}
