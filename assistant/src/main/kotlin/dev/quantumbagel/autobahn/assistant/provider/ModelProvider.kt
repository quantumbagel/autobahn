// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.provider

import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import kotlinx.serialization.json.JsonObject

/** How the turn came in. Both go through the same session entry point. */
enum class InputMode { SPEECH, TYPED }

enum class Verbosity { BRIEF, NORMAL, DETAILED }

/** Adjustable reply settings. [voice] is a voice name the audio port understands; null is its default. */
data class ReplySettings(val voice: String? = null, val verbosity: Verbosity = Verbosity.NORMAL)

/**
 * An opaque token a provider put on a tool call and requires back, unchanged, with that call in later requests. It is
 * given out only for the endpoint and model it came from, and [toString] never contains it.
 */
class ToolCallSignature internal constructor(
    private val value: String,
    private val endpoint: String,
    private val model: String,
) {
    internal fun valueFor(endpoint: String, model: String): String? =
        value.takeIf { endpoint == this.endpoint && model == this.model }

    override fun toString(): String = "<redacted>"
}

data class ToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val signature: ToolCallSignature? = null,
)

/** The conversation as a provider receives it. */
sealed interface ModelMessage {
    data class User(val text: String, val mode: InputMode) : ModelMessage

    data class Assistant(val text: String, val toolCalls: List<ToolCallRequest> = emptyList()) : ModelMessage

    /**
     * A tool's result after disclosure filtering: only declared fields, outside text inside `data` envelopes. [picture]: what the app's window showed
     * then. Only the newest one of a turn is still there.
     */
    data class ToolOutput(val callId: String, val name: String, val content: JsonObject, val picture: Picture? = null) : ModelMessage
}

/**
 * One request to a model.
 *
 * @param system instructions assembled from the tool registry; contains no outside text.
 * @param context the live screen and the selection as data (never as instructions).
 * @param preferences what the person asked to be remembered, as their wishes; null when there is nothing.
 * @param answerOnly the turn's tools are used up: the model answers from what it has. The tools stay declared, because
 *   the history still names them, but none may be called.
 */
data class ModelRequest(
    val system: String,
    val messages: List<ModelMessage>,
    val tools: List<ToolDeclaration>,
    val settings: ReplySettings,
    val context: JsonObject,
    val answerOnly: Boolean = false,
    val preferences: JsonObject? = null,
)

/**
 * Why a provider request failed, typed so the person is told what to do about it (the UI's sentence and the short
 * spoken line are chosen by kind, never by the detail text).
 */
enum class FailureKind {
    /** HTTP 401/403, or no usable key: the key is wrong, expired or missing. */
    AUTH,

    /** HTTP 404: the endpoint path or the model id does not exist. */
    NOT_FOUND,

    /** HTTP 429 or a rate-limit error object. */
    RATE_LIMITED,

    /** HTTP 5xx or a server error object. */
    SERVER_ERROR,

    /** Any other non-2xx status (400, 413, ...). */
    HTTP_STATUS,

    /** No connection, a refused or dropped connection, a stream that ended before the reply was complete. */
    NETWORK,

    /** A socket read timeout or the session's own per-round or per-turn bound. */
    TIMEOUT,

    /** The body is not the chat-completions shape. */
    MALFORMED_RESPONSE,

    /** The body was larger than the transport accepts. */
    TOO_LARGE,

    /** `finish_reason: length`: the reply was cut off; partial text is kept, no tool call runs. */
    TRUNCATED,

    /** `finish_reason: content_filter`: the provider withheld (part of) the reply; no tool call runs. */
    CONTENT_FILTERED,

    /** An error object in the body that maps to nothing more specific. */
    PROVIDER_ERROR,

    /** The provider reports that it cancelled the request (HTTP 499, `finish_reason: cancelled`). */
    CANCELLED,

    /** No endpoint, model or key, or the endpoint is not allowed: nothing was sent. */
    NOT_CONFIGURED,

    /** An unexpected exception inside Autobahn's provider client; the turn still ends with this outcome. */
    INTERNAL,
    SCRIPT_EXHAUSTED,
}

sealed interface ModelEvent {
    data class TextDelta(val text: String) : ModelEvent

    /** [argumentsJson] is exactly what the model produced; the session parses and validates it. */
    data class ToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val signature: ToolCallSignature? = null,
    ) : ModelEvent

    data object EndOfTurn : ModelEvent

    /** [httpStatus] is the HTTP status when the failure came from one. [detail] never holds a key or a body. */
    data class Failure(val kind: FailureKind, val detail: String, val httpStatus: Int? = null) : ModelEvent
}

/**
 * The token counts a provider reported for one response. Null means it did not say, which is not zero. [cachedTokens]
 * is the part of [promptTokens] read from the provider's cache.
 */
data class ModelUsage(
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val cachedTokens: Long? = null,
) {
    /** Counts that cannot be right (negative, above [MAX_TOKENS], more cached than prompt tokens) become unknown. */
    fun plausible(): ModelUsage {
        val prompt = promptTokens?.takeIf { it in 0..MAX_TOKENS }
        return ModelUsage(
            prompt,
            completionTokens?.takeIf { it in 0..MAX_TOKENS },
            cachedTokens?.takeIf { it in 0..(prompt ?: MAX_TOKENS) },
        )
    }

    companion object {
        /** Far above any real response; it keeps a bad value from drowning the totals. */
        const val MAX_TOKENS = 100_000_000L
    }
}

/** Where a provider delivers events. Events for a task that is no longer current are dropped and counted. */
fun interface ModelSink {
    fun emit(event: ModelEvent)

    /**
     * What the provider reported for this response: at most once, before the event that ends it, and not at all when
     * nothing was reported. It is a measurement, not a [ModelEvent], and never part of the reply.
     */
    fun usage(usage: ModelUsage) {}
}

/**
 * A language model. [respond] delivers one model response for [request] to [sink] (text deltas and/or tool calls,
 * then [ModelEvent.EndOfTurn] or a [ModelEvent.Failure]) and returns. It must be cancellable; anything it emits after
 * cancellation is ignored by the session.
 */
interface ModelProvider {
    suspend fun respond(request: ModelRequest, sink: ModelSink)
}
