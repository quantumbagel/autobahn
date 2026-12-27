// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.provider

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One thing the scripted model does inside a response. */
sealed interface Move {
    data class Say(val text: String) : Move

    /**
     * A tool call. Any string value in [args] of the form `@{tool.path}` is replaced, when the response is produced,
     * by the value at that path in the newest output of `tool` the model has been sent (or `last` for the newest of
     * any tool), so a script can pick by reading a result: `@{places_search.items[1].id}`.
     */
    data class Call(val name: String, val args: JsonObject, val id: String? = null) : Move

    /** A tool call whose arguments are not valid JSON (fault injection). */
    data class RawCall(val name: String, val rawArguments: String) : Move

    /** Never finishes (fault injection); only cancellation ends it. */
    data object Hang : Move

    /** Emits what came before, then the stream ends without an end-of-turn (fault injection). */
    data object Die : Move

    /** Hangs; once cancelled, keeps [events] and the old sink so [ScriptedProvider.releaseLate] can deliver them late. */
    data class LateAfterCancel(val events: List<ModelEvent>) : Move
}

/** One model response: fixed moves, or moves decided by reading the request (what the model was sent). */
sealed interface ScriptStep {
    data class Moves(val moves: List<Move>) : ScriptStep

    class React(val decide: (ScriptView) -> List<Move>) : ScriptStep
}

/** The request as the scripted model reads it: only what a real provider would receive. */
class ScriptView(val request: ModelRequest) {
    val lastUserText: String? get() = request.messages.filterIsInstance<ModelMessage.User>().lastOrNull()?.text

    /** Tool outputs sent since the newest user message, oldest first. */
    val toolOutputsThisTurn: List<ModelMessage.ToolOutput>
        get() = request.messages.takeLastWhile { it !is ModelMessage.User }.filterIsInstance<ModelMessage.ToolOutput>()

    fun lastOutput(tool: String? = null): JsonObject? =
        request.messages.filterIsInstance<ModelMessage.ToolOutput>()
            .lastOrNull { tool == null || tool == "last" || it.name == tool }?.content

    /** `tool.items[0].fields.closes_at` style lookup in the newest output of `tool`. */
    fun path(expression: String): JsonElement? {
        val tool = expression.substringBefore('.').substringBefore('[')
        var node: JsonElement = lastOutput(tool) ?: return null
        val rest = expression.removePrefix(tool)
        for (m in SEGMENT.findAll(rest)) {
            node = when {
                m.groupValues[1].isNotEmpty() -> (node as? JsonObject)?.get(m.groupValues[1]) ?: return null
                else -> (node as? JsonArray)?.getOrNull(m.groupValues[2].toInt()) ?: return null
            }
        }
        return node
    }

    fun substitute(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { substitute(it.value) })
        is JsonArray -> JsonArray(element.map { substitute(it) })
        is JsonPrimitive -> {
            val m = if (element.isString) TEMPLATE.matchEntire(element.content) else null
            if (m == null) element else path(m.groupValues[1]) ?: JsonNull
        }
    }

    private companion object {
        val SEGMENT = Regex("\\.([A-Za-z0-9_]+)|\\[(\\d+)]")
        val TEMPLATE = Regex("@\\{([^}]+)}")
    }
}

/**
 * A deterministic stand-in for a language model. It follows a script of responses, one [ScriptStep] per provider
 * request, and records every request it receives. It supplies only the moves a model would make; every effect still
 * comes from real tool execution, resolution, gating, `:core` and `:vehicle`. When the script runs out it fails
 * loudly rather than inventing a reply.
 */
class ScriptedProvider(steps: List<ScriptStep> = emptyList()) : ModelProvider {
    private val queue = ArrayDeque(steps)
    private val received = ArrayList<ModelRequest>()
    private var callCounter = 0
    private var late: Pair<ModelSink, List<ModelEvent>>? = null

    val requests: List<ModelRequest> get() = received.toList()
    val remainingSteps: Int get() = queue.size

    fun enqueue(vararg steps: ScriptStep): ScriptedProvider = apply { queue.addAll(steps) }

    fun enqueue(steps: List<ScriptStep>): ScriptedProvider = apply { queue.addAll(steps) }

    /** Delivers events held by a [Move.LateAfterCancel] to the sink of the cancelled request. */
    fun releaseLate(): Int {
        val (sink, events) = late ?: return 0
        late = null
        events.forEach(sink::emit)
        return events.size
    }

    override suspend fun respond(request: ModelRequest, sink: ModelSink) {
        received += request
        val step = queue.removeFirstOrNull()
        if (step == null) {
            sink.emit(ModelEvent.Failure(FailureKind.SCRIPT_EXHAUSTED, "the script has no response for this request"))
            return
        }
        val view = ScriptView(request)
        val moves = when (step) {
            is ScriptStep.Moves -> step.moves
            is ScriptStep.React -> step.decide(view)
        }
        for (move in moves) {
            when (move) {
                is Move.Say -> sink.emit(ModelEvent.TextDelta(move.text))
                is Move.Call -> sink.emit(
                    ModelEvent.ToolCall(
                        move.id ?: "call-${++callCounter}",
                        move.name,
                        AssistantJson.encodeToString(JsonElement.serializer(), view.substitute(move.args)),
                    ),
                )

                is Move.RawCall -> sink.emit(ModelEvent.ToolCall("call-${++callCounter}", move.name, move.rawArguments))
                Move.Hang -> awaitCancellation()
                Move.Die -> return
                is Move.LateAfterCancel -> try {
                    awaitCancellation()
                } finally {
                    late = sink to move.events
                }
            }
        }
        sink.emit(ModelEvent.EndOfTurn)
    }

    companion object {
        fun say(text: String): ScriptStep = ScriptStep.Moves(listOf(Move.Say(text)))

        fun call(name: String, args: JsonObject): ScriptStep = ScriptStep.Moves(listOf(Move.Call(name, args)))

        fun calls(vararg calls: Move.Call): ScriptStep = ScriptStep.Moves(calls.toList())

        fun react(decide: (ScriptView) -> List<Move>): ScriptStep = ScriptStep.React(decide)
    }
}
