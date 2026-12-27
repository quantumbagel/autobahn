// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.lane

import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Runs one pane's tasks one after another, in the order given, on threads of [backing] (shared by all panes), so one
 * pane's slow task never delays another pane's. [offer] is bounded by [capacity] (touches); [force] is not (the few
 * control tasks: resize, suspend, close, a CANCEL), so a full queue never drops a control step. A task that throws is
 * handed to [onError]; the lane goes on. Thread-safe. Pure: JVM tests pass a direct or manual [backing].
 */
internal class SerialLane(
    private val backing: Executor,
    private val capacity: Int,
    private val onError: (Throwable) -> Unit,
) {
    private class Item(val task: () -> Unit, val bounded: Boolean)

    private val queue = ArrayDeque<Item>()
    private var bounded = 0
    private var running = false
    private var closed = false

    /** Queued bounded tasks (for tests and diagnostics). */
    val queued: Int get() = synchronized(queue) { bounded }

    /** Queues [task] unless [capacity] bounded tasks are waiting or the lane is closed; false then. */
    fun offer(task: () -> Unit): Boolean = add(Item(task, bounded = true))

    /** Queues [task] regardless of the bound (false only when the lane is closed). */
    fun force(task: () -> Unit): Boolean = add(Item(task, bounded = false))

    /**
     * Runs [block] on the lane after everything queued before it, and waits at most [timeoutMs] for its result. Null
     * when the lane is closed or the wait ran out (the task still runs, later). Never call it on the lane's own thread.
     */
    fun <T> call(timeoutMs: Long, block: () -> T): T? {
        val f = FutureTask(Callable { block() })
        if (!force { f.run() }) return null
        return try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        } catch (_: java.util.concurrent.TimeoutException) {
            null
        }
    }

    /** Stops taking tasks and forgets those not started yet. */
    fun close() {
        synchronized(queue) {
            closed = true
            queue.clear()
            bounded = 0
        }
    }

    private fun add(item: Item): Boolean {
        val start = synchronized(queue) {
            if (closed || (item.bounded && bounded >= capacity)) return false
            queue.addLast(item)
            if (item.bounded) bounded++
            if (running) false else {
                running = true
                true
            }
        }
        if (start) {
            try {
                backing.execute(::drain)
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                synchronized(queue) { running = false }
                onError(e)
            }
        }
        return true
    }

    private fun drain() {
        while (true) {
            val item = synchronized(queue) {
                val next = queue.removeFirstOrNull()
                if (next == null) {
                    running = false
                    return
                }
                if (next.bounded) bounded--
                next
            }
            try {
                item.task()
            } catch (e: Exception) {
                onError(e)
            } catch (e: LinkageError) {
                // A platform call whose signature differs on this build: reported, never fatal to the process.
                onError(e)
            }
        }
    }
}
