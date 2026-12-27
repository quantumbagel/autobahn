// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.preview
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CLOCK = "tile:clock"
private const val MEDIA = "tile:media"

/** Workflows as the person uses them: taught by doing, kept after a yes, and run without the model. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowSessionTest {
    private class Desk(val rig: AssistantRig, private val provider: ScriptedProvider) {
        val session get() = rig.session
        val asked get() = rig.confirmations.asked
        val saved: List<Workflow> get() = session.workflows.view()
        val requests get() = provider.requests

        /** An ordinary request, which the model answers with [calls]. */
        suspend fun task(text: String, vararg calls: Move): TurnOutcome {
            if (calls.isNotEmpty()) provider.enqueue(step(*calls))
            // A rejected prerequisite ends the grouped turn locally without asking for another response.
            if (calls.firstOrNull() != REFUSED || calls.size == 1) provider.enqueue(say("Done."))
            val out = session.submit(UserInput.Typed(text))
            assertEquals("the whole script was used", 0, provider.remainingSteps)
            return out
        }

        /** Something said about workflows: the model is not asked, and will not read of it later either. */
        suspend fun local(input: UserInput): TurnOutcome {
            val requestsBefore = requests.size
            val before = session.messages
            val out = session.submit(input)
            assertEquals("${input.text}: no model request", requestsBefore, requests.size)
            val added = session.messages.filter { m -> before.none { it === m } }.toString().lowercase()
            for (word in PRIVATE + input.text.lowercase()) {
                assertFalse("${input.text}: \"$word\" in the history", word in added)
            }
            return out
        }

        suspend fun local(text: String): TurnOutcome = local(UserInput.Typed(text))

        suspend fun arrange(text: String = "Set it up"): TurnOutcome = task(text, SWAP, BIGGER_CLOCK).also {
            assertEquals(TurnStatus.COMPLETED, it.status)
            assertEquals(listOf("layout_swap", "layout_resize"), it.executions.map { e -> e.tool })
        }

        fun assertNothingKept(why: String) {
            assertTrue("$why: nothing to confirm", asked.isEmpty())
            assertTrue("$why: nothing saved", saved.isEmpty())
        }
    }

    private fun TestScope.desk(): Desk {
        val provider = ScriptedProvider()
        return Desk(rig(screen = listOf(CLOCK, MEDIA), provider = provider), provider)
    }

    private companion object {
        // The model names panes by id, as it is told them. What is kept must not.
        val SWAP = call("layout_swap", "first" to "p1", "second" to "p2")
        val BIGGER_CLOCK = call("layout_resize", "pane" to "p1", "direction" to "bigger")
        val FULL_MEDIA = call("layout_fullscreen", "pane" to "p2")

        /** Refused by the editor: nothing is full screen. */
        val REFUSED = call("layout_fullscreen", "restore" to true)

        /** Works, but is not something a workflow can hold. */
        val UNSUPPORTED = call("screen_save", "name" to "Desk")

        val STEPS = listOf(
            WorkflowStep(WorkflowOp.SWAP, CLOCK, MEDIA),
            WorkflowStep(WorkflowOp.RESIZE, CLOCK, option = "bigger"),
        )
        val WORKBENCH = Workflow("Workbench", STEPS)

        /** Names, references and tools, none of which a local command may leave in the history. */
        val PRIVATE = listOf("workbench", "morning drive", "tile:", "layout_")
    }

    // ---- one turn

    @Test
    fun theExactWorkflowIsConfirmedThroughTheGateAndThenKept() = runTest {
        val d = desk()
        d.arrange()
        d.rig.confirmations.hold = true
        val turn = async { d.local("Remember that as Workbench") }
        runCurrent()

        assertEquals("the gate waits", 1, d.session.pendingConfirmations)
        val question = d.asked.single()
        assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, question.kind)
        assertTrue(question.whatWillHappen, "Workbench" in question.whatWillHappen)
        assertTrue(question.whatWillHappen, WORKBENCH.preview() in question.whatWillHappen)
        assertTrue("not before the yes", d.saved.isEmpty())

        // Only the gate takes a spoken answer, so this also shows that it was the gate that asked.
        assertTrue(d.session.answer("yes"))
        assertEquals(TurnStatus.COMPLETED, turn.await().status)
        assertEquals(listOf(WORKBENCH), d.saved)
        assertEquals("asked once", 1, d.asked.size)
    }

    @Test
    fun withoutAYesNothingIsKept() = runTest {
        for (answer in listOf(ConfirmationAnswer.DECLINED, ConfirmationAnswer.TIMED_OUT)) {
            val d = desk()
            d.arrange()
            d.rig.confirmations.answer(answer)
            d.local("Remember that as Workbench")
            assertEquals("$answer", 1, d.asked.size)
            assertTrue("$answer", d.saved.isEmpty())
        }
    }

    @Test
    fun oneBadStepLeavesNothingToRememberNotEvenTheTurnBefore() = runTest {
        val turns = mapOf(
            "failed last" to listOf(SWAP, REFUSED),
            "failed first" to listOf(REFUSED, SWAP),
            "unsupported" to listOf(SWAP, UNSUPPORTED),
        )
        for ((why, calls) in turns) {
            val d = desk()
            d.arrange()
            val outcome = d.task("Now something else", *calls.toTypedArray())
            if (calls.first() == REFUSED) assertEquals(listOf("layout_fullscreen"), outcome.executions.map { it.tool })
            d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
            d.local("Remember that as Workbench")
            d.assertNothingKept(why)
        }
    }

    // ---- running

    @Test
    fun aWorkflowRunsByNameWithoutTheModelAlsoAfterEnd() = runTest {
        val d = desk()
        d.arrange()
        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        d.local("Remember that as Workbench")
        assertFalse("workflows do not depend on it", d.session.localFirst)

        val said = listOf(
            false to UserInput.Typed("Run Workbench"),
            false to UserInput.Speech("Run workflow Workbench"),
            true to UserInput.Speech("Run Workbench"),
        )
        for ((localFirst, input) in said) {
            d.session.end()
            d.session.localFirst = localFirst
            val revision = d.rig.editor.live.revision
            val out = d.local(input)
            assertEquals(input.text, TurnStatus.COMPLETED, out.status)
            assertEquals(input.text, listOf("layout_swap", "layout_resize"), out.executions.map { it.tool })
            assertTrue(input.text, out.executions.all { it.result.verified && it.result.status.succeeded })
            assertEquals(input.text, revision + 2, d.rig.editor.live.revision)
        }
        assertEquals("only keeping it was confirmed", 1, d.asked.size)
    }

    @Test
    fun aRunIsAboutTheContentAndNotTheOldPaneIds() = runTest {
        val d = desk()
        d.arrange()
        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        d.local("Remember that as Workbench")
        d.session.end()

        // Both old ids are still there, each showing what the other one did.
        val editor = d.rig.editor
        val reversed = Screens.row(listOf(MEDIA, CLOCK)).layout
        val edit = editor.submit(EditRequest("hand", EditSource.TOUCH, editor.live.revision, EditOp.ReplaceScreen(reversed)))
        assertTrue("$edit", edit is EditResult.Committed)

        val out = d.local("Run Workbench")
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("p2", out.fact("layout_swap", "first"))
        assertEquals("p1", out.fact("layout_swap", "second"))
        assertEquals("the clock, which was p1", "p2", out.fact("layout_resize", "pane"))
        val shown = d.rig.dashboard.view().panes.sortedBy { it.boundsDp.x }
        assertEquals(listOf(CLOCK, MEDIA), shown.map { it.descriptor })
        assertTrue("the clock is the bigger one", shown[0].weight > shown[1].weight)
    }

    // ---- several turns

    @Test
    fun aRecordingOfTwoTurnsIsConfirmedAndKeptAsOne() = runTest {
        val d = desk()
        d.local("Start recording workflow Morning drive")
        d.arrange()
        assertEquals(TurnStatus.COMPLETED, d.task("Only the music now", FULL_MEDIA).status)
        d.assertNothingKept("still recording")

        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        assertEquals(TurnStatus.COMPLETED, d.local("Finish recording").status)
        val whole = Workflow("Morning drive", STEPS + WorkflowStep(WorkflowOp.FULLSCREEN, MEDIA))
        val question = d.asked.single()
        assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, question.kind)
        assertTrue(question.whatWillHappen, "Morning drive" in question.whatWillHappen)
        assertTrue(question.whatWillHappen, whole.preview() in question.whatWillHappen)
        assertEquals(listOf(whole), d.saved)
    }

    @Test
    fun aCancelledRecordingIsGone() = runTest {
        val d = desk()
        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        d.local("Start recording workflow Morning drive")
        d.arrange()
        d.local("Cancel recording")
        d.assertNothingKept("cancelled")

        // Whoever answers this now, there is nothing left of it to keep.
        d.session.submit(UserInput.Typed("Finish recording"))
        d.assertNothingKept("finished after it was cancelled")
    }

    @Test
    fun oneBadTurnSpoilsTheWholeRecording() = runTest {
        for ((why, bad) in mapOf("failed" to REFUSED, "unsupported" to UNSUPPORTED)) {
            val d = desk()
            d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
            d.local("Start recording workflow Morning drive")
            d.arrange()
            d.task("And this", bad)
            d.arrange()
            d.local("Finish recording")
            d.assertNothingKept(why)
        }
    }

    @Test
    fun stopDiscardsARecordingEvenBetweenTasksButOpeningLiveDoesNot() = runTest {
        val d = desk()
        d.local("Start recording workflow Workbench")
        d.arrange()
        d.session.stop()
        d.local("Finish recording")
        d.assertNothingKept("Stop must disarm the recording")
        d.local("Start recording workflow Workbench")
        d.session.prepareLiveAudio()
        d.arrange()
        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        d.local("Finish recording")
        assertEquals(listOf(WORKBENCH), d.saved)
    }

    @Test
    fun anAppNicknameExpandsOnlyAsAWholeAndOrdinaryAppsKeepTheirNames() = runTest {
        val d = desk()
        d.rig.confirmations.answer(ConfirmationAnswer.APPROVED)
        d.local("Remember app Waymark Maps as My Atlas")
        assertEquals("app:com.example.waymark", d.saved.single().steps.single().target)
        val out = d.local("Run My Atlas")
        assertEquals("layout_place", out.executions.single().tool)
        assertEquals(TurnStatus.COMPLETED, out.status)
        d.session.workflows.add(WORKBENCH.copy(name = "Maps"))
        val before = d.requests.size
        d.task("Open Maps") // short for Waymark Maps, not the recorded workflow
        assertEquals(TurnStatus.NOT_DONE, d.local("Don't run My Atlas").status)
        assertEquals(before + 1, d.requests.size)
        assertEquals(TurnStatus.NOT_DONE, d.local("Run workflow My Atlas with private words").status)
        assertEquals(TurnStatus.NOT_DONE, d.local("Run unknown workflow with private words").status)
    }

    // ---- broken commands

    @Test
    fun aBrokenCommandNeverReachesTheModel() = runTest {
        val d = desk()
        d.session.workflows.add(WORKBENCH)
        val revision = d.rig.editor.live.revision
        for (text in listOf(
            "Run workflow Unknown with private words", "Run workflow Workbench with\nprivate words", "Run\nWorkbench",
            "Please run workflow Workbench with private words", "Don't run workflow Workbench", "Run Workbench?",
            "Run Workbench and open Maps", "Start recording\nworkflow Morning drive",
        )) {
            val out = d.local(text)
            assertEquals(text, TurnStatus.NOT_DONE, out.status)
            assertTrue(text, out.executions.isEmpty())
            assertFalse(text, "private" in "${out.reply} ${out.workflowNotice}")
        }
        assertEquals(revision, d.rig.editor.live.revision)
        assertTrue(d.asked.isEmpty())
    }

    @Test
    fun noWorkflowRunsOverAQuestionOfTheAssistant() = runTest {
        val d = desk()
        d.session.workflows.add(WORKBENCH)
        (d.rig.provider as ScriptedProvider).enqueue(step(call("layout_close", "pane" to "nowhere")))
        assertEquals(TurnStatus.CLARIFICATION, d.session.submit(UserInput.Typed("Close it")).status)
        val revision = d.rig.editor.live.revision
        val out = d.local("Run Workbench")
        assertEquals(TurnStatus.NOT_DONE, out.status)
        assertTrue(out.executions.isEmpty())
        assertEquals(revision, d.rig.editor.live.revision)
    }

    // ---- the list

    @Test
    fun theListIsReadOutLocally() = runTest {
        val d = desk()
        d.local("List workflows")
        d.session.workflows.add(WORKBENCH)
        d.session.workflows.add(WORKBENCH.copy(name = "Morning drive"))
        val out = d.local("List workflows")
        for (name in listOf("Workbench", "Morning drive")) assertTrue(out.reply, name in out.reply)
        assertTrue("nothing is run", out.executions.isEmpty())
        assertTrue("nothing is asked", d.asked.isEmpty())
    }

    @Test
    fun forgettingIsConfirmed() = runTest {
        val d = desk()
        d.session.workflows.add(WORKBENCH)
        d.rig.confirmations.answer(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)

        d.local("Forget workflow Workbench")
        assertTrue(d.asked.single().whatWillHappen, "Workbench" in d.asked.single().whatWillHappen)
        assertEquals("kept after a no", listOf(WORKBENCH), d.saved)

        d.local("Forget workflow Workbench")
        assertEquals(2, d.asked.size)
        assertTrue(d.saved.isEmpty())
    }

    // ---- what is told to whom

    @Test
    fun theModelNeverHearsOfWorkflowsNorTheWorkflowOfThePersonsWords() = runTest {
        val d = desk()
        d.rig.confirmations.answer(*Array(3) { ConfirmationAnswer.APPROVED })
        val said = ArrayList<String>()
        val shown = StringBuilder()
        suspend fun local(text: String) {
            said += text
            val out = d.local(text)
            shown.append(out.reply).append(out.report)
        }
        d.arrange("Set it up for Zebedee")
        local("Remember that as Workbench")
        local("Start recording workflow Morning drive")
        d.arrange("Again for Zebedee")
        local("Finish recording")
        assertEquals(listOf("Workbench", "Morning drive"), d.saved.map { it.name })
        shown.append(d.saved)
        local("List workflows")
        local("Run Workbench")
        local("Forget workflow Workbench")
        assertEquals(3, d.asked.size)
        shown.append(d.asked)
        assertFalse("the person's own words are not kept or shown", "zebedee" in shown.toString().lowercase())

        d.task("What is new")
        val request = d.requests.last()
        val sent = "${request.system} ${request.messages} ${request.context}".lowercase()
        for (word in said + "Workbench" + "Morning drive") assertFalse("\"$word\" was sent", word.lowercase() in sent)
        assertTrue("ordinary requests still are", "again for zebedee" in sent)
    }
}
