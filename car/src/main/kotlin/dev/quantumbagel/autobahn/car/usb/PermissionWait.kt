// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/** How one USB permission request ended. Only [GRANTED] lets the link open the accessory. */
enum class PermissionOutcome {
    GRANTED,

    /** The person tapped Deny (or dismissed the prompt). */
    DENIED,

    /** The car was unplugged while the prompt was showing. */
    DETACHED,

    /** Nobody answered the prompt on the phone's screen within [PermissionWait.DEFAULT_TIMEOUT_MILLIS]. */
    TIMED_OUT,

    /** The link stopped waiting (Stop, the service going away). */
    ABANDONED,

    /** Android would not register the answer's receiver or show the prompt. */
    REQUEST_FAILED,
}

/** The platform side of one permission request: `UsbManager` and two receivers in production, a fake in tests. */
interface PermissionRequester {
    /**
     * Starts listening for the answer ([onAnswer]) and for the accessory's detach ([onDetached]). Closing the result
     * unregisters both; it is closed exactly once on every path.
     */
    fun register(onAnswer: (granted: Boolean) -> Unit, onDetached: () -> Unit): AutoCloseable

    /** Shows Android's prompt (`UsbManager.requestPermission`). */
    fun request()
}

/**
 * One bounded wait for the person's answer to Android's USB permission prompt, which shows on the **phone's** screen:
 * it ends on the answer, on detach, after [timeoutMillis], or on [abandon], with a distinct [PermissionOutcome] each,
 * and the receivers are unregistered on every path (also when the caller is cancelled). One wait at a time.
 */
class PermissionWait(private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS) {
    private val current = AtomicReference<CompletableDeferred<PermissionOutcome>?>(null)

    suspend fun await(requester: PermissionRequester): PermissionOutcome {
        val result = CompletableDeferred<PermissionOutcome>()
        currentCoroutineContext().ensureActive()
        current.getAndSet(result)?.complete(PermissionOutcome.ABANDONED)
        var registration: AutoCloseable? = null
        try {
            try {
                registration = requester.register(
                    onAnswer = { granted -> result.complete(if (granted) PermissionOutcome.GRANTED else PermissionOutcome.DENIED) },
                    onDetached = { result.complete(PermissionOutcome.DETACHED) },
                )
                // Stop or detach can arrive while the receivers are being installed.
                currentCoroutineContext().ensureActive()
                if (!result.isCompleted) requester.request()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                result.complete(PermissionOutcome.REQUEST_FAILED)
            }
            return withTimeoutOrNull(timeoutMillis) { result.await() } ?: PermissionOutcome.TIMED_OUT
        } finally {
            current.compareAndSet(result, null)
            registration?.close()
        }
    }

    /** The link no longer waits for an answer: the wait in progress, if any, ends as [PermissionOutcome.ABANDONED]. */
    fun abandon() {
        current.get()?.complete(PermissionOutcome.ABANDONED)
    }

    companion object {
        /**
         * A minute: long enough to find the phone and answer, short enough that a prompt nobody sees (phone in a
         * pocket, screen locked) is reported instead of leaving the link waiting for ever.
         */
        const val DEFAULT_TIMEOUT_MILLIS: Long = 60_000
    }
}
