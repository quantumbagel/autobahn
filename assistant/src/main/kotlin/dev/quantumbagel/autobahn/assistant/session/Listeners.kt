// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import java.util.concurrent.CopyOnWriteArrayList

/** What [AssistantSession.addTurnListener] and its siblings return: [close] stops the listener hearing more. Safe to call twice. */
fun interface Subscription : AutoCloseable {
    override fun close()
}

/**
 * Several listeners for one kind of event, called in the order they were added, on the thread that raises the event.
 * A listener that throws does not stop the others: all of them are called, and the first failure is rethrown afterwards
 * (the rest attached to it as suppressed), so a broken listener is neither hidden nor able to starve a working one.
 * Adding or closing during a call is safe; a listener added during a call hears the next event, not this one.
 */
class Listeners<T> {
    private val all = CopyOnWriteArrayList<(T) -> Unit>()

    fun add(listener: (T) -> Unit): Subscription {
        all += listener
        return Subscription { all.remove(listener) }
    }

    val isEmpty: Boolean get() = all.isEmpty()

    fun emit(value: T) {
        var failure: Throwable? = null
        for (l in all) {
            try {
                l(value)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (failure == null) failure = e else failure.addSuppressed(e)
            }
        }
        failure?.let { throw it }
    }
}
