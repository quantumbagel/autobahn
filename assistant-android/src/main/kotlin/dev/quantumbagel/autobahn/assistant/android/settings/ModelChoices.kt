// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.live.geminiSupportsDuplex
import dev.quantumbagel.autobahn.assistant.android.live.validRealtimeEndpoint
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.provider.chat.plainModelName
import java.time.LocalDate

/**
 * Offline suggestions, not a registry of supported models. Only the actual address and ID are saved. A new setup gets the
 * first one. The hosted ones take tool calls at their [endpoint][TaskPreset.endpoint], by the services' own pages on
 * 30 December 2026. OpenAI has one: for its larger current models it describes tools only with another API. A model that
 * leaves this list because its maker ends it goes on [retiredModels].
 */
internal enum class TaskPreset(
    val endpoint: String?,
    val suggestions: List<String>,
    /** Where the provider's own site makes a key; null where only the person knows. */
    val keyPage: String? = null,
) {
    CLAUDE(
        "https://api.anthropic.com/v1/chat/completions",
        listOf("claude-haiku-5-5", "claude-sonnet-5-6"),
        "https://console.anthropic.com/settings/keys",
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
        listOf("anthropic/claude-haiku-5.5", "anthropic/claude-sonnet-5.6", "openai/gpt-6-luna"),
        "https://openrouter.ai/settings/keys",
    ),
    CUSTOM(null, listOf("qwen3:8b", "llama3.1:8b"));

    companion object {
        fun forEndpoint(endpoint: String): TaskPreset = if (endpoint.isBlank()) GEMINI
            else entries.firstOrNull { it.endpoint == endpoint } ?: CUSTOM
    }
}

/** A model Autobahn once suggested and its maker shuts down on [lastDay]. [replacement] is one of today's suggestions. */
internal class RetiredModel(val name: String, val lastDay: LocalDate, val replacement: String)

/** From the makers' own pages, read on 30 December 2026. */
internal val retiredModels = listOf(
    // https://developers.openai.com/api/docs/deprecations
    RetiredModel("gpt-4.1-mini", LocalDate.of(2027, 1, 14), "gpt-6-luna"),
    RetiredModel("gpt-4.1", LocalDate.of(2027, 1, 14), "gpt-6-luna"),
    // https://aistudio.google.com/docs/deprecations. Google may answer with a newer model instead, at that model's price.
    RetiredModel("gemini-2.5-flash", LocalDate.of(2026, 12, 1), "gemini-3.5-flash-lite"),
    RetiredModel("gemini-2.5-pro", LocalDate.of(2026, 12, 1), "gemini-helium"),
)

/** The saved model's end and the ID to use instead at the same service. */
internal data class Retirement(val lastDay: LocalDate, val replacement: String)

/** Null for a model that isn't on [retiredModels], and at the person's own address, where the maker's date says nothing. */
internal val ProviderSettings.retirement: Retirement?
    get() {
        val old = retiredModels.firstOrNull { it.name == plainModelName(model) } ?: return null
        val instead = TaskPreset.forEndpoint(endpoint).suggestions.firstOrNull { plainModelName(it) == old.replacement }
        return instead?.let { Retirement(old.lastDay, it) }
    }

/** How Talk listens. Exactly one is in use; duplex Talk wins over [AssistantSettings.geminiLive]. */
enum class VoiceMode { ANDROID, GEMINI_LIVE, DUPLEX }

internal val AssistantSettings.voiceMode: VoiceMode
    get() = when {
        duplexProvider != DuplexProvider.OFF -> VoiceMode.DUPLEX
        geminiLive -> VoiceMode.GEMINI_LIVE
        else -> VoiceMode.ANDROID
    }

/** The saved address a search token was given for; null for every other credential. */
internal fun AssistantSettings.searchAddress(field: CredentialField): String? = when (field) {
    CredentialField.SEARCH_TOKEN -> searchEndpoint
    CredentialField.PLACES_TOKEN -> placesEndpoint
    else -> null
}

internal fun AssistantSettings.searchMode(kind: SearchKind): SearchMode =
    if (kind == SearchKind.WEB) webMode else placesMode

/** Whether the chosen service has what it needs. False while none is chosen. */
internal fun AssistantSettingsUiState.searchConfigured(kind: SearchKind): Boolean {
    val web = kind == SearchKind.WEB
    return when (settings.searchMode(kind)) {
        SearchMode.OFF -> false
        SearchMode.CUSTOM -> EndpointPolicy.isAllowed(if (web) settings.searchEndpoint else settings.placesEndpoint) &&
                (if (web) EndpointField.SEARCH else EndpointField.PLACES) !in endpointProblems

        SearchMode.DIRECT ->
            credentials[if (web) CredentialField.TAVILY_KEY else CredentialField.GOOGLE_PLACES_KEY] is VaultState.Configured
    }
}

internal val liveVoices = listOf("Kore", "Puck", "Charon", "Fenrir", "Aoede")

internal fun validLiveModel(model: String): Boolean {
    val id = model.trim().removePrefix("models/")
    return id.isNotEmpty() && id.none { it == '/' || it.isWhitespace() || it.isISOControl() }
}

internal val AssistantSettingsUiState.taskConfigured: Boolean
    get() = settings.provider.target() != null && credentials[CredentialField.PROVIDER_KEY] is VaultState.Configured

internal val AssistantSettingsUiState.liveConfigured: Boolean
    get() = validLiveModel(settings.liveModel) && settings.liveVoice.isNotBlank() &&
            credentials[CredentialField.GEMINI_LIVE_KEY] is VaultState.Configured

/**
 * The protocol the saved duplex setup and its key are for, also while duplex Talk is off; OFF when nothing is saved.
 * Only a realtime setup has an address.
 */
internal val AssistantSettings.duplexTarget: DuplexProvider
    get() = when {
        duplexProvider != DuplexProvider.OFF -> duplexProvider
        duplexModel.isBlank() -> DuplexProvider.OFF
        duplexEndpoint.isBlank() -> DuplexProvider.GEMINI
        else -> DuplexProvider.REALTIME
    }

internal fun validDuplexModel(provider: DuplexProvider, model: String): Boolean = when (provider) {
    DuplexProvider.OFF -> false
    DuplexProvider.GEMINI -> validLiveModel(model) && geminiSupportsDuplex(model)
    // As in realtimeAddress.
    DuplexProvider.REALTIME -> model.trim().let { id ->
        id.length in 1..256 && id.none { it.isWhitespace() || it.isISOControl() }
    }
}

/**
 * Both duplex sockets send the key in a header and refuse anything but printable ASCII, so that is said when it is saved.
 * [SecretProblem.CONTAINS_WHITESPACE] stands for every character a key can't have.
 */
internal fun duplexKeyProblem(text: String): SecretProblem? {
    val key = text.trim()
    return CredentialVault.problem(key) ?: if (key.all { it in '!'..'~' }) null else SecretProblem.CONTAINS_WHITESPACE
}

internal fun validDuplexEndpoint(provider: DuplexProvider, endpoint: String): Boolean =
    provider != DuplexProvider.REALTIME || (endpoint.isNotBlank() && validRealtimeEndpoint(endpoint.trim()))

/** A realtime server names its own voices, or none. */
internal fun validDuplexVoice(provider: DuplexProvider, voice: String): Boolean =
    if (provider == DuplexProvider.GEMINI) voice.trim() in liveVoices else voice.trim().none { it.isISOControl() }

internal val AssistantSettings.duplexSetUp: Boolean
    get() = duplexTarget.let {
        validDuplexModel(it, duplexModel) && validDuplexEndpoint(it, duplexEndpoint) && validDuplexVoice(it, duplexVoice)
    }

/** Whether duplex Talk could run, not whether it is on: that is [AssistantSettings.duplexProvider]. */
internal val AssistantSettingsUiState.duplexConfigured: Boolean
    get() = settings.duplexSetUp && credentials[CredentialField.DUPLEX_KEY] is VaultState.Configured

// Even an unreadable or partially removed key could reappear after a restart. A first address binds a key saved first.
internal fun ProviderSettings.addressLocked(key: VaultState?): Boolean =
    endpoint.isNotBlank() && key != VaultState.Empty
