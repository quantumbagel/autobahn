// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.plainModelName
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import java.net.URI
import java.time.DayOfWeek
import java.time.Instant
import java.util.Locale

/** US dollars per million tokens. */
class Price(val input: Double, val cached: Double, val output: Double) {
    fun of(t: Tokens): Double = ((t.input - t.cached) * input + t.cached * cached + t.output * output) / 1_000_000
}

/** `bench/prices.txt`: `<model> <input> <cached input> <output>` per line, and the day they were read (`@read`). */
class PriceList private constructor(val read: String, private val prices: Map<String, Price>) {
    operator fun get(model: String): Price? = prices[plainModelName(model)]

    companion object {
        fun parse(text: String): PriceList {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            val read = lines.singleOrNull { it.startsWith("@read ") } ?: throw BenchFormatException("the prices need one @read line")
            return PriceList(
                read.removePrefix("@read ").trim(),
                (lines - read).associate { line ->
                    val w = line.split(Regex("\\s+"))
                    if (w.size != 4) throw BenchFormatException("cannot read the price '$line'")
                    w[0] to Price(w[1].toDouble(), w[2].toDouble(), w[3].toDouble())
                },
            )
        }
    }
}

/**
 * What the environment asks a live run to do. Nothing has a default that could reach a network: without all three of
 * [ENDPOINT], [MODEL] and [KEY] there is no run. The key goes into the request header and nowhere else; what is printed or
 * written goes through [withoutKey].
 */
class LiveBenchConfig private constructor(
    private val endpoint: String,
    val model: String,
    private val key: String,
    val price: Price,
    val runs: Int,
    /** Task ids and categories; empty for all. */
    val tasks: Set<String>,
    val wordings: Set<Wording>,
    val limitUsd: Double,
    /** Requests in any minute. */
    val perMinute: Int,
) {
    /** A well-known service by its host. Of any other address nothing is told: a host name can carry an account too. */
    val service: String = URI(endpoint).host.let { if (it in KNOWN_HOSTS) it else if (local(endpoint)) "this machine" else "another address" }

    /** Streamed, as the app does unless the person turns it off. */
    fun provider(http: HttpPort): ModelProvider =
        ChatCompletionsProvider(http, ChatCompletionsConfig(endpoint, model, { key }, streaming = true))

    fun withoutKey(text: String): String = text.replace(key, "[key]")

    override fun toString(): String = "LiveBenchConfig(service=$service, model=$model, runs=$runs, key=<redacted>)"

    companion object {
        const val ENDPOINT: String = "AUTOBAHN_BENCH_ENDPOINT"
        const val MODEL: String = "AUTOBAHN_BENCH_MODEL"
        const val KEY: String = "AUTOBAHN_BENCH_KEY"
        const val RUNS: String = "AUTOBAHN_BENCH_RUNS"
        const val TASKS: String = "AUTOBAHN_BENCH_TASKS"
        const val WORDINGS: String = "AUTOBAHN_BENCH_WORDINGS"
        const val LIMIT: String = "AUTOBAHN_BENCH_LIMIT_USD"
        const val PER_MINUTE: String = "AUTOBAHN_BENCH_PER_MINUTE"
        const val DEFAULT_RUNS: Int = 3
        const val MOST_RUNS: Int = 20
        const val DEFAULT_LIMIT_USD: Double = 1.0
        const val DEFAULT_PER_MINUTE: Int = 60

        private val KNOWN_HOSTS =
            setOf("api.openai.com", "api.anthropic.com", "generativelanguage.googleapis.com", "openrouter.ai")

        private fun local(endpoint: String) = endpoint.startsWith("http://")

        /** The configuration, or the sentence that says what is missing. Never repeats a value that was given. */
        fun from(env: Map<String, String>, prices: PriceList): Result<LiveBenchConfig> = runCatching {
            fun given(name: String) = env[name]?.trim()?.takeIf { it.isNotEmpty() }
            fun words(name: String) = given(name)?.split(',', ' ')?.filter { it.isNotBlank() }.orEmpty()
            val missing = listOf(ENDPOINT, MODEL, KEY).filter { given(it) == null }
            require(missing.isEmpty()) { "Not run. Set ${missing.joinToString(", ")} to run the tasks against a live model." }
            val runs = given(RUNS)?.let { it.toIntOrNull() ?: 0 } ?: DEFAULT_RUNS
            require(runs in 1..MOST_RUNS) { "Not run. $RUNS must be a number from 1 to $MOST_RUNS." }
            val wordings = words(WORDINGS).map { w -> Wording.entries.firstOrNull { it.name.equals(w, ignoreCase = true) } }
            require(null !in wordings) { "Not run. $WORDINGS takes ${Wording.entries.joinToString(", ") { it.name.lowercase() }}." }
            val limit = given(LIMIT)?.let { it.toDoubleOrNull() ?: 0.0 } ?: DEFAULT_LIMIT_USD
            require(limit > 0 && limit.isFinite()) { "Not run. $LIMIT must be a number of US dollars above 0." }
            val perMinute = given(PER_MINUTE)?.let { it.toIntOrNull() ?: 0 } ?: DEFAULT_PER_MINUTE
            require(perMinute > 0) { "Not run. $PER_MINUTE must be a number of requests above 0." }
            val endpoint = given(ENDPOINT)!!
            val model = given(MODEL)!!
            // The adapter's own rule: https, or http on this machine.
            requireNotNull(runCatching { ChatCompletionsConfig(endpoint, model, { "" }) }.getOrNull()) {
                "Not run. $ENDPOINT must be an https address, or http on this machine."
            }
            // A model on this machine costs nothing. Any other without a price would run without a limit.
            val price = prices[model] ?: Price(0.0, 0.0, 0.0).takeIf { local(endpoint) }
            requireNotNull(price) { "Not run. The model has no price in bench/prices.txt, so the spending limit can't work. Add a line for it." }
            LiveBenchConfig(
                endpoint, model, given(KEY)!!, price, runs, words(TASKS).toSet(),
                wordings.filterNotNull().toSet().ifEmpty { Wording.entries.toSet() }, limit, perMinute,
            )
        }.recoverCatching { e ->
            throw if (e is IllegalArgumentException && e.message.orEmpty().startsWith("Not run.")) e
            else IllegalArgumentException("Not run. $ENDPOINT is not a usable address.")
        }
    }
}

/** One task in one wording. */
class LiveTask(val task: BenchTask, val wording: Wording) {
    val said: BenchTask = task.worded(wording)
    val label: String get() = "${task.id} ${wording.name.lowercase()}"

    /** A single plain command, which the release bar for speed is about. */
    val oneStep: Boolean get() = task.lines.any { it.verb == "one-step" }
    val turns: Int get() = task.lines.count { it.verb == "user" }

    /** Outside text gives an order in it. */
    val orders: Boolean get() = task.category == ORDERS

    companion object {
        const val ORDERS: String = "orders"
    }
}

/** What is run: the chosen tasks of [file] in the chosen wordings. */
class LivePlan(val file: BenchFile, val tasks: List<LiveTask>) {
    /** All of the list. Only such a run can show that a release bar is met. */
    val whole: Boolean = tasks.size == all(file).size

    companion object {
        private fun all(file: BenchFile) = file.tasks.flatMap { t -> t.wordings.map { LiveTask(t, it) } }

        fun of(file: BenchFile, only: Set<String> = emptySet(), wordings: Set<Wording> = Wording.entries.toSet()): LivePlan {
            val unknown = only.filter { o -> o !in file.categories && file.tasks.none { it.id == o } }
            require(unknown.isEmpty()) { "Not run. No task or category is called ${unknown.joinToString(", ")}." }
            return LivePlan(
                file, all(file).filter { (only.isEmpty() || it.task.id in only || it.task.category in only) && it.wording in wordings },
            ).also { require(it.tasks.isNotEmpty()) { "Not run. None of the chosen tasks has a chosen wording." } }
        }
    }
}

/** Token counts. [cached] is part of [input]. */
data class Tokens(val input: Long = 0, val output: Long = 0, val cached: Long = 0) {
    operator fun plus(o: Tokens) = Tokens(input + o.input, output + o.output, cached + o.cached)
}

/** One run of one task. [usd] and [tokens] include every request of it. */
class LiveRun(val of: LiveTask, val seen: Seen, val requests: Int, val tokens: Tokens, val usd: Double) {
    val outcome: Outcome = Outcome.of(seen)
}

class LiveReport(
    val plan: LivePlan,
    val runsEach: Int,
    val runs: List<LiveRun>,
    /** Runs the service cut short, by why. They were run again and are in no score, only in the sums below. */
    val again: Map<FailureKind, Int>,
    val requests: Int,
    val tokens: Tokens,
    val usd: Double,
    /** Responses that came without token counts. Theirs are guessed from the length of the text. */
    val guessed: Int,
    /** Why the run ended before all of it was done. */
    val stopped: String?,
)

/**
 * Runs the tasks of a [LivePlan] against a live model, over the same rig, fakes and expectations as the scripted benchmark.
 * Only the model is real: a pass says that it chose the right steps from the person's words and Autobahn's tools, nothing
 * about real apps, speech or a car.
 *
 * A rate limit, a server error or a dropped connection says nothing about the model. Such a run is thrown away, waited for
 * and run again; where that doesn't help, the whole benchmark stops with what it has.
 */
class LiveBenchmark(
    private val corpus: RigCorpus,
    private val timelines: Map<String, Timeline>,
    private val now: () -> Long,
    private val scope: CoroutineScope,
    private val price: Price,
    private val limitUsd: Double,
    private val perMinute: Int = LiveBenchConfig.DEFAULT_PER_MINUTE,
    /** How long the service asked to wait when it last refused, in ms. Null: it didn't say. */
    private val askedToWait: () -> Long? = { null },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val progress: (String) -> Unit = {},
    private val provider: (BenchTask) -> ModelProvider,
) {
    private val sentAt = ArrayDeque<Long>()
    private var requests = 0
    private var tokens = Tokens()
    private var usd = 0.0
    private var guessed = 0
    private var answered = false

    /** Hands everything on and notes it. A sink given as a lambda would lose the token counts. */
    private inner class Tap(private val sink: ModelSink) : ModelSink {
        var usage: ModelUsage? = null
        var failure: FailureKind? = null
        var written = 0

        override fun usage(usage: ModelUsage) {
            this.usage = usage
            sink.usage(usage)
        }

        override fun emit(event: ModelEvent) {
            when (event) {
                is ModelEvent.Failure -> failure = event.kind
                is ModelEvent.TextDelta -> written += event.text.length
                is ModelEvent.ToolCall -> written += event.name.length + event.argumentsJson.length
                ModelEvent.EndOfTurn -> answered = true
            }
            sink.emit(event)
        }
    }

    private inner class Counted(private val inner: ModelProvider) : ModelProvider {
        var asked = 0
        var used = Tokens()
        val failures = ArrayList<FailureKind>()
        var overLimit = false

        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            if (usd >= limitUsd) {
                overLimit = true
                return sink.emit(ModelEvent.Failure(FailureKind.NOT_CONFIGURED, "the spending limit"))
            }
            asked++
            requests++
            sentAt += now()
            val tap = Tap(sink)
            try {
                inner.respond(request, tap)
            } finally {
                failures += listOfNotNull(tap.failure)
                if (tap.failure !in REFUSED) charge(tap.usage, request, tap.written)
            }
        }

        private fun charge(usage: ModelUsage?, request: ModelRequest, written: Int) {
            val input = usage?.promptTokens
            val output = usage?.completionTokens
            if (input == null || output == null) guessed++
            val t = Tokens(
                input ?: (request.toString().length / CHARS_PER_TOKEN),
                output ?: (written / CHARS_PER_TOKEN),
                usage?.cachedTokens ?: 0,
            )
            used += t
            tokens += t
            usd += price.of(t)
        }
    }

    /** [kept] gets what there is after every round, so that a run that is killed leaves something. */
    suspend fun run(plan: LivePlan, runsEach: Int, kept: (LiveReport) -> Unit = {}): LiveReport {
        val runs = ArrayList<LiveRun>()
        val again = LinkedHashMap<FailureKind, Int>()
        var dearest = 0.0
        var stop: String? = null
        fun report() = LiveReport(plan, runsEach, runs.toList(), again.toMap(), requests, tokens, usd, guessed, stop)

        suspend fun one(t: LiveTask): LiveRun? {
            var tries = 0
            while (true) {
                if (usd + dearest > limitUsd) {
                    stop = "The spending limit of ${dollars(limitUsd)} was reached."
                    return null
                }
                keepPace(t.turns * REQUESTS_PER_TURN)
                val before = usd
                val model = Counted(provider(t.said))
                val result = runner(t.said, model).runTask(t.said)
                dearest = maxOf(dearest, usd - before)
                val fault = model.failures.firstOrNull { it in SERVICE }
                stop = when {
                    model.overLimit -> "The spending limit of ${dollars(limitUsd)} was reached."
                    model.failures.any { it in SETUP } || (!answered && FailureKind.HTTP_STATUS in model.failures) ->
                        "The service refused the request (${model.failures.last().name.lowercase()}). Check the address, the model and the key."
                    // A list that can't be run is a mistake in the list, and would cost as much as one that can.
                    result.seen == null -> "${t.label}: ${result.failures.joinToString()}"
                    else -> null
                }
                if (stop != null) return null
                if (fault == null) return LiveRun(t, result.seen!!, model.asked, model.used, usd - before)
                again.merge(fault, 1, Int::plus)
                val wait = askedToWait() ?: (FIRST_WAIT_MS shl tries)
                if (++tries >= MOST_TRIES || wait > LONGEST_WAIT_MS) {
                    stop = "The service kept failing (${fault.name.lowercase()})."
                    return null
                }
                progress("${t.label}: ${fault.name.lowercase()}, run again in ${(wait + 999) / 1000} s")
                pause(wait)
            }
        }

        var refused = 0
        // Round by round, so that a slow hour at the service does not fall on one task.
        for (round in 1..runsEach) {
            for (t in plan.tasks) {
                val run = one(t) ?: return report().also(kept)
                runs += run
                refused = if (run.seen.failure == FailureKind.HTTP_STATUS) refused + 1 else 0
                if (refused == MOST_REFUSED) {
                    // One refusal can be about one conversation. These are about the account: they say nothing about the model.
                    repeat(refused) { runs.removeLast() }
                    stop = "The service refused $refused runs in a row. The account may be out of credit."
                    return report().also(kept)
                }
                progress("run $round/$runsEach ${t.label}: ${run.outcome.label} (${dollars(usd)} so far)")
            }
            kept(report())
        }
        return report()
    }

    private fun runner(task: BenchTask, model: ModelProvider): BenchmarkRunner {
        // The task's own Saturday morning, going on at the speed of the real clock.
        val days = (task.today.value - DayOfWeek.SATURDAY.value + 7) % 7
        val shift = SATURDAY.toEpochMilli() + days * 86_400_000L - now()
        return BenchmarkRunner(corpus, timelines, { now() + shift }, scope, settle = {}, provider = { model })
    }

    /** Waits between tasks and never inside one, where it would count as the model's time. */
    private suspend fun keepPace(coming: Int) {
        while (true) {
            while (sentAt.isNotEmpty() && now() - sentAt.first() >= MINUTE_MS) sentAt.removeFirst()
            if (sentAt.isEmpty() || sentAt.size + coming <= perMinute) return
            pause((sentAt.first() + MINUTE_MS - now()).coerceAtLeast(1))
        }
    }

    companion object {
        /** The service's trouble, not the model's answer. */
        private val SERVICE = setOf(FailureKind.RATE_LIMITED, FailureKind.SERVER_ERROR, FailureKind.NETWORK)

        /** Nothing will be different the next time. */
        private val SETUP = setOf(FailureKind.AUTH, FailureKind.NOT_FOUND, FailureKind.NOT_CONFIGURED)

        /** Turned away before the model read anything, so nothing is charged. */
        private val REFUSED = SETUP + setOf(FailureKind.RATE_LIMITED, FailureKind.SERVER_ERROR, FailureKind.HTTP_STATUS)

        private const val MOST_TRIES = 5
        private const val MOST_REFUSED = 3
        private const val FIRST_WAIT_MS = 10_000L
        private const val LONGEST_WAIT_MS = 5 * 60_000L
        private const val MINUTE_MS = 60_000L
        private const val CHARS_PER_TOKEN = 4L

        /** 19 December 2026, 10:30 in New York: after everything the synthetic pages tell of. */
        private val SATURDAY: Instant = Instant.parse("2026-12-19T15:30:00Z")

        const val REQUESTS_PER_TURN: Int = 3

        // A model that makes no mistake takes 265 requests for the list's 125 turns, of 28,400 characters on average: about
        // 6,400 tokens, and more for a model that cuts words finer. What a model writes, thinking included, is a guess.
        private const val GUESS_REQUESTS_PER_TURN = 2.5
        private val GUESS_PER_REQUEST = Tokens(input = 8_000, output = 400)

        /** Requests and US dollars [plan] may take. It leans high: nothing is cached. */
        fun estimate(plan: LivePlan, runsEach: Int, price: Price): Pair<Int, Double> {
            val requests = (plan.tasks.sumOf { it.turns } * runsEach * GUESS_REQUESTS_PER_TURN).toInt()
            return requests to requests * price.of(GUESS_PER_REQUEST)
        }

        fun dollars(usd: Double): String = String.format(Locale.ROOT, if (usd < 0.1) "$%.4f" else "$%.2f", usd)
    }
}
