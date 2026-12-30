// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton

private const val TAVILY_KEYS = "https://app.tavily.com/home"

/** What a search costs with the key of the AI service. From the services' own pages, read on 30 December 2026. */
private fun TaskPreset.searchCost(): Int? = when (this) {
    TaskPreset.CLAUDE -> R.string.assistant_ui_search_cost_claude
    TaskPreset.OPENROUTER -> R.string.assistant_ui_search_cost_openrouter
    TaskPreset.OPENAI, TaskPreset.GEMINI, TaskPreset.CUSTOM -> null
}

/**
 * Web search: the one way that fits the AI service in use, what it costs, and one button that sets it up and tries it. The key for that
 * service does where it can. Otherwise it is Tavily, which costs nothing to begin with. [others] has every way there is.
 */
@Composable
internal fun WebSearchSetup(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit, others: @Composable () -> Unit) {
    val mode = state.settings.webMode
    val preset = TaskPreset.forEndpoint(state.settings.provider.endpoint)
    val service = preset?.let { stringResource(it.label()) }.orEmpty()
    val busy = state.checking != null
    var key by remember(state.credentials[CredentialField.TAVILY_KEY]) { mutableStateOf("") }
    Section(stringResource(R.string.assistant_results_web))
    if (state.searchConfigured(SearchKind.WEB)) {
        val cost = when (mode) {
            SearchMode.SERVICE -> preset?.searchCost()
            SearchMode.DIRECT -> R.string.assistant_ui_search_cost_tavily
            SearchMode.CUSTOM, SearchMode.OFF, SearchMode.OPEN -> null
        }
        Note(
            when (mode) {
                SearchMode.SERVICE -> stringResource(R.string.assistant_ui_search_on, service)
                SearchMode.CUSTOM -> stringResource(R.string.assistant_ui_search_on, stringResource(R.string.assistant_ui_search_own))
                else -> stringResource(R.string.assistant_ui_search_on, stringResource(R.string.assistant_ui_search_tavily))
            },
        )
        if (cost != null) Note(stringResource(cost))
        SearchTest(SearchKind.WEB, state, onIntent)
    } else {
        val own = state.canSearchWithProvider
        val stored = state.credentials[CredentialField.TAVILY_KEY] is VaultState.Configured
        if (own) {
            Note(stringResource(R.string.assistant_ui_search_can, service))
            Note(stringResource(checkNotNull(preset?.searchCost())))
        } else {
            if (preset != null) Note(stringResource(R.string.assistant_ui_search_cannot, service))
            Note(stringResource(R.string.assistant_ui_search_cost_tavily))
            if (!stored) KeyEntry(key, state.credentialProblem?.takeIf { it.first == CredentialField.TAVILY_KEY }?.second, TAVILY_KEYS) { key = it }
        }
        Note(stringResource(R.string.assistant_search_probe, SearchKind.WEB.sample))
        BigButton(
            stringResource(if (busy) R.string.assistant_testing else R.string.assistant_ui_search_go), null,
            { onIntent(if (own) SettingsIntent.UseWebSearch(SearchMode.SERVICE) else SettingsIntent.UseWebSearch(SearchMode.DIRECT, key)) },
            Modifier.fillMaxWidth(), primary = true, enabled = state.settings.enabled && !busy && (own || stored || key.isNotBlank()),
        )
        SearchTestResult(SearchKind.WEB, state)
    }
    Disclosure(stringResource(R.string.assistant_ui_search_others), stringResource(searchLabel(SearchKind.WEB, mode))) { others() }
}
