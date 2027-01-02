// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.journal.Recording
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem
import dev.quantumbagel.autobahn.assistant.android.journal.Recordings
import dev.quantumbagel.autobahn.assistant.android.journal.ReviewedRecording
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointCheck
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.VaultException
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Asking
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.AskingTopic
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.TopicSayings
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class SettingsPage { MAIN, SAYINGS, VOICE, PROVIDER, SEARCH, ASKING, MEMORY, PRIVACY }

enum class EndpointField { PROVIDER, SEARCH }

/** [SEARCH_TOKEN]: for the person's own SearXNG. */
enum class CredentialField { PROVIDER_KEY, SEARCH_TOKEN, TAVILY_KEY }

enum class SearchKind(val sample: String) { WEB("lunar eclipse") }

data class SearchCheck(val kind: SearchKind, val count: Int, val elapsedMs: Long, val failure: String? = null)

/**
 * Opens Android's own settings screens. The app supplies an implementation; tests use a recorder. What the first two are about is
 * off in the manifest: Android lists the one from the first time its screen is opened here, and the other from [offerAccessibility] on.
 */
interface SystemScreens {
    /** Offers the music-only listener. False if Android couldn't open either notification access page. */
    fun notificationAccess(): Boolean

    fun offerAccessibility() = Unit

    fun accessibility()

    /** App info, where a sideloaded install allows restricted settings. */
    fun appInfo()
}

/** What Android allows, behind an interface so the JVM tests need no Android. */
interface SpecialAccessControls {
    /** Android lets a listener of Autobahn's look, which is enough to see and control what plays. */
    fun mediaAccess(): Boolean

    fun assistedControl(): ServiceState

    /** Android keeps its switches from an install that did not come from an app store, and hasn't let go of them yet. */
    fun restrictedSettingsLikely(): Boolean

    /** Android has granted [permission]. */
    fun permitted(permission: String): Boolean = false
}

data class AssistantSettingsUiState(
    val page: SettingsPage = SettingsPage.MAIN,
    /** Privacy was opened for its recordings. */
    val atRecordings: Boolean = false,
    val settings: AssistantSettings = AssistantSettings(),
    val credentials: Map<CredentialField, VaultState> = emptyMap(),
    val credentialProblem: Pair<CredentialField, SecretProblem>? = null,
    val endpointProblems: Map<EndpointField, EndpointProblem> = emptyMap(),
    val testing: Boolean = false,
    val checking: SearchKind? = null,
    val searchCheck: SearchCheck? = null,
    val testResult: ConnectionTestResult? = null,
    /** Why the saved provider last failed its test. Unlike [testResult] it outlives leaving the page, until something changes. */
    val lastTestFailure: ConnectionTestResult? = null,
    val voices: List<String> = emptyList(),
    /** What the phone's speech recognition offers, as language tags. Read when the Voice page opens; null: not asked yet. */
    val speechLanguages: List<String>? = null,
    val recognition: RecognitionMode = RecognitionMode.UNAVAILABLE,
    /** Read only for the page "What can I say?"; empty on every other, and while no session runs. */
    val sayings: List<TopicSayings> = emptyList(),
    val mediaAccess: Boolean = false,
    val assistedControl: ServiceState = ServiceState.OFF,
    val restrictedSettingsLikely: Boolean = false,
    /** What each feature in use needs from Android, and how far that is. */
    val needs: List<NeedRow> = emptyList(),
    /** The kinds that some tool can bring in. */
    val privateData: Set<PrivateData> = emptySet(),
    val memory: List<Preference> = emptyList(),
    /** Something that was to be forgotten is still there. */
    val forgetFailed: Boolean = false,
    /** What the person calls somebody, and who that is. Read only for the Memory page. */
    val peopleNames: List<Pair<String, String>> = emptyList(),
    /** Forget everything left something behind. */
    val forgetAllFailed: Boolean = false,
    /** Newest first. Read only for the Privacy page. */
    val recordings: List<Recording> = emptyList(),
    val recordingChanged: Boolean = false,
    /** Why the recording ended by itself. */
    val recordingProblem: RecordingProblem? = null,
    val taskAddressBlocked: Boolean = false,
    val modelRevision: Long = 0,
)

/** A queued click must not save a key or run a test against a different configuration. */
internal class ModelPageAction(val revision: Long, val action: SettingsIntent) : SettingsIntent

sealed interface SettingsIntent {
    /** [recordings]: at that part of Privacy, unfolded. */
    data class Open(val page: SettingsPage, val recordings: Boolean = false) : SettingsIntent

    data class SetEnabled(val on: Boolean) : SettingsIntent

    /** The settings screen went away during setup, including Back from the main page. */
    data object CancelTest : SettingsIntent

    data class SetEndpoint(val field: EndpointField, val url: String) : SettingsIntent

    /**
     * Setup in one step: save the address, the model and [key] (blank: the saved one stays), test them, and turn the
     * assistant on if the test passes. The key is not kept anywhere but the vault.
     */
    data class Connect(val endpoint: String, val model: String, val key: String) : SettingsIntent {
        override fun toString(): String = "Connect(<redacted>)"
    }

    data class SetModel(val model: String) : SettingsIntent

    data class SetSounds(val on: Boolean) : SettingsIntent

    /** Null: the phone's language. */
    data class SetSpeechLanguage(val tag: String?) : SettingsIntent

    /** Sets or replaces a key or token. The text is not kept anywhere but the vault. */
    data class SetCredential(val field: CredentialField, val text: String) : SettingsIntent {
        override fun toString(): String = "SetCredential(field=$field, text=<redacted>)"
    }

    data class RemoveCredential(val field: CredentialField) : SettingsIntent

    data class SetWebSearch(val by: WebSearch) : SettingsIntent

    data class TestSearch(val kind: SearchKind) : SettingsIntent

    data class SetVoice(val voice: String?) : SettingsIntent

    data class SetGrant(val packageName: String, val grant: Grant, val on: Boolean) : SettingsIntent

    data class SetAsking(val topic: AskingTopic, val asking: Asking) : SettingsIntent

    /** For everything, or for one [topic] that is a mix. */
    data class SetAskingPreset(val preset: AskingPreset, val topic: AskingTopic? = null) : SettingsIntent

    /** Whether results of this kind go to the provider. */
    data class SetSharing(val kind: PrivateData, val on: Boolean) : SettingsIntent

    data class SetRecording(val on: Boolean) : SettingsIntent

    data object DeleteRecordings : SettingsIntent

    data class ShareRecording(val reviewed: ReviewedRecording) : SettingsIntent

    /** Looks again at what can change outside these pages: Android's switches, after returning from its settings. */
    data object Refresh : SettingsIntent

    /** The button of the card on Setup for the [CarNeed] called [id], where Android doesn't ask in place. */
    data class OpenNeed(val id: String) : SettingsIntent

    /** Android's questions were answered. [refusedSilently]: those permissions it didn't even ask about any more. */
    data class PermissionsAnswered(val refusedSilently: Set<String>) : SettingsIntent

    /** One press on what isn't set up yet: the page where it is, of the assistant's or of the app's. */
    data class SetUp(val page: OwnPage) : SettingsIntent

    data class ForgetMemory(val key: String) : SettingsIntent

    /** What the person calls somebody. */
    data class ForgetName(val called: String) : SettingsIntent

    /** Everything that is remembered, readable or not, and the ways through apps that were learned. */
    data object ForgetAllMemory : SettingsIntent
}

/**
 * The assistant settings' state holder. It writes ordinary settings to [store], keys and tokens to their vaults, and
 * per-app grants to both [store] and the live [permissions] (revoking stops running work at once). Nothing here makes
 * a request except explicit connection and search tests.
 */
class SettingsController(
    private val store: AssistantSettingsStore,
    private val vaults: Map<CredentialField, CredentialVault>,
    private val memory: LongTermMemory,
    private val access: SpecialAccessControls,
    private val screens: SystemScreens,
    private val scope: CoroutineScope,
    private val tester: suspend () -> ConnectionTestResult,
    private val permissions: () -> AppPermissions?,
    private val voices: () -> List<String> = { emptyList() },
    /** Null while nobody may ask. */
    private val languages: suspend () -> List<String>? = { null },
    private val recognition: () -> RecognitionMode = { RecognitionMode.UNAVAILABLE },
    private val onChanged: (AssistantSettings) -> Unit = {},
    private val checkSearch: (suspend (SearchKind) -> SearchCheck)? = null,
    private val people: PeopleBook,
    private val ways: WayBook,
    privateData: Set<PrivateData> = emptySet(),
    /** What the host's features need from Android. */
    moreNeeds: List<CarNeed> = emptyList(),
    /** Messages can be answered by voice without the assistant, too. */
    repliesByVoice: () -> Boolean = { false },
    private val recordings: Recordings? = null,
    /** What the tools there are say about themselves. */
    private val sayings: () -> List<TopicSayings> = { emptyList() },
    private val openPage: (OwnPage) -> Unit = {},
) {
    private val needs = CarNeeds(ownNeeds(access, screens, repliesByVoice) + moreNeeds, { store.state.value.enabled }, access::permitted)
    private val mutable = MutableStateFlow(snapshot(AssistantSettingsUiState(privateData = privateData)))
    val state: StateFlow<AssistantSettingsUiState> = mutable.asStateFlow()
    private var probe: Job? = null

    init {
        needs.offer()
    }

    internal fun cancelProbe() {
        probe?.cancel()
        probe = null
        mutable.update {
            it.copy(
                checking = null, searchCheck = null, testing = false, testResult = null, modelRevision = it.modelRevision + 1
            )
        }
    }

    private fun runProbe(kind: SearchKind) {
        val check = checkSearch ?: return
        if (probe?.isActive == true || !store.state.value.enabled || state.value.page != SettingsPage.SEARCH) return
        mutable.update { it.copy(checking = kind, searchCheck = null) }
        probe = scope.launch {
            val result = try {
                check(kind)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SearchCheck(kind, 0, 0, "Couldn't test this service. Try again.")
            }
            ensureActive()
            mutable.update { it.copy(checking = null, searchCheck = result) }
            refresh()
        }
    }

    fun onIntent(intent: SettingsIntent) {
        if (intent is SettingsIntent.Open || intent is SettingsIntent.SetEndpoint || intent is SettingsIntent.SetCredential ||
            intent is SettingsIntent.RemoveCredential || intent is SettingsIntent.SetWebSearch || intent is SettingsIntent.SetEnabled ||
            intent is SettingsIntent.SetModel || intent is SettingsIntent.Connect
        ) cancelProbe()
        when (intent) {
            is ModelPageAction -> if (intent.revision == state.value.modelRevision) onIntent(intent.action)
            is SettingsIntent.Open -> {
                mutable.update {
                    val opened = it.copy(
                        page = intent.page, atRecordings = intent.recordings, credentialProblem = null, taskAddressBlocked = false,
                        endpointProblems = it.endpointProblems - EndpointField.PROVIDER,
                        forgetFailed = false, forgetAllFailed = false, recordingChanged = false,
                    )
                    // Talk or Android's settings may have changed something since.
                    snapshot(opened)
                }
                if (intent.page == SettingsPage.VOICE) scope.launch {
                    val offered = languages()
                    mutable.update { it.copy(speechLanguages = offered) }
                }
            }

            is SettingsIntent.SetWebSearch -> change { it.copy(webSearch = intent.by) }
            is SettingsIntent.TestSearch -> runProbe(intent.kind)
            is SettingsIntent.SetEnabled -> change { it.copy(enabled = intent.on) }
            SettingsIntent.CancelTest -> if (state.value.testing) cancelProbe()
            is SettingsIntent.SetEndpoint -> setEndpoint(intent.field, intent.url)
            is SettingsIntent.Connect -> connect(intent.endpoint.trim(), intent.model.trim(), intent.key.trim())
            is SettingsIntent.SetSounds -> change { it.copy(sounds = intent.on) }
            is SettingsIntent.SetSpeechLanguage -> if (intent.tag == null || intent.tag in state.value.speechLanguages.orEmpty()) {
                change { it.copy(speechLanguage = intent.tag) }
            }
            is SettingsIntent.SetModel -> {
                val model = intent.model.trim()
                if (model == store.state.value.provider.model) return
                if (state.value.taskConfigured || store.state.value.tested) pauseProvider()
                mutable.update { it.copy(lastTestFailure = null) }
                change { it.copy(provider = it.provider.copy(model = model), tested = false) }
            }

            is SettingsIntent.SetCredential -> {
                // A Keystore or file failure is a typed problem on the page; the vault stored nothing in that case.
                if (intent.field == CredentialField.PROVIDER_KEY &&
                    (state.value.taskAddressBlocked || EndpointField.PROVIDER in state.value.endpointProblems)
                ) return
                val address = store.state.value.searchEndpoint.takeIf { intent.field == CredentialField.SEARCH_TOKEN }
                if (address != null && !EndpointPolicy.isAllowed(address)) return
                if (intent.field == CredentialField.PROVIDER_KEY && CredentialVault.problem(intent.text.trim()) == null &&
                    (state.value.taskConfigured || store.state.value.tested)
                ) pauseProvider()
                val problem = saveKey(intent.field, intent.text)
                mutable.update {
                    it.copy(
                        credentialProblem = problem?.let { p -> intent.field to p },
                        testResult = null,
                        lastTestFailure = it.lastTestFailure.takeIf { intent.field != CredentialField.PROVIDER_KEY },
                    )
                }
                if (problem == null && intent.field == CredentialField.PROVIDER_KEY) store.update { it.copy(tested = false) }
                refresh()
                // A key appearing or going away changes whether Talk can be used.
                onChanged(store.state.value)
            }

            is SettingsIntent.RemoveCredential -> {
                if (intent.field == CredentialField.PROVIDER_KEY) pauseProvider()
                vaults.getValue(intent.field).remove()
                mutable.update {
                    it.copy(
                        credentialProblem = it.credentialProblem?.takeUnless { p -> p.first == intent.field },
                        lastTestFailure = it.lastTestFailure.takeIf { intent.field != CredentialField.PROVIDER_KEY },
                        taskAddressBlocked = it.taskAddressBlocked && intent.field != CredentialField.PROVIDER_KEY
                    )
                }
                refresh()
                onChanged(store.state.value)
            }

            is SettingsIntent.SetVoice -> change { it.copy(provider = it.provider.copy(voice = intent.voice)) }
            is SettingsIntent.SetGrant -> {
                store.setGrant(intent.packageName, intent.grant, intent.on, permissions())
                refresh()
                onChanged(store.state.value)
            }

            is SettingsIntent.SetAsking -> change { it.copy(asking = it.asking.with(intent.topic, intent.asking)) }
            is SettingsIntent.SetAskingPreset -> change { it.copy(asking = if (intent.topic == null) it.asking.with(intent.preset) else it.asking.with(intent.topic, intent.preset)) }
            is SettingsIntent.SetSharing -> change { it.copy(onPhone = if (intent.on) it.onPhone - intent.kind else it.onPhone + intent.kind) }
            is SettingsIntent.SetRecording -> change { it.copy(record = intent.on) }
            SettingsIntent.DeleteRecordings -> recordings?.deleteAll { scope.launch { refresh() } }
            is SettingsIntent.ShareRecording -> {
                // The journal appends while recording, including one last entry when it stops.
                if (state.value.page != SettingsPage.PRIVACY) return
                refresh()
                val changed = store.state.value.record || intent.reviewed.recording !in state.value.recordings
                mutable.update { it.copy(recordingChanged = changed) }
                if (!changed) recordings?.share(intent.reviewed) {
                    scope.launch { mutable.update { snapshot(it).copy(recordingChanged = true) } }
                }
            }
            SettingsIntent.Refresh -> {
                needs.returned()
                refresh()
            }

            is SettingsIntent.OpenNeed -> {
                needs.press(intent.id, screens::appInfo)
                refresh()
            }

            is SettingsIntent.PermissionsAnswered -> {
                needs.answered(intent.refusedSilently)
                refresh()
            }
            is SettingsIntent.SetUp -> openPage(intent.page)
            is SettingsIntent.ForgetMemory -> forget { memory.forget(intent.key) }
            is SettingsIntent.ForgetName -> forget { people.forget(intent.called) }
            SettingsIntent.ForgetAllMemory -> forgetAll()
        }
    }

    /** Re-reads everything that can change outside this screen (Android's switches after returning, vaults). */
    fun refresh() {
        needs.offer()
        mutable.update { snapshot(it) }
    }

    private fun change(f: (AssistantSettings) -> AssistantSettings) {
        store.update(f)
        refresh()
        onChanged(store.state.value)
    }

    /** Stop the old session before replacing its target or key. A cancelled or failed test leaves Talk off. */
    private fun pauseProvider() {
        if (store.state.value.let { it.enabled || it.tested }) change { it.copy(enabled = false, tested = false) }
    }

    /** The address is on disk before its key, or a restart could find the new key beside the old address and send it there. */
    private fun saveKey(field: CredentialField, text: String): SecretProblem? =
        if (field != CredentialField.TAVILY_KEY && !store.flush()) SecretProblem.STORAGE else try {
            vaults.getValue(field).set(text)
        } catch (_: VaultException) {
            SecretProblem.STORAGE
        }

    /**
     * What is wrong with what was typed is said before anything is changed. A key belongs to the address it was given
     * for, so with another address the old key is removed first, and a new one has to come with it.
     */
    private fun connect(address: String, model: String, key: String) {
        val vault = vaults.getValue(CredentialField.PROVIDER_KEY)
        val moves = store.state.value.provider.let { it.endpoint.trim() != address && it.addressLocked(vault.state.value) }
        val keyProblem = when {
            key.isNotEmpty() -> CredentialVault.problem(key)
            moves || vault.state.value !is VaultState.Configured -> SecretProblem.BLANK
            else -> null
        }
        val addressProblem = (EndpointPolicy.check(address) as? EndpointCheck.Invalid)?.problem
        fun problems(secret: SecretProblem?) = mutable.update {
            val others = it.endpointProblems - EndpointField.PROVIDER
            it.copy(
                endpointProblems = if (addressProblem == null) others else others + (EndpointField.PROVIDER to addressProblem),
                credentialProblem = secret?.let { p -> CredentialField.PROVIDER_KEY to p },
                taskAddressBlocked = false,
            )
        }
        problems(keyProblem)
        if (addressProblem != null || keyProblem != null || model.isEmpty()) return
        pauseProvider()
        if (moves) {
            vault.remove()
            if (vault.state.value != VaultState.Empty) {
                problems(SecretProblem.STORAGE)
                return refresh()
            }
        }
        // The same key at the same place: the old failure stands until the new test says otherwise.
        if (key.isNotEmpty() || store.state.value.provider.let { it.endpoint != address || it.model != model }) {
            mutable.update { it.copy(lastTestFailure = null) }
        }
        clearSharingForNewAddress(address)
        store.update { it.copy(provider = it.provider.copy(endpoint = address, model = model)) }
        if (key.isNotEmpty()) {
            val stored = saveKey(CredentialField.PROVIDER_KEY, key)
            if (stored != null) {
                problems(stored)
                refresh()
                return onChanged(store.state.value)
            }
        }
        refresh()
        onChanged(store.state.value)
        val revision = state.value.modelRevision
        mutable.update { it.copy(testing = true, testResult = null) }
        probe = scope.launch {
            val result = withTimeoutOrNull(20_000) { tester() }
                ?: ConnectionTestResult.Unreachable(Unreachable.TIMED_OUT)
            ensureActive()
            if (state.value.modelRevision != revision) return@launch
            mutable.update {
                it.copy(
                    testing = false, testResult = result,
                    lastTestFailure = result.takeUnless { r -> r == ConnectionTestResult.Ok },
                )
            }
            if (result == ConnectionTestResult.Ok) change { it.copy(enabled = true, tested = true) }
        }
    }

    /** A screen grant names the receiving provider. A new address needs its own yes. */
    private fun clearSharingForNewAddress(address: String) {
        val before = store.state.value
        if (before.provider.endpoint.trim() == address) return
        val live = permissions()
        for ((pkg, grants) in before.grants) {
            if (Grant.SHARE_SCREEN in grants) store.setGrant(pkg, Grant.SHARE_SCREEN, false, live)
        }
    }

    private fun setEndpoint(field: EndpointField, url: String) {
        val t = url.trim()
        val check = EndpointPolicy.check(t)
        val problem = (check as? EndpointCheck.Invalid)?.problem?.takeIf { t.isNotEmpty() }
        val current = store.state.value.provider
        val blocked = field == EndpointField.PROVIDER && current.endpoint.trim() != t &&
                current.addressLocked(vaults[CredentialField.PROVIDER_KEY]?.state?.value)
        mutable.update { s ->
            s.copy(
                endpointProblems = if (problem == null) s.endpointProblems - field else s.endpointProblems + (field to problem),
                taskAddressBlocked = if (field == EndpointField.PROVIDER) blocked else s.taskAddressBlocked,
            )
        }
        if (problem != null || blocked) return
        // A token was given for its address only. Until it is verified gone, the old address stays.
        if (field == EndpointField.SEARCH && store.state.value.searchEndpoint.trim() != t) {
            val token = CredentialField.SEARCH_TOKEN
            val vault = vaults.getValue(token)
            if (vault.state.value != VaultState.Empty) vault.remove()
            val gone = vault.state.value == VaultState.Empty
            mutable.update {
                it.copy(
                    credentialProblem = if (gone) it.credentialProblem?.takeUnless { p -> p.first == token }
                    else token to SecretProblem.STORAGE
                )
            }
            if (!gone) {
                refresh()
                return onChanged(store.state.value)
            }
        }
        if (field == EndpointField.PROVIDER) {
            clearSharingForNewAddress(t)
            mutable.update { it.copy(lastTestFailure = null) }
        }
        change {
            when (field) {
                EndpointField.PROVIDER -> it.copy(provider = it.provider.copy(endpoint = t), tested = it.tested && it.provider.endpoint.trim() == t)
                EndpointField.SEARCH -> it.copy(searchEndpoint = t)
            }
        }
    }

    private fun forget(what: () -> Unit) {
        val failed = runCatching(what).isFailure
        mutable.update { snapshot(it).copy(forgetFailed = failed, forgetAllFailed = false) }
    }

    /** All are tried, whatever becomes of the first. */
    private fun forgetAll() {
        val results = listOf(runCatching { memory.forgetAll() }, runCatching { people.forgetAll() }, runCatching { ways.forgetAll() })
        mutable.update { snapshot(it).copy(forgetFailed = false, forgetAllFailed = results.any { r -> r.isFailure }) }
    }

    private fun snapshot(s: AssistantSettingsUiState): AssistantSettingsUiState = s.copy(
        settings = store.state.value,
        credentials = vaults.mapValues { it.value.state.value },
        voices = runCatching(voices).getOrDefault(emptyList()),
        recognition = runCatching(recognition).getOrDefault(RecognitionMode.UNAVAILABLE),
        mediaAccess = access.mediaAccess(),
        assistedControl = access.assistedControl(),
        restrictedSettingsLikely = access.restrictedSettingsLikely(),
        needs = needs.rows(),
        memory = memory.view(),
        peopleNames = if (s.page != SettingsPage.MEMORY) emptyList()
        else runCatching { people.names().map { it.called to it.name } }.getOrDefault(emptyList()),
        sayings = if (s.page == SettingsPage.SAYINGS) runCatching(sayings).getOrDefault(emptyList()) else emptyList(),
        recordings = if (s.page == SettingsPage.PRIVACY) runCatching { recordings?.kept() }.getOrNull().orEmpty() else emptyList(),
        recordingProblem = recordings?.problem?.value,
    )
}
