// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import java.net.URI

/** What a kind is called, and what of it goes out. */
private fun PrivateData.words(): Pair<Int, Int> = when (this) {
    PrivateData.MESSAGES -> R.string.assistant_sharing_messages to R.string.assistant_sharing_messages_detail
    PrivateData.CALLS_AND_CONTACTS -> R.string.assistant_sharing_calls to R.string.assistant_sharing_calls_detail
    PrivateData.CALENDAR -> R.string.assistant_sharing_calendar to R.string.assistant_sharing_calendar_detail
    PrivateData.PLACES_AND_ROUTE -> R.string.assistant_sharing_places to R.string.assistant_sharing_places_detail
    PrivateData.LOCATION -> R.string.assistant_sharing_location to R.string.assistant_sharing_location_detail
    PrivateData.LISTS_AND_REMINDERS -> R.string.assistant_sharing_lists to R.string.assistant_sharing_lists_detail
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
private fun service(settings: AssistantSettings): String? {
    val address = settings.provider.endpoint
    return when (val preset = TaskPreset.forEndpoint(address)) {
        null -> null
        TaskPreset.CUSTOM -> runCatching { URI(address.trim()).host }.getOrNull() ?: stringResource(preset.label())
        else -> stringResource(preset.label())
    }
}

/**
 * Everything about what goes where: a switch per kind of private data that some tool can bring in (on: results go to the provider), who else
 * gets something, and what is kept on this phone, with the recordings.
 */
@Composable
internal fun PrivacyPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val service = service(s)
    Section(stringResource(R.string.assistant_sharing_may))
    Note(
        if (service == null) stringResource(R.string.assistant_sharing_goes_later)
        else stringResource(R.string.assistant_sharing_goes, service)
    )
    if (EndpointPolicy.isGoogle(s.provider.endpoint)) GoogleFreeTier()
    PrivateData.entries.filter { it in state.privateData }.forEach { kind ->
        val (title, detail) = kind.words()
        SwitchRow(stringResource(title), stringResource(detail), kind !in s.onPhone) { onIntent(SettingsIntent.SetSharing(kind, it)) }
    }
    Note(stringResource(R.string.assistant_sharing_off))
    Facts(
        R.string.assistant_ui_privacy_provider, R.string.assistant_task_context, R.string.assistant_sharing_words, R.string.assistant_sharing_codes,
        R.string.assistant_privacy_places, R.string.assistant_privacy_control, R.string.assistant_sharing_cut, R.string.assistant_privacy_off, R.string.assistant_model_cost,
    )

    Section(stringResource(R.string.assistant_ui_privacy_others))
    Facts(R.string.assistant_ui_privacy_hears, R.string.assistant_android_explained)
    Facts(R.string.assistant_ui_privacy_services, R.string.assistant_privacy_search, R.string.assistant_privacy_media)

    Section(stringResource(R.string.assistant_ui_privacy_phone))
    val place = remember { BringIntoViewRequester() }
    var open by remember { mutableStateOf(state.atRecordings) }
    if (state.atRecordings) LaunchedEffect(Unit) {
        // Once it has its place.
        withFrameNanos {}
        place.bringIntoView()
    }
    Box(Modifier.bringIntoViewRequester(place)) {
        Disclosure(stringResource(R.string.assistant_recording_title), recordingSummary(state), open, { open = !open }) { Recordings(state, onIntent) }
    }
    Facts(R.string.assistant_ui_privacy_kept, R.string.assistant_workflows_local, R.string.assistant_privacy_never)
}

/** Sentences for who wants to know more. */
@Composable
private fun Facts(title: Int, vararg facts: Int) = Disclosure(stringResource(title)) { facts.forEach { Note(stringResource(it)) } }

/** Nobody can see from a key which tier it is on, so it is said wherever Google gets something. */
@Composable
internal fun GoogleFreeTier() {
    Note(stringResource(R.string.assistant_google_free))
    WebPage(GOOGLE_PRICING, R.string.assistant_google_pricing)
}

/** Read on 30 December 2026: "Used to improve our products" is "Yes" for the free tier and "No" for the paid one. */
private const val GOOGLE_PRICING = "https://aistudio.google.com/docs/pricing"
