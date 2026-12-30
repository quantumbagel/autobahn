// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Units

/** Where the rule in the editor came from. */
enum class DraftOrigin { NEW, EDIT, COPY, ASSISTANT }

/** What the editor offers to do with the draft, named for what then holds. [turnsOn]: it approves the preview, or resumes it. */
enum class EditorAction(val turnsOn: Boolean) {
    /** Approve the preview and start watching for its trigger. */
    APPROVE(true),

    /** The rule is on: approve the preview in place of what was approved before. */
    APPROVE_CHANGES(true),

    /** Approved as it stands and paused: watch for its trigger again. */
    RESUME(true),

    /** Nothing that was approved changed (its name): it stays on, or paused. */
    SAVE(false),

    /** It is off, and stays off. */
    SAVE_OFF(false),

    /** The rule is on, and what was approved changed: without a new approval it is off. */
    SAVE_AND_TURN_OFF(false),
}

/**
 * The automation editor's state. It lives in the host, not in the page, so a rotation, Back or a glance at another app
 * loses nothing.
 */
data class EditorUi(
    val draft: RuleDraft,
    val origin: DraftOrigin,
    /** The rule exactly as it would be saved and approved, in the person's units; null while a part is missing. */
    val preview: RulePreview? = null,
    /** The name used when none is typed, made of what the rule does. */
    val suggestedName: String = "",
    /** The draft as it was opened, to tell whether there is anything to lose. */
    val opened: RuleDraft = draft,
    /** What the stored rule this changes is now, or null for one that is not stored. [preview] has the draft's own state. */
    val stored: ApprovalState? = null,
) {
    val changed: Boolean get() = draft != opened || origin == DraftOrigin.ASSISTANT || origin == DraftOrigin.COPY

    /** Complete, and nothing in it is refused here. */
    val ready: Boolean get() = preview?.problems?.isEmpty() == true

    /** What can be done with the draft, the main one first; none for a rule that is on and was not changed. */
    val actions: List<EditorAction>
        get() = when (stored) {
            null -> listOf(EditorAction.APPROVE, EditorAction.SAVE_OFF)
            ApprovalState.UNAPPROVED -> listOfNotNull(EditorAction.APPROVE, EditorAction.SAVE_OFF.takeIf { changed })
            ApprovalState.PAUSED ->
                if (preview?.state == ApprovalState.PAUSED) listOfNotNull(EditorAction.RESUME, EditorAction.SAVE.takeIf { changed })
                else listOf(EditorAction.APPROVE, EditorAction.SAVE_OFF)

            ApprovalState.APPROVED -> when {
                !changed -> emptyList()
                preview?.state == ApprovalState.APPROVED -> listOf(EditorAction.SAVE)
                else -> listOf(EditorAction.APPROVE_CHANGES, EditorAction.SAVE_AND_TURN_OFF)
            }
        }

    fun can(action: EditorAction): Boolean = if (action.turnsOn) ready else preview != null
}

/**
 * The automation editor over `:vehicle`'s [AutomationEngine]: turns a rule into a [RuleDraft] and back, shows what it
 * would do, and saves it. Approval is the engine's own, for the fingerprint of the preview on screen. Call from the
 * engine's thread.
 */
class AutomationEditor(
    private val engine: AutomationEngine,
    private val registry: SignalRegistry,
    private val executor: ActionExecutor,
    private val units: () -> Units,
) {
    fun start(template: RuleDraft): EditorUi = shown(EditorUi(template.copy(ruleId = null), DraftOrigin.NEW))

    fun edit(id: String): EditorUi? =
        engine.rule(id)?.let { shown(EditorUi(RuleDraft.of(it, registry), DraftOrigin.EDIT)) }

    /** A copy to change: [name] is its name, and saving it leaves the original as it is. */
    fun duplicate(id: String, name: (String) -> String): EditorUi? = engine.rule(id)?.let {
        shown(EditorUi(RuleDraft.of(it, registry).copy(ruleId = null, name = name(it.name)), DraftOrigin.COPY))
    }

    /** A rule the assistant wrote and nobody has stored, or its change of one that is. */
    fun proposed(rule: AutomationRule): EditorUi =
        shown(EditorUi(RuleDraft.of(rule, registry).copy(ruleId = rule.id.takeIf { engine.rule(it) != null }), DraftOrigin.ASSISTANT))

    fun change(ui: EditorUi, draft: RuleDraft): EditorUi = shown(ui.copy(draft = draft.copy(ruleId = ui.draft.ruleId)))

    /**
     * [ui] over the rules as they are now: its rule may have been paused or approved since. One whose rule is gone would be
     * a new rule; without changes there is nothing left of it.
     */
    fun refreshed(ui: EditorUi): EditorUi? {
        val id = ui.draft.ruleId
        if (id == null || engine.rule(id) != null) return shown(ui)
        return if (ui.changed) shown(ui.copy(draft = ui.draft.copy(ruleId = null))) else null
    }

    /** What [save] came to: the editor to keep open (null when it is done) and what to tell the person. */
    data class Saved(val editor: EditorUi?, val change: PageChange)

    /**
     * Stores the draft and, with [turnOn], approves it for [fingerprint], the preview the person has in front of them, and
     * resumes it if it was paused. A rule that could be stored but not approved stays open as the stored rule, so a second try does not make a copy.
     */
    fun save(ui: EditorUi, fingerprint: String, turnOn: Boolean): Saved {
        val rule = rule(ui) ?: return Saved(ui, PageChange.Refused(INCOMPLETE))
        if (rule.fingerprint != fingerprint) return Saved(shown(ui), PageChange.Refused(STALE))
        if (turnOn && !ui.ready) return Saved(shown(ui), PageChange.Refused(ui.preview?.problems.orEmpty().joinToString(" ")))
        val stored = if (ui.draft.ruleId == null) engine.propose(rule) else engine.edit(
            rule.id, RuleEdit(rule.name, rule.trigger, rule.conditions, rule.actions, rule.limits),
        )
        // A change that makes the rules stricter may hold without being saved; the page says that and offers Retry.
        val inEffect = stored is RuleChange.Changed || (stored is RuleChange.NotSaved && stored.inEffect)
        if (!inEffect) return Saved(ui, AutomationsModel.outcome(stored, AutomationIntent.SaveDraft(fingerprint, turnOn)))
        val kept = shown(ui.copy(draft = ui.draft.copy(ruleId = rule.id), opened = ui.draft.copy(ruleId = rule.id), origin = DraftOrigin.EDIT))
        if (stored !is RuleChange.Changed) {
            return Saved(kept, AutomationsModel.outcome(stored, AutomationIntent.SaveDraft(fingerprint, turnOn)))
        }
        if (!turnOn) return Saved(null, PageChange.Done)
        val approved = AutomationsModel.turnOn(engine, rule.id, fingerprint, AutomationIntent.SaveDraft(fingerprint, turnOn = true))
        return Saved(kept.takeIf { approved != PageChange.Done }, approved)
    }

    private fun shown(ui: EditorUi): EditorUi {
        val named = ui.copy(
            suggestedName = suggestion(ui.draft), stored = ui.draft.ruleId?.let(engine::rule)?.let { AutomationsModel.stateOf(it) },
        )
        return named.copy(preview = rule(named)?.let { units().say(engine.preview(it)) })
    }

    /** The draft as a rule. It has the stored rule's approval and pause, and an approval holds only for what it was given for. */
    private fun rule(ui: EditorUi): AutomationRule? {
        val name = ui.draft.name.ifBlank { ui.suggestedName }
        val id = ui.draft.ruleId ?: RuleDraft.newId(name, engine.rules().mapTo(HashSet()) { it.id })
        val stored = ui.draft.ruleId?.let(engine::rule)
        return ui.draft.rule(id, ui.suggestedName)?.copy(approval = stored?.approval, paused = stored?.paused == true)
    }

    /** "Open Music when you park": the first action and the trigger, in their own words. */
    private fun suggestion(draft: RuleDraft): String {
        val trigger = draft.trigger?.let { units().say(RulePreviewer.describeTrigger(it, registry)) } ?: return ""
        // A name says what it does; where is in the preview.
        val action = draft.actions.firstOrNull()
            ?.let { executor.describe(it.copy(parameters = it.parameters - DisplayActionExecutor.DISPLAY)) }
            ?.substringBefore(" in a new window") ?: return ""
        return "$action ${trigger.replaceFirstChar { it.lowercase() }}".replaceFirstChar { it.uppercase() }
    }

    private companion object {
        const val INCOMPLETE = "First, choose when it runs and what it does."
        const val STALE = "This automation changed while it was being saved. Check it again."
    }
}
