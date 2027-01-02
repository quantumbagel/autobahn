// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import java.net.URI

/** What a kind is called, and what of it goes out. */
private fun PrivateData.words(): Pair<Int, Int> = when (this) {
    PrivateData.MESSAGES -> R.string.assistant_sharing_messages to R.string.assistant_sharing_messages_detail
    PrivateData.CALLS_AND_CONTACTS -> R.string.assistant_sharing_calls to R.string.assistant_sharing_calls_detail
    PrivateData.CALENDAR -> R.string.assistant_sharing_calendar to R.string.assistant_sharing_calendar_detail
    PrivateData.PLACES_AND_ROUTE -> R.string.assistant_sharing_places to R.string.assistant_sharing_places_detail
    PrivateData.LOCATION -> R.string.assistant_sharing_location to R.string.assistant_sharing_location_detail
    PrivateData.NOW_PLAYING -> R.string.assistant_sharing_playing to R.string.assistant_sharing_playing_detail
}

/** Whether anything is written down counts more than how much is kept back. */
@Composable
internal fun privacySummary(state: AssistantSettingsUiState): String {
    val kept = state.settings.onPhone.count { it in state.privateData }
    return when {
        state.settings.record || state.recordingProblem != null ->
            stringResource(R.string.assistant_privacy_row_recording, stringResource(R.string.assistant_recording_title), recordingSummary(state))

        kept == 0 -> stringResource(R.string.assistant_sharing_row_all)
        else -> pluralStringResource(R.plurals.assistant_sharing_row_some, kept, kept)
    }
}

/** The service as its owner is called, or the address of a server of the person's own. Null while none is chosen. */
@Composable
internal fun providerName(address: String): String? {
    return when (val preset = TaskPreset.forEndpoint(address)) {
        null -> null
        TaskPreset.CUSTOM -> runCatching { URI(address.trim()).host }.getOrNull() ?: stringResource(preset.label())
        else -> stringResource(preset.label())
    }
}

/** Also editable in setup, without leaving the page and losing the unsaved key. */
@Composable
internal fun SharingChoices(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    Rows {
        PrivateData.entries.filter { it in state.privateData }.forEach { kind ->
            val (title, detail) = kind.words()
            SwitchRow(stringResource(title), stringResource(detail), kind !in state.settings.onPhone) { onIntent(SettingsIntent.SetSharing(kind, it)) }
        }
    }
    Note(stringResource(R.string.assistant_sharing_off))
    Note(stringResource(R.string.assistant_sharing_always))
}

/**
 * A switch per kind of private data that some tool can bring in (on: results go to the provider), and the recordings. Who else gets something,
 * and what is kept, is told once for all of Autobahn, on the app's own page.
 */
@Composable
internal fun PrivacyPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    Section(stringResource(R.string.assistant_ui_privacy_phone))
    var open by remember(state.atRecordings) { mutableStateOf(state.atRecordings || s.record || state.recordingProblem != null) }
    Disclosure(stringResource(R.string.assistant_recording_title), recordingSummary(state), open, { open = !open }) { Recordings(state, onIntent) }

    val service = providerName(s.provider.endpoint)
    Section(stringResource(R.string.assistant_sharing_goes, service ?: stringResource(R.string.assistant_sharing_goes_later)))
    SharingChoices(state, onIntent)
    if (EndpointPolicy.isGoogle(s.provider.endpoint)) GoogleFreeTier()

    Rows { NavRow(stringResource(R.string.assistant_privacy_all), null) { onIntent(SettingsIntent.SetUp(OwnPage.PRIVACY)) } }
}

/** Nobody can see from a key which tier it is on, so it is said wherever Google gets something. */
@Composable
internal fun GoogleFreeTier() {
    Note(stringResource(R.string.assistant_google_free))
    WebPage(GOOGLE_PRICING, R.string.assistant_google_pricing)
}

/** Read on 30 December 2026: "Used to improve our products" is "Yes" for the free tier and "No" for the paid one. */
private const val GOOGLE_PRICING = "https://aistudio.google.com/docs/pricing"
