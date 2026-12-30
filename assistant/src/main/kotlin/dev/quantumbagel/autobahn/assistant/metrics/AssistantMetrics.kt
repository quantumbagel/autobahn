// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.metrics

import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Counted events. Names only; no event carries text. */
enum class Counter {
    TURNS_SPEECH,
    TURNS_TYPED,
    REPLIES_DIRECT,
    TOOL_CALLS,
    ACTION_SUCCESS,
    ACTION_FAILURE,
    ACTION_PARTIAL,
    ACTION_UNSUPPORTED,
    GATE_BLOCKED,
    CONFIRMATIONS_ASKED,
    CONFIRMATIONS_DECLINED,
    CLARIFICATIONS_ASKED,
    DUPLICATES_SUPPRESSED,
    LATE_PROVIDER_EVENTS_DROPPED,
    LATE_TOOL_RESULTS_DROPPED,

    /** A turn that was queued (a finished utterance, a sent message) when Stop, End or a disconnect came: never run. */
    LATE_TURN_STARTS_DROPPED,
    PROVIDER_FAILURES,
    MALFORMED_TOOL_CALLS,
    TOOL_LOOP_BOUND_REACHED,

    /** The model had to ask for a group of tools that the person's words had not brought. Each costs a request. */
    TOOL_GROUPS_ASKED_FOR,
    APP_ACTION_STEPS,
    APP_ACTION_HANDOVERS,

    /** A step of releasing the microphone or the speaker threw; the release still completed. */
    AUDIO_RELEASE_FAILURES,

    /** Model requests started, whatever became of them. */
    PROVIDER_REQUESTS,
    PROVIDER_RATE_LIMITS,

    /** Of [PROVIDER_REQUESTS], those sent before the person's words were final: all of them, those whose answer was used, and those thrown away. */
    EARLY_REQUESTS,
    EARLY_REQUESTS_USED,
    EARLY_REQUESTS_THROWN_AWAY,

    /** Turns finished without a model request. Speech recognition for such a turn may still have cost something. */
    LOCAL_TURNS,

    /** Requests done by a way through an app that is known, and ways that didn't fit any more. */
    KNOWN_WAYS_TAKEN,
    KNOWN_WAYS_FORGOTTEN,
    WORKFLOW_RUNS,

    /** Calls of one model response that were not run because an earlier one in it did not succeed. */
    GROUPED_CALLS_SKIPPED,

    /** Responses that reported any token count. The rest of [PROVIDER_REQUESTS] have unknown usage, not none. */
    PROVIDER_USAGE_REPORTED,

    /** Sums of reported tokens. Each covers only the responses in its own `_REPORTED` count. */
    PROVIDER_PROMPT_TOKENS,
    PROVIDER_PROMPT_TOKENS_REPORTED,
    PROVIDER_COMPLETION_TOKENS,
    PROVIDER_COMPLETION_TOKENS_REPORTED,

    /** Part of the prompt tokens, not in addition to them. */
    PROVIDER_CACHED_TOKENS,
    PROVIDER_CACHED_TOKENS_REPORTED,
}

/** Why work was cancelled. */
enum class CancelCause {
    STOP,
    END,
    DISCONNECT,
    NEW_INPUT,
    TALK_BARGE_IN,
    PERMISSION_LOST,
    STARTED_MOVING,
    MANUAL_TAKEOVER,
    PANE_REPLACED,
    TIMEOUT,
    BOUND_REACHED,
}

/** Measured durations, in milliseconds of the injected clock. */
enum class Histogram {
    TALK_TO_MIC_MS,
    SPEECH_END_TO_FIRST_REPLY_MS,
    SEARCH_LATENCY_MS,
    TOOL_LATENCY_MS,
    TURN_DURATION_MS,

    /** One model request, from sending it to the end of its response. */
    PROVIDER_ROUND_MS,

    /** From sending a model request to its first event. */
    PROVIDER_FIRST_EVENT_MS,

    /** How long before the words were final a request that was used had been sent: what the person didn't wait. */
    EARLY_HEAD_START_MS,
}

/** Fixed bucket bounds, shared by every histogram. */
object Buckets {
    val UPPER_BOUNDS_MS: List<Long> = listOf(50, 100, 250, 500, 1_000, 2_000, 4_000, 8_000, 15_000, 30_000, 60_000)
}

/** A histogram as numbers: count, sum, min, max, and counts per bucket of [Buckets.UPPER_BOUNDS_MS] plus overflow. */
data class HistogramSnapshot(
    val count: Long,
    val sumMs: Long,
    val minMs: Long,
    val maxMs: Long,
    val buckets: List<Long>
)

/**
 * Everything the module measures. Keys are enums and values are numbers, by type: there is no field that could hold a
 * transcript, a query, a place name or any other text. [toJson] exports exactly that.
 */
data class MetricsSnapshot(
    val counters: Map<Counter, Long>,
    val cancellations: Map<CancelCause, Long>,
    val confirmationsByKind: Map<ConsequenceKind, Long>,
    val histograms: Map<Histogram, HistogramSnapshot>,
) {
    fun counter(c: Counter): Long = counters[c] ?: 0

    fun cancelled(c: CancelCause): Long = cancellations[c] ?: 0

    fun toJson(): JsonObject = JsonObject(
        mapOf(
            "counters" to JsonObject(counters.entries.associate { it.key.name to JsonPrimitive(it.value) }),
            "cancellations" to JsonObject(cancellations.entries.associate { it.key.name to JsonPrimitive(it.value) }),
            "confirmations_by_kind" to JsonObject(confirmationsByKind.entries.associate {
                it.key.name to JsonPrimitive(
                    it.value
                )
            }),
            "histograms" to JsonObject(
                histograms.entries.associate { (k, h) ->
                    k.name to JsonObject(
                        mapOf(
                            "count" to JsonPrimitive(h.count),
                            "sum_ms" to JsonPrimitive(h.sumMs),
                            "min_ms" to JsonPrimitive(h.minMs),
                            "max_ms" to JsonPrimitive(h.maxMs),
                            "buckets" to JsonArray(h.buckets.map { JsonPrimitive(it) }),
                        ),
                    )
                },
            ),
            "bucket_upper_bounds_ms" to JsonArray(Buckets.UPPER_BOUNDS_MS.map { JsonPrimitive(it) }),
        ),
    )
}

/**
 * Counters and histograms. Thread-safe, and of fixed size however long it runs. Not persisted by this module.
 *
 * Everything that counts something here also has something to tell, so [journal] comes with it. The numbers never hold a word of
 * that, and [snapshot] has nothing of it.
 */
class AssistantMetrics(val journal: Journal = Journal()) {
    private class Tally {
        private var count = 0L
        private var sum = 0L
        private var min = Long.MAX_VALUE
        private var max = 0L
        private val buckets = LongArray(Buckets.UPPER_BOUNDS_MS.size + 1)

        fun add(ms: Long) {
            count++
            sum += ms
            min = minOf(min, ms)
            max = maxOf(max, ms)
            val i = Buckets.UPPER_BOUNDS_MS.indexOfFirst { ms <= it }
            buckets[if (i < 0) buckets.lastIndex else i]++
        }

        fun snapshot() = HistogramSnapshot(count, sum, min, max, buckets.toList())
    }

    private val lock = Any()
    private val counters = HashMap<Counter, Long>()
    private val cancellations = HashMap<CancelCause, Long>()
    private val confirmations = HashMap<ConsequenceKind, Long>()
    private val histograms = HashMap<Histogram, Tally>()

    fun count(counter: Counter, n: Long = 1) {
        synchronized(lock) { counters.merge(counter, n, Long::plus) }
        if (counter in ODD) journal.note(Noted.ODD) { mapOf("counter" to counter, "n" to n) }
    }

    fun cancelled(cause: CancelCause) = synchronized(lock) { cancellations.merge(cause, 1, Long::plus) }

    fun confirmationAsked(kind: ConsequenceKind) = synchronized(lock) {
        counters.merge(Counter.CONFIRMATIONS_ASKED, 1, Long::plus)
        confirmations.merge(kind, 1, Long::plus)
    }

    fun record(histogram: Histogram, ms: Long) = synchronized(lock) {
        histograms.getOrPut(histogram) { Tally() }.add(maxOf(0, ms))
    }

    /**
     * Adds what a provider reported for one response. A count it left out adds nothing and is not covered: its counters
     * stay absent from [snapshot] until some response reports it, while a reported zero is there as zero.
     */
    fun usage(usage: ModelUsage) {
        val known = usage.plausible()
        if (known == ModelUsage()) return
        synchronized(lock) {
            count(Counter.PROVIDER_USAGE_REPORTED)
            tokens(known.promptTokens, Counter.PROVIDER_PROMPT_TOKENS, Counter.PROVIDER_PROMPT_TOKENS_REPORTED)
            tokens(known.completionTokens, Counter.PROVIDER_COMPLETION_TOKENS, Counter.PROVIDER_COMPLETION_TOKENS_REPORTED)
            tokens(known.cachedTokens, Counter.PROVIDER_CACHED_TOKENS, Counter.PROVIDER_CACHED_TOKENS_REPORTED)
        }
    }

    private fun tokens(n: Long?, sum: Counter, reported: Counter) {
        if (n == null) return
        count(sum, n)
        count(reported)
    }

    fun snapshot(): MetricsSnapshot = synchronized(lock) {
        MetricsSnapshot(
            counters.toMap(), cancellations.toMap(), confirmations.toMap(),
            histograms.mapValues { (_, tally) -> tally.snapshot() },
        )
    }

    private companion object {
        /** What nothing else in the journal says. */
        val ODD = setOf(
            Counter.DUPLICATES_SUPPRESSED, Counter.LATE_PROVIDER_EVENTS_DROPPED, Counter.LATE_TOOL_RESULTS_DROPPED, Counter.LATE_TURN_STARTS_DROPPED,
            Counter.MALFORMED_TOOL_CALLS, Counter.AUDIO_RELEASE_FAILURES, Counter.GROUPED_CALLS_SKIPPED,
        )
    }
}
