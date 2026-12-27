// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowConversation
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowReply
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRunner
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which words are a workflow command, which are refused on the phone, and which are none of its business. */
class WorkflowConversationTest {
    private class Desk(scope: TestScope, store: WorkflowStore) {
        private val rig = scope.rig()
        private val otherRig = scope.rig()
        var otherDisplay = false
        val editor get() = if (otherDisplay) otherRig.editor else rig.editor
        private val dashboard = DashboardHost({ editor }, rig.tiles, { rig.profile })
        private val resolver = ReferenceResolver(SelectionContext(), dashboard, rig.apps, rig.tiles)
        val book = WorkflowBook(store)
        val talk = WorkflowConversation(
            book, dashboard, rig.apps,
            WorkflowRunner(dashboard, rig.apps, rig.permissions, rig.registry, SessionLimits()),
            knownContent = { resolver.resolve(RefKind.CONTENT, it) !is Resolution.Invalid },
        )
        val steps get() = talk.recordedSteps.value
        val asked = ArrayList<String>()
        val ran = ArrayList<String>()

        /** What happens while a question is on screen, and the answer to it. */
        var answer: () -> Boolean = { true }

        suspend fun say(text: String, blocked: Boolean = false): WorkflowReply? = talk.handle(
            text, blocked,
            confirm = {
                asked += it.whatWillHappen
                answer()
            },
            execute = { _, _ -> error("no tools here") },
            running = { ran += it.name },
        )

        private var edits = 0

        fun edit(op: EditOp = EditOp.SwapPanes(PaneId("p1"), PaneId("p2"))) {
            val result = editor.submit(EditRequest("test-${++edits}", EditSource.TOUCH, editor.live.revision, op))
            assertTrue("$result", result is EditResult.Committed)
        }

        /** An ordinary turn that did [done]. */
        fun turn(done: List<WorkflowStep>? = listOf(SWAP)): String? {
            val from = editor.live.revision
            if (done != null) edit()
            return talk.observed(done, from)
        }
    }

    private fun TestScope.desk(vararg saved: Workflow = arrayOf(WORKBENCH, LOOKUP)) =
        Desk(this, InMemoryWorkflowStore(saved.toList()))

    private companion object {
        val SWAP = WorkflowStep(WorkflowOp.SWAP, "tile:clock", "tile:media")
        val WORKBENCH = Workflow("Workbench", listOf(SWAP))
        val LOOKUP = Workflow("Library lookup", listOf(WorkflowStep(WorkflowOp.SEARCH, "app:com.example.finder")))
    }

    private suspend fun Desk.refuses(text: String, blocked: Boolean = false) {
        val before = book.view()
        val reply = say(text, blocked)
        assertNotNull("\"$text\" went to the model", reply)
        assertEquals(text, TurnStatus.NOT_DONE, reply!!.status)
        assertTrue("\"$text\" ran", ran.isEmpty())
        assertTrue("\"$text\" asked", asked.isEmpty())
        assertEquals(text, before, book.view())
        assertTrue("\"$text\": ${reply.notice}", "secret" !in reply.notice && "Workbench" !in reply.notice)
    }

    // ---- what is a command

    @Test
    fun brokenCommandsAreRefusedHereAndDoNothing() = runTest {
        val d = desk()
        for (text in listOf(
            "Run workflow Unknown with secret", "Run Libary lookup with secret", "Run shortcut Unknown",
            "Run workflow Library lookup with\nsecret", "Run workflow\nLibrary lookup with secret",
            "Run Library lookup with secret\nand more", "Run Library lookup with one\u2028secret", "Run\tWorkbench",
            "Run Libary lookup\nwith secret", "Set it up\nRun workflow Workbench", "Run\nWorkbench", "Run Work\u200Bbench",
            "Start recording\nworkflow Desk", "Remember that as\nDesk", "Remember app Tunes\nas Desk",
            "Run Library lookup", "Run Library lookup with", "Run Library lookup with ", "Open Library lookup with",
            "Run Workbench with secret", "Open Workbench with secret", "Run workflow",
            "Run Workbench?", "Run Workbench...", "Run Workbench\u2026", "Run Workbench,", "Run the Workbench",
            "Run Workbench please", "Please run Workbench", "Hey, run Workbench", "Run Workbench workflow",
            "Run Workbench and open Maps", "Open Maps, then run workflow Workbench", "Run Library lookup for secret",
            "Don't run Workbench", "Don't run workflow Library lookup with secret", "Don\u2019t run Library lookup with secret",
            "Do not forget workflow Workbench", "Can you run my workflow Workbench", "Never delete the workflow Workbench",
            "Please remember that as Desk", "Start recording a workflow", "Record a workflow called Desk",
            "Forget workflow Workbench and Library lookup", "Forget workflow Work", "Remember app Tunes as",
            "Remember layout Nowhere as Desk", "Remember that as", "Remember that as a workflow called Desk",
        )) d.refuses(text)
    }

    @Test
    fun otherRequestsAreLeftAlone() = runTest {
        val d = desk(WORKBENCH, LOOKUP, WORKBENCH.copy(name = "Maps"))
        for (text in listOf(
            "Open Maps", "Open Maps with Tunes", "Run Waymark Maps with Tunes", "Run Tunes", "Run a marathon",
            "Run a search with the new words", "Run it with sound", "Run through my day with me", "Run", "Open",
            "Remember that as a kid I lived in Oslo", "Remember this as long as you can", "Remember that I like Workbench",
            "Remember app updates are off", "Remember layout preferences", "Stop recording my location",
            "Cancel recording of the show tonight", "Open the camera and stop recording", "Show workflows in GitHub",
            "What is a workflow?", "Search for how to run workflow tests with Gradle", "Type this: run workflow tests",
            "Open\nMaps", "What's new?\nAnd the weather?", "Open Workbench in the browser",
        )) assertNull(text, d.say(text))
        for (text in listOf("Run a search for shoes", "The first one", "Run Tunes", "Open Workbench")) {
            assertNull("the answer to a question: $text", d.say(text, blocked = true))
        }
        assertTrue(d.ran.isEmpty() && d.asked.isEmpty())
    }

    @Test
    fun aWholeCommandRunsOnceAndItsTextIsKeptToTheLetter() = runTest {
        for (text in listOf("Run Workbench", "run workflow WORKBENCH.", "Run shortcut Workbench!", "Open Workbench", " Run \u00A0 Workbench ")) {
            val d = desk()
            assertNotNull(text, d.say(text))
            assertEquals(text, listOf("Workbench"), d.ran)
        }
    }

    @Test
    fun nothingButCancelWorksWhileAQuestionWaits() = runTest {
        val d = desk()
        for (text in listOf(
            "Run Workbench", "Run workflow Library lookup with secret", "Open Library lookup with secret", "List workflows",
            "Forget workflow Workbench", "Start recording workflow Desk", "Remember app Tunes as Desk", "Finish recording",
        )) d.refuses(text, blocked = true)
        assertNull(d.steps)

        d.say("Start recording workflow Desk")
        d.turn()
        d.refuses("Finish recording", blocked = true)
        assertEquals("still there after the refusal", 1, d.steps)
        assertEquals(TurnStatus.COMPLETED, d.say("Cancel recording", blocked = true)?.status)
        assertNull(d.steps)
    }

    @Test
    fun anUnreadableStoreDoesNotTakeOverOrdinaryRequests() = runTest {
        val d = Desk(this, object : WorkflowStore {
            override fun load(): List<Workflow> = error("damaged")
            override fun save(entries: List<Workflow>) = Unit
        })
        for (text in listOf("Open Tunes", "Run a marathon", "Run Tunes", "Set it up")) assertNull(text, d.say(text))
        assertEquals(TurnStatus.NOT_DONE, d.say("Run Workbench with secret")?.status)
    }

    // ---- names

    @Test
    fun aNameThatAlreadyMeansSomethingIsRefused() = runTest {
        val d = desk()
        d.edit(EditOp.SaveAs("Evening"))
        d.turn()
        for (name in listOf(
            "Workbench", "my workbench", "The Library-lookup", "Tunes", "Clock", "evening",
            "Workflow desk", "shortcut", "Same as before", "open Maps", "Desk and car",
        )) d.refuses("Remember that as $name")
        d.refuses("Remember layout Evening as Evening")
        assertEquals(TurnStatus.COMPLETED, d.say("Remember that as Desk")?.status)
    }

    // ---- the recording

    @Test
    fun theCountFollowsTheRecordingAndNothingElse() = runTest {
        val d = desk()
        assertNull(d.steps)
        d.turn()
        assertNull("an ordinary turn", d.steps)
        d.say("Start recording workflow open Maps")
        assertNull("refused", d.steps)

        d.say("Start recording workflow Desk")
        assertEquals(0, d.steps)
        d.turn()
        assertEquals(1, d.steps)
        d.turn(listOf(SWAP, SWAP))
        assertEquals(3, d.steps)
        for (text in listOf("Finish recording?", "Don't finish recording", "Stop recording and open Maps", "Run Workbench")) {
            d.refuses(text)
            assertEquals(text, 3, d.steps)
        }
        d.answer = {
            assertNull("over before the question is answered", d.steps)
            true
        }
        assertEquals(TurnStatus.COMPLETED, d.say("Finish recording")?.status)
        assertEquals(1, d.asked.size)
        assertEquals(3, d.book.find("Desk")?.steps?.size)
        assertNull(d.steps)
    }

    @Test
    fun theCountEndsWithACancelledOrFailedRecording() = runTest {
        val ends: List<suspend (Desk) -> Unit> = listOf(
            { it.say("Cancel recording") },
            { it.talk.clear() },
            { it.turn(done = null) },
            { d -> d.edit(); d.turn() },
            { d -> d.edit(); d.say("Finish recording") },
            { it.turn(List(WorkflowBook.MAX_STEPS) { SWAP }) },
        )
        for ((i, end) in ends.withIndex()) {
            val d = desk()
            d.say("Start recording workflow Desk")
            d.turn()
            assertEquals(1, d.steps)
            end(d)
            assertNull("$i", d.steps)
            d.refuses("Finish recording")
        }
    }

    @Test
    fun aRecordingBelongsToOneDisplayEvenAtTheSameRevision() = runTest {
        for (finish in listOf(false, true)) {
            val d = desk()
            d.say("Start recording workflow Desk")
            val revision = d.editor.live.revision
            d.otherDisplay = true
            assertEquals(revision, d.editor.live.revision)
            if (finish) d.refuses("Finish recording") else d.turn()
            assertNull(d.steps)
        }
    }

    @Test
    fun whatWasClearedDuringTheQuestionIsNotSavedByAYes() = runTest {
        for (command in listOf("Finish recording", "Remember that as Desk", "Remember app Tunes as Desk")) {
            val d = desk()
            if (command == "Finish recording") d.say("Start recording workflow Desk")
            d.turn()
            d.answer = {
                d.book.forgetAll()
                d.talk.clear()
                true
            }
            assertEquals(command, TurnStatus.NOT_DONE, d.say(command)?.status)
            assertEquals(command, 1, d.asked.size)
            assertTrue(command, d.book.view().isEmpty())
        }
    }

    @Test
    fun aNicknameIsNotSavedForALayoutThatChangedDuringTheQuestion() = runTest {
        val d = desk()
        d.edit(EditOp.SaveAs("Evening"))
        d.answer = {
            d.edit(EditOp.RenameScreen("Evening", "Night"))
            true
        }
        assertEquals(TurnStatus.NOT_DONE, d.say("Remember layout Evening as Desk")?.status)
        assertNull(d.book.find("Desk"))
    }

    @Test
    fun aTurnThatWasUnderWayWhenEverythingWasClearedIsNotRemembered() = runTest {
        val d = desk()
        val from = d.editor.live.revision
        d.edit()
        d.talk.clear()
        d.edit()
        d.talk.observed(listOf(SWAP, SWAP), from)
        d.refuses("Remember that as Desk")

        d.turn()
        assertEquals("the next one is", TurnStatus.COMPLETED, d.say("Remember that as Desk")?.status)
    }
}
