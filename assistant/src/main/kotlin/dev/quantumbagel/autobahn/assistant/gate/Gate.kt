// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer.End
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.port.Countdown
import dev.quantumbagel.autobahn.assistant.port.OpenDraft
import dev.quantumbagel.autobahn.assistant.session.OnPhone
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SharingPort
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tools.PersonWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The two per-app grants. Both default to denied. */
enum class Grant {
    /** Operate the app: control its media session, search its catalog, act in its UI. */
    CONTROL,

    /** Send the app's screen contents to the model provider. */
    SHARE_SCREEN,
}

/**
 * Where [AppPermissions] keeps what the person allowed, so that grants survive a restart.
 *
 * A store may be slow or fail; see [AppPermissions] for what each failure means. Methods are called one at a time.
 */
interface GrantStore {
    /** Everything remembered: package name to its grants. Called once, when [AppPermissions] is built. */
    fun load(): Map<String, Set<Grant>>

    /** [packageName]'s grants after a change (an empty set when it has none). Called for every grant and revoke that changed something. */
    fun save(packageName: String, grants: Set<Grant>)

    /** Whether the person had allowed [packageName] this and has taken it back since. */
    fun withdrawn(packageName: String, grant: Grant): Boolean = false
}

/** What counts as taken back once the grants change from [before] to [now]. */
fun Set<Grant>.withdrawnAfter(before: Set<Grant>, now: Set<Grant>): Set<Grant> = this + (before - now) - now

/**
 * Per-app grants, default deny. Revoking notifies listeners at once, so a running app task can stop before its next
 * step. Thread-safe.
 *
 * Grants are written through to [store] and read back from it when this is built. **Failures fail safe**: if [GrantStore.load] throws, nothing is granted; if [GrantStore.save] throws on a
 * [grant], the grant is *not* made and the exception reaches the caller; on a [revoke] the revoke takes effect and
 * notifies at once, *then* the exception reaches the caller (a revoke must never be lost to a storage error, even if it
 * may not survive a restart).
 */
class AppPermissions(private val store: GrantStore) : PermissionView {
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

    /** The person took this back, which holds also where they'd rather not be asked. In doubt they did. */
    fun withdrawn(packageName: String, grant: Grant): Boolean =
        runCatching { store.withdrawn(packageName, grant) }.getOrDefault(true)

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

/** Who wants a tool call made. */
enum class Asker {
    /** The person, in a turn. A model chose the call, now or when it found the way that is taken again. */
    TURN,

    /** The person, in words the phone understood without a model. */
    LOCAL_COMMAND,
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
    /** [text]: the words of [Consequence.draft] the person said yes to. Null where there was no such question. */
    data class Pass(val text: String? = null, internal val playerUndo: ((String) -> Boolean)? = null) : GateVerdict

    /**
     * [reason] is a sentence for people. [unanswered]: nobody said no, but nobody said yes in time either.
     */
    data class Blocked(
        val stage: GateStage,
        val status: ResultStatus,
        val reason: String,
        val unanswered: Boolean = false,
    ) : GateVerdict
}

/**
 * The deterministic checks every tool call passes, in code, outside the model. Reference resolution happens before;
 * guarded execution after. Screen-sharing grants are applied by the
 * disclosure filter, which runs on every result before a provider sees it.
 *
 * Naming a player can allow that media request without allowing later control of the app. Using its screen is a separate
 * decision. Screen sharing always takes its own yes. A no still allows the phone to work with the controls locally.
 *
 * **When to ask** ([asking]) is the person's choice by kind, and decided only here, in [confirm]. It leaves out the question
 * and nothing else: every other check, the look at the effect and the report stay. A message or a call can't be taken back, so
 * without a question the person is told who and what first, and has a few seconds to stop it ([Countdown]).
 */
class Gate(
    private val switches: CapabilitySwitch,
    private val permissions: AppPermissions,
    private val confirmations: ConfirmationPort,
    private val metrics: AssistantMetrics,
    /** An app's name for a question to the person. */
    private val appName: (String) -> String = { it },
    /** A question came up for this task, for a host that says it aloud. Null: it was answered or dropped. [goes]: it is none, see [Countdown]. */
    private val onQuestion: (Consequence?, task: Long, goes: Boolean) -> Unit = { _, _, _ -> },
    /** True only after the whole warning for this action played. Silence or interrupted playback needs an explicit yes. */
    private val said: suspend () -> Boolean = { false },
    private val asking: AskingPort = AskingPort.ALWAYS,
    private val providerName: () -> String? = { null },
    sharing: SharingPort = SharingPort.ALL,
) {
    private val onPhone = OnPhone(sharing)

    /** Confirmations currently waiting for the person (End clears them by cancelling the task). */
    @Volatile
    var pendingConfirmations: Int = 0
        private set

    /** The question the person has before them, and where a spoken answer to it goes. */
    private class Asked(val draft: OpenDraft?, val countdown: Countdown?) {
        val said = CompletableDeferred<ConfirmationAnswer>()
    }

    private var asked: Asked? = null

    /** Questions come one at a time, in the order they came up. */
    private val oneAtATime = Mutex()

    /** What the question that waits now would send, if it is about a message. */
    val draft: OpenDraft? get() = asked?.draft

    /** A yes that answers later steps of [kinds] in [app] too, in the same task and while [choices] are what they were. */
    private class Covered(val task: Long, val app: String, val kinds: Set<ConsequenceKind>, val choices: AskingChoices)

    private var covered = emptyList<Covered>()

    /** Apps the person said no to in this conversation, or stopped allowing during it. */
    private val refused = HashSet<String>()

    /** A one-call player permission can reverse its own change only in this conversation. */
    private var conversation = Any()

    /** The same for what is on their screens. */
    private val unshared = HashSet<String>()

    init {
        permissions.onRevoked { app, grant -> synchronized(refused) { (if (grant == Grant.CONTROL) refused else unshared) += app } }
    }

    /** A new conversation may ask again. */
    fun forgetRefusals() = synchronized(refused) {
        conversation = Any()
        refused.clear()
        unshared.clear()
    }

    /** The person's spoken yes or no to the question that waits now. False when none does. */
    fun answer(approved: Boolean): Boolean = asked?.let {
        it.said.complete(
            if (approved) ConfirmationAnswer.APPROVED.copy(text = it.draft?.words?.value?.text) else ConfirmationAnswer.DECLINED,
        )
    } == true

    /** The person turned to what would go ahead by itself: it waits for their answer now. */
    fun hold() {
        asked?.countdown?.hold()
    }

    internal fun availability(tool: Tool): Availability =
        if (switches.enabled(tool.capability)) tool.availability() else {
            Availability.Unavailable("${sentenceOf(tool.plain.about).dropLast(1)} is turned off.")
        }

    private fun unavailable(tool: Tool): GateVerdict.Blocked? =
        (availability(tool) as? Availability.Unavailable)?.let {
            blocked(GateStage.AVAILABILITY, ResultStatus.UNAVAILABLE, it.reason)
        }

    private fun notAllowed(assessment: Assessment): String? =
        assessment.app?.takeIf { assessment.needsControlGrant && !permissions.controlGranted(it) }

    private fun refusal(reason: String) = blocked(GateStage.APP_PERMISSION, ResultStatus.NOT_PERMITTED, reason)

    /** A request for a song isn't permission to tap or type in the player later. */
    private fun playerForThisCall(tool: Tool, app: String, said: String?, meant: Boolean): ((String) -> Boolean)? {
        val capability = tool.capability
        if (capability != ToolCapability.MEDIA_CONTROL && capability != ToolCapability.MEDIA_CATALOG) return null
        val scope = synchronized(refused) { conversation }
        val name = appName(app)
        val chosen = said != null && (meant || PersonWords.named(name, said))
        fun allowed(target: String): Boolean {
            if (target != app || !switches.enabled(capability) || appName(app) != name || SensitiveApps.matches(app, name)) return false
            if (synchronized(refused) { conversation !== scope || app in refused } || permissions.withdrawn(app, Grant.CONTROL)) return false
            val choices = runCatching { asking.choices() }.getOrNull() ?: return false
            return choices.of(ConsequenceKind.ALLOW_APP) == Asking.NEVER ||
                    chosen && !choices.everything && ConsequenceKind.ALLOW_APP !in choices.byKind
        }
        return if (allowed(app)) ::allowed else null
    }

    private suspend fun allow(tool: Tool, app: String, task: Long): GateVerdict.Blocked? {
        if (synchronized(refused) { app in refused }) {
            return refusal("You haven't allowed that app. You can allow it in Settings → Apps on your phone.")
        }
        val name = appName(app)
        val words = "Let the assistant use $name? It can search, control playback, tap and type in the app."
        val mustAsk = permissions.withdrawn(app, Grant.CONTROL) || SensitiveApps.matches(app, name)
        val answer = ask(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words, always = mustAsk), task)
        if (answer.end != End.APPROVED) {
            if (answer.end != End.DECLINED) return refusal(notDone(answer))
            synchronized(refused) { refused += app }
            return refusal("You didn't allow that app. Nothing was done.")
        }
        return try {
            permissions.grant(app, Grant.CONTROL)
            null
        } catch (e: Exception) {
            refusal("That permission couldn't be saved. Nothing was done.")
        }
    }

    /** The one question where declining a permission still allows work on the phone. */
    var offeringSharing = false
        private set

    /** Even "don't ask" about control never authorizes sending an app's screen off the phone. */
    private suspend fun shareScreen(tool: Tool, app: String, task: Long): GateVerdict.Blocked? {
        if (permissions.shareGranted(app) || synchronized(refused) { app in unshared }) return null
        val provider = providerName()?.takeIf { it.isNotBlank() } ?: "your AI provider"
        val words = "Share text and pictures from ${appName(app)}'s screen with $provider whenever the assistant uses this app?"
        offeringSharing = true
        val answer = try {
            ask(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words, always = true), task)
        } finally {
            offeringSharing = false
        }
        if (answer.end != End.APPROVED) {
            // Only an explicit "No" means to continue without sending the screen.
            if (answer.end != End.DECLINED) return blocked(GateStage.CONFIRMATION, ResultStatus.DECLINED, notDone(answer)).copy(unanswered = true)
            synchronized(refused) { unshared += app }
            return null
        }
        if (!permissions.controlGranted(app) || synchronized(refused) { app in unshared }) return null
        try {
            permissions.grant(app, Grant.SHARE_SCREEN)
        } catch (_: Exception) {
            // The permission didn't stick. Don't ask again at each step of the same conversation.
            synchronized(refused) { unshared += app }
        }
        return null
    }

    /**
     * [task] tells one request from another, see [Asking.ONCE_PER_TASK]. [said]: the person's words in it, null where nobody has just
     * asked.
     */
    suspend fun check(tool: Tool, assessment: Assessment, task: Long, said: String? = null): GateVerdict {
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
        val needed = notAllowed(assessment)
        val player = needed?.takeUnless { assessment.readsScreen }?.let { playerForThisCall(tool, it, said, assessment.meant) }
        if (needed != null && player == null) allow(tool, needed, task)?.let { return it }
        assessment.app?.takeIf { assessment.needsControlGrant && assessment.readsScreen && !onPhone.keeps(tool) }
            ?.let { shareScreen(tool, it, task) }?.let { return it }
        var text: String? = null
        assessment.consequence?.let { consequence ->
            val answer = ask(tool.name, consequence, task)
            if (answer.end != End.APPROVED) {
                return blocked(GateStage.CONFIRMATION, ResultStatus.DECLINED, notDone(answer)).copy(unanswered = answer.end != End.DECLINED)
            }
            text = answer.text
            if (text?.isBlank() == true) {
                return blocked(GateStage.CONFIRMATION, ResultStatus.DECLINED, "There was nothing left to send. Nothing was done.")
            }
        }
        // Approval cannot override a switch or grant revoked while any question was on screen.
        unavailable(tool)?.let { return it }
        notAllowed(assessment)?.let {
            if (player?.invoke(it) != true) return refusal("You stopped allowing that app. Nothing was done.")
        }
        return GateVerdict.Pass(text, player.takeIf { tool.capability == ToolCapability.MEDIA_CONTROL })
    }

    /** What came of a question nobody said yes to. Only a no is a no. */
    private fun notDone(answer: ConfirmationAnswer): String = when (answer.end) {
        End.TIMED_OUT -> "You didn't answer in time. Nothing was done."
        End.LOCKED -> "Your phone was locked before you answered. Nothing was done."
        End.APPROVED, End.DECLINED -> "Not confirmed. Nothing was done."
    }

    /** [ask], for a tool that asks by itself. */
    suspend fun confirm(toolName: String, wanted: Consequence, task: Long): Boolean {
        require(wanted.draft == null) { "a draft belongs in the assessment, or what the person changed in it would be lost" }
        return ask(toolName, wanted, task).end == End.APPROVED
    }

    /**
     * A yes without a question where the person wants none about this. Otherwise asks through the confirmation port and counts
     * it; a spoken answer ([answer]) counts as much as a touch, and the first of the two is it. A question that comes up while
     * another one waits is asked after it. Cancellation propagates (Stop and End dismiss the sheet).
     */
    private suspend fun ask(toolName: String, wanted: Consequence, task: Long): ConfirmationAnswer {
        val choices = runCatching { asking.choices() }.getOrDefault(AskingChoices(everything = true))
        val answered = covered.filter { it.task == task && it.app == wanted.app && it.choices == choices }.flatMap { it.kinds }
        fun open(kind: ConsequenceKind) = kind !in answered && choices.of(kind) != Asking.NEVER
        val anyway = wanted.always || wanted.also.any(::open)
        val onceIsEnough = wanted.unknown && !wanted.always && !choices.everything && choices.byKind[wanted.kind] != Asking.EVERY_TIME
        if (onceIsEnough && wanted.kind in answered) return ConfirmationAnswer.APPROVED
        if (!anyway && !open(wanted.kind)) {
            if ((wanted.also + wanted.kind).none { it in FOR_GOOD }) {
                metrics.journal.note(Noted.ANSWERED, task) {
                    mapOf("kind" to wanted.kind, "tool" to toolName, "end" to End.APPROVED, "how" to if (wanted.kind in answered) "earlier_yes" else "never_asked")
                }
                return ConfirmationAnswer.APPROVED
            }
            pendingConfirmations++
            return try {
                oneAtATime.withLock { put(toolName, wanted, task, Countdown(SECONDS_TO_STOP)) }
            } finally {
                pendingConfirmations--
            }
        }
        val once = wanted.app != null && (onceIsEnough || !anyway && choices.of(wanted.kind) == Asking.ONCE_PER_TASK)
        val consequence = if (!once) wanted else wanted.copy(
            whatWillHappen = wanted.whatWillHappen +
                    " A yes also covers more steps like this in ${appName(wanted.app)} until this task is done.",
        )
        metrics.confirmationAsked(consequence.kind)
        pendingConfirmations++
        val answer = try {
            oneAtATime.withLock { put(toolName, consequence, task) }
        } finally {
            pendingConfirmations--
        }
        if (answer.end != End.APPROVED) {
            metrics.count(Counter.CONFIRMATIONS_DECLINED)
            return answer
        }
        if (once) covered = covered.filter { it.task == task } + Covered(task, wanted.app, AskingTopic.APP_STEPS.kinds, choices)
        return answer
    }

    /**
     * Puts [consequence] before the person and returns what came of it, with the draft's words as they are at a yes. With a
     * [countdown] it is a yes too when that is over and they did nothing about it.
     */
    private suspend fun put(toolName: String, consequence: Consequence, task: Long, countdown: Countdown? = null): ConfirmationAnswer {
        val draft = consequence.draft?.let { OpenDraft(it.name, it.how, it.text) }
        val original = draft?.words?.value
        val question = Asked(draft, countdown)
        asked = question
        var how = "cancelled"
        var end: End? = null
        metrics.journal.note(Noted.ASKS, task) {
            mapOf(
                "kind" to consequence.kind, "tool" to toolName, "question" to consequence.whatWillHappen, "app" to consequence.app,
                "draft" to draft?.words?.value?.text, "goes_after_seconds" to countdown?.seconds,
            )
        }
        try {
            onQuestion(consequence, task, countdown != null)
            val answer = coroutineScope {
                val shown = async(start = CoroutineStart.UNDISPATCHED) {
                    confirmations.confirm(ConfirmationRequest(consequence.kind, toolName, consequence.whatWillHappen, draft, countdown))
                }
                val over = async {
                    if (countdown == null || !goes(countdown, draft, original)) awaitCancellation()
                    ConfirmationAnswer.APPROVED.copy(text = original?.text)
                }
                select<ConfirmationAnswer> {
                    shown.onAwait { it.also { how = "screen" } }
                    question.said.onAwait { it.also { how = "voice" } }
                    over.onAwait { it.also { how = "nobody_stopped_it" } }
                }.also {
                    shown.cancel()
                    over.cancel()
                }
            }
            end = answer.end
            return if (draft == null) answer else answer.copy(text = answer.text ?: draft.words.value.text)
        } finally {
            asked = null
            metrics.journal.note(Noted.ANSWERED, task) {
                mapOf("kind" to consequence.kind, "tool" to toolName, "end" to end, "how" to how, "draft" to draft?.words?.value?.text)
            }
            onQuestion(null, task, false)
        }
    }

    /** True once [countdown] is over, false as soon as the person turned to it. It starts when what will happen has been said. */
    private suspend fun goes(countdown: Countdown, draft: OpenDraft?, before: OpenDraft.Words?): Boolean = coroutineScope {
        val changed = launch {
            draft?.words?.first { it != before } ?: awaitCancellation()
            countdown.hold()
        }
        val heard = try {
            withTimeoutOrNull(LONGEST_SAID_MS) { said() } == true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        val over = heard && withTimeoutOrNull(countdown.seconds * 1_000L) { countdown.running.first { !it } } == null &&
                draft?.words?.value == before
        changed.cancel()
        // One that nobody could be told of in that time is asked about instead.
        if (!over) countdown.hold()
        over && countdown.running.value
    }

    private fun blocked(stage: GateStage, status: ResultStatus, reason: String): GateVerdict.Blocked {
        metrics.count(Counter.GATE_BLOCKED)
        return GateVerdict.Blocked(stage, status, reason)
    }

    private companion object {
        /** Nothing takes these back, and somebody else notices them. */
        val FOR_GOOD = setOf(ConsequenceKind.SEND_MESSAGE, ConsequenceKind.PLACE_CALL)
        const val SECONDS_TO_STOP = 5
        const val LONGEST_SAID_MS = 60_000L
    }
}
