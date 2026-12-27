// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What leaves for Google when a delegated task ends or asks something. */
class TaskResponseTest {
    private fun ran(tool: String, status: ResultStatus, message: String) =
        ToolExecution(tool, tool, null, ToolResult("r", tool, status, message, 0, verified = true))

    private fun outcome(status: TurnStatus, reply: String, vararg ran: ToolExecution, failure: TurnFailure? = null) =
        TurnOutcome(1, 1, InputMode.SPEECH, status, reply, emptyList(), ran.toList(), failure = failure)

    private val mixed = outcome(
        TurnStatus.PARTIAL, "Private words about Private Songs",
        ran("layout_place", ResultStatus.OK, "Private Maps is on the layout."),
        ran("app_action", ResultStatus.UNSUPPORTED, "I can't operate Private Music here."),
    )

    @Test
    fun `without sharing it is a status and Autobahn's own sentences`() {
        val sent = taskResponse(mixed, share = false).toString()
        assertFalse(sent, sent.contains("Private"))
        assertTrue(sent, sent.contains("\"status\":\"partial\""))
        assertTrue(sent, sent.contains("The window is on the layout.") && sent.contains("using the app"))
    }

    @Test
    fun `sharing adds names, never what an app showed or a mixed task's reply`() {
        val sent = taskResponse(mixed, share = true).toString()
        assertTrue(sent, sent.contains("Private Maps is on the layout."))
        assertFalse(sent, sent.contains("Private Music") || sent.contains("Private words"))
        val search = outcome(TurnStatus.COMPLETED, "The garden closes at 6.", ran("place_hours", ResultStatus.OK, "Regular hours."))
        assertTrue(taskResponse(search, share = true).toString().contains("closes at 6"))
        assertFalse(taskResponse(search, share = false).toString().contains("closes at 6"))
    }

    @Test
    fun `a task without actions says why or where the answer is`() {
        assertEquals("{\"status\":\"completed\",\"result\":\"The answer is on the screen.\"}",
            taskResponse(outcome(TurnStatus.COMPLETED, "Private"), share = true).toString())
        val failed = outcome(TurnStatus.PROVIDER_FAILED, "", failure = TurnFailure(FailureKind.NETWORK))
        assertTrue(taskResponse(failed, share = false).toString().contains("Couldn't reach the assistant."))
    }

    @Test
    fun `a workflow is told by its notice alone, also with sharing`() {
        val search = outcome(TurnStatus.COMPLETED, "Private answer", ran("place_hours", ResultStatus.OK, "Private hours."))
        for (share in listOf(false, true)) {
            assertEquals("{\"status\":\"partial\",\"result\":\"Only part of the workflow ran.\"}",
                taskResponse(mixed.copy(workflowNotice = "Only part of the workflow ran."), share).toString())
            assertEquals("{\"status\":\"completed\",\"result\":\"The workflow ran.\"}",
                taskResponse(search.copy(workflowNotice = "The workflow ran."), share).toString())
        }
    }

    @Test
    fun `window placement is not proof of navigation and an unavailable search is over`() {
        val placed = outcome(TurnStatus.COMPLETED, "Private URL",
            ran("installed_apps", ResultStatus.OK, "One app."), ran("layout_place", ResultStatus.OK, "Layout changed."))
        val failed = outcome(TurnStatus.NOT_DONE, "Private question", ran("web_search", ResultStatus.UNAVAILABLE, "Unavailable."))
        for (share in listOf(false, true)) {
            val window = taskResponse(placed, share).toString()
            assertTrue(window, "No action inside the app was verified" in window && "Private" !in window)
            val search = taskResponse(failed, share).toString()
            assertTrue(search, "Nothing is pending" in search && "Private" !in search)
        }
    }

    @Test
    fun `finishing after a rejected control cannot hide it behind a successful tap`() {
        val finish = ran("app_action", ResultStatus.OK, "Private app")
        val facts = mapOf("steps" to JsonArray(listOf(JsonPrimitive(1))), "observed_successes" to JsonPrimitive(1))
        val result = outcome(TurnStatus.PARTIAL, "Private playlist",
            ran("app_action", ResultStatus.REJECTED, "Private field"), finish.copy(result = finish.result.copy(facts = facts)))
        for (share in listOf(false, true)) {
            val sent = taskResponse(result, share).toString()
            assertTrue(sent, "didn't work" in sent && "1 of 1" in sent && "Private" !in sent)
        }
    }

    @Test
    fun `layout questions give a count and only opted in visible names`() {
        fun pane(label: String, visible: Boolean) = ResultItem("p", "pane",
            mapOf("visible" to JsonPrimitive(visible), "label" to JsonPrimitive(label)))
        val layout = ran("layout_describe", ResultStatus.OK, "Layout")
        val items = listOf(pane("Music", true), pane("Private hidden app", false))
        val result = outcome(TurnStatus.COMPLETED, "Private prose", layout.copy(result = layout.result.copy(items = items)))
        for (share in listOf(false, true)) {
            val sent = taskResponse(result, share).toString()
            assertTrue(sent, "1 window is visible" in sent && "Private" !in sent)
            assertEquals(share, "Music" in sent)
        }
    }

    @Test
    fun `a waiting question is told by its kind only`() {
        assertEquals("{\"status\":\"question\",\"result\":\"A question is waiting on the screen. Send the message?\"}",
            questionResponse(ConsequenceKind.SEND_MESSAGE).toString())
    }
}
