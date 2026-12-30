// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** The two per-app grants. Both default to denied. */
enum class Grant {
    /** Operate the app: control its media session, search its catalog, act in its UI. */
    CONTROL,

    /** Send the app's screen contents to the model provider. */
    SHARE_SCREEN,
}

/**
 * Where [AppPermissions] keeps what the person allowed, so grants survive a restart when the app supplies a durable one.
 * The default, [InMemoryGrantStore], keeps them for the life of the object only (as [AppPermissions] always did).
 *
 * A store may be slow or fail; see [AppPermissions] for what each failure means. Methods are called one at a time.
 */
interface GrantStore {
    /** Everything remembered: package name to its grants. Called once, when [AppPermissions] is built. */
    fun load(): Map<String, Set<Grant>>

    /** [packageName]'s grants after a change (an empty set when it has none). Called for every grant and revoke that changed something. */
    fun save(packageName: String, grants: Set<Grant>)
}

/** A [GrantStore] in memory. [initial] seeds it, for a host that restores grants some other way. */
class InMemoryGrantStore(initial: Map<String, Set<Grant>> = emptyMap()) : GrantStore {
    private val data = HashMap<String, Set<Grant>>(initial)

    @Synchronized
    override fun load(): Map<String, Set<Grant>> = data.toMap()

    @Synchronized
    override fun save(packageName: String, grants: Set<Grant>) {
        if (grants.isEmpty()) data.remove(packageName) else data[packageName] = grants.toSet()
    }
}

/**
 * Per-app grants, default deny. Revoking notifies listeners at once, so a running app task can stop before its next
 * step. Thread-safe.
 *
 * Grants are written through to [store] (in memory unless the app passes a durable one) and read back from it when this
 * is built. **Failures fail safe**: if [GrantStore.load] throws, nothing is granted; if [GrantStore.save] throws on a
 * [grant], the grant is *not* made and the exception reaches the caller; on a [revoke] the revoke takes effect and
 * notifies at once, *then* the exception reaches the caller (a revoke must never be lost to a storage error, even if it
 * may not survive a restart).
 */
class AppPermissions(private val store: GrantStore = InMemoryGrantStore()) : PermissionView {
    private val lock = Any()
    private val grants = HashMap<String, MutableSet<Grant>>()
    private val listeners = ArrayList<(String, Grant) -> Unit>()

    init {
        val remembered = try {
            store.load()
        } catch (e: Exception) {
            emptyMap()
        }
        for ((pkg, set) in remembered) if (set.isNotEmpty()) grants[pkg] = HashSet(set)
    }

    fun grant(packageName: String, grant: Grant) = synchronized(lock) {
        val now = grants[packageName].orEmpty()
        if (grant !in now) {
            store.save(packageName, now + grant) // first: a grant that could not be recorded is not made
            grants.getOrPut(packageName) { HashSet() } += grant
        }
    }

    fun revoke(packageName: String, grant: Grant) {
        val changed = synchronized(lock) { grants[packageName]?.remove(grant) == true }
        if (!changed) return
        val saveFailure = try {
            synchronized(lock) { store.save(packageName, grants[packageName].orEmpty().toSet()) }
            null
        } catch (e: Exception) {
            e
        }
        synchronized(lock) { listeners.toList() }.forEach { it(packageName, grant) }
        if (saveFailure != null) throw saveFailure
    }

    fun granted(packageName: String, grant: Grant): Boolean =
        synchronized(lock) { grants[packageName]?.contains(grant) == true }

    override fun controlGranted(packageName: String): Boolean = granted(packageName, Grant.CONTROL)

    override fun shareGranted(packageName: String): Boolean = granted(packageName, Grant.SHARE_SCREEN)

    fun onRevoked(listener: (String, Grant) -> Unit) = synchronized(lock) { listeners += listener }
}

/** A switch per capability (the person turned web search off, the device is offline). Default: all on. */
fun interface CapabilitySwitch {
    fun enabled(capability: ToolCapability): Boolean

    companion object {
        val ALL_ON: CapabilitySwitch = CapabilitySwitch { true }
    }
}

/** The gate's stages, in the order they run. */
enum class GateStage {
    /** The capability is switched on and the tool's port is present. */
    AVAILABILITY,

    /** The per-app control grant, when the call operates an app. */
    APP_PERMISSION,

    /** A consequential call named what it would do, and the person confirmed that through the confirmation port. */
    CONFIRMATION,
}

sealed interface GateVerdict {
    data object Pass : GateVerdict

    /**
     * [reason] is a sentence for people. For a driving block, [drivingCode] is `:vehicle`'s stable decision code
     * (`driving_speed`): branch on that, never on the sentence.
     */
    data class Blocked(
        val stage: GateStage,
        val status: ResultStatus,
        val reason: String,
        val drivingCode: String? = null,
    ) : GateVerdict
}

/**
 * The deterministic checks every tool call passes, in code, outside the model. Reference resolution happens before;
 * guarded execution after. Screen-sharing grants are applied by the
 * disclosure filter, which runs on every result before a provider sees it.
 *
 * An app the person has not allowed yet is asked about in place, once: a yes is the grant (kept, and shown in settings), a
 * no holds until the conversation ends or the person allows the app themselves. One that was allowed without its screen
 * (for a search of its library, say) is asked about once more when a call works from the screen; a no there stops nothing,
 * the app is then used without its text.
 */
class Gate(
    private val switches: CapabilitySwitch,
    private val permissions: AppPermissions,
    private val monitor: DrivingMonitor,
    private val confirmations: ConfirmationPort,
    private val metrics: AssistantMetrics,
    /** An app's name for a question to the person. */
    private val appName: (String) -> String = { it },
    /** A question came up, for a host that says it aloud. Null: it was answered or dropped. */
    private val onQuestion: (Consequence?) -> Unit = {},
) {
    /** Confirmations currently waiting for the person (End clears them by cancelling the task). */
    @Volatile
    var pendingConfirmations: Int = 0
        private set

    /** Where a spoken answer goes while a question waits. */
    private var spoken: CompletableDeferred<ConfirmationAnswer>? = null

    /** Apps the person said no to in this conversation, or stopped allowing during it. */
    private val refused = HashSet<String>()

    /** The same for what is on their screens. */
    private val unshared = HashSet<String>()

    init {
        permissions.onRevoked { app, grant -> synchronized(refused) { (if (grant == Grant.CONTROL) refused else unshared) += app } }
    }

    /** A new conversation may ask again. */
    fun forgetRefusals() = synchronized(refused) {
        refused.clear()
        unshared.clear()
    }

    /** The person's spoken yes or no to the question that waits now. False when none does. */
    fun answer(approved: Boolean): Boolean =
        spoken?.complete(if (approved) ConfirmationAnswer.APPROVED else ConfirmationAnswer.DECLINED) == true

    internal fun availability(tool: Tool): Availability =
        if (switches.enabled(tool.capability)) tool.availability() else Availability.Unavailable("That's turned off.")

    private fun unavailable(tool: Tool): GateVerdict.Blocked? =
        (availability(tool) as? Availability.Unavailable)?.let {
            blocked(GateStage.AVAILABILITY, ResultStatus.UNAVAILABLE, it.reason)
        }

    private fun notAllowed(assessment: Assessment): String? =
        assessment.app?.takeIf { assessment.needsControlGrant && !permissions.controlGranted(it) }

    private fun refusal(reason: String) = blocked(GateStage.APP_PERMISSION, ResultStatus.NOT_PERMITTED, reason)

    private suspend fun allow(tool: Tool, app: String, readsScreen: Boolean): GateVerdict.Blocked? {
        if (synchronized(refused) { app in refused }) {
            return refusal("You haven't allowed that app. You can in Assistant settings, App permissions.")
        }
        val name = appName(app)
        val words = if (readsScreen) {
            "Let the assistant use $name? It taps and types there, and what it reads on $name's screen goes to your AI provider."
        } else {
            "Let the assistant search and control $name?"
        }
        if (!confirm(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words))) {
            synchronized(refused) { refused += app }
            return refusal("You didn't allow that app. Nothing was done.")
        }
        return try {
            permissions.grant(app, Grant.CONTROL)
            if (readsScreen) permissions.grant(app, Grant.SHARE_SCREEN)
            null
        } catch (e: Exception) {
            refusal("That permission couldn't be saved. Nothing was done.")
        }
    }

    /** The app may be used, and a call works from its screen, which may not be shared. */
    private suspend fun shareScreen(tool: Tool, app: String) {
        if (permissions.shareGranted(app) || synchronized(refused) { app in unshared }) return
        val name = appName(app)
        val words = "Let the assistant read $name's screen? What it reads there goes to your AI provider."
        if (!confirm(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words))) {
            synchronized(refused) { unshared += app }
            return
        }
        try {
            permissions.grant(app, Grant.SHARE_SCREEN)
        } catch (_: Exception) {
            // Not saved, so not shared: the tool says what it could not read.
        }
    }

    suspend fun check(tool: Tool, assessment: Assessment, localWorkflow: Boolean = false): GateVerdict {
        unavailable(tool)?.let { return it }
        // A mistake in the tool, found before anybody is asked anything: without the words there is no fair question.
        if (tool.sensitivity == Sensitivity.CONSEQUENTIAL && assessment.consequence == null &&
            assessment.noConsequenceBecause == null
        ) {
            return blocked(
                GateStage.CONFIRMATION, ResultStatus.UNSUPPORTED,
                "I can't tell you what that would do, so I didn't do it.",
            )
        }
        // Local replay never asks to regain a revoked grant or to share anything with a model.
        notAllowed(assessment)?.let { app ->
            if (localWorkflow) return refusal("This workflow needs permission to control the app. Nothing was done there.")
            allow(tool, app, assessment.readsScreen)?.let { return it }
        }
        if (!localWorkflow) {
            assessment.app?.takeIf { assessment.needsControlGrant && assessment.readsScreen }?.let { shareScreen(tool, it) }
        }
        monitor.recheck()
        assessment.consequence?.let { consequence ->
            if (!confirm(tool.name, consequence)) {
                return blocked(GateStage.CONFIRMATION, ResultStatus.DECLINED, "Not confirmed. Nothing was done.")
            }
            // Approval cannot override a switch or grant revoked while the question was on screen.
            unavailable(tool)?.let { return it }
            notAllowed(assessment)?.let { return refusal("You stopped allowing that app. Nothing was done.") }
        }
        return GateVerdict.Pass
    }

    /**
     * Asks through the confirmation port and counts it; a spoken answer ([answer]) counts as much as a touch, and the
     * first of the two is it. Cancellation propagates (Stop and End dismiss the sheet).
     */
    suspend fun confirm(toolName: String, consequence: Consequence): Boolean {
        metrics.confirmationAsked(consequence.kind)
        pendingConfirmations++
        val said = CompletableDeferred<ConfirmationAnswer>()
        spoken = said
        val answer = try {
            onQuestion(consequence)
            coroutineScope {
                val shown = async(start = CoroutineStart.UNDISPATCHED) {
                    confirmations.confirm(ConfirmationRequest(consequence.kind, toolName, consequence.whatWillHappen))
                }
                select<ConfirmationAnswer> {
                    shown.onAwait { it }
                    said.onAwait { it }
                }.also { shown.cancel() }
            }
        } finally {
            pendingConfirmations--
            if (spoken === said) spoken = null
            onQuestion(null)
        }
        if (answer != ConfirmationAnswer.APPROVED) metrics.count(Counter.CONFIRMATIONS_DECLINED)
        return answer == ConfirmationAnswer.APPROVED
    }

    private fun blocked(
        stage: GateStage,
        status: ResultStatus,
        reason: String,
        drivingCode: String? = null,
    ): GateVerdict.Blocked {
        metrics.count(Counter.GATE_BLOCKED)
        return GateVerdict.Blocked(stage, status, reason, drivingCode)
    }
}
