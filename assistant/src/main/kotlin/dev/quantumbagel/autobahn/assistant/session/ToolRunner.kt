// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.gate.Asker
import dev.quantumbagel.autobahn.assistant.gate.Gate
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.GateVerdict
import dev.quantumbagel.autobahn.assistant.dashboard.context
import dev.quantumbagel.autobahn.assistant.gate.Provenance
import dev.quantumbagel.autobahn.assistant.gate.takesTheirWish
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.canonical
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.ChangeAware
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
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
import dev.quantumbagel.autobahn.assistant.tool.WordsOut
import dev.quantumbagel.autobahn.assistant.tools.Exchange
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One thing somebody wants done, with every tool call it takes and what came of them. Each turn has one.
 */
internal class Errand(
    /** Tells one request from another: for undo, and for a yes that covers more steps. */
    val id: Long,
    /** What the ids of its calls begin with in `:core`, so that they are unique across requests, sessions and restarts. */
    private val requestPrefix: String,
    /** What the person said for it. */
    val words: String,
    /** What they said just before, in requests this one goes on from. The newest first. */
    val before: List<String> = emptyList(),
    val selection: SelectionContext,
    val resolver: ReferenceResolver,
    private val clock: Clock,
    /** Set when the person asked for something that must not start to play. */
    val quiet: PlaybackWatch? = null,
    /** False once it was stopped, ended or replaced. Nothing may be done for it then. */
    val isCurrent: () -> Boolean,
) {
    val executions = ArrayList<ToolExecution>()

    /** Calls whose change took effect before the tool returned: id -> (tool, message, facts). */
    val committed = LinkedHashMap<String, Triple<String, String, Map<String, JsonElement>>>()

    /** What the model had been given when it chose the calls that come now. */
    var given: Lazy<Provenance>? = null

    /** The request to the model that wants the calls that come now, for the journal. */
    var request: Long? = null

    /** The changes that were made, by tool and arguments. */
    val done = HashSet<String>()

    /** Those that never answered, by the same. They may have worked. */
    val unsure = HashSet<String>()

    /** Those the person was asked about without a yes, and how that ended. */
    val refused = HashMap<String, GateVerdict.Blocked>()

    /** A tool that changes something was run, whatever came of it. */
    var acted = false

    /** Words the person agreed to send off the phone. */
    val agreed = HashSet<String>()

    /** Provider call id -> (name + arguments, the id Autobahn gave it). */
    private val seen = HashMap<String, Pair<String, String>>()

    /** Call id -> the key of its `:core` request id. */
    private val requestKeys = HashMap<String, String>()

    /**
     * The item with exactly this [id], from any list that was read for this request: a meeting and a stop on the way there come from two of
     * them. By any other words, and for a list from an earlier request, the newest one counts.
     */
    fun read(id: String): Resolution? = selection.findItem(id.trim())
        ?.takeIf { (set, _) -> set.verified && executions.any { it.result.resultId == set.resultId } }
        ?.let { (set, item) -> Resolution.Ok(Resolved.Item(set, item)) }

    fun requestId(callId: String): String = "$requestPrefix-${requestKeys[callId] ?: callId}"

    /**
     * The ids a round's calls carry in history and in `:core`'s request ids. The provider's id is kept when it is
     * present and new in this errand. A blank id, or one already used for a different call (some servers
     * send `""` or repeat `call_0`), gets Autobahn's own id by round and position, so two edits never share a request id
     * and `:core` never replays the first as the second. The same id for the same call again (a true replay) keeps
     * the first call's request key, so `:core` still applies it only once. `:core` remembers only recent request ids
     * (the last 256 in memory, committed ones of the last 50 revisions across a restart), so uniqueness, not memory,
     * is what this relies on: [requestPrefix] makes every key distinct.
     */
    fun withIds(round: Int, calls: List<ToolCallRequest>): List<ToolCallRequest> = calls.mapIndexed { index, call ->
        val provided = call.id.trim()
        val content = call.name + "\u0000" + call.argumentsJson
        val own = "dr-r$round-i$index"
        val before = seen[provided]
        when {
            provided.isEmpty() -> {
                requestKeys[own] = own
                call.copy(id = own)
            }

            before == null -> {
                seen[provided] = content to provided
                requestKeys[provided] = provided
                call
            }

            else -> {
                // Unique in history either way; the request key says whether `:core` sees one call or two.
                requestKeys[own] = if (before.first == content) requestKeys.getValue(before.second) else own
                call.copy(id = own)
            }
        }
    }

    /** The questions the person is being asked for it now. While there are any, its clocks stand still. */
    private val asking = MutableStateFlow(0)

    /** The person has not answered yet. */
    val asked: Boolean get() = asking.value > 0

    /** Runs [block] as time the person spends answering, which no work bound counts. */
    suspend fun <T> answering(block: suspend () -> T): T {
        asking.value++
        try {
            return block()
        } finally {
            asking.value--
        }
    }

    /**
     * Returns when [budgetMs] of working time has passed: time while the person is being asked is not counted.
     * Each working stretch is a coroutine timeout (virtual in tests); a stretch cut short by a confirmation is charged by
     * the clock.
     */
    suspend fun spendWorkingTime(budgetMs: Long) {
        var left = budgetMs
        while (true) {
            asking.first { it == 0 }
            val from = clock.nowMillis()
            withTimeoutOrNull(left) { asking.first { it > 0 } } ?: return
            left -= (clock.nowMillis() - from).coerceAtLeast(0)
            if (left <= 0) return
        }
    }

    /** [block] bounded by [budgetMs] of working time (see [spendWorkingTime]); null when the bound was reached. */
    suspend fun <T : Any> withinWorkingTime(budgetMs: Long, block: suspend () -> T): T? = coroutineScope {
        var timedOut = false
        val work = async { block() }
        val watchdog = launch {
            spendWorkingTime(budgetMs)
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
}

/**
 * Runs tool calls, whoever wants them: read, resolve, drop repeats, ask the gate, execute, look at what happened, record it.
 * It knows nothing of turns, of the model or of the conversation's history.
 */
internal class ToolRunner(
    private val registry: ToolRegistry,
    private val gate: Gate,
    private val permissions: PermissionView,
    private val dashboard: DashboardHost?,
    private val clock: Clock,
    private val metrics: AssistantMetrics,
    private val limits: SessionLimits,
    private val onPhone: OnPhone,
    /** Hears of every call as it finishes. */
    private val onExecution: (ToolExecution) -> Unit,
) {
    private var results = 0L
    private val journal get() = metrics.journal

    suspend fun run(errand: Errand, by: Asker, call: ToolCallRequest): ToolExecution {
        val execution = noted(errand, by, call) { quietly(errand, by, call) }
        errand.executions += execution
        onExecution(execution)
        return execution
    }

    /** [work], with what came before and after it for the journal. */
    private suspend fun noted(errand: Errand, by: Asker, call: ToolCallRequest, work: suspend () -> ToolExecution): ToolExecution {
        if (!journal.on) return work()
        val started = clock.nowMillis()
        val before = desk()
        journal.note(Noted.CALL, errand.id, errand.request, call.id) { mapOf("tool" to call.name, "by" to by, "args" to call.argumentsJson) }
        fun over(fields: Map<String, Any?>) {
            val after = desk()
            if (after != before) journal.note(Noted.DESK, errand.id, errand.request, call.id) { mapOf("tool" to call.name, "before" to before, "after" to after) }
            journal.note(Noted.RESULT, errand.id, errand.request, call.id) { mapOf("tool" to call.name, "took_ms" to clock.nowMillis() - started) + fields }
        }
        return try {
            work().also { over(mapOf("status" to it.result.status, "stage" to it.blockedAt, "unanswered" to it.unanswered.takeIf { u -> u }, "on_phone" to it.onPhone.takeIf { p -> p }, "result" to it.result)) }
        } catch (e: CancellationException) {
            over(mapOf("status" to ResultStatus.CANCELLED, "message" to e.message, "committed" to errand.committed[call.id]?.second))
            throw e
        }
    }

    /** The windows as the model is told of them; null when they can't be told now. */
    private fun desk() = runCatching { dashboard?.context() }.getOrNull()

    fun shownApps(): Set<String> =
        dashboard?.editor?.live?.layout?.panes?.mapNotNull { (it.content as? PaneContent.App)?.packageName }?.toSet().orEmpty()

    /** Runs [call] and, where nothing may play, checks that nothing began to. */
    private suspend fun quietly(errand: Errand, by: Asker, call: ToolCallRequest): ToolExecution {
        val quiet = errand.quiet ?: return attempt(errand, by, call)
        quiet.before(shownApps())
        val execution = attempt(errand, by, call)
        val tool = execution.definition ?: return execution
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

    private suspend fun attempt(errand: Errand, by: Asker, request: ToolCallRequest): ToolExecution {
        metrics.count(Counter.TOOL_CALLS)
        val call = Call(errand, by, request)
        val tool = call.tool ?: return call.ended(
            ResultStatus.ERROR, "That isn't something I can do. Nothing was done.",
            facts = mapOf("unknown_tool" to JsonPrimitive(request.name)),
        )
        val raw = call.arguments
        if (raw == null) {
            metrics.count(Counter.MALFORMED_TOOL_CALLS)
            return call.ended(ResultStatus.ERROR, "I couldn't read that request. Nothing was done.")
        }
        problem(tool, raw)?.let {
            metrics.count(Counter.MALFORMED_TOOL_CALLS)
            return call.ended(
                ResultStatus.ERROR, "I couldn't use that request. Nothing was done.", facts = mapOf("problem" to JsonPrimitive(it)),
            )
        }
        val resolved = LinkedHashMap<String, Resolved>()
        unresolved(call, tool, raw, resolved)?.let { return it }
        val chosen = ToolArgs(raw, resolved)
        val key = tool.name + AssistantJson.encodeToString(JsonElement.serializer(), canonical(raw))
        if (tool.sensitivity != Sensitivity.READ && !tool.repeatable && key in errand.done) {
            metrics.count(Counter.DUPLICATES_SUPPRESSED)
            return call.ended(ResultStatus.DUPLICATE, "That was already done, so I didn't repeat it.")
        }
        if (key in errand.unsure) {
            metrics.count(Counter.DUPLICATES_SUPPRESSED)
            return call.ended(ResultStatus.REJECTED, "I can't tell whether that worked the first time, so I didn't repeat it.")
        }
        errand.refused[key]?.let {
            metrics.count(Counter.DUPLICATES_SUPPRESSED)
            return call.ended(it.status, it.reason, blockedAt = it.stage, unanswered = it.unanswered)
        }
        if (gate.availability(tool) is Availability.Available) prepared(call, tool, chosen)?.let { early ->
            record(errand.selection, early)
            return ToolExecution(call.callId, tool.name, raw, early, definition = tool, onPhone = onPhone.keeps(tool))
        }
        val (args, stopped) = asked(call, tool, chosen, key)
        if (stopped != null) return stopped
        if (!errand.isCurrent()) throw CancellationException("task replaced before execution")
        val result = execute(call, tool, args, key)
        result.playback?.playerUndo = call.playerUndo
        if (tool.sensitivity != Sensitivity.READ) {
            if (result.status.succeeded) errand.done += key
            val took = result.status == ResultStatus.OK || result.status == ResultStatus.PARTIAL
            if (took && tool.changed(result) && call.callId !in errand.committed) changed(errand, result)
        }
        // The tool asked by itself.
        if (result.status == ResultStatus.DECLINED && tool.capability != ToolCapability.APP_CONTROL) {
            errand.refused[key] = GateVerdict.Blocked(GateStage.CONFIRMATION, result.status, result.message)
        }
        record(errand.selection, result)
        return ToolExecution(call.callId, tool.name, args.raw, result, definition = tool, onPhone = onPhone.keeps(tool))
    }

    /** Required parameters present, types and allowed values respected. Null when fine. */
    private fun problem(tool: Tool, args: JsonObject): String? {
        for (p in tool.params) {
            val v = args[p.name]
            if (v == null || v is JsonNull) {
                if (p.required) return "Missing '${p.name}'."
                continue
            }
            if (p.type == ParamType.STRINGS) {
                if (v is JsonArray && v.all { (it as? JsonPrimitive)?.isString == true } || (v as? JsonPrimitive)?.isString == true) continue
                return "'${p.name}' must be a list of texts."
            }
            val prim =
                v as? JsonPrimitive ?: return "'${p.name}' must be a ${p.type.schema}."
            val ok = when (p.type) {
                ParamType.STRING, ParamType.STRINGS -> true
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

    /** Puts what the call's references mean into [resolved]. Returns the end of the call when one can't be told. */
    private fun unresolved(call: Call, tool: Tool, raw: JsonObject, resolved: MutableMap<String, Resolved>): ToolExecution? {
        val errand = call.errand
        var anchor: PaneId? = null
        for (p in tool.params) {
            if (p.ref == RefKind.NONE) continue
            val text = (raw[p.name] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: continue
            if (p.orName && !errand.resolver.pointsAtItem(text, p.only)) continue
            // What leaving the app out means, and not the one app with "all" in its name.
            if (p.ref == RefKind.APP && !p.required && text.trim().lowercase() in EVERY_APP) continue
            when (val r = (if (p.ref == RefKind.ITEM) errand.read(text) else null) ?: errand.resolver.resolve(p.ref, text, anchor)) {
                is Resolution.Ok -> {
                    val value = r.value
                    resolved[p.name] = value
                    if (value is Resolved.Pane) anchor = value.pane
                    if (value is Resolved.Item) {
                        errand.selection.select(Selection.Item(value.set.resultId, value.item.id), SelectedBy.VOICE)
                    }
                }

                is Resolution.NeedsClarification -> return call.ended(
                    ResultStatus.NEEDS_CLARIFICATION, r.question, r.candidates, r.stale, outsideWords = r.outsideWords,
                )

                is Resolution.Invalid -> return call.ended(ResultStatus.REJECTED, r.reason, outsideWords = r.outsideWords)
            }
        }
        return null
    }

    /**
     * Asks the gate, and through it the person. Returns what the call runs with, a message's text as the person last saw it, and
     * the end of the call when it may not run.
     */
    private suspend fun asked(call: Call, tool: Tool, args: ToolArgs, key: String): Pair<ToolArgs, ToolExecution?> {
        val errand = call.errand
        val assessment = tool.assess(args, call)
        val out = tool.wordsOut
        val leaving = out?.of(args).orEmpty()
        val question = out?.let { call.given?.question(it, leaving, errand.agreed) }
        // Any check may ask the person something: to allow an app, or to confirm.
        val verdict = errand.answering { gate.check(tool, assessment.asking(question).guarded(call), errand.id, call.userText.ifEmpty { null }) }
        journal.note(Noted.GATE, errand.id, errand.request, call.callId) {
            val no = verdict as? GateVerdict.Blocked
            mapOf(
                "tool" to tool.name, "status" to (no?.status ?: "pass"), "stage" to no?.stage, "reason" to no?.reason, "app" to assessment.app,
                "kind" to assessment.consequence?.kind, "strangers" to call.read.ifEmpty { null },
            )
        }
        when (verdict) {
            is GateVerdict.Blocked -> {
                // Inside an app the same words can mean another step on another screen.
                if (verdict.stage == GateStage.CONFIRMATION && tool.capability != ToolCapability.APP_CONTROL) errand.refused[key] = verdict
                return args to call.ended(verdict.status, verdict.reason, blockedAt = verdict.stage, unanswered = verdict.unanswered)
            }

            is GateVerdict.Pass -> {
                call.playerUndo = verdict.playerUndo
                val final = verdict.text?.let { args.with(assessment.consequence!!.draft!!.param, it) } ?: args
                if (question != null) errand.agreed += Provenance.telling(out.of(final).orEmpty())
                return final to null
            }
        }
    }

    /** With [question] too: by itself, or as part of what the call asks anyway. */
    private fun Assessment.asking(question: Consequence?): Assessment = when {
        question == null -> this
        else -> copy(consequence = consequence?.let { it.copy(also = it.also + question.kind) } ?: question)
    }

    /** The end of the call that the tool found before anybody was asked anything. */
    private suspend fun prepared(call: Call, tool: Tool, args: ToolArgs): ToolResult? {
        var early: ToolResult? = null
        val done = try {
            call.errand.withinWorkingTime(limits.toolTimeoutMs) { early = tool.prepare(args, call) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            journal.failed(tool.name, e, call.errand.id, call.callId)
            return call.plain(ResultStatus.ERROR, "That didn't work. Nothing was done.")
        }
        return if (done == null) call.plain(ResultStatus.ERROR, "That took too long. Nothing was done.") else early
    }

    private fun Assessment.guarded(call: Call): Assessment = copy(consequence = consequence?.guarded(call))

    /** Somebody else may be behind the call. What they could want then takes the person's own words, or their yes. */
    private fun Consequence.guarded(call: Call): Consequence =
        if (askedFor || call.read.isEmpty() || !kind.takesTheirWish) this else copy(always = true)

    private suspend fun execute(call: Call, tool: Tool, args: ToolArgs, key: String): ToolResult {
        val errand = call.errand
        val startedAt = clock.nowMillis()

        // A tool that finishes after its task ended (it ignored cancellation) has its result dropped and counted here.
        suspend fun run(): ToolResult = tool.execute(args, call).also {
            if (!errand.isCurrent()) {
                metrics.count(Counter.LATE_TOOL_RESULTS_DROPPED)
                throw CancellationException("tool result arrived after the task ended")
            }
        }

        if (tool.sensitivity != Sensitivity.READ) errand.acted = true
        val result = try {
            errand.withinWorkingTime(tool.mostMs ?: limits.toolTimeoutMs) { run() }
                ?: outOfTime(call, tool, key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            journal.failed(tool.name, e, errand.id, call.callId)
            call.plain(ResultStatus.ERROR, "That didn't work. Nothing more was done.")
        }
        if (!errand.isCurrent()) throw CancellationException("the task ended while the tool ran")
        measure(tool, result, clock.nowMillis() - startedAt)
        return result
    }

    /** Its time is up, and it may have worked all the same. So it isn't tried again, and what it had said to be in effect is told. */
    private fun outOfTime(call: Call, tool: Tool, key: String): ToolResult {
        val (_, message, facts) = call.errand.committed[call.callId] ?: run {
            // A repeatable one is a step that looks again before it goes on.
            if (tool.sensitivity != Sensitivity.READ && !tool.repeatable) call.errand.unsure += key
            return call.plain(ResultStatus.ERROR, "That took too long. Nothing more will be done.")
        }
        call.errand.done += key
        return call.plain(ResultStatus.PARTIAL, "$message It took too long to see how it turned out.", facts = facts, outsideWords = true)
    }

    private fun measure(tool: Tool, result: ToolResult, elapsedMs: Long) {
        metrics.record(Histogram.TOOL_LATENCY_MS, elapsedMs)
        if (tool.capability in SEARCHES) metrics.record(Histogram.SEARCH_LATENCY_MS, elapsedMs)
        if (tool.sensitivity == Sensitivity.READ || result.status == ResultStatus.DECLINED) return
        metrics.count(
            when {
                result.status.succeeded -> Counter.ACTION_SUCCESS
                result.status == ResultStatus.PARTIAL -> Counter.ACTION_PARTIAL
                result.status == ResultStatus.UNSUPPORTED -> Counter.ACTION_UNSUPPORTED
                else -> Counter.ACTION_FAILURE
            },
        )
    }

    private fun changed(errand: Errand, result: ToolResult) =
        registry.all.filterIsInstance<ChangeAware>().forEach { it.onChanged(errand.id, result) }

    private fun record(selection: SelectionContext, result: ToolResult) {
        val set = selection.record(result)
        val pick = result.select ?: return
        if (set?.item(pick) != null) selection.select(Selection.Item(set.resultId, pick), SelectedBy.TOOL)
    }

    /** One call of [errand], as the tool sees it. */
    private inner class Call(val errand: Errand, val by: Asker, private val request: ToolCallRequest) : ToolContext {
        val tool: Tool? = registry[request.name]
        var playerUndo: ((String) -> Boolean)? = null

        /** Null when they are no JSON object. */
        val arguments: JsonObject? = runCatching {
            AssistantJson.parseToJsonElement(request.argumentsJson.ifBlank { "{}" }) as? JsonObject
        }.getOrNull()

        /** Only a model has read anything that could be behind the call. */
        val given: Provenance? get() = if (by == Asker.TURN) errand.given?.value else null

        override val callId: String = request.id
        override val requestId: String = errand.requestId(request.id)
        override val nowMs: Long get() = clock.nowMillis()
        override val userText: String get() = errand.words
        override val exchange: Exchange get() = Exchange(listOf(errand.words) + errand.before)

        override suspend fun mayCarry(doing: String, words: String): Boolean {
            val question = given?.question(WordsOut(doing), words, errand.agreed) ?: return true
            return confirm(question).also { if (it) errand.agreed += Provenance.telling(words) }
        }

        override val chosenIn: Long? get() = if (by == Asker.TURN) errand.id else null
        override val read: Set<OutsideText> get() = given?.strangers.orEmpty()
        override val selection: SelectionView get() = errand.selection
        override val permissions: PermissionView get() = this@ToolRunner.permissions
        override val tools: Collection<Tool> get() = registry.all

        override fun newResultId(): String = "res-${++results}"

        override fun isCurrent(): Boolean = errand.isCurrent()

        override suspend fun confirm(consequence: Consequence): Boolean =
            errand.answering { gate.confirm(request.name, consequence.guarded(this), errand.id) }

        override suspend fun <T> whileAsked(ask: suspend () -> T): T = errand.answering(ask)

        override fun committed(message: String, facts: Map<String, JsonElement>) {
            // In effect whatever becomes of the task, so that "undo that" covers it too.
            changed(errand, plain(ResultStatus.OK, message, facts = facts))
            if (errand.isCurrent()) errand.committed[callId] = Triple(request.name, message, facts)
        }

        fun plain(
            status: ResultStatus,
            message: String,
            candidates: List<Candidate> = emptyList(),
            stale: Boolean = false,
            facts: Map<String, JsonElement> = emptyMap(),
            outsideWords: Boolean = false,
        ): ToolResult = ToolResult(
            newResultId(), request.name, status, message, nowMs, verified = status != ResultStatus.ERROR,
            facts = buildMap {
                putAll(facts)
                if (stale) put("stale", JsonPrimitive(true))
            },
            clarification = candidates,
            outsideWords = outsideWords,
        )

        /** The call ends here, before the tool ran. */
        fun ended(
            status: ResultStatus,
            message: String,
            candidates: List<Candidate> = emptyList(),
            stale: Boolean = false,
            facts: Map<String, JsonElement> = emptyMap(),
            outsideWords: Boolean = false,
            blockedAt: GateStage? = null,
            unanswered: Boolean = false,
        ) = ToolExecution(
            callId, request.name, arguments.takeIf { tool != null }, plain(status, message, candidates, stale, facts, outsideWords), blockedAt, tool,
            unanswered,
            // It says nothing of what the tool holds, but it can offer something that another one found.
            onPhone = candidates.any { c -> errand.selection.findItem(c.ref)?.let { onPhone.keeps(registry[it.first.tool]) } == true },
        )
    }

    private companion object {
        val SEARCHES = setOf(ToolCapability.WEB_SEARCH, ToolCapability.MEDIA_CATALOG)
        val EVERY_APP = setOf("all", "all apps", "every app", "everyone", "everything")
    }
}
