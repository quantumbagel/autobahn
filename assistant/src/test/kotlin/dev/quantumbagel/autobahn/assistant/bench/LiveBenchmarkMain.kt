// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.support.TIMELINES
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.resource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.system.exitProcess

const val LIVE_TASK_FILE: String = "/bench/live-v2.tasks"
const val PRICE_FILE: String = "/bench/prices.txt"

/**
 * The JDK's HTTP client, for this runner only. Redirects are off, so a key never follows one. It differs from the app's port
 * in one thing: a streamed request asks for its token counts, which the app leaves out because some servers refuse the field.
 */
internal class JdkHttpPort : HttpPort {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** How long the service asked to wait when it last refused, in its header or in Google's words in the body. */
    var retryAfterMs: Long? = null
        private set

    override suspend fun post(request: HttpRequest): HttpResponse = runInterruptible(Dispatchers.IO) {
        val answer = send(request, request.body)
        HttpResponse(answer.statusCode(), answer.body().use { it.readBytes().toString(Charsets.UTF_8) })
    }

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
        retryAfterMs = null
        val body = AssistantJson.parseToJsonElement(request.body) as JsonObject
        val answer = runInterruptible(Dispatchers.IO) {
            send(request, JsonObject(body + ("stream_options" to obj("include_usage" to true))).toString())
        }
        answer.body().bufferedReader().use { reader ->
            if (answer.statusCode() !in 200..299) {
                val text = runInterruptible(Dispatchers.IO) { reader.readText() }
                retryAfterMs = answer.headers().firstValue("retry-after").orElse(null)?.toDoubleOrNull()?.let { (it * 1000).toLong() }
                    ?: RETRY_DELAY.find(text)?.let { (it.groupValues[1].toDouble() * 1000).toLong() }
                return answer.statusCode()
            }
            while (true) onLine(runInterruptible(Dispatchers.IO) { reader.readLine() } ?: break)
        }
        return answer.statusCode()
    }

    private fun send(request: HttpRequest, body: String): java.net.http.HttpResponse<InputStream> {
        val call = java.net.http.HttpRequest.newBuilder(URI(request.url)).timeout(Duration.ofSeconds(60))
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body))
        request.headers.forEach { (name, value) -> call.header(name, value) }
        return client.send(call.build(), BodyHandlers.ofInputStream())
    }

    private companion object {
        val RETRY_DELAY = Regex("\"retryDelay\"\\s*:\\s*\"([0-9.]+)s\"")
    }
}

/**
 * `./gradlew :assistant:liveBenchmark`, with `AUTOBAHN_BENCH_ENDPOINT`, `AUTOBAHN_BENCH_MODEL` and `AUTOBAHN_BENCH_KEY` in the
 * environment. Sends requests to that service, which can cost money; nothing else in the build ever starts it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun main(args: Array<String>) {
    fun quit(e: Throwable): Nothing {
        System.err.println(e.message)
        exitProcess(2)
    }
    val prices = PriceList.parse(resource(PRICE_FILE))
    val config = LiveBenchConfig.from(System.getenv(), prices).getOrElse(::quit)
    val plan = runCatching {
        LivePlan.of(BenchmarkFormat.parse(resource(LIVE_TASK_FILE)), config.tasks, config.wordings)
    }.getOrElse(::quit)
    val (requests, usd) = LiveBenchmark.estimate(plan, config.runs, config.price)
    println(
        "${plan.tasks.size * config.runs} runs with ${config.model} at ${config.service}: about $requests requests and " +
                "${LiveBenchmark.dollars(usd)}. It stops at ${LiveBenchmark.dollars(config.limitUsd)} (${LiveBenchConfig.LIMIT}).",
    )
    val at = LocalDateTime.now()
    fun time(pattern: String) = at.format(DateTimeFormatter.ofPattern(pattern, Locale.ROOT))
    val name = "scorecard-${time("yyyyMMdd-HHmmss")}-${config.model.replace(Regex("[^A-Za-z0-9.-]+"), "-")}"
    val folder = Files.createDirectories(Path.of(args.firstOrNull() ?: "live-benchmark"))
    fun write(report: LiveReport): String {
        val card = LiveScorecard(config.service, config.model, time("yyyy-MM-dd HH:mm"), prices.read, report)
        Files.writeString(folder.resolve("$name.json"), config.withoutKey(card.json()))
        return config.withoutKey(card.markdown()).also { Files.writeString(folder.resolve("$name.md"), it) }
    }
    // One thread at a time, as the app confines the session and the editor.
    val confined = Dispatchers.Default.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + confined)
    val http = JdkHttpPort()
    val benchmark = LiveBenchmark(
        corpus(), TIMELINES, System::currentTimeMillis, scope, config.price, config.limitUsd, config.perMinute,
        askedToWait = { http.retryAfterMs }, progress = { println(config.withoutKey(it)) },
    ) { config.provider(http) }
    val report = runBlocking { withContext(confined) { benchmark.run(plan, config.runs) { write(it) } } }
    scope.cancel()
    println()
    println(write(report))
    println("Written to ${folder.resolve("$name.md")} and .json")
    if (report.stopped != null) exitProcess(3)
}
