// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A search the model did once, kept after a yes, and done again in another session without the model. */
class LearnedSearchTest {
    /** A session with an app, control ids and a provider of its own. Only what is in [store] outlives it. */
    private class Desk(
        scope: TestScope, store: WorkflowStore, private val ids: String, screen: List<String>,
        role: String = "search", granted: Boolean = true, sharing: Boolean = false,
    ) {
        val provider = ScriptedProvider()
        private val rig = AssistantRig(
            now = { 1_000_000L + scope.testScheduler.currentTime }, scope = scope.backgroundScope,
            corpus = RigCorpus(apps = APPS, appUis = ui(ids, role)), initialScreen = { Screens.row(screen, it) },
            profile = DisplayProfiles.TABLET, provider = provider,
        ).apply {
            park()
            if (granted) grant(FINDER, Grant.CONTROL)
            if (sharing) grant(FINDER, Grant.SHARE_SCREEN)
        }
        val session = AssistantSession(
            provider, rig.registry, rig.monitor, rig.confirmations, rig.clock, scope.backgroundScope, rig.dashboard,
            rig.apps, rig.tiles, permissions = rig.permissions, workflows = WorkflowBook(store),
        )
        val questions get() = rig.confirmations
        val asked get() = questions.asked
        val acts get() = rig.control.acts.map { it.second }
        val page get() = rig.control.ui(FINDER)!!.screen

        suspend fun tell(text: String, vararg answers: ConfirmationAnswer): TurnOutcome {
            rig.confirmations.answer(*answers)
            return session.submit(UserInput.Typed(text))
        }

        suspend fun teach() {
            fun act(node: String, action: String, vararg more: Pair<String, Any?>) =
                step(call("app_action", "op" to "act", "node" to "$ids$node", "action" to action, *more))
            provider.enqueue(
                step(call("app_action", "op" to "inspect", "pane" to FINDER_REF)),
                act("1", "click"), act("2", "type", "text" to OLD), act("2", "submit"),
                step(call("app_action", "op" to "finish")), say("Done."),
            )
            val out = tell("Search Finder for $OLD")
            assertEquals(TurnStatus.COMPLETED, out.status)
            assertEquals("the whole script was used", 0, provider.remainingSteps)
            assertEquals(searched(ids, OLD), acts)
            assertTrue("the person's own words need no question", asked.isEmpty())
        }
    }

    private val store = InMemoryWorkflowStore()

    private fun TestScope.first(role: String = "search") = Desk(this, store, "a", listOf(FINDER_REF, CALC_REF), role, sharing = true)

    /** Another session on the same store. The window is in another place and every control has another id. */
    private fun TestScope.later(role: String = "search", granted: Boolean = true) =
        Desk(this, store, "b", listOf(CALC_REF, FINDER_REF), role, granted)

    @Test
    fun aLearnedSearchRunsInANewSessionWithANewQuery() = runTest {
        val taught = first()
        taught.teach()
        assertEquals(TurnStatus.COMPLETED, taught.tell("Remember that as Library lookup", ConfirmationAnswer.APPROVED).status)
        assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, taught.asked.single().kind)
        assertEquals(listOf(LOOKUP), store.load())
        assertFalse("the query is not kept or shown", OLD in "${store.load()} ${taught.asked}")
        taught.session.close()

        val d = later()
        val out = d.tell(RUN, ConfirmationAnswer.APPROVED)
        assertEquals(out.reply, TurnStatus.COMPLETED, out.status)
        assertTrue("no provider request", d.provider.requests.isEmpty())
        assertEquals("only the ids of this session", searched("b", NEW), d.acts)
        assertEquals(1, d.acts.count { it.kind == UiActionKind.SUBMIT })
        assertEquals("no result was opened", "results", d.page)
        val question = d.asked.single()
        assertEquals(ConsequenceKind.UNCLASSIFIED_APP_ACTION, question.kind)
        assertTrue(question.whatWillHappen, NEW in question.whatWillHappen)
        assertFalse("nothing of the old query", OLD in "$out ${d.asked} ${d.acts} ${d.session.messages}")
        assertFalse("the new one is not history", NEW in "${d.session.messages} ${store.load()}")
    }

    @Test
    fun aNoKeepsNothingAndTypesNothing() = runTest {
        val taught = first()
        taught.teach()
        assertEquals(TurnStatus.NOT_DONE, taught.tell("Remember that as Library lookup", ConfirmationAnswer.DECLINED).status)
        assertEquals(1, taught.asked.size)
        assertTrue(store.load().isEmpty())

        store.save(listOf(LOOKUP))
        val d = later()
        // Opening the search was a real effect, though the text and submission were refused.
        assertEquals(TurnStatus.PARTIAL, d.tell(RUN, ConfirmationAnswer.DECLINED).status)
        assertEquals(1, d.asked.size)
        assertEquals("the search was only opened", searched("b", NEW).take(1), d.acts)
        assertTrue(d.provider.requests.isEmpty())
    }

    @Test
    fun stoppingAfterSearchOpensMakesALateApprovalPowerless() = runTest {
        store.save(listOf(LOOKUP))
        val d = later()
        d.questions.hold = true
        val action = async { d.tell(RUN) }
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, d.session.pendingConfirmations)
        d.session.stop()
        d.questions.release(ConfirmationAnswer.APPROVED)
        assertEquals(TurnStatus.STOPPED, action.await().status)
        runCurrent()
        assertEquals(searched("b", NEW).take(1), d.acts)
        assertTrue(d.provider.requests.isEmpty())
        assertEquals(0, d.session.pendingConfirmations)
    }

    @Test
    fun aGrantOfAnEarlierSessionIsNotEnough() = runTest {
        store.save(listOf(LOOKUP))
        assertUntouched(later(granted = false))
    }

    @Test
    fun aControlThatIsNotASearchIsNeitherLearnedNorUsed() = runTest {
        val taught = first(role = "tab")
        taught.teach()
        assertEquals(TurnStatus.NOT_DONE, taught.tell("Remember that as Library lookup", ConfirmationAnswer.APPROVED).status)
        assertTrue("nothing to confirm", taught.asked.isEmpty())
        assertTrue(store.load().isEmpty())

        store.save(listOf(LOOKUP))
        assertUntouched(later(role = "tab"))
    }

    /** The yes is there to be taken, so nothing but the missing prerequisite holds the search back. */
    private suspend fun assertUntouched(d: Desk) {
        assertEquals(TurnStatus.NOT_DONE, d.tell(RUN, ConfirmationAnswer.APPROVED).status)
        assertTrue("nobody was asked", d.asked.isEmpty())
        assertTrue("nothing was done", d.acts.isEmpty())
        assertTrue("no provider request", d.provider.requests.isEmpty())
    }

    private companion object {
        const val FINDER = "com.example.finder"
        const val FINDER_REF = "app:$FINDER"
        const val CALC_REF = "app:com.example.calculator"
        const val OLD = "Orbit 42"
        const val NEW = "Lunar 73"
        const val RUN = "Run workflow Library lookup with $NEW"
        val LOOKUP = Workflow("Library lookup", listOf(WorkflowStep(WorkflowOp.SEARCH, FINDER_REF, option = "open")))

        fun searched(ids: String, query: String) = listOf(
            UiAction(UiActionKind.CLICK, "${ids}1"), UiAction(UiActionKind.TYPE, "${ids}2", query),
            UiAction(UiActionKind.SUBMIT, "${ids}2"),
        )

        const val APPS = """{"apps": [
            {"package": "$FINDER", "label": "Finder", "modes": ["embedded"], "control": "accessibility"},
            {"package": "com.example.calculator", "label": "Calculator", "modes": ["embedded"]}
        ]}"""

        fun ui(ids: String, role: String) = """{"apps": [{"package": "$FINDER", "available": true, "start": "home", "screens": {
            "home": [{"id": "${ids}1", "role": "$role", "actions": ["click"], "to": {"click": "search"}}],
            "search": [{"id": "${ids}2", "role": "search_field", "label": "", "actions": ["type", "submit"], "to": {"submit": "results"}}],
            "results": [{"id": "${ids}3", "role": "row", "label": "First result", "actions": ["click"], "to": {"click": "home"}}]
        }}]}"""
    }
}
