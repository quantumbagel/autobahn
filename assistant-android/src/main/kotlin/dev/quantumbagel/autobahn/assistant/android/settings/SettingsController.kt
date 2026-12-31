// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.journal.Recording
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem
import dev.quantumbagel.autobahn.assistant.android.journal.Recordings
import dev.quantumbagel.autobahn.assistant.android.ports.AppCapabilities
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointCheck
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.ToolCheck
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
import dev.quantumbagel.autobahn.assistant.metrics.MetricsSnapshot
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.TopicSayings
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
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

enum class SettingsPage { MAIN, SAYINGS, READY, VOICE, PROVIDER, SEARCH, ASKING, APPS, MEMORY, PRIVACY }

enum class EndpointField { PROVIDER, SEARCH, PLACES }

enum class CredentialField {
    PROVIDER_KEY, SEARCH_TOKEN, PLACES_TOKEN, TAVILY_KEY, GOOGLE_PLACES_KEY,
}

enum class SearchKind(val sample: String) { WEB("lunar eclipse"), PLACES("public libraries in London") }

data class SearchCheck(val kind: SearchKind, val count: Int, val elapsedMs: Long, val failure: String? = null)

/** Why the last change to [workflow] was refused, in `WorkflowBook`'s words for the person. */
data class WorkflowProblem(val workflow: String, val message: String)

/** Why the last change to what is remembered was not made. */
enum class MemoryProblem { VALUE, STORAGE }

/** A two-step special access: Autobahn's own opt-in (component enabled) and Android's switch. */
data class SpecialAccessState(
    val optedIn: Boolean = false,
    val componentEnabled: Boolean = false,
    val grantedInAndroid: Boolean = false,
    /** It is on in Android, but Android didn't connect it. Turning it off and on there helps. */
    val stuck: Boolean = false,
)

/** Opens Android's own settings screens. The app supplies an implementation; tests use a recorder. */
interface SystemScreens {
    fun notificationAccess()

    fun accessibility()

    /** App info, where a sideloaded install allows restricted settings. */
    fun appInfo()
}

/** The optional services' consent switches, behind an interface so the JVM tests need no Android. */
interface SpecialAccessControls {
    fun mediaAccess(): SpecialAccessState

    fun setMediaAccessComponent(on: Boolean)

    fun assistedControl(): SpecialAccessState

    fun setAssistedControlComponent(on: Boolean)

    /** Android 13+ keeps its switches from an install that did not come from an app store, and hasn't let go of them yet. */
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
    /** The key of a voice service that is gone could not be verified removed yet. */
    val oldKeysLeft: Boolean = false,
    val credentialProblem: Pair<CredentialField, SecretProblem>? = null,
    val endpointProblems: Map<EndpointField, EndpointProblem> = emptyMap(),
    val testing: Boolean = false,
    val testingTools: Boolean = false,
    val toolCheck: ToolCheck? = null,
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
    val apps: List<AppCapabilities> = emptyList(),
    val mediaAccess: SpecialAccessState = SpecialAccessState(),
    val assistedControl: SpecialAccessState = SpecialAccessState(),
    val restrictedSettingsLikely: Boolean = false,
    /** What each feature needs from Android, and how far that is. */
    val needs: List<NeedRow> = emptyList(),
    /** The kinds that some tool can bring in. */
    val privateData: Set<PrivateData> = emptySet(),
    val memory: List<Preference> = emptyList(),
    val memoryProblem: MemoryProblem? = null,
    /** What the person calls somebody, and who that is. Read only for the Memory page. */
    val peopleNames: List<Pair<String, String>> = emptyList(),

    /** The apps with a way that is known, and for each the sentences it is for. */
    val ways: List<KnownWays> = emptyList(),
    /** Read only for the Memory page; empty on every other. */
    val workflows: List<Workflow> = emptyList(),
    val workflowsUnreadable: Boolean = false,
    val workflowProblem: WorkflowProblem? = null,
    /** Forget everything left something behind. */
    val forgetAllFailed: Boolean = false,
    /** Read only for the Provider page; null on every other, and while no session runs. */
    val usage: SessionUsage? = null,
    /** Newest first. Read only for the Recording page; empty on every other. */
    val recordings: List<Recording> = emptyList(),
    /** Why the recording ended by itself. */
    val recordingProblem: RecordingProblem? = null,
    val taskAddressBlocked: Boolean = false,
    val modelRevision: Long = 0,
) {
    internal val canTestTask: Boolean
        get() = page == SettingsPage.PROVIDER && taskConfigured && !taskAddressBlocked &&
                EndpointField.PROVIDER !in endpointProblems && credentialProblem?.first != CredentialField.PROVIDER_KEY &&
                !testing && !testingTools
}

/** A queued click must not save a key or run a test against a different configuration. */
internal class ModelPageAction(val revision: Long, val action: SettingsIntent) : SettingsIntent

/** The sentences for which a way through the app [app] (its package) is known, with "…" for what is said in them. */
data class KnownWays(val app: String, val label: String, val sentences: List<String>)

sealed interface SettingsIntent {
    /** [recordings]: at that part of Privacy, unfolded. */
    data class Open(val page: SettingsPage, val recordings: Boolean = false) : SettingsIntent

    data class SetEnabled(val on: Boolean) : SettingsIntent

    data class SetEndpoint(val field: EndpointField, val url: String) : SettingsIntent

    /** Save the preview as one edit: a refused address must not change the model either. */
    data class SetTaskProvider(val endpoint: String, val model: String) : SettingsIntent {
        override fun toString(): String = "SetTaskProvider(<redacted>)"
    }

    /**
     * Setup in one step: save the address, the model and [key] (blank: the saved one stays), test them, and turn the
     * assistant on if the test passes. The key is not kept anywhere but the vault.
     */
    data class Connect(val endpoint: String, val model: String, val key: String) : SettingsIntent {
        override fun toString(): String = "Connect(<redacted>)"
    }

    data class SetModel(val model: String) : SettingsIntent

    /** The person has read that their voice service is gone. */
    data object VoiceServiceGoneRead : SettingsIntent

    data class SetSounds(val on: Boolean) : SettingsIntent
    data class SetListenAfterQuestions(val on: Boolean) : SettingsIntent

    /** Null: the phone's language. */
    data class SetSpeechLanguage(val tag: String?) : SettingsIntent

    data class SetStreaming(val on: Boolean) : SettingsIntent

    /** Sets or replaces a key or token. The text is not kept anywhere but the vault. */
    data class SetCredential(val field: CredentialField, val text: String) : SettingsIntent {
        override fun toString(): String = "SetCredential(field=$field, text=<redacted>)"
    }

    data class RemoveCredential(val field: CredentialField) : SettingsIntent

    data object TestConnection : SettingsIntent

    data object TestTools : SettingsIntent

    data class SetSearchMode(val kind: SearchKind, val mode: SearchMode) : SettingsIntent

    data class TestSearch(val kind: SearchKind) : SettingsIntent

    /** Web search in one step: save [key] (blank: there is one, or none is needed), choose [mode] and try it. */
    data class UseWebSearch(val mode: SearchMode, val key: String = "") : SettingsIntent {
        override fun toString(): String = "UseWebSearch(mode=$mode, key=<redacted>)"
    }

    data class SetVoice(val voice: String?) : SettingsIntent

    data class SetVerbosity(val verbosity: Verbosity) : SettingsIntent

    data class SetGrant(val packageName: String, val grant: Grant, val on: Boolean) : SettingsIntent

    data class SetAsking(val topic: AskingTopic, val asking: Asking) : SettingsIntent

    data class SetAskingPreset(val preset: AskingPreset) : SettingsIntent

    /** Whether results of this kind go to the provider. */
    data class SetSharing(val kind: PrivateData, val on: Boolean) : SettingsIntent

    data class SetRecording(val on: Boolean) : SettingsIntent

    data object DeleteRecordings : SettingsIntent

    data class ShareRecording(val id: String) : SettingsIntent

    data object RefreshApps : SettingsIntent

    /** Looks again at what can change outside these pages: Android's switches, after returning from its settings. */
    data object Refresh : SettingsIntent

    data class SetMediaAccess(val on: Boolean) : SettingsIntent

    /** The button of a card on "Ready for the car", where Android doesn't ask in place. [ids]: what of the card the person wants. */
    data class OpenNeeds(val ids: Set<String>) : SettingsIntent

    /** Android's questions were answered. [refusedSilently]: those permissions it didn't even ask about any more. */
    data class PermissionsAnswered(val refusedSilently: Set<String>) : SettingsIntent

    data object OpenNotificationAccess : SettingsIntent

    data class SetAssistedControl(val on: Boolean) : SettingsIntent

    data object OpenAppInfo : SettingsIntent

    /** One press on what isn't set up yet: the page where it is, of the assistant's or of the app's. */
    data class SetUp(val page: OwnPage) : SettingsIntent

    data class EditMemory(val key: String, val value: String) : SettingsIntent

    data class ForgetMemory(val key: String) : SettingsIntent

    /** What the person calls somebody. */
    data class ForgetName(val called: String) : SettingsIntent

    /** Every way through [app], by its package. */
    data class ForgetWays(val app: String) : SettingsIntent

    /**
     * [selected] is the workflow as the person saw it when they chose it; without it, the one the page lists as [name].
     * Another workflow saved under that name since is left alone.
     */
    data class RenameWorkflow(val name: String, val newName: String, val selected: Workflow? = null) : SettingsIntent

    /** [selected] as for [RenameWorkflow]. */
    data class ForgetWorkflow(val name: String, val selected: Workflow? = null) : SettingsIntent

    /** What is remembered and the workflows, readable or not. */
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
    private val apps: () -> List<AppCapabilities>,
    private val permissions: () -> AppPermissions?,
    private val voices: () -> List<String> = { emptyList() },
    /** Null while nobody may ask. */
    private val languages: suspend () -> List<String>? = { null },
    private val recognition: () -> RecognitionMode = { RecognitionMode.UNAVAILABLE },
    private val onChanged: (AssistantSettings) -> Unit = {},
    private val checkTools: (suspend () -> ToolCheck)? = null,
    private val checkSearch: (suspend (SearchKind) -> SearchCheck)? = null,
    private val workflows: WorkflowBook = WorkflowBook(),
    private val people: PeopleBook = PeopleBook(),
    private val ways: WayBook = WayBook(),
    private val metrics: () -> MetricsSnapshot? = { null },
    privateData: Set<PrivateData> = emptySet(),
    /** What the host's features need from Android. */
    moreNeeds: List<CarNeed> = emptyList(),
    private val recordings: Recordings? = null,
    /** What the tools there are say about themselves. */
    private val sayings: () -> List<TopicSayings> = { emptyList() },
    private val openPage: (OwnPage) -> Unit = {},
) {
    private val needs = CarNeeds(ownNeeds(access, screens, ::onIntent) + moreNeeds, access::permitted)
    private val mutable = MutableStateFlow(snapshot(AssistantSettingsUiState(privateData = privateData)))
    val state: StateFlow<AssistantSettingsUiState> = mutable.asStateFlow()
    private var probe: Job? = null

    internal fun cancelProbe() {
        probe?.cancel()
        probe = null
        mutable.update {
            it.copy(
                checking = null, searchCheck = null, testing = false, testResult = null,
                testingTools = false, toolCheck = null, modelRevision = it.modelRevision + 1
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
            intent is SettingsIntent.RemoveCredential || intent is SettingsIntent.SetSearchMode || intent is SettingsIntent.SetEnabled ||
            intent is SettingsIntent.SetModel || intent is SettingsIntent.SetStreaming || intent is SettingsIntent.SetTaskProvider ||
            intent is SettingsIntent.Connect
        ) cancelProbe()
        when (intent) {
            is ModelPageAction -> if (intent.revision == state.value.modelRevision) onIntent(intent.action)
            is SettingsIntent.Open -> {
                mutable.update {
                    val opened = it.copy(
                        page = intent.page, atRecordings = intent.recordings, credentialProblem = null, taskAddressBlocked = false,
                        endpointProblems = it.endpointProblems - EndpointField.PROVIDER,
                        memoryProblem = null, workflowProblem = null, forgetAllFailed = false,
                    )
                    // Talk or Android's settings may have changed something since.
                    snapshot(opened)
                }
                if (intent.page == SettingsPage.APPS) refreshApps()
                if (intent.page == SettingsPage.VOICE) scope.launch {
                    val offered = languages()
                    mutable.update { it.copy(speechLanguages = offered) }
                }
            }

            is SettingsIntent.SetSearchMode -> change {
                when (intent.kind) {
                    SearchKind.WEB -> it.copy(webMode = intent.mode)
                    SearchKind.PLACES -> it.copy(placesMode = intent.mode)
                }
            }

            is SettingsIntent.TestSearch -> runProbe(intent.kind)
            is SettingsIntent.UseWebSearch -> {
                if (intent.key.isNotBlank()) onIntent(SettingsIntent.SetCredential(CredentialField.TAVILY_KEY, intent.key.trim()))
                if (intent.key.isBlank() || state.value.credentialProblem?.first != CredentialField.TAVILY_KEY) {
                    onIntent(SettingsIntent.SetSearchMode(SearchKind.WEB, intent.mode))
                    if (state.value.searchConfigured(SearchKind.WEB)) runProbe(SearchKind.WEB)
                }
            }

            is SettingsIntent.SetEnabled -> change { it.copy(enabled = intent.on) }
            is SettingsIntent.SetEndpoint -> setEndpoint(intent.field, intent.url)
            is SettingsIntent.Connect -> connect(intent.endpoint.trim(), intent.model.trim(), intent.key.trim())
            is SettingsIntent.SetTaskProvider -> setEndpoint(EndpointField.PROVIDER, intent.endpoint, intent.model)
            SettingsIntent.VoiceServiceGoneRead -> change { it.copy(voiceServiceGone = false) }
            is SettingsIntent.SetSounds -> change { it.copy(sounds = intent.on) }
            is SettingsIntent.SetListenAfterQuestions -> change { it.copy(listenAfterQuestions = intent.on) }
            is SettingsIntent.SetSpeechLanguage -> if (intent.tag == null || intent.tag in state.value.speechLanguages.orEmpty()) {
                change { it.copy(speechLanguage = intent.tag) }
            }
            is SettingsIntent.SetModel -> {
                mutable.update { it.copy(lastTestFailure = null) }
                change { it.copy(provider = it.provider.copy(model = intent.model.trim())) }
            }

            is SettingsIntent.SetStreaming -> change { it.copy(provider = it.provider.copy(streaming = intent.on)) }
            is SettingsIntent.SetCredential -> {
                // A Keystore or file failure is a typed problem on the page; the vault stored nothing in that case.
                if (intent.field == CredentialField.PROVIDER_KEY &&
                    (state.value.taskAddressBlocked || EndpointField.PROVIDER in state.value.endpointProblems)
                ) return
                val address = store.state.value.searchAddress(intent.field)
                if (address != null && !EndpointPolicy.isAllowed(address)) return
                // The address is on disk before its key, or a restart could find the new key beside the old address.
                val problem = if (address != null && !store.flush()) SecretProblem.STORAGE else try {
                    vaults.getValue(intent.field).set(intent.text)
                } catch (e: VaultException) {
                    SecretProblem.STORAGE
                }
                mutable.update {
                    it.copy(
                        credentialProblem = problem?.let { p -> intent.field to p },
                        testResult = null,
                        lastTestFailure = it.lastTestFailure.takeIf { intent.field != CredentialField.PROVIDER_KEY },
                    )
                }
                refresh()
                // A key appearing or going away changes whether Talk can be used.
                onChanged(store.state.value)
            }

            is SettingsIntent.RemoveCredential -> {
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

            SettingsIntent.TestConnection -> if (canStartTaskTest()) {
                val revision = state.value.modelRevision
                mutable.update { it.copy(testing = true, testResult = null) }
                probe = scope.launch {
                    val result = withTimeoutOrNull(20_000) { tester() }
                        ?: ConnectionTestResult.Unreachable(Unreachable.TIMED_OUT)
                    ensureActive()
                    mutable.update {
                        if (it.modelRevision == revision) it.copy(
                            testing = false,
                            testResult = result,
                            lastTestFailure = result.takeUnless { r -> r == ConnectionTestResult.Ok },
                        ) else it
                    }
                }
            }

            SettingsIntent.TestTools -> if (canStartTaskTest() && checkTools != null && store.state.value.enabled) {
                val revision = state.value.modelRevision
                mutable.update { it.copy(testingTools = true, toolCheck = null) }
                probe = scope.launch {
                    val result = checkTools.invoke()
                    ensureActive()
                    mutable.update {
                        if (it.modelRevision == revision) it.copy(
                            testingTools = false,
                            toolCheck = result
                        ) else it
                    }
                }
            }

            is SettingsIntent.SetVoice -> change { it.copy(provider = it.provider.copy(voice = intent.voice)) }
            is SettingsIntent.SetVerbosity -> change { it.copy(provider = it.provider.copy(verbosity = intent.verbosity)) }
            is SettingsIntent.SetGrant -> {
                // Reading an app's screen is part of using it. Whoever turned that off for the app keeps it off.
                if (intent.on && intent.grant == Grant.CONTROL && !store.grantStore.withdrawn(intent.packageName, Grant.SHARE_SCREEN)) {
                    store.setGrant(intent.packageName, Grant.SHARE_SCREEN, true, permissions())
                }
                if (intent.grant == Grant.CONTROL) store.setGrant(intent.packageName, Grant.CONFIRMED, intent.on, permissions())
                store.setGrant(intent.packageName, intent.grant, intent.on, permissions())
                refreshApps()
                refresh()
                onChanged(store.state.value)
            }

            is SettingsIntent.SetAsking -> change { it.copy(asking = it.asking.with(intent.topic, intent.asking)) }
            is SettingsIntent.SetAskingPreset -> change { it.copy(asking = it.asking.with(intent.preset)) }
            is SettingsIntent.SetSharing -> change { it.copy(onPhone = if (intent.on) it.onPhone - intent.kind else it.onPhone + intent.kind) }
            is SettingsIntent.SetRecording -> change { it.copy(record = intent.on) }
            SettingsIntent.DeleteRecordings -> recordings?.deleteAll { scope.launch { refresh() } }
            is SettingsIntent.ShareRecording -> recordings?.share(intent.id)
            SettingsIntent.RefreshApps -> refreshApps()
            SettingsIntent.Refresh -> {
                needs.returned()
                refresh()
            }

            is SettingsIntent.OpenNeeds -> {
                needs.press(intent.ids, screens::appInfo)
                refresh()
            }

            is SettingsIntent.PermissionsAnswered -> {
                needs.answered(intent.refusedSilently)
                refresh()
            }
            is SettingsIntent.SetMediaAccess -> {
                access.setMediaAccessComponent(intent.on)
                change { it.copy(mediaAccessOptIn = intent.on) }
            }

            SettingsIntent.OpenNotificationAccess -> screens.notificationAccess()
            is SettingsIntent.SetAssistedControl -> {
                access.setAssistedControlComponent(intent.on)
                change { it.copy(assistedControlOptIn = intent.on) }
            }

            SettingsIntent.OpenAppInfo -> screens.appInfo()
            is SettingsIntent.SetUp -> openPage(intent.page)
            is SettingsIntent.EditMemory -> memoryOp { memory.edit(intent.key, intent.value) }
            is SettingsIntent.ForgetMemory -> memoryOp { memory.forget(intent.key) }
            is SettingsIntent.ForgetName -> memoryOp { people.forget(intent.called) }
            is SettingsIntent.ForgetWays -> memoryOp { ways.forgetApp(intent.app) }
            is SettingsIntent.RenameWorkflow ->
                workflowOp(intent.name, intent.selected) { workflows.rename(intent.name, intent.newName) }

            is SettingsIntent.ForgetWorkflow -> workflowOp(intent.name, intent.selected) { workflows.forget(intent.name) }
            SettingsIntent.ForgetAllMemory -> forgetAll()
        }
    }

    /** Re-reads everything that can change outside this screen (Android's switches after returning, vaults). */
    fun refresh() = mutable.update { snapshot(it) }

    private fun refreshApps() = mutable.update { it.copy(apps = runCatching(apps).getOrDefault(emptyList())) }

    private fun change(f: (AssistantSettings) -> AssistantSettings) {
        store.update(f)
        refresh()
        onChanged(store.state.value)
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
        store.update { it.copy(provider = it.provider.copy(endpoint = address, model = model)) }
        if (key.isNotEmpty()) {
            val stored = try {
                vault.set(key)
            } catch (_: VaultException) {
                SecretProblem.STORAGE
            }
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
            if (result == ConnectionTestResult.Ok) change { it.copy(enabled = true) }
        }
    }

    private fun canStartTaskTest(): Boolean = probe?.isActive != true && state.value.canTestTask &&
            state.value.settings.provider == store.state.value.provider && vaults[CredentialField.PROVIDER_KEY]?.isConfigured == true

    private fun setEndpoint(field: EndpointField, url: String, model: String? = null) {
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
        val token = when (field) {
            EndpointField.PROVIDER -> null
            EndpointField.SEARCH -> CredentialField.SEARCH_TOKEN
            EndpointField.PLACES -> CredentialField.PLACES_TOKEN
        }
        // A token was given for its address only. Until it is verified gone, the old address stays.
        if (token != null && store.state.value.searchAddress(token)?.trim() != t) {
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
        if (token == null) mutable.update { it.copy(lastTestFailure = null) }
        change {
            when (field) {
                EndpointField.PROVIDER -> it.copy(
                    provider = it.provider.copy(
                        endpoint = t,
                        model = model?.trim() ?: it.provider.model
                    )
                )

                EndpointField.SEARCH -> it.copy(searchEndpoint = t)
                EndpointField.PLACES -> it.copy(placesEndpoint = t)
            }
        }
    }

    private fun memoryOp(op: () -> Unit) {
        val problem = runCatching(op).exceptionOrNull()?.let {
            if (it is IllegalArgumentException) MemoryProblem.VALUE else MemoryProblem.STORAGE
        }
        mutable.update { snapshot(it).copy(memoryProblem = problem, forgetAllFailed = false) }
    }

    private fun workflowOp(name: String, selected: Workflow?, op: () -> Unit) {
        val expected = selected ?: state.value.workflows.firstOrNull { it.name == name }
        val problem = runCatching {
            // The book's own lock: Talk can't save another workflow between the check and the change.
            synchronized(workflows) {
                val now = workflows.find(name)
                require(now == null || now == expected) { "This workflow has changed. Check its steps and try again." }
                op()
            }
        }.exceptionOrNull()?.let { WorkflowProblem(name, it.message.orEmpty()) }
        mutable.update { snapshot(it).copy(workflowProblem = problem, forgetAllFailed = false) }
    }

    /** All are tried, whatever becomes of the first. */
    private fun forgetAll() {
        val results = listOf(runCatching { memory.forgetAll() }, runCatching { workflows.forgetAll() }, runCatching { people.forgetAll() }, runCatching { ways.forgetAll() })
        mutable.update {
            snapshot(it).copy(
                memoryProblem = null, workflowProblem = null, forgetAllFailed = results.any { r -> r.isFailure },
            )
        }
    }

    private fun knownWays(): List<KnownWays> {
        val labels = apps().associate { it.packageName to it.label }
        return ways.view().groupBy { it.app }.map { (app, all) -> (labels[app] ?: app).let { label -> KnownWays(app, label, all.map { it.shown(label) }) } }.sortedBy { it.label.lowercase() }
    }

    private fun usage(page: SettingsPage): SessionUsage? =
        if (page == SettingsPage.PROVIDER) runCatching(metrics).getOrNull()?.sessionUsage() else null

    private fun snapshot(s: AssistantSettingsUiState): AssistantSettingsUiState {
        val kept: Result<List<Workflow>> =
            if (s.page == SettingsPage.MEMORY) runCatching { workflows.view() } else Result.success(emptyList())
        return s.copy(
            settings = store.state.value,
            credentials = vaults.mapValues { it.value.state.value },
            oldKeysLeft = store.oldKeysLeft,
            voices = runCatching(voices).getOrDefault(emptyList()),
            recognition = runCatching(recognition).getOrDefault(RecognitionMode.UNAVAILABLE),
            mediaAccess = access.mediaAccess(),
            assistedControl = access.assistedControl(),
            restrictedSettingsLikely = access.restrictedSettingsLikely(),
            needs = needs.rows(),
            memory = memory.view(),
            peopleNames = if (s.page != SettingsPage.MEMORY) emptyList()
            else runCatching { people.names().map { it.called to it.name } }.getOrDefault(emptyList()),
            ways = if (s.page != SettingsPage.MEMORY) emptyList() else runCatching(::knownWays).getOrDefault(emptyList()),
            workflows = kept.getOrDefault(emptyList()),
            workflowsUnreadable = kept.isFailure,
            usage = usage(s.page),
            sayings = if (s.page == SettingsPage.SAYINGS) runCatching(sayings).getOrDefault(emptyList()) else emptyList(),
            recordings = if (s.page == SettingsPage.PRIVACY) runCatching { recordings?.kept() }.getOrNull().orEmpty() else emptyList(),
            recordingProblem = recordings?.problem?.value,
        )
    }
}
