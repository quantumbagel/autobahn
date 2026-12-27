// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import java.net.URI

private val SUGGESTED_GEMINI = AssistantSettings().liveModel

internal fun DuplexProvider.label(): Int = when (this) {
    DuplexProvider.OFF -> R.string.assistant_state_off
    DuplexProvider.GEMINI -> R.string.assistant_duplex_gemini
    DuplexProvider.REALTIME -> R.string.assistant_duplex_realtime
}

/** Who hears the microphone: a host only, because the rest of an address can hold a token. */
internal fun duplexRecipient(provider: DuplexProvider, endpoint: String): String =
    if (provider == DuplexProvider.REALTIME) runCatching { URI(endpoint.trim()).host }.getOrNull().orEmpty() else "Google"

/**
 * Three steps, each its own act: save the service, address, model and voice; save the key for them; turn duplex Talk on.
 * Nothing here is taken from Gemini Live's settings, and nothing connects.
 */
@Composable
internal fun DuplexSettings(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val saved = s.duplexTarget
    val on = s.duplexProvider != DuplexProvider.OFF
    val vault = state.credentials[CredentialField.DUPLEX_KEY] ?: VaultState.Empty
    var provider by remember(saved) { mutableStateOf(if (saved == DuplexProvider.OFF) DuplexProvider.GEMINI else saved) }
    var endpoint by remember(s.duplexEndpoint) { mutableStateOf(s.duplexEndpoint) }
    var model by remember(saved, s.duplexModel) { mutableStateOf(s.duplexModel.ifBlank { SUGGESTED_GEMINI }) }
    var voice by remember(saved, s.duplexVoice) {
        mutableStateOf(if (saved == DuplexProvider.OFF) liveVoices.first() else s.duplexVoice)
    }
    val realtime = provider == DuplexProvider.REALTIME
    val address = if (realtime) endpoint.trim() else ""
    val moved = provider != saved || address != s.duplexEndpoint
    val changed = moved || model.trim() != s.duplexModel || voice.trim() != s.duplexVoice

    Note(stringResource(R.string.assistant_duplex_intro))
    Note(stringResource(R.string.assistant_duplex_limits))
    if (on && !state.duplexConfigured) Note(stringResource(R.string.assistant_duplex_missing), warning = true)

    val validEndpoint = validDuplexEndpoint(provider, endpoint)
    val validModel = validDuplexModel(provider, model)
    val validVoice = validDuplexVoice(provider, voice)
    // Open until something usable is saved. A draft keeps its place when the row is closed.
    var setup by remember { mutableStateOf(!s.duplexSetUp) }
    Disclosure(
        stringResource(R.string.assistant_ui_duplex_setup),
        if (changed) stringResource(R.string.assistant_ui_not_saved)
        else stringResource(R.string.assistant_ui_provider_summary, stringResource(saved.label()), s.duplexModel),
        setup, { setup = !setup },
    ) {
        Choices {
            listOf(DuplexProvider.GEMINI, DuplexProvider.REALTIME).forEach { option ->
                RadioRow(stringResource(option.label()), provider == option) {
                    if (provider != option) {
                        provider = option
                        val gemini = option == DuplexProvider.GEMINI
                        model = if (option == saved) s.duplexModel else if (gemini) SUGGESTED_GEMINI else ""
                        voice = if (option == saved) s.duplexVoice else if (gemini) liveVoices.first() else ""
                    }
                }
            }
        }
        if (realtime) {
            DuplexField(R.string.assistant_duplex_endpoint, endpoint, validEndpoint) { endpoint = it }
            if (!validEndpoint) Note(stringResource(R.string.assistant_duplex_endpoint_invalid), warning = endpoint.isNotBlank())
            QueryCredentialWarning(endpoint)
        }
        DuplexField(R.string.assistant_duplex_model, model, validModel) { model = it }
        if (!validModel) {
            Note(
                if (realtime) stringResource(R.string.assistant_duplex_model_invalid)
                else stringResource(R.string.assistant_duplex_model_unsupported, SUGGESTED_GEMINI),
                warning = model.isNotBlank(),
            )
        }
        if (realtime) {
            DuplexField(R.string.assistant_duplex_voice_optional, voice, validVoice) { voice = it }
        } else {
            Section(stringResource(R.string.assistant_duplex_voice))
            Choices { liveVoices.forEach { name -> RadioRow(name, voice == name) { voice = name } } }
        }
        if (moved && vault != VaultState.Empty) Note(stringResource(R.string.assistant_duplex_key_moves), warning = true)
        BigButton(
            stringResource(R.string.assistant_duplex_save), null,
            { onIntent(SettingsIntent.SaveDuplex(provider, endpoint, model, voice)) }, Modifier.fillMaxWidth(),
            enabled = changed && validEndpoint && validModel && validVoice,
        )
    }
    if (!realtime) Note(stringResource(R.string.assistant_duplex_gemini_tasks))
    if (!changed) Note(stringResource(R.string.assistant_duplex_saved))
    // The key's own field, which shows this otherwise, is hidden for an address that is not saved.
    Announced {
        if (moved && state.credentialProblem == CredentialField.DUPLEX_KEY to SecretProblem.STORAGE) {
            Note(stringResource(R.string.assistant_duplex_not_saved), warning = true)
        }
    }

    // A draft of a key is dropped with its field as soon as another service or address is being typed.
    val takesKey = !moved && s.duplexSetUp
    CredentialBlock(CredentialField.DUPLEX_KEY, stringResource(R.string.assistant_duplex_key), state, onIntent, takesKey)
    if (!takesKey) Note(stringResource(R.string.assistant_duplex_key_first))

    Section(stringResource(R.string.assistant_duplex_consent))
    // While it is on this names who hears it now, not the unsaved draft.
    val recipient = duplexRecipient(if (on) saved else provider, if (on) s.duplexEndpoint else endpoint)
        .ifBlank { stringResource(R.string.assistant_duplex_realtime) }
    Note(stringResource(R.string.assistant_duplex_sent, recipient))
    Note(stringResource(R.string.assistant_duplex_cost, recipient))
    val ready = state.duplexConfigured && !changed
    SwitchRow(
        stringResource(R.string.assistant_duplex_switch),
        stringResource(R.string.assistant_duplex_switch_detail, recipient),
        on, enabled = on || ready,
    ) { onIntent(SettingsIntent.SetDuplex(it)) }
    when {
        !on && !ready -> Note(stringResource(R.string.assistant_duplex_not_ready))
        state.duplexConfigured && !state.taskConfigured ->
            Note(stringResource(R.string.assistant_duplex_needs_task), warning = true)
    }
}

@Composable
private fun DuplexField(label: Int, value: String, valid: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
    value = value, onValueChange = onChange, singleLine = true, label = { Text(stringResource(label)) },
    isError = !valid && value.isNotBlank(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth(),
)
