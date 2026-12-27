// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The automations, a row each: its name, its state in a word, and when it runs or what is wrong with it. A row opens in
 * place to the whole preview and what can be done with it; one is open at a time. Turning one on approves exactly the
 * preview shown there, so a closed row never offers it.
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
                unfinished.title(), R.drawable.ic_edit, detail = stringResource(R.string.automation_unfinished),
                onClick = onOpenEditor,
            )
            SettingRow(stringResource(R.string.automation_discard), R.drawable.ic_trash, end = {}) { discarding = true }
        }
    }
    PrimaryButton(
        stringResource(R.string.automation_new), icon = R.drawable.ic_add, enabled = !ui.loading,
        onClick = { ask(AutomationIntent.New()) },
    )

    if (ui.loading) Body(stringResource(R.string.automations_loading), muted = true)
    else if (ui.rules.isEmpty()) Body(stringResource(R.string.automations_none), muted = true)
    val (toReview, reviewed) = ui.rules.sortedBy { it.name.lowercase() }.partition { it.state == ApprovalState.UNAPPROVED }
    val item: @Composable (RuleRow) -> Unit = { row ->
        key(row.id) {
            RuleItem(
                row, open = openRule == row.id,
                message = ui.message.takeIf { besideRule }, saveProblem = ui.saveProblem.takeIf { besideRule },
                dryRun = ui.dryRun.takeIf { ui.dryRunRule == row.id },
                onToggle = {
                    openRule = row.id.takeIf { it != openRule }
                    // In a car nothing else brings what it waits for up to date.
                    host.refreshAutomations()
                },
                onIntent = host::onAutomationIntent,
                onEdit = ::ask,
            )
        }
    }
    if (toReview.isNotEmpty()) {
        SectionTitle(stringResource(R.string.automations_to_review))
        toReview.forEach { item(it) }
    }
    if (reviewed.isNotEmpty()) {
        SectionTitle(stringResource(R.string.automations_yours))
        reviewed.forEach { item(it) }
    }
    Body(stringResource(R.string.automations_about), muted = true)

    val examples: @Composable ColumnScope.() -> Unit = {
        AutomationChoices.templates.forEach { t ->
            SettingRow(stringResource(t.title), t.icon, enabled = !ui.loading) { ask(AutomationIntent.New(t.draft)) }
        }
    }
    if (ui.rules.isEmpty()) {
        SectionTitle(stringResource(R.string.automation_examples))
        SettingsGroup(content = examples)
    } else {
        FoldGroup(stringResource(R.string.automation_examples), content = examples)
    }
    if (talkEnabled) Body(stringResource(R.string.automations_ask), muted = true)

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
    onCard: Boolean = false,
) {
    message?.let { Notice(it) }
    if (problem == null) return
    val reason = storeReason(problem.failure)
    Notice(
        if (problem.inEffect) stringResource(R.string.automations_not_saved_in_effect, problem.ruleName, reason)
        else stringResource(R.string.automations_not_saved, problem.ruleName, reason),
    )
    SecondaryButton(stringResource(R.string.automations_retry), onClick = { onIntent(problem.retry) }, onCard = onCard)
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.automation_replace_title)) },
        text = { Text(stringResource(R.string.automation_replace_body, name)) },
        confirmButton = { TextButton(onClick = onDiscard) { Text(stringResource(R.string.automation_discard)) } },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.automation_keep_editing)) } },
    )
}

@Composable
private fun RuleItem(
    row: RuleRow,
    open: Boolean,
    message: String?,
    saveProblem: SaveProblem?,
    dryRun: String?,
    onToggle: () -> Unit,
    onIntent: (AutomationIntent) -> Unit,
    onEdit: (AutomationIntent) -> Unit,
) {
    SettingsGroup {
        SettingRow(
            row.name, value = stringResource(AutomationChoices.stateLabel(row.state)),
            detail = if (open) null else row.trouble ?: row.preview.trigger, warning = row.trouble != null,
            end = { ExpandMark(open) }, onClick = onToggle,
        )
        if (open) RuleDetails(row, message, saveProblem, dryRun, onIntent, onEdit)
    }
}

/** An open rule: all it does and what stands in its way, then its switch or its approval, its runs, and the rest. */
@Composable
private fun RuleDetails(
    row: RuleRow,
    message: String?,
    saveProblem: SaveProblem?,
    dryRun: String?,
    onIntent: (AutomationIntent) -> Unit,
    onEdit: (AutomationIntent) -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var activity by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    val unapproved = row.state == ApprovalState.UNAPPROVED
    Panel {
        PreviewLines(row.preview)
        row.preview.problems.forEach { Notice(it) }
        ChangeResult(message, saveProblem, onIntent, onCard = true)
        if (unapproved) {
            val approve = stringResource(R.string.automations_approve)
            val spoken = stringResource(R.string.automations_action_on, approve, row.name)
            SecondaryButton(
                approve,
                onClick = { onIntent(AutomationIntent.Approve(row.id, row.preview.fingerprint)) },
                modifier = Modifier.semantics { contentDescription = spoken },
                enabled = row.preview.problems.isEmpty(),
                icon = R.drawable.ic_check,
                onCard = true,
            )
        }
    }
    if (!unapproved) {
        val on = row.state == ApprovalState.APPROVED
        SwitchRow(
            stringResource(R.string.automations_run), on,
            detail = if (on) null else stringResource(R.string.automations_paused_detail),
        ) { onIntent(if (it) AutomationIntent.Resume(row.id) else AutomationIntent.Pause(row.id)) }
    }

    val locale = LocalLocale.current.platformLocale
    SettingRow(
        stringResource(R.string.automations_activity), R.drawable.ic_clock,
        detail = if (activity) null else row.history.firstOrNull()?.said(locale) ?: stringResource(R.string.automations_never_ran),
        end = { ExpandMark(activity) },
    ) { activity = !activity }
    if (activity) Panel {
        row.now.forEach { Body(it) }
        row.history.forEach { Body(it.said(locale), muted = true) }
        if (row.history.isEmpty()) Body(stringResource(R.string.automations_never_ran), muted = true)
    }

    RuleAction(stringResource(R.string.automation_edit), row.name, R.drawable.ic_edit) {
        onEdit(AutomationIntent.Edit(row.id))
    }
    SettingRow(stringResource(R.string.automations_more), R.drawable.ic_more, end = { ExpandMark(more) }) { more = !more }
    if (more) {
        RuleAction(stringResource(R.string.automation_duplicate), row.name) { onEdit(AutomationIntent.Duplicate(row.id)) }
        row.drives.forEach { drive ->
            RuleAction(
                stringResource(R.string.automations_try_on, drive), row.name,
                detail = stringResource(R.string.automations_try_detail),
            ) { onIntent(AutomationIntent.DryRun(row.id, drive)) }
        }
        if (dryRun != null) Panel { Body(dryRun, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (row.drivesLack.isNotEmpty()) Panel {
            Body(stringResource(R.string.automations_try_lacks, row.drivesLack.joinToString(", ")), muted = true)
        }
        RuleAction(stringResource(R.string.automations_delete), row.name, R.drawable.ic_trash) { confirmDelete = true }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.automations_delete_title, row.name)) },
            text = { Text(stringResource(R.string.automations_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onIntent(AutomationIntent.Delete(row.id))
                }) { Text(stringResource(R.string.automations_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** "24 Dec 2026, 08:00 · Ran when you parked." */
private fun PastRun.said(locale: Locale): String = listOfNotNull(atMs?.let { dated(it, locale) }, text).joinToString(" · ")

/** Text between the rows of a [SettingsGroup], on the same ground. */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(LocalPalette.current.surfaceRaised.toColor()).padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space1),
        content = content,
    )
}

/** A row that does something with the rule called [name], which a screen reader hears with it. */
@Composable
private fun RuleAction(
    text: String,
    name: String,
    @DrawableRes icon: Int? = null,
    detail: String? = null,
    onClick: () -> Unit,
) {
    val spoken = listOfNotNull(stringResource(R.string.automations_action_on, text, name), detail).joinToString(". ")
    GroupRow(
        text, Modifier.clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = spoken },
        icon, detail = detail,
    )
}
