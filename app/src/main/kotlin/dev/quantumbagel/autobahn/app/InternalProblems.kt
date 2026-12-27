// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * What the application scope does with a failure nobody caught: it records it and carries on, instead of the process
 * dying with Home, the rail and the car picture. What is recorded is non-sensitive by construction: only the failure's
 * class name (never its message, which can carry data, and never a stack trace in a notice), a count, and one log line
 * with the same. [sink] shows it as a notice once Home exists; the same kind is shown once in [REPEAT_MS], since work
 * that is started again after a failure ([launchKept]) may fail again and again. [keep] stores where it happened.
 */
class InternalProblems(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val keep: (Throwable) -> Unit = {},
    private val log: (String) -> Unit = {},
) : CoroutineExceptionHandler {
    override val key: CoroutineContext.Key<*> get() = CoroutineExceptionHandler

    private val counter = AtomicInteger()
    private val shown = ConcurrentHashMap<String, Long>()

    /** How many failures were recorded in this process. */
    val count: Int get() = counter.get()

    /** Receives the failure's kind (its class name); set once Home's state holder is built. */
    @Volatile
    var sink: ((String) -> Unit)? = null

    override fun handleException(context: CoroutineContext, exception: Throwable) {
        record(exception)
    }

    fun record(exception: Throwable) {
        val kind = kindOf(exception)
        counter.incrementAndGet()
        runCatching { log("uncaught $kind in the application scope") }
        runCatching { keep(exception) }
        val at = now()
        val last = shown[kind]
        if (last != null && at - last < REPEAT_MS) return
        shown[kind] = at
        runCatching { sink?.invoke(kind) }
    }

    companion object {
        /** This process's own, for the few parts that Android's entry points reach before or without the container. */
        @Volatile
        var process: InternalProblems? = null

        /** For such a part: on the main thread, for as long as the process, and one failure ends nothing else in it. */
        fun mainScope(): CoroutineScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> process?.record(e) },
        )

        const val REPEAT_MS: Long = 60_000

        /** The class name only: messages may contain data and never leave this function. */
        fun kindOf(e: Throwable): String = e.javaClass.simpleName.ifEmpty { "error" }
    }
}
