// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.AskingPort
import dev.quantumbagel.autobahn.assistant.gate.CapabilitySwitch
import dev.quantumbagel.autobahn.assistant.gate.Gate
import dev.quantumbagel.autobahn.assistant.gate.Asker
import dev.quantumbagel.autobahn.assistant.gate.Provenance
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.OpenDraft
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.prompt.PromptBuilder
import dev.quantumbagel.autobahn.assistant.prompt.SUPERSEDED
import dev.quantumbagel.autobahn.assistant.prompt.MAY_MOVE
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowConversation
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRunner
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.AnswerAware
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SharingPort
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tools.PlayIntent
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import dev.quantumbagel.autobahn.assistant.voice.Guesses
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.assistant.voice.SameWords
import dev.quantumbagel.autobahn.assistant.ways.KnownWay
import dev.quantumbagel.autobahn.assistant.ways.Way
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Tools that hold state across calls (an app-action run) implement this to hear about cancellations and touches. */
interface LifecycleAware {
    fun onCancelled(cause: CancelCause)

    /** The person touched [pane] by hand: any automated work bound to it must stop (manual takeover). */
    fun onUserTouch(pane: PaneId) = Unit

    /** A request was answered. What was begun for it is over. */
    fun onTurnOver() = Unit
}

/**
 * One conversation for speech and typed text. Both enter through [submit] (or [startTurn]) and see the same history,
 * tools, permissions and selection.
 *
 * Lifecycle:
 * - [stop] cancels the running task (provider call and tools) and releases the microphone; the conversation stays.
 * - [rest] (Talk closed by itself, with nothing left to do) is [stop], except that the last request can still be saved.
 * - [end] also clears transient context: history, selection, pending confirmations and clarifications.
 * - [onDisconnect] (car link lost) cancels outstanding work and releases the microphone; [onReconnect] reopens
 *   nothing.
 * - [releaseCapture] (the Talk surface went off screen) drops a pending or open capture only.
 *
 * A turn started through [startTurn] (a finished utterance, a sent message) that has not begun running when Stop, End
 * or a disconnect comes never runs: it belongs to the lifecycle epoch it was started in.
 *
 * The first request of a spoken turn can be sent before its words are final ([EarlyRequest]). It belongs to no task and changes nothing here
 * until a turn takes it.
 *
 * Every task has a generation. Provider events and tool results that arrive for an older generation are dropped and
 * counted. Not thread-safe: confine to one dispatcher (the app's main dispatcher, a test scheduler).
 */
class AssistantSession(
    private val provider: ModelProvider,
    val registry: ToolRegistry,
    private val monitor: DrivingMonitor,
    confirmations: ConfirmationPort,
    private val clock: Clock,
    private val scope: CoroutineScope,
    val dashboard: DashboardHost? = null,
    private val apps: AppCatalogPort? = null,
    tiles: TileRegistry? = dashboard?.tiles,
    audio: AudioPort? = null,
    val permissions: AppPermissions = AppPermissions(),
    val memory: LongTermMemory = LongTermMemory(InMemoryPreferenceStore(), clock),
    val metrics: AssistantMetrics = AssistantMetrics(),
    switches: CapabilitySwitch = CapabilitySwitch.ALL_ON,
    val limits: SessionLimits = SessionLimits(),
    /**
     * Makes request ids unique across sessions and process restarts: `:core` remembers committed request ids in its
     * stored history, so an id reused by a new session would return an old result instead of executing.
     */
    private val sessionTag: String = java.util.UUID.randomUUID().toString().take(8),
    /** What apps play, to keep "without playing" after every step. Null: it cannot be checked, and is not claimed. */
    private val media: MediaCatalogPort? = null,
    /** The person's date, time, time zone and language, read at every request. Null: the model is not told. */
    private val now: () -> HereAndNow? = { null },
    /** The places the person keeps, for "go to work" while the model cannot be reached. They are never sent to it. */
    private val savedPlaces: SavedPlacesPort? = null,
    /** The player of the person's playback keys, for what [media] cannot see or pause. */
    private val player: PlayerPort? = null,
    val workflows: WorkflowBook = WorkflowBook(),
    /** The phone has no network the model could be reached on now. True only when that is certain; asked as a turn starts. */
    private val offline: () -> Boolean = { false },
    /** What the person wants to be asked about before it is done. */
    asking: AskingPort = AskingPort.ALWAYS,
    /**
     * What the person keeps on the phone. When they add a kind, call [end] first: what of it is in the conversation could be
     * anywhere in it, also in the model's words.
     */
    sharing: SharingPort = SharingPort.ALL,
    /** Their timers, reminders and lists, for the commands about them that need no model. Null: there are none. */
    private val day: Day? = null,
    /** The ways through apps that worked. Null: none is kept, and every request goes to the model. */
    private val ways: WayBook? = null,
) : AutoCloseable {

    private val taskScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private val gate = Gate(
        switches, permissions, monitor, confirmations, metrics,
        appName = { app -> apps?.installed()?.firstOrNull { it.packageName == app }?.label ?: app },
        onQuestion = ::question,
        said = { mic?.state?.first { it != MicState.SPEAKING } },
        asking = asking,
    )
    private val selectionContext = SelectionContext()
    private val resolverFor = { selection: SelectionView -> ReferenceResolver(selection, dashboard, apps, tiles) }
    private val resolver = resolverFor(selectionContext)
    private val toolListeners = Listeners<ToolExecution>()
    private val onPhone = OnPhone(sharing)
    private val tools = ToolRunner(registry, gate, permissions, dashboard, clock, metrics, limits, onPhone, toolListeners::emit)
    private val journal = metrics.journal
    private val toolScope = ToolScope(registry, onPhone, gate::availability, journal)
    private val runner = dashboard?.let { WorkflowRunner(it, apps, permissions, registry, limits) }
    private val workflow = WorkflowConversation(
        workflows, dashboard, apps, runner,
        knownContent = { resolver.resolve(RefKind.CONTENT, it) !is Resolution.Invalid },
    )
    private val history = ArrayList<ModelMessage>()
    private var conversation = 1L
    private var generation = 0L
    private var turns = 0L
    private var requests = 0L
    private var current: Task? = null

    /** What runs outside a turn. New words don't end it, Stop and End do. */
    private val unasked = SupervisorJob(taskScope.coroutineContext[Job])

    /** Moves on at every cancellation except the one a new turn makes of the old (Stop, End, disconnect, barge-in). */
    private var epoch = 0L

    val selection: SelectionView get() = selectionContext
    val mic: Microphone? = audio?.let { Microphone(it, clock, metrics, taskScope) }

    var settings: ReplySettings = ReplySettings()

    val messages: List<ModelMessage> get() = history.toList()

    /** The question asked by the last turn that needed clarification, until the next turn or End. */
    var pendingClarification: Clarification? = null
        private set

    var lastOutcome: TurnOutcome? = null
        private set

    val busy: Boolean get() = current != null
    val pendingConfirmations: Int get() = gate.pendingConfirmations

    /**
     * Called with each piece of reply text as it arrives (for the on-screen reply). One slot, as it always was: assigning
     * replaces the previous one. For several listeners use [addReplyTextListener]; this one is called first.
     */
    var onReplyText: (String) -> Unit = {}

    /**
     * Called with every finished turn, including voice turns started by the microphone. One slot, as it always was; for
     * several listeners use [addTurnListener]; this one is called first.
     */
    var onTurn: (TurnOutcome) -> Unit = {}

    /** Handle exact playback, undo, visible window and saved layout commands locally. Workflows are always local. */
    var localFirst: Boolean = false

    /** Null unless a recording is armed; no workflow names or speech belong in the status indicator. */
    val recordedSteps: StateFlow<Int?> get() = workflow.recordedSteps

    private val replyTextListeners = Listeners<String>()
    private val turnListeners = Listeners<TurnOutcome>()
    private val transcriptListeners = Listeners<String>()

    /** Hears each tool call as it finishes, during the turn (for the UI to show work in progress, such as an app run). */
    fun addToolListener(listener: (ToolExecution) -> Unit): Subscription = toolListeners.add(listener)

    /** Another listener for reply text pieces (see [onReplyText]); close the returned [Subscription] to remove it. */
    fun addReplyTextListener(listener: (String) -> Unit): Subscription = replyTextListeners.add(listener)

    /** Another listener for finished turns (see [onTurn]); close the returned [Subscription] to remove it. */
    fun addTurnListener(listener: (TurnOutcome) -> Unit): Subscription = turnListeners.add(listener)

    /**
     * A listener for the **recognized speech transcript**: called with the person's words each time a spoken turn starts
     * (the microphone's utterance, or [submit] with [UserInput.Speech]), before the model hears them and before the
     * turn can be cancelled. Typed text is not a transcript and does not come here. The text is the person's own words:
     * show it, do not log it.
     */
    fun addTranscriptListener(listener: (String) -> Unit): Subscription = transcriptListeners.add(listener)

    private fun replyText(text: String) {
        onReplyText(text)
        replyTextListeners.emit(text)
    }

    /** What the person said in this conversation, the newest first, and when the last of it was dealt with. */
    private val said = ArrayDeque<String>()
    private var saidAtMs = 0L

    /** Requests that follow closely on each other are one exchange. After a while without one, the next begins anew. */
    private fun saidBefore(): List<String> {
        if (clock.nowMillis() - saidAtMs > EXCHANGE_MS) said.clear()
        return said.toList()
    }

    private fun turnFinished(outcome: TurnOutcome) {
        lifecycleTools().forEach { it.onTurnOver() }
        saidAtMs = clock.nowMillis()
        onTurn(outcome)
        turnListeners.emit(outcome)
    }

    init {
        nameConversation()
        mic?.voice = { settings.voice }
        mic?.onUtterance = { guesses ->
            if (mic.openedByQuestion && SpokenAnswer.leaves(guesses.first())) start(leaving = true) { UserInput.Speech(guesses.first()) }
            else start { UserInput.Speech(heard(guesses)) }
        }
        mic?.onSettled = ::settled
        mic?.onCutShort = ::cutShort
        mic?.onInterrupt = { cause -> cancel(cause) }
        mic?.onAnswer = ::answer
        permissions.onRevoked { _, grant ->
            if (grant == Grant.SHARE_SCREEN) {
                // History can also contain quotes in model replies. Removing only the last tool result is insufficient.
                cancel(CancelCause.PERMISSION_LOST)
                clearContext()
            } else lifecycleTools().forEach { it.onCancelled(CancelCause.PERMISSION_LOST) }
        }
    }

    /** In a recording a conversation has the name its edits have in `:core`, so that the two can be compared. */
    private fun nameConversation() {
        journal.conversation = "$sessionTag-c$conversation"
    }

    /** Unlike End (a new conversation), disposal also releases the host's policy subscriptions. */
    override fun close() {
        end()
        taskScope.coroutineContext[Job]?.cancel()
    }

    private inner class Task(val generation: Long, val turnId: Long, val input: UserInput, val conversation: Long) {
        lateinit var job: Deferred<TurnOutcome>
        val stopped = CompletableDeferred<CancelCause>()
        var cancelCause: CancelCause? = null
        val errand = Errand(
            turnId, requestPrefix(conversation, turnId), input.text, saidBefore(), selectionContext, resolver, clock,
            quiet = if (media != null && PlayIntent.forbidden(input.text)) PlaybackWatch(media, permissions, player) else null,
        ) { isCurrent(this) }
        val executions: List<ToolExecution> get() = errand.executions
        val requestsPage = WEB_DESTINATION.containsMatchIn(input.text)
        val openCalls = LinkedHashMap<String, String>()

        /** The turn operated an app, which takes longer than anything else a turn does. */
        var operatedApp = false
            set(value) {
                field = value
                if (value) mic?.takesLong()
            }

        /** The model's answer after the turn's budget was used up. */
        var lastWords: String? = null

        /** The person was asked something and doesn't go on with it. There is nothing to do and nothing to say. */
        var leaving = false

        /** The person had been asked something when they said this, so it may be the answer. */
        var answersQuestion = false

        /** The turn before this one was stopped or replaced before its end. */
        var afterCutShort = false
        var pendingAnswer = false
        var workflowCommand = false
        var skipped = false

        /** Talk was closed on a question of this turn and has not been opened since. */
        var left = false

        /** It was cut short while a question waited. */
        var unanswered = false

        /** The request that it waits for. Its connection closes with the turn, at once. */
        var underway: Underway? = null

        /** For the journal: how many requests it took, and the calls that had not come to an end when it was cut short. */
        var requests = 0
        var atWork: List<String>? = null
    }

    private fun requestPrefix(conversation: Long, id: Long) = "$sessionTag-c$conversation-t$id"

    // ------------------------------------------------------------------ entry points

    /**
     * Starts a turn without waiting for it (the microphone path, a sent message). If Stop, End or a disconnect comes
     * before it begins running, it is dropped (and counted) instead.
     */
    fun startTurn(input: UserInput): Job = start { input }

    private fun start(leaving: Boolean = false, input: suspend () -> UserInput): Job {
        val startedIn = epoch
        return scope.launch {
            val said = if (startedIn == epoch) input() else null
            if (said != null && startedIn == epoch) submit(said, leaving) else metrics.count(Counter.LATE_TURN_STARTS_DROPPED)
        }
    }

    /** What the person said, by the names of what is here: their apps, saved layouts and kept places ([Guesses]). */
    private suspend fun heard(guesses: List<String>): String {
        if (guesses.size < 2 || workflow.concerns(guesses.first())) return guesses.first()
        val names = apps?.installed().orEmpty().map { setOf(it.label) } +
                dashboard?.editor?.namedScreens.orEmpty().map { setOf(it) } +
                keptPlaces().map { setOf(it.name, it.name.substringBefore(',')) + it.also }
        return Guesses.pick(guesses, names)
    }

    /** The part of the history that the reply being said comes from. */
    private var saying: ModelMessage.Assistant? = null

    /**
     * The model is told what the person heard of its reply, so that "go on" goes on there. The rest was on the screen, and
     * can be asked about too.
     */
    private fun cutShort(reply: String, heard: Int) {
        val entry = saying ?: return
        saying = null
        val at = history.indexOfLast { it === entry }
        if (at < 0) return
        val from = reply.lastIndexOf(entry.text)
        val split = if (from < 0) entry.text.length else (heard - from).coerceIn(0, entry.text.length)
        val rest = entry.text.substring(split).trim()
        if (from >= 0 && rest.isEmpty()) return
        val note = if (rest.isEmpty()) "(Cut off before the end.)" else "(Cut off here. The rest was only on the screen: $rest)"
        history[at] = entry.copy(text = "${entry.text.substring(0, split)} $note".trim())
    }

    /** Runs one turn to its end and returns the outcome. A turn already running is interrupted first. */
    suspend fun submit(input: UserInput): TurnOutcome = submit(input, leaving = false)

    private suspend fun submit(input: UserInput, leaving: Boolean): TurnOutcome {
        if (input.mode == InputMode.SPEECH) transcriptListeners.emit(input.text)
        // Read before this input cancels what it may be about.
        val pendingAnswer = pendingClarification != null || gate.pendingConfirmations > 0
        val answersQuestion = answersQuestion()
        val afterCutShort = afterCutShort()
        if (input.mode != InputMode.SPEECH) dropEarly("typed")
        val early = early
        if (early != null && !SameWords.same(early.words, input.text)) dropEarly("other_words", input.text)
        cancel(CancelCause.NEW_INPUT)
        mic?.interruptReply()
        if (input.mode == InputMode.TYPED) {
            // A typed replacement must not leave recognition armed to submit a second, stale turn.
            mic?.releaseCapture()
            mic?.thinking()
        }
        metrics.count(if (input.mode == InputMode.SPEECH) Counter.TURNS_SPEECH else Counter.TURNS_TYPED)
        pendingClarification = null
        val task = Task(++generation, ++turns, input, conversation)
        task.pendingAnswer = pendingAnswer
        task.answersQuestion = answersQuestion
        task.afterCutShort = afterCutShort
        task.leaving = leaving
        val began = clock.nowMillis()
        journal.note(Noted.YOU, task.turnId) {
            mapOf(
                "mode" to input.mode, "pressed" to (input as? UserInput.Pressed)?.action?.tool, "answers_question" to answersQuestion.takeIf { it },
                "leaves_question" to leaving.takeIf { it }, "after_cut_short" to afterCutShort.takeIf { it }, "text" to input.text,
            )
        }
        saidAtMs = began
        said.addFirst(input.text)
        while (said.size > EXCHANGE_MOST) said.removeLast()
        val before = history.lastOrNull()
        val outcome = try {
            runTask(task, ::runTurn)
        } catch (e: Exception) {
            if (e !is CancellationException) journal.failed("turn", e, task.turnId)
            throw e
        } finally {
            if (early != null && this.early === early) dropEarly("not_needed")
        }
        lastOutcome = outcome
        var said = ""
        // A turn ended by its own time bound is not replaced by anything: it must leave "thinking" like a failure.
        if (outcome.cancelCause == null || outcome.cancelCause == CancelCause.TIMEOUT) {
            val failure = outcome.failure
            // A failed voice turn says briefly what failed instead of ending in silence; the screen shows more.
            val words = when {
                failure?.changedBeforeFailure == true -> "${FailureWords.spoken(failure)} ${outcome.reply}"
                failure != null -> listOfNotNull(FailureWords.spoken(failure), doneBefore(outcome)).joinToString(" ")
                outcome.status == TurnStatus.BOUNDED -> task.lastWords ?: FailureWords.BOUNDED
                else -> outcome.clarification?.let { "${OnPhone.told(outcome.executions)} ${it.question}".trim() } ?: outcome.reply
            }
            said = words
            saying = (history.lastOrNull() as? ModelMessage.Assistant)
                ?.takeIf { it !== before && it.toolCalls.isEmpty() && it.text.isNotBlank() }
            mic?.reply(words, settings.voice, speak = input.aloud && !task.left, asks = asks(outcome, words))
        } else if (outcome.cancelCause == CancelCause.PERMISSION_LOST) {
            // Nothing comes after it that would end the wait.
            mic?.reply("", null, speak = false)
        }
        noteEnd(task, outcome, said, clock.nowMillis() - began)
        turnFinished(outcome)
        return outcome
    }

    /** How the turn ended and why, and what the person got of it, which is nothing at all when both are empty. */
    private fun noteEnd(task: Task, outcome: TurnOutcome, said: String, tookMs: Long) = journal.note(Noted.TURN, task.turnId) {
        mapOf(
            "status" to outcome.status, "cause" to outcome.cancelCause, "reply" to outcome.reply, "said" to said.takeIf { it != outcome.reply },
            "clarification" to outcome.clarification?.question, "failure" to outcome.failure?.kind, "http_status" to outcome.failure?.httpStatus,
            "during" to task.atWork.takeIf { outcome.cancelCause != null }, "calls" to outcome.executions.size, "requests" to task.requests,
            "steps_in_apps" to outcome.executions.count { it.definition?.capability == ToolCapability.APP_CONTROL }, "took_ms" to tookMs,
        )
    }

    /**
     * [words] end with a question of the assistant's own: which one was meant, or what the model wants to know. "Sam: Where are you?"
     * ends with one too, but that is Sam's. So a last sentence that stands in what a tool found doesn't count, nor does what code
     * says of a result that stayed on the phone.
     */
    private fun asks(outcome: TurnOutcome, words: String): Boolean {
        if (outcome.failure != null || outcome.status == TurnStatus.BOUNDED) return false
        if (outcome.clarification != null) return true
        val said = words.trimEnd()
        // Code wrote this one, and knows that it is no part of what somebody else did.
        if (outcome.executions.lastOrNull()?.result?.question?.let { said.endsWith(it) } == true) return true
        if (said.lastOrNull() !in QUESTION_MARKS || outcome.executions.any { it.onPhone }) return false
        val last = plain(said.dropLast(1).let { it.substring(it.indexOfLast { c -> c in SENTENCE_ENDS } + 1) })
        return last.isNotEmpty() && outcome.executions.none { e -> e.result.outsideTexts().any { last in plain(it) } }
    }

    private fun ToolResult.outsideTexts(): List<String> =
        (items.map { it.fields } + facts + dataFacts).flatMap { Disclosure.outsideTexts(JsonObject(it), inData = true) } + message

    private fun plain(text: String): String = text.lowercase().replace(NOT_WORDS, " ").trim()

    /** What a turn that then failed had already changed, so that nobody asks for it again. */
    private fun ToolExecution.changedState(): Boolean =
        (result.status == ResultStatus.OK || result.status == ResultStatus.PARTIAL) && definition?.changed(result) != false

    private fun doneBefore(outcome: TurnOutcome): String? = outcome.executions
        .filter { it.result.status.succeeded && (it.onPhone || it.definition?.sensitivity != Sensitivity.READ) }
        .mapNotNull(::toldBy).distinct().takeLast(3).takeIf { it.isNotEmpty() }?.joinToString(" ", "Before that: ")

    private fun toldBy(e: ToolExecution): String? =
        (if (e.onPhone) OnPhone.told(listOf(e)) else e.definition?.told(e.result) ?: e.result.message).ifBlank { null }

    /** What came of the turn last, where the model has no words for it. */
    private fun howFar(task: Task): String? = task.executions.telling().mapNotNull(::toldBy).lastOrNull()

    /** What is said now may be the answer to something the assistant asked. */
    private fun answersQuestion() = pendingClarification != null || gate.pendingConfirmations > 0 ||
            (history.lastOrNull() as? ModelMessage.Assistant)?.text?.contains('?') == true

    private fun afterCutShort() = busy || lastOutcome?.cancelCause != null

    private suspend fun runTask(task: Task, work: suspend (Task) -> TurnOutcome): TurnOutcome {
        // Publish both the task and its cancellation handle before even an immediate dispatcher can run it.
        task.job = taskScope.async(start = CoroutineStart.LAZY) {
            val revision = dashboard?.editor?.live?.revision
            val outcome = work(task)
            if (!isCurrent(task) || task.workflowCommand || task.leaving) return@async outcome
            val steps = if (outcome.status == TurnStatus.COMPLETED && task.errand.quiet == null && !task.skipped) {
                task.errand.recorder.steps()
            } else null
            val notice = workflow.observed(steps, revision) ?: return@async outcome
            outcome.copy(reply = listOf(outcome.reply, notice).filter { it.isNotBlank() }.joinToString(" "))
        }
        current = task
        task.job.start()
        // The whole turn is bounded (confirmation waits excluded); reaching it cancels the task as a timeout.
        val watchdog = taskScope.launch {
            task.errand.spendWorkingTime(limits.turnTimeoutMs)
            if (task.operatedApp) task.errand.spendWorkingTime(limits.appTurnExtraMs)
            if (current === task) cancel(CancelCause.TIMEOUT)
        }
        // Race the task against its stop signal: Stop, End and disconnect return at once even if a tool or provider
        // ignores cancellation; whatever it produces later is dropped as a late result.
        return try {
            select<TurnOutcome?> {
                task.job.onAwait { it }
                task.stopped.onAwait { null }
            } ?: cancelled(task, task.cancelCause!!)
        } catch (e: CancellationException) {
            val cause = task.cancelCause
            if (cause == null) {
                task.job.cancel()
                throw e
            }
            cancelled(task, cause)
        } finally {
            watchdog.cancel()
            if (current === task) current = null
        }
    }

    /**
     * Runs one tool that no turn asks for: something that was set up earlier and is due, or an answer to an event. It passes
     * the same checks as a turn's call, may ask the person the same questions, reaches the tool listeners and can be undone.
     * But nobody has just asked for it ([Asker.SCHEDULED]). It leaves the conversation alone: its history, its results and
     * "that one", and a turn that is running. Null when Stop or End came before its end.
     */
    suspend fun runScheduled(tool: String, args: JsonObject): ToolExecution? {
        val id = ++turns
        val selection = SelectionContext()
        val work = CoroutineScope(taskScope.coroutineContext + unasked).async(start = CoroutineStart.LAZY) {
            val job = coroutineContext.job
            val errand = Errand(id, requestPrefix(conversation, id), "", emptyList(), selection, resolverFor(selection), clock) { job.isActive }
            tools.run(errand, Asker.SCHEDULED, errand.withIds(0, listOf(ToolCallRequest("", tool, args.toString()))).single())
        }
        return try {
            work.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            work.cancel()
        }
    }

    /**
     * Talk pressed (rail or steering wheel). While a question waits it listens for its answer instead of a new request,
     * so it never silently cancels the action the person is being asked about. The question can as well be answered by
     * touch, and Stop answers No.
     */
    fun talk(): Boolean {
        current?.left = false
        if (gate.pendingConfirmations > 0) {
            gate.hold()
            return mic?.talkForAnswer() ?: false
        }
        return mic?.talk() ?: false
    }

    /** Change pressed on a question about a message, where nothing can be typed: listens for the new text, or what to change in it. */
    fun reword(): Boolean {
        val draft = gate.draft ?: return false
        gate.hold()
        draft.reword(true)
        val mic = mic ?: return false
        return mic.state.value in setOf(MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH) || mic.talkForAnswer()
    }

    /**
     * Talk was closed while a question waits. Nothing listens or speaks any more, and the question is there again when Talk is
     * opened next. If nobody comes back to it in time, its turn ends with it. False when none waits.
     */
    fun leaveQuestion(): Boolean {
        if (gate.pendingConfirmations == 0) return false
        gate.hold()
        current?.left = true
        mic?.answered()
        return true
    }

    /**
     * What the person said to the waiting question, matched here and never by a model ([SpokenAnswer], [SpokenDraft]). False when
     * no question waits or it was no answer; then the question stays. A changed message is asked about again.
     */
    fun answer(text: String): Boolean {
        if (gate.pendingConfirmations == 0) return false
        gate.draft?.let { return answer(text, it) }
        val approved = SpokenAnswer.of(text)
        if (approved == null) {
            mic?.ask(ASK_AGAIN, settings.voice, again = true)
            return false
        }
        return gate.answer(approved)
    }

    private fun answer(said: String, draft: OpenDraft): Boolean {
        val now = draft.words.value
        when (val meant = SpokenDraft.of(said, now.text, now.rewording)) {
            is SpokenDraft.Answer -> if (!meant.approved || now.text.isNotBlank()) return gate.answer(meant.approved) else draft.reword(true)
            is SpokenDraft.Text -> draft.said(meant.text)
            SpokenDraft.Reword -> draft.reword(true)
            SpokenDraft.Keep -> draft.reword(false)
            null -> {
                mic?.ask(DRAFT_AGAIN, settings.voice, again = true)
                return false
            }
        }
        mic?.ask(if (draft.words.value.rewording) NEW_TEXT else spoken(draft.name, draft.how, draft.words.value.text), settings.voice)
        return true
    }

    /**
     * Who gets a message, how, and all of it if that is soon said. The rest is on the screen, and so is a number, which nobody can
     * check by ear. [goes]: it is sent by itself in a moment.
     */
    private fun spoken(name: String, how: String, text: String, goes: Boolean = false): String {
        val to = if (how.isBlank() || how.any(Char::isDigit)) name else "$name, $how"
        val soon = text.length <= SOON_SAID
        return when {
            goes -> if (soon) "Sending to $to: ${sentenceOf(text)}" else "Your message to $to is on the screen. It goes in a moment."
            soon -> "Send to $to: ${sentenceOf(text)} $YES_NO_OR_CHANGE"
            else -> "Your message to $to is on the screen. Send it? $YES_NO_OR_CHANGE"
        }
    }

    /**
     * A question came up in the running turn (it is said aloud when the turn was spoken), or is over. One of a scheduled call isn't the
     * turn's. What [goes] ahead by itself is told in the same way and asks nothing, so no microphone opens for it.
     */
    private fun question(consequence: Consequence?, of: Long, goes: Boolean) {
        val task = current?.takeIf { it.cancelCause == null && it.turnId == of } ?: return
        if (consequence == null) mic?.answered()
        else if (task.input.aloud && !task.left) {
            val words = consequence.draft?.let { spoken(it.name, it.how, it.text, goes) }
                ?: if (goes) consequence.whatWillHappen else "${consequence.whatWillHappen} $YES_OR_NO"
            mic?.ask(words, settings.voice, listens = !goes)
        }
    }

    /** Stop: cancel the task, release the microphone, keep the conversation. Returns at once. */
    fun stop() {
        workflow.clear()
        cancel(CancelCause.STOP)
        unasked.cancelChildren()
        mic?.stop()
    }

    /**
     * Talk closed by itself, because what was asked is done. Nobody stopped anything, so the last request can still be saved
     * as a workflow, and a recording goes on. Everything else is as after Stop, and so is all of it if work goes on after all.
     */
    fun rest() {
        cancel(CancelCause.STOP)
        mic?.stop()
    }

    /** End: Stop, then forget the conversation's transient context. Long-term memory is untouched. */
    fun end() {
        cancel(CancelCause.END)
        unasked.cancelChildren()
        mic?.stop()
        clearContext()
        gate.forgetRefusals()
    }

    private fun clearContext() {
        if (history.isNotEmpty()) journal.note(Noted.FORGOTTEN)
        workflow.clear()
        history.clear()
        said.clear()
        toolScope.clear()
        selectionContext.clear()
        pendingClarification = null
        conversation++
        nameConversation()
    }

    /** The car link dropped: cancel outstanding work and release the microphone. */
    fun onDisconnect() {
        cancel(CancelCause.DISCONNECT)
        mic?.disconnect()
    }

    /** The car link is back. Nothing restarts and the microphone stays closed until the next Talk. */
    fun onReconnect() {
        mic?.reconnect()
    }

    /** The Talk surface went off screen: a pending or open capture is dropped; the turn and its reply are kept. */
    fun releaseCapture() {
        mic?.releaseCapture()
    }

    /** A tap on a result item: the same selection update the voice path makes. */
    fun tapResult(resultId: String, itemId: String): SelectOutcome =
        selectionContext.select(Selection.Item(resultId, itemId), SelectedBy.TAP, dashboard?.view())

    /**
     * The person took over [pane] by hand (touched it, typed in it, used its own controls): anything automated in it stops.
     * This is **only** that signal: the selection is left exactly as it was, which is what a host wants for a touch that
     * is not a choice of that pane (scrolling it, typing in an app). [tapPane] is this plus selecting the pane.
     */
    fun manualTakeover(pane: PaneId) {
        lifecycleTools().forEach { it.onUserTouch(pane) }
    }

    /**
     * The person asks from another display now, with a layout of its own. A window that was meant there is not one here: the
     * running turn ends, and "that one" is [tapped], the window last chosen on this display, or nothing. Results stay.
     */
    fun displayChanged(tapped: PaneId?) {
        workflow.clear()
        stop()
        if (selectionContext.selected is Selection.Pane) selectionContext.unselect()
        if (tapped != null) selectionContext.select(Selection.Pane(tapped), SelectedBy.TAP, dashboard?.view())
    }

    /** A tap on a pane: selects it, and counts as manual takeover of anything automated in it. */
    fun tapPane(pane: PaneId): SelectOutcome {
        manualTakeover(pane)
        return selectionContext.select(Selection.Pane(pane), SelectedBy.TAP, dashboard?.view())
    }

    // ------------------------------------------------------------------ the turn

    private fun cancel(cause: CancelCause) {
        // A turn's own time bound is not the person stopping: a turn they already started must still run.
        if (cause != CancelCause.NEW_INPUT && cause != CancelCause.TIMEOUT) {
            epoch++
            dropEarly("stopped")
        }
        if (current != null || cause in setOf(CancelCause.END, CancelCause.DISCONNECT, CancelCause.TIMEOUT)) workflow.clear()
        // Stateful work (an app run) ends on Stop, End and disconnect even between turns.
        lifecycleTools().forEach { it.onCancelled(cause) }
        val task = current ?: return
        if (task.cancelCause != null) return
        task.cancelCause = cause
        task.unanswered = task.errand.asked
        task.atWork = task.openCalls.values.toList().ifEmpty { null }
        metrics.cancelled(cause)
        generation++
        current = null
        closeOpenCalls(task, "cancelled: ${cause.name.lowercase()}")
        task.underway?.end()
        task.stopped.complete(cause)
        task.job.cancel(CancellationException("assistant task cancelled: $cause"))
    }

    private fun isCurrent(task: Task): Boolean =
        current === task && task.cancelCause == null && task.generation == generation

    private suspend fun runTurn(task: Task): TurnOutcome {
        val started = clock.nowMillis()
        if (task.leaving) {
            history += ModelMessage.User(task.input.text, task.input.mode)
            history += ModelMessage.Assistant(LEFT_IT)
            trimHistory()
            return finish(task, TurnStatus.COMPLETED, "", started)
        }
        (task.input as? UserInput.Pressed)?.let { return pressed(task, it, started) }
        // A workflow is selected by the person's complete utterance, never by a provider call. Its inputs and
        // local instructions must not become conversation history, even when a later ordinary request uses a model.
        val local = workflow.handle(
            task.input.text, task.pendingAnswer,
            confirm = { consequence ->
                val approved = task.errand.answering { gate.confirm("workflow", consequence, task.turnId) }
                currentCoroutineContext().ensureActive()
                approved && isCurrent(task)
            },
            execute = { name, args -> localCall(task, Asker.WORKFLOW, name, args) },
            running = {
                task.workflowCommand = true
                task.operatedApp = it.needsText
                metrics.count(Counter.WORKFLOW_RUNS)
            },
        )
        if (local != null) {
            journal.note(Noted.TAKEN, task.turnId) { mapOf("by" to "workflow") }
            task.workflowCommand = true
            metrics.count(Counter.LOCAL_TURNS)
            val status = if (local.status == TurnStatus.NOT_DONE && task.executions.any { it.changedState() }) {
                TurnStatus.PARTIAL
            } else local.status
            return finish(task, status, local.message, started)
        }
        history += ModelMessage.User(task.input.text, task.input.mode)
        trimHistory()
        toolScope.turn()
        val reply = StringBuilder()
        var round = 0
        var rounds = 0
        var calls = 0
        var appRounds = 0
        var appCalls = 0
        try {
            // Out of reach now, or a moment ago: a simple command does not wait for that to happen again.
            val cutOff = offline()
            val away = cutOff || clock.nowMillis() < awayUntil
            if (localFirst) exactly(task, started, away)?.let { result ->
                if (!away || limitSaid) return result
                limitSaid = true
                // A question stays last, where it is heard as one.
                val question = result.executions.lastOrNull()?.result?.question
                return result.copy(reply = listOfNotNull(result.reply.removeSuffix(question.orEmpty()).trim(), LocalCommands.UNREACHABLE, question).joinToString(" "))
            }
            byKnownWay(task, started)?.let { return it }
            round = task.executions.size
            if (away) locally(task, started, onlySteps = !cutOff, asked = false)?.let { return it }
            if (cutOff) return finish(task, TurnStatus.PROVIDER_FAILED, "", started, failure = TurnFailure(FailureKind.NETWORK))
            while (rounds < limits.maxToolRounds && appRounds < limits.maxAppRounds) {
                val asked = ask(task)
                val response = Response(asked.text, task.errand.withIds(round++, asked.calls), asked.failure)
                if (response.text.isNotEmpty()) {
                    if (reply.isNotEmpty()) reply.append(' ')
                    reply.append(response.text)
                }
                val failure = response.failure
                if (failure == null) {
                    awayUntil = 0
                    limitSaid = false
                } else {
                    metrics.count(Counter.PROVIDER_FAILURES)
                    if (failure.kind in AWAY) {
                        awayUntil = clock.nowMillis() + AWAY_MS
                        if (task.executions.isEmpty() && reply.isEmpty()) locally(task, started)?.let { return it }
                    }
                    if (failure.kind == FailureKind.RATE_LIMITED) {
                        // A last, failed round can follow real edits. Never speak a speculative model delta
                        // or suggest replaying the whole turn. Inspect-only calls aren't changes.
                        val changes = task.executions.filter { it.changedState() }
                        if (changes.isNotEmpty()) {
                            val summary = PlainResults.of(changes).joinToString(" ")
                            return finish(task, TurnStatus.PROVIDER_FAILED, summary, started,
                                failure = failure.copy(changedBeforeFailure = true))
                        }
                    }
                    if (response.text.isNotEmpty()) history += ModelMessage.Assistant(OnPhone.recorded(task.executions, response.text))
                    val status =
                        if (failure.kind == FailureKind.TIMEOUT) TurnStatus.TIMED_OUT else TurnStatus.PROVIDER_FAILED
                    return finish(task, status, OnPhone.reply(task.executions, reply.toString()), started, failure = failure)
                }
                val kept = task.executions.any { it.onPhone }
                val recorded = if (response.calls.isEmpty()) groundedReply(task, OnPhone.recorded(task.executions, response.text), toProvider = true)
                else if (kept || Refusals.any(task.executions) || task.requestsPage) "" else response.text
                history += ModelMessage.Assistant(recorded, response.calls)
                if (response.calls.isEmpty()) {
                    if (task.executions.isEmpty()) metrics.count(Counter.REPLIES_DIRECT)
                    // What the model wrote before it knew that it doesn't get something can be about that.
                    val words = if (kept) OnPhone.reply(task.executions, response.text) else reply.toString()
                    learnWay(task)
                    return done(task, words.ifBlank { howFar(task).orEmpty() }, started, answered = true)
                }
                val ran = ArrayList<ToolExecution>()
                var completes = false
                response.calls.forEach { task.openCalls[it.id] = it.name }
                if (response.calls.all { operatesApp(it) }) appRounds++ else rounds++
                for ((index, made) in response.calls.withIndex()) {
                    val (call, last) = if (onPhone.keeps(registry[made.name])) OnPhone.read(made) else made to false
                    completes = completes || last
                    val over = if (operatesApp(call)) {
                        task.operatedApp = true
                        ++appCalls > limits.maxAppCallsPerTurn
                    } else {
                        ++calls > limits.maxToolCallsPerTurn
                    }
                    if (over) return bounded(task, reply, started, "calls")
                    val group = toolScope.answer(call)
                    if (group != null) {
                        metrics.count(Counter.TOOL_GROUPS_ASKED_FOR)
                        task.openCalls.remove(call.id)
                        history += ModelMessage.ToolOutput(call.id, call.name, group)
                        continue
                    }
                    val execution = tools.run(task.errand, Asker.TURN, call)
                    ran += execution
                    val tool = execution.definition
                    toolScope.used(tool)
                    val forgotten = tool?.forgotten
                    if (forgotten != null && execution.result.status == ResultStatus.OK) {
                        // A value can be quoted anywhere in this conversation, including in the very same model
                        // response. Acknowledge locally instead of sending an extra request with the old history.
                        val skipped = response.calls.lastIndex - index
                        if (skipped > 0) metrics.count(Counter.GROUPED_CALLS_SKIPPED, skipped.toLong())
                        task.openCalls.clear()
                        clearContext()
                        val result = if (skipped > 0) TurnStatus.PARTIAL else classify(task)
                        return finish(task, result, if (skipped > 0) "$forgotten I stopped before the remaining steps." else forgotten, started)
                    }
                    if (task.left && execution.blockedAt != null) {
                        closeOpenCalls(task, "not run: the person closed Talk and didn't answer")
                        return finish(task, classify(task), execution.result.message, started)
                    }
                    task.left = false
                    val disclosed = if (execution.onPhone) OnPhone.result(execution) else Disclosure.forProvider(execution.result, tool, permissions)
                    task.openCalls.remove(call.id)
                    if (tool?.latestOnly == true && tool.showsAnew(execution.result)) supersede(call.name)
                    execution.result.picture?.let { onlyPicture(it) }
                    history += ModelMessage.ToolOutput(call.id, call.name, disclosed, execution.result.picture)
                    if (execution.result.status == ResultStatus.NEEDS_CLARIFICATION) {
                        closeOpenCalls(task, "not run: waiting for the person to clarify")
                        val c = Clarification(
                            execution.result.message, execution.result.clarification, call.name,
                            stale = execution.result.facts["stale"] == JsonPrimitive(true),
                            onPhone = execution.onPhone,
                        )
                        pendingClarification = c
                        metrics.count(Counter.CLARIFICATIONS_ASKED)
                        return finish(task, TurnStatus.CLARIFICATION, reply.toString(), started, c)
                    }
                    // A failed window edit or app step invalidates the target of later mutations in this batch, and so
                    // does a step nobody knows. Independent searches and unrelated consent requests don't.
                    if (tool?.laterStepsNeedIt != false && index < response.calls.lastIndex &&
                        (execution.result.status != ResultStatus.OK || !execution.result.verified) &&
                        response.calls.drop(index + 1).any { registry[it.name]?.sensitivity != Sensitivity.READ }
                    ) {
                        task.skipped = true
                        metrics.count(Counter.GROUPED_CALLS_SKIPPED, (response.calls.lastIndex - index).toLong())
                        closeOpenCalls(task, "not run: an earlier step did not succeed; do not repeat it")
                        val status = if (task.executions.any { it.result.status == ResultStatus.OK }) TurnStatus.PARTIAL else TurnStatus.NOT_DONE
                        val before = OnPhone.told(task.executions - execution)
                        return finish(task, status, "$before ${execution.result.message} I stopped before the remaining steps.".trim(), started)
                    }
                }
                if (completes && ran.size == response.calls.size && OnPhone.endsWith(ran, task.executions)) {
                    history += ModelMessage.Assistant(OnPhone.ANSWERED)
                    return done(task, OnPhone.reply(task.executions, ""), started)
                }
            }
            return bounded(task, reply, started, if (rounds < limits.maxToolRounds) "rounds in apps" else "rounds")
        } finally {
            closeOpenCalls(task, "cancelled")
            onlyPicture(null)
        }
    }

    // ------------------------------------------------------------------ before the words are final

    private var early: EarlyRequest? = null

    /** How many were sent for the utterance that is going on, which is the microphone's capture [earlyFor]. */
    private var earlySent = 0
    private var earlyFor = 0L

    /** Until then nothing goes out early: the service refused for its limit. */
    private var refusedUntil = 0L

    /** The person seems to have said [words], or goes on after all (null). */
    private fun settled(words: String?) {
        dropEarly("went_on")
        val capture = mic?.captures ?: return
        if (words == null) return
        if (earlyFor != capture) earlySent = 0
        earlyFor = capture
        if (earlySent >= EarlyRequest.MOST) return
        val e = EarlyRequest(words)
        early = e
        e.start = taskScope.launch {
            try {
                if (staysHere(words) || early !== e) return@launch
                // As the turn will do it, on a copy: these words may not be all.
                val tools = toolScope.copy().also { it.turn() }
                val messages = trimmed(ArrayList(history).also { it += ModelMessage.User(words, InputMode.SPEECH) })
                e.underway = send(request(tools.offered(selectionContext), messages), null)
                earlySent++
                metrics.count(Counter.EARLY_REQUESTS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The turn will meet the same, and says it.
                journal.failed("early", e)
            }
        }
    }

    /**
     * Nothing that would stay on the phone as a finished request may leave it as an unfinished one: commands the phone takes itself, answers to a
     * question, workflows. Nor does anything go where it can't arrive or was just refused.
     */
    private suspend fun staysHere(words: String): Boolean {
        val now = clock.nowMillis()
        return offline() || now < awayUntil || now < refusedUntil || gate.pendingConfirmations > 0 || limits.maxToolRounds < 1 ||
                !EarlyRequest.complete(words) || SpokenAnswer.leaves(words) || workflow.mayConcern(words) ||
                localFirst && exact(words, answersQuestion(), afterCutShort(), away = false) != null || !answersQuestion() && knownWay(words) != null
    }

    /** The request that is under way for this turn already, if it is the one that the turn makes now. */
    private fun takeEarly(task: Task, request: ModelRequest): Underway? {
        val underway = early?.underway
        val why = when {
            underway == null -> "not_sent"
            !EarlyRequest.same(underway.request, request) -> "something_changed"
            // The turn asks by itself, as if there had been none.
            underway.failure != null -> "failed"
            else -> null
        }
        if (why != null) {
            dropEarly(why)
            return null
        }
        early = null
        checkNotNull(underway).wanted = { isCurrent(task) }
        val ahead = clock.nowMillis() - underway.startedAtMs
        metrics.count(Counter.EARLY_REQUESTS_USED)
        metrics.record(Histogram.EARLY_HEAD_START_MS, ahead)
        journal.note(Noted.EARLY, task.turnId) { mapOf("used" to true, "ahead_ms" to ahead) }
        return underway
    }

    /** [final]: what the words turned out to be. */
    private fun dropEarly(why: String, final: String? = null) {
        val e = early ?: return
        early = null
        e.start.cancel()
        val underway = e.underway ?: return
        underway.throwAway()
        if (underway.failure == FailureKind.RATE_LIMITED) refused()
        metrics.count(Counter.EARLY_REQUESTS_THROWN_AWAY)
        journal.note(Noted.EARLY) {
            mapOf("used" to false, "why" to why, "failure" to underway.failure, "words" to e.words, "final" to final, "after_ms" to clock.nowMillis() - underway.startedAtMs)
        }
    }

    private fun refused() {
        metrics.count(Counter.PROVIDER_RATE_LIMITS)
        refusedUntil = clock.nowMillis() + EarlyRequest.REFUSED_MS
    }

    /** The end of a turn that came to one, with [words]. */
    private suspend fun done(task: Task, words: String, started: Long, answered: Boolean = false): TurnOutcome {
        // Playback can begin a moment after the step that caused it.
        val late = task.errand.quiet?.after(tools.shownApps(), null)?.sentence
        return finish(task, classify(task), listOfNotNull(words.ifEmpty { null }, late).joinToString(" "), started, answered = answered)
    }

    // ------------------------------------------------------------------ without the model

    /** Until then the model is taken to be out of reach. */
    private var awayUntil = 0L

    /** The person was told that only simple commands work, since the model was last reached. */
    private var limitSaid = false

    private suspend fun keptPlaces(): List<SavedPlace> = try {
        savedPlaces?.list().orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun here(): LocalCommands.Here {
        val kept = keptPlaces()
        return object : LocalCommands.Here {
            override val screens = dashboard?.view()?.namedScreens.orEmpty()
            override val places = kept
            override fun known(kind: RefKind, name: String) = resolver.resolve(kind, name) is Resolution.Ok
        }
    }

    /**
     * Carries out what [LocalCommands] understands of the turn, through the same gate and tools as a model's calls. Null
     * when it is not a simple command (with [onlySteps]: or one that cannot be done as it was said). [asked]: the model was
     * asked first in this turn, and failed.
     */
    private suspend fun locally(task: Task, started: Long, onlySteps: Boolean = false, asked: Boolean = true): TurnOutcome? {
        val step = ofTheDay(task.input.text, sure = false) ?: toolStep(task.input.text, reachable = false)
        val plan = step?.let { LocalCommands.Plan.Steps(listOf(it)) } ?: LocalCommands.parse(task.input.text, here()) ?: return null
        if (plan is LocalCommands.Plan.Say) {
            if (onlySteps) return null
            limitSaid = true
            return finish(task, TurnStatus.NOT_DONE, "${LocalCommands.UNREACHABLE} ${plan.text}", started)
        }
        val steps = plan as LocalCommands.Plan.Steps
        journal.note(Noted.TAKEN, task.turnId) { mapOf("by" to "phone", "model" to "out_of_reach", "steps" to steps.steps.map { it.tool }) }
        if (!asked) metrics.count(Counter.LOCAL_TURNS)
        val said = ArrayList<String>()
        for ((i, step) in steps.steps.withIndex()) {
            val made = localCall(task, Asker.LOCAL_COMMAND, step.tool, step.args, i)
            val result = made.result
            // Without the model nobody can take "the second one" for an answer, so the names are said.
            val names = result.clarification.takeIf { result.status == ResultStatus.NEEDS_CLARIFICATION }.orEmpty()
            said += made.said(question = false) + if (names.isEmpty()) "" else " Say it again with the name: ${names.take(5).joinToString(", ") { it.label }}."
            if (!result.status.succeeded) break
        }
        val allDone = task.executions.all { it.result.status.succeeded }
        if (steps.more && allDone) said += LocalCommands.REST
        else if (!limitSaid) said += LocalCommands.UNREACHABLE
        limitSaid = true
        task.executions.lastOrNull()?.result?.question?.let { said += it }
        // For the model's next turn, in words that name nothing: a kept place stays on this phone.
        history += ModelMessage.Assistant("(Done on the phone while you could not be reached: ${PlainResults.of(task.executions).joinToString(" ")})")
        val status = classify(task).let { if (it == TurnStatus.COMPLETED && steps.more) TurnStatus.PARTIAL else it }
        return finish(task, status, said.joinToString(" "), started)
    }

    private suspend fun localCall(
        task: Task, by: Asker, name: String, args: JsonObject, round: Int = task.executions.size,
    ): ToolExecution {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(task)) throw CancellationException("local task stopped")
        return tools.run(task.errand, by, task.errand.withIds(round, listOf(ToolCallRequest("", name, args.toString()))).single())
            .also { toolScope.used(it.definition) }
    }

    /** All of an answer that no model makes: for somebody who drives, what stands on the card alone is no answer. */
    private fun ToolExecution.said(question: Boolean = true): String {
        val words = definition?.told(result)?.ifBlank { null } ?: result.message
        val asks = result.question ?: return words
        return if (question) "${words.removeSuffix(asks).trim()} $asks" else words.removeSuffix(asks).trim()
    }

    private fun ofTheDay(text: String, sure: Boolean): LocalCommands.Step? =
        day?.let { LocalDay.parse(text, it, sure) }?.takeIf { registry[it.tool] != null }

    /** What the phone does by itself for some words, whole and alone. */
    private sealed interface Exact {
        class OfTool(val step: LocalCommands.Step) : Exact

        class OfTheDay(val step: LocalCommands.Step) : Exact

        class Simple(val step: LocalCommands.Step) : Exact

        class Windows(val steps: List<WorkflowStep>) : Exact
    }

    /** Null: [text] is the model's. It only looks: nothing changes, so words that aren't final can be asked about too. */
    private suspend fun exact(text: String, answersQuestion: Boolean, afterCutShort: Boolean, away: Boolean): Exact? {
        if (limits.maxToolCallsPerTurn < 1) return null
        val hush = day?.let { LocalDay.stopRinging(text, it) }
        // What a tool understands by itself can be about its own last question: "next, reply or stop?"
        if (hush == null) toolStep(text, reachable = true)?.let { return Exact.OfTool(it) }
        // Whatever was asked before, "stop" is for what rings. Without the model [locally] does the rest of these, and says the names there are.
        val own = if (answersQuestion) hush else if (away) null else ofTheDay(text, sure = true)
        if (own != null) return Exact.OfTheDay(own)
        if (answersQuestion) return null
        val screen = if (LocalWindows.candidate(text)) dashboard?.view() else null
        val steps = screen?.let { LocalWindows.sequence(text, it) }
        if (steps != null && runner != null && steps.size <= limits.maxToolCallsPerTurn) return Exact.Windows(steps)
        return try {
            // A name nobody knows may have been misheard, which the model can tell.
            val window = screen?.let { LocalWindows.exact(text, it) }
                ?.takeIf { step -> registry[step.tool] != null && step.names.all { (kind, name) -> resolver.resolve(kind, name) is Resolution.Ok } }
            (window ?: exactStep(text, afterCutShort))?.let { Exact.Simple(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // What plays could not be read, and nothing was done yet.
        }
    }

    /** Fall through only before accepting a whole command. A failed local effect must not be tried again remotely. */
    private suspend fun exactly(task: Task, started: Long, away: Boolean): TurnOutcome? {
        val exact = exact(task.input.text, task.answersQuestion, task.afterCutShort, away) ?: return null
        // The model isn't needed for it.
        dropEarly("not_needed")
        return onThePhone(task) {
            when (exact) {
                is Exact.OfTool -> finish(task, classify(task), localCall(task, Asker.LOCAL_COMMAND, exact.step.tool, exact.step.args).said(), started)

                is Exact.OfTheDay -> {
                    val made = localCall(task, Asker.LOCAL_COMMAND, exact.step.tool, exact.step.args)
                    val result = made.result
                    if (result.status != ResultStatus.NEEDS_CLARIFICATION) return@onThePhone finish(task, classify(task), made.said(), started)
                    val which = Clarification(result.message, result.clarification, exact.step.tool, stale = false, onPhone = made.onPhone)
                    pendingClarification = which
                    metrics.count(Counter.CLARIFICATIONS_ASKED)
                    finish(task, TurnStatus.CLARIFICATION, "", started, which)
                }

                is Exact.Simple -> finish(task, classify(task), localCall(task, Asker.LOCAL_COMMAND, exact.step.tool, exact.step.args).said(), started)

                is Exact.Windows -> {
                    val plan = Workflow("Window arrangement", exact.steps)
                    val result = checkNotNull(runner).run(plan, null, { name, args -> localCall(task, Asker.LOCAL_COMMAND, name, args) }, { _, _ -> false })
                    val status = when {
                        result.completed -> TurnStatus.COMPLETED
                        task.executions.any { it.changedState() } -> TurnStatus.PARTIAL
                        else -> TurnStatus.NOT_DONE
                    }
                    finish(task, status, result.message, started)
                }
            }
        }
    }

    /** The way through an app that [words] ask for, if it is known and can be gone now. It only looks. */
    private fun knownWay(words: String): KnownWay? {
        val book = ways ?: return null
        if (dashboard == null || dashboard.lock.away() != null || limits.maxAppCallsPerTurn < 1) return null
        if (registry[APP_ACTION]?.let { gate.availability(it) } !is Availability.Available) return null
        // Its file can be damaged. Then the model does it, as it did the first time.
        return runCatching {
            val labels by lazy { apps?.installed().orEmpty().associate { it.packageName to it.label } }
            book.find(words, { labels[it] }, { apps?.version(it) ?: 0 })
        }.getOrNull()?.takeIf { permissions.controlGranted(it.way.app) }
    }

    /**
     * The request without the model, by the way that led there before. The calls are the ones the model made then, and pass everything that a model's do.
     * They stand in the history as such: if a step doesn't fit any more, the way is forgotten, and the model goes on from the screen that is there. Null then,
     * and where no way is known.
     */
    private suspend fun byKnownWay(task: Task, started: Long): TurnOutcome? {
        if (task.answersQuestion) return null
        val known = knownWay(task.input.text) ?: return null
        dropEarly("not_needed")
        journal.note(Noted.TAKEN, task.turnId) { mapOf("by" to "known_way", "app" to known.way.app, "steps" to known.way.steps) }
        task.operatedApp = true
        val shown = checkNotNull(dashboard).view().shownPanes.any { (it.content as? PaneContent.App)?.packageName == known.way.app }
        val place = (WINDOW_PLACE to obj("app" to known.label)).takeIf { !shown }
        for ((tool, args) in listOfNotNull(place, APP_ACTION to obj("app" to known.label, "steps" to known.steps, "then" to known.then))) {
            val call = task.errand.withIds(task.executions.size, listOf(ToolCallRequest("", tool, args.toString()))).single()
            history += ModelMessage.Assistant("", listOf(call))
            task.openCalls[call.id] = tool
            val execution = tools.run(task.errand, Asker.TURN, call)
            toolScope.used(execution.definition)
            task.openCalls.remove(call.id)
            val result = execution.result
            result.picture?.let { onlyPicture(it) }
            history += ModelMessage.ToolOutput(call.id, tool, Disclosure.forProvider(result, execution.definition, permissions), result.picture)
            if (result.status == ResultStatus.OK) continue
            // Not where the person stopped it, or the app wasn't there.
            if ("stopped" in result.facts || result.facts["then_holds"] == JsonPrimitive(false)) {
                metrics.count(Counter.KNOWN_WAYS_FORGOTTEN)
                keepWays { forget(known.way) }
            }
            return null
        }
        metrics.count(Counter.KNOWN_WAYS_TAKEN)
        metrics.count(Counter.LOCAL_TURNS)
        keepWays { used(known.way) }
        val words = task.executions.last().let { it.definition?.told(it.result) ?: it.result.message }
        history += ModelMessage.Assistant(words)
        return finish(task, classify(task), words, started)
    }

    /** What the model found out for this request the phone can do alone the next time, if it was only about one app and nothing on the way asked. */
    private fun learnWay(task: Task) {
        val app = apps ?: return
        val inApp = task.executions.filter { it.tool == APP_ACTION && it.result.status != ResultStatus.EMPTY && it.definition?.changed(it.result) == true }
        val way = inApp.lastOrNull()?.result?.way ?: return
        // What went before can be half of the way. Something to play is found from wherever the app is.
        if (inApp.size > 1 && !Way(way.app, 0, "", way.steps).plays || task.executions.any { it.tool != APP_ACTION && it.tool != WINDOW_PLACE }) return
        val label = app.installed().firstOrNull { it.packageName == way.app }?.label ?: return
        keepWays { learn(task.input.text, way.app, label, app.version(way.app), way.steps, way.then) }
    }

    /** What can't be written down is found out again by the model. */
    private fun keepWays(change: WayBook.() -> Unit) {
        try {
            ways?.change()
        } catch (e: Exception) {
            journal.failed("ways", e)
        }
    }

    /** What a tool understands of [words] by itself ([Tool.spoken][dev.quantumbagel.autobahn.assistant.tool.Tool.spoken]). */
    private fun toolStep(words: String, reachable: Boolean): LocalCommands.Step? {
        val after = lastOutcome?.executions?.lastOrNull()?.definition
        return registry.all.firstNotNullOfOrNull { tool ->
            tool.spoken(words, reachable, after)?.takeIf { gate.availability(tool) is Availability.Available }?.let { LocalCommands.Step(tool.name, it) }
        }
    }

    /** What a button of a card stands for: exactly that call, through the gate as a model's is. */
    private suspend fun pressed(task: Task, button: UserInput.Pressed, started: Long): TurnOutcome {
        history += ModelMessage.User(button.text, button.mode)
        trimHistory()
        return onThePhone(task) {
            finish(task, classify(task), localCall(task, Asker.LOCAL_COMMAND, button.action.tool, button.action.args).said(), started)
        }
    }

    /** [work] without the model, which reads what came of it with the next request. */
    private suspend fun onThePhone(task: Task, work: suspend () -> TurnOutcome): TurnOutcome {
        journal.note(Noted.TAKEN, task.turnId) { mapOf("by" to "phone") }
        metrics.count(Counter.LOCAL_TURNS)
        // In the history before the call, so that a turn cut short in the middle of it is not done again by the model.
        val taken = ModelMessage.Assistant(
            "(Taken on by the phone, and stopped before the outcome was known. Do not repeat it unless asked again.)",
        )
        history += taken
        val outcome = work()
        val at = history.indexOfLast { it === taken }
        if (at >= 0) {
            val summary = PlainResults.of(task.executions).joinToString(" ").ifEmpty { "Nothing was done." }
            history[at] = ModelMessage.Assistant("(Handled on the phone: $summary)")
        }
        return outcome
    }

    private suspend fun exactStep(text: String, afterCutShort: Boolean): LocalCommands.Step? {
        fun LocalCommands.Step?.known() = this?.takeIf { registry[it.tool] != null }
        LocalCommands.exactScreen(text, dashboard?.editor?.namedScreens.orEmpty()).known()?.let { return it }
        val around = LocalCommands.Around(
            chosen = selectionContext.selected != null || selectionContext.recentSets.isNotEmpty(),
            cutShort = afterCutShort,
            // With nothing to go on with, which app should play is not said.
            player = { action -> player != null && (action != "play" || player.current() != null) },
            app = ::isMediaApp,
        )
        return LocalCommands.exact(text, around).known()
    }

    /** Exactly one installed app has this whole name, the resolver takes it for that one too, and it is seen to play media. */
    private fun isMediaApp(name: String): Boolean {
        val wanted = ReferenceResolver.normalize(name)
        val app = apps?.installed().orEmpty().filter { ReferenceResolver.normalize(it.label) == wanted }.singleOrNull() ?: return false
        val resolved = (resolver.resolve(RefKind.APP, name) as? Resolution.Ok)?.value as? Resolved.App
        return resolved?.packageName == app.packageName &&
                (media?.playback(app.packageName)?.status ?: PlaybackStatus.UNKNOWN) != PlaybackStatus.UNKNOWN
    }

    private fun operatesApp(call: ToolCallRequest): Boolean =
        registry[call.name]?.capability == ToolCapability.APP_CONTROL

    /** A budget is used up: one last request, in which the model only answers, so the turn does not end in silence. */
    private suspend fun bounded(task: Task, reply: StringBuilder, started: Long, bound: String): TurnOutcome {
        journal.note(Noted.ODD, task.turnId) { mapOf("counter" to Counter.TOOL_LOOP_BOUND_REACHED, "bound" to bound) }
        metrics.count(Counter.TOOL_LOOP_BOUND_REACHED)
        closeOpenCalls(task, "not run: the tool-call bound for one turn was reached")
        val last = ask(task, answerOnly = true)
        if (last.failure != null || last.text.isBlank()) {
            // Without words of the model's, how far it got is still to be told, in the ear and on the screen.
            val far = howFar(task) ?: FailureWords.BOUNDED
            task.lastWords = far
            return finish(task, TurnStatus.BOUNDED, far, started)
        }
        val words = groundedReply(task, OnPhone.reply(task.executions, last.text))
        task.lastWords = words
        history += ModelMessage.Assistant(groundedReply(task, OnPhone.recorded(task.executions, last.text), toProvider = true))
        return finish(task, TurnStatus.BOUNDED, words, started)
    }

    /** Of the pictures of apps only [newest] is kept, and none once the turn is over. */
    private fun onlyPicture(newest: Picture?) {
        for (i in history.indices) {
            val m = history[i] as? ModelMessage.ToolOutput ?: continue
            if (m.picture == null || m.picture === newest) continue
            m.picture.drop()
            history[i] = m.copy(picture = null)
        }
    }

    /** What [tool] showed before is out of date: only how each of those calls ended stays in the history. */
    private fun supersede(tool: String) {
        for (i in history.indices) {
            val m = history[i] as? ModelMessage.ToolOutput ?: continue
            if (m.name != tool || "items" !in m.content) continue
            history[i] = m.copy(
                content = JsonObject(m.content.filterKeys { it in OUTCOME_KEYS } + (SUPERSEDED to JsonPrimitive(true))),
            )
        }
    }

    private fun finish(
        task: Task,
        status: TurnStatus,
        reply: String,
        started: Long,
        clarification: Clarification? = null,
        failure: TurnFailure? = null,
        answered: Boolean = false,
    ): TurnOutcome {
        metrics.record(Histogram.TURN_DURATION_MS, clock.nowMillis() - started)
        return TurnOutcome(
            task.turnId,
            task.generation,
            task.input.mode,
            status,
            groundedReply(task, reply),
            report(task),
            task.executions.toList(),
            clarification,
            failure = failure,
            workflowCommand = task.workflowCommand,
            answer = if (answered && groundedReply(task, reply) == reply) answerView(task, reply) else null,
        )
    }

    private fun answerView(task: Task, reply: String): AnswerView? = registry.all.filterIsInstance<AnswerAware>().firstNotNullOfOrNull { tool ->
        // It only adds to what is shown, so whatever goes wrong with it, the answer stands.
        runCatching { tool.onAnswer(task.input.text, reply, task.executions.map { it.result }, selection, clock.nowMillis()) }.getOrNull()
    }

    // The compact surface and TTS do not read the action report. A model saying “done” after a refusal
    // must not override observed outcomes, including the successful part of a combined request.
    private fun groundedReply(task: Task, reply: String, toProvider: Boolean = false): String = when {
        task.missingPage() -> PlainResults.UNVERIFIED_PAGE
        Refusals.any(task.executions) -> Refusals.reply(task.executions, toProvider)
        else -> reply
    }

    // A placement can be verified by the editor, but it carries no URL to the app.
    private fun Task.missingPage() = requestsPage && PlainResults.onlyPlaced(executions)

    private fun cancelled(task: Task, cause: CancelCause): TurnOutcome {
        val status = when (cause) {
            CancelCause.STOP, CancelCause.PERMISSION_LOST -> TurnStatus.STOPPED
            CancelCause.END -> TurnStatus.ENDED
            CancelCause.DISCONNECT -> TurnStatus.DISCONNECTED
            CancelCause.TIMEOUT -> TurnStatus.TIMED_OUT
            else -> TurnStatus.INTERRUPTED
        }
        // Somebody who says Stop knows what they stopped.
        val reply = if (task.unanswered && cause == CancelCause.DISCONNECT) "You hadn't answered yet, so that wasn't done." else ""
        return TurnOutcome(
            task.turnId, task.generation, task.input.mode, status, reply, report(task), task.executions.toList(),
            null, cause, failure = if (cause == CancelCause.TIMEOUT) TurnFailure(FailureKind.TIMEOUT) else null,
            workflowCommand = task.workflowCommand,
        )
    }

    private fun classify(task: Task): TurnStatus {
        if (task.missingPage()) return TurnStatus.PARTIAL
        val attempted = task.executions.filterIndexed { i, e ->
            (e.result.status != ResultStatus.DECLINED || e.unanswered) && !madeGood(e, task.executions.drop(i + 1))
        }
        if (attempted.isEmpty()) return TurnStatus.COMPLETED
        val ok = attempted.count { it.result.status.succeeded || it.result.status == ResultStatus.DUPLICATE }
        val partial = attempted.any { it.result.status == ResultStatus.PARTIAL }
        return when {
            ok == attempted.size -> TurnStatus.COMPLETED
            ok == 0 && !partial -> TurnStatus.NOT_DONE
            else -> TurnStatus.PARTIAL
        }
    }

    /** Refused, and then done after all: the very same call went through later, such as a look at an app that had to be opened first. */
    private fun madeGood(call: ToolExecution, later: List<ToolExecution>): Boolean = call.result.status == ResultStatus.REJECTED &&
            later.any { it.tool == call.tool && it.arguments == call.arguments && it.result.status == ResultStatus.OK }

    private fun report(task: Task): List<String> {
        val ran = task.executions.map { it.callId }.toSet()
        return task.executions.map { "${it.tool}: ${it.result.status.name.lowercase()} - ${it.result.message}" } +
                task.errand.committed.filterKeys { it !in ran }.values.map { (tool, message, _) -> "$tool: committed - $message" }
    }

    /**
     * Every tool call the provider made gets an output, so the history stays valid for the next request. A call whose
     * change was already committed says so (with its revision), never "cancelled": the model must not redo it.
     */
    private fun closeOpenCalls(task: Task, why: String) {
        if (task.openCalls.isEmpty()) return
        val open = task.openCalls.toMap()
        task.openCalls.clear()
        if (task.conversation != conversation) return
        open.forEach { (id, name) ->
            val done = task.errand.committed[id]
            val tool = registry[name]
            val kept = onPhone.keeps(tool)
            val content = if (done == null) {
                JsonObject(mapOf("status" to JsonPrimitive("cancelled"), "message" to JsonPrimitive(why)))
            } else {
                JsonObject(
                    (if (kept) emptyMap() else Disclosure.committed(done.third, tool)) + mapOf(
                        "status" to JsonPrimitive("committed"),
                        "message" to JsonPrimitive(
                            "${if (kept) tool!!.plain.done else done.second} The task then ended ($why) before the outcome was observed; " +
                                    "the change stays in effect, do not repeat it.",
                        ),
                    ),
                )
            }
            history += ModelMessage.ToolOutput(id, name, content)
        }
    }

    private fun trimHistory() {
        trimmed(history)
    }

    private fun trimmed(messages: MutableList<ModelMessage>): List<ModelMessage> = messages.apply {
        while (size > limits.maxHistoryMessages) {
            removeAt(0)
            while (isNotEmpty() && first() !is ModelMessage.User) removeAt(0)
        }
    }

    // ------------------------------------------------------------------ provider

    private class Response(val text: String, val calls: List<ToolCallRequest>, val failure: TurnFailure?)

    private class Ended(val failure: TurnFailure?)

    private fun car(): String = when {
        monitor.linkState is LinkState.NoCar -> "none connected"
        monitor.decision.value.restricted -> MAY_MOVE
        else -> "connected, parked"
    }

    /** Everything a request says, whenever it is sent: the same is kept from the provider in each. */
    private fun request(offered: ToolScope.Offered, messages: List<ModelMessage>, answerOnly: Boolean = false) = ModelRequest(
        system = PromptBuilder.system(settings, offered.off, answerOnly),
        messages = messages,
        tools = offered.tools,
        settings = settings,
        context = Disclosure.context(dashboard, selectionContext, permissions, now(), registry, car(), onPhone::keeps),
        answerOnly = answerOnly,
        preferences = Disclosure.preferences(memory.view()),
    )

    /** For [task], or for none yet. */
    private fun send(request: ModelRequest, task: Task?): Underway {
        val underway = Underway(request, clock, metrics)
        if (task != null) underway.wanted = { isCurrent(task) }
        underway.job = taskScope.launch {
            try {
                metrics.count(Counter.PROVIDER_REQUESTS)
                provider.respond(request, underway)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A provider client that throws (a bad URL, a parser bug) must not escape the session and leave
                // Talk busy: the round ends as a typed internal failure. Only the class name is kept.
                journal.failed("model", e, task?.turnId)
                if (underway.wanted()) underway.emit(ModelEvent.Failure(FailureKind.INTERNAL, e.javaClass.simpleName))
            }
            underway.events.trySend(null)
        }
        return underway
    }

    private suspend fun ask(task: Task, answerOnly: Boolean = false): Response {
        val request = request(toolScope.offered(selectionContext), history.toList(), answerOnly)
        task.errand.given = lazy { Provenance(request, registry) }
        val streamReply = !Refusals.any(task.executions) && !task.requestsPage && task.executions.none { it.onPhone }
        val number = ++requests
        task.requests++
        task.errand.request = number
        val underway = (if (early != null) takeEarly(task, request) else null) ?: send(request, task)
        task.underway = underway
        journal.note(Noted.REQUEST, task.turnId, number) { mapOf("sent" to request) }
        val started = underway.startedAtMs
        var detail: String? = null
        val text = StringBuilder()
        val calls = ArrayList<ToolCallRequest>()
        var noted = false
        fun over(failure: TurnFailure?) {
            noted = true
            journal.note(Noted.ANSWER, task.turnId, number) {
                val tokens = underway.usage
                mapOf(
                    "status" to if (task.cancelCause != null) "cancelled" else if (failure == null) "ok" else "failed", "cause" to task.cancelCause,
                    "failure" to failure?.kind, "http_status" to failure?.httpStatus, "detail" to detail, "text" to text.toString(), "calls" to calls.toList(),
                    "first_ms" to underway.firstAtMs?.let { it - started }, "took_ms" to (underway.endedAtMs ?: clock.nowMillis()) - started,
                    "prompt_tokens" to tokens?.promptTokens, "completion_tokens" to tokens?.completionTokens, "cached_tokens" to tokens?.cachedTokens,
                )
            }
        }
        return try {
            val ended = withTimeoutOrNull(limits.providerTimeoutMs) {
                var failure: TurnFailure? = null
                var first = true
                loop@ while (true) {
                    val e = underway.events.receive()
                    if (first && e != null) {
                        metrics.record(Histogram.PROVIDER_FIRST_EVENT_MS, (underway.firstAtMs ?: clock.nowMillis()) - started)
                        first = false
                    }
                    when (e) {
                        null -> {
                            // The provider returned without an end of turn or a failure: not an answer.
                            failure = TurnFailure(FailureKind.INTERNAL)
                            break@loop
                        }

                        is ModelEvent.TextDelta -> {
                            if (text.isEmpty()) firstText(task)
                            text.append(e.text)
                            if (streamReply) replyText(e.text)
                        }

                        is ModelEvent.ToolCall -> calls += ToolCallRequest(e.id, e.name, e.argumentsJson, e.signature)
                        ModelEvent.EndOfTurn -> break@loop
                        is ModelEvent.Failure -> {
                            detail = e.detail
                            failure = TurnFailure(e.kind, e.httpStatus)
                            break@loop
                        }
                    }
                }
                Ended(failure)
            }
            metrics.record(Histogram.PROVIDER_ROUND_MS, (underway.endedAtMs ?: clock.nowMillis()) - started)
            if (ended?.failure?.kind == FailureKind.RATE_LIMITED) refused()
            val failure = if (ended == null) TurnFailure(FailureKind.TIMEOUT) else ended.failure
            over(failure)
            Response(text.toString(), calls, failure)
        } finally {
            underway.end()
            // The turn was cut short.
            if (!noted) over(null)
        }
    }

    private fun firstText(task: Task) {
        if (task.input.mode != InputMode.SPEECH) return
        mic?.speechEndedAtMs?.let { metrics.record(Histogram.SPEECH_END_TO_FIRST_REPLY_MS, clock.nowMillis() - it) }
    }

    private fun lifecycleTools(): List<LifecycleAware> = registry.all.filterIsInstance<LifecycleAware>()

    companion object {

        // Recognize a requested destination, not an arbitrary URL mentioned in an answer or tool output.
        private val WEB_DESTINATION = Regex(
            """\b(?:open|visit|load|go to|navigate to|take me to|browse to)\s+(?:https?://|(?:[\p{L}\d-]+\.)+[\p{L}]{2,}\b)""",
            RegexOption.IGNORE_CASE,
        )
        private const val EXCHANGE_MS = 3 * 60_000L
        private const val EXCHANGE_MOST = 6
        private const val YES_OR_NO = "Yes or no?"

        /** For the model's next turn, after a "never mind". */
        private const val LEFT_IT = "(They left it at that. Nothing was done.)"
        private val QUESTION_MARKS = setOf('?', '\uFF1F', '\u061F', '\u037E')
        private val SENTENCE_ENDS = QUESTION_MARKS + setOf('.', '!', ':', '\n', '"', '\u201C', '\u201D', '\u201E', '\u00AB', '\u00BB', '\u3002')
        private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
        private const val YES_NO_OR_CHANGE = "Yes, no or change?"
        private const val NEW_TEXT = "What should it say?"
        private const val DRAFT_AGAIN = "Please say yes, no or what to change."

        /** About ten seconds of speech. */
        private const val SOON_SAID = 140

        /** The model did not answer: no connection, or nothing came back in time. */
        private val AWAY = setOf(FailureKind.NETWORK, FailureKind.TIMEOUT)
        private const val AWAY_MS = 60_000L

        /** "Cancel", because the recognizer of the tablet we tested gives no words for a lone "no" (docs/TESTED.md). */
        private const val ASK_AGAIN = "I didn't get that. Say yes, or cancel."
        private const val APP_ACTION = "app_action"
        private const val WINDOW_PLACE = "window_place"
        private val OUTCOME_KEYS = setOf("result_id", "status", "message")
    }
}
