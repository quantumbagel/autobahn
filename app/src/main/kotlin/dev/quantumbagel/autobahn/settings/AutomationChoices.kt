// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.drive.ReadingSupport
import dev.quantumbagel.autobahn.talk.AutomationActions
import dev.quantumbagel.autobahn.talk.DisplayActionExecutor
import dev.quantumbagel.autobahn.talk.EditorAction
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.DraftCondition
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind

/** What can start an automation, as the editor offers it. */
enum class TriggerChoice(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    PARKED(R.string.when_parked, R.drawable.ic_car),
    DRIVING(R.string.when_driving, R.drawable.ic_speed),
    READING(R.string.when_reading, R.drawable.ic_counter),
    SWITCHED(R.string.when_switched, R.drawable.ic_swap),
    CONNECTED(R.string.when_connected, R.drawable.ic_cable),
    DISCONNECTED(R.string.when_disconnected, R.drawable.ic_cable),
    TIME(R.string.when_time, R.drawable.ic_clock),
    DARK(R.string.when_dark, R.drawable.ic_appearance),
    LIGHT(R.string.when_light, R.drawable.ic_appearance),
    ;

    /** The trigger this choice begins with; the editor then offers its details. */
    fun start(): Trigger = when (this) {
        PARKED -> Trigger.BecameParked()
        DRIVING -> Trigger.StartedDriving()
        READING -> Trigger.SignalCrossed(Signals.SPEED.value, Trigger.Direction.ABOVE, Double.NaN)
        SWITCHED -> Trigger.SignalSwitched(Signals.FUEL_LOW.value, on = true)
        CONNECTED -> Trigger.CarConnected
        DISCONNECTED -> Trigger.CarDisconnected
        TIME -> Trigger.TimeOfDay(8 * 60)
        DARK -> Trigger.LightChanged(dark = true)
        LIGHT -> Trigger.LightChanged(dark = false)
    }

    companion object {
        fun of(trigger: Trigger): TriggerChoice = when (trigger) {
            is Trigger.BecameParked -> PARKED
            is Trigger.StartedDriving -> DRIVING
            is Trigger.SignalCrossed -> READING
            is Trigger.SignalSwitched -> SWITCHED
            Trigger.CarConnected -> CONNECTED
            Trigger.CarDisconnected -> DISCONNECTED
            is Trigger.TimeOfDay -> TIME
            is Trigger.LightChanged -> if (trigger.dark) DARK else LIGHT
        }
    }
}

/** What an automation can do, as the editor offers it. */
enum class ActionChoice(val command: String, @param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    OPEN_APP(ScreenEditorActionExecutor.OPEN_APP, R.string.do_open_app, R.drawable.ic_apps),
    SWITCH_LAYOUT(ScreenEditorActionExecutor.SWITCH_SCREEN, R.string.do_switch_layout, R.drawable.ic_layout),
    PREVIOUS_LAYOUT(ScreenEditorActionExecutor.PREVIOUS_SCREEN, R.string.do_previous_layout, R.drawable.ic_undo),
    FULL_SCREEN(ScreenEditorActionExecutor.FULL_SCREEN, R.string.do_full_screen, R.drawable.ic_fullscreen),
    LEAVE_FULL_SCREEN(ScreenEditorActionExecutor.EXIT_FULL_SCREEN, R.string.do_leave_full_screen, R.drawable.ic_fullscreen_exit),
    THEME(ScreenEditorActionExecutor.SET_THEME, R.string.do_theme, R.drawable.ic_appearance),
    PLAY(AutomationActions.PLAY_MUSIC, R.string.do_play, R.drawable.ic_play),
    PAUSE(AutomationActions.PAUSE_MUSIC, R.string.do_pause, R.drawable.ic_pause),
    NAVIGATE(AutomationActions.NAVIGATE, R.string.do_navigate, R.drawable.ic_navigation),
    NOTICE(AutomationActions.SHOW_NOTICE, R.string.do_notice, R.drawable.ic_alerts),
    ;

    /** The action with nothing chosen yet, which the preview says. It runs whatever the car does. */
    fun start(): ActionSpec = ActionSpec(
        command, if (this == THEME) mapOf("mode" to THEMES.first()) else emptyMap(), Allowance.ANY_STATE,
    )

    companion object {
        /** The theme action's modes, in the order of the editor's steps: day, night, automatic, high contrast. */
        val THEMES: List<String> = listOf("day", "night", "auto", "high_contrast")

        /** Null for a command this build has no controls for: it stays in the rule, by its description. */
        fun of(action: ActionSpec): ActionChoice? = entries.firstOrNull { it.command == action.command }
    }
}

/** A starting point: everything filled in but what only the person knows. */
class RuleTemplate(@param:StringRes val title: Int, @param:DrawableRes val icon: Int, val draft: RuleDraft)

object AutomationChoices {
    /** A rule's state in a word. */
    @StringRes
    fun stateLabel(state: ApprovalState): Int = when (state) {
        ApprovalState.UNAPPROVED -> R.string.automations_unapproved
        ApprovalState.APPROVED -> R.string.automations_approved
        ApprovalState.PAUSED -> R.string.automations_paused
    }

    @StringRes
    fun actionLabel(action: EditorAction): Int = when (action) {
        EditorAction.APPROVE -> R.string.automations_approve
        EditorAction.APPROVE_CHANGES -> R.string.automation_approve_changes
        EditorAction.RESUME -> R.string.automations_resume
        EditorAction.SAVE -> R.string.automation_save
        EditorAction.SAVE_OFF -> R.string.automation_save_off
        EditorAction.SAVE_AND_TURN_OFF -> R.string.automation_save_turn_off
    }

    /** Whether every action waits for Park, as "Only while parked" says. */
    fun parkOnly(actions: List<ActionSpec>): Boolean =
        actions.isNotEmpty() && actions.all { it.allowance == Allowance.VERIFIED_PARK_ONLY }

    fun anyParkOnly(actions: List<ActionSpec>): Boolean = actions.any { it.allowance == Allowance.VERIFIED_PARK_ONLY }

    /**
     * [actions] with [choice] after them. In a rule that waits for Park the new one waits too; with none left, the rule as
     * it was [opened] says so.
     */
    fun adding(choice: ActionChoice, actions: List<ActionSpec>, opened: List<ActionSpec>): List<ActionSpec> {
        val waits = anyParkOnly(actions.ifEmpty { opened })
        return actions + choice.start().let { if (waits) it.copy(allowance = Allowance.VERIFIED_PARK_ONLY) else it }
    }

    /** Whether "once per trip" means anything: without a car a trip has no end. One that has it can still lose it. */
    fun asksTrip(draft: RuleDraft): Boolean = draft.trigger?.needsCar != false || draft.limits.oncePerTrip

    /** The names a formula can use. One no car can send would only be refused afterwards. */
    fun formulaNames(registry: SignalRegistry): List<String> =
        ExprNames.of(registry).all.filter { registry.byExprName(it)?.id !in ReadingSupport.NEVER }

    /** Where an action about a layout or the theme acts, in the order of the editor's steps. Null: wherever Autobahn is. */
    val displays: List<TalkSurfaceKind?> = listOf(null, TalkSurfaceKind.CAR, TalkSurfaceKind.PHONE)

    /** Whether to ask for it: only where there is a second display, or where the action names one already. */
    fun asksDisplay(action: ActionSpec, usesCar: Boolean): Boolean =
        ScreenEditorActionExecutor.onOneDisplay(action.command) &&
                (usesCar || DisplayActionExecutor.displayOf(action) != null)

    fun on(action: ActionSpec, display: TalkSurfaceKind?): ActionSpec = action.copy(
        parameters = action.parameters - DisplayActionExecutor.DISPLAY + display?.let(DisplayActionExecutor::place).orEmpty(),
    )

    val templates: List<RuleTemplate> = listOf(
        template(R.string.template_park_app, TriggerChoice.PARKED, ActionChoice.OPEN_APP),
        template(R.string.template_drive_layout, TriggerChoice.DRIVING, ActionChoice.SWITCH_LAYOUT),
        RuleTemplate(
            R.string.template_low_fuel, R.drawable.ic_counter,
            RuleDraft(
                trigger = Trigger.SignalCrossed(Signals.FUEL_LEVEL.value, Trigger.Direction.BELOW, 15.0),
                actions = listOf(ActionChoice.OPEN_APP.start()),
            ),
        ),
        RuleTemplate(
            R.string.template_weekday_navigate, R.drawable.ic_clock,
            RuleDraft(
                trigger = Trigger.TimeOfDay(7 * 60 + 30, listOf(1, 2, 3, 4, 5)),
                actions = listOf(ActionChoice.NAVIGATE.start()),
            ),
        ),
        RuleTemplate(
            R.string.template_dark_theme, R.drawable.ic_appearance,
            RuleDraft(
                trigger = Trigger.LightChanged(dark = true),
                actions = listOf(ActionChoice.THEME.start().copy(parameters = mapOf("mode" to "night"))),
            ),
        ),
    )

    private fun template(@StringRes title: Int, trigger: TriggerChoice, action: ActionChoice) =
        RuleTemplate(title, trigger.icon, RuleDraft(trigger = trigger.start(), actions = listOf(action.start())))

    /** Readings with a level to cross. One no car can send is not offered. */
    fun levels(registry: SignalRegistry): List<SignalDescriptor> =
        registry.all.filter { it.kind == ValueKind.NUMBER && it.id !in ReadingSupport.NEVER }

    /** Readings that are on or off. */
    fun switches(registry: SignalRegistry): List<SignalDescriptor> =
        registry.all.filter { it.kind == ValueKind.FLAG && it.id !in ReadingSupport.NEVER }

    /** A condition on [signal] to begin with: a level still to type, or on. */
    fun condition(signal: SignalDescriptor, units: Units): DraftCondition =
        if (signal.kind == ValueKind.FLAG) DraftCondition.Switched(signal.exprName, true)
        else DraftCondition.Level(signal.exprName, above = false, Double.NaN, signal.unit?.let(units.system::reads))

    val parked: DraftCondition = DraftCondition.Switched(RuleWords.PARKED, true)

    /** [amount], a level in [from], as the field shows it: in the person's unit [to], to a tenth. */
    fun shown(amount: Double, from: ExprUnit?, to: ExprUnit?): String {
        if (!amount.isFinite()) return ""
        val there = if (from == null || to == null || from == to) amount else to.fromBase(from.toBase(amount))
        return RuleWords.number(Math.rint(there * 10) / 10)
    }

    /** What was typed as a number, with a decimal comma or point and any script's digits; null for anything else. */
    fun number(text: String): Double? {
        val plain = text.trim().map { c ->
            when {
                c.isDigit() -> Character.digit(c, 10).digitToChar()
                c == ',' || c == '٫' -> '.'
                c == '−' -> '-'
                else -> c
            }
        }.joinToString("")
        return if (PLAIN.matches(plain)) plain.toDouble() else null
    }

    fun own(unit: SignalUnit?): ExprUnit? = unit?.let(ExprNames::exprUnitOf)

    /** The waits between two runs the editor offers, in ms. */
    val waits: List<Long> = listOf(0, 60_000, 600_000, 3_600_000)

    private val PLAIN = Regex("""-?\d{1,7}(\.\d{0,3})?""")
}
