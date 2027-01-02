// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonObject

/** A turn from the person. Speech and typed text are handled identically from here on. */
sealed interface UserInput {
    val text: String
    val mode: InputMode

    /** What comes of it is said aloud. */
    val aloud: Boolean get() = mode == InputMode.SPEECH

    data class Speech(override val text: String) : UserInput {
        override val mode: InputMode get() = InputMode.SPEECH
    }

    /** [aloud]: it was pressed where somebody shouldn't have to read, in the car. */
    data class Typed(override val text: String, override val aloud: Boolean = false) : UserInput {
        override val mode: InputMode get() = InputMode.TYPED
    }

    /** A button of a card. [text] is what it says. */
    data class Pressed(val action: CardAction, override val aloud: Boolean = false) : UserInput {
        override val text: String get() = action.label
        override val mode: InputMode get() = InputMode.TYPED
    }
}

/** How a turn ended. */
enum class TurnStatus {
    /** Answered; every action that ran succeeded (or there were none). */
    COMPLETED,

    /** Some actions succeeded and others did not; [TurnOutcome.report] says which. */
    PARTIAL,

    /** Actions were attempted and none succeeded. */
    NOT_DONE,

    /** A reference was ambiguous or stale; the assistant asked. */
    CLARIFICATION,
    STOPPED,
    ENDED,
    DISCONNECTED,

    /** New input, Talk, or a policy change replaced the task. */
    INTERRUPTED,
    PROVIDER_FAILED,
    TIMED_OUT,

    /** The tool-call loop reached its bound. */
    BOUNDED,
}

/**
 * One tool call and what came of it. [blockedAt] is the gate stage that stopped it, if one did; [unanswered]: for want of an
 * answer. [definition] is the tool itself; null when there is none of that name. [onPhone]: the person keeps on the phone what
 * the result says, so no service may be told it ([OnPhone]).
 */
data class ToolExecution(
    val callId: String,
    val tool: String,
    val arguments: JsonObject?,
    val result: ToolResult,
    val blockedAt: GateStage? = null,
    val definition: Tool? = null,
    val unanswered: Boolean = false,
    val onPhone: Boolean = false,
)

/** Why a turn's provider request failed ([TurnStatus.PROVIDER_FAILED], [TurnStatus.TIMED_OUT]). */
data class TurnFailure(
    val kind: FailureKind,
    val httpStatus: Int? = null,
    /** A rate limit arrived after an action. Repeating the request could repeat or undo it. */
    val changedBeforeFailure: Boolean = false,
)

/** [onPhone]: the names of [candidates] stay on the phone, so an answer to it says which one by its place among them. */
data class Clarification(
    val question: String, val candidates: List<Candidate>, val tool: String, val stale: Boolean, val onPhone: Boolean = false,
) {
    /** The question with what there is to choose from, for somebody who looks at the road: "Which Sam? Sam Rivera or Sam Lee?" */
    internal fun aloud(): String {
        val names = candidates.map { it.label }.distinct()
        // Two of one name are told apart on the screen only.
        if (names.size < 2 || names.size < candidates.size) return question
        val some = names.take(MOST_NAMES)
        val more = names.size - some.size
        val choice = if (more > 0) "${some.joinToString(", ")} or $more more" else "${some.dropLast(1).joinToString(", ")} or ${some.last()}"
        return if (choice.length > LONGEST_CHOICE) question else "$question $choice?"
    }

    private companion object {
        const val MOST_NAMES = 3
        const val LONGEST_CHOICE = 120
    }
}

/**
 * The result of one turn. [reply] is the model's text; [report] is built by code from tool results (one line per
 * call, no outside text), so the UI can show honestly what happened whatever the model said.
 */
data class TurnOutcome(
    val turnId: Long,
    val generation: Long,
    val mode: InputMode,
    val status: TurnStatus,
    val reply: String,
    val report: List<String>,
    val executions: List<ToolExecution>,
    val clarification: Clarification? = null,
    val cancelCause: CancelCause? = null,
    /** Set when the provider request failed (or the turn's time bound ended it): what failed, typed. */
    val failure: TurnFailure? = null,
    /** The cards made for the answer as a whole, and which results' own cards they stand for. */
    val answer: AnswerView? = null,
    /**
     * The request, where the service failed before anything was done about it. So it can be made again as it was. Null where a tool that
     * changes something had begun, because that may have worked, or where the person had said no to a part of it.
     */
    val again: UserInput? = null,
)

/**
 * Bounds of one session, so that a model that goes round in circles ends, and says so.
 *
 * @param maxHistoryMessages messages kept for the provider (oldest whole turns are dropped first).
 * @param maxToolRounds provider round trips per turn (each may carry several tool calls).
 * @param maxToolCallsPerTurn tool calls per turn across all rounds.
 * @param maxAppRounds round trips in which an app is operated. They count here and not in [maxToolRounds], because using
 *   an app takes one per step; the run itself is bounded too (`AppActionBounds`).
 * @param maxAppCallsPerTurn calls that operate an app, counted apart from [maxToolCallsPerTurn] for the same reason.
 *   When any of these is used up the model gets one last request, to answer from what it has and call nothing.
 * @param providerTimeoutMs one provider round, whole: from the request to its end of turn. Longer than the transport's
 *   own read timeout (silence between bytes, `HttpLimits.readTimeoutMs` on Android), so a slow first token is the
 *   transport's typed timeout and a stream that keeps trickling is still bounded here.
 * @param toolTimeoutMs one tool call. Time spent waiting for the person to answer a confirmation is not counted: the
 *   confirmation has its own bound (the port's, 60 s in the app), so a dialog is never cut short by the tool's.
 * @param turnTimeoutMs the whole turn: every round and tool call together, again not counting confirmation waits.
 *   A turn that reaches it ends `TIMED_OUT` with a `TIMEOUT` failure, and anything still running is cancelled.
 * @param appTurnExtraMs what a turn that operated an app gets on top of [turnTimeoutMs].
 */
data class SessionLimits(
    val maxHistoryMessages: Int = 40,
    val maxToolRounds: Int = 12,
    val maxToolCallsPerTurn: Int = 40,
    val maxAppRounds: Int = 24,
    val maxAppCallsPerTurn: Int = 30,
    val providerTimeoutMs: Long = 60_000,
    val toolTimeoutMs: Long = 20_000,
    val turnTimeoutMs: Long = 120_000,
    val appTurnExtraMs: Long = 120_000,
)
