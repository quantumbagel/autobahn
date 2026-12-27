// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import com.sun.net.httpserver.HttpServer
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.support.TIMELINES
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.resource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** The live runner without a live model: its settings, what it scores and what it writes. Nothing leaves this machine. */
class LiveBenchmarkTest {
    private val env = mapOf(
        LiveBenchConfig.ENDPOINT to "https://api.example.test/v1/chat/completions?account=me",
        LiveBenchConfig.MODEL to "some-model",
        LiveBenchConfig.KEY to "not-a-real-credential",
    )
    private val list = BenchmarkFormat.parse(resource(TASK_FILE))
    private val plan = LivePlan.of(list, resource(LIVE_NOTES))

    private fun refused(env: Map<String, String>) = LiveBenchConfig.from(env).exceptionOrNull()!!.message!!

    @Test
    fun withoutAnAddressAModelAndAKeyNothingRuns() {
        for (name in env.keys) assertTrue(name in refused(env - name))
        assertEquals(3, env.keys.count { it in refused(emptyMap()) })
        for (address in listOf("http://api.example.test/v1", "ftp://api.example.test", "not an address")) {
            val why = refused(env + (LiveBenchConfig.ENDPOINT to address))
            assertTrue(why, why.startsWith("Not run."))
            assertFalse(why, address in why)
        }
        for (runs in listOf("0", "21", "many")) assertTrue(LiveBenchConfig.RUNS in refused(env + (LiveBenchConfig.RUNS to runs)))
    }

    @Test
    fun theKeyAndTheAddressBeyondItsHostAreNeverPrinted() {
        val config = LiveBenchConfig.from(env).getOrThrow()
        assertEquals("api.example.test", config.host)
        assertEquals(LiveBenchConfig.DEFAULT_RUNS, config.runs)
        assertFalse("not-a-real-credential" in config.toString())
        assertFalse("account" in config.toString())
        assertEquals("a [key] in a text", config.withoutKey("a not-a-real-credential in a text"))
    }

    @Test
    fun theCombinedTasksAreTheListsOwnWithNamedDifferencesOnly() {
        val combined = list.tasks.filter { it.category == "combined" }
        assertEquals(combined.map { it.id }, (plan.tasks.map { it.id } + plan.skipped.keys).sorted())
        assertEquals(setOf("C19", "C20", "C21", "C22"), plan.skipped.keys)
        val changed = plan.tasks.filter { t -> t != combined.first { it.id == t.id } }.map { it.id }
        assertEquals(listOf("C09", "C12", "C17", "C23"), changed)
        for (t in plan.tasks) {
            val own = combined.first { it.id == t.id }
            assertEquals("${t.id}: the words stay", own.lines.filter { it.verb != "expect" }, t.lines.filter { it.verb != "expect" })
            assertTrue(t.lines.any { it.verb == "expect" })
        }
        val faulty = combined.filter { t -> t.lines.any { it.verb.startsWith("model") && it.rest.substringBefore(' ') in setOf("hang", "die", "raw") } }
        assertEquals("every scripted fault is left out", faulty.map { it.id }.toSet(), plan.skipped.keys)
    }

    /** Stands in for a model that answers after a second: says one sentence, or fails. */
    private class Slow(private val failure: FailureKind? = null) : ModelProvider {
        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            delay(1_000)
            if (failure != null) return sink.emit(ModelEvent.Failure(failure, "synthetic"))
            sink.emit(ModelEvent.TextDelta("PRIVATE WORDS"))
            sink.emit(ModelEvent.EndOfTurn)
        }
    }

    private suspend fun TestScope.scores(tasks: List<String>, runs: Int, model: (BenchTask) -> ModelProvider): List<LiveScore> =
        LiveBenchmark(corpus(), TIMELINES, { 1_000_000L + testScheduler.currentTime }, backgroundScope, model)
            .run(LivePlan(plan.tasks.filter { it.id in tasks }, plan.skipped), runs)

    @Test
    fun everyTaskIsRunSeveralTimesTimedAndScoredByItsOutcome() = runTest {
        // C15 asks for a reading that does not exist; C01 needs steps this model never takes.
        val scores = scores(listOf("C01", "C13", "C15"), runs = 3) { Slow() }
        assertEquals(listOf("C01", "C13", "C15"), scores.map { it.task.id })
        assertTrue(scores.all { it.runs.size == 3 && it.passed == 0 })
        assertEquals("two sentences, a second each", 2_000L, scores[1].runs.first().millis)
        assertEquals(2, scores[1].runs.first().requests)

        val card = LiveScorecard.text("api.example.test", "some-model", "2026-01-02 03:04", list, plan, scores)
        assertTrue(card, "Passed: 0 of 9 runs (0 %)" in card)
        assertTrue(card, "| C13 | 0/3 | 2.0 s | 2 |" in card)
        assertTrue(card, "- C13: expected fullscreen tile:clock (3x)" in card)
        assertTrue(card, "- C19: the model is made to hang" in card)
        assertFalse("what the model said stays out of it", "PRIVATE WORDS" in card)
    }

    @Test
    fun aModelThatCouldNotBeReachedNeverCountsAsAPass() = runTest {
        // Autobahn would do "clock beside Moonfin" by itself then; that is no merit of the model.
        val scores = scores(listOf("C02", "C23"), runs = 1) { Slow(FailureKind.NETWORK) }
        assertTrue(scores.all { it.passed == 0 })
        assertTrue(scores.all { s -> s.runs.single().failures.last().startsWith("the model did not answer: NETWORK") })
    }

    @Test
    fun theUnsupportedTaskIsShownApart() = runTest {
        val card = LiveScorecard.text("h", "m", "d", list, plan, scores(listOf("C04", "C13"), runs = 1) { Slow() })
        assertTrue(card, "Passed: 0 of 1 runs" in card)
        assertTrue(card, card.indexOf("| C04 |") > card.indexOf("Not possible on stock Android"))
    }

    @Test
    fun theClientSendsTheKeyInItsHeaderAndFollowsNoRedirect() {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val seen = ArrayList<String>()
        server.createContext("/") { x ->
            seen += "${x.requestURI.path} ${x.requestHeaders.getFirst("Authorization")} ${x.requestBody.readBytes().decodeToString()}"
            x.responseHeaders.add("Location", "/elsewhere")
            x.sendResponseHeaders(302, -1)
            x.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/chat"
            val answer = runBlocking { JdkHttpPort().post(HttpRequest(url, mapOf("Authorization" to "Bearer k"), "{}")) }
            assertEquals(302, answer.status)
            assertEquals(listOf("/chat Bearer k {}"), seen)
        } finally {
            server.stop(0)
        }
    }
}
