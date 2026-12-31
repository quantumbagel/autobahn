// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bridge

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * Runs automation actions by editing the screen through the one [dev.quantumbagel.autobahn.core.edit.ScreenEditor].
 *
 * - `open_app` (`package`, optional `label`): goes to the app as a tap on it does ([DashboardHost.going]) unless it is already on
 *   screen: to the set that has it, or into a window beside the others, also when the set is full. When [capability], the edit
 *   pipeline's own check, says that the app can't be shown (App windows is off), nothing is changed and its reason is the result.
 * - `switch_screen` (`name`): switches to a saved screen.
 *
 * **Never blocks the automation ticker on an outcome wait.** The host's [DashboardHost.outcomes] watcher is started on
 * the caller's dispatcher but detached from the call: what it decides at once (Autobahn's own tiles, failures reported
 * in the same call) is used; anything still pending is reported honestly as "requested, not yet observed", and the
 * watcher keeps waiting on its own so the editor still records the pane's real outcome (and Home offers Retry or
 * Restore).
 *
 * Results: [ActionResult.Partial] when the edit was saved and the appearance of a pane it requested is not yet observed;
 * [ActionResult.Done] when the edit was saved and nothing is outstanding (a pane that appeared, a screen switch) or the app is already on screen;
 * [ActionResult.Failed] when it was rejected or a pane failed to appear.
 *
 * The request id is the action's [ActionPosition.requestId] (`ruleId/sessionId#edge/index`): unique per action of a
 * firing, so a rule that uses the same command twice makes two edits, and a firing that is somehow executed twice still
 * edits once.
 */
class ScreenEditorActionExecutor(private val capability: CapabilityCheck, private val host: () -> DashboardHost) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
        val h = host()
        val editor = h.editor
        // The app the edit puts on screen: in a new window, or in its own in another set.
        var app: PaneContent.App? = null
        val op = when (action.command) {
            OPEN_APP -> {
                val pkg = action.parameters["package"] ?: return ActionResult.Failed("No app was named.")
                val added = PaneContent.App(pkg, action.parameters["label"])
                (capability.check(added) as? CapabilityVerdict.Unsupported)?.let { return ActionResult.Failed(it.reason) }
                if (editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == pkg }) {
                    return ActionResult.Done("${shown(added)} is already on your layout.")
                }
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
            is EditResult.Committed -> when (val outcome = observe(h, r)) {
                is EditOutcome.PaneFailed -> ActionResult.Failed(
                    "${shown(app)} didn't appear. " + outcome.failures.joinToString(" ") { sentenceOf(it.reason) },
                )

                is EditOutcome.Pending -> ActionResult.Partial("${shown(app)} was requested but hasn't appeared yet.")

                else -> ActionResult.Done(
                    if (op is EditOp.VisitSet) "${shown(app)} was open in another set, which is on screen now." else "Layout changed.",
                )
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
        OPEN_APP -> action.parameters["package"]?.takeIf { it.isNotBlank() }?.let { pkg ->
            when (val shows = capability.check(PaneContent.App(pkg, action.parameters["label"]))) {
                CapabilityVerdict.Supported -> ActionCheck.Fine
                // App windows has to be on when the rule runs, not when it is approved.
                is CapabilityVerdict.Unsupported -> if (shows.passing) ActionCheck.Note(shows.reason) else ActionCheck.Refused(shows.reason)
            }
        } ?: ActionCheck.Refused("Choose an app to open.")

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

    /** The app by its name when the rule has one; never the package id when a name exists. */
    private fun shown(app: PaneContent.App?): String = app?.let { it.label ?: it.packageName } ?: "The window"

    companion object {
        const val OPEN_APP: String = "open_app"
        const val SWITCH_SCREEN: String = "switch_screen"
    }
}
