// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.voice.SameWords
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject

/**
 * One request to the model. What comes back waits in [events] until a turn reads it, and does nothing by itself: so it can be sent before
 * the turn it is for has begun. Null in [events]: the provider returned.
 */
internal class Underway(val request: ModelRequest, private val clock: Clock, private val metrics: AssistantMetrics) : ModelSink {
    val events = Channel<ModelEvent?>(Channel.UNLIMITED)
    val startedAtMs = clock.nowMillis()

    @Volatile
    var firstAtMs: Long? = null
        private set

    /** When the answer was complete, or had failed. */
    @Volatile
    var endedAtMs: Long? = null
        private set

    @Volatile
    var usage: ModelUsage? = null
        private set

    @Volatile
    var failure: FailureKind? = null
        private set

    /** Whether somebody still wants the answer. */
    @Volatile
    var wanted: () -> Boolean = { true }

    @Volatile
    private var thrownAway = false
    lateinit var job: Job

    override fun usage(usage: ModelUsage) {
        if (this.usage == null) metrics.usage(usage)
        this.usage = usage
    }

    override fun emit(event: ModelEvent) {
        if (!wanted()) {
            // What comes after it was thrown away is no surprise.
            if (!thrownAway) metrics.count(Counter.LATE_PROVIDER_EVENTS_DROPPED)
            return
        }
        val now = clock.nowMillis()
        if (firstAtMs == null) firstAtMs = now
        if (event is ModelEvent.Failure) failure = event.kind
        if (event is ModelEvent.Failure || event == ModelEvent.EndOfTurn) endedAtMs = now
        events.trySend(event)
    }

    /** Nothing more of it is wanted: the connection closes. */
    fun end() {
        wanted = { false }
        job.cancel()
    }

    fun throwAway() {
        thrownAway = true
        end()
    }
}

/**
 * The first request of a turn, sent while the person may still go on: [words] stood still for a moment, and the recognizer needs about a
 * second more to be sure. Its answer is used only if the turn would send the same request now ([same]). Otherwise nothing of it is shown,
 * said, kept or done.
 */
internal class EarlyRequest(val words: String) {
    /** Finds out whether the words may go out, and sends them. */
    lateinit var start: Job
    var underway: Underway? = null

    companion object {
        /** For one utterance. After that somebody is thinking aloud, and the wait is the smaller cost. */
        const val MOST = 2

        /** After the service refused because of its limit, it gets no request that may be for nothing. */
        const val REFUSED_MS = 60_000L

        /** Shorter than this it is "open" or "play", and the name comes next. */
        private const val SHORTEST = 6

        /** Nobody's last word. */
        private val GOES_ON = Regex("(?:^|.*[\\s,])(?:and|then|the|a|an|of|my|or|but|um|uh|uhm|er)[\\s.,\u2026]*", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        fun complete(words: String): Boolean = words.trim().length >= SHORTEST && !GOES_ON.matches(words)

        /** But for how the person's words are written, and the minute. */
        fun same(a: ModelRequest, b: ModelRequest): Boolean {
            val said = listOf(a, b).map { (it.messages.lastOrNull() as? ModelMessage.User)?.text ?: return false }
            return SameWords.same(said[0], said[1]) && rest(a) == rest(b)
        }

        private fun rest(r: ModelRequest) = r.copy(
            messages = r.messages.dropLast(1),
            context = JsonObject(r.context.mapValues { (name, value) -> if (name == "now" && value is JsonObject) JsonObject(value - "time") else value }),
        )
    }
}
