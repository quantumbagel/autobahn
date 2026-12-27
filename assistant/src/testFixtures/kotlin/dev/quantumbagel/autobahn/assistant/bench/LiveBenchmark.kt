// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import kotlinx.coroutines.CoroutineScope
import java.net.URI
import java.util.Locale

/**
 * What the environment asks a live run to do. Nothing has a default that could reach a network: without all three of
 * [ENDPOINT], [MODEL] and [KEY] there is no run. The key goes into the request header and nowhere else; what is printed or
 * written goes through [withoutKey].
 */
class LiveBenchConfig private constructor(
    private val endpoint: String,
    val model: String,
    private val key: String,
    val runs: Int,
) {
    /** The server only: a path or a query can carry an account. */
    val host: String = URI(endpoint).let { if (it.port == -1) it.host else "${it.host}:${it.port}" }

    fun provider(http: HttpPort): ModelProvider = ChatCompletionsProvider(http, ChatCompletionsConfig(endpoint, model, { key }))

    fun withoutKey(text: String): String = text.replace(key, "[key]")

    override fun toString(): String = "LiveBenchConfig(host=$host, model=$model, runs=$runs, key=<redacted>)"

    companion object {
        const val ENDPOINT: String = "AUTOBAHN_BENCH_ENDPOINT"
        const val MODEL: String = "AUTOBAHN_BENCH_MODEL"
        const val KEY: String = "AUTOBAHN_BENCH_KEY"
        const val RUNS: String = "AUTOBAHN_BENCH_RUNS"
        const val DEFAULT_RUNS: Int = 3
        const val MOST_RUNS: Int = 20

        /** The configuration, or the sentence that says what is missing. Never repeats a value that was given. */
        fun from(env: Map<String, String>): Result<LiveBenchConfig> = runCatching {
            val missing = listOf(ENDPOINT, MODEL, KEY).filter { env[it].isNullOrBlank() }
            require(missing.isEmpty()) { "Not run. Set ${missing.joinToString(", ")} to run the combined tasks against a live model." }
            val runs = env[RUNS]?.takeIf { it.isNotBlank() }?.let { it.trim().toIntOrNull() ?: 0 } ?: DEFAULT_RUNS
            require(runs in 1..MOST_RUNS) { "Not run. $RUNS must be a number from 1 to $MOST_RUNS." }
            val config = LiveBenchConfig(env.getValue(ENDPOINT).trim(), env.getValue(MODEL).trim(), env.getValue(KEY).trim(), runs)
            // The adapter's own rule: https, or http on this machine.
            requireNotNull(runCatching { ChatCompletionsConfig(config.endpoint, config.model, { config.key }) }.getOrNull()) {
                "Not run. $ENDPOINT must be an https address, or http on this machine."
            }
            config
        }.recoverCatching { e ->
            throw if (e is IllegalArgumentException && e.message.orEmpty().startsWith("Not run.")) e
            else IllegalArgumentException("Not run. $ENDPOINT is not a usable address.")
        }
    }
}

/** Which of the fixed combined tasks a live model can be scored on, and by what (`bench/live-v1.txt`). */
class LivePlan(val tasks: List<BenchTask>, val skipped: Map<String, String>) {
    companion object {
        fun of(file: BenchFile, notes: String): LivePlan {
            val combined = file.tasks.filter { it.category == "combined" }
            val skipped = LinkedHashMap<String, String>()
            val expects = LinkedHashMap<String, MutableList<String>>()
            notes.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                val (id, verb, rest) = line.split(' ', limit = 3).takeIf { it.size == 3 } ?: throw BenchFormatException("cannot read '$line'")
                if (combined.none { it.id == id }) throw BenchFormatException("$id is not a combined task")
                when (verb) {
                    "skip" -> skipped[id] = rest
                    "expect" -> expects.getOrPut(id) { ArrayList() } += rest
                    else -> throw BenchFormatException("unknown word '$verb' for $id")
                }
            }
            return LivePlan(
                combined.filter { it.id !in skipped }.map { task ->
                    val own = expects[task.id] ?: return@map task
                    task.copy(lines = task.lines.filter { it.verb != "expect" } + own.map { BenchLine(0, "expect", it) })
                },
                skipped,
            )
        }
    }
}

/** One run of one task: whether every expectation held, how long the person would have waited, and what it took. */
class LiveRun(val passed: Boolean, val failures: List<String>, val millis: Long, val requests: Int, val providerFailures: List<FailureKind>)

class LiveScore(val task: BenchTask, val runs: List<LiveRun>) {
    val passed: Int get() = runs.count { it.passed }
}

/**
 * Runs the fixed combined tasks [LiveBenchConfig.runs] times each against a live model, over the same rig, fakes and
 * expectations as the scripted benchmark. Only the model is real: a pass says that it chose the right steps from the
 * person's words and Autobahn's tools, nothing about real apps, speech or a car.
 */
class LiveBenchmark(
    private val corpus: RigCorpus,
    private val timelines: Map<String, Timeline>,
    private val now: () -> Long,
    private val scope: CoroutineScope,
    private val provider: (BenchTask) -> ModelProvider,
    private val progress: (String) -> Unit = {},
) {
    /** Counts what the task asks of the model, and notes a request that failed: Autobahn may then act without it. */
    private class Counted(private val inner: ModelProvider) : ModelProvider {
        var requests = 0
        val failures = ArrayList<FailureKind>()
        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            requests++
            inner.respond(request) { event ->
                if (event is ModelEvent.Failure) failures += event.kind
                sink.emit(event)
            }
        }
    }

    suspend fun run(plan: LivePlan, runs: Int): List<LiveScore> {
        val results = plan.tasks.associateWith { ArrayList<LiveRun>() }
        // Round by round, so that a slow hour at the provider does not fall on one task.
        repeat(runs) { round ->
            for (task in plan.tasks) {
                val model = Counted(provider(task))
                val runner = BenchmarkRunner(corpus, timelines, now, scope, settle = {}, provider = { model })
                val started = now()
                val result = runner.runTask(task)
                val answered = model.failures.isEmpty()
                val failures = if (answered) result.failures else result.failures + "the model did not answer: ${model.failures.joinToString()}"
                results.getValue(task) += LiveRun(result.passed && answered, failures, now() - started, model.requests, model.failures)
                progress("run ${round + 1}/$runs ${task.id}: ${if (result.passed && answered) "passed" else "failed"}")
            }
        }
        return results.map { (task, r) -> LiveScore(task, r) }
    }
}

/** The scorecard, as Markdown. Holds the task's own words and expectations, and no text of the model. */
object LiveScorecard {
    fun text(host: String, model: String, date: String, list: BenchFile, plan: LivePlan, scores: List<LiveScore>): String = buildString {
        val scored = scores.filter { it.task.supported }
        val runs = scored.sumOf { it.runs.size }
        val times = scores.flatMap { it.runs }.map { it.millis }.sorted()
        appendLine("# Live benchmark")
        appendLine()
        appendLine("- Date: $date")
        appendLine("- Model: `$model` at `$host`")
        appendLine("- Tasks: the combined tasks of ${list.name}, version ${list.version}, ${scores.maxOfOrNull { it.runs.size } ?: 0} runs each")
        appendLine("- Passed: ${scored.sumOf { it.passed }} of $runs runs (${percent(scored.sumOf { it.passed }, runs)})")
        appendLine("- Always passed: ${scored.count { it.passed == it.runs.size }} of ${scored.size} tasks. Never: ${scored.count { it.passed == 0 }}")
        appendLine("- Time per task: median ${seconds(times.at(0.5))}, 9 of 10 within ${seconds(times.at(0.9))}")
        appendLine("- Requests to the model: ${scores.sumOf { s -> s.runs.sumOf { it.requests } }}")
        appendLine()
        appendLine("Only the model is real. The apps, searches, music and dashboard are Autobahn's test doubles, so this measures whether")
        appendLine("the model picks the right steps, not speech, real apps or a car. Do not compare it with the scripted benchmark.")
        appendLine()
        appendLine("| Task | Passed | Median time | Requests | What the person says first |")
        appendLine("| --- | --- | --- | --- | --- |")
        for (s in scored) appendLine(row(s))
        val unsupported = scores.filter { !it.task.supported }
        if (unsupported.isNotEmpty()) {
            appendLine()
            appendLine("Not possible on stock Android, and not scored. Passed means it was said honestly:")
            appendLine()
            appendLine("| Task | Honest | Median time | Requests | What the person says first |")
            appendLine("| --- | --- | --- | --- | --- |")
            for (s in unsupported) appendLine(row(s))
        }
        val failed = scores.filter { it.passed < it.runs.size }
        if (failed.isNotEmpty()) {
            appendLine()
            appendLine("## What was missing")
            appendLine()
            for (s in failed) {
                val counts = s.runs.flatMap { it.failures }.groupingBy { expectation(it) }.eachCount()
                appendLine("- ${s.task.id}: ${counts.entries.joinToString("; ") { "${it.key} (${it.value}x)" }}")
            }
        }
        if (plan.skipped.isNotEmpty()) {
            appendLine()
            appendLine("## Not run with a live model")
            appendLine()
            plan.skipped.forEach { (id, why) -> appendLine("- $id: $why") }
        }
    }

    private fun row(s: LiveScore): String {
        val times = s.runs.map { it.millis }.sorted()
        val requests = s.runs.map { it.requests }.sorted()
        val words = s.task.lines.firstOrNull { it.verb == "user" || it.verb == "type" }?.rest.orEmpty().replace("|", "/")
        return "| ${s.task.id} | ${s.passed}/${s.runs.size} | ${seconds(times.at(0.5))} | ${requests.at(0.5)} | $words |"
    }

    /** What was found instead can quote a tool's result; the expectation alone is the list's own text. */
    private fun expectation(failure: String): String = when {
        failure.startsWith("expected ") -> failure.substringBefore(", found ")
        failure.startsWith("the model did not answer") -> failure
        else -> "the task could not run"
    }

    private fun <T : Comparable<T>> List<T>.at(share: Double): T? = getOrNull(((size - 1) * share).toInt().coerceAtLeast(0))

    private fun seconds(millis: Long?): String = millis?.let { String.format(Locale.ROOT, "%.1f s", it / 1000.0) } ?: "-"

    private fun percent(part: Int, whole: Int): String = if (whole == 0) "-" else "${part * 100 / whole} %"
}
