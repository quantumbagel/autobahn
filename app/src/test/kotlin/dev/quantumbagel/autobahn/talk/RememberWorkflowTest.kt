// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.settings.SessionUsage
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.preview
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.OpenedStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A workflow from its first word to its undo, on the app's own editor and layouts: taught over several typed requests, kept
 * after a tap on Yes, and run by voice. Every request here is one the phone understands by itself, so the model is only
 * asked where a test says so.
 */
class RememberWorkflowTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun taughtInSeveralRequestsItIsRunByVoiceWithoutTheModelAndUndoneAsOne() = runTest {
        val rig = rig()
        val first = rig.home.state.document!!
        val taught = rig.teach()

        rig.say(TalkSurfaceKind.PHONE, "Run Workbench")
        rig.assertRan()
        assertArranged(rig.home.state)
        assertEquals("as it was taught", taught.layout, rig.home.state.document!!.layout)
        assertEquals("All 2 steps were done.", rig.voice.spoken.last())
        // Start, swap, resize, finish, two undos and the run.
        rig.assertLocal(turns = 7, runs = 1)

        rig.send("Undo that")
        assertUndone(first, rig.home.state, rig.last)
        rig.assertLocal(turns = 8, runs = 1)
    }

    /** What is kept names tiles and not windows of one display, so it holds on another one, and changes only that. */
    @Test
    fun taughtOnThePhoneItRunsOnTheCarAlone() = runTest {
        val rig = rig()
        rig.home.connectCar()
        rig.projectRealCar()
        rig.step()
        val car = rig.home.onCar.document!!
        rig.teach()
        val phone = rig.home.state.document!!
        assertEquals("teaching it changed the phone only", car, rig.home.onCar.document)

        rig.say(TalkSurfaceKind.CAR, "Run Workbench")
        rig.assertRan()
        assertArranged(rig.home.onCar)
        assertEquals("the phone keeps its layout", phone, rig.home.state.document)
        assertEquals("the phone's recognizer", 0, rig.phoneRecognizer.starts)
        rig.assertLocal(turns = 7, runs = 1)

        rig.send("Undo that")
        assertUndone(car, rig.home.onCar, rig.last)
        assertEquals(phone, rig.home.state.document)
    }

    @Test
    fun stopDropsWhatWasRecorded() = runTest { rig().cutShort(TalkIntent.Stop) }

    @Test
    fun endDropsWhatWasRecorded() = runTest { rig().cutShort(TalkIntent.End) }

    @Test
    fun afterANoThereIsNothingToRun() = runTest {
        val rig = rig()
        rig.record()
        rig.answer(false)
        assertTrue(rig.saved.isEmpty())

        val before = rig.home.state.document
        rig.send("Run workflow Workbench")
        assertEquals(TurnStatus.NOT_DONE, rig.last.status)
        assertTrue(rig.last.reply, "No saved workflow matches that name." in rig.last.reply)
        assertEquals(before, rig.home.state.document)
        rig.assertLocal(turns = 5, runs = 0)
    }

    /** Also shows that a request to the model is counted, so that none elsewhere means none. */
    @Test
    fun aRequestThatIsNoStepEndsTheRecording() = runTest {
        val rig = rig()
        rig.send(START)
        rig.send(SWAP)
        assertEquals(1, rig.recordedSteps)
        rig.send("Tell me a joke")
        assertEquals(1, rig.endpoint.requests.size)
        assertEquals(1L, rig.usage().requests)
        assertTrue(rig.last.reply, "Recording stopped." in rig.last.reply)
        rig.assertNothingToFinish()
    }

    // ------------------------------------------------------------------ what the person does

    private fun TestScope.rig(): TalkRig {
        val home = HomeFixture(this, { OpenedStore(InMemoryScreenStore(FIRST, Clock { 1_000L }), null) })
        return TalkRig(this, temp.root.toPath(), home = home).ready()
    }

    private fun TalkRig.pass() = repeat(40) {
        testScheduler.advanceTimeBy(50)
        step()
    }

    private fun TalkRig.send(words: String) {
        host.onTalkIntent(TalkIntent.Send(words))
        pass()
    }

    /** Presses Talk on that display and says [words] into the microphone this opens. */
    private fun TalkRig.say(on: TalkSurfaceKind, words: String) {
        host.openTalk(on)
        pass()
        if (on == TalkSurfaceKind.CAR) carRecognizer.run { ready(); result(words) }
        else phoneRecognizer.run { ready(); result(words) }
        pass()
    }

    private fun TalkRig.answer(yes: Boolean) {
        host.onTalkIntent(TalkIntent.Answer(runtime.talk.value.confirmation!!.id, yes))
        pass()
        assertNull(runtime.talk.value.confirmation)
    }

    /** Swap and resize, each a request of its own, up to the question whether to keep them. */
    private fun TalkRig.record() {
        send(START)
        assertEquals(0, recordedSteps)
        send(SWAP)
        assertEquals(listOf("vehicle", "clock"), widths(home.state).map { it.first })
        assertEquals(1, recordedSteps)
        send(bigger())
        assertArranged(home.state)
        assertEquals(2, recordedSteps)

        send(FINISH)
        val question = runtime.talk.value.confirmation!!
        assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, question.kind)
        assertTrue(question.whatWillHappen, WORKBENCH.name in question.whatWillHappen)
        assertTrue(question.whatWillHappen, WORKBENCH.preview() in question.whatWillHappen)
        assertTrue("not before the yes", saved.isEmpty())
    }

    /**
     * Records Workbench on the phone, keeps it, and puts the phone's layout back, or a run would start from its own result.
     * Returns the screen as it was taught.
     */
    private fun TalkRig.teach(): ScreenDocument {
        val first = home.state.document!!
        record()
        answer(true)
        assertEquals(listOf(WORKBENCH), saved)
        assertNull(recordedSteps)
        val taught = home.state.document!!
        repeat(2) { send("Undo that") }
        assertEquals("both requests are undone", first.layout, home.state.document!!.layout)
        assertLocal(turns = 6, runs = 0)
        return taught
    }

    /** [intent] in the middle of a recording, and again while the question whether to keep one waits. */
    private fun TalkRig.cutShort(intent: TalkIntent) {
        send(START)
        send(SWAP)
        assertEquals(1, recordedSteps)
        val swapped = home.state.document
        host.onTalkIntent(intent)
        pass()
        assertNothingToFinish()
        assertEquals("what was done stays", swapped, home.state.document)

        send(START)
        send(bigger())
        send(FINISH)
        assertNotNull(runtime.talk.value.confirmation)
        val resized = home.state.document
        host.onTalkIntent(intent)
        pass()
        assertNull("the question is gone", runtime.talk.value.confirmation)
        assertNothingToFinish()
        assertEquals(resized, home.state.document)
        assertTrue(endpoint.requests.isEmpty())
    }

    // ------------------------------------------------------------------ what comes of it

    private val TalkRig.saved: List<Workflow> get() = runtime.session!!.workflows.view()
    private val TalkRig.last: TurnOutcome get() = runtime.session!!.lastOutcome!!
    private val TalkRig.recordedSteps: Int? get() = runtime.talk.value.recordedSteps

    /** By the tile's own title, as it stands on the screen. */
    private fun TalkRig.bigger() = "Make ${home.registry["clock"]!!.title} bigger"

    /** The numbers on the Provider page. */
    private fun TalkRig.usage(): SessionUsage {
        runtime.onSettingsIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        runtime.onSettingsIntent(SettingsIntent.Refresh)
        step()
        return runtime.settings.value.usage!!
    }

    private fun TalkRig.assertLocal(turns: Long, runs: Long) {
        assertTrue("the model was asked", endpoint.requests.isEmpty())
        val usage = usage()
        assertEquals("model requests", 0L, usage.requests)
        assertEquals("local turns", turns, usage.localTurns)
        assertEquals("workflow runs", runs, usage.workflowRuns)
    }

    private fun TalkRig.assertRan() {
        assertEquals(last.reply, TurnStatus.COMPLETED, last.status)
        assertEquals(InputMode.SPEECH, last.mode)
        assertEquals(listOf("layout_swap", "layout_resize"), last.executions.map { it.tool })
    }

    private fun TalkRig.assertNothingToFinish() {
        assertNull(recordedSteps)
        send(FINISH)
        assertTrue(last.reply, "There is no workflow being recorded." in last.reply)
        assertNull(runtime.talk.value.confirmation)
        assertTrue(saved.isEmpty())
    }

    /** Vehicle, then Clock a quarter wider than it. */
    private fun assertArranged(ui: HomeUiState) {
        val (vehicle, clock) = widths(ui)
        assertEquals(listOf("vehicle", "clock"), listOf(vehicle.first, clock.first))
        assertEquals(1.25, clock.second / vehicle.second, 0.001)
    }

    private fun assertUndone(before: ScreenDocument, now: HomeUiState, undo: TurnOutcome) {
        assertTrue(undo.reply, undo.reply.startsWith("Your layout is back as it was"))
        assertEquals("one undo for the whole run", before.layout, now.document!!.layout)
    }

    /** The tiles from left to right with their widths in dp, as that display's own geometry places them. */
    private fun widths(ui: HomeUiState): List<Pair<String, Double>> = LayoutSolver().solve(ui.document!!, ui.profile).panes
        .sortedBy { it.boundsDp.x }.map { (it.content as PaneContent.Tile).tileId to it.boundsDp.width }

    private companion object {
        const val START = "Start recording workflow Workbench"
        const val SWAP = "Swap the two windows"
        const val FINISH = "Finish recording"

        val WORKBENCH = Workflow(
            "Workbench",
            listOf(
                WorkflowStep(WorkflowOp.SWAP, "tile:clock", "tile:vehicle"),
                WorkflowStep(WorkflowOp.RESIZE, "tile:clock", option = "bigger"),
            ),
        )

        /** Clock and Vehicle, equally wide. */
        val FIRST = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(
                listOf(
                    Pane(PaneId("p1"), PaneContent.Tile("clock")),
                    Pane(PaneId("p2"), PaneContent.Tile("vehicle")),
                ),
                LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(PaneId("p1")), LayoutNode.Leaf(PaneId("p2")))),
            ),
        )
    }
}
