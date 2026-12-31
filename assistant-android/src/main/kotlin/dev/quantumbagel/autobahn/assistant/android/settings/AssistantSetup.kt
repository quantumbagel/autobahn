// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.failureText
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Says that the saved model has shut down, or when it will, and offers the one to use instead. Nothing changes without the
 * press, which saves and tests like the form does ([SettingsIntent.Connect]).
 */
@Composable
internal fun RetiredModelNotice(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val saved = state.settings.provider
    val retirement = saved.retirement?.takeIf { state.taskConfigured } ?: return
    Note(
        if (LocalDate.now().isAfter(retirement.lastDay)) stringResource(R.string.assistant_model_shut_down, saved.model)
        else stringResource(
            R.string.assistant_model_shuts_down, saved.model,
            retirement.lastDay.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)),
        ),
        warning = true,
    )
    Note(stringResource(R.string.assistant_model_instead, retirement.replacement))
    BigButton(
        stringResource(
            if (state.settings.enabled) R.string.assistant_model_switch else R.string.assistant_model_switch_on,
            retirement.replacement,
        ),
        null, { onIntent(SettingsIntent.Connect(saved.endpoint, retirement.replacement, key = "")) }, Modifier.fillMaxWidth(),
        enabled = !state.testing && !state.testingTools,
    )
}

/**
 * Everything the assistant needs, on one screen, in three steps for somebody who never heard of a key: the service, which nobody chooses but
 * the person, a link to where its key is made, the key, and one button
 * that saves, tests and turns it on ([SettingsIntent.Connect]). The model and the address are under Advanced, filled in
 * for the services in the list. The typed key lives in plain `remember` only, never in saved state.
 */
@Composable
internal fun AssistantSetup(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val saved = state.settings.provider
    val vault = state.credentials[CredentialField.PROVIDER_KEY] ?: VaultState.Empty
    val start = TaskPreset.forEndpoint(saved.endpoint)
    var preset by remember(saved.endpoint) { mutableStateOf(start) }
    var custom by remember(saved.endpoint) { mutableStateOf(if (start == TaskPreset.CUSTOM) saved.endpoint else "") }
    var model by remember(saved.endpoint, saved.model) {
        mutableStateOf(saved.model.ifBlank { start?.takeIf { it != TaskPreset.CUSTOM }?.suggestions?.first().orEmpty() })
    }
    var key by remember(vault, preset) { mutableStateOf("") }
    var advanced by remember { mutableStateOf(start == TaskPreset.CUSTOM) }
    // Once something is saved, the choice and the key are closed rows that say what is in use.
    var choosing by remember { mutableStateOf(false) }
    var replacing by remember(vault) { mutableStateOf(false) }
    RetiredModelNotice(state, onIntent)

    val providers: @Composable () -> Unit = {
        Choices {
            TaskPreset.entries.forEach { option ->
                RadioRow(stringResource(option.label()), preset == option, stringResource(option.terms())) {
                    if (preset != option) {
                        preset = option
                        model = when {
                            option == start && saved.model.isNotBlank() -> saved.model
                            option == TaskPreset.CUSTOM -> ""
                            else -> option.suggestions.first()
                        }
                        if (option == TaskPreset.CUSTOM) advanced = true
                    }
                }
            }
        }
    }
    if (state.taskConfigured) {
        Disclosure(
            stringResource(R.string.assistant_setup_who), preset?.let { stringResource(it.label()) }, choosing, { choosing = !choosing },
        ) { providers() }
    } else {
        Note(stringResource(R.string.assistant_setup_intro))
        Section(stringResource(R.string.assistant_setup_step_provider))
        Note(stringResource(R.string.assistant_setup_not_sure))
        providers()
    }

    val chosen = preset ?: return
    val address = chosen.endpoint ?: custom
    val moved = saved.endpoint.isNotBlank() && address.trim() != saved.endpoint.trim()
    val configured = vault is VaultState.Configured && !moved
    if (EndpointPolicy.isGoogle(address)) GoogleFreeTier()

    val problem = state.credentialProblem?.takeIf { it.first == CredentialField.PROVIDER_KEY }?.second
    val keyEntry: @Composable (page: String?) -> Unit = { page ->
        KeyEntry(
            key, problem, page,
            onRemove = { onIntent(SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY)) }.takeIf { vault != VaultState.Empty },
        ) { key = it }
    }
    if (configured) {
        Disclosure(
            stringResource(R.string.assistant_setup_key),
            stringResource(R.string.assistant_key_set, (vault as VaultState.Configured).masked),
            replacing || problem != null, { replacing = !replacing },
        ) { keyEntry(chosen.keyPage) }
    } else {
        Section(stringResource(R.string.assistant_setup_step_key))
        when {
            moved && vault != VaultState.Empty -> Note(stringResource(R.string.assistant_setup_new_key), warning = true)
            vault == VaultState.Unreadable -> Note(stringResource(R.string.assistant_key_unreadable), warning = true)
            // Who runs a server of their own made its key.
            chosen != TaskPreset.CUSTOM -> Note(stringResource(R.string.assistant_setup_key_detail))
        }
        Note(stringResource(chosen.steps()))
        if (vault is VaultState.RemovalUnverified) {
            Note(stringResource(R.string.assistant_key_removal_unverified), warning = true)
        }
        chosen.keyPage?.let { WebPage(it, R.string.assistant_setup_get_key) }
        Section(stringResource(R.string.assistant_setup_step_paste))
        keyEntry(null)
    }

    val error = endpointError(state.endpointProblems[EndpointField.PROVIDER])
    @Composable
    fun Advanced() = Disclosure(
        stringResource(R.string.assistant_setup_advanced),
        model.ifBlank { stringResource(R.string.assistant_setup_model_missing) },
        advanced, { advanced = !advanced },
    ) {
        if (chosen == TaskPreset.CUSTOM) Note(stringResource(R.string.assistant_setup_custom))
        OutlinedTextField(
            value = address, onValueChange = { custom = it }, readOnly = chosen != TaskPreset.CUSTOM, singleLine = true,
            label = { Text(stringResource(R.string.assistant_provider_endpoint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            isError = error != null, supportingText = error?.let { { Text(it) } }, modifier = Modifier.fillMaxWidth(),
        )
        QueryCredentialWarning(address)
        Section(stringResource(R.string.assistant_setup_model))
        Note(stringResource(R.string.assistant_task_suggestions))
        Choices { chosen.suggestions.forEach { id -> RadioRow(id, model == id, modelNote(id)?.let { stringResource(it) }) { model = id } } }
        OutlinedTextField(
            value = model, onValueChange = { model = it }, singleLine = true,
            label = { Text(stringResource(R.string.assistant_setup_model_id)) },
            supportingText = if (model.isBlank()) ({ Text(stringResource(R.string.assistant_setup_model_missing)) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(stringResource(R.string.assistant_provider_streaming), null, saved.streaming) {
            onIntent(SettingsIntent.SetStreaming(it))
        }
        // It runs on the Provider page only, so it is not offered while the main page sets things up.
        if (state.page == SettingsPage.PROVIDER && state.taskConfigured && !moved && model == saved.model) {
            ToolTest(state, onIntent)
        }
    }
    // Only a server of their own needs it before it can work.
    if (chosen == TaskPreset.CUSTOM) Advanced()

    Note(stringResource(R.string.assistant_ui_test_sends, stringResource(if (chosen == TaskPreset.CUSTOM) R.string.assistant_task_custom_named else chosen.label())))
    val missing = when {
        address.isBlank() -> R.string.assistant_endpoint_blank
        model.isBlank() -> R.string.assistant_setup_model_missing
        key.isBlank() && !configured -> R.string.assistant_ui_need_key
        else -> null
    }
    BigButton(
        stringResource(
            when {
                state.testing -> R.string.assistant_testing
                state.settings.enabled -> R.string.assistant_setup_again
                else -> R.string.assistant_setup_go
            },
        ),
        null, { onIntent(SettingsIntent.Connect(address, model, key)) }, Modifier.fillMaxWidth(), primary = true,
        enabled = !state.testing && !state.testingTools && missing == null,
    )
    if (missing != null && !state.testing) Note(stringResource(missing))
    Announced {
        // An address hidden under Advanced must not hide what is wrong with it.
        if (!advanced && error != null) Note(error, warning = true)
        // The last failure is still true on the next visit, but only for what is saved.
        val result = state.testResult ?: state.lastTestFailure.takeUnless { state.testing || moved }
        when {
            state.testing -> Note(stringResource(R.string.assistant_testing))
            result == ConnectionTestResult.Ok ->
                Note(stringResource(if (state.settings.enabled) R.string.assistant_setup_done else R.string.assistant_test_ok))

            result != null -> {
                Note(stringResource(testResultText(result)), warning = true)
                testResultStatus(result)?.let { Note(stringResource(R.string.assistant_test_details, it)) }
                if (!state.settings.enabled) Note(stringResource(R.string.assistant_setup_saved_not_on))
            }
        }
    }
    if (chosen != TaskPreset.CUSTOM) Advanced()
}

/** Where a key comes from ([page]), the field for it and, when one is stored, the way to remove it. [draft] is never saved state. */
@Composable
internal fun KeyEntry(
    draft: String,
    problem: SecretProblem?,
    page: String?,
    onRemove: (() -> Unit)? = null,
    onDraft: (String) -> Unit,
) {
    val context = LocalContext.current
    var nothingToPaste by remember(page) { mutableStateOf(false) }
    if (page != null) WebPage(page, R.string.assistant_setup_get_key)
    OutlinedTextField(
        value = draft,
        onValueChange = {
            nothingToPaste = false
            onDraft(it)
        },
        singleLine = true,
        label = { Text(stringResource(R.string.assistant_setup_paste_field)) },
        isError = problem != null, supportingText = problem?.let { { Text(stringResource(secretText(it))) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    BigButton(
        stringResource(R.string.assistant_setup_paste), null,
        {
            val text = pasted(context)
            nothingToPaste = text == null
            if (text != null) onDraft(text)
        },
        Modifier.fillMaxWidth(),
    )
    Announced { if (nothingToPaste) Note(stringResource(R.string.assistant_ui_paste_empty), warning = true) }
    Note(stringResource(R.string.assistant_key_storage))
    if (onRemove != null) BigButton(stringResource(R.string.assistant_key_remove), null, onRemove, Modifier.fillMaxWidth())
}

/** Opens a service's own page in the browser, and says where that is. */
@Composable
internal fun WebPage(url: String, label: Int) {
    val browser = LocalUriHandler.current
    var failed by remember(url) { mutableStateOf(false) }
    val site = url.removePrefix("https://")
    BigButton(
        stringResource(label), null,
        // The handler throws where no app opens web pages.
        { failed = runCatching { browser.openUri(url) }.isFailure }, Modifier.fillMaxWidth(),
    )
    Note(
        stringResource(if (failed) R.string.assistant_setup_no_browser else R.string.assistant_setup_get_key_at, site),
        warning = failed,
    )
}

/** One question that needs a tool, for a model nobody has tried here yet. */
@Composable
private fun ToolTest(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    BigButton(
        stringResource(if (state.testingTools) R.string.assistant_testing else R.string.assistant_test_tools), null,
        { onIntent(SettingsIntent.TestTools) }, Modifier.fillMaxWidth(),
        enabled = state.settings.enabled && state.canTestTask,
    )
    Note(stringResource(R.string.assistant_test_tools_sends))
    state.toolCheck?.let { check ->
        if (check.failure != null) Note(stringResource(failureText(check.failure)), warning = true)
        else Note(
            stringResource(if (check.matched) R.string.assistant_tools_ok else R.string.assistant_tools_missing, check.elapsedMs),
            warning = !check.matched,
        )
    }
}

internal fun secretText(problem: SecretProblem): Int = when (problem) {
    SecretProblem.BLANK -> R.string.assistant_secret_blank
    SecretProblem.CONTAINS_WHITESPACE -> R.string.assistant_secret_whitespace
    SecretProblem.TOO_LONG -> R.string.assistant_secret_too_long
    SecretProblem.STORAGE -> R.string.assistant_secret_storage
}

/** The clipboard's text without the line break or space a copied key often ends in. Read only on the person's press. */
private fun pasted(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
    return clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}
