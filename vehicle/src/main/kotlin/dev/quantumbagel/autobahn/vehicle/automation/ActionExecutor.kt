// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision

/** What an executor is told about the run an action belongs to. */
data class ActionContext(
    val runKey: RunKey,
    val sessionId: String,
    /** The decision seen immediately before this action. */
    val decision: DrivingDecision,
    val atMs: Long,
    /** Recheck after any wait, including a later playback job. Safe to call from another thread. */
    val current: () -> Boolean = { true },
    /** What the person actually saw or heard, in action order, once the run finished. On the engine's worker. */
    val observed: (List<ActionResult>) -> Unit = {},
    /** The app pins the display before waiting for a newly connected car to open its windows. */
    val onCar: Boolean? = null,
)

/**
 * Where an action sits: which run it belongs to ([runKey]), its [index] in the rule's action list (from 0) and the
 * number of actions in the rule ([count]). The same firing always produces the same positions, so an executor can
 * derive a stable, idempotent request id from [requestId] and a retry or a second execution of the same firing
 * collapses into one effect, even when a rule uses the same command twice.
 */
data class ActionPosition(val runKey: RunKey, val index: Int, val count: Int) {
    init {
        require(count >= 1 && index in 0 until count) { "action $index of $count does not exist" }
    }

    /** `ruleId/sessionId#edge/index`, e.g. `on-park/s1#1/0`: unique per action per firing and stable across restarts. */
    val requestId: String get() = "$runKey/$index"

    val isLast: Boolean get() = index == count - 1
}

/**
 * What an executor reports for one action.
 *
 * [Done] and [Partial] both mean the action was carried out, so both count as a run for the cooldown;
 * only [Partial] says it was carried out in a reduced form. [Failed] stops the rest of the run.
 */
sealed interface ActionResult {
    /** The action did what the rule asked. [detail] is optional extra words for the record. */
    data class Done(val detail: String = "") : ActionResult

    /**
     * The action was carried out, but not in the form the rule asked for, or its effect is not confirmed yet: a place that
     * was only shown on the map, an app whose window has not been observed. [detail] says in plain words what was and was not done; it is shown to the person, so it is required.
     *
     * The engine treats it as having run: the next action still runs, the firing is recorded as
     * [RunStatus.EXECUTED_REDUCED] (when nothing else went wrong), and the cooldown counts it, so the
     * action is never repeated to "finish the job". It is not a failure and does not stop the run.
     */
    data class Partial(val detail: String) : ActionResult

    data class Failed(val reason: String) : ActionResult
}

/** Whether an action can be carried out here, asked before a person approves it. */
sealed interface ActionCheck {
    data object Fine : ActionCheck

    /** It will run, and the person should know [what] about how. */
    data class Note(val what: String) : ActionCheck

    /** It cannot run here because of [why], a sentence that says what to do. A rule with it is not approved. */
    data class Refused(val why: String) : ActionCheck
}

/**
 * Carries out an [ActionSpec]. `:vehicle` defines the contract and never interprets a command; the app (or the
 * assistant tool layer) implements it, for example by opening an app in a pane.
 */
interface ActionExecutor {
    /**
     * Runs [action]. Expected failures are a [ActionResult.Failed], not an exception. Must be safe to cancel. The engine
     * has already checked the rule's conditions; an executor must not assume it may skip its own checks.
     * [ActionPosition.requestId] is the same for the same firing, so use it as the id of what is done.
     */
    suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult

    /** Resolve a newly chosen action to its durable target before preview. Never rebind a stored action. */
    fun bind(action: ActionSpec): ActionSpec = action

    /** Whether [action] can be carried out here as things are now. Asked for the preview and again at approval. */
    fun check(action: ActionSpec): ActionCheck = ActionCheck.Fine

    /** A short sentence for previews. The default just prints the command and its parameters. */
    fun describe(action: ActionSpec): String = ActionDescriber.describe(action)
}
