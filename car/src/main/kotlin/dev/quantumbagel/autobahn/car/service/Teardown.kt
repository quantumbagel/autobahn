// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The order a session's parts are released in, whatever ended it (Stop, detach, failure, service destroyed):
 * input first (so no touch reaches a half-torn-down UI), then the microphone and reply audio, then the video pump (it
 * must not touch the codec after it stops), the presentation, the virtual display (it renders into the encoder's
 * surface), the encoder, the wake lock, and last the identity (its key is dropped).
 */
enum class TeardownStep { STARTUP, INPUT, MICROPHONE, REPLY_AUDIO, VIDEO_PUMP, PRESENTATION, VIRTUAL_DISPLAY, ENCODER, WAKE_LOCK, IDENTITY }

data class TeardownReport(val ran: List<TeardownStep>, val failed: Map<TeardownStep, String>) {
    val clean: Boolean get() = failed.isEmpty()
}

/**
 * Registered release actions, run once in [TeardownStep] order. A failing step is recorded and the rest still run;
 * running is non-cancellable and idempotent (a second call returns the first report).
 */
class Teardown {
    private val actions = HashMap<TeardownStep, MutableList<suspend () -> Unit>>()
    private val mutex = Mutex()
    private var report: TeardownReport? = null

    @Synchronized
    fun add(step: TeardownStep, action: suspend () -> Unit) {
        actions.getOrPut(step) { ArrayList() } += action
    }

    suspend fun run(): TeardownReport = withContext(NonCancellable) {
        mutex.withLock {
            report?.let { return@withLock it }
            val ran = ArrayList<TeardownStep>()
            val failed = LinkedHashMap<TeardownStep, String>()
            val snapshot = synchronized(this@Teardown) { actions.mapValues { it.value.toList() } }
            for (step in TeardownStep.entries) {
                val list = snapshot[step] ?: continue
                ran += step
                for (a in list) {
                    try {
                        a()
                    } catch (e: CancellationException) {
                        failed[step] = "cancelled"
                    } catch (e: Throwable) {
                        failed[step] = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
                    }
                }
            }
            TeardownReport(ran, failed).also { report = it }
        }
    }
}

/**
 * Bounded automatic starts on re-attach. Each cable attach may start a session, but a cable that keeps re-attaching
 * (a flaky port, a car that resets its USB) gets at most [maxStarts] automatic sessions per [windowMillis]; after
 * that Autobahn waits for the user ("Look for a connected car" or Stop/Start). There is never a retry loop without
 * a cable event.
 */
class AttachThrottle(private val maxStarts: Int = 5, private val windowMillis: Long = 60_000) {
    private val starts = ArrayDeque<Long>()

    @Synchronized
    fun admit(nowMillis: Long): Boolean {
        while (starts.isNotEmpty() && nowMillis - starts.first() >= windowMillis) starts.removeFirst()
        if (starts.size >= maxStarts) return false
        starts.addLast(nowMillis)
        return true
    }

    /** The user asked explicitly: start counting afresh. */
    @Synchronized
    fun reset() = starts.clear()
}
