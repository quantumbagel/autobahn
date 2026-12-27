// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Work that goes on when a step of it fails. A coroutine that fails ends and takes its parent and siblings along, which
 * for Home would mean no more input and a dead rail until the app is restarted. Everything that runs for as long as the
 * process does is therefore started with [launchKept] and collects with [collectKept].
 *
 * Failures go to the scope's [CoroutineExceptionHandler] (the app's is [InternalProblems]), the place an uncaught one
 * would have reached; a scope without one gets the failure as before.
 */
fun CoroutineScope.launchKept(
    context: CoroutineContext = EmptyCoroutineContext,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch(context) { keepRunning { block() } }

/** Runs [block] to its end, and again after a pause that grows ([RESTARTS]) each time it fails. */
suspend fun keepRunning(block: suspend () -> Unit) {
    var failures = 0
    while (true) {
        val began = TimeSource.Monotonic.markNow()
        if (kept(block)) return
        if (began.elapsedNow() > SETTLED) failures = 0
        delay(RESTARTS[failures.coerceAtMost(RESTARTS.lastIndex)])
        failures++
    }
}

/** Collects every value: one [block] cannot handle is reported and the next is handled as usual. */
suspend fun <T> Flow<T>.collectKept(block: suspend (T) -> Unit) = collect { value -> kept { block(value) } }

/** Runs [block] once. A failure is reported and returned as false; only this coroutine's own end goes through. */
suspend fun kept(block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: Throwable) {
    val context = currentCoroutineContext()
    // A timeout that leaked out of the block is a CancellationException too, and no reason to stop.
    if (e is CancellationException) context.ensureActive()
    (context[CoroutineExceptionHandler] ?: throw e).handleException(context, e)
    false
}

private val RESTARTS: List<Duration> = listOf(1, 2, 5, 10, 30).map { it.seconds }
private val SETTLED = 1.minutes
