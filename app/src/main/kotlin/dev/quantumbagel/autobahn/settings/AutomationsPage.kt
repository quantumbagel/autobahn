// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.talk.AutomationIntent
import dev.quantumbagel.autobahn.talk.AutomationsUi
import dev.quantumbagel.autobahn.talk.EditorUi
import dev.quantumbagel.autobahn.talk.PastRun
import dev.quantumbagel.autobahn.talk.RuleRow
import dev.quantumbagel.autobahn.talk.SaveProblem
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.FromTo
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.Question
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.Toggle
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.UnusableRule
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The automations, a row each: its name, how it went the last time or what is wrong with it, and its switch. A row opens in
 * place to all it does and what can be done with it; one is open at a time.
 */
@Composable
fun AutomationsPage(container: AppContainer, onOpenEditor: () -> Unit) {
    val host = container.assistant
    val ui by host.automations.collectAsState()
    val talkEnabled by host.enabled.collectAsState()
    LaunchedEffect(Unit) { host.refreshAutomations() }
    // What replaces an unfinished automation waits for a yes.
    var replacing by remember { mutableStateOf<AutomationIntent?>(null) }
    var discarding by remember { mutableStateOf(false) }
    var openRule by rememberSaveable { mutableStateOf<String?>(null) }
    val unfinished = ui.editor?.takeIf { it.changed }

    fun open(intent: AutomationIntent) {
        host.onAutomationIntent(intent)
        onOpenEditor()
    }

    fun ask(intent: AutomationIntent) {
        if (unfinished == null) open(intent) else replacing = intent
    }

    StoreProblems(ui)
    // What became of a change is said in the rule it was made in, while that is open; else here.
    val besideRule = ui.about != null && ui.about == openRule && ui.rules.any { it.id == ui.about }
    if (!besideRule) ChangeResult(ui.message, ui.saveProblem, host::onAutomationIntent)
    if (ui.saveProblem == null && ui.unsaved) {
        Notice(stringResource(R.string.automations_unsaved))
        SecondaryButton(
            stringResource(R.string.automations_retry),
            onClick = { host.onAutomationIntent(AutomationIntent.SaveAgain) },
        )
    }

    if (unfinished != null) {
        SettingsGroup {
            SettingRow(
                unfinished.title(), icon = R.drawable.ic_edit, detail = stringResource(R.string.automation_unfinished),
                onClick = onOpenEditor,
            )
            SettingRow(stringResource(R.string.automation_discard), icon = R.drawable.ic_trash, end = {}) { discarding = true }
        }
    }
    val examples: @Composable ColumnScope.() -> Unit = {
        AutomationChoices.templates.forEach { t ->
            SettingRow(stringResource(t.title), enabled = !ui.loading, leading = { FromTo(t.icon, t.does) }) { ask(AutomationIntent.New(t.draft)) }
        }
    }
    PrimaryButton(
        stringResource(R.string.automation_new), { ask(AutomationIntent.New()) }, Modifier.fillMaxWidth(), enabled = !ui.loading, icon = R.drawable.ic_add,
    )
    if (ui.loading) Note(stringResource(R.string.automations_loading))
    else if (ui.rules.isEmpty()) {
        SectionTitle(stringResource(R.string.automation_examples))
        SettingsGroup(inset = FROM_TO_ROWS, content = examples)
    }
    val music = musicAccess(container)
    if (ui.rules.isNotEmpty() || ui.unusable.isNotEmpty()) SectionTitle(stringResource(R.string.automations_yours))
    ui.rules.sortedBy { it.name.lowercase() }.forEach { row ->
        key(row.id, row.rule.instanceId) {
            RuleItem(
                row, open = openRule == row.id, music,
                message = ui.message.takeIf { besideRule }, saveProblem = ui.saveProblem.takeIf { besideRule },
                onOpen = {
                    openRule = row.id.takeIf { _ -> it }
                    // In a car nothing else brings what it waits for up to date.
                    host.refreshAutomations()
                },
                onIntent = host::onAutomationIntent,
                onEdit = ::ask,
            )
        }
    }
    ui.unusable.forEachIndexed { i, rule -> key(i, rule.name) { UnusableItem(rule) { host.onAutomationIntent(AutomationIntent.Forget(rule)) } } }
    if (ui.rules.isNotEmpty()) SettingsGroup { FoldRow(stringResource(R.string.automation_examples), icon = R.drawable.ic_bolt, content = examples) }
    Note(stringResource(R.string.automations_about))
    if (talkEnabled) Note(stringResource(R.string.automations_ask))

    replacing?.let { intent ->
        DiscardQuestion(
            unfinished?.title().orEmpty(),
            onDiscard = {
                replacing = null
                open(intent)
            },
            onKeep = {
                replacing = null
                onOpenEditor()
            },
            onDismiss = { replacing = null },
        )
    }
    if (discarding) DiscardQuestion(
        unfinished?.title().orEmpty(),
        onDiscard = {
            discarding = false
            host.onAutomationIntent(AutomationIntent.DiscardDraft)
        },
        onKeep = {
            discarding = false
            onOpenEditor()
        },
        onDismiss = { discarding = false },
    )
}

/** A day and time in the person's own format: "24 Dec 2026, 08:00". */
internal fun dated(atMs: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(zone)
        .format(Instant.ofEpochMilli(atMs))

@Composable
internal fun EditorUi.title(): String =
    draft.name.ifBlank { suggestedName }.ifBlank { stringResource(R.string.automation_new) }

/** What was found when the files were read, one sentence each, the technical words one step away. */
@Composable
private fun StoreProblems(ui: AutomationsUi) {
    ui.rulesFile?.let {
        if (it.keptAside) {
            Notice(stringResource(R.string.automations_file_problem))
            DetailsStep(it.detail)
        } else {
            Notice(stringResource(R.string.automations_file_problem_left))
            DetailsStep(stringResource(R.string.automations_file_problem_left_more, it.detail))
        }
    }
    ui.runHistory?.let {
        val keptAs = it.keptAs
        if (keptAs != null) {
            Notice(stringResource(R.string.automations_history_kept))
            DetailsStep(stringResource(R.string.automations_history_kept_more, keptAs, it.detail))
        } else {
            Notice(stringResource(R.string.automations_history_left))
            DetailsStep(stringResource(R.string.automations_history_left_more, it.detail))
        }
    }
}

/** Why the last change was refused, or what it came to when it did not reach the disk, with Retry. */
@Composable
internal fun ChangeResult(
    message: String?,
    problem: SaveProblem?,
    onIntent: (AutomationIntent) -> Unit,
) {
    message?.let { Notice(it) }
    if (problem == null) return
    val reason = storeReason(problem.failure)
    Notice(
        if (problem.inEffect) stringResource(R.string.automations_not_saved_in_effect, problem.ruleName, reason)
        else stringResource(R.string.automations_not_saved, problem.ruleName, reason),
    )
    SecondaryButton(stringResource(R.string.automations_retry), onClick = { onIntent(problem.retry) })
}

/** Why the automations file could not be written, in a few words for the sentences above. */
@Composable
private fun storeReason(failure: StoreFailure): String = when (failure.kind) {
    StoreFailure.Kind.NO_SPACE -> stringResource(R.string.automations_store_no_space)
    StoreFailure.Kind.NOT_PERMITTED -> stringResource(R.string.automations_store_not_permitted)
    StoreFailure.Kind.UNREADABLE -> stringResource(R.string.automations_store_unreadable)
    StoreFailure.Kind.IO -> stringResource(R.string.automations_store_io)
}

/** Asked before an automation nobody saved is thrown away. */
@Composable
internal fun DiscardQuestion(name: String, onDiscard: () -> Unit, onKeep: () -> Unit, onDismiss: () -> Unit = onKeep) {
    Question(
        stringResource(R.string.automation_replace_title), stringResource(R.string.automation_replace_body, name),
        confirm = stringResource(R.string.automation_discard), dismiss = stringResource(R.string.automation_keep_editing),
        onConfirm = onDiscard, onDismiss = onKeep, onAway = onDismiss, deletes = true,
    )
}

@Composable
private fun RuleItem(
    row: RuleRow,
    open: Boolean,
    music: MusicAccess?,
    message: String?,
    saveProblem: SaveProblem?,
    onOpen: (Boolean) -> Unit,
    onIntent: (AutomationIntent) -> Unit,
    onEdit: (AutomationIntent) -> Unit,
) {
    val on = row.state == ApprovalState.APPROVED
    val locale = LocalLocale.current.platformLocale
    val said = stringResource(if (open) R.string.row_open else R.string.row_closed)
    SettingsGroup {
        SettingRow(
            row.name, Modifier.semantics { stateDescription = said }, detail = if (open) null else row.trouble ?: row.said(locale), warning = row.trouble != null, leading = {
                val does = row.rule.actions.firstOrNull()?.let(ActionChoice::of)?.icon ?: R.drawable.ic_bolt
                FromTo(TriggerChoice.of(row.rule.trigger).icon, does)
            },
            end = {
                RuleSwitch(row.name, on) { turnOn ->
                    onIntent(if (turnOn) AutomationIntent.TurnOn(row.id, row.preview.fingerprint) else AutomationIntent.Pause(row.id))
                    // What keeps it off is in the open row, with what to do about it.
                    if (turnOn && row.preview.problems.isNotEmpty()) onOpen(true)
                }
            },
            onClick = { onOpen(!open) },
        )
        if (open) RuleDetails(row, music, message, saveProblem, onIntent, onEdit)
    }
}

/** How it went the last time. One that was never turned on says what it does instead, because its switch is the yes to that. */
@Composable
private fun RuleRow.said(locale: Locale): String {
    if (state == ApprovalState.UNAPPROVED) return preview.run { listOf(trigger) + conditions + actions }.joinToString(". ", postfix = ".")
    val last = lastRun ?: return stringResource(R.string.automations_never_ran)
    val at = last.atMs?.let { dated(it, locale) }
    return if (last.ran && at != null) stringResource(R.string.automations_last_ran, at) else last.said(locale)
}

/** The switch of the rule called [name], a target of its own beside the row that opens it. */
@Composable
private fun RuleSwitch(name: String, on: Boolean, onChange: (Boolean) -> Unit) = Box(
    Modifier.defaultMinSize(Dash.TARGET, Dash.TARGET).clip(Dash.control).toggleable(on, role = Role.Switch, onValueChange = onChange)
        .semantics { contentDescription = name },
    contentAlignment = Alignment.Center,
) { Toggle(on) }

/** One from the file that this version can't use: kept for one that can, or deleted. */
@Composable
private fun UnusableItem(rule: UnusableRule, onDelete: () -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    val name = rule.name ?: stringResource(R.string.automations_nameless)
    val delete = stringResource(R.string.automations_action_on, stringResource(R.string.automations_delete), name)
    SettingsGroup {
        GroupRow(name, icon = R.drawable.ic_bolt, detail = stringResource(R.string.automations_unusable), warning = true) {
            IconAction(R.drawable.ic_trash, delete) { confirmDelete = true }
        }
    }
    if (confirmDelete) DeleteQuestion(name, { confirmDelete = false }, onDelete)
}

@Composable
private fun DeleteQuestion(name: String, close: () -> Unit, onDelete: () -> Unit) = Question(
    stringResource(R.string.automations_delete_title, name), stringResource(R.string.automations_delete_body),
    confirm = stringResource(R.string.automations_delete), dismiss = stringResource(R.string.action_cancel),
    onConfirm = {
        close()
        onDelete()
    },
    onDismiss = close, deletes = true,
)

/** An open rule: all it does and what stands in its way, and how it went the last time. */
@Composable
private fun RuleDetails(
    row: RuleRow,
    music: MusicAccess?,
    message: String?,
    saveProblem: SaveProblem?,
    onIntent: (AutomationIntent) -> Unit,
    onEdit: (AutomationIntent) -> Unit,
) {
    var confirmDelete by remember(row.rule) { mutableStateOf(false) }
    Panel {
        PreviewLines(row.preview)
        // Turning it on was refused for the same reason.
        (row.preview.problems + listOfNotNull(message)).distinct().forEach { Notice(it) }
        ChangeResult(null, saveProblem, onIntent)
    }
    if (row.rule.actions.any { ActionChoice.of(it).let { does -> does == ActionChoice.PLAY || does == ActionChoice.PAUSE } }) music?.Row()
    val locale = LocalLocale.current.platformLocale
    Panel {
        row.now.forEach { Body(it) }
        Body(row.lastRun?.said(locale) ?: stringResource(R.string.automations_never_ran), muted = true)
    }
    RuleAction(stringResource(R.string.automation_edit), row.name, R.drawable.ic_edit) { onEdit(AutomationIntent.Edit(row.id)) }
    RuleAction(stringResource(R.string.automations_delete), row.name, R.drawable.ic_trash, deletes = true) { confirmDelete = true }

    if (confirmDelete) DeleteQuestion(row.name, { confirmDelete = false }) { onIntent(AutomationIntent.Delete(row.id)) }
}

/** "24 Dec 2026, 08:00 · Ran when you parked." */
private fun PastRun.said(locale: Locale): String = listOfNotNull(atMs?.let { dated(it, locale) }, text).joinToString(" · ")

/** Text between the rows of a [SettingsGroup], on the same ground. */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(LocalPalette.current.surface.toColor()).padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space1),
        content = content,
    )
}

/** A row that does something with the rule called [name], which a screen reader hears with it. */
@Composable
private fun RuleAction(text: String, name: String, @DrawableRes icon: Int, deletes: Boolean = false, onClick: () -> Unit) {
    val spoken = stringResource(R.string.automations_action_on, text, name)
    GroupRow(
        text, Modifier.clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = spoken }, icon, deletes = deletes,
    )
}
