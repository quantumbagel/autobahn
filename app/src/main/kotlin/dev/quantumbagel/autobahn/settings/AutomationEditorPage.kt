// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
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
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.talk.AutomationIntent
import dev.quantumbagel.autobahn.talk.EditorAction
import dev.quantumbagel.autobahn.talk.EditorUi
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
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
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
) {
    val words = RuleWords(signals)
}

/**
 * One automation as When, Only if and Do, with what it will do below in the same sentences the engine approves. The
 * buttons are for the state the stored rule is in ([EditorUi.actions]). The draft lives in the host: leaving the page
 * keeps it for the list to offer again.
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
    val options = remember(choice, locale, apps, layouts, places, hour24) {
        EditorOptions(
            container.signalRegistry, choice.units(locale).copy(hour24 = hour24), apps, layouts,
            places?.places?.map { it.label },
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
    SettingsGroup {
        SwitchRow(stringResource(R.string.automation_once), draft.once, detail = stringResource(R.string.automation_once_detail)) {
            onChange(draft.copy(once = it))
        }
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
        if (picked != current) onChange(ConditionChoice.triggered(draft, picked.start()))
    }
    when (val t = draft.trigger) {
        is Trigger.SignalCrossed -> LevelPart(
            t.signal, t.direction, t.threshold, options, editor.opened, R.string.automation_above, R.string.automation_below,
        ) { signal, direction, level -> onChange(draft.copy(trigger = Trigger.SignalCrossed(signal, direction, level))) }

        is Trigger.SignalSwitched -> {
            val readings = AutomationChoices.switches(options.signals)
            Chooser(
                title = readings.firstOrNull { it.id.value == t.signal }?.let { signalLabel(it.id, it.label) }
                    ?: options.words.signal(t.signal),
                choices = readings.map { Choice(signalLabel(it.id, it.label), selected = it.id.value == t.signal) },
            ) { onChange(draft.copy(trigger = t.copy(signal = readings[it].id.value))) }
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
@Composable
private fun TimePart(t: Trigger.TimeOfDay, options: EditorOptions, opened: Any, onChange: (Trigger.TimeOfDay) -> Unit) {
    ClockField(t.minuteOfDay, options, opened) { onChange(t.copy(minuteOfDay = it)) }
    DaysPart(t.days, options) { onChange(t.copy(days = it)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockField(minuteOfDay: Int, options: EditorOptions, opened: Any, onChange: (Int) -> Unit) {
    val latest by rememberUpdatedState(minuteOfDay)
    val change by rememberUpdatedState(onChange)
    key(opened) {
        val state = rememberTimePickerState(minuteOfDay / 60, minuteOfDay % 60, options.units.hour24)
        TimeInput(state)
        LaunchedEffect(state.hour, state.minute) {
            val minute = state.hour * 60 + state.minute
            if (minute != latest) change(minute)
        }
    }
}

@Composable
private fun DaysPart(days: List<Int>, options: EditorOptions, onChange: (List<Int>) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        DayOfWeek.entries.forEach { day ->
            val name = day.getDisplayName(TextStyle.FULL_STANDALONE, options.units.locale)
            DayToggle(day.getDisplayName(TextStyle.SHORT_STANDALONE, options.units.locale), name, day.value in days) { on ->
                onChange((if (on) days + day.value else days - day.value).sorted())
            }
        }
    }
    if (days.isEmpty()) Body(stringResource(R.string.automation_days_detail), muted = true)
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

/** A reading, above or below, and the level, typed in the person's unit and kept in the signal's own; NaN until it is a number. */
@Composable
private fun LevelPart(
    signal: String,
    direction: Trigger.Direction,
    level: Double,
    options: EditorOptions,
    opened: Any,
    @StringRes above: Int,
    @StringRes below: Int,
    onChange: (signal: String, direction: Trigger.Direction, level: Double) -> Unit,
) {
    val readings = AutomationChoices.levels(options.signals)
    val current = readings.firstOrNull { it.id.value == signal }
    val unit = current?.unit
    Chooser(
        title = current?.let { signalLabel(it.id, it.label) } ?: options.words.signal(signal),
        choices = readings.map { Choice(signalLabel(it.id, it.label), selected = it.id.value == signal) },
    ) { i -> if (readings[i].id.value != signal) onChange(readings[i].id.value, direction, Double.NaN) }
    val directions = listOf(Trigger.Direction.ABOVE, Trigger.Direction.BELOW)
    StepRow(listOf(stringResource(above), stringResource(below)), directions.indexOf(direction)) { onChange(signal, directions[it], level) }
    TypedField(
        key = opened to signal, initial = AutomationChoices.shown(if (unit == null) level else options.units.convert(level, unit)),
        label = stringResource(R.string.automation_level), suffix = unit?.let(options.units::symbol), keyboard = KeyboardType.Decimal,
        error = { if (AutomationChoices.number(it) == null) R.string.automation_level_missing else null }, max = 12,
    ) { typed ->
        val amount = AutomationChoices.number(typed) ?: Double.NaN
        onChange(signal, direction, if (unit == null) amount else options.units.toSignal(amount, unit))
    }
}

// ------------------------------------------------------------------------------------------------ only if

@Composable
private fun OnlyIfPart(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    fun replace(i: Int, with: Condition?) = onChange(
        draft.copy(conditions = draft.conditions.toMutableList().apply { if (with == null) removeAt(i) else set(i, with) }),
    )
    draft.conditions.forEachIndexed { i, condition ->
        key(editor.opened, i, draft.conditions.size) {
            val choice = ConditionChoice.of(condition)
            val said = options.units.say(options.words.condition(condition)).replaceFirstChar { it.uppercase() }
            Removable(
                if (condition is Condition.Level && !condition.level.isFinite()) stringResource(choice.title) else said, choice.icon,
            ) { replace(i, null) }
            when (condition) {
                is Condition.While -> Unit
                is Condition.Between -> SpanPart(condition, options, editor.opened to i) { replace(i, it) }
                is Condition.Level -> LevelPart(
                    condition.signal, condition.direction, condition.level, options, editor.opened to i,
                    R.string.automation_is_above, R.string.automation_is_below,
                ) { signal, direction, level -> replace(i, Condition.Level(signal, direction, level)) }
            }
        }
    }
    val offered = ConditionChoice.offered(draft)
    if (offered.isNotEmpty()) Chooser(
        title = stringResource(if (draft.conditions.isEmpty()) R.string.automation_add_condition else R.string.automation_another_condition),
        icon = R.drawable.ic_add,
        choices = offered.map { Choice(stringResource(it.title), it.icon) },
    ) { onChange(draft.copy(conditions = draft.conditions + offered[it].start())) }
}

/** From when until when, a row each that opens its clock, and the days. One that began with the days only has no times. */
@Composable
private fun SpanPart(span: Condition.Between, options: EditorOptions, opened: Any, onChange: (Condition.Between) -> Unit) {
    val times = rememberSaveable { !span.allDay }
    if (times) SettingsGroup {
        ClockRow(R.string.automation_from, span.fromMinute, options, opened) { onChange(span.copy(fromMinute = it)) }
        ClockRow(R.string.automation_until, span.untilMinute % Condition.Between.MIDNIGHT, options, opened) {
            // Until midnight is the end of the day, not its beginning.
            onChange(span.copy(untilMinute = if (it == 0) Condition.Between.MIDNIGHT else it))
        }
    }
    DaysPart(span.days, options) { onChange(span.copy(days = it)) }
}

@Composable
private fun ClockRow(@StringRes title: Int, minuteOfDay: Int, options: EditorOptions, opened: Any, onChange: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingRow(stringResource(title), value = options.units.time(minuteOfDay), end = { ExpandMark(open) }) { open = !open }
    if (open) Column(Modifier.fillMaxWidth().background(LocalPalette.current.surfaceRaised.toColor()).padding(Dash.space4)) {
        ClockField(minuteOfDay, options, opened, onChange)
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
            ActionPart(action, options) { replace(i, it) }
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
            onChange(draft.copy(actions = draft.actions + ActionChoice.entries[i].start()))
        }
    }
}

/** What one action still has to be told. */
@Composable
private fun ActionPart(action: ActionSpec, options: EditorOptions, onChange: (ActionSpec) -> Unit) {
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

        ActionChoice.PLAY, ActionChoice.PAUSE, null -> Unit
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

// ------------------------------------------------------------------------------------------------ preview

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
    if (preview.once) Body(RulePreview.ONCE, muted = true)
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
