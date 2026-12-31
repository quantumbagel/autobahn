// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.drive.ReadingSupport
import dev.quantumbagel.autobahn.talk.AutomationActions
import dev.quantumbagel.autobahn.talk.EditorAction
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.CarState
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind

/** What can start an automation, as the editor offers it. */
enum class TriggerChoice(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    PARKED(R.string.when_parked, R.drawable.ic_car),
    DRIVING(R.string.when_driving, R.drawable.ic_speed),
    CONNECTED(R.string.when_connected, R.drawable.ic_cable),
    DISCONNECTED(R.string.when_disconnected, R.drawable.ic_cable),
    TIME(R.string.when_time, R.drawable.ic_clock),
    READING(R.string.when_reading, R.drawable.ic_counter),
    SWITCHED(R.string.when_switched, R.drawable.ic_swap),
    ;

    /** The trigger this choice begins with; the editor then offers its details. */
    fun start(): Trigger = when (this) {
        PARKED -> Trigger.BecameParked()
        DRIVING -> Trigger.StartedDriving()
        CONNECTED -> Trigger.CarConnected
        DISCONNECTED -> Trigger.CarDisconnected
        TIME -> Trigger.TimeOfDay(8 * 60)
        READING -> Trigger.SignalCrossed(Signals.SPEED.value, Trigger.Direction.ABOVE, Double.NaN)
        SWITCHED -> Trigger.SignalSwitched(Signals.FUEL_LOW.value, on = true)
    }

    companion object {
        fun of(trigger: Trigger): TriggerChoice = when (trigger) {
            is Trigger.BecameParked -> PARKED
            is Trigger.StartedDriving -> DRIVING
            Trigger.CarConnected -> CONNECTED
            Trigger.CarDisconnected -> DISCONNECTED
            is Trigger.TimeOfDay -> TIME
            is Trigger.SignalCrossed -> READING
            is Trigger.SignalSwitched -> SWITCHED
        }
    }
}

/** What can have to be so as well, as the editor offers it. */
enum class ConditionChoice(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    PARKED(R.string.only_parked, R.drawable.ic_car),
    DRIVING(R.string.only_driving, R.drawable.ic_speed),
    TIME(R.string.only_between, R.drawable.ic_clock),
    DAYS(R.string.only_days, R.drawable.ic_clock),
    LEVEL(R.string.only_level, R.drawable.ic_counter),
    ;

    fun start(): Condition = when (this) {
        PARKED -> Condition.While(CarState.PARKED)
        DRIVING -> Condition.While(CarState.DRIVING)
        TIME -> Condition.Between(fromMinute = 18 * 60)
        DAYS -> Condition.Between(days = listOf(1, 2, 3, 4, 5))
        LEVEL -> Condition.Level(Signals.FUEL_LEVEL.value, Trigger.Direction.BELOW, Double.NaN)
    }

    /** Whether it says anything about a rule that runs on [trigger]: that one knows its time, or whether the car is parked, itself. */
    private fun fits(trigger: Trigger?): Boolean = when (this) {
        PARKED, DRIVING -> trigger !is Trigger.BecameParked && trigger !is Trigger.StartedDriving
        TIME, DAYS -> trigger !is Trigger.TimeOfDay
        LEVEL -> true
    }

    companion object {
        fun of(condition: Condition): ConditionChoice = when (condition) {
            is Condition.While -> if (condition.state == CarState.PARKED) PARKED else DRIVING
            is Condition.Between -> if (condition.allDay) DAYS else TIME
            is Condition.Level -> LEVEL
        }

        /** What [draft] can still take. There can be several levels, but only one state of the car and one span of time. */
        fun offered(draft: RuleDraft): List<ConditionChoice> = if (draft.conditions.size >= RuleValidator.MAX_CONDITIONS) emptyList() else {
            val taken = draft.conditions.filter { it !is Condition.Level }.map { it::class }
            entries.filter { it.fits(draft.trigger) && it.start()::class !in taken }
        }

        /** [draft] with another [trigger], without the conditions that say nothing about it. */
        fun triggered(draft: RuleDraft, trigger: Trigger): RuleDraft =
            draft.copy(trigger = trigger, conditions = draft.conditions.filter { of(it).fits(trigger) })
    }
}

/** What an automation can do, as the editor offers it. */
enum class ActionChoice(val command: String, @param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    OPEN_APP(ScreenEditorActionExecutor.OPEN_APP, R.string.do_open_app, R.drawable.ic_apps),
    SWITCH_LAYOUT(ScreenEditorActionExecutor.SWITCH_SCREEN, R.string.do_switch_layout, R.drawable.ic_layout),
    PLAY(AutomationActions.PLAY_MUSIC, R.string.do_play, R.drawable.ic_play),
    PAUSE(AutomationActions.PAUSE_MUSIC, R.string.do_pause, R.drawable.ic_pause),
    NAVIGATE(AutomationActions.NAVIGATE, R.string.do_navigate, R.drawable.ic_navigation),
    ;

    /** The action with nothing chosen yet, which the preview says. */
    fun start(): ActionSpec = ActionSpec(command)

    companion object {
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

    val templates: List<RuleTemplate> = listOf(
        template(R.string.template_park_app, TriggerChoice.PARKED, ActionChoice.OPEN_APP),
        template(R.string.template_connect_music, TriggerChoice.CONNECTED, ActionChoice.PLAY),
        template(R.string.template_drive_layout, TriggerChoice.DRIVING, ActionChoice.SWITCH_LAYOUT),
        template(
            R.string.template_weekday_navigate, TriggerChoice.TIME, ActionChoice.NAVIGATE,
            Trigger.TimeOfDay(7 * 60 + 30, listOf(1, 2, 3, 4, 5)),
        ),
        template(
            R.string.template_low_fuel, TriggerChoice.READING, ActionChoice.OPEN_APP,
            Trigger.SignalCrossed(Signals.FUEL_LEVEL.value, Trigger.Direction.BELOW, 15.0),
        ),
    )

    private fun template(@StringRes title: Int, choice: TriggerChoice, action: ActionChoice, trigger: Trigger = choice.start()) =
        RuleTemplate(title, choice.icon, RuleDraft(trigger = trigger, actions = listOf(action.start())))

    /** Readings with a level. One no car can send is not offered. */
    fun levels(registry: SignalRegistry): List<SignalDescriptor> =
        registry.all.filter { it.kind == ValueKind.NUMBER && it.id !in ReadingSupport.NEVER }

    /** Readings that are on or off. */
    fun switches(registry: SignalRegistry): List<SignalDescriptor> =
        registry.all.filter { it.kind == ValueKind.FLAG && it.id !in ReadingSupport.NEVER }

    /** [amount], a level as the person reads it, as the field shows it: to a tenth. */
    fun shown(amount: Double): String = if (amount.isFinite()) RuleWords.number(Math.rint(amount * 10) / 10) else ""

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

    private val PLAIN = Regex("""-?\d{1,7}(\.\d{0,3})?""")
}
