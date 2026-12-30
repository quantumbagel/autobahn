// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.runtime.Composable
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

@Composable
internal fun sharingSummary(state: AssistantSettingsUiState): String {
    val kept = state.settings.onPhone.count { it in state.privateData }
    return if (kept == 0) stringResource(R.string.assistant_sharing_row_all)
    else pluralStringResource(R.plurals.assistant_sharing_row_some, kept, kept)
}

/** The service as its owner is called, or the address of a server of the person's own. Null while none is chosen. */
@Composable
private fun service(settings: AssistantSettings): String? {
    val address = settings.provider.endpoint
    val preset = TaskPreset.forEndpoint(address)
    return when {
        address.isBlank() -> null
        preset != TaskPreset.CUSTOM -> stringResource(preset.label())
        else -> runCatching { URI(address.trim()).host }.getOrNull() ?: stringResource(preset.label())
    }
}

/** One switch per kind that some tool can bring in. On: results go to the provider. */
@Composable
internal fun SharingPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val service = service(s)
    Note(
        if (service == null) stringResource(R.string.assistant_sharing_goes_later)
        else stringResource(R.string.assistant_sharing_goes, service)
    )
    if (EndpointPolicy.isGoogle(s.provider.endpoint) || s.geminiLive) GoogleFreeTier()
    Note(stringResource(R.string.assistant_sharing_off))
    Section(stringResource(R.string.assistant_sharing_may))
    PrivateData.entries.filter { it in state.privateData }.forEach { kind ->
        val (title, detail) = kind.words()
        SwitchRow(stringResource(title), stringResource(detail), kind !in s.onPhone) { onIntent(SettingsIntent.SetSharing(kind, it)) }
    }
    Note(stringResource(R.string.assistant_sharing_cut))
    Note(stringResource(R.string.assistant_sharing_words))
    Note(stringResource(R.string.assistant_sharing_codes))
    Note(stringResource(R.string.assistant_sharing_apps))
}

/** Nobody can see from a key which tier it is on, so it is said wherever Google gets something. */
@Composable
internal fun GoogleFreeTier() {
    Note(stringResource(R.string.assistant_google_free))
    WebPage(GOOGLE_PRICING, R.string.assistant_google_pricing)
}

/** Read on 30 December 2026: "Used to improve our products" is "Yes" for the free tier and "No" for the paid one. */
private const val GOOGLE_PRICING = "https://aistudio.google.com/docs/pricing"
