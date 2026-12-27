// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The duplex conversation under load on a real device's clock and threads. Microphone, speaker, provider and tasks are
 * fakes: no audio device, permission, credential or network is used.
 *
 * As in the app, the conversation runs on one serial dispatcher; so do the checks, which therefore see no half-done
 * step. Microphone, provider and task work on background threads. Nothing is concluded from time having passed: what
 * must happen is awaited (at most [LIMIT_MS]), and what must not happen is checked behind a later event that was handled.
 *
 * Metrics are instrumentation status values (`am instrument -r`) named `duplexStress.<test>.<metric>`; times are in ms.
 * Microphone sound comes faster than real time, so `bargeIn` is processing time and not what a person would wait.
 */
@RunWith(AndroidJUnit4::class)
class DuplexStressDeviceTest {
    private enum class Ending { COMPLETE, CANCEL, DROP, STOP }

    @Test
    fun overlappingSpeechTasksAndDropsNeitherReplayNorLeak() = stress("overlap", OVERLAP_REPS) { rep ->
        val ending = Ending.entries[rep % Ending.entries.size]
        val cycle = rep / Ending.entries.size
        begin()
        firstRequest(early = cycle % 2 == 1)
        speakOverReply()
        secondTurn()
        when (ending) {
            Ending.COMPLETE -> completeWhileReplying()
            Ending.CANCEL -> cancelAndReplace()
            Ending.DROP -> dropAndResume(cycle)
            Ending.STOP -> {
                stream(2)
                until("the second reply plays") { heardOf(2) >= 3 }
                assertEquals("the task runs until Stop", 1, active)
            }
        }
        assertEquals("only the first reply was spoken over", listOf("r1"), wires.flatMap { it.interrupted })
        assertEquals("each turn is shown once", spoken, userLines)
        val stops = stops
        finish()
        assertEquals("Stop ends a running task and only that", stops + if (ending == Ending.STOP) 1 else 0, this.stops)
    }

    @Test
    fun stoppingAtAnyMomentLeavesNothingBehind() = stress("stop", STOP_REPS) { rep ->
        burst = true
        live.start()
        // Any moment will do, also before the connection is there: what is checked holds for all of them.
        delay(rep % 20L)
        finish()
        assertTrue("one Stop, at most one task to stop", stops <= 1)
    }

    // ------------------------------------------------------------------ the steps of a conversation

    private suspend fun Rig.begin() {
        val from = now()
        live.start()
        until("the microphone is open") { wires.isNotEmpty() && wire.sound > 0 }
        tally.time("connect", now() - from)
        send(TalkEvent.Resumable("h"))
    }

    private suspend fun Rig.firstRequest(early: Boolean) {
        speak()
        send(TalkEvent.InputStarted("u1"))
        val call = TalkEvent.Call("job", DELEGATE, obj(), "u1")
        val words = TalkEvent.FinalInput("u1", "words 1")
        val from = if (early) {
            send(call)
            settle()
            assertTrue("no task without final words", tasks.isEmpty())
            send(words)
        } else {
            send(words, call)
        }
        until("the task runs") { active == 1 }
        tally.time("taskStart", tasks.single().startedAt - from)
        send(words, TalkEvent.FinalInput("u1", "other words"), call, TalkEvent.Call("twice", DELEGATE, obj(), "u1"))
        tally.count("duplicateEvents", 4)
        settle()
        assertEquals("one task for one request", listOf("job"), tasks.map { it.id })
        assertEquals("with the words of its own turn", "words 1", tasks.single().words)
        assertEquals("not_permitted", answerTo("twice"))
        assertNull("the running call is not answered yet", answerTo("job"))
    }

    private suspend fun Rig.speakOverReply() {
        quiet()
        val stream = stream(1)
        until("the reply plays while the microphone sends") { heardOf(1) >= 3 && overlapped > 0 }
        val from = now()
        loud = true
        until("speech cuts the reply") { cuts == 1 }
        tally.time("bargeIn", cutAt - from)
        val heard = heardOf(1)
        val sent = streamed.get()
        until("the provider went on sending the old reply") { streamed.get() >= sent + 5 }
        stream.cancelAndJoin()
        send(TalkEvent.TurnComplete, pcm(1, 0), pcm(1, heard))
        settle()
        tally.count("stalePackets", streamed.get() - sent + 2)
        assertEquals("nothing more of a silenced reply", heard, heardOf(1))
        assertEquals("nothing plays", 0, playing)
        assertEquals("the task outlives the reply", 1, active)
        assertEquals("nothing was stopped", 0, stops)
    }

    private suspend fun Rig.secondTurn() {
        speak()
        send(
            TalkEvent.InputStarted("u2"), TalkEvent.FinalInput("u2", "words 2"),
            TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "words 1"),
            TalkEvent.Call("stale", DELEGATE, obj(), "u1"), TalkEvent.Call("staleCancel", CANCEL, obj(), "u1"),
        )
        tally.count("staleEvents", 4)
        settle()
        assertEquals("not_permitted", answerTo("stale"))
        assertEquals("not_permitted", answerTo("staleCancel"))
        assertEquals("an old turn starts nothing", 1, tasks.size)
        assertEquals("and stops nothing", 0, stops)
        quiet()
    }

    private suspend fun Rig.completeWhileReplying() {
        stream(2, REPLY_PACKETS)
        until("the second reply plays") { heardOf(2) >= 3 }
        completed(tasks.single())
        until("the provider sent the whole reply") { streamed.get() == REPLY_PACKETS }
        send(TalkEvent.TurnComplete)
        until("the reply is played to its end") { heardOf(2) == REPLY_PACKETS && playing == 0 }
        send(pcm(2, 0), TalkEvent.TurnComplete)
        settle()
        assertEquals("a finished reply is not played again", REPLY_PACKETS, heardOf(2))
        assertEquals(0, stops)
    }

    private suspend fun Rig.cancelAndReplace() {
        val stream = stream(2)
        until("the second reply plays") { heardOf(2) >= 3 }
        val old = tasks.single()
        val from = send(TalkEvent.Call("abort", CANCEL, obj(), "u2"), TalkEvent.Call("job2", DELEGATE, obj(), "u2"))
        until("the old task ended and the new one runs") { old.ended && tasks.size == 2 && active == 1 }
        tally.time("cancel", stoppedAt - from)
        assertEquals(1, stops)
        assertEquals("cancelled", answerTo("job"))
        assertEquals("cancel_requested", answerTo("abort"))
        assertEquals("cancelling a task leaves the reply alone", 1, playing)
        old.gate.complete(now())
        completed(tasks.last())
        assertEquals("the late result changes nothing", "cancelled", answerTo("job"))
        stream.cancelAndJoin()
        send(TalkEvent.TurnComplete)
        until("the reply ends") { playing == 0 }
        tally.count("cancellations", 1)
    }

    private suspend fun Rig.dropAndResume(cycle: Int) {
        val refused = if (cycle % 5 == 4) 1 else 0
        val withheld = cycle % 2 == 0
        val admit = CompletableDeferred<Unit>()
        failures = refused
        if (withheld) hold = admit
        val lost = wire
        val stream = stream(2)
        until("the second reply plays") { heardOf(2) >= 3 }
        val from = now()
        if (cycle % 3 == 0) lost.server.close() else send(TalkEvent.Failed, TalkEvent.Failed)
        until("the drop is noticed") { TalkNotice.LIVE_RECONNECTING in notices }
        assertEquals("the task outlives the connection", 1, active)
        if (withheld) {
            release(tasks.single())
            until("the task ended with nobody to tell") { active == 0 }
            assertTrue(told.isEmpty())
            admit.complete(Unit)
        }
        until("the conversation is resumed") { TalkNotice.LIVE_RESUMED in notices }
        if (!withheld && refused == 0) tally.time("reconnect", now() - from)
        stream.cancelAndJoin()
        assertEquals("one drop, one reconnect", 2 + refused, wires.size)
        assertEquals(listOf(null) + List(1 + refused) { "h" }, handles)
        assertEquals("the microphone stays closed", 0, openMics.get())
        assertEquals(1, captures)

        send(
            TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "words 1"),
            TalkEvent.Call("job", DELEGATE, obj(), "u1"), TalkEvent.Call("again", DELEGATE, obj(), "u1"),
        )
        tally.count("staleEvents", 4)
        settle()
        assertEquals("nothing said before the drop is done again", 1, tasks.size)
        assertEquals("not_permitted", answerTo("again"))
        if (!withheld) release(tasks.single())
        until("the result is told") { told.isNotEmpty() }

        live.press()
        until("the microphone is open again") { wire.sound > 0 }
        speak()
        send(
            TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "words 3"),
            TalkEvent.Call("job", DELEGATE, obj(), "u1"), TalkEvent.Call("job3", DELEGATE, obj(), "u1"),
        )
        until("a new request runs") { active == 1 }
        completed(tasks.last())
        assertEquals("a used call name starts nothing", listOf("job", "job3"), tasks.map { it.id })
        assertEquals("told once", listOf(lateResult(COMPLETED)), told)
        assertNull("and not answered as well", answerTo("job"))
        assertEquals(1, notices.count { it == TalkNotice.LIVE_RECONNECTING })
        assertEquals(1, notices.count { it == TalkNotice.LIVE_RESUMED })
        assertEquals("the person hears of the drop once", 1, failureSounds)
        assertEquals(0, stops)
        tally.count("drops", 1)
        tally.count("failedReconnects", refused)
    }

    /** Lets [task] end in the background and waits for its one answer. */
    private suspend fun Rig.completed(task: Task) {
        release(task)
        until("the result is delivered") { answerTo(task.id) != null }
        tally.time("result", wire.answeredAt.getValue(task.id) - task.gate.await())
        assertEquals("completed", answerTo(task.id))
    }

    /** Stop, then everything that can still arrive: nothing is left running and nothing happens any more. */
    private suspend fun Rig.finish() {
        val from = now()
        live.close()
        assertTrue("a coroutine outlives Stop", withTimeoutOrNull(LIMIT_MS) { parentJob.children.forEach { it.join() } } != null)
        tally.time("stop", now() - from)
        val before = snapshot()
        wires.lastOrNull()?.let {
            send(
                TalkEvent.InputStarted("late"), TalkEvent.FinalInput("late", "late words"),
                TalkEvent.Call("late", DELEGATE, obj(), "late"), pcm(99, 0), TalkEvent.Failed, TalkEvent.Ready,
            )
        }
        tasks.forEach { it.gate.complete(now()) }
        live.press()
        live.close()
        yield()
        assertEquals("something happened after Stop", before, snapshot())
        assertTrue("a coroutine started after Stop", parentJob.children.none())

        assertNull(notice)
        assertNull(problem)
        assertEquals("ended once", 1, endings)
        assertEquals("the audio route is closed once", 1, audioCloses)
        assertEquals("microphones left open", 0, openMics.get())
        assertTrue("two microphones at once", mostMics.get() <= 1)
        assertEquals("replies left playing", 0, playing)
        assertTrue("two replies at once", mostPlaying <= 1)
        assertEquals("tasks left running", 0, active)
        assertTrue("connections left open", wires.all { it.closed })
        assertEquals("sound sent to a closed connection or microphone", 0, wires.sumOf { it.misplaced })
        val answers = wires.flatMap { it.answers }.map { it.first }
        assertEquals("a call was answered twice", answers.size, answers.toSet().size)
        for ((reply, packets) in heard.groupBy({ it.first }, { it.second })) {
            assertEquals("reply $reply has gaps, repeats or disorder", packets.indices.toList(), packets)
        }

        checkNotNull(background.coroutineContext[Job]).cancelAndJoin()
        tally.count("micPackets", wires.sumOf { it.sound })
        tally.count("micPacketsDuringReplies", overlapped)
        tally.count("heardPackets", heard.size)
        tally.count("tasks", tasks.size)
        tally.count("connections", wires.size)
    }

    // ------------------------------------------------------------------ the fakes

    private class Task(val id: String, val words: String, val startedAt: Long) {
        /** Completed with the time at which the work was done. */
        val gate = CompletableDeferred<Long>()
        var ended = false
    }

    private class Wire(private val rig: Rig) : TalkWire {
        val server = Channel<TalkEvent>(Channel.UNLIMITED)
        override val events = server.receiveAsFlow()
        override val duplex = true
        val answers = mutableListOf<Pair<String, String>>()
        val answeredAt = mutableMapOf<String, Long>()
        val interrupted = mutableListOf<String>()
        var sound = 0
        var misplaced = 0
        var closed = false
        private var open = false

        override fun begin(): Boolean {
            open = true
            return !closed
        }

        override fun audio(pcm16: ByteArray): Boolean {
            if (closed || !open) misplaced++
            sound++
            if (rig.playing > 0) rig.overlapped++
            return !closed
        }

        override fun finish(): Boolean {
            open = false
            return !closed
        }

        override fun respond(id: String, name: String, result: JsonObject): Boolean {
            if (closed) return false
            answers += id to result.getValue("status").toString().trim('"')
            answeredAt[id] = now()
            return true
        }

        override fun tell(text: String): Boolean = !closed && rig.told.add(text)
        override fun interrupt(response: String): Boolean = interrupted.add(response)
        override fun close() {
            closed = true
        }
    }

    /** One conversation. Everything not atomic or volatile is touched on [serial] only. */
    private class Rig(serial: CoroutineDispatcher, val tally: Tally, private val random: Random) : LivePcm, LiveActions {
        val parentJob = SupervisorJob()
        val background = CoroutineScope(Dispatchers.Default + SupervisorJob())

        val wires = mutableListOf<Wire>()
        val wire get() = wires.last()
        val handles = mutableListOf<String?>()
        val told = mutableListOf<String>()

        /** How many of the next connections fail. */
        var failures = 0

        /** The next connections are ready only after this. */
        var hold: CompletableDeferred<Unit>? = null

        /** Each connection sends turns, calls and replies on its own. */
        var burst = false
        val streamed = AtomicInteger()
        private var barriers = 0

        @Volatile
        var loud = false
        val openMics = AtomicInteger()
        val mostMics = AtomicInteger()
        var captures = 0
        val heard = mutableListOf<Pair<Int, Int>>()
        var playing = 0
        var mostPlaying = 0
        var overlapped = 0
        var cuts = 0
        var cutAt = 0L
        var failureSounds = 0
        var audioCloses = 0

        override val declarations = emptyList<JsonObject>()
        override val confirming = false
        val tasks = mutableListOf<Task>()
        var active = 0
        var stops = 0
        var stoppedAt = 0L

        var mic = MicState.OFF
        var spoken = 0
        var userLines = 0
        private var lines = 0
        val notices = mutableListOf<TalkNotice>()
        var endings = 0
        var notice: TalkNotice? = null
        var problem: AudioProblem? = null

        val live = LiveConversation(
            CoroutineScope(serial + parentJob), this,
            connect = ::connect, actions = this, allowed = { true }, followUps = false,
            state = { state, _ -> mic = state },
            transcript = { person, _ ->
                lines++
                if (person.isNotEmpty()) userLines++
            },
            ended = { n, p -> endings++; notice = n; problem = p },
            notify = { notices += it },
            duplex = true,
        )

        private fun connect(handle: String?): TalkWire {
            handles += handle
            val made = Wire(this)
            wires += made
            val fails = failures > 0
            if (fails) failures--
            val hold = hold
            val pause = random.nextLong(4)
            val burst = burst
            background.launch {
                delay(pause)
                if (fails) {
                    made.server.trySend(TalkEvent.Failed)
                    return@launch
                }
                hold?.await()
                made.server.trySend(TalkEvent.Ready)
                if (burst) burst(made)
            }
            return made
        }

        private suspend fun burst(to: Wire) = repeat(200) {
            val turn = it / 5
            if (it % 5 == 0) {
                to.server.trySend(TalkEvent.InputStarted("u$turn"))
                to.server.trySend(TalkEvent.Call("job$turn", DELEGATE, obj(), "u$turn"))
                to.server.trySend(TalkEvent.FinalInput("u$turn", "words"))
            }
            to.server.trySend(pcm(turn, it % 5))
            delay(1)
        }

        override suspend fun permission() = MicAnswer.GRANTED

        override fun capture(): Flow<ByteArray> {
            captures++
            return flow {
                val open = openMics.incrementAndGet()
                mostMics.accumulateAndGet(open) { a, b -> maxOf(a, b) }
                try {
                    while (true) {
                        val level: Byte = if (loud) 6 else 0
                        emit(ByteArray(MIC_BYTES) { level })
                        delay(PACE_MS)
                    }
                } finally {
                    openMics.decrementAndGet()
                }
            }.flowOn(Dispatchers.Default).buffer(Channel.RENDEZVOUS)
        }

        override suspend fun play(pcm24: Flow<ByteArray>) {
            playing++
            mostPlaying = maxOf(mostPlaying, playing)
            var whole = false
            try {
                pcm24.collect {
                    val packet = ByteBuffer.wrap(it)
                    heard += packet.short.toInt() to packet.short.toInt()
                    delay(PACE_MS)
                }
                whole = true
            } finally {
                playing--
                if (!whole) {
                    cuts++
                    cutAt = now()
                }
            }
        }

        override fun failed() {
            failureSounds++
        }

        override fun close() {
            audioCloses++
        }

        override suspend fun run(call: TalkEvent.Call, utterance: String): JsonObject {
            val task = Task(call.id, utterance, now())
            tasks += task
            active++
            try {
                withContext(Dispatchers.Default) { task.gate.await() }
                return COMPLETED
            } finally {
                active--
                task.ended = true
            }
        }

        override fun answer(text: String): Boolean = throw AssertionError("nothing heard answers a question")

        override fun stop() {
            stops++
            stoppedAt = now()
        }

        /** Sends from a background thread, in order; returns when it began to. */
        suspend fun send(vararg events: TalkEvent): Long {
            val to = wire
            return withContext(Dispatchers.Default) {
                val from = now()
                events.forEach { to.server.trySend(it) }
                from
            }
        }

        /** Everything sent before was handled, and what that launched has begun: a call of no turn is answered at once. */
        suspend fun settle() {
            val id = "barrier${barriers++}"
            send(TalkEvent.Call(id, DELEGATE, obj(), null))
            until("the events are handled") { answerTo(id) != null }
            assertEquals("not_permitted", answerTo(id))
            yield()
        }

        fun stream(reply: Int, packets: Int = ENDLESS): Job {
            val to = wire
            streamed.set(0)
            return background.launch {
                repeat(packets) {
                    to.server.trySend(pcm(reply, it))
                    streamed.incrementAndGet()
                    delay(PACE_MS)
                }
            }
        }

        fun release(task: Task) {
            val work = random.nextLong(1, 15)
            background.launch {
                delay(work)
                task.gate.complete(now())
            }
        }

        suspend fun speak() {
            loud = true
            until("speech is heard") { mic == MicState.HEARING_SPEECH }
            loud = false
            spoken++
        }

        /** No earlier speech is left in the microphone that could cut the next reply. */
        suspend fun quiet() {
            loud = false
            until("speech is over") { mic == MicState.LISTENING }
        }

        fun heardOf(reply: Int) = heard.count { it.first == reply }

        fun answerTo(id: String): String? = wires.firstNotNullOfOrNull { w -> w.answers.firstOrNull { it.first == id }?.second }

        fun snapshot() = listOf(
            tasks.size, active, stops, heard.size, playing, captures, wires.size, wires.sumOf { it.sound },
            wires.sumOf { it.answers.size }, told.size, lines, notices.size, endings, audioCloses, failureSounds,
        )

        suspend fun until(what: String, condition: () -> Boolean) {
            val met = withTimeoutOrNull(LIMIT_MS) {
                while (!condition()) {
                    if (endings > 0) throw AssertionError("the conversation ended ($notice, $problem) before: $what")
                    delay(1)
                }
            }
            if (met == null) throw AssertionError("not within $LIMIT_MS ms: $what")
        }

        fun abandon() {
            parentJob.cancel()
            background.coroutineContext[Job]?.cancel()
        }
    }

    // ------------------------------------------------------------------ repetitions and numbers

    private class Tally {
        private val times = sortedMapOf<String, MutableList<Long>>()
        private val counts = sortedMapOf<String, Int>()

        fun time(name: String, nanos: Long) {
            times.getOrPut(name) { mutableListOf() } += nanos
        }

        fun count(name: String, by: Int) {
            counts[name] = (counts[name] ?: 0) + by
        }

        fun metrics(): Map<String, String> = buildMap {
            counts.forEach { (name, count) -> put(name, count.toString()) }
            for ((name, all) in times) {
                val sorted = all.sorted()
                put("$name.count", sorted.size.toString())
                put("$name.p50Ms", ms(sorted[(sorted.size - 1) / 2]))
                put("$name.p95Ms", ms(sorted[(sorted.size - 1) * 95 / 100]))
                put("$name.maxMs", ms(sorted.last()))
            }
        }

        private fun ms(nanos: Long) = String.format(Locale.ROOT, "%.2f", nanos / 1e6)
    }

    private fun stress(test: String, reps: Int, scenario: suspend Rig.(Int) -> Unit) {
        val tally = Tally()
        val from = now()
        var passed = 0
        try {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { serial ->
                runBlocking(serial) {
                    withTimeout(BUDGET_MS) {
                        repeat(reps) { rep ->
                            val rig = Rig(serial, tally, Random(rep))
                            try {
                                rig.scenario(rep)
                                passed++
                            } catch (e: Throwable) {
                                throw AssertionError("repetition $rep: ${e.message}", e)
                            } finally {
                                rig.abandon()
                            }
                        }
                    }
                }
            }
        } finally {
            val metrics = tally.metrics() + mapOf(
                "repetitions" to reps.toString(), "passed" to passed.toString(),
                "elapsedMs" to ((now() - from) / 1_000_000).toString(),
            )
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                Bundle().apply { metrics.forEach { (name, value) -> putString("duplexStress.$test.$name", value) } },
            )
        }
    }

    private companion object {
        const val OVERLAP_REPS = 60
        const val STOP_REPS = 40

        /** 40 ms of the 16 kHz microphone, every [PACE_MS]. */
        const val MIC_BYTES = 1_280
        const val PACE_MS = 2L
        const val REPLY_BYTES = 960
        const val REPLY_PACKETS = 20

        /** Stays below what a conversation lets wait, should the device stall. */
        const val ENDLESS = 4_000

        /** Only a failure takes this long. */
        const val LIMIT_MS = 5_000L
        const val BUDGET_MS = 120_000L
        val COMPLETED = obj("status" to "completed")

        fun now() = SystemClock.elapsedRealtimeNanos()

        fun pcm(reply: Int, packet: Int) = TalkEvent.Pcm(
            ByteArray(REPLY_BYTES).also { ByteBuffer.wrap(it).putShort(reply.toShort()).putShort(packet.toShort()) },
            "r$reply",
        )
    }
}
