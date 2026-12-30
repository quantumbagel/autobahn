// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.talk.AutomationIntent
import dev.quantumbagel.autobahn.talk.DisplayActionExecutor
import dev.quantumbagel.autobahn.talk.DraftOrigin
import dev.quantumbagel.autobahn.talk.EditorAction
import dev.quantumbagel.autobahn.talk.EditorUi
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.drive.signalLabel
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.DraftCondition
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.format.TextStyle

/** What the editor's parts need besides the draft: the readings, the person's units, their apps and layouts. */
internal class EditorOptions(
    val signals: SignalRegistry,
    val units: Units,
    /** Null until they were read, as [places] is. */
    val apps: List<LaunchableApp>?,
    val layouts: List<String>,
    /** The places kept in Autobahn. */
    val places: List<String>? = emptyList(),
    /** The person uses a car display besides the phone, so an action can be for either. */
    val usesCar: Boolean = false,
) {
    val words = RuleWords(signals)
}

/**
 * One automation as When, Only if and Do, with what it will do below in the same sentences the engine approves. What few
 * change (how often, formulas) is folded. The buttons are for the state the stored rule is in ([EditorUi.actions]). The
 * assistant's proposals open here too. The draft lives in the host: leaving the page keeps it for the list to offer again.
 */
@Composable
fun AutomationEditorPage(container: AppContainer, layouts: List<String>, onDone: () -> Unit) {
    val host = container.assistant
    val ui by host.automations.collectAsState()
    val doneBefore = rememberSaveable { ui.editorDone }
    LaunchedEffect(ui.editorDone, ui.loading) {
        if (ui.loading) host.refreshAutomations() else if (ui.editorDone != doneBefore) onDone()
    }
    val editor = ui.editor
    if (editor == null) {
        // Restored after the app was closed: a draft is kept in memory only.
        if (!ui.loading) {
            Body(stringResource(R.string.automation_editor_gone))
            PrimaryButton(stringResource(R.string.automation_editor_back), onClick = onDone)
        }
        return
    }
    val context = LocalContext.current
    val choice by remember { DisplayPreferences.get(context).units }.collectAsState()
    val locale = LocalLocale.current.platformLocale
    val apps by container.apps.apps.collectAsState()
    val places by container.places.state.collectAsState()
    LaunchedEffect(Unit) {
        container.places.load()
        withContext(Dispatchers.IO) { container.apps.list() }
    }
    val hour24 = DateFormat.is24HourFormat(context)
    val onCar by container.controller.carState.collectAsState()
    val usesCar = onCar.document != null || container.prefs.startChoice == StartChoice.CAR_SCREEN
    val options = remember(choice, locale, apps, layouts, places, hour24, usesCar) {
        EditorOptions(
            container.signalRegistry, choice.units(locale).copy(hour24 = hour24), apps, layouts,
            places?.places?.map { it.label }, usesCar,
        )
    }
    val here = ui.about == editor.draft.ruleId
    EditorContent(
        editor, options,
        onChange = { host.onAutomationIntent(AutomationIntent.ChangeDraft(it)) },
        onSave = { fingerprint, on -> host.onAutomationIntent(AutomationIntent.SaveDraft(fingerprint, on)) },
        onDiscard = {
            host.onAutomationIntent(AutomationIntent.DiscardDraft)
            onDone()
        },
    ) { ChangeResult(ui.message.takeIf { here }, ui.saveProblem.takeIf { here }, host::onAutomationIntent) }
}

@Composable
internal fun EditorContent(
    editor: EditorUi,
    options: EditorOptions,
    onChange: (RuleDraft) -> Unit,
    onSave: (fingerprint: String, turnOn: Boolean) -> Unit,
    onDiscard: () -> Unit,
    /** What became of the last press on one of the buttons, drawn beside them. */
    result: @Composable () -> Unit = {},
) {
    val draft = editor.draft
    var discarding by remember { mutableStateOf(false) }
    if (editor.origin == DraftOrigin.ASSISTANT) Body(stringResource(R.string.automation_from_assistant), muted = true)

    SectionTitle(stringResource(R.string.automation_when))
    WhenPart(editor, options, onChange)
    SectionTitle(stringResource(R.string.automation_only_if))
    OnlyIfPart(editor, options, onChange)
    SectionTitle(stringResource(R.string.automation_do))
    DoPart(editor, options, onChange)
    TypedField(
        // Another rule in the editor starts the field again; typing does not.
        key = editor.opened, initial = draft.name, label = stringResource(R.string.automation_name),
        hint = editor.suggestedName.takeIf { it.isNotEmpty() && draft.name.isBlank() }
            ?.let { stringResource(R.string.automation_name_suggested, it) },
        max = RuleValidator.MAX_NAME,
    ) { onChange(draft.copy(name = it)) }
    key(editor.opened) {
        LimitsPart(draft, onChange)
        Formulas(editor, options, onChange)
    }

    SectionTitle(stringResource(R.string.automation_preview))
    Preview(editor)
    if (EditorAction.APPROVE_CHANGES in editor.actions) {
        Body(stringResource(R.string.automation_changes_wait), muted = true)
    }
    result()
    editor.actions.forEachIndexed { i, action ->
        val label = stringResource(AutomationChoices.actionLabel(action))
        val press = { editor.preview?.let { onSave(it.fingerprint, action.turnsOn) } ?: Unit }
        if (i == 0) PrimaryButton(label, press, enabled = editor.can(action))
        else SecondaryButton(label, press, enabled = editor.can(action))
    }
    if (editor.changed) SecondaryButton(stringResource(R.string.automation_discard), onClick = { discarding = true })
    if (discarding) DiscardQuestion(
        editor.title(),
        onDiscard = {
            discarding = false
            onDiscard()
        },
        onKeep = { discarding = false },
    )
}

// ------------------------------------------------------------------------------------------------ when

@Composable
private fun WhenPart(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    val current = draft.trigger?.let(TriggerChoice::of)
    Chooser(
        title = stringResource(current?.title ?: R.string.automation_choose_when), icon = current?.icon,
        choices = TriggerChoice.entries.map { Choice(stringResource(it.title), it.icon, it == current) },
        startOpen = current == null,
    ) { i ->
        val picked = TriggerChoice.entries[i]
        if (picked != current) onChange(draft.copy(trigger = picked.start()))
    }
    when (val t = draft.trigger) {
        is Trigger.SignalCrossed -> LevelPart(
            signal = t.signal, above = t.direction == Trigger.Direction.ABOVE, amount = t.threshold,
            unit = options.signals.byExprName(t.signal)?.unit?.let(AutomationChoices::own), options = options,
            opened = editor.opened, crossed = true,
        ) { signal, above, amount ->
            // A trigger is kept in the signal's own unit, whatever it was typed in.
            val own = options.signals.byExprName(signal)?.unit
            val level = if (own == null || !amount.isFinite()) amount else options.units.toSignal(amount, own)
            val direction = if (above) Trigger.Direction.ABOVE else Trigger.Direction.BELOW
            onChange(draft.copy(trigger = Trigger.SignalCrossed(signal, direction, level)))
        }

        is Trigger.SignalSwitched -> {
            val readings = AutomationChoices.switches(options.signals)
            Chooser(
                title = readings.firstOrNull { it.exprName == t.signal }?.let { signalLabel(it.id, it.label) }
                    ?: options.words.signal(t.signal),
                choices = readings.map { Choice(signalLabel(it.id, it.label), selected = it.exprName == t.signal) },
            ) { onChange(draft.copy(trigger = t.copy(signal = readings[it].exprName))) }
            StepRow(
                listOf(true, false).map { on -> options.words.switchedTo(t.signal, on).replaceFirstChar { it.uppercase() } },
                if (t.on) 0 else 1,
            ) { onChange(draft.copy(trigger = t.copy(on = it == 0))) }
        }

        is Trigger.TimeOfDay -> TimePart(t, options, editor.opened) { onChange(draft.copy(trigger = it)) }
        else -> Unit
    }
}

/** The time of day on the person's own clock, and the days; none chosen means every day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimePart(t: Trigger.TimeOfDay, options: EditorOptions, opened: Any, onChange: (Trigger.TimeOfDay) -> Unit) {
    val latest by rememberUpdatedState(t)
    key(opened) {
        val state = rememberTimePickerState(t.minuteOfDay / 60, t.minuteOfDay % 60, options.units.hour24)
        TimeInput(state)
        LaunchedEffect(state.hour, state.minute) {
            val minute = state.hour * 60 + state.minute
            if (minute != latest.minuteOfDay) onChange(latest.copy(minuteOfDay = minute))
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        DayOfWeek.entries.forEach { day ->
            val name = day.getDisplayName(TextStyle.FULL_STANDALONE, options.units.locale)
            DayToggle(day.getDisplayName(TextStyle.SHORT_STANDALONE, options.units.locale), name, day.value in t.days) { on ->
                val days = if (on) t.days + day.value else t.days - day.value
                onChange(t.copy(days = days.sorted()))
            }
        }
    }
    if (t.days.isEmpty()) Body(stringResource(R.string.automation_days_detail), muted = true)
}

@Composable
private fun DayToggle(short: String, name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val palette = LocalPalette.current
    Box(
        Modifier
            .defaultMinSize(Dash.TARGET, Dash.TARGET)
            .clip(Dash.control)
            .background((if (on) palette.accent else palette.surfaceRaised).toColor())
            .toggleable(on, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = Dash.space2)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            short, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge,
            color = (if (on) palette.onAccent else palette.onSurface).toColor(),
        )
    }
}

/**
 * A reading, above or below, and the level in the person's unit. [onChange] gets the level as typed, or NaN. [crossed]: it
 * is about the moment the reading gets there, not about where it is.
 */
@Composable
private fun LevelPart(
    signal: String,
    above: Boolean,
    amount: Double,
    unit: ExprUnit?,
    options: EditorOptions,
    opened: Any,
    crossed: Boolean,
    onChange: (signal: String, above: Boolean, typed: Double) -> Unit,
) {
    val readings = AutomationChoices.levels(options.signals)
    val current = readings.firstOrNull { it.exprName == signal }
    val shownIn = current?.unit?.let(options.units.system::reads)
    val typed = AutomationChoices.number(AutomationChoices.shown(amount, unit, shownIn)) ?: Double.NaN
    Chooser(
        title = current?.let { signalLabel(it.id, it.label) } ?: options.words.signal(signal),
        choices = readings.map { Choice(signalLabel(it.id, it.label), selected = it.exprName == signal) },
    ) { i -> if (readings[i].exprName != signal) onChange(readings[i].exprName, above, Double.NaN) }
    StepRow(
        if (crossed) listOf(stringResource(R.string.automation_above), stringResource(R.string.automation_below))
        else listOf(stringResource(R.string.automation_is_above), stringResource(R.string.automation_is_below)),
        if (above) 0 else 1,
    ) { onChange(signal, it == 0, typed) }
    TypedField(
        key = opened to signal, initial = AutomationChoices.shown(amount, unit, shownIn),
        label = stringResource(R.string.automation_level), suffix = shownIn?.symbol, keyboard = KeyboardType.Decimal,
        error = { if (AutomationChoices.number(it) == null) R.string.automation_level_missing else null }, max = 12,
    ) { onChange(signal, above, AutomationChoices.number(it) ?: Double.NaN) }
}

// ------------------------------------------------------------------------------------------------ only if

@Composable
private fun OnlyIfPart(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    fun replace(i: Int, with: DraftCondition?) = onChange(
        draft.copy(conditions = draft.conditions.toMutableList().apply { if (with == null) removeAt(i) else set(i, with) }),
    )
    // Rules made before driving stopped restricting anything carry this on their actions.
    val parkOnly = AutomationChoices.parkOnly(draft.actions)
    val some = !parkOnly && AutomationChoices.anyParkOnly(draft.actions)
    if (parkOnly || some || AutomationChoices.anyParkOnly(editor.opened.actions)) {
        SettingsGroup {
            SwitchRow(
                stringResource(R.string.automation_only_in_park), parkOnly, enabled = draft.actions.isNotEmpty(),
                detail = if (some) stringResource(R.string.automation_some_in_park) else null, warning = some,
            ) { on ->
                val allowance = if (on) Allowance.VERIFIED_PARK_ONLY else Allowance.ANY_STATE
                onChange(draft.copy(actions = draft.actions.map { it.copy(allowance = allowance) }))
            }
        }
    }
    draft.conditions.forEachIndexed { i, condition ->
        key(editor.opened, i, draft.conditions.size) {
            val said = options.units.say(options.words.condition(condition.text)).replaceFirstChar { it.uppercase() }
            Removable(
                said.takeIf { condition !is DraftCondition.Level || condition.amount.isFinite() }
                    ?.ifBlank { stringResource(R.string.automation_formula, i + 1) }
                    ?: options.words.signal((condition as DraftCondition.Level).signal).replaceFirstChar { it.uppercase() },
            ) { replace(i, null) }
            when (condition) {
                is DraftCondition.Level -> LevelPart(
                    condition.signal, condition.above, condition.amount, condition.unit, options, editor.opened to i,
                    crossed = false,
                ) { signal, above, typed ->
                    val unit = options.signals.byExprName(signal)?.unit?.let(options.units.system::reads)
                    replace(i, DraftCondition.Level(signal, above, typed, unit))
                }

                is DraftCondition.Switched -> StepRow(
                    listOf(true, false).map { on ->
                        options.words.switched(condition.signal, on).replaceFirstChar { it.uppercase() }
                    },
                    if (condition.on) 0 else 1,
                ) { replace(i, DraftCondition.Switched(condition.signal, it == 0)) }

                is DraftCondition.Formula -> TypedField(
                    key = Triple(editor.opened, i, draft.conditions.size), initial = condition.text,
                    label = stringResource(R.string.automation_formula, i + 1), max = 200,
                    hint = stringResource(R.string.automation_formula_example).takeIf { condition.text.isBlank() },
                ) { replace(i, DraftCondition.Formula(it)) }
            }
        }
    }
    if (draft.conditions.size < RuleValidator.MAX_CONDITIONS) {
        val readings = AutomationChoices.switches(options.signals) + AutomationChoices.levels(options.signals)
        val parked = stringResource(R.string.automation_if_parked)
        Chooser(
            title = stringResource(
                if (draft.conditions.isEmpty()) R.string.automation_always else R.string.automation_another_condition,
            ),
            icon = R.drawable.ic_add,
            choices = listOf(Choice(parked)) + readings.map { Choice(signalLabel(it.id, it.label)) },
        ) { i ->
            val added = if (i == 0) AutomationChoices.parked else AutomationChoices.condition(readings[i - 1], options.units)
            onChange(draft.copy(conditions = draft.conditions + added))
        }
    }
}

/** The conditions as the engine reads them, to write what the choices cannot say. Each formula is edited in its place above. */
@Composable
private fun Formulas(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    val names = remember(options.signals) { AutomationChoices.formulaNames(options.signals) }
    FoldGroup(
        stringResource(R.string.automation_formulas), detail = stringResource(R.string.automation_formula_detail),
    ) {
        draft.conditions.forEachIndexed { i, condition ->
            val written = condition !is DraftCondition.Level || condition.amount.isFinite()
            if (condition !is DraftCondition.Formula && written) SettingRow(
                condition.text, detail = stringResource(R.string.automation_edit_formula), end = {},
            ) {
                onChange(
                    draft.copy(
                        conditions = draft.conditions.toMutableList().apply { set(i, DraftCondition.Formula(condition.text)) },
                    ),
                )
            }
        }
        if (draft.conditions.size < RuleValidator.MAX_CONDITIONS) {
            // Empty: nothing is asked that the person did not write, and the preview says it is missing.
            SettingRow(stringResource(R.string.automation_add_formula), R.drawable.ic_add, end = {}) {
                onChange(draft.copy(conditions = draft.conditions + DraftCondition.Formula("")))
            }
        }
        GroupRow(stringResource(R.string.automation_formula_names), detail = names.joinToString(", "))
    }
}

// ------------------------------------------------------------------------------------------------ do

@Composable
private fun DoPart(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    fun replace(i: Int, with: ActionSpec?) = onChange(
        draft.copy(actions = draft.actions.toMutableList().apply { if (with == null) removeAt(i) else set(i, with) }),
    )
    draft.actions.forEachIndexed { i, action ->
        key(editor.opened, i, draft.actions.size) {
            val choice = ActionChoice.of(action)
            Removable(choice?.let { stringResource(it.title) } ?: action.command, choice?.icon) { replace(i, null) }
            ActionPart(action, options, editor.opened to i) { replace(i, it.copy(allowance = action.allowance)) }
        }
    }
    if (draft.actions.size < RuleValidator.MAX_ACTIONS) {
        Chooser(
            title = stringResource(
                if (draft.actions.isEmpty()) R.string.automation_choose_action else R.string.automation_another_action,
            ),
            icon = R.drawable.ic_add,
            choices = ActionChoice.entries.map { Choice(stringResource(it.title), it.icon) },
        ) { i ->
            onChange(
                draft.copy(actions = AutomationChoices.adding(ActionChoice.entries[i], draft.actions, editor.opened.actions)),
            )
        }
    }
}

/** What one action still has to be told. */
@Composable
private fun ActionPart(action: ActionSpec, options: EditorOptions, slot: Any, onChange: (ActionSpec) -> Unit) {
    fun with(vararg set: Pair<String, String>) = onChange(action.copy(parameters = action.parameters + set))
    when (ActionChoice.of(action)) {
        ActionChoice.OPEN_APP -> AppChooser(action.parameters, options.apps) {
            with("package" to it.packageName, "label" to it.label, "mode" to "embedded")
        }

        ActionChoice.SWITCH_LAYOUT -> {
            val name = action.parameters["name"]
            if (options.layouts.isEmpty()) Body(stringResource(R.string.automation_no_layouts), muted = true)
            else Chooser(
                title = name ?: stringResource(R.string.automation_choose_layout), icon = R.drawable.ic_layout,
                choices = options.layouts.map { Choice(it, selected = it == name) },
            ) { with("name" to options.layouts[it]) }
        }

        ActionChoice.FULL_SCREEN -> AppChooser(action.parameters, options.apps) {
            with("package" to it.packageName, "label" to it.label)
        }

        ActionChoice.THEME -> StepGrid(
            listOf(R.string.theme_day, R.string.theme_night, R.string.theme_auto, R.string.theme_high_contrast).map { stringResource(it) },
            ActionChoice.THEMES.indexOf(action.parameters["mode"]), 136.dp,
        ) { with("mode" to ActionChoice.THEMES[it]) }

        ActionChoice.NAVIGATE -> {
            val place = action.parameters["place"]
            val places = options.places
            if (places == null) Body(stringResource(R.string.automation_loading), muted = true)
            else if (places.isEmpty() && place == null) Body(stringResource(R.string.automation_no_places), muted = true)
            else Chooser(
                title = place ?: stringResource(R.string.automation_choose_place), icon = R.drawable.ic_place,
                choices = places.map { Choice(it, selected = it == place) },
            ) { with("place" to places[it]) }
        }

        ActionChoice.NOTICE -> TypedField(
            key = slot, initial = action.parameters["text"].orEmpty(),
            label = stringResource(R.string.automation_notice_text), max = 120,
        ) { with("text" to it) }

        ActionChoice.PREVIOUS_LAYOUT, ActionChoice.LEAVE_FULL_SCREEN, ActionChoice.PLAY, ActionChoice.PAUSE, null -> Unit
    }
    if (AutomationChoices.asksDisplay(action, options.usesCar)) DisplayPart(action, onChange)
}

/** Which display the action is for. */
@Composable
private fun DisplayPart(action: ActionSpec, onChange: (ActionSpec) -> Unit) {
    val display = DisplayActionExecutor.displayOf(action)
    StepGrid(
        AutomationChoices.displays.map {
            stringResource(
                when (it) {
                    null -> R.string.automation_display_auto
                    TalkSurfaceKind.CAR -> R.string.automation_display_car
                    TalkSurfaceKind.PHONE -> R.string.automation_display_phone
                },
            )
        },
        AutomationChoices.displays.indexOf(display), 104.dp,
    ) { onChange(AutomationChoices.on(action, AutomationChoices.displays[it])) }
    when (display) {
        null -> Body(stringResource(R.string.automation_display_auto_detail), muted = true)
        TalkSurfaceKind.CAR -> Body(stringResource(R.string.automation_display_car_detail), muted = true)
        TalkSurfaceKind.PHONE -> Unit
    }
}

@Composable
private fun AppChooser(chosen: Map<String, String>, apps: List<LaunchableApp>?, onPick: (LaunchableApp) -> Unit) {
    var open by rememberSaveable { mutableStateOf(chosen["package"] == null) }
    var search by rememberSaveable { mutableStateOf("") }
    SettingsGroup {
        SettingRow(
            title = chosen["label"] ?: chosen["package"] ?: stringResource(R.string.automation_choose_app),
            icon = R.drawable.ic_apps, end = { ExpandMark(open) },
        ) { open = !open }
    }
    if (!open) return
    if (apps == null) {
        Body(stringResource(R.string.automation_loading), muted = true)
        return
    }
    OutlinedTextField(
        value = search, onValueChange = { search = it.take(40) },
        label = { Text(stringResource(R.string.automation_find_app)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    val found = remember(apps, search) { apps.filter { it.label.contains(search.trim(), ignoreCase = true) } }
    if (found.isEmpty()) Body(stringResource(R.string.automation_no_app), muted = true)
    SettingsGroup(Modifier.selectableGroup()) {
        found.take(MAX_APPS).forEach { app ->
            ChoiceRow(app.label, selected = app.packageName == chosen["package"]) {
                open = false
                onPick(app)
            }
        }
    }
    if (found.size > MAX_APPS) Body(stringResource(R.string.automation_more_apps), muted = true)
}

// ------------------------------------------------------------------------------------------------ limits, preview

/** How often it may run, in one row until somebody wants to change it. */
@Composable
private fun LimitsPart(draft: RuleDraft, onChange: (RuleDraft) -> Unit) {
    val limits = draft.limits
    // A wait from elsewhere (the assistant took "every 5 minutes") keeps its own row.
    val waits = (AutomationChoices.waits + limits.cooldownMs).distinct().sorted()
    val trip = stringResource(R.string.automation_once_per_trip)
    val once = stringResource(R.string.automation_once)
    FoldGroup(
        stringResource(R.string.automation_how_often),
        detail = if (limits.once) once else listOfNotNull(waitLabel(limits.cooldownMs), trip.takeIf { limits.oncePerTrip }).joinToString(" · "),
    ) {
        SwitchRow(once, limits.once, detail = stringResource(R.string.automation_once_detail)) {
            onChange(draft.copy(limits = limits.copy(once = it)))
        }
        if (limits.once) return@FoldGroup
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            waits.forEach { wait ->
                ChoiceRow(waitLabel(wait), selected = wait == limits.cooldownMs) {
                    onChange(draft.copy(limits = limits.copy(cooldownMs = wait)))
                }
            }
        }
        if (AutomationChoices.asksTrip(draft)) SwitchRow(trip, limits.oncePerTrip) {
            onChange(draft.copy(limits = limits.copy(oncePerTrip = it)))
        }
    }
}

@Composable
private fun waitLabel(ms: Long): String = when {
    ms == 0L -> stringResource(R.string.automation_wait_none)
    ms % 3_600_000 == 0L -> stringResource(R.string.automation_wait_hours, (ms / 3_600_000).toInt())
    ms % 60_000 == 0L -> stringResource(R.string.automation_wait_minutes, (ms / 60_000).toInt())
    else -> stringResource(R.string.automation_wait_seconds, (ms / 1_000).toInt())
}

/** The rule in the engine's own sentences, the ones approval is given for, or the first thing it still lacks. */
@Composable
private fun Preview(editor: EditorUi) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space1),
    ) {
        val preview = editor.preview
        if (preview == null) {
            Body(
                stringResource(
                    when (editor.draft.missing) {
                        RuleDraft.Missing.ACTION -> R.string.automation_missing_action
                        RuleDraft.Missing.LEVEL -> R.string.automation_level_missing
                        else -> R.string.automation_missing_trigger
                    },
                ),
                // Only what is missing is announced: the whole preview after every letter could not be followed.
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                muted = true,
            )
            return@Column
        }
        PreviewLines(preview)
        preview.problems.forEach { Notice(it) }
    }
}

/** Each line is a whole sentence from `:vehicle`, so none needs a label. */
@Composable
internal fun PreviewLines(preview: RulePreview) {
    Body(preview.trigger)
    preview.conditions.forEach { Body(it) }
    preview.actions.forEach { Body(it) }
    Body(preview.limits, muted = true)
    preview.notes.forEach { Body(it, muted = true) }
}

// ------------------------------------------------------------------------------------------------ parts

/** Something the person has to know before going on. */
@Composable
internal fun Notice(text: String) {
    Text(
        text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge, color = LocalPalette.current.warning.toColor(),
    )
}

internal class Choice(val title: String, @param:DrawableRes val icon: Int? = null, val selected: Boolean = false)

/** The current choice in one row; the others open below it and close again with the pick. */
@Composable
internal fun Chooser(
    title: String,
    choices: List<Choice>,
    @DrawableRes icon: Int? = null,
    startOpen: Boolean = false,
    onPick: (Int) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    SettingsGroup { SettingRow(title, icon, end = { ExpandMark(open) }) { open = !open } }
    if (!open) return
    SettingsGroup(Modifier.selectableGroup()) {
        choices.forEachIndexed { i, c ->
            ChoiceRow(c.title, c.selected, c.icon) {
                open = false
                onPick(i)
            }
        }
    }
}

@Composable
private fun Removable(title: String, @DrawableRes icon: Int? = null, onRemove: () -> Unit) {
    SettingsGroup {
        GroupRow(title, icon = icon) {
            IconAction(R.drawable.ic_trash, stringResource(R.string.automation_remove, title), onClick = onRemove)
        }
    }
}

/**
 * A text field that keeps what is being typed itself and reports it: the draft it feeds is worked on elsewhere and comes
 * back a moment later. It starts again only with another [key].
 */
@Composable
private fun TypedField(
    key: Any?,
    initial: String,
    label: String,
    max: Int,
    hint: String? = null,
    suffix: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    error: (String) -> Int? = { null },
    onType: (String) -> Unit,
) {
    var text by remember(key) { mutableStateOf(initial) }
    // An empty field nobody was in yet is not a mistake.
    var visited by remember(key) { mutableStateOf(initial.isNotEmpty()) }
    var focused by remember(key) { mutableStateOf(false) }
    val wrong = if (visited) error(text) else null
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it.take(max)
            visited = true
            onType(text)
        },
        label = { Text(label) },
        suffix = suffix?.let { { Text(it) } },
        isError = wrong != null,
        supportingText = (wrong?.let { stringResource(it) } ?: hint)?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().onFocusChanged {
            if (focused && !it.isFocused) visited = true
            focused = it.isFocused
        },
    )
}

/** More rows than this at once are neither read nor quick to draw; the search narrows them. */
private const val MAX_APPS = 40
