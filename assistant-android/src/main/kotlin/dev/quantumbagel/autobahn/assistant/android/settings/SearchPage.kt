// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState

private const val TAVILY_KEYS = "https://app.tavily.com/home"

/** The AI service in use, as a person knows it. */
@Composable
private fun AssistantSettingsUiState.service(): String =
    TaskPreset.forEndpoint(settings.provider.endpoint)?.let { stringResource(if (it == TaskPreset.CUSTOM) R.string.assistant_task_custom_named else it.label()) }.orEmpty()

/** Who searches the web now, or why nobody does. Null while there is no key that could. */
@Composable
internal fun searchSummary(state: AssistantSettingsUiState): String? = when (state.settings.webSearch) {
    WebSearch.OFF -> stringResource(R.string.assistant_search_off)
    WebSearch.AI_KEY -> if (!state.taskConfigured) null
        else stringResource(if (state.searchesWithKey) R.string.assistant_search_summary_key else R.string.assistant_search_summary_none)
    WebSearch.SEARXNG -> stringResource(if (state.searchesWeb) R.string.assistant_search_searxng else R.string.assistant_search_missing_address)
    WebSearch.TAVILY -> stringResource(if (state.searchesWeb) R.string.assistant_search_tavily else R.string.assistant_search_missing_key)
}

/** Chosen by the person, and not working yet. That an AI service can't search is no fault of theirs. */
internal val AssistantSettingsUiState.searchUnfinished: Boolean
    get() = settings.webSearch in setOf(WebSearch.SEARXNG, WebSearch.TAVILY) && !searchesWeb

/**
 * The web: with the key of the AI service where that can search, which needs nothing from anybody. For whom it can't, that is said, with the two
 * ways that work. Then places, which work for everybody.
 */
@Composable
internal fun SearchPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val by = state.settings.webSearch
    Section(stringResource(R.string.assistant_results_web))
    if (!state.searchesWithKey && state.taskConfigured && (by == WebSearch.AI_KEY || by == WebSearch.OFF)) {
        Note(stringResource(R.string.assistant_search_cannot, state.service()), warning = by == WebSearch.AI_KEY)
    }
    Choices {
        if (state.searchesWithKey) RadioRow(
            stringResource(R.string.assistant_search_key, state.service()), by == WebSearch.AI_KEY,
            // The services' own pages, read on 31 December 2026.
            stringResource(
                if (TaskPreset.forEndpoint(state.settings.provider.endpoint) == TaskPreset.OPENROUTER) R.string.assistant_search_cost_openrouter
                else R.string.assistant_search_cost_claude,
            ),
        ) { onIntent(SettingsIntent.SetWebSearch(WebSearch.AI_KEY)) }
        RadioRow(stringResource(R.string.assistant_search_searxng), by == WebSearch.SEARXNG, stringResource(R.string.assistant_search_searxng_detail)) {
            onIntent(SettingsIntent.SetWebSearch(WebSearch.SEARXNG))
        }
        RadioRow(stringResource(R.string.assistant_search_tavily), by == WebSearch.TAVILY, stringResource(R.string.assistant_search_tavily_detail)) {
            onIntent(SettingsIntent.SetWebSearch(WebSearch.TAVILY))
        }
        RadioRow(stringResource(R.string.assistant_search_off), by == WebSearch.OFF) { onIntent(SettingsIntent.SetWebSearch(WebSearch.OFF)) }
    }
    // Never carry an unsaved secret draft from one service to another.
    key(by) {
        when (by) {
            WebSearch.SEARXNG -> Searxng(state, onIntent)
            WebSearch.TAVILY -> {
                if (!state.searchesWeb) WebPage(TAVILY_KEYS, R.string.assistant_setup_get_key)
                CredentialBlock(CredentialField.TAVILY_KEY, stringResource(R.string.assistant_search_tavily), state, onIntent)
            }

            WebSearch.AI_KEY, WebSearch.OFF -> Unit
        }
    }
    // One that isn't in use can be removed without choosing, and so turning on, its service.
    listOf(WebSearch.SEARXNG to CredentialField.SEARCH_TOKEN, WebSearch.TAVILY to CredentialField.TAVILY_KEY).forEach { (service, field) ->
        if (service != by && (state.credentials[field] ?: VaultState.Empty) != VaultState.Empty) CredentialBlock(
            field, stringResource(R.string.assistant_search_kept_key, stringResource(if (service == WebSearch.TAVILY) R.string.assistant_search_tavily else R.string.assistant_search_searxng)),
            state, onIntent, allowEntry = false,
        )
    }
    if (state.searchesWeb) SearchTest(SearchKind.WEB, state, onIntent)
    Note(stringResource(R.string.assistant_search_sent))
    Note(stringResource(R.string.assistant_search_pages))

    Section(stringResource(R.string.assistant_results_places))
    Note(stringResource(R.string.assistant_places_about))
    val own = state.settings.hoursEndpoint
    Disclosure(stringResource(R.string.assistant_places_own), own.ifBlank { stringResource(R.string.assistant_search_off) }) {
        Note(stringResource(R.string.assistant_places_own_detail))
        FieldWithSave(
            stringResource(R.string.assistant_places_address), own, { onIntent(SettingsIntent.SetEndpoint(EndpointField.HOURS, it)) },
            endpointError(state.endpointProblems[EndpointField.HOURS]),
        )
        QueryCredentialWarning(own)
        if (own.isNotBlank()) SearchTest(SearchKind.PLACES, state, onIntent)
    }
}

/** The address of the person's own SearXNG, and what lets Autobahn in there. */
@Composable
private fun Searxng(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val address = state.settings.searchEndpoint
    val token = state.credentials[CredentialField.SEARCH_TOKEN] ?: VaultState.Empty
    Note(stringResource(R.string.assistant_search_searxng_json))
    FieldWithSave(
        stringResource(R.string.assistant_search_address), address, { onIntent(SettingsIntent.SetEndpoint(EndpointField.SEARCH, it)) },
        endpointError(state.endpointProblems[EndpointField.SEARCH]),
    ) { draft ->
        if (draft.trim() != address.trim() && token != VaultState.Empty) Note(
            stringResource(if (token is VaultState.RemovalUnverified) R.string.assistant_search_token_stuck else R.string.assistant_search_token_moves), warning = true,
        )
    }
    QueryCredentialWarning(address)
    // It belongs to an address, so the address comes first. One that is already here can be removed.
    val takesToken = EndpointPolicy.isAllowed(address)
    if (takesToken || token != VaultState.Empty) CredentialBlock(
        CredentialField.SEARCH_TOKEN, stringResource(R.string.assistant_search_token), state, onIntent, takesToken, stringResource(R.string.assistant_search_token_field),
    )
}

/** Tries it with one real search, and says how that went. */
@Composable
private fun SearchTest(kind: SearchKind, state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val can = state.settings.enabled && state.checking == null
    Rows {
        PlainRow(
            stringResource(if (state.checking == kind) R.string.assistant_testing else R.string.assistant_test_connection),
            Modifier.clickable(enabled = can, role = Role.Button) { onIntent(SettingsIntent.TestSearch(kind)) },
            if (state.settings.enabled) stringResource(R.string.assistant_search_probe, kind.sample) else stringResource(R.string.assistant_search_probe_off),
            muted = !can,
        )
    }
    Announced {
        state.searchCheck?.takeIf { it.kind == kind }?.let { r ->
            if (r.failure != null) Note(sentence(r.failure), warning = true)
            else Note(stringResource(if (r.count == 0) R.string.assistant_search_empty else R.string.assistant_search_ok, r.elapsedMs))
        }
    }
}

/** A search service's reason is a clause, such as "the connection was refused". Here it stands alone. */
private fun sentence(reason: String): String {
    val text = reason.trim().replaceFirstChar { it.uppercase() }
    return if (text.isEmpty() || text.last() in ".!?") text else "$text."
}
