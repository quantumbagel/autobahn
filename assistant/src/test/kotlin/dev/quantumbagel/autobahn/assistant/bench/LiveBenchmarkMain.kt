// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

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

const val LIVE_NOTES: String = "/bench/live-v1.txt"

/** The JDK's HTTP client, for this runner only. Redirects are off, so a key never follows one. */
internal class JdkHttpPort : HttpPort {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()

    override suspend fun post(request: HttpRequest): HttpResponse = runInterruptible(Dispatchers.IO) {
        val call = java.net.http.HttpRequest.newBuilder(URI(request.url)).timeout(Duration.ofSeconds(60))
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(request.body))
        request.headers.forEach { (name, value) -> call.header(name, value) }
        client.send(call.build(), BodyHandlers.ofString()).let { HttpResponse(it.statusCode(), it.body()) }
    }

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
        val whole = post(request)
        whole.body.lines().forEach { onLine(it) }
        return whole.status
    }
}

/**
 * `./gradlew :assistant:liveBenchmark`, with `AUTOBAHN_BENCH_ENDPOINT`, `AUTOBAHN_BENCH_MODEL` and `AUTOBAHN_BENCH_KEY` in the
 * environment. Sends requests to that service, which can cost money; nothing else in the build ever starts it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun main(args: Array<String>) {
    val config = LiveBenchConfig.from(System.getenv()).getOrElse {
        System.err.println(it.message)
        exitProcess(2)
    }
    val list = BenchmarkFormat.parse(resource(TASK_FILE))
    val plan = LivePlan.of(list, resource(LIVE_NOTES))
    println("Running ${plan.tasks.size} tasks ${config.runs} times with ${config.model} at ${config.host}. This can cost money.")
    // One thread at a time, as the app confines the session and the editor.
    val confined = Dispatchers.Default.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + confined)
    val http = JdkHttpPort()
    val benchmark = LiveBenchmark(corpus(), TIMELINES, System::currentTimeMillis, scope, { config.provider(http) }, ::println)
    val scores = runBlocking { withContext(confined) { benchmark.run(plan, config.runs) } }
    scope.cancel()
    val at = LocalDateTime.now()
    val card = config.withoutKey(
        LiveScorecard.text(config.host, config.model, at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)), list, plan, scores),
    )
    val file = Path.of(args.firstOrNull() ?: "live-benchmark")
        .resolve("scorecard-${at.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))}.md")
    Files.createDirectories(file.parent)
    Files.writeString(file, card)
    println()
    println(card)
    println("Written to $file")
}
