// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bridge

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.edit.DriveState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ParkGate
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * `:core` and `:vehicle` do not depend on each other. These adapters connect them without re-implementing either: the
 * edit pipeline's [ParkGate] reads `:vehicle`'s decision, re-evaluated on every check.
 */
object VehicleBridge {
    fun driveState(decision: DrivingDecision): DriveState = when (decision) {
        is DrivingDecision.VerifiedPark -> DriveState.PARKED_VERIFIED
        DrivingDecision.OffTrip -> DriveState.OFF_TRIP
        is DrivingDecision.Driving -> DriveState.MOVING
        is DrivingDecision.Unknown -> DriveState.UNKNOWN
    }

    /** `:core`'s conservative driving check, fed by [monitor] (looked up on every check, so it can be replaced). */
    fun parkGate(monitor: () -> DrivingMonitor): ParkGate = ParkGate { driveState(monitor().recheck().decision) }
}

/**
 * Runs automation actions by editing the screen through the one [dev.quantumbagel.autobahn.core.edit.ScreenEditor].
 *
 * - `open_app` (`package`, optional `label`, `mode`): goes to the app as a tap on it does ([DashboardHost.going]) unless it is already on
 *   screen: to the set that has it, or into a window beside the others, also when the set is full. A window that an earlier version
 *   minimized is restored as it is (`mode` is for an app that isn't open).
 * - `switch_screen` (`name`): switches to a saved screen.
 * - `previous_screen`: switches back to the saved screen shown before this one ([previousScreen]).
 * - `full_screen` (`package`, optional `label`): shows that app's window alone; `exit_full_screen` puts it back.
 * - `set_theme` (`mode`: `day`, `night`, `auto` or `high_contrast`): only the mode, the rest of the look stays. With
 *   [setMode] it is that of this display alone.
 *
 * **Never blocks the automation ticker on an outcome wait.** The host's [DashboardHost.outcomes] watcher is started on
 * the caller's dispatcher but detached from the call: what it decides at once (Autobahn's own tiles, failures reported
 * in the same call) is used; anything still pending is reported honestly as "requested, not yet observed", and the
 * watcher keeps waiting on its own so the editor still records the pane's real outcome (and Home offers Retry or
 * Restore). A shortcut pane (any app pane that is not [HostingMode.EMBEDDED]) is Autobahn's own drawing with no host
 * to report it: it is reported as appeared at once and the result says it was placed as a shortcut, not running.
 *
 * Results: [ActionResult.Partial] when the edit was saved but the action is only carried out in a reduced form (a
 * shortcut pane, or a pane requested whose appearance is not yet observed); [ActionResult.Done] when the edit was
 * saved and nothing is outstanding (a pane that appeared, a screen switch) or the app is already on screen;
 * [ActionResult.Failed] when it was rejected or a pane failed to appear.
 *
 * The request id is the action's [ActionPosition.requestId] (`ruleId/sessionId#edge/index`), which the engine passes to
 * the three-argument [execute]: unique per action of a firing, so a rule that uses the same command twice makes two
 * edits, and a firing that is somehow executed twice still edits once. The two-argument [execute], for a caller that has
 * no position, keeps the older id (run key and command).
 */
class ScreenEditorActionExecutor(
    /** The saved screen shown before the current one, or null when there was none yet. */
    private val previousScreen: () -> String? = { null },
    /** Changes day or night where the look is shared by displays: null when it is so now. Null: an edit like the others. */
    private val setMode: ((mode: ThemeMode, requestId: String) -> EditResult.Rejected?)? = null,
    private val host: () -> DashboardHost,
) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult =
        run(action, "auto:${context.runKey}:${action.command}")

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult =
        run(action, position.requestId)

    private suspend fun run(action: ActionSpec, requestId: String): ActionResult {
        val h = host()
        val editor = h.editor
        // The app the edit puts on screen: in a new window, in its own in another set, or in the minimized one it restores.
        var app: PaneContent.App? = null
        val op = when (action.command) {
            OPEN_APP -> {
                val pkg = action.parameters["package"] ?: return ActionResult.Failed("No app was named.")
                val layout = editor.live.layout
                val window = layout.panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }
                if (window != null && !layout.isMinimized(window.id)) {
                    return ActionResult.Done("${name(action, pkg)} is already on your layout as ${withArticle(window.content.presentation.words)}.")
                }
                if (window != null) {
                    app = window.content as PaneContent.App
                    EditOp.RestorePane(window.id)
                } else {
                    val mode = action.parameters["mode"]?.let { m ->
                        HostingMode.entries.firstOrNull { it.name.equals(m, ignoreCase = true) }
                    } ?: HostingMode.SHORTCUT
                    val added = PaneContent.App(pkg, mode, action.parameters["label"])
                    val going = checkNotNull(h.going(added)) { "it is not on screen" }
                    app = editor.live.openPanes.map { it.content }.filterIsInstance<PaneContent.App>().firstOrNull { it.packageName == pkg } ?: added
                    going.op
                }
            }

            SWITCH_SCREEN -> EditOp.SwitchTo(
                action.parameters["name"] ?: return ActionResult.Failed("No layout was named.")
            )

            PREVIOUS_SCREEN -> EditOp.SwitchTo(
                previousScreen() ?: return ActionResult.Failed("There was no other layout before this one."),
            )

            FULL_SCREEN -> {
                val pkg = action.parameters["package"] ?: return ActionResult.Failed("No app was named.")
                val window = editor.live.layout.panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }
                    ?: return ActionResult.Failed("${name(action, pkg)} isn't on your layout.")
                if (editor.live.fullscreen == window.id) return ActionResult.Done("It was full screen already.")
                EditOp.Fullscreen(window.id)
            }

            EXIT_FULL_SCREEN ->
                if (editor.live.fullscreen == null) return ActionResult.Done("Nothing was full screen.") else EditOp.ExitFullscreen

            SET_THEME -> {
                val mode = themeMode(action) ?: return ActionResult.Failed("No theme was named.")
                if (editor.live.theme.mode == mode) return ActionResult.Done("It had that theme already.")
                if (setMode != null) {
                    return setMode(mode, requestId)?.let { ActionResult.Failed(sentenceOf(it.reason)) } ?: ActionResult.Done("Theme changed.")
                }
                EditOp.SetTheme(editor.live.theme.copy(mode = mode))
            }

            else -> return ActionResult.Failed("That action isn't supported.")
        }
        return when (val r = editor.submit(EditRequest(requestId, EditSource.AUTOMATION, editor.live.revision, op))) {
            is EditResult.Committed -> {
                val shortcut = app != null && app.mode != HostingMode.EMBEDDED
                if (shortcut) {
                    r.affectedPanes.filter { (editor.live.layout.content(it) as? PaneContent.App)?.mode != HostingMode.EMBEDDED }
                        .forEach { editor.report(r.requestId, it, PaneObservation.Appeared) }
                }
                when (val outcome = observe(h, r)) {
                    is EditOutcome.PaneFailed -> ActionResult.Failed(
                        "${shown(app)} didn't appear. " + outcome.failures.joinToString(" ") { sentenceOf(it.reason) },
                    )

                    is EditOutcome.Pending -> ActionResult.Partial(
                        "${shown(app)} was requested but hasn't appeared yet.",
                    )

                    else -> if (shortcut && op is EditOp.RestorePane) {
                        ActionResult.Partial("${shown(app)} is back on your layout as ${withArticle(app.presentation.words)}.")
                    } else if (op is EditOp.VisitSet) {
                        ActionResult.Done("${shown(app)} was open in another set, which is on screen now.")
                    } else if (shortcut) {
                        ActionResult.Partial(
                            "${shown(app)} was placed as a shortcut because App windows is off or unavailable.",
                        )
                    } else {
                        ActionResult.Done(if (op is EditOp.SetTheme) "Theme changed." else "Layout changed.")
                    }
                }
            }

            is EditResult.Rejected -> ActionResult.Failed(sentenceOf(r.reason))
        }
    }

    /**
     * Runs the host's outcome watcher detached from this call (on the same dispatcher, so the editor stays confined) and
     * returns what is known without waiting: its result if it finished at once, else the editor's current outcome.
     */
    private suspend fun observe(h: DashboardHost, r: EditResult.Committed): EditOutcome? {
        if (r.affectedPanes.isEmpty()) return null
        var finished = false
        var seen: EditOutcome? = null
        val detached = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        detached.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                seen = h.outcomes.await(h.editor, r.requestId, r.affectedPanes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The watcher failed; the editor's own record is what remains.
            } finally {
                finished = true
            }
        }
        return if (finished) seen ?: h.editor.outcome(r.requestId) else h.editor.outcome(r.requestId)
    }

    override fun check(action: ActionSpec): ActionCheck = when (action.command) {
        OPEN_APP -> if (action.parameters["package"].isNullOrBlank()) ActionCheck.Refused("Choose an app to open.") else ActionCheck.Fine
        SWITCH_SCREEN -> {
            val name = action.parameters["name"]
            // Before Home has opened its editor nothing can be said about its layouts.
            val saved = runCatching { host().editor.namedScreens }.getOrNull()
            when {
                name.isNullOrBlank() -> ActionCheck.Refused("Choose a layout to switch to.")
                saved != null && saved.none { ScreenNames.same(it, name) } ->
                    ActionCheck.Refused("There's no saved layout called \"$name\".")

                else -> ActionCheck.Fine
            }
        }

        FULL_SCREEN -> {
            val pkg = action.parameters["package"]
            val layout = runCatching { host().editor.live.layout }.getOrNull()
            when {
                pkg.isNullOrBlank() -> ActionCheck.Refused("Choose an app to show full screen.")
                layout != null && layout.panes.none { (it.content as? PaneContent.App)?.packageName == pkg } ->
                    ActionCheck.Note("${name(action, pkg)} has to be on your layout by then.")

                else -> ActionCheck.Fine
            }
        }

        SET_THEME -> if (themeMode(action) == null) ActionCheck.Refused("Choose a theme.") else ActionCheck.Fine
        PREVIOUS_SCREEN, EXIT_FULL_SCREEN -> ActionCheck.Fine
        else -> ActionCheck.Refused("That action isn't supported here.")
    }

    private fun themeMode(action: ActionSpec): ThemeMode? =
        ThemeMode.entries.firstOrNull { it.name.equals(action.parameters["mode"], ignoreCase = true) }

    override fun describe(action: ActionSpec): String = when (action.command) {
        OPEN_APP -> "open ${action.parameters["label"] ?: action.parameters["package"] ?: "an app"} in a new window"
        SWITCH_SCREEN -> action.parameters["name"]?.let { "switch to the saved layout \"$it\"" } ?: "switch layout"
        PREVIOUS_SCREEN -> "go back to the layout before this one"
        FULL_SCREEN -> "show ${action.parameters["label"] ?: action.parameters["package"] ?: "an app"} full screen"
        EXIT_FULL_SCREEN -> "leave full screen"
        SET_THEME -> when (themeMode(action)) {
            ThemeMode.DAY -> "use the day theme"
            ThemeMode.NIGHT -> "use the night theme"
            ThemeMode.AUTO -> "use the theme that follows the light"
            null -> "change the theme"
            else -> "use the high contrast theme"
        }

        else -> super.describe(action)
    }

    /** The app by its name when the rule has one, else a plain stand-in; never the package id when a name exists. */
    private fun name(action: ActionSpec, pkg: String): String = action.parameters["label"] ?: pkg

    private fun shown(app: PaneContent.App?): String = app?.let { it.label ?: it.packageName } ?: "The window"

    private fun withArticle(words: String): String = (if (words.first() in "aeiou") "an " else "a ") + words

    companion object {
        /** What is about the layout or the look of one display, as every command here is. */
        fun onOneDisplay(command: String): Boolean = command in COMMANDS

        const val OPEN_APP: String = "open_app"
        const val SWITCH_SCREEN: String = "switch_screen"
        const val PREVIOUS_SCREEN: String = "previous_screen"
        const val FULL_SCREEN: String = "full_screen"
        const val EXIT_FULL_SCREEN: String = "exit_full_screen"
        const val SET_THEME: String = "set_theme"

        private val COMMANDS = setOf(OPEN_APP, SWITCH_SCREEN, PREVIOUS_SCREEN, FULL_SCREEN, EXIT_FULL_SCREEN, SET_THEME)
    }
}
