// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.media.ConnectMusic
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec

/** What automations use of the app besides the layout, each the same owner a person's own tap goes to. */
interface AutomationPorts {
    /**
     * The steering wheel's playback keys: the session the edge shows, and play with none resumes the last player. Null: it
     * plays once the car's sound is there, which comes over a connection of its own. [late] then hears why it didn't, or null
     * when it does; it hears nothing when something else took its place.
     */
    suspend fun music(key: MediaKey, late: (ConnectMusic?) -> Unit): MediaKeyResult?

    /** Something plays. */
    fun playing(): Boolean

    /** Whether media access is on; null when that is not known yet. */
    fun musicAllowed(): Boolean?

    /** "Go there", on the car's display while there is one. A running route is not replaced. */
    suspend fun navigate(place: String): NavOutcome?

    /** Whether an app here can start a route; null when that is not known yet. */
    fun canNavigate(): Boolean?
}

/** For a host with nothing but a layout (tests). */
object NoAutomationPorts : AutomationPorts {
    override suspend fun music(key: MediaKey, late: (ConnectMusic?) -> Unit): MediaKeyResult = MediaKeyResult.NothingPlaying
    override fun playing(): Boolean = false
    override fun musicAllowed(): Boolean? = null
    override suspend fun navigate(place: String): NavOutcome? = null
    override fun canNavigate(): Boolean? = null
}

/**
 * The automation actions that are not edits of the layout: `play_music`, `pause_music` and `navigate` (`place`).
 * Everything else is [layout]'s. [text] reads the app's strings.
 */
class AutomationActions(
    private val layout: ActionExecutor,
    private val ports: AutomationPorts,
    private val text: (id: Int, args: List<Any>) -> String,
    private val journal: Journal = Journal(),
    /** What became of music that waited for the car's sound. */
    private val musicCame: (ConnectMusic?) -> Unit = {},
) : ActionExecutor {
    private fun say(id: Int, vararg args: Any) = text(id, args.toList())

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult =
        noted(action, context) { own(action) ?: layout.execute(action, context, position) }

    private inline fun noted(action: ActionSpec, context: ActionContext, run: () -> ActionResult): ActionResult = run().also {
        journal.note(Noted.BY_ITSELF) { mapOf("kind" to "automation", "run" to context.runKey, "action" to action.command, "with" to action.parameters, "result" to it) }
    }

    private suspend fun own(action: ActionSpec): ActionResult? = when (action.command) {
        PLAY_MUSIC -> music(MediaKey.PLAY)
        PAUSE_MUSIC -> music(MediaKey.PAUSE)
        NAVIGATE -> {
            val place = action.parameters["place"].orEmpty()
            when (val outcome = ports.navigate(place)) {
                null -> ActionResult.Failed(say(R.string.action_no_place))
                is NavOutcome.Failed -> ActionResult.Failed(outcome.reason)
                is NavOutcome.Waiting -> ActionResult.Partial(say(R.string.action_route_waits, outcome.place))
                is NavOutcome.Opened -> {
                    val window = outcome.inWindow
                    if (outcome.placeOnly) ActionResult.Partial(
                        say(if (window) R.string.action_place_shown else R.string.places_opened_place_only, outcome.app, outcome.place),
                    ) else ActionResult.Done(say(if (window) R.string.action_route_opened else R.string.places_opened, outcome.app, outcome.place))
                }
            }
        }

        else -> null
    }

    private suspend fun music(key: MediaKey): ActionResult = when (val r = ports.music(key, musicCame)) {
        null -> ActionResult.Partial(say(R.string.action_music_waits))
        MediaKeyResult.Sent -> ActionResult.Done()
        // Nothing to pause is what the rule wanted.
        MediaKeyResult.NothingPlaying ->
            if (key == MediaKey.PAUSE) ActionResult.Done() else ActionResult.Failed(say(R.string.action_music_nothing))

        MediaKeyResult.NeedsAccess -> ActionResult.Failed(say(R.string.action_music_access))
        MediaKeyResult.Silent -> ActionResult.Failed(say(R.string.music_silent))
        is MediaKeyResult.Declined -> ActionResult.Failed(say(R.string.car_key_media_declined, r.app))
    }

    override fun check(action: ActionSpec): ActionCheck = when (action.command) {
        PLAY_MUSIC, PAUSE_MUSIC -> when {
            ports.musicAllowed() == false -> ActionCheck.Refused(say(R.string.action_music_access))
            action.command == PLAY_MUSIC -> ActionCheck.Note(say(R.string.action_music_last_app))
            else -> ActionCheck.Fine
        }

        NAVIGATE -> when {
            action.parameters["place"].isNullOrBlank() -> ActionCheck.Refused(say(R.string.action_no_place))
            ports.canNavigate() == false -> ActionCheck.Refused(say(R.string.places_no_app))
            else -> ActionCheck.Fine
        }

        else -> layout.check(action)
    }

    override fun describe(action: ActionSpec): String = when (action.command) {
        PLAY_MUSIC -> say(R.string.action_play)
        PAUSE_MUSIC -> say(R.string.action_pause)
        NAVIGATE -> action.parameters["place"]?.let { say(R.string.action_navigate, it) } ?: say(R.string.action_navigate_unset)
        else -> layout.describe(action)
    }

    companion object {
        const val PLAY_MUSIC = "play_music"
        const val PAUSE_MUSIC = "pause_music"
        const val NAVIGATE = "navigate"
    }
}
