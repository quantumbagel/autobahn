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
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tools.PersonWords
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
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

    /** They said so themselves, in a question or in settings, and didn't just name the app in a request. Without it a password or payment page asks. */
    CONFIRMED,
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

    /** Whether the person had allowed [packageName] this and has taken it back since. */
    fun withdrawn(packageName: String, grant: Grant): Boolean = false
}

/** What counts as taken back once the grants change from [before] to [now]. */
fun Set<Grant>.withdrawnAfter(before: Set<Grant>, now: Set<Grant>): Set<Grant> = this + (before - now) - now

/** A [GrantStore] in memory. [initial] seeds it, for a host that restores grants some other way. */
class InMemoryGrantStore(initial: Map<String, Set<Grant>> = emptyMap()) : GrantStore {
    private val data = HashMap<String, Set<Grant>>(initial)
    private val withdrawn = HashMap<String, Set<Grant>>()

    @Synchronized
    override fun load(): Map<String, Set<Grant>> = data.toMap()

    @Synchronized
    override fun save(packageName: String, grants: Set<Grant>) {
        withdrawn[packageName] = withdrawn[packageName].orEmpty().withdrawnAfter(data[packageName].orEmpty(), grants)
        if (grants.isEmpty()) data.remove(packageName) else data[packageName] = grants.toSet()
    }

    @Synchronized
    override fun withdrawn(packageName: String, grant: Grant): Boolean = grant in withdrawn[packageName].orEmpty()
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
        val changed = synchronized(lock) {
            if (grant == Grant.CONTROL) grants[packageName]?.remove(Grant.CONFIRMED)
            grants[packageName]?.remove(grant) == true
        }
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

    /** The person, by starting a workflow they saved. */
    WORKFLOW,

    /**
     * Nobody just now: it was set up earlier and is due, or something happened. What the person last said isn't about it, so a
     * tool that looks for their wish finds no words at all ([ToolContext.userText][dev.quantumbagel.autobahn.assistant.tool.ToolContext.userText]).
     */
    SCHEDULED,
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
    data class Pass(val text: String? = null) : GateVerdict

    /**
     * [reason] is a sentence for people. For a driving block, [drivingCode] is `:vehicle`'s stable decision code
     * (`driving_speed`): branch on that, never on the sentence. [unanswered]: nobody said no, but nobody said yes in time either.
     */
    data class Blocked(
        val stage: GateStage,
        val status: ResultStatus,
        val reason: String,
        val drivingCode: String? = null,
        val unanswered: Boolean = false,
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
 *
 * **When to ask** ([asking]) is the person's choice by kind, and decided only here, in [confirm]. It leaves out the question
 * and nothing else: every other check, the look at the effect and the report stay. A message or a call can't be taken back, so
 * without a question the person is told who and what first, and has a few seconds to stop it ([Countdown]).
 */
class Gate(
    private val switches: CapabilitySwitch,
    private val permissions: AppPermissions,
    private val monitor: DrivingMonitor,
    private val confirmations: ConfirmationPort,
    private val metrics: AssistantMetrics,
    /** An app's name for a question to the person. */
    private val appName: (String) -> String = { it },
    /** A question came up for this task, for a host that says it aloud. Null: it was answered or dropped. [goes]: it is none, see [Countdown]. */
    private val onQuestion: (Consequence?, task: Long, goes: Boolean) -> Unit = { _, _, _ -> },
    /** Returns once what [onQuestion] was told has been said. */
    private val said: suspend () -> Unit = {},
    private val asking: AskingPort = AskingPort.ALWAYS,
) {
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

    /** Whoever names an app in the request lets it be used, unless they'd rather be asked, or took it back, or it is about money or keys. */
    private fun named(app: String, said: String?, meant: Boolean): Boolean {
        val name = appName(app)
        val choices = runCatching { asking.choices() }.getOrNull() ?: return false
        return said != null && !choices.everything && ConsequenceKind.ALLOW_APP !in choices.byKind && !SensitiveApps.matches(app, name) &&
                (meant || PersonWords.named(name, said))
    }

    private suspend fun allow(tool: Tool, app: String, readsScreen: Boolean, task: Long, said: String?, meant: Boolean): GateVerdict.Blocked? {
        if (synchronized(refused) { app in refused }) {
            return refusal("You haven't allowed that app. You can in Assistant settings, Apps.")
        }
        val name = appName(app)
        val unread = permissions.withdrawn(app, Grant.SHARE_SCREEN)
        val words = if (readsScreen || !unread) {
            "Let the assistant use $name? It searches, taps and types there, and what it reads on $name's screen goes to your AI provider."
        } else {
            "Let the assistant search and control $name?"
        }
        val withdrawn = permissions.withdrawn(app, Grant.CONTROL) || readsScreen && unread
        val byName = !withdrawn && named(app, said, meant)
        val answer = if (byName) ConfirmationAnswer.APPROVED else ask(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words, always = withdrawn), task)
        if (answer.end != End.APPROVED) {
            if (answer.end != End.DECLINED) return refusal(notDone(answer))
            synchronized(refused) { refused += app }
            return refusal("You didn't allow that app. Nothing was done.")
        }
        return try {
            permissions.grant(app, Grant.CONTROL)
            if (readsScreen || !unread) permissions.grant(app, Grant.SHARE_SCREEN)
            if (!byName) permissions.grant(app, Grant.CONFIRMED)
            null
        } catch (e: Exception) {
            refusal("That permission couldn't be saved. Nothing was done.")
        }
    }

    /**
     * [app] shows a page with a password or a payment. Whoever only named it hasn't been told that it is read, and any word can be an app's
     * name, so it asks once. The fields themselves are never read or used, whatever the answer.
     */
    suspend fun stays(toolName: String, app: String, task: Long): Boolean {
        if (permissions.granted(app, Grant.CONFIRMED)) return true
        val name = appName(app)
        val words = "$name shows a page with a password or a payment. Let the assistant go on there? What it reads on that page goes to your AI provider. It never uses those fields."
        if (ask(toolName, Consequence(ConsequenceKind.ALLOW_APP, words, always = true), task).end != End.APPROVED) return false
        runCatching { permissions.grant(app, Grant.CONFIRMED) }
        return true
    }

    /**
     * The app may be used, and a call works from its screen. Reading it is part of that, unless the person turned it off for this
     * app: then they are asked whether to turn it on again.
     */
    private suspend fun shareScreen(tool: Tool, app: String, task: Long) {
        if (permissions.shareGranted(app) || synchronized(refused) { app in unshared }) return
        if (permissions.withdrawn(app, Grant.SHARE_SCREEN)) {
            val name = appName(app)
            val words = "Let the assistant read $name's screen? What it reads there goes to your AI provider."
            val answer = ask(tool.name, Consequence(ConsequenceKind.ALLOW_APP, words, always = true), task)
            if (answer.end != End.APPROVED) {
                if (answer.end == End.DECLINED) synchronized(refused) { unshared += app }
                return
            }
        }
        try {
            permissions.grant(app, Grant.SHARE_SCREEN)
        } catch (_: Exception) {
            // Not saved, so not shared: the tool says what it could not read.
        }
    }

    /**
     * [task] tells one request from another, see [Asking.ONCE_PER_TASK]. [said]: the person's words in it, null where nobody has just
     * asked.
     */
    suspend fun check(tool: Tool, assessment: Assessment, task: Long, by: Asker, said: String? = null): GateVerdict {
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
            if (by == Asker.WORKFLOW) return refusal("This workflow needs permission to control the app. Nothing was done there.")
            allow(tool, app, assessment.readsScreen, task, said, assessment.meant)?.let { return it }
        }
        if (by != Asker.WORKFLOW) {
            assessment.app?.takeIf { assessment.needsControlGrant && assessment.readsScreen }?.let { shareScreen(tool, it, task) }
        }
        monitor.recheck()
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
            // Approval cannot override a switch or grant revoked while the question was on screen.
            unavailable(tool)?.let { return it }
            notAllowed(assessment)?.let { return refusal("You stopped allowing that app. Nothing was done.") }
        }
        return GateVerdict.Pass(text)
    }

    /** What came of a question nobody said yes to. Only a no is a no. */
    private fun notDone(answer: ConfirmationAnswer): String = when (answer.end) {
        End.TIMED_OUT -> "You didn't answer in time. Nothing was done."
        End.LOCKED -> "Your phone was locked before you answered. Nothing was done."
        End.APPROVED, End.DECLINED -> "Not confirmed. Nothing was done."
    }

    /** [ask], for a tool or a command that asks by itself. */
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
        val onceIsEnough = wanted.unknown && !choices.everything && choices.byKind[wanted.kind] != Asking.EVERY_TIME
        if (onceIsEnough && !wanted.always && wanted.kind in answered) return ConfirmationAnswer.APPROVED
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
                    " A yes also covers more steps like this in ${appName(wanted.app!!)} until this task is done.",
            covers = wanted.covers + AskingTopic.APP_STEPS.kinds,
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
        if (consequence.app != null && consequence.covers.isNotEmpty()) {
            covered = covered.filter { it.task == task } + Covered(task, consequence.app, consequence.covers, choices)
        }
        return answer
    }

    /**
     * Puts [consequence] before the person and returns what came of it, with the draft's words as they are at a yes. With a
     * [countdown] it is a yes too when that is over and they did nothing about it.
     */
    private suspend fun put(toolName: String, consequence: Consequence, task: Long, countdown: Countdown? = null): ConfirmationAnswer {
        val draft = consequence.draft?.let { OpenDraft(it.name, it.how, it.text) }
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
                    if (countdown == null || !goes(countdown, draft)) awaitCancellation()
                    ConfirmationAnswer.APPROVED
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
    private suspend fun goes(countdown: Countdown, draft: OpenDraft?): Boolean = coroutineScope {
        val before = draft?.words?.value
        val changed = launch {
            draft?.words?.first { it != before } ?: awaitCancellation()
            countdown.hold()
        }
        val over = withTimeoutOrNull(LONGEST_SAID_MS) { said() } != null &&
                withTimeoutOrNull(countdown.seconds * 1_000L) { countdown.running.first { !it } } == null
        changed.cancel()
        // One that nobody could be told of in that time is asked about instead.
        if (!over) countdown.hold()
        over && countdown.running.value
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

    private companion object {
        /** Nothing takes these back, and somebody else notices them. */
        val FOR_GOOD = setOf(ConsequenceKind.SEND_MESSAGE, ConsequenceKind.PLACE_CALL)
        const val SECONDS_TO_STOP = 5
        const val LONGEST_SAID_MS = 60_000L
    }
}
