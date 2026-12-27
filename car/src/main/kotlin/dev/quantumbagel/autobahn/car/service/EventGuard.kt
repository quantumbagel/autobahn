// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.session.CarEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What the host does after handling one event failed, so that nothing half-done is left behind. */
internal enum class EventRecovery {
    /** Nothing depends on it: go on with the next event. */
    CONTINUE,

    /** A view may hold a pressed state: cancel the open gesture. */
    CANCEL_GESTURE,

    /** The car would be left with a missing or frozen picture: end the session and say why. */
    END_PICTURE,

    /** The session is over: release its parts whatever happened. */
    RELEASE,
}

internal fun recoveryFor(event: CarEvent): EventRecovery = when (event) {
    is CarEvent.Touch, CarEvent.VideoFocusLost -> EventRecovery.CANCEL_GESTURE
    is CarEvent.VideoReady, CarEvent.VideoFocusGained, CarEvent.KeyframeRequested -> EventRecovery.END_PICTURE
    is CarEvent.Ended -> EventRecovery.RELEASE
    else -> EventRecovery.CONTINUE
}

/**
 * Runs handlers of the app's and the platform's code one at a time, so that an exception in one ends neither the process
 * nor the collector that called it: it is counted ([failures]), reported and recovered from. Cancellation of the caller
 * passes through.
 */
internal class EventGuard(private val report: (what: String, failure: Exception) -> Unit) {
    @Volatile
    var failures: Int = 0
        private set

    suspend fun run(what: String, recover: suspend (Exception) -> Unit = {}, handler: suspend () -> Unit) {
        try {
            handler()
        } catch (e: Exception) {
            note(what, e)
            try {
                recover(e)
            } catch (again: Exception) {
                note("$what recovery", again)
            }
        }
    }

    private suspend fun note(what: String, e: Exception) {
        // Also a CancellationException, unless it is ours: a handler's own leaked timeout must not end the collector.
        currentCoroutineContext().ensureActive()
        failures++
        report(what, e)
    }
}
