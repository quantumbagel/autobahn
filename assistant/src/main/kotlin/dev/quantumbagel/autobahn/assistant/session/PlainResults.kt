// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PHONE
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an action came to, for a voice service that is told no more than that. Each sentence is put together from the
 * tool, the status and counts, never from a result's message, so no name of an app, a place, a page, a song or a layout can
 * be in it. A tool this does not know is just "an action".
 */
object PlainResults {
    /** What a tool did when it worked, and what it was about when it did not. */
    private class Words(val done: String, val about: String)

    private val WORDS = mapOf(
        "layout_place" to Words("The window is on the layout.", "placing the window"),
        "layout_resize" to Words("The window has its new size.", "changing the window's size"),
        "layout_swap" to Words("The windows changed places.", "swapping the windows"),
        "layout_close" to Words("The window is closed.", "closing the window"),
        "layout_fullscreen" to Words("Full screen changed.", "changing full screen"),
        "screen_save" to Words("The layout is saved.", "saving the layout"),
        "screen_switch" to Words("The layout is switched.", "switching the layout"),
        "screen_delete" to Words("The saved layout is deleted.", "deleting the saved layout"),
        "screen_rename" to Words("The layout has its new name.", "renaming the layout"),
        "layout_dock" to Words("The window is along that edge.", "moving the window to an edge"),
        "layout_minimize" to Words("The window is minimized, or back.", "minimizing or restoring the window"),
        "rail_pin" to Words("The pinned apps changed.", "changing the pinned apps"),
        "rail_position" to Words("The buttons moved.", "moving the buttons"),
        "theme_set" to Words("The theme changed.", "changing the theme"),
        "layout_undo" to Words("The change is undone.", "undoing the change"),
        "layout_reset" to Words("The layout is reset.", "resetting the layout"),
        "layout_recover" to Words("The windows were tried again.", "bringing the windows back"),
        "layout_describe" to Words("I looked at the layout.", "looking at the layout"),
        "app_action" to Words("The app was used.", "using the app"),
        "media_search" to Words("The app's music was searched.", "searching the app's music"),
        "media_control" to Words("Playback changed.", "controlling playback"),
        "navigate" to Words("The navigation app got the destination.", "starting navigation"),
        "web_search" to Words("The web was searched.", "searching the web"),
        "places_search" to Words("Places were searched.", "searching for places"),
        "places_compare" to Words("The places were compared.", "comparing the places"),
        "place_hours" to Words("The opening hours were looked up.", "looking up opening hours"),
        "installed_apps" to Words("I looked at the apps on the phone.", "looking at the apps"),
        "vehicle_reading" to Words("The car's values were read.", "reading the car's values"),
        "remember_preference" to Words("That is remembered.", "remembering that"),
        "forget_preference" to Words("That is forgotten.", "forgetting that"),
    )
    private val AUTOMATION = Words("The automation is taken care of.", "the automation")
    private const val IN_EDITOR = "The automation is on the screen, not turned on yet. The person has to turn it on there."
    private const val BY_NAME = "Nothing was found or checked: the app can't be searched, only asked to play that by name. Nothing was played."
    private val OTHER = Words("An action was done.", "an action")

    /** Counted results are worth saying: a search that found something, or nothing. */
    private val COUNTED = setOf("web_search", "places_search", "media_search")
    private const val MOST = 8

    /** Finish counts only actions dispatched to the app. A rejected control can otherwise disappear behind 1/1. */
    fun of(executions: List<ToolExecution>): List<String> {
        val lastRun = executions.indexOfLast { it.tool == APP }
        val rejected = executions.indexOfLast { it.tool == APP && !it.result.status.succeeded }
        return executions.filterIndexed { i, e ->
            e.tool != "layout_describe" && (e.tool != APP || i == lastRun || i == rejected)
        }.map { of(it.result) }.takeLast(MOST)
    }

    fun of(result: ToolResult): String {
        val w = WORDS[result.tool] ?: if (result.tool.startsWith("automation_")) AUTOMATION else OTHER
        val main = when (result.status) {
            ResultStatus.OK -> steps(result) ?: found(result) ?: playback(result) ?: navigation(result) ?: open(result) ?: w.done
            ResultStatus.EMPTY -> when (result.tool) {
                APP -> "No action was taken inside the app."
                in COUNTED -> "${w.done} Nothing was found."
                else -> "There was nothing to do for ${w.about}."
            }
            ResultStatus.PARTIAL -> "Only part of ${w.about} worked." + steps(result)?.let { " $it" }.orEmpty()
            ResultStatus.DUPLICATE -> "That was already done."
            ResultStatus.DECLINED -> "The person said no to ${w.about}, so it was not done."
            ResultStatus.NOT_PERMITTED -> "The person has not allowed that app, so nothing was done there."
            ResultStatus.UNSUPPORTED -> "It isn't possible here: ${w.about}. The reason is on the screen."
            ResultStatus.UNAVAILABLE -> "It isn't available now: ${w.about}."
            ResultStatus.NEEDS_CLARIFICATION -> "Not done yet: ${w.about}. The person has to say which one; the choices are on the screen."
            ResultStatus.CANCELLED -> "Stopped before it was finished: ${w.about}." + steps(result)?.let { " $it" }.orEmpty()
            ResultStatus.REJECTED, ResultStatus.ERROR, ResultStatus.RESTRICTED_WHILE_DRIVING ->
                "It didn't work: ${w.about}. The reason is on the screen."
        }
        val unchecked = if (result.status == ResultStatus.OK && !result.verified && main != BY_NAME) " Whether it worked could not be checked." else ""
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
        return main + unchecked + waits + began
    }

    internal const val UNVERIFIED_PAGE = "I placed the window, but I couldn't verify that the page opened."
    private val PLACEMENT = setOf("installed_apps", "layout_place", "layout_describe")

    internal fun onlyPlaced(executions: List<ToolExecution>): Boolean =
        executions.any { it.tool == "layout_place" && it.result.status == ResultStatus.OK && it.result.verified } &&
            executions.all { it.tool in PLACEMENT && it.result.status.succeeded }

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
        ConsequenceKind.RESET_LAYOUT -> "Close everything and reset the layout?"
        ConsequenceKind.SEND_MESSAGE -> "Send the message?"
        ConsequenceKind.SPEND_MONEY -> "Go on to a step that can cost money?"
        ConsequenceKind.REMEMBER_PREFERENCE -> "Remember that?"
        ConsequenceKind.REPLACE_PREFERENCE -> "Remember that instead of what was kept?"
        ConsequenceKind.FORGET_PREFERENCE -> "Forget it?"
        ConsequenceKind.REPLACE_CONTENT -> "Type over the text that's there?"
        ConsequenceKind.PLACE_CALL -> "Place the call?"
        ConsequenceKind.SUBMIT_IN_APP, ConsequenceKind.UNCLASSIFIED_APP_ACTION -> "Do the next step in the app?"
    }

    private fun steps(r: ToolResult): String? {
        if (r.tool != APP) return null
        val all = (r.facts["steps"] as? JsonArray)?.size ?: return null
        if (all == 0) return if (r.status == ResultStatus.OK) "I checked the app. No action was taken inside it." else null
        return "${r.fact("observed_successes") ?: 0} of $all steps in the app worked."
    }

    private fun found(r: ToolResult): String? = when {
        r.tool !in COUNTED -> null
        r.fact("by_name_only") == "true" -> BY_NAME
        else -> WORDS.getValue(r.tool).done + " ${r.items.size} found."
    }

    private fun navigation(r: ToolResult): String? = if (r.tool != "navigate") null else when (r.fact("shown")) {
        "opened_on_phone" -> "The map opened on the phone, not in a dashboard window."
        "shown_in_pane" -> "The map opened in a dashboard window."
        "place_only" -> "Only the place was shown. No route was started."
        else -> null
    }

    private fun open(r: ToolResult): String? =
        IN_EDITOR.takeIf { r.tool == "automation_propose" && r.fact("state") == "in_editor" }

    private fun playback(r: ToolResult): String? {
        if (r.tool != "media_control") return null
        val now = ((r.facts["playback_after"] as? kotlinx.serialization.json.JsonObject)?.get("status") as? JsonPrimitive)?.content
        return when (now) {
            "playing" -> "It's playing."
            "paused", "stopped" -> "It's paused."
            else -> null
        }
    }

    private fun ToolResult.fact(name: String): String? = (facts[name] as? JsonPrimitive)?.content

    private const val APP = "app_action"
}
