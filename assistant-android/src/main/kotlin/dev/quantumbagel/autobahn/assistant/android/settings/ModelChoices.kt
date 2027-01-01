// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.provider.chat.plainModelName

/**
 * Offline suggestions, not a registry of supported models. Only the actual address and ID are saved. Choosing a service fills in its
 * first one. The hosted ones take tool calls at their [endpoint][TaskPreset.endpoint], by the services' own pages on
 * 30 December 2026. OpenAI has one: for its larger current models it describes tools only with another API.
 */
internal enum class TaskPreset(
    val endpoint: String?,
    val suggestions: List<String>,
    /** Where the provider's own site makes a key; null where only the person knows. */
    val keyPage: String? = null,
    /** What searches the web with its key, whatever model answers. Null where the key can't: `ports/ServiceSearch.kt` has the reasons. */
    val searchModel: String? = null,
) {
    CLAUDE(
        "https://api.anthropic.com/v1/chat/completions",
        listOf("claude-sonnet-5-6", "claude-haiku-5-5"),
        "https://console.anthropic.com/settings/keys",
        searchModel = "claude-haiku-5-5",
    ),
    OPENAI(
        "https://api.openai.com/v1/chat/completions",
        listOf("gpt-6-luna"),
        "https://platform.openai.com/api-keys",
    ),
    GEMINI(
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        listOf("gemini-3.5-flash-lite", "gemini-helium"),
        "https://aistudio.google.com/apikey",
    ),
    OPENROUTER(
        "https://openrouter.ai/api/v1/chat/completions",
        listOf("anthropic/claude-sonnet-5.6", "anthropic/claude-haiku-5.5", "openai/gpt-6-luna"),
        "https://openrouter.ai/settings/keys",
        searchModel = "anthropic/claude-haiku-5.5",
    ),
    CUSTOM(null, listOf("qwen3:8b", "llama3.1:8b"));

    companion object {
        /** Null while none is chosen. */
        fun forEndpoint(endpoint: String): TaskPreset? = if (endpoint.isBlank()) null
            else entries.firstOrNull { it.endpoint == endpoint } ?: CUSTOM
    }
}

/** How a suggested model did in the live benchmark (docs/TESTED.md, "AI services"); null for one that hasn't had it. OpenRouter writes 5.6 for 5-6. */
@StringRes
internal fun modelNote(id: String): Int? = when (plainModelName(id).replace('.', '-')) {
    "claude-sonnet-5-6" -> R.string.assistant_model_sonnet
    "claude-haiku-5-5" -> R.string.assistant_model_haiku
    "gpt-6-luna" -> R.string.assistant_model_luna
    else -> null
}

/** Whether the web can be searched as things are set up. */
internal val AssistantSettingsUiState.searchesWeb: Boolean
    get() = when (settings.webSearch) {
        WebSearch.AI_KEY -> searchesWithKey
        WebSearch.SEARXNG -> EndpointPolicy.isAllowed(settings.searchEndpoint) && EndpointField.SEARCH !in endpointProblems
        WebSearch.TAVILY -> credentials[CredentialField.TAVILY_KEY] is VaultState.Configured
        WebSearch.OFF -> false
    }

/** The key the person has for the AI service can search the web as well. */
internal val AssistantSettingsUiState.searchesWithKey: Boolean
    get() = taskConfigured && TaskPreset.forEndpoint(settings.provider.endpoint)?.searchModel != null

internal val AssistantSettingsUiState.taskConfigured: Boolean
    get() = settings.provider.target() != null && credentials[CredentialField.PROVIDER_KEY] is VaultState.Configured

/** It has a service and a key, and has worked with them. Whether it is on is the person's choice. */
val AssistantSettingsUiState.isSetUp: Boolean
    get() = taskConfigured && settings.tested

// Even an unreadable or partially removed key could reappear after a restart. A first address binds a key saved first.
internal fun ProviderSettings.addressLocked(key: VaultState?): Boolean =
    endpoint.isNotBlank() && key != VaultState.Empty
