// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.ProviderTarget
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Asking
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.GrantStore
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.gate.withdrawnAfter
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject

/** Plain string preferences; the Android implementation is [SharedPreferencesStore]. */
interface KeyValueStore {
    fun get(key: String): String?

    fun put(key: String, value: String?)

    fun keys(): Set<String>

    /** Waits until every earlier [put] is on disk. False when that failed. */
    fun flush(): Boolean = true
}

class InMemoryKeyValueStore : KeyValueStore {
    private val map = LinkedHashMap<String, String>()

    override fun get(key: String): String? = map[key]

    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }

    override fun keys(): Set<String> = map.keys.toSet()

    /** Every stored value, for tests that check nothing secret was written. */
    fun dump(): String = map.entries.joinToString("\n") { "${it.key}=${it.value}" }
}

class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun get(key: String): String? = prefs.getString(key, null)

    override fun put(key: String, value: String?) {
        prefs.edit { if (value == null) remove(key) else putString(key, value) }
    }

    override fun keys(): Set<String> = prefs.all.keys.toSet()

    // [put] only applies. A commit, also an empty one, waits for what was applied before it.
    override fun flush(): Boolean = prefs.edit().commit()
}

/** The person's AI provider choices except the key (which lives in the credential vault). No defaults. */
data class ProviderSettings(
    val endpoint: String = "",
    val model: String = "",
    val streaming: Boolean = true,
    val voice: String? = null,
    val verbosity: Verbosity = Verbosity.NORMAL,
) {
    /** The request target when both fields are filled in and the endpoint is allowed; null otherwise. */
    fun target(): ProviderTarget? =
        if (model.isNotBlank() && EndpointPolicy.isAllowed(endpoint)) ProviderTarget(
            endpoint.trim(),
            model.trim(),
            streaming
        ) else null

    val reply: ReplySettings get() = ReplySettings(voice, verbosity)
}

/** [SERVICE]: with the key of the AI service, for the web only. [OPEN]: OpenStreetMap, without a key, for places only. */
enum class SearchMode { OFF, OPEN, CUSTOM, DIRECT, SERVICE }

/**
 * Everything the assistant settings keep in ordinary preferences. All opt-ins default to off; per-app grants default
 * to denied. Nothing here is a secret.
 */
data class AssistantSettings(
    val enabled: Boolean = false,
    val provider: ProviderSettings = ProviderSettings(),
    val searchEndpoint: String = "",
    val placesEndpoint: String = "",
    /** The person asked Autobahn to use notification access for media sessions (they still grant it in Android). */
    val mediaAccessOptIn: Boolean = false,
    /** The person turned on assisted control (they still enable the accessibility service in Android). */
    val assistedControlOptIn: Boolean = false,
    val grants: Map<String, Set<Grant>> = emptyMap(),
    /** What was allowed once and turned off again: asked about also where [asking] says not to. */
    val withdrawn: Map<String, Set<Grant>> = emptyMap(),
    /** What the assistant asks about before it does it. */
    val asking: AskingChoices = AskingChoices(),
    /** Kinds of data whose results the phone tells by itself, so that the provider never gets them. */
    val onPhone: Set<PrivateData> = emptySet(),
    val webMode: SearchMode = SearchMode.OFF,
    val placesMode: SearchMode = SearchMode.OPEN,
    /** Short sounds when Talk starts and stops listening, when it fails, and while it works on something. */
    val sounds: Boolean = true,
    /** The microphone opens by itself, once, for the answer to a question the assistant asked aloud. */
    val listenAfterQuestions: Boolean = true,
    /** The language to recognize speech in, as a tag; null: the phone's. */
    val speechLanguage: String? = null,
    /** Talk listened through a voice service that Autobahn no longer has, and the person has not read that yet. */
    val voiceServiceGone: Boolean = false,
    /** They have asked it something before. Until then Talk shows by itself what can be said. */
    val asked: Boolean = false,
    /** Everything the assistant hears, says and does is written to files on this phone, for testing. */
    val record: Boolean = false,
) {
    fun granted(packageName: String, grant: Grant): Boolean = grants[packageName]?.contains(grant) == true

    internal fun withGrants(packageName: String, now: Set<Grant>): AssistantSettings {
        fun Map<String, Set<Grant>>.of(value: Set<Grant>) = if (value.isEmpty()) this - packageName else this + (packageName to value)
        val off = withdrawn[packageName].orEmpty().withdrawnAfter(grants[packageName].orEmpty(), now)
        return copy(grants = grants.of(now.toSet()), withdrawn = withdrawn.of(off))
    }
}

/** Reads and writes [AssistantSettings]; [state] is the current value. Not a place for keys or tokens. */
class AssistantSettingsStore(private val kv: KeyValueStore) {
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<AssistantSettings> = mutable.asStateFlow()

    fun update(change: (AssistantSettings) -> AssistantSettings) {
        mutable.update(change)
        save(mutable.value)
    }

    /** Waits until every earlier [update] would survive the end of the process. False when it could not be written. */
    internal fun flush(): Boolean = kv.flush()

    fun setGrant(packageName: String, grant: Grant, on: Boolean) = update { s ->
        s.withGrants(packageName, s.grants[packageName].orEmpty().let { if (on) it + grant else it - grant })
    }

    /**
     * Sets or clears one grant. With live [permissions] (built on [grantStore]) the change goes through them, so a revoke
     * notifies running work at once and they write it here; without, it is written here directly.
     */
    fun setGrant(packageName: String, grant: Grant, on: Boolean, permissions: AppPermissions?) {
        if (permissions == null) return setGrant(packageName, grant, on)
        if (on) permissions.grant(packageName, grant) else permissions.revoke(packageName, grant)
        // Idempotent: covers permissions built on some other store.
        setGrant(packageName, grant, on)
    }

    /** `:assistant`'s [GrantStore] on these settings: build `AppPermissions(store.grantStore)`, no copying needed. */
    val grantStore: GrantStore = object : GrantStore {
        override fun load(): Map<String, Set<Grant>> = state.value.grants

        override fun save(packageName: String, grants: Set<Grant>) = update { it.withGrants(packageName, grants) }

        override fun withdrawn(packageName: String, grant: Grant): Boolean = grant in state.value.withdrawn[packageName].orEmpty()
    }

    /** Copies the stored grants into a fresh [AppPermissions]. Prefer `AppPermissions(grantStore)`. */
    @Deprecated("Build AppPermissions(grantStore); it reads and writes these settings itself")
    fun bind(permissions: AppPermissions) {
        for ((pkg, grants) in state.value.grants) grants.forEach { permissions.grant(pkg, it) }
    }

    /**
     * A versioned, secret-free export for profiles: no key, no token, endpoint queries dropped (a query may carry a
     * token), no grants (they belong to this phone's apps), no choice of when to ask, of what the provider gets or of recording (they are made on this phone).
     */
    fun export(): JsonObject {
        val s = state.value
        return obj(
            "format" to EXPORT_FORMAT,
            "enabled" to s.enabled,
            "provider" to obj(
                "endpoint" to EndpointPolicy.withoutQuery(s.provider.endpoint),
                "model" to s.provider.model,
                "streaming" to s.provider.streaming,
                "voice" to s.provider.voice,
                "verbosity" to s.provider.verbosity.name.lowercase(),
            ),
            "sounds" to s.sounds,
            "listen_after_questions" to s.listenAfterQuestions,
            "speech_language" to s.speechLanguage,
            "search_endpoint" to EndpointPolicy.withoutQuery(s.searchEndpoint),
            "places_endpoint" to EndpointPolicy.withoutQuery(s.placesEndpoint),
            "secrets_included" to false,
        )
    }

    // A pre-selector install with a saved address was already opted into that custom service only.
    private fun mode(key: String): SearchMode {
        val saved = kv.get("$key.mode")
        if (saved == null && !kv.get(key).isNullOrBlank()) return SearchMode.CUSTOM
        return SearchMode.entries.firstOrNull { it.name == saved } ?: SearchMode.OFF
    }

    /** Before there was [SearchMode.OPEN], "off" was only what nobody had chosen anything else than. */
    private fun placesMode(): SearchMode =
        if (kv.get(PLACES_SOURCE) == null) mode(PLACES).takeIf { it != SearchMode.OFF } ?: SearchMode.OPEN
        else SearchMode.entries.firstOrNull { it.name == kv.get(PLACES_SOURCE) } ?: SearchMode.OFF

    private fun loadGrants(prefix: String): Map<String, Set<Grant>> = kv.keys().filter { it.startsWith(prefix) }.associate { key ->
        key.removePrefix(prefix) to kv.get(key).orEmpty().split(',')
            .mapNotNull { g -> Grant.entries.firstOrNull { it.name == g } }.toSet()
    }.filterValues { it.isNotEmpty() }

    private fun saveGrants(prefix: String, grants: Map<String, Set<Grant>>) {
        kv.keys().filter { it.startsWith(prefix) }.forEach { kv.put(it, null) }
        for ((pkg, g) in grants) kv.put(prefix + pkg, g.joinToString(",") { it.name })
    }

    /** What was never chosen goes by the rule. What was chosen and can't be read is asked about. */
    private fun loadAsking(): AskingChoices = runCatching {
        val byKind = ConsequenceKind.entries.mapNotNull { kind ->
            kv.get(ASKING + kind.name)?.let { saved -> kind to (Asking.entries.firstOrNull { it.name == saved } ?: Asking.EVERY_TIME) }
        }
        AskingChoices(byKind.toMap(), everything = kv.get(ASKING_EVERYTHING) != null)
    }.getOrDefault(AskingChoices(everything = true))

    /** What can't be read stays on the phone. */
    private fun loadOnPhone(): Set<PrivateData> = PrivateData.entries.filter { kind ->
        runCatching { kv.get(ON_PHONE + kind.name) }.fold({ it != null }, { true })
    }.toSet()

    /** Whoever used Gemini Live or duplex Talk gets Android speech, and is told so once ([AssistantSettings.voiceServiceGone]). */
    private fun endOldVoices() {
        if (kv.get(GEMINI_LIVE) == "true" || kv.get(DUPLEX) !in setOf(null, "OFF")) kv.put(VOICE_SERVICE_GONE, "true")
        kv.keys().filter { it.startsWith("live.") || it.startsWith("duplex.") }.forEach { kv.put(it, null) }
    }

    /** The keys of those services may still be on this phone, sealed. */
    internal val oldKeysLeft: Boolean get() = kv.get(OLD_KEYS_GONE) == null

    /**
     * Has the keys of those services removed, once: [remove] says whether the one of that name is verified gone, and as long as one
     * is not, the next start tries again. Also where no setting says there was one: a key could be saved by itself. True if that
     * changed anything.
     */
    internal fun dropOldKeys(remove: (String) -> Boolean): Boolean {
        if (!oldKeysLeft || OLD_KEYS.map(remove).any { !it }) return false
        kv.put(OLD_KEYS_GONE, "true")
        return true
    }

    private fun load(): AssistantSettings {
        endOldVoices()
        return AssistantSettings(
            enabled = kv.get(ENABLED) == "true",
            provider = ProviderSettings(
                endpoint = kv.get(ENDPOINT).orEmpty(),
                model = kv.get(MODEL).orEmpty(),
                streaming = kv.get(STREAMING) != "false",
                voice = kv.get(VOICE),
                verbosity = Verbosity.entries.firstOrNull { it.name == kv.get(VERBOSITY) } ?: Verbosity.NORMAL,
            ),
            webMode = mode(SEARCH),
            placesMode = placesMode(),
            searchEndpoint = kv.get(SEARCH).orEmpty(),
            placesEndpoint = kv.get(PLACES).orEmpty(),
            mediaAccessOptIn = kv.get(MEDIA_ACCESS) == "true",
            assistedControlOptIn = kv.get(ASSISTED_CONTROL) == "true",
            grants = loadGrants(GRANT),
            withdrawn = loadGrants(WITHDRAWN),
            asking = loadAsking(),
            onPhone = loadOnPhone(),
            sounds = kv.get(SOUNDS) != "false",
            listenAfterQuestions = kv.get(LISTEN_AFTER_QUESTIONS) != "false",
            speechLanguage = kv.get(SPEECH_LANGUAGE),
            voiceServiceGone = kv.get(VOICE_SERVICE_GONE) == "true",
            asked = kv.get(ASKED) == "true",
            record = kv.get(RECORD) == "true",
        )
    }

    private fun save(s: AssistantSettings) {
        kv.put(ENABLED, s.enabled.toString())
        kv.put(ENDPOINT, s.provider.endpoint.ifBlank { null })
        kv.put(MODEL, s.provider.model.ifBlank { null })
        kv.put(STREAMING, s.provider.streaming.toString())
        kv.put(VOICE, s.provider.voice)
        kv.put(VERBOSITY, s.provider.verbosity.name)
        kv.put(SOUNDS, s.sounds.toString())
        kv.put(LISTEN_AFTER_QUESTIONS, s.listenAfterQuestions.toString())
        kv.put(SPEECH_LANGUAGE, s.speechLanguage)
        kv.put(VOICE_SERVICE_GONE, if (s.voiceServiceGone) "true" else null)
        kv.put(ASKED, if (s.asked) "true" else null)
        kv.put(RECORD, if (s.record) "true" else null)
        kv.put("$SEARCH.mode", s.webMode.name)
        kv.put(PLACES_SOURCE, s.placesMode.name)
        kv.put(SEARCH, s.searchEndpoint.ifBlank { null })
        kv.put(PLACES, s.placesEndpoint.ifBlank { null })
        kv.put(MEDIA_ACCESS, s.mediaAccessOptIn.toString())
        kv.put(ASSISTED_CONTROL, s.assistedControlOptIn.toString())
        saveGrants(GRANT, s.grants)
        saveGrants(WITHDRAWN, s.withdrawn)
        ConsequenceKind.entries.forEach { kv.put(ASKING + it.name, s.asking.byKind[it]?.name) }
        kv.put(ASKING_EVERYTHING, "true".takeIf { s.asking.everything })
        PrivateData.entries.forEach { kv.put(ON_PHONE + it.name, if (it in s.onPhone) "true" else null) }
    }

    companion object {
        const val PREFS_NAME: String = "autobahn_assistant"
        const val EXPORT_FORMAT: Int = 1
        private const val SOUNDS = "talk.sounds"
        private const val ASKED = "talk.asked"
        private const val LISTEN_AFTER_QUESTIONS = "talk.listen_after_questions"
        private const val SPEECH_LANGUAGE = "talk.language"
        private const val VOICE_SERVICE_GONE = "talk.voice_service_gone"

        /** Of voice services Autobahn no longer has: whether one was in use, and the names their keys were kept under. */
        private const val GEMINI_LIVE = "live.enabled"
        private const val DUPLEX = "duplex.provider"
        private val OLD_KEYS = listOf("gemini_live_key", "duplex_key")
        private const val OLD_KEYS_GONE = "talk.old_keys_gone"
        private const val RECORD = "record"
        private const val ENABLED = "enabled"
        private const val ENDPOINT = "provider.endpoint"
        private const val MODEL = "provider.model"
        private const val STREAMING = "provider.streaming"
        private const val VOICE = "provider.voice"
        private const val VERBOSITY = "provider.verbosity"
        private const val SEARCH = "search.endpoint"
        private const val PLACES = "places.endpoint"
        private const val PLACES_SOURCE = "places.source"
        private const val MEDIA_ACCESS = "media.notification_access_opt_in"
        private const val ASSISTED_CONTROL = "control.assisted_opt_in"
        private const val GRANT = "grant."
        private const val WITHDRAWN = "withdrawn."
        private const val ASKING = "asking."
        private const val ASKING_EVERYTHING = "asking.everything"
        private const val ON_PHONE = "on_phone."
    }
}
