// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.tool.PHONE
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an action came to, where no name may be: in the history of what the phone did without the model, and for a result that
 * stays on the phone. Each sentence is put together from the tool's own words ([Tool.plain]), the status and counts, never from
 * a result's message, so no name of an app, a place, a page, a song or a layout can be in it.
 */
object PlainResults {
    /** For a call of a tool that doesn't exist. Its name is the model's, so it is not repeated. */
    private val UNKNOWN = PlainWords("An action was done.", "an action")
    private const val MOST = 8

    /**
     * Finish counts only actions dispatched to the app. A rejected control can otherwise disappear behind 1/1, so of a tool
     * that shows a state the last call is told, and the last one that failed.
     */
    fun of(executions: List<ToolExecution>): List<String> = executions.filterIndexed { i, e ->
        when {
            e.definition?.plain?.aside == true -> false
            e.definition?.latestOnly != true -> true
            else -> i == executions.indexOfLast { it.tool == e.tool } ||
                    i == executions.indexOfLast { it.tool == e.tool && !it.result.status.succeeded }
        }
    }.map(::of).takeLast(MOST)

    fun of(execution: ToolExecution): String {
        val result = execution.result
        val w = execution.definition?.plain ?: UNKNOWN
        // Of what stays on the phone not even how much there was.
        val detail = if (execution.onPhone) null else w.detail(result)
        val more = detail?.let { " $it" }.orEmpty()
        val main = when (result.status) {
            ResultStatus.OK -> detail ?: w.done
            ResultStatus.EMPTY -> if (execution.foundNothingOnPhone) w.done else detail ?: "There was nothing to do for ${w.about}."
            ResultStatus.PARTIAL -> "Only part of ${w.about} worked.$more"
            ResultStatus.DUPLICATE -> "That was already done."
            ResultStatus.DECLINED -> "The person did not agree to ${w.about}, so it was not done."
            ResultStatus.NOT_PERMITTED -> "The person has not allowed that app, so nothing was done there."
            ResultStatus.UNSUPPORTED -> "It isn't possible here: ${w.about}. The reason is on the screen."
            ResultStatus.UNAVAILABLE -> "It isn't available now: ${w.about}."
            ResultStatus.NEEDS_CLARIFICATION -> "Not done yet: ${w.about}. The person has to say which one; the choices are on the screen."
            ResultStatus.CANCELLED -> "Stopped before it was finished: ${w.about}.$more"
            ResultStatus.REJECTED, ResultStatus.ERROR, ResultStatus.RESTRICTED_WHILE_DRIVING ->
                "It didn't work: ${w.about}. The reason is on the screen."
        }
        if (execution.onPhone) return main + if (result.status.succeeded) " The details are on the screen and stay on the phone." else ""
        // What can only be asked for by name says so itself.
        val unchecked = result.status == ResultStatus.OK && !result.verified && result.fact("by_name_only") != "true"
        val waits = when (result.fact(PHONE)) {
            "locked" -> " The person has to unlock the phone first."
            "asleep" -> " The person has to turn on the phone's screen first."
            else -> ""
        }
        val began = when {
            result.fact("playback_started") != "true" -> ""
            result.fact("playback_paused") == "true" -> " Something began to play and was paused again."
            else -> " Something began to play, and it was not paused."
        }
        return main + (if (unchecked) " Whether it worked could not be checked." else "") + waits + began
    }

    /** That a look into private data found nothing is part of the answer, so it isn't told apart from having found something. */
    internal val ToolExecution.foundNothingOnPhone: Boolean
        get() = onPhone && result.status == ResultStatus.EMPTY && definition?.sensitivity == Sensitivity.READ

    internal const val UNVERIFIED_PAGE = "I placed the window, but I couldn't verify that the page opened."

    /** Nothing was done but to open windows, and to look for what to open. */
    internal fun onlyPlaced(executions: List<ToolExecution>): Boolean =
        executions.any { it.definition?.opensWindow == true && it.result.status == ResultStatus.OK && it.result.verified } &&
            executions.all { (it.definition?.opensWindow == true || it.looksAround()) && it.result.status.succeeded }

    /** It read the layout or the list of apps, mostly on the way to something else. */
    internal fun ToolExecution.looksAround(): Boolean = definition?.sensitivity == Sensitivity.READ &&
            (definition.capability == ToolCapability.LAYOUT || definition.capability == ToolCapability.APP_CATALOG)

    private fun ToolResult.fact(name: String): String? = (facts[name] as? JsonPrimitive)?.content
}
