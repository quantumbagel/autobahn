// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.Field
import dev.quantumbagel.autobahn.assistant.android.ui.Stop
import dev.quantumbagel.autobahn.assistant.android.ui.StopState
import dev.quantumbagel.autobahn.assistant.gate.Grant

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
    // Once made, the choice and the key are closed rows that say what is in use.
    var choosing by remember { mutableStateOf(false) }
    var replacing by remember(vault) { mutableStateOf(false) }

    val providers: @Composable () -> Unit = {
        Choices {
            TaskPreset.entries.forEach { option ->
                val searches = stringResource(if (option.searchModel != null) R.string.assistant_terms_searches else R.string.assistant_terms_no_search)
                RadioRow(stringResource(option.label()), preset == option, "${stringResource(option.terms())} $searches") {
                    choosing = false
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
        val made = preset
        Stop(1, stringResource(R.string.assistant_setup_step_provider), if (made == null) StopState.NOW else StopState.DONE) {
            if (made == null) {
                Note(stringResource(R.string.assistant_setup_not_sure))
                providers()
            } else {
                Disclosure(stringResource(made.label()), stringResource(made.terms()), choosing, { choosing = !choosing }) { providers() }
                if (EndpointPolicy.isGoogle(made.endpoint ?: custom)) GoogleFreeTier()
            }
        }
        if (made == null) {
            Stop(2, stringResource(R.string.assistant_setup_step_key), StopState.LATER)
            Stop(3, stringResource(R.string.assistant_setup_step_paste), StopState.LATER, last = true)
        }
    }

    val chosen = preset ?: return
    val address = chosen.endpoint ?: custom
    val moved = saved.endpoint.isNotBlank() && address.trim() != saved.endpoint.trim()
    val configured = vault is VaultState.Configured && !moved
    if (state.taskConfigured && EndpointPolicy.isGoogle(address)) GoogleFreeTier()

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
            stringResource(R.string.assistant_key_set, vault.masked),
            replacing || problem != null, { replacing = !replacing },
        ) { keyEntry(chosen.keyPage) }
    } else {
        // With a key in the field the one before it is done, wherever it came from.
        val has = key.isNotBlank()
        Stop(2, stringResource(R.string.assistant_setup_step_key), if (has) StopState.DONE else StopState.NOW) {
            when {
                moved && vault != VaultState.Empty -> Note(stringResource(R.string.assistant_setup_new_key), warning = true)
                vault == VaultState.Unreadable -> Note(stringResource(R.string.assistant_key_unreadable), warning = true)
                // Who runs a server of their own made its key.
                chosen != TaskPreset.CUSTOM -> Note(stringResource(R.string.assistant_setup_key_detail))
            }
            Note(stringResource(chosen.steps()))
            if (vault is VaultState.RemovalUnverified) Note(stringResource(R.string.assistant_key_removal_unverified), warning = true)
            chosen.keyPage?.let { WebPage(it, R.string.assistant_setup_get_key) }
        }
        Stop(3, stringResource(R.string.assistant_setup_step_paste), if (has) StopState.NOW else StopState.LATER, last = true) { keyEntry(null) }
    }

    val error = endpointError(state.endpointProblems[EndpointField.PROVIDER])
    @Composable
    fun Advanced() = Disclosure(
        stringResource(R.string.assistant_setup_advanced),
        model.ifBlank { stringResource(R.string.assistant_setup_model_missing) },
        advanced, { advanced = !advanced },
    ) {
        if (chosen == TaskPreset.CUSTOM) Note(stringResource(R.string.assistant_setup_custom))
        Field(
            address, { custom = it }, stringResource(R.string.assistant_provider_endpoint), Modifier.fillMaxWidth(),
            note = error, error = error != null, readOnly = chosen != TaskPreset.CUSTOM,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        )
        QueryCredentialWarning(address)
        Section(stringResource(R.string.assistant_setup_model))
        Note(stringResource(R.string.assistant_task_suggestions))
        Choices { chosen.suggestions.forEach { id -> RadioRow(id, model == id, modelNote(id)?.let { stringResource(it) }) { model = id } } }
        Field(
            model, { model = it }, stringResource(R.string.assistant_setup_model_id), Modifier.fillMaxWidth(),
            note = if (model.isBlank()) stringResource(R.string.assistant_setup_model_missing) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        )
    }
    // Only a server of their own needs it before it can work.
    if (chosen == TaskPreset.CUSTOM) Advanced()

    val provider = providerName(address) ?: stringResource(R.string.assistant_task_custom_named)
    Note(stringResource(R.string.assistant_setup_sharing))
    val allowed = state.privateData.count { it !in state.settings.onPhone }
    Disclosure(
        stringResource(R.string.assistant_setup_choose_data),
        stringResource(R.string.assistant_setup_data_count, allowed, state.privateData.size),
    ) { SharingChoices(state, onIntent) }
    val screens = state.settings.grants.values.count { Grant.SHARE_SCREEN in it }
    if (screens > 0) Note(pluralStringResource(R.plurals.assistant_setup_screens, screens, screens, provider))
    Note(stringResource(R.string.assistant_setup_speech))
    Note(stringResource(R.string.assistant_ui_test_sends, provider))
    if (state.settings.enabled) Note(stringResource(R.string.assistant_setup_pause))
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
        ), { onIntent(SettingsIntent.Connect(address, model, key)) }, Modifier.fillMaxWidth(), primary = true,
        enabled = !state.testing && missing == null,
    )
    if (missing != null && !state.testing) Note(stringResource(missing))
    // A replacement can have exactly the same masked tail as the previous key.
    LaunchedEffect(state.testing, state.testResult) {
        if (state.testing || state.testResult != null) key = ""
    }
    val savedChoice = state.taskConfigured && !moved && model.trim() == saved.model && key.isBlank()
    Announced {
        // An address hidden under Advanced must not hide what is wrong with it.
        if (!advanced && error != null) Note(error, warning = true)
        // The last failure is still true on the next visit, but only for what is saved.
        val result = (state.testResult ?: state.lastTestFailure).takeIf { savedChoice }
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
    if (savedChoice && !state.testing && !state.settings.enabled && !state.isSetUp) {
        Note(stringResource(R.string.assistant_ui_turn_on_untested, provider, saved.model), warning = true)
        BigButton(
            stringResource(R.string.assistant_setup_without_test),
            { onIntent(SettingsIntent.SetEnabled(true)) }, Modifier.fillMaxWidth(),
        )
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
    FieldRow({
        Field(
            draft,
            { typed ->
                nothingToPaste = false
                onDraft(typed)
            },
            stringResource(R.string.assistant_setup_paste_field), it,
            note = problem?.let { p -> stringResource(secretText(p)) }, error = problem != null, secret = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        )
    }) {
        BigButton(
            stringResource(R.string.assistant_setup_paste),
            {
                val text = pasted(context)
                nothingToPaste = text == null
                if (text != null) onDraft(text)
            },
            it,
        )
    }
    Announced { if (nothingToPaste) Note(stringResource(R.string.assistant_ui_paste_empty), warning = true) }
    Note(stringResource(R.string.assistant_key_storage))
    if (onRemove != null) BigButton(stringResource(R.string.assistant_key_remove), onRemove, Modifier.fillMaxWidth())
}

/** Opens a service's own page in the browser, and says where that is. */
@Composable
internal fun WebPage(url: String, label: Int) {
    val browser = LocalUriHandler.current
    var failed by remember(url) { mutableStateOf(false) }
    val site = url.removePrefix("https://")
    Rows {
        // The handler throws where no app opens web pages.
        NavRow(
            stringResource(label), stringResource(if (failed) R.string.assistant_setup_no_browser else R.string.assistant_setup_get_key_at, site), failed,
        ) { failed = runCatching { browser.openUri(url) }.isFailure }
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
