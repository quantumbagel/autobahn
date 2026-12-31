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
 *   screen: to the set that has it, or into a window beside the others, also when the set is full (`mode` is for an app that isn't open).
 * - `switch_screen` (`name`): switches to a saved screen.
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
 * The request id is the action's [ActionPosition.requestId] (`ruleId/sessionId#edge/index`): unique per action of a
 * firing, so a rule that uses the same command twice makes two edits, and a firing that is somehow executed twice still
 * edits once.
 */
class ScreenEditorActionExecutor(private val host: () -> DashboardHost) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
        val h = host()
        val editor = h.editor
        // The app the edit puts on screen: in a new window, or in its own in another set.
        var app: PaneContent.App? = null
        val op = when (action.command) {
            OPEN_APP -> {
                val pkg = action.parameters["package"] ?: return ActionResult.Failed("No app was named.")
                val window = editor.live.layout.panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }
                if (window != null) {
                    return ActionResult.Done("${name(action, pkg)} is already on your layout as ${withArticle(window.content.presentation.words)}.")
                }
                val mode = action.parameters["mode"]?.let { m ->
                    HostingMode.entries.firstOrNull { it.name.equals(m, ignoreCase = true) }
                } ?: HostingMode.SHORTCUT
                val added = PaneContent.App(pkg, mode, action.parameters["label"])
                val going = checkNotNull(h.going(added)) { "it is not on screen" }
                app = editor.live.openPanes.map { it.content }.filterIsInstance<PaneContent.App>().firstOrNull { it.packageName == pkg } ?: added
                going.op
            }

            SWITCH_SCREEN -> EditOp.SwitchTo(
                action.parameters["name"] ?: return ActionResult.Failed("No layout was named.")
            )

            else -> return ActionResult.Failed("That action isn't supported.")
        }
        return when (val r = editor.submit(EditRequest(position.requestId, EditSource.AUTOMATION, editor.live.revision, op))) {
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

                    else -> if (op is EditOp.VisitSet) {
                        ActionResult.Done("${shown(app)} was open in another set, which is on screen now.")
                    } else if (shortcut) {
                        ActionResult.Partial(
                            "${shown(app)} was placed as a shortcut because App windows is off or unavailable.",
                        )
                    } else {
                        ActionResult.Done("Layout changed.")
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

        else -> ActionCheck.Refused("That action isn't supported here.")
    }

    override fun describe(action: ActionSpec): String = when (action.command) {
        OPEN_APP -> "open ${action.parameters["label"] ?: action.parameters["package"] ?: "an app"} in a new window"
        SWITCH_SCREEN -> action.parameters["name"]?.let { "switch to the saved layout \"$it\"" } ?: "switch layout"
        else -> super.describe(action)
    }

    /** The app by its name when the rule has one, else a plain stand-in; never the package id when a name exists. */
    private fun name(action: ActionSpec, pkg: String): String = action.parameters["label"] ?: pkg

    private fun shown(app: PaneContent.App?): String = app?.let { it.label ?: it.packageName } ?: "The window"

    private fun withArticle(words: String): String = (if (words.first() in "aeiou") "an " else "a ") + words

    companion object {
        const val OPEN_APP: String = "open_app"
        const val SWITCH_SCREEN: String = "switch_screen"
    }
}
