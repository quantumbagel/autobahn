// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PHONE
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an action came to, for a voice service that is told no more than that, and for the history. Each sentence is put
 * together from the tool's own words ([Tool.plain]), the status and counts, never from a result's message, so no name of an
 * app, a place, a page, a song or a layout can be in it.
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

    /** The same for a voice service that the person lets have names: the message they see, except what stays on the phone all the same. */
    fun named(execution: ToolExecution): String =
        if (execution.onPhone) of(execution) else Disclosure.withoutCodes(execution.result.message, execution.definition)

    internal const val UNVERIFIED_PAGE = "I placed the window, but I couldn't verify that the page opened."

    /** Nothing was done but to open windows, and to look for what to open. */
    internal fun onlyPlaced(executions: List<ToolExecution>): Boolean =
        executions.any { it.definition?.opensWindow == true && it.result.status == ResultStatus.OK && it.result.verified } &&
            executions.all { (it.definition?.opensWindow == true || it.looksAround()) && it.result.status.succeeded }

    /** It read the layout or the list of apps, mostly on the way to something else. */
    internal fun ToolExecution.looksAround(): Boolean = definition?.sensitivity == Sensitivity.READ &&
            (definition.capability == ToolCapability.LAYOUT || definition.capability == ToolCapability.APP_CATALOG)

    /** What the turn as a whole came to, where no action says it. */
    fun of(outcome: TurnOutcome): String? = when (outcome.status) {
        TurnStatus.PROVIDER_FAILED, TurnStatus.TIMED_OUT -> outcome.failure?.let(FailureWords::spoken)
        TurnStatus.BOUNDED -> FailureWords.BOUNDED
        TurnStatus.CLARIFICATION -> null
        TurnStatus.STOPPED, TurnStatus.ENDED, TurnStatus.DISCONNECTED, TurnStatus.INTERRUPTED -> "It was stopped."
        TurnStatus.NOT_DONE -> "The task failed. Nothing is pending."
        TurnStatus.PARTIAL -> if (onlyPlaced(outcome.executions)) UNVERIFIED_PAGE
            else "Only part of the request worked. Nothing else is pending."
        TurnStatus.COMPLETED -> when {
            outcome.executions.isEmpty() -> "The answer is on the screen."
            onlyPlaced(outcome.executions) ->
                "Only window placement was confirmed. No action inside the app was verified."
            else -> null
        }
    }

    /** The question the person has to answer, without what it is about: that is on the screen. */
    fun question(kind: ConsequenceKind): String = when (kind) {
        ConsequenceKind.ALLOW_APP -> "May the assistant use this app?"
        ConsequenceKind.START_NAVIGATION -> "Start navigation?"
        ConsequenceKind.START_PLAYBACK_UNASKED -> "Start playing?"
        ConsequenceKind.APPROVE_AUTOMATION -> "Approve the automation?"
        ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.DELETE_AUTOMATION, ConsequenceKind.DELETE_CONTENT -> "Delete it?"
        ConsequenceKind.REPLACE_NAMED_SCREEN -> "Replace the saved layout?"
        ConsequenceKind.RESET_LAYOUT -> "Close everything and start over?"
        ConsequenceKind.SEND_MESSAGE -> "Send the message?"
        ConsequenceKind.SPEND_MONEY -> "Go on to a step that can cost money?"
        ConsequenceKind.REMEMBER_PREFERENCE -> "Remember that?"
        ConsequenceKind.REPLACE_PREFERENCE -> "Remember that instead of what was kept?"
        ConsequenceKind.FORGET_PREFERENCE -> "Forget it?"
        ConsequenceKind.REPLACE_CONTENT -> "Type over the text that's there?"
        ConsequenceKind.PLACE_CALL -> "Place the call?"
        ConsequenceKind.SEARCH_FOR_READ_WORDS -> "Search with words that you didn't say?"
        ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION -> "Do the next step in the app?"
    }

    private fun ToolResult.fact(name: String): String? = (facts[name] as? JsonPrimitive)?.content
}
