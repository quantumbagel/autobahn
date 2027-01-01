// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer
import dev.quantumbagel.autobahn.vehicle.automation.RuleReadings
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Units

/**
 * Something to know about one part of a draft: [part] is its field as in [dev.quantumbagel.autobahn.vehicle.automation.RuleProblem]
 * ("actions[0]"). With one that [blocks] the draft can't be saved.
 */
data class PartHint(val part: String, val text: String, val blocks: Boolean)

/**
 * The automation editor's state. It lives in the host, not in the page, so a rotation, Back or a glance at another app
 * loses nothing.
 */
data class EditorUi(
    val draft: RuleDraft,
    /** The rule exactly as it would be saved, in the person's units; null while a part is missing. */
    val preview: RulePreview? = null,
    /** The name used when none is typed, made of what the rule does. */
    val suggestedName: String = "",
    /** The draft as it was opened, to tell whether there is anything to lose. */
    val opened: RuleDraft = draft,
    /** What is wrong with its parts, or worth knowing about them. */
    val hints: List<PartHint> = emptyList(),
) {
    val changed: Boolean get() = draft != opened

    /** Complete, and nothing in it is refused here: it can be saved, and is on then. */
    val ready: Boolean get() = preview?.problems?.isEmpty() == true

    fun hints(part: String): List<PartHint> = hints.filter { it.part == part || it.part.startsWith("$part.") }
}

/**
 * The automation editor over `:vehicle`'s [AutomationEngine]: turns a rule into a [RuleDraft] and back, shows what it
 * would do, and saves it. Whoever saves what they just made wants it, so Save is the engine's approval as well, for the
 * fingerprint of exactly what is on screen. Call from the engine's thread.
 */
class AutomationEditor(
    private val engine: AutomationEngine,
    private val registry: SignalRegistry,
    private val executor: ActionExecutor,
    private val units: () -> Units,
) {
    fun start(template: RuleDraft): EditorUi = shown(EditorUi(template.copy(ruleId = null)))

    fun edit(id: String): EditorUi? = engine.rule(id)?.let { shown(EditorUi(RuleDraft.of(it))) }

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
     * Stores the draft and turns it on, for [fingerprint], the draft the person has in front of them. A rule that could be
     * stored but not turned on stays open as the stored rule, so a second try does not make a copy.
     */
    fun save(ui: EditorUi, fingerprint: String): Saved {
        val rule = rule(ui) ?: return Saved(ui, PageChange.Refused(INCOMPLETE))
        if (rule.fingerprint != fingerprint) return Saved(shown(ui), PageChange.Refused(STALE))
        if (!ui.ready) return Saved(shown(ui), PageChange.Refused(ui.preview?.problems.orEmpty().joinToString(" ")))
        val again = AutomationIntent.SaveDraft(fingerprint)
        val stored = if (ui.draft.ruleId == null) engine.propose(rule) else engine.edit(
            rule.id, RuleEdit(rule.name, rule.trigger, rule.conditions, rule.actions, rule.once),
        )
        // A change that makes the rules stricter may hold without being saved; the page says that and offers Retry.
        val inEffect = stored is RuleChange.Changed || (stored is RuleChange.NotSaved && stored.inEffect)
        if (!inEffect) return Saved(ui, AutomationsModel.outcome(stored, again))
        val kept = shown(ui.copy(draft = ui.draft.copy(ruleId = rule.id), opened = ui.draft.copy(ruleId = rule.id)))
        if (stored !is RuleChange.Changed) return Saved(kept, AutomationsModel.outcome(stored, again))
        val on = AutomationsModel.turnOn(engine, rule.id, fingerprint, again)
        return Saved(kept.takeIf { on != PageChange.Done }, on)
    }

    private fun shown(ui: EditorUi): EditorUi {
        val named = ui.copy(suggestedName = suggestion(ui.draft))
        val rule = rule(named)
        return named.copy(preview = rule?.let { units().say(engine.preview(it)) }, hints = hints(ui.draft, rule))
    }

    /** What an action or a reading needs is said as soon as it was chosen, also while the [rule] still lacks something. */
    private fun hints(draft: RuleDraft, rule: AutomationRule?): List<PartHint> {
        val checks = listOf("trigger" to (draft.trigger as? Trigger.SignalCrossed)?.signal, "trigger" to (draft.trigger as? Trigger.SignalSwitched)?.signal) +
                draft.conditions.mapIndexed { i, condition -> "conditions[$i]" to (condition as? Condition.Level)?.signal }
        return rule?.let { RuleValidator.validate(it, registry) }.orEmpty().map { PartHint(it.field, it.message, blocks = true) } +
                checks.mapNotNull { (part, signal) -> signal?.let(RuleReadings::idOf)?.let { hint(part, engine.check(it)) } } +
                draft.actions.mapIndexedNotNull { i, action -> hint("actions[$i]", executor.check(action)) }
    }

    private fun hint(part: String, check: ActionCheck): PartHint? = when (check) {
        ActionCheck.Fine -> null
        is ActionCheck.Note -> PartHint(part, check.what, blocks = false)
        is ActionCheck.Refused -> PartHint(part, check.why, blocks = true)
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
        val action = draft.actions.firstOrNull()?.let(executor::describe)?.substringBefore(" in a new window") ?: return ""
        return "$action ${trigger.replaceFirstChar { it.lowercase() }}".replaceFirstChar { it.uppercase() }
    }

    private companion object {
        const val INCOMPLETE = "First, choose when it runs and what it does."
        const val STALE = "This automation changed while it was being saved. Check it again."
    }
}
