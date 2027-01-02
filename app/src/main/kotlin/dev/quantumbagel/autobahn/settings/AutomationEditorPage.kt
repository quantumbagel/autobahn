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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.drive.signalLabel
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.places.Place
import dev.quantumbagel.autobahn.talk.AutomationActions
import dev.quantumbagel.autobahn.talk.AutomationIntent
import dev.quantumbagel.autobahn.talk.EditorUi
import dev.quantumbagel.autobahn.talk.PartHint
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.Field
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.Question
import dev.quantumbagel.autobahn.ui.Route
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.Stop
import dev.quantumbagel.autobahn.ui.StopState
import dev.quantumbagel.autobahn.ui.controlTone
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.time.DayOfWeek
import java.time.format.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the editor's parts need besides the draft: the readings, the person's units, their apps and places. */
internal class EditorOptions(
    val signals: SignalRegistry,
    val units: Units,
    /** Null until they were read, as [places] is. */
    val apps: List<LaunchableApp>?,
    /** The places kept in Autobahn. */
    val places: List<Place>? = emptyList(),
    val music: MusicAccess? = null,
) {
    val words = RuleWords(signals)
}

/**
 * One automation as When, Only if and Do, and one Save. Paused rules stay paused. What a part still needs stands at that part.
 * The draft lives in the host: leaving the page keeps it for the list, which offers to go on with it or to throw it away.
 */
@Composable
fun AutomationEditorPage(container: AppContainer, onDone: () -> Unit) {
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
    LaunchedEffect(places) { if (places != null) host.refreshAutomations() }
    val hour24 = DateFormat.is24HourFormat(context)
    val music = musicAccess(container)
    val options = remember(choice, locale, apps, places, hour24, music) {
        EditorOptions(
            container.signalRegistry, choice.units(locale).copy(hour24 = hour24), apps,
            places?.places, music,
        )
    }
    val here = ui.about == editor.draft.ruleId
    EditorContent(
        editor, options,
        onChange = { host.onAutomationIntent(AutomationIntent.ChangeDraft(it)) },
        onSave = { host.onAutomationIntent(AutomationIntent.SaveDraft(it)) },
    ) {
        ChangeResult(ui.message.takeIf { here && it != editor.conflict }, ui.saveProblem.takeIf { here }, host::onAutomationIntent)
        editor.conflict?.let {
            Notice(it)
            SecondaryButton(stringResource(R.string.automation_discard), onClick = {
                host.onAutomationIntent(AutomationIntent.DiscardDraft)
                onDone()
            })
        }
    }
}

@Composable
internal fun EditorContent(
    editor: EditorUi,
    options: EditorOptions,
    onChange: (RuleDraft) -> Unit,
    onSave: (fingerprint: String) -> Unit,
    /** What became of the last press on Save, drawn above it. */
    result: @Composable () -> Unit = {},
) {
    val draft = editor.draft
    val starts = draft.trigger?.let(TriggerChoice::of)
    val does = draft.actions.firstOrNull()
    Route {
        Stop(
            stringResource(R.string.automation_when), if (starts == null) StopState.NOW else StopState.DONE,
            number = 1, icon = starts?.icon,
        ) { WhenPart(editor, options, onChange) }
        Stop(
            stringResource(R.string.automation_only_if), if (starts == null) StopState.LATER else StopState.DONE,
            icon = R.drawable.ic_add.takeIf { draft.conditions.isEmpty() }, optional = draft.conditions.isEmpty(),
        ) { OnlyIfPart(editor, options, onChange) }
        Stop(
            stringResource(R.string.automation_do), if (does != null) StopState.DONE else if (starts == null) StopState.LATER else StopState.NOW,
            number = 2, icon = does?.let { ActionChoice.of(it)?.icon ?: R.drawable.ic_bolt }, last = true,
        ) { DoPart(editor, options, onChange) }
    }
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

    result()
    val lacks = lacks(editor)
    val save = stringResource(if (editor.original?.paused == true) R.string.automation_save_paused else R.string.automation_save)
    val preview = editor.preview
    var reviewing by remember(draft) { mutableStateOf(false) }
    PrimaryButton(
        save, { if (editor.removed.isNotEmpty()) reviewing = true else preview?.let { onSave(it.fingerprint) } },
        Modifier.fillMaxWidth().semantics { if (lacks != null) stateDescription = lacks }, enabled = editor.ready,
    )
    if (reviewing && editor.ready && preview != null) Question(
        stringResource(R.string.automation_review), save, stringResource(R.string.automation_keep_editing),
        onConfirm = {
            reviewing = false
            onSave(preview.fingerprint)
        },
        onDismiss = { reviewing = false },
    ) {
        Body(stringResource(R.string.automation_removed))
        editor.removed.forEach { Body(it, muted = true) }
        Body(stringResource(R.string.automation_instead))
        PreviewLines(preview)
    }
}

/** Why it can't be saved yet, for somebody who doesn't see the part where it stands. */
@Composable
private fun lacks(editor: EditorUi): String? = when (editor.draft.missing) {
    RuleDraft.Missing.TRIGGER -> stringResource(R.string.automation_missing_trigger)
    RuleDraft.Missing.ACTION -> stringResource(R.string.automation_missing_action)
    RuleDraft.Missing.LEVEL -> stringResource(R.string.automation_level_missing)
    null -> editor.preview?.problems?.firstOrNull()
}

/** What is wrong with a part, or good to know about it, right under it. */
@Composable
private fun Hints(hints: List<PartHint>) = hints.forEach { if (it.blocks) Notice(it.text) else Note(it.text) }

// ------------------------------------------------------------------------------------------------ when

@Composable
private fun WhenPart(editor: EditorUi, options: EditorOptions, onChange: (RuleDraft) -> Unit) {
    val draft = editor.draft
    val current = draft.trigger?.let(TriggerChoice::of)
    val t = draft.trigger
    SettingsGroup {
        Chooser(
            title = stringResource(current?.title ?: R.string.automation_choose_when),
            choices = TriggerChoice.entries.map { Choice(stringResource(it.title), it.icon, it == current) },
            startOpen = current == null,
        ) { i ->
            val picked = TriggerChoice.entries[i]
            if (picked != current) onChange(ConditionChoice.triggered(draft, picked.start()))
        }
        if (t is Trigger.SignalCrossed) ReadingRow(t.signal, AutomationChoices.levels(options.signals), options) {
            onChange(draft.copy(trigger = Trigger.SignalCrossed(it, t.direction, Double.NaN)))
        }
        if (t is Trigger.SignalSwitched) ReadingRow(t.signal, AutomationChoices.switches(options.signals), options) {
            onChange(draft.copy(trigger = t.copy(signal = it)))
        }
    }
    when (t) {
        is Trigger.SignalCrossed -> LevelPart(
            t.signal, t.direction, t.threshold, options, editor.opened, R.string.automation_above, R.string.automation_below,
        ) { direction, level -> onChange(draft.copy(trigger = Trigger.SignalCrossed(t.signal, direction, level))) }

        is Trigger.SignalSwitched -> StepRow(
            listOf(true, false).map { on -> options.words.switchedTo(t.signal, on).replaceFirstChar { it.uppercase() } },
            if (t.on) 0 else 1,
        ) { onChange(draft.copy(trigger = t.copy(on = it == 0))) }

        is Trigger.TimeOfDay -> TimePart(t, options, editor.opened) { onChange(draft.copy(trigger = it)) }
        else -> Unit
    }
    Hints(editor.hints("trigger"))
}

/** The time of day on the person's own clock, and the days; none chosen means every day. */
@Composable
private fun TimePart(t: Trigger.TimeOfDay, options: EditorOptions, opened: Any, onChange: (Trigger.TimeOfDay) -> Unit) {
    Note(RulePreviewer.AWAY)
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
    if (days.isEmpty()) Note(stringResource(R.string.automation_days_detail))
}

@Composable
private fun DayToggle(short: String, name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val palette = LocalPalette.current
    Box(
        Modifier
            .defaultMinSize(Dash.TARGET, Dash.TARGET)
            .clip(Dash.control)
            .background(if (on) palette.onSurface.toColor() else controlTone())
            .toggleable(on, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = Dash.space2)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            short, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge,
            color = (if (on) palette.surface else palette.onSurface).toColor(),
        )
    }
}

/** Which of the [readings] of the car it is about. */
@Composable
private fun ReadingRow(signal: String, readings: List<SignalDescriptor>, options: EditorOptions, onPick: (String) -> Unit) = Chooser(
    title = readings.firstOrNull { it.id.value == signal }?.let { signalLabel(it.id, it.label) } ?: options.words.signal(signal),
    choices = readings.map { Choice(signalLabel(it.id, it.label), selected = it.id.value == signal) },
) { i -> if (readings[i].id.value != signal) onPick(readings[i].id.value) }

/** Above or below, and the level, typed in the person's unit and kept in the signal's own; NaN until it is a number. */
@Composable
private fun LevelPart(
    signal: String,
    direction: Trigger.Direction,
    level: Double,
    options: EditorOptions,
    opened: Any,
    @StringRes above: Int,
    @StringRes below: Int,
    onChange: (direction: Trigger.Direction, level: Double) -> Unit,
) {
    val unit = AutomationChoices.levels(options.signals).firstOrNull { it.id.value == signal }?.unit
    val directions = listOf(Trigger.Direction.ABOVE, Trigger.Direction.BELOW)
    StepRow(listOf(stringResource(above), stringResource(below)), directions.indexOf(direction)) { onChange(directions[it], level) }
    TypedField(
        key = opened to signal, initial = AutomationChoices.shown(if (unit == null) level else options.units.convert(level, unit)),
        label = stringResource(R.string.automation_level), suffix = unit?.let(options.units::symbol), keyboard = KeyboardType.Decimal,
        error = { if (AutomationChoices.number(it) == null) R.string.automation_level_missing else null }, max = 12,
    ) { typed ->
        val amount = AutomationChoices.number(typed) ?: Double.NaN
        onChange(direction, if (unit == null) amount else options.units.toSignal(amount, unit))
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
            SettingsGroup {
                val title = if (condition is Condition.Level && !condition.level.isFinite()) stringResource(choice.title) else said
                GroupRow(title, icon = choice.icon) { RemoveButton(title) { replace(i, null) } }
                if (condition is Condition.Between) SpanRows(condition, options, editor.opened to i) { replace(i, it) }
                if (condition is Condition.Level) ReadingRow(condition.signal, AutomationChoices.levels(options.signals), options) {
                    replace(i, Condition.Level(it, condition.direction, Double.NaN))
                }
            }
            when (condition) {
                is Condition.While -> Unit
                is Condition.Between -> DaysPart(condition.days, options) { replace(i, condition.copy(days = it)) }
                is Condition.Level -> LevelPart(
                    condition.signal, condition.direction, condition.level, options, editor.opened to i,
                    R.string.automation_is_above, R.string.automation_is_below,
                ) { direction, level -> replace(i, Condition.Level(condition.signal, direction, level)) }
            }
            Hints(editor.hints("conditions[$i]"))
        }
    }
    Hints(editor.hints("conditions"))
    val offered = ConditionChoice.offered(draft)
    if (offered.isNotEmpty()) SettingsGroup {
        Chooser(
            title = stringResource(if (draft.conditions.isEmpty()) R.string.automation_add_condition else R.string.automation_another_condition),
            // The mark on the line says it already while there is none.
            icon = R.drawable.ic_add.takeIf { draft.conditions.isNotEmpty() },
            choices = offered.map { Choice(stringResource(it.title), it.icon) },
        ) { onChange(draft.copy(conditions = draft.conditions + offered[it].start())) }
    }
}

/** From when until when, a row each that opens its clock. One that began with the days only has no times. */
@Composable
private fun SpanRows(span: Condition.Between, options: EditorOptions, opened: Any, onChange: (Condition.Between) -> Unit) {
    val times = rememberSaveable { !span.allDay }
    if (!times) return
    ClockRow(R.string.automation_from, span.fromMinute, options, opened) { onChange(span.copy(fromMinute = it)) }
    ClockRow(R.string.automation_until, span.untilMinute % Condition.Between.MIDNIGHT, options, opened) {
        // Until midnight is the end of the day, not its beginning.
        onChange(span.copy(untilMinute = if (it == 0) Condition.Between.MIDNIGHT else it))
    }
}

@Composable
private fun ClockRow(@StringRes title: Int, minuteOfDay: Int, options: EditorOptions, opened: Any, onChange: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingRow(stringResource(title), value = options.units.time(minuteOfDay), end = { ExpandMark(open) }) { open = !open }
    if (open) Column(Modifier.fillMaxWidth().background(LocalPalette.current.surface.toColor()).padding(Dash.space4)) {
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
            ActionPart(action, options, editor.hints("actions[$i]"), onRemove = { replace(i, null) }) { replace(i, it) }
        }
    }
    if (draft.actions.size < RuleValidator.MAX_ACTIONS) SettingsGroup {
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

/** One action in one row, with what was chosen for it. A press opens the choices below it. */
@Composable
private fun ActionPart(action: ActionSpec, options: EditorOptions, hints: List<PartHint>, onRemove: () -> Unit, onChange: (ActionSpec) -> Unit) {
    fun with(vararg set: Pair<String, String>) = onChange(action.copy(parameters = action.parameters + set))
    val choice = ActionChoice.of(action)
    val title = choice?.let { stringResource(it.title) } ?: action.command
    when (choice) {
        ActionChoice.OPEN_APP -> AppAction(title, action.parameters, options.apps, onRemove) { with("package" to it.packageName, "label" to it.label) }

        ActionChoice.NAVIGATE -> {
            val places = options.places
            val place = places?.firstOrNull { it.automationId == action.parameters[AutomationActions.PLACE_ID] }
            SettingsGroup {
                Chooser(
                    title, places.orEmpty().map { Choice(it.label, selected = it == place) }, choice.icon,
                    startOpen = place == null, detail = place?.label ?: action.parameters["place"] ?: stringResource(
                        if (places == null) R.string.automation_loading else if (places.isEmpty()) R.string.automation_no_places else R.string.automation_choose_place,
                    ),
                    end = { RemoveButton(title, onRemove) },
                ) { i -> places?.getOrNull(i)?.let { with("place" to it.label, AutomationActions.PLACE_ID to it.automationId) } }
            }
        }

        ActionChoice.PLAY, ActionChoice.PAUSE, null -> SettingsGroup {
            GroupRow(title, icon = choice?.icon) { RemoveButton(title, onRemove) }
            if (choice != null) options.music?.Row()
        }
    }
    // What is missing for an app or a place, and for music, is in its row already.
    val said = when (choice) {
        ActionChoice.OPEN_APP -> action.parameters["package"] == null
        ActionChoice.NAVIGATE -> action.parameters["place"] == null
        ActionChoice.PLAY, ActionChoice.PAUSE -> options.music != null
        null -> false
    }
    Hints(if (said) hints.filterNot { it.blocks } else hints)
}

@Composable
private fun AppAction(title: String, chosen: Map<String, String>, apps: List<LaunchableApp>?, onRemove: () -> Unit, onPick: (LaunchableApp) -> Unit) {
    var open by rememberSaveable { mutableStateOf(chosen["package"] == null) }
    var search by rememberSaveable { mutableStateOf("") }
    // The long list closes with the pick, and the app that was picked would be somewhere above.
    val place = remember { BringIntoViewRequester() }
    var picked by remember { mutableStateOf(false) }
    if (picked) LaunchedEffect(Unit) {
        withFrameNanos {}
        place.bringIntoView()
        picked = false
    }
    SettingsGroup(Modifier.bringIntoViewRequester(place)) {
        SettingRow(
            title, icon = ActionChoice.OPEN_APP.icon, detail = chosen["label"] ?: chosen["package"] ?: stringResource(R.string.automation_choose_app),
            end = {
                ExpandMark(open)
                RemoveButton(title, onRemove)
            },
        ) { open = !open }
    }
    if (!open) return
    if (apps == null) {
        Note(stringResource(R.string.automation_loading))
        return
    }
    Field(search, { search = it.take(40) }, stringResource(R.string.automation_find_app), Modifier.fillMaxWidth())
    val found = remember(apps, search) { apps.filter { it.label.contains(search.trim(), ignoreCase = true) } }
    if (found.isEmpty()) Note(stringResource(R.string.automation_no_app))
    SettingsGroup(Modifier.selectableGroup()) {
        found.take(MAX_APPS).forEach { app ->
            ChoiceRow(app.label, selected = app.packageName == chosen["package"]) {
                open = false
                picked = true
                onPick(app)
            }
        }
    }
    if (found.size > MAX_APPS) Note(stringResource(R.string.automation_more_apps))
}

// ------------------------------------------------------------------------------------------------ preview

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

/** The current choice in one row of a [SettingsGroup]; the others open below it and close again with the pick. */
@Composable
internal fun Chooser(
    title: String,
    choices: List<Choice>,
    @DrawableRes icon: Int? = null,
    startOpen: Boolean = false,
    detail: String? = null,
    end: @Composable () -> Unit = {},
    onPick: (Int) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    SettingRow(
        title, icon = icon, detail = detail,
        end = {
            if (choices.isNotEmpty()) ExpandMark(open)
            end()
        },
    ) { open = !open }
    if (open) Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        choices.forEachIndexed { i, c ->
            ChoiceRow(c.title, c.selected, c.icon) {
                open = false
                onPick(i)
            }
        }
    }
}

@Composable
private fun RemoveButton(title: String, onRemove: () -> Unit) =
    IconAction(R.drawable.ic_trash, stringResource(R.string.automation_remove, title), onClick = onRemove)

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
    Field(
        text,
        onValueChange = {
            text = it.take(max)
            visited = true
            onType(text)
        },
        label = label,
        modifier = Modifier.fillMaxWidth().onFocusChanged {
            if (focused && !it.hasFocus) visited = true
            focused = it.hasFocus
        },
        note = wrong?.let { stringResource(it) } ?: hint, error = wrong != null, suffix = suffix,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

/** More rows than this at once are neither read nor quick to draw; the search narrows them. */
private const val MAX_APPS = 40
