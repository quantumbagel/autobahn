// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.AskingPort
import dev.quantumbagel.autobahn.assistant.gate.CapabilitySwitch
import dev.quantumbagel.autobahn.assistant.gate.Gate
import dev.quantumbagel.autobahn.assistant.gate.GateVerdict
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.canonical
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.prompt.PromptBuilder
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowConversation
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRecorder
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowRunner
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.ChangeAware
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.PlayIntent
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Tools that hold state across calls (an app-action run) implement this to hear about cancellations and touches. */
interface LifecycleAware {
    fun onCancelled(cause: CancelCause)

    /** The person touched [pane] by hand: any automated work bound to it must stop (manual takeover). */
    fun onUserTouch(pane: PaneId) = Unit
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
) : AutoCloseable {

    private val taskScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private val gate = Gate(
        switches, permissions, monitor, confirmations, metrics,
        appName = { app -> apps?.installed()?.firstOrNull { it.packageName == app }?.label ?: app },
        onQuestion = ::question,
        asking = asking,
        lock = dashboard?.lock ?: PhoneLockPort { null },
    )
    private val selectionContext = SelectionContext()
    private val resolver = ReferenceResolver(selectionContext, dashboard, apps, tiles)
    private val runner = dashboard?.let { WorkflowRunner(it, apps, permissions, registry, limits) }
    private val workflow = WorkflowConversation(
        workflows, dashboard, apps, runner,
        knownContent = { resolver.resolve(RefKind.CONTENT, it) !is Resolution.Invalid },
    )
    private val liveControls = if (limits.maxToolCallsPerTurn > 0) {
        LiveControl.supported(registry, apps != null, dashboard != null)
    } else emptyList()
    private val history = ArrayList<ModelMessage>()
    private var conversation = 1L
    private var generation = 0L
    private var turns = 0L
    private var results = 0L
    private var current: Task? = null

    /** Moves on at every cancellation except the one a new turn makes of the old (Stop, End, disconnect, barge-in). */
    private var epoch = 0L

    val selection: SelectionView get() = selectionContext
    val mic: Microphone? = audio?.let { Microphone(it, clock, metrics) }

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

    /** True for local workflow commands and malformed attempts that must not be routed to other tools. */
    fun concernsWorkflow(text: String): Boolean = workflow.concerns(text)

    private val replyTextListeners = Listeners<String>()
    private val turnListeners = Listeners<TurnOutcome>()
    private val transcriptListeners = Listeners<String>()
    private val toolListeners = Listeners<ToolExecution>()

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

    private fun turnFinished(outcome: TurnOutcome) {
        onTurn(outcome)
        turnListeners.emit(outcome)
    }

    init {
        mic?.onUtterance = { text -> startTurn(UserInput.Speech(text)) }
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

    /** Unlike End (a new conversation), disposal also releases the host's policy subscriptions. */
    override fun close() {
        end()
        taskScope.coroutineContext[Job]?.cancel()
    }

    private enum class Origin { LOCAL, AGENT, DIRECT }

    private class Task(
        val generation: Long, val turnId: Long, val input: UserInput, val conversation: Long, val origin: Origin,
    ) {
        lateinit var job: Deferred<TurnOutcome>
        val stopped = CompletableDeferred<CancelCause>()
        var cancelCause: CancelCause? = null
        val executions = ArrayList<ToolExecution>()
        val requestsPage = WEB_DESTINATION.containsMatchIn(input.text)
        val completedKeys = HashSet<String>()
        val openCalls = LinkedHashMap<String, String>()

        /** Provider call id -> (name + arguments, the id Autobahn gave it), for this turn. */
        val seenCalls = HashMap<String, Pair<String, String>>()

        /** History call id -> the key of its `:core` request id. */
        val requestKeys = HashMap<String, String>()

        /** Calls whose change took effect before the tool returned: id -> (tool, message, facts). */
        val committed = LinkedHashMap<String, Triple<String, String, Map<String, JsonElement>>>()

        /** Confirmations being waited for now; while above zero the tool and turn clocks stand still. */
        val confirming = MutableStateFlow(0)

        /** The turn operated an app, which takes longer than anything else a turn does. */
        var operatedApp = false

        /** The person asked for something that must not start to play. */
        var quiet: PlaybackWatch? = null

        /** The model's answer after the turn's budget was used up. */
        var lastWords: String? = null

        /** The person had been asked something when they said this, so it may be the answer. */
        var answersQuestion = false

        /** The turn before this one was stopped or replaced before its end. */
        var afterCutShort = false
        val recorder = WorkflowRecorder()
        var pendingAnswer = false
        var workflowCommand = false
        var skipped = false
    }

    /** Runs [block] as time the person spends answering, which no work bound counts. */
    private suspend fun <T> Task.answering(block: suspend () -> T): T {
        confirming.value++
        try {
            return block()
        } finally {
            confirming.value--
        }
    }

    /**
     * Returns when [budgetMs] of working time has passed: time while [Task.confirming] is above zero is not counted.
     * Each working stretch is a coroutine timeout (virtual in tests); a stretch cut short by a confirmation is charged by
     * the clock.
     */
    private suspend fun spendWorkingTime(task: Task, budgetMs: Long) {
        var left = budgetMs
        while (true) {
            task.confirming.first { it == 0 }
            val from = clock.nowMillis()
            withTimeoutOrNull(left) { task.confirming.first { it > 0 } } ?: return
            left -= (clock.nowMillis() - from).coerceAtLeast(0)
            if (left <= 0) return
        }
    }

    /** [block] bounded by [budgetMs] of working time (see [spendWorkingTime]); null when the bound was reached. */
    private suspend fun <T : Any> withWorkingTimeout(task: Task, budgetMs: Long, block: suspend () -> T): T? =
        coroutineScope {
            var timedOut = false
            val work = async { block() }
            val watchdog = launch {
                spendWorkingTime(task, budgetMs)
                timedOut = true
                work.cancel(CancellationException("the tool did not finish in time"))
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                if (!timedOut) throw e
                ensureActive()
                null
            } finally {
                watchdog.cancel()
            }
        }

    // ------------------------------------------------------------------ entry points

    /**
     * Starts a turn without waiting for it (the microphone path, a sent message). If Stop, End or a disconnect comes
     * before it begins running, it is dropped (and counted) instead.
     */
    fun startTurn(input: UserInput): Job {
        val startedIn = epoch
        return scope.launch {
            if (startedIn == epoch) submit(input) else metrics.count(Counter.LATE_TURN_STARTS_DROPPED)
        }
    }

    /** Runs one turn to its end and returns the outcome. A turn already running is interrupted first. */
    suspend fun submit(input: UserInput): TurnOutcome = submit(input, Origin.LOCAL)

    /** A delegated speech turn. The caller owns capture and playback; this isn't a local transcript. */
    suspend fun submitAgentTask(text: String): TurnOutcome = submit(UserInput.Speech(text), Origin.AGENT)

    private suspend fun submit(input: UserInput, origin: Origin): TurnOutcome {
        if (origin == Origin.LOCAL && input.mode == InputMode.SPEECH) transcriptListeners.emit(input.text)
        // Read before this input cancels what it may be about.
        val pendingAnswer = pendingClarification != null || gate.pendingConfirmations > 0
        val answersQuestion = pendingAnswer || (history.lastOrNull() as? ModelMessage.Assistant)?.text?.contains('?') == true
        val afterCutShort = busy || lastOutcome?.cancelCause != null
        cancel(CancelCause.NEW_INPUT)
        if (origin == Origin.LOCAL) {
            mic?.interruptReply()
            if (input.mode == InputMode.TYPED) {
                // A typed replacement must not leave recognition armed to submit a second, stale turn.
                mic?.releaseCapture()
                mic?.thinking()
            }
        }
        metrics.count(if (input.mode == InputMode.SPEECH) Counter.TURNS_SPEECH else Counter.TURNS_TYPED)
        pendingClarification = null
        val task = Task(++generation, ++turns, input, conversation, origin)
        task.pendingAnswer = pendingAnswer
        task.answersQuestion = answersQuestion
        task.afterCutShort = afterCutShort
        if (media != null && PlayIntent.forbidden(input.text)) task.quiet = PlaybackWatch(media, permissions, player)
        val outcome = runTask(task, ::runTurn)
        lastOutcome = outcome
        // A turn ended by its own time bound is not replaced by anything: it must leave "thinking" like a failure.
        if (origin == Origin.LOCAL && (outcome.cancelCause == null || outcome.cancelCause == CancelCause.TIMEOUT)) {
            val failure = outcome.failure
            // A failed voice turn says briefly what failed instead of ending in silence; the screen shows more.
            val words = when {
                failure?.changedBeforeFailure == true -> "${FailureWords.spoken(failure)} ${outcome.reply}"
                failure != null -> listOfNotNull(FailureWords.spoken(failure), doneBefore(outcome)).joinToString(" ")
                outcome.status == TurnStatus.BOUNDED -> task.lastWords ?: FailureWords.BOUNDED
                else -> outcome.clarification?.question ?: outcome.reply
            }
            mic?.reply(words, settings.voice, speak = input.mode == InputMode.SPEECH)
        }
        turnFinished(outcome)
        return outcome
    }

    /** What a turn that then failed had already changed, so that nobody asks for it again. */
    private fun ToolExecution.changedState(): Boolean {
        if (result.status != ResultStatus.OK && result.status != ResultStatus.PARTIAL) return false
        if (tool == "app_action") return (result.facts["steps"] as? JsonArray)?.isNotEmpty() == true
        return registry[tool]?.sensitivity != Sensitivity.READ
    }

    private fun doneBefore(outcome: TurnOutcome): String? = outcome.executions
        .filter { it.result.status.succeeded && registry[it.tool]?.sensitivity != Sensitivity.READ }
        .map { it.result.message }.distinct().takeLast(3).takeIf { it.isNotEmpty() }?.joinToString(" ", "Before that: ")

    fun liveDirectDeclarations(): List<JsonObject> = liveControls
        .filter { gate.availability(it.tool) is Availability.Available }
        .map { it.declaration() }

    /**
     * One observed tool call, never a chat message. A status word and Autobahn's own sentence about it ([PlainResults])
     * cross the Live boundary; with [shareNames] the sentence the person sees does, which can name an app or a layout.
     * [said] is what the recognizer heard the person say, which decides what they asked for (to play, for one).
     */
    suspend fun liveDirect(
        name: String,
        args: JsonObject,
        said: String = "",
        shareNames: Boolean = false,
    ): JsonObject {
        if (busy || pendingConfirmations > 0) return obj("status" to "busy")
        if (concernsWorkflow(said)) return obj("status" to "not_permitted")
        val control = liveControls.firstOrNull { it.name == name } ?: return obj("status" to "unsupported")
        val call = control.request(args) ?: run {
            metrics.count(Counter.MALFORMED_TOOL_CALLS)
            return obj("status" to "invalid")
        }
        // A model's arguments are not the person's words and cannot establish consent to play.
        val task = Task(++generation, ++turns, UserInput.Speech(said), conversation, Origin.DIRECT)
        if (media != null && PlayIntent.forbidden(said)) task.quiet = PlaybackWatch(media, permissions, player)
        val outcome = try {
            runTask(task) {
                val started = clock.nowMillis()
                executeAndObserve(it, call)
                finish(it, classify(it), "", started)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return obj("status" to "error")
        }
        val result = outcome.executions.singleOrNull()?.result
        val status = when {
            call.id in task.committed && (result == null || result.status == ResultStatus.ERROR) -> "committed"
            outcome.cancelCause == CancelCause.TIMEOUT -> "timed_out"
            outcome.cancelCause != null -> "cancelled"
            result == null -> "error"
            result.status == ResultStatus.OK && !result.verified -> "unverified"
            else -> result.status.name.lowercase()
        }
        if (result == null) return obj("status" to status)
        return obj("status" to status, "result" to (outcome.workflowNotice ?: if (shareNames) result.message else PlainResults.of(result)))
    }

    private suspend fun runTask(task: Task, work: suspend (Task) -> TurnOutcome): TurnOutcome {
        // Publish both the task and its cancellation handle before even an immediate dispatcher can run it.
        task.job = taskScope.async(start = CoroutineStart.LAZY) {
            val revision = dashboard?.editor?.live?.revision
            val outcome = work(task)
            if (!isCurrent(task) || task.workflowCommand) return@async outcome
            val steps = if (outcome.status == TurnStatus.COMPLETED && task.quiet == null && !task.skipped) {
                task.recorder.steps()
            } else null
            val notice = workflow.observed(steps, revision) ?: return@async outcome
            val summary = PlainResults.of(outcome.executions).joinToString(" ")
            outcome.copy(
                reply = listOf(outcome.reply, notice).filter { it.isNotBlank() }.joinToString(" "),
                workflowNotice = "$summary $notice".trim(),
            )
        }
        current = task
        task.job.start()
        // The whole turn is bounded (confirmation waits excluded); reaching it cancels the task as a timeout.
        val watchdog = taskScope.launch {
            spendWorkingTime(task, limits.turnTimeoutMs)
            if (task.operatedApp) spendWorkingTime(task, limits.appTurnExtraMs)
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
     * Talk pressed (rail or steering wheel). While a question waits it listens for its answer instead of a new request,
     * so it never silently cancels the action the person is being asked about. The question can as well be answered by
     * touch, and Stop answers No.
     */
    fun talk(): Boolean {
        if (gate.pendingConfirmations > 0) return mic?.talkForAnswer() ?: false
        return mic?.talk() ?: false
    }

    /**
     * What the person said to the waiting question, matched here and never by a model ([SpokenAnswer]). False when no
     * question waits or it was neither yes nor no; then the question stays.
     */
    fun answer(text: String): Boolean {
        if (gate.pendingConfirmations == 0) return false
        val approved = SpokenAnswer.of(text)
        if (approved == null) {
            mic?.ask(ASK_AGAIN, settings.voice)
            return false
        }
        return gate.answer(approved)
    }

    /** A question came up in the running turn (it is said aloud when the turn was spoken), or is over. */
    private fun question(consequence: Consequence?) {
        val task = current?.takeIf { it.cancelCause == null && it.origin == Origin.LOCAL } ?: return
        if (consequence == null) mic?.answered()
        else if (task.input.mode == InputMode.SPEECH) mic?.ask("${consequence.whatWillHappen} $YES_OR_NO", settings.voice)
    }

    /** Stop: cancel the task, release the microphone, keep the conversation. Returns at once. */
    fun stop() {
        workflow.clear()
        cancel(CancelCause.STOP)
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

    /** Hand audio to Live between turns without discarding a workflow the person is still recording. */
    fun prepareLiveAudio() {
        if (busy) releaseCapture() else mic?.stop()
    }

    /** End: Stop, then forget the conversation's transient context. Long-term memory is untouched. */
    fun end() {
        cancel(CancelCause.END)
        mic?.stop()
        clearContext()
        gate.forgetRefusals()
    }

    private fun clearContext() {
        workflow.clear()
        history.clear()
        selectionContext.clear()
        pendingClarification = null
        conversation++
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
        if (cause != CancelCause.NEW_INPUT && cause != CancelCause.TIMEOUT) epoch++
        if (current != null || cause in setOf(CancelCause.END, CancelCause.DISCONNECT, CancelCause.TIMEOUT)) workflow.clear()
        // Stateful work (an app run) ends on Stop, End and disconnect even between turns.
        lifecycleTools().forEach { it.onCancelled(cause) }
        val task = current ?: return
        if (task.cancelCause != null) return
        task.cancelCause = cause
        metrics.cancelled(cause)
        generation++
        current = null
        closeOpenCalls(task, "cancelled: ${cause.name.lowercase()}")
        task.stopped.complete(cause)
        task.job.cancel(CancellationException("assistant task cancelled: $cause"))
    }

    private fun isCurrent(task: Task): Boolean =
        current === task && task.cancelCause == null && task.generation == generation

    private suspend fun runTurn(task: Task): TurnOutcome {
        val started = clock.nowMillis()
        // A workflow is selected by the person's complete utterance, never by a provider call. Its inputs and
        // local instructions must not become conversation history, even when a later ordinary request uses a model.
        val local = workflow.handle(
            task.input.text, task.pendingAnswer,
            confirm = { consequence ->
                val approved = task.answering { gate.confirm("workflow", consequence, task.turnId) }
                currentCoroutineContext().ensureActive()
                approved && isCurrent(task)
            },
            execute = { name, args -> localCall(task, name, args) },
            running = {
                task.workflowCommand = true
                task.operatedApp = it.needsText
                metrics.count(Counter.WORKFLOW_RUNS)
            },
        )
        if (local != null) {
            task.workflowCommand = true
            metrics.count(Counter.LOCAL_TURNS)
            val status = if (local.status == TurnStatus.NOT_DONE && task.executions.any { it.changedState() }) {
                TurnStatus.PARTIAL
            } else local.status
            return finish(task, status, local.message, started).copy(workflowNotice = local.notice)
        }
        history += ModelMessage.User(task.input.text, task.input.mode)
        trimHistory()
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
            if (localFirst) exactly(task, started)?.let { result ->
                if (!away || limitSaid) return result
                limitSaid = true
                return result.copy(reply = "${result.reply} ${LocalCommands.UNREACHABLE}")
            }
            if (away) locally(task, started, onlySteps = !cutOff, asked = false)?.let { return it }
            if (cutOff) return finish(task, TurnStatus.PROVIDER_FAILED, "", started, failure = TurnFailure(FailureKind.NETWORK))
            while (rounds < limits.maxToolRounds && appRounds < limits.maxAppRounds) {
                val asked = ask(task)
                val response = Response(asked.text, assignIds(task, round++, asked.calls), asked.failure)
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
                    if (response.text.isNotEmpty()) history += ModelMessage.Assistant(response.text)
                    val status =
                        if (failure.kind == FailureKind.TIMEOUT) TurnStatus.TIMED_OUT else TurnStatus.PROVIDER_FAILED
                    return finish(task, status, reply.toString(), started, failure = failure)
                }
                val recorded = if (response.calls.isEmpty()) groundedReply(task, response.text, toProvider = true)
                else if (task.hasRefusal() || task.requestsPage) "" else response.text
                history += ModelMessage.Assistant(recorded, response.calls)
                if (response.calls.isEmpty()) {
                    if (task.executions.isEmpty()) metrics.count(Counter.REPLIES_DIRECT)
                    // Playback can begin a moment after the step that caused it.
                    task.quiet?.after(shownApps(), null)?.let {
                        if (reply.isNotEmpty()) reply.append(' ')
                        reply.append(it.sentence)
                    }
                    return finish(task, classify(task), reply.toString(), started)
                }
                response.calls.forEach { task.openCalls[it.id] = it.name }
                if (response.calls.all { operatesApp(it) }) appRounds++ else rounds++
                for ((index, call) in response.calls.withIndex()) {
                    val over = if (operatesApp(call)) {
                        task.operatedApp = true
                        ++appCalls > limits.maxAppCallsPerTurn
                    } else {
                        ++calls > limits.maxToolCallsPerTurn
                    }
                    if (over) return bounded(task, reply, started)
                    val execution = executeAndObserve(task, call)
                    if (call.name == "forget_preference" && execution.result.status == ResultStatus.OK) {
                        // A value can be quoted anywhere in this conversation, including in the very same model
                        // response. Acknowledge locally instead of sending an extra request with the old history.
                        val skipped = response.calls.lastIndex - index
                        if (skipped > 0) metrics.count(Counter.GROUPED_CALLS_SKIPPED, skipped.toLong())
                        task.openCalls.clear()
                        clearContext()
                        val result = if (skipped > 0) TurnStatus.PARTIAL else classify(task)
                        val message = if (skipped > 0) "Preference forgotten. I stopped before the remaining steps."
                        else "Preference forgotten."
                        return finish(task, result, message, started)
                    }
                    val disclosed = Disclosure.forProvider(execution.result, registry[call.name], permissions)
                    task.openCalls.remove(call.id)
                    if (registry[call.name]?.latestOnly == true) supersede(call.name)
                    history += ModelMessage.ToolOutput(call.id, call.name, disclosed)
                    if (execution.result.status == ResultStatus.NEEDS_CLARIFICATION) {
                        closeOpenCalls(task, "not run: waiting for the person to clarify")
                        val c = Clarification(
                            execution.result.message, execution.result.clarification, call.name,
                            stale = execution.result.facts["stale"] == JsonPrimitive(true),
                        )
                        pendingClarification = c
                        metrics.count(Counter.CLARIFICATIONS_ASKED)
                        return finish(task, TurnStatus.CLARIFICATION, reply.toString(), started, c)
                    }
                    // A failed window edit or app step invalidates the target of later mutations in this batch.
                    // Independent searches and unrelated consent requests retain their existing partial-result behavior.
                    val windowStep = call.name.startsWith("layout_") || call.name == "screen_switch" || call.name == "app_action"
                    if (windowStep && index < response.calls.lastIndex &&
                        (execution.result.status != ResultStatus.OK || !execution.result.verified) &&
                        response.calls.drop(index + 1).any { registry[it.name]?.sensitivity != Sensitivity.READ }
                    ) {
                        task.skipped = true
                        metrics.count(Counter.GROUPED_CALLS_SKIPPED, (response.calls.lastIndex - index).toLong())
                        closeOpenCalls(task, "not run: an earlier step did not succeed; do not repeat it")
                        val status = if (task.executions.any { it.result.status == ResultStatus.OK }) TurnStatus.PARTIAL else TurnStatus.NOT_DONE
                        return finish(task, status, "${execution.result.message} I stopped before the remaining steps.", started)
                    }
                }
            }
            return bounded(task, reply, started)
        } finally {
            closeOpenCalls(task, "cancelled")
        }
    }

    // ------------------------------------------------------------------ without the model

    /** Until then the model is taken to be out of reach. */
    private var awayUntil = 0L

    /** The person was told that only simple commands work, since the model was last reached. */
    private var limitSaid = false

    private suspend fun here(): LocalCommands.Here {
        val kept = try {
            savedPlaces?.list().orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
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
        val plan = LocalCommands.parse(task.input.text, here()) ?: return null
        if (plan is LocalCommands.Plan.Say) {
            if (onlySteps) return null
            limitSaid = true
            return finish(task, TurnStatus.NOT_DONE, "${LocalCommands.UNREACHABLE} ${plan.text}", started)
        }
        val steps = plan as LocalCommands.Plan.Steps
        if (!asked) metrics.count(Counter.LOCAL_TURNS)
        val said = ArrayList<String>()
        for ((i, step) in steps.steps.withIndex()) {
            val call = assignIds(task, i, listOf(ToolCallRequest("", step.tool, step.args.toString()))).single()
            val result = executeAndObserve(task, call).result
            // Without the model nobody can take "the second one" for an answer, so the names are said.
            val names = result.clarification.takeIf { result.status == ResultStatus.NEEDS_CLARIFICATION }.orEmpty()
            said += result.message + if (names.isEmpty()) "" else " Say it again with the name: ${names.take(5).joinToString(", ") { it.label }}."
            if (!result.status.succeeded) break
        }
        val allDone = task.executions.all { it.result.status.succeeded }
        if (steps.more && allDone) said += LocalCommands.REST
        else if (!limitSaid) said += LocalCommands.UNREACHABLE
        limitSaid = true
        // For the model's next turn, in words that name nothing: a kept place stays on this phone.
        history += ModelMessage.Assistant("(Done on the phone while you could not be reached: ${PlainResults.of(task.executions).joinToString(" ")})")
        val status = classify(task).let { if (it == TurnStatus.COMPLETED && steps.more) TurnStatus.PARTIAL else it }
        return finish(task, status, said.joinToString(" "), started)
    }

    private suspend fun localCall(task: Task, name: String, args: JsonObject): ToolExecution {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(task)) throw CancellationException("local task stopped")
        val call = assignIds(task, task.executions.size, listOf(ToolCallRequest("", name, args.toString()))).single()
        return executeAndObserve(task, call)
    }

    /** Fall through only before accepting a whole command. A failed local effect must not be tried again remotely. */
    private suspend fun exactly(task: Task, started: Long): TurnOutcome? {
        if (task.answersQuestion || limits.maxToolCallsPerTurn < 1) return null
        val text = task.input.text
        val screen = if (LocalWindows.candidate(text)) dashboard?.view() else null
        val steps = screen?.let { LocalWindows.sequence(text, it) }
        val step = if (steps != null && runner != null && steps.size <= limits.maxToolCallsPerTurn) null else try {
            val window = screen?.let { LocalWindows.exact(text, it) }?.takeIf { registry[it.tool] != null }
            window ?: exactStep(task) ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null // What plays could not be read, and nothing was done yet.
        }
        metrics.count(Counter.LOCAL_TURNS)
        // In the history before the call, so that a turn cut short in the middle of it is not done again by the model.
        val taken = ModelMessage.Assistant(
            "(Taken on by the phone, and stopped before the outcome was known. Do not repeat it unless asked again.)",
        )
        history += taken
        val outcome = if (step != null) {
            val result = localCall(task, step.tool, step.args).result
            finish(task, classify(task), result.message, started)
        } else {
            val plan = Workflow("Window arrangement", checkNotNull(steps))
            val result = checkNotNull(runner).run(plan, null, { name, args -> localCall(task, name, args) }, { _, _ -> false })
            val status = when {
                result.completed -> TurnStatus.COMPLETED
                task.executions.any { it.changedState() } -> TurnStatus.PARTIAL
                else -> TurnStatus.NOT_DONE
            }
            finish(task, status, result.message, started)
        }
        val at = history.indexOfLast { it === taken }
        if (at >= 0) {
            val summary = PlainResults.of(task.executions).joinToString(" ").ifEmpty { "Nothing was done." }
            history[at] = ModelMessage.Assistant("(Handled on the phone: $summary)")
        }
        return outcome
    }

    private suspend fun exactStep(task: Task): LocalCommands.Step? {
        if (registry["screen_switch"] != null) {
            val screen = LocalCommands.exactScreen(task.input.text, dashboard?.editor?.namedScreens.orEmpty())
            if (screen != null) return screen
        }
        val around = LocalCommands.Around(
            chosen = selectionContext.selected != null || selectionContext.recentSets.isNotEmpty(),
            cutShort = task.afterCutShort,
            app = ::isMediaApp,
        )
        val step = LocalCommands.exact(task.input.text, around)?.takeIf { registry[it.tool] != null } ?: return null
        if (step.tool == "media_control" && "app" !in step.args) {
            if (player == null) return null
            // Nothing to go on with: which app should play is not said.
            if (step.args["action"] == JsonPrimitive("play") && player.current() == null) return null
        }
        return step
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
    private suspend fun bounded(task: Task, reply: StringBuilder, started: Long): TurnOutcome {
        metrics.count(Counter.TOOL_LOOP_BOUND_REACHED)
        closeOpenCalls(task, "not run: the tool-call bound for one turn was reached")
        val last = ask(task, answerOnly = true)
        if (last.failure != null || last.text.isBlank()) {
            return finish(task, TurnStatus.BOUNDED, reply.toString(), started)
        }
        val words = groundedReply(task, last.text)
        task.lastWords = words
        history += ModelMessage.Assistant(groundedReply(task, last.text, toProvider = true))
        return finish(task, TurnStatus.BOUNDED, words, started)
    }

    /** What [tool] showed before is out of date: only how each of those calls ended stays in the history. */
    private fun supersede(tool: String) {
        for (i in history.indices) {
            val m = history[i] as? ModelMessage.ToolOutput ?: continue
            if (m.name != tool || "items" !in m.content) continue
            history[i] = m.copy(
                content = JsonObject(m.content.filterKeys { it in OUTCOME_KEYS } + ("superseded" to JsonPrimitive(true))),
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
        )
    }

    // The compact surface and TTS do not read the action report. A model saying “done” after a refusal
    // must not override observed outcomes, including the successful part of a combined request.
    // [toProvider]: as it goes into the history, which is no data envelope, so without a message's outside words.
    private fun groundedReply(task: Task, reply: String, toProvider: Boolean = false): String {
        if (task.missingPage()) return PlainResults.UNVERIFIED_PAGE
        if (!task.hasRefusal()) return reply
        val results = task.executions.map { it.result }
        val messages = results.sortedBy { it.status !in REFUSALS }.map {
            when {
                it.status == ResultStatus.DECLINED && results.size > 1 -> "One action was not confirmed."
                toProvider && it.outsideWords -> PlainResults.of(it)
                else -> it.message
            }
        }
        return messages.distinct().take(3).joinToString(" ").take(600)
    }

    private fun Task.hasRefusal() = executions.any { it.result.status in REFUSALS }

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
        return TurnOutcome(
            task.turnId, task.generation, task.input.mode, status, "", report(task), task.executions.toList(),
            null, cause, failure = if (cause == CancelCause.TIMEOUT) TurnFailure(FailureKind.TIMEOUT) else null,
            workflowNotice = if (task.workflowCommand) "Workflow stopped. Earlier changes may still be in effect." else null,
        )
    }

    private fun classify(task: Task): TurnStatus {
        if (task.missingPage()) return TurnStatus.PARTIAL
        val attempted = task.executions.filter { it.result.status != ResultStatus.DECLINED }
        if (attempted.isEmpty()) return TurnStatus.COMPLETED
        val ok = attempted.count { it.result.status.succeeded || it.result.status == ResultStatus.DUPLICATE }
        val partial = attempted.any { it.result.status == ResultStatus.PARTIAL }
        return when {
            ok == attempted.size -> TurnStatus.COMPLETED
            ok == 0 && !partial -> TurnStatus.NOT_DONE
            else -> TurnStatus.PARTIAL
        }
    }

    private fun report(task: Task): List<String> {
        val ran = task.executions.map { it.callId }.toSet()
        return task.executions.map { "${it.tool}: ${it.result.status.name.lowercase()} - ${it.result.message}" } +
                task.committed.filterKeys { it !in ran }.values.map { (tool, message, _) -> "$tool: committed - $message" }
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
            val done = task.committed[id]
            val content = if (done == null) {
                JsonObject(mapOf("status" to JsonPrimitive("cancelled"), "message" to JsonPrimitive(why)))
            } else {
                JsonObject(
                    Disclosure.committed(done.third, registry[name]) + mapOf(
                        "status" to JsonPrimitive("committed"),
                        "message" to JsonPrimitive(
                            "${done.second} The task then ended ($why) before the outcome was observed; " +
                                    "the change stays in effect, do not repeat it.",
                        ),
                    ),
                )
            }
            history += ModelMessage.ToolOutput(id, name, content)
        }
    }

    /**
     * The ids a round's calls carry in history and in `:core`'s request ids. The provider's id is kept when it is
     * present and new in this turn. A blank id, or one already used in this turn for a different call (some servers
     * send `""` or repeat `call_0`), gets Autobahn's own id by round and position, so two edits never share a request id
     * and `:core` never replays the first as the second. The same id for the same call again (a true replay) keeps
     * the first call's request key, so `:core` still applies it only once. `:core` remembers only recent request ids
     * (the last 256 in memory, committed ones of the last 50 revisions across a restart), so uniqueness, not memory,
     * is what this relies on: the session tag, conversation and turn make every key distinct.
     */
    private fun assignIds(task: Task, round: Int, calls: List<ToolCallRequest>): List<ToolCallRequest> =
        calls.mapIndexed { index, call ->
            val provided = call.id.trim()
            val content = call.name + "\u0000" + call.argumentsJson
            val own = "dr-r$round-i$index"
            val seen = task.seenCalls[provided]
            when {
                provided.isEmpty() -> {
                    task.requestKeys[own] = own
                    call.copy(id = own)
                }

                seen == null -> {
                    task.seenCalls[provided] = content to provided
                    task.requestKeys[provided] = provided
                    call
                }

                else -> {
                    // Unique in history either way; the request key says whether `:core` sees one call or two.
                    task.requestKeys[own] = if (seen.first == content) task.requestKeys.getValue(seen.second) else own
                    call.copy(id = own)
                }
            }
        }

    private fun trimHistory() {
        while (history.size > limits.maxHistoryMessages) {
            history.removeAt(0)
            while (history.isNotEmpty() && history.first() !is ModelMessage.User) history.removeAt(0)
        }
    }

    // ------------------------------------------------------------------ provider

    private class Response(val text: String, val calls: List<ToolCallRequest>, val failure: TurnFailure?)

    private class Ended(val failure: TurnFailure?)

    private suspend fun ask(task: Task, answerOnly: Boolean = false): Response {
        val request = ModelRequest(
            system = PromptBuilder.system(registry, settings, answerOnly),
            messages = history.toList(),
            tools = registry.declarations(),
            settings = settings,
            context = Disclosure.context(dashboard?.view(), selectionContext, memory.view(), permissions, now()),
            answerOnly = answerOnly,
        )
        val streamReply = !task.hasRefusal() && !task.requestsPage
        val channel = Channel<ModelEvent?>(Channel.UNLIMITED)
        var open = true
        val started = clock.nowMillis()
        val sink = object : ModelSink {
            private var reported = false
            override fun usage(usage: ModelUsage) {
                if (!reported) metrics.usage(usage)
                reported = true
            }
            override fun emit(event: ModelEvent) {
                if (open && isCurrent(task)) channel.trySend(event)
                else metrics.count(Counter.LATE_PROVIDER_EVENTS_DROPPED)
            }
        }
        val text = StringBuilder()
        val calls = ArrayList<ToolCallRequest>()
        return coroutineScope {
            val job = launch {
                try {
                    metrics.count(Counter.PROVIDER_REQUESTS)
                    provider.respond(request, sink)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A provider client that throws (a bad URL, a parser bug) must not escape the session and leave
                    // Talk busy: the round ends as a typed internal failure. Only the class name is kept.
                    if (open && isCurrent(task)) {
                        channel.trySend(ModelEvent.Failure(FailureKind.INTERNAL, e.javaClass.simpleName))
                    }
                }
                channel.trySend(null)
            }
            val ended = withTimeoutOrNull(limits.providerTimeoutMs) {
                var failure: TurnFailure? = null
                var first = true
                loop@ while (true) {
                    val e = channel.receive()
                    if (first && e != null) {
                        metrics.record(Histogram.PROVIDER_FIRST_EVENT_MS, clock.nowMillis() - started)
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
                            failure = TurnFailure(e.kind, e.httpStatus)
                            break@loop
                        }
                    }
                }
                Ended(failure)
            }
            open = false
            job.cancel()
            metrics.record(Histogram.PROVIDER_ROUND_MS, clock.nowMillis() - started)
            if (ended?.failure?.kind == FailureKind.RATE_LIMITED) metrics.count(Counter.PROVIDER_RATE_LIMITS)
            Response(text.toString(), calls, if (ended == null) TurnFailure(FailureKind.TIMEOUT) else ended.failure)
        }
    }

    private fun firstText(task: Task) {
        if (task.origin != Origin.LOCAL || task.input.mode != InputMode.SPEECH) return
        mic?.speechEndedAtMs?.let { metrics.record(Histogram.SPEECH_END_TO_FIRST_REPLY_MS, clock.nowMillis() - it) }
    }

    // ------------------------------------------------------------------ tools

    private fun shownApps(): Set<String> =
        dashboard?.editor?.live?.layout?.panes?.mapNotNull { (it.content as? PaneContent.App)?.packageName }?.toSet().orEmpty()

    /** Runs [call] and, in a turn that must not play anything, checks that nothing began to. */
    private suspend fun quietly(task: Task, call: ToolCallRequest): ToolExecution {
        val quiet = task.quiet ?: return runCall(task, call)
        quiet.before(shownApps())
        val execution = runCall(task, call)
        val tool = registry[call.name] ?: return execution
        if (tool.sensitivity == Sensitivity.READ || execution.blockedAt != null) return execution
        val operated = (execution.result.facts["app"] as? JsonPrimitive)?.content
            ?.takeIf { tool.capability == ToolCapability.APP_CONTROL }
        val note = quiet.after(shownApps() + setOfNotNull(operated), operated) ?: return execution
        val result = execution.result
        return execution.copy(
            result = result.copy(
                message = "${result.message} ${note.sentence}",
                status = if (note.started && result.status.succeeded) ResultStatus.PARTIAL else result.status,
                facts = result.facts + mapOf(
                    "playback_started" to if (note.started) JsonPrimitive(true) else JsonNull,
                    "playback_paused" to JsonPrimitive(note.paused),
                ),
            ),
        )
    }

    private suspend fun executeAndObserve(task: Task, call: ToolCallRequest): ToolExecution {
        val execution = quietly(task, call)
        if (!task.workflowCommand) {
            val window = registry[call.name]?.capability
            val after = if (window == ToolCapability.LAYOUT || window == ToolCapability.APP_CONTROL) dashboard?.view() else null
            task.recorder.after(execution, after)
        }
        task.executions += execution
        toolListeners.emit(execution)
        return execution
    }

    private suspend fun runCall(task: Task, call: ToolCallRequest): ToolExecution {
        metrics.count(Counter.TOOL_CALLS)
        val ctx = CallContext(task, call)
        val tool = registry[call.name]
            ?: return ToolExecution(
                call.id, call.name, null,
                ctx.plain(
                    call.name, ResultStatus.ERROR, "That isn't something I can do. Nothing was done.",
                    facts = mapOf("unknown_tool" to JsonPrimitive(call.name)),
                ),
            )
        val args = runCatching {
            AssistantJson.parseToJsonElement(call.argumentsJson.ifBlank { "{}" }) as? JsonObject
        }.getOrNull()
        if (args == null) {
            metrics.count(Counter.MALFORMED_TOOL_CALLS)
            return ToolExecution(
                call.id, tool.name, null,
                ctx.plain(
                    tool.name,
                    ResultStatus.ERROR,
                    "I couldn't read that request. Nothing was done."
                ),
            )
        }
        validate(tool, args)?.let {
            metrics.count(Counter.MALFORMED_TOOL_CALLS)
            return ToolExecution(
                call.id, tool.name, args,
                ctx.plain(
                    tool.name, ResultStatus.ERROR, "I couldn't use that request. Nothing was done.",
                    facts = mapOf("problem" to JsonPrimitive(it)),
                ),
            )
        }
        val resolved = LinkedHashMap<String, Resolved>()
        var anchor: PaneId? = null
        for (p in tool.params) {
            if (p.ref == RefKind.NONE) continue
            val text = (args[p.name] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: continue
            when (val r = resolver.resolve(p.ref, text, anchor)) {
                is Resolution.Ok -> {
                    val value = r.value
                    // The conversational resolver folds case. Direct placement must match the installed ID exactly.
                    if (task.origin == Origin.DIRECT && p.ref == RefKind.CONTENT) {
                        val app = (value as? Resolved.Content)?.content as? PaneContent.App
                        if (app == null || text != "app:${app.packageName}") return ToolExecution(
                            call.id,
                            tool.name,
                            args,
                            ctx.plain(tool.name, ResultStatus.REJECTED, "No exact app match."),
                        )
                    }
                    resolved[p.name] = value
                    if (value is Resolved.Pane) anchor = value.pane
                    if (value is Resolved.Item) {
                        selectionContext.select(Selection.Item(value.set.resultId, value.item.id), SelectedBy.VOICE)
                    }
                }

                is Resolution.NeedsClarification -> return ToolExecution(
                    call.id, tool.name, args,
                    ctx.plain(
                        tool.name, ResultStatus.NEEDS_CLARIFICATION, r.question, r.candidates, r.stale,
                        outsideWords = r.outsideWords,
                    ),
                )

                is Resolution.Invalid -> return ToolExecution(
                    call.id, tool.name, args, ctx.plain(tool.name, ResultStatus.REJECTED, r.reason),
                )
            }
        }
        val toolArgs = ToolArgs(args, resolved)
        val key = tool.name + AssistantJson.encodeToString(JsonElement.serializer(), canonical(args))
        if (tool.sensitivity != Sensitivity.READ && !tool.repeatable && key in task.completedKeys) {
            metrics.count(Counter.DUPLICATES_SUPPRESSED)
            return ToolExecution(
                call.id, tool.name, args,
                ctx.plain(
                    tool.name,
                    ResultStatus.DUPLICATE,
                    "That was already done, so I didn't repeat it."
                ),
            )
        }
        val assessment = tool.assess(toolArgs, ctx)
        // Any check may ask the person something: to allow an app, or to confirm.
        val verdict = task.answering { gate.check(tool, assessment, task.turnId, localWorkflow = task.workflowCommand) }
        when (verdict) {
            is GateVerdict.Blocked -> return ToolExecution(
                call.id, tool.name, args,
                ctx.plain(tool.name, verdict.status, verdict.reason, drivingCode = verdict.drivingCode), verdict.stage,
            )

            GateVerdict.Pass -> Unit
        }
        if (!isCurrent(task)) throw CancellationException("task replaced before execution")
        if (!task.workflowCommand) {
            val window = tool.capability == ToolCapability.LAYOUT || tool.capability == ToolCapability.APP_CONTROL
            task.recorder.before(tool.name, toolArgs, if (window) dashboard?.view() else null)
        }
        val startedAt = clock.nowMillis()

        // A tool that finishes after its task ended (it ignored cancellation) has its result dropped and counted here.
        suspend fun run(): ToolResult = tool.execute(toolArgs, ctx).also {
            if (!isCurrent(task)) {
                metrics.count(Counter.LATE_TOOL_RESULTS_DROPPED)
                throw CancellationException("tool result arrived after the task ended")
            }
        }

        val result = try {
            withWorkingTimeout(task, limits.toolTimeoutMs) {
                run()
            } ?: ctx.plain(tool.name, ResultStatus.ERROR, "That took too long. Nothing more will be done.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ctx.plain(
                tool.name,
                ResultStatus.ERROR,
                "That didn't work. Nothing more was done."
            )
        }
        if (!isCurrent(task)) throw CancellationException("the task ended while the tool ran")
        val elapsed = clock.nowMillis() - startedAt
        metrics.record(Histogram.TOOL_LATENCY_MS, elapsed)
        if (tool.capability in SEARCHES) metrics.record(Histogram.SEARCH_LATENCY_MS, elapsed)
        if (tool.sensitivity != Sensitivity.READ && result.status != ResultStatus.DECLINED) {
            metrics.count(
                when {
                    result.status.succeeded -> Counter.ACTION_SUCCESS
                    result.status == ResultStatus.PARTIAL -> Counter.ACTION_PARTIAL
                    result.status == ResultStatus.UNSUPPORTED -> Counter.ACTION_UNSUPPORTED
                    else -> Counter.ACTION_FAILURE
                },
            )
        }
        if (tool.sensitivity != Sensitivity.READ && result.status.succeeded) task.completedKeys += key
        if (tool.sensitivity != Sensitivity.READ && call.id !in task.committed &&
            (result.status == ResultStatus.OK || result.status == ResultStatus.PARTIAL)
        ) changed(task, result)
        record(result)
        return ToolExecution(call.id, tool.name, args, result)
    }

    private fun changed(task: Task, result: ToolResult) =
        registry.all.filterIsInstance<ChangeAware>().forEach { it.onChanged(task.turnId, result) }

    private fun record(result: ToolResult) {
        val set = selectionContext.record(result)
        val pick = result.select ?: return
        val target = set?.takeIf { it.item(pick) != null }
            ?: selectionContext.activeSet?.takeIf { it.item(pick) != null }
            ?: return
        selectionContext.select(Selection.Item(target.resultId, pick), SelectedBy.TOOL)
    }

    /** Required parameters present, types and allowed values respected. Null when fine. */
    private fun validate(tool: Tool, args: JsonObject): String? {
        for (p in tool.params) {
            val v = args[p.name]
            if (v == null || v is JsonNull) {
                if (p.required) return "Missing '${p.name}'."
                continue
            }
            val prim =
                v as? JsonPrimitive ?: return "'${p.name}' must be a ${p.type.schema}."
            val ok = when (p.type) {
                ParamType.STRING -> true
                ParamType.INTEGER -> prim.content.toLongOrNull() != null
                ParamType.NUMBER -> prim.content.toDoubleOrNull() != null
                ParamType.BOOLEAN -> prim.content.lowercase() in setOf("true", "false")
            }
            if (!ok) return "'${p.name}' must be a ${p.type.schema}."
            if (p.allowed.isNotEmpty() && prim.content.lowercase() !in p.allowed) {
                return "'${p.name}' must be one of ${p.allowed.joinToString()}."
            }
        }
        return null
    }

    private fun lifecycleTools(): List<LifecycleAware> = registry.all.filterIsInstance<LifecycleAware>()

    private inner class CallContext(private val task: Task, call: ToolCallRequest) : ToolContext {
        private val toolName = call.name
        override val callId: String = call.id
        override val requestId: String =
            "$sessionTag-c${task.conversation}-t${task.turnId}-${task.requestKeys[call.id] ?: call.id}"
        override val nowMs: Long get() = clock.nowMillis()
        override val userText: String get() = task.input.text
        override val selection: SelectionView get() = selectionContext
        override val permissions: PermissionView get() = this@AssistantSession.permissions

        override fun newResultId(): String = "res-${++results}"

        override fun isCurrent(): Boolean = isCurrent(task)

        override suspend fun confirm(consequence: Consequence): Boolean =
            task.answering { gate.confirm(toolName, consequence, task.turnId) }

        override fun committed(message: String, facts: Map<String, JsonElement>) {
            // In effect whatever becomes of the task, so that "undo that" covers it too.
            changed(task, plain(toolName, ResultStatus.OK, message, facts = facts))
            if (isCurrent(task)) task.committed[callId] = Triple(toolName, message, facts)
        }

        fun plain(
            tool: String,
            status: ResultStatus,
            message: String,
            candidates: List<Candidate> = emptyList(),
            stale: Boolean = false,
            drivingCode: String? = null,
            facts: Map<String, JsonElement> = emptyMap(),
            outsideWords: Boolean = false,
        ): ToolResult = ToolResult(
            newResultId(), tool, status, message, nowMs, verified = status != ResultStatus.ERROR,
            facts = buildMap {
                putAll(facts)
                if (stale) put("stale", JsonPrimitive(true))
                if (drivingCode != null) put("driving_code", JsonPrimitive(drivingCode))
            },
            clarification = candidates,
            outsideWords = outsideWords,
        )
    }

    companion object {

        private val REFUSALS = setOf(ResultStatus.UNSUPPORTED, ResultStatus.DECLINED, ResultStatus.UNAVAILABLE, ResultStatus.NOT_PERMITTED)
        // Recognize a requested destination, not an arbitrary URL mentioned in an answer or tool output.
        private val WEB_DESTINATION = Regex(
            """\b(?:open|visit|load|go to|navigate to|take me to|browse to)\s+(?:https?://|(?:[\p{L}\d-]+\.)+[\p{L}]{2,}\b)""",
            RegexOption.IGNORE_CASE,
        )
        private const val YES_OR_NO = "Yes or no?"

        /** The model did not answer: no connection, or nothing came back in time. */
        private val AWAY = setOf(FailureKind.NETWORK, FailureKind.TIMEOUT)
        private const val AWAY_MS = 60_000L
        private const val ASK_AGAIN = "Please say yes or no."
        private val OUTCOME_KEYS = setOf("result_id", "status", "message")
        private val SEARCHES = setOf(ToolCapability.WEB_SEARCH, ToolCapability.PLACES, ToolCapability.MEDIA_CATALOG)
    }
}
