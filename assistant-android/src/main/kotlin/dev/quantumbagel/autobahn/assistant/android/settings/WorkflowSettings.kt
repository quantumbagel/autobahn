// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.CONTROL_CORNER
import dev.quantumbagel.autobahn.assistant.android.ui.Title
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.markdown
import dev.quantumbagel.autobahn.assistant.workflow.preview

/** The Memory page's workflows: how to make and use one, and each one to look into, rename, copy as text or forget. */
@Composable
internal fun WorkflowsSection(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    var open by remember { mutableStateOf(emptySet<String>()) }
    Section(stringResource(R.string.assistant_workflows))
    Note(stringResource(R.string.assistant_workflows_voice))

    val problem = state.workflowProblem
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        when {
            state.workflowsUnreadable -> Note(stringResource(R.string.assistant_workflows_unreadable), warning = true)
            // Its workflow is not in the list any more, so there is no better place to say it.
            problem != null && state.workflows.none { it.name == problem.workflow } -> Note(problem.message, warning = true)
        }
    }
    if (state.workflows.isEmpty() && !state.workflowsUnreadable) Note(stringResource(R.string.assistant_workflows_none))
    state.workflows.forEach { workflow ->
        val id = WorkflowBook.key(workflow.name)
        // A draft and an open question stay with their own workflow when the list changes.
        key(id) {
            WorkflowItem(
                workflow,
                open = id in open,
                problem = problem?.takeIf { it.workflow == workflow.name }?.message,
                onToggle = { open = if (id in open) open - id else open + id },
                onRename = { name ->
                    // It stays open under its new name, unless that is another workflow's.
                    val renamed = WorkflowBook.key(name)
                    if (state.workflows.none { WorkflowBook.key(it.name) == renamed }) open = open + renamed
                    onIntent(SettingsIntent.RenameWorkflow(workflow.name, name, workflow))
                },
                onForget = {
                    open = open - id
                    onIntent(SettingsIntent.ForgetWorkflow(workflow.name, workflow))
                },
            )
        }
    }
    // Below the list, so that help never pushes the saved workflows down.
    Disclosure(stringResource(R.string.assistant_workflows_help)) {
        listOf(
            R.string.assistant_workflows_intro, R.string.assistant_workflows_local,
            R.string.assistant_workflows_remember, R.string.assistant_workflows_record,
            R.string.assistant_workflows_cancel, R.string.assistant_workflows_run,
            R.string.assistant_workflows_run_text, R.string.assistant_workflows_alias,
        ).forEach { Note(stringResource(it)) }
    }
}

@Composable
private fun WorkflowItem(
    workflow: Workflow,
    open: Boolean,
    problem: String?,
    onToggle: () -> Unit,
    onRename: (String) -> Unit,
    onForget: () -> Unit,
) {
    var name by remember(workflow) { mutableStateOf(workflow.name) }
    var forgetting by remember(workflow) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WorkflowRow(workflow, open, onToggle)
        if (open) {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BodyText(remember(workflow) { workflow.preview() })
                BodyText(stringResource(R.string.assistant_workflow_references), muted = true)
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.assistant_workflow_name)) },
                supportingText = { Text(stringResource(R.string.assistant_workflow_name_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            BigButton(
                stringResource(R.string.assistant_workflow_rename), null, { onRename(name) }, Modifier.align(Alignment.End),
                enabled = name.isNotBlank() && name != workflow.name,
            )
            WorkflowMarkdown(workflow)
            BigButton(
                stringResource(R.string.assistant_memory_forget), null, { forgetting = true }, Modifier.align(Alignment.End),
                description = stringResource(R.string.assistant_workflow_forget_named, workflow.name),
            )
        }
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            if (problem != null) Note(problem, warning = true)
        }
    }
    if (forgetting) ConfirmForget(
        stringResource(R.string.assistant_workflow_forget_title, workflow.name),
        stringResource(R.string.assistant_workflow_forget_body),
        onDismiss = { forgetting = false },
        onConfirm = onForget,
    )
}

@Composable
private fun WorkflowRow(workflow: Workflow, open: Boolean, onToggle: () -> Unit) {
    val shown = stringResource(if (open) R.string.assistant_workflow_opened else R.string.assistant_workflow_closed)
    val action = stringResource(if (open) R.string.assistant_workflow_close else R.string.assistant_workflow_open)
    val steps = if (workflow.needsText) R.plurals.assistant_workflow_steps_text else R.plurals.assistant_workflow_steps
    Row(
        Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .semantics { stateDescription = shown }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Title(workflow.name)
            BodyText(pluralStringResource(steps, workflow.steps.size, workflow.steps.size), muted = true)
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            painterResource(R.drawable.assistant_ic_chevron),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.rotate(if (open) 90f else 0f),
        )
    }
}

/** The text leaves this page only by the person's own press on Copy. */
@Composable
private fun WorkflowMarkdown(workflow: Workflow) {
    var shown by remember(workflow) { mutableStateOf(false) }
    var copied by remember(workflow) { mutableStateOf<Boolean?>(null) }
    BigButton(
        stringResource(if (shown) R.string.assistant_workflow_markdown_hide else R.string.assistant_workflow_markdown), null,
        {
            shown = !shown
            copied = null
        },
        Modifier.fillMaxWidth(),
    )
    if (!shown) return
    val context = LocalContext.current
    val label = stringResource(R.string.assistant_workflow_clip)
    val markdown = remember(workflow) { workflow.markdown() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Note(stringResource(R.string.assistant_workflow_markdown_note))
        SelectionContainer {
            Text(
                markdown.trimEnd(),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(CONTROL_CORNER))
                    .padding(16.dp),
            )
        }
        BigButton(
            stringResource(R.string.assistant_workflow_copy), null, { copied = copy(context, label, markdown) },
            Modifier.align(Alignment.End),
        )
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            when (copied) {
                true -> Note(stringResource(R.string.assistant_workflow_copied))
                false -> Note(stringResource(R.string.assistant_workflow_copy_failed), warning = true)
                null -> Unit
            }
        }
    }
}

private fun copy(context: Context, label: String, text: String): Boolean = runCatching {
    checkNotNull(context.getSystemService(ClipboardManager::class.java))
        .setPrimaryClip(ClipData.newPlainText(label, text))
}.isSuccess

@Composable
internal fun ConfirmForget(title: String, body: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(body) },
    confirmButton = {
        TextButton(onClick = {
            onDismiss()
            onConfirm()
        }) { Text(stringResource(R.string.assistant_memory_forget)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.assistant_forget_cancel)) } },
)
