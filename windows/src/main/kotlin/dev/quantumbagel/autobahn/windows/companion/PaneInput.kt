// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.lane.SerialLane
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.GestureRules

/**
 * What became of one pane's touch gestures (a gesture: one touch-down to its up or cancel), as the companion counted
 * them. Every gesture it received is in exactly one bucket: `delivered + declined + abandoned + inFlight == forwarded`.
 * Thread-safe (each method locks).
 */
internal class InputLedger {
    private var forwarded = 0
    private var delivered = 0
    private var abandoned = 0
    private var inFlight = 0
    private val declined = LinkedHashMap<DeclineReason, Int>()

    data class Snapshot(
        val forwarded: Int,
        val delivered: Int,
        val declined: Map<DeclineReason, Int>,
        val abandoned: Int,
        val inFlight: Int,
    )

    @Synchronized
    fun received() {
        forwarded++
    }

    @Synchronized
    fun declined(reason: DeclineReason) {
        declined[reason] = (declined[reason] ?: 0) + 1
    }

    @Synchronized
    fun started() {
        inFlight++
    }

    @Synchronized
    fun ended(whole: Boolean) {
        inFlight--
        if (whole) delivered++ else abandoned++
    }

    @Synchronized
    fun snapshot() = Snapshot(forwarded, delivered, LinkedHashMap(declined), abandoned, inFlight)
}

/**
 * One pane's touch input on the companion's side. The binder thread that delivers a one-way `touch` only [offer]s the
 * event and returns, so a slow pane never holds back another pane's calls (all one-way calls on the companion's binder
 * node are delivered one after another). The events run on the pane's own [lane], in order with the pane's two-way
 * calls that input depends on (a resize runs on the lane too, so a touch never overtakes the resize before it).
 *
 * A gesture is delivered **whole or not at all**:
 * - its touch-down is declined, and reported once, when the pane is settling on a new size ([settling] not null), a
 *   denied surface is on top ([refusal]), the down is older than [GestureRules.MAX_DOWN_LAG_MS] (it waited in a queue)
 *   or the lane is full; then the rest of that gesture is dropped. Never held back, never delivered late, never
 *   re-sent;
 * - the touch-down and the final up or cancel wait for the dispatcher's verdict; a down that no window took drops the
 *   gesture (reported as [DeclineReason.NO_TARGET]); an up that is not confirmed abandons it;
 * - a gesture that cannot finish (the pane resizes, suspends or closes mid-gesture; a new down arrives before the up)
 *   is ended with a confirmed ACTION_CANCEL, so the app is never left with a pointer down.
 *
 * [port] injects into the pane's display ([displayId] is read at injection). [declined] reports a declined or abandoned
 * gesture to the app (once per gesture). Pure: no Android types; JVM tests drive it with a direct or manual executor.
 */
internal class PaneInput(
    val paneId: Int,
    val generation: Int,
    private val lane: SerialLane,
    private val port: InputPort,
    private val now: () -> Long,
    private val displayId: () -> Int,
    /** Why the pane takes no input at all now (suspended: no surface), or null. */
    private val unavailable: () -> String?,
    private val settling: () -> String?,
    private val refusal: () -> String?,
    private val declined: (DeclineReason, String) -> Unit,
    val ledger: InputLedger = InputLedger(),
    private val firstDown: (Boolean) -> Unit = {},
    /** Gives the app the key focus, on the lane right after a touch-down that reached it: nothing can put it before that. */
    private val focus: () -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    private enum class Phase { DOWN, DROPPED, ENDED }

    private class Gesture(val downTime: Long) {
        var phase = Phase.DOWN
        var lastIds = IntArray(0)
        var lastCoords = FloatArray(0)
    }

    /** The gesture on the lane (lane thread only). */
    private var gesture: Gesture? = null

    /** The touch-down time of a gesture dropped at the door because the lane was full (binder threads). */
    @Volatile
    private var droppingAtDoor = Long.MIN_VALUE

    private var firstReported = false

    /** Called on the binder thread: queues [t] and returns at once. */
    fun offer(t: TouchIn) {
        if (t.masked == TouchIn.DOWN) {
            droppingAtDoor = Long.MIN_VALUE
            ledger.received()
        } else if (t.downTime == droppingAtDoor) {
            return
        }
        if (lane.offer { process(t) }) return
        // Full: the whole gesture goes. A down not queued is declined; for a later event, the down may already be in
        // the app, so the lane ends that gesture with a cancel (forced past the bound).
        droppingAtDoor = t.downTime
        if (t.masked == TouchIn.DOWN) {
            ledger.declined(DeclineReason.BACKLOG)
            declined(DeclineReason.BACKLOG, "the pane's input queue is full")
        } else {
            lane.force { abandon(t.downTime, DeclineReason.BACKLOG, "the pane's input queue is full") }
        }
    }

    /**
     * Ends the gesture in progress with a cancel ([why]: resize, suspend, close), on the lane after what is queued.
     * Call it right after the change that makes the gesture invalid.
     */
    fun cancelGesture(why: String) {
        lane.force { abandon(null, null, why) }
    }

    /** Runs [block] on the lane, in order with the touches (for a resize): see [SerialLane.call]. */
    fun <T> onLane(timeoutMs: Long, block: () -> T): T? = lane.call(timeoutMs, block)

    fun close() = lane.close()

    // ------------------------------------------------------------------------------------------------ the lane

    private fun process(t: TouchIn) {
        when (t.masked) {
            TouchIn.DOWN -> down(t)
            TouchIn.UP, TouchIn.CANCEL -> end(t)
            else -> move(t)
        }
    }

    private fun down(t: TouchIn) {
        // The previous gesture never ended (its up was lost on the way): the app must not keep that pointer down.
        gesture?.takeIf { it.phase == Phase.DOWN }
            ?.let { abandon(it.downTime, null, "a new touch-down came before its end") }
        val g = Gesture(t.downTime)
        gesture = g
        val lag = now() - t.eventTime
        val reason: Pair<DeclineReason, String>? = when {
            lag > GestureRules.MAX_DOWN_LAG_MS -> DeclineReason.BACKLOG to "the touch-down arrived $lag ms after it was made"
            else -> unavailable()?.let { DeclineReason.NOT_INTERACTIVE to it }
                ?: settling()?.let { DeclineReason.SETTLING to it }
                ?: refusal()?.let { DeclineReason.DENIED_SURFACE to it }
        }
        if (reason != null) return drop(g, reason.first, reason.second)
        val delivered = try {
            port.inject(displayId(), t, confirm = true)
        } catch (e: Exception) {
            log("pane $paneId/$generation: touch-down not injected: $e")
            false
        }
        if (!firstReported) {
            firstReported = true
            firstDown(delivered)
        }
        if (!delivered) return drop(g, DeclineReason.NO_TARGET, "no window took the touch-down")
        g.lastIds = t.ids
        g.lastCoords = t.coords
        ledger.started()
        focus()
    }

    private fun move(t: TouchIn) {
        val g = gesture?.takeIf { it.downTime == t.downTime && it.phase == Phase.DOWN } ?: return
        try {
            port.inject(displayId(), t, confirm = false)
            g.lastIds = t.ids
            g.lastCoords = t.coords
        } catch (e: Exception) {
            abandon(g.downTime, DeclineReason.NO_TARGET, "a move was not injected: $e")
        }
    }

    private fun end(t: TouchIn) {
        val g = gesture?.takeIf { it.downTime == t.downTime && it.phase == Phase.DOWN } ?: return
        val ok = try {
            port.inject(displayId(), t, confirm = true)
        } catch (e: Exception) {
            log("pane $paneId/$generation: ${if (t.masked == TouchIn.UP) "touch-up" else "cancel"} not injected: $e")
            false
        }
        g.phase = Phase.ENDED
        if (ok) {
            // A cancel the app asked for (its gate closed, its surface went) ends a gesture that was not delivered whole.
            ledger.ended(whole = t.masked == TouchIn.UP)
            return
        }
        ledger.ended(whole = false)
        sendCancel(g)
        declined(DeclineReason.NO_TARGET, "the end of a gesture was not delivered; it was cancelled")
    }

    /** Ends the gesture [downTime] (any, when null) if it is in the app: a confirmed cancel; counted abandoned. */
    private fun abandon(downTime: Long?, reason: DeclineReason?, why: String) {
        val g = gesture?.takeIf { (downTime == null || it.downTime == downTime) && it.phase == Phase.DOWN } ?: return
        g.phase = Phase.ENDED
        ledger.ended(whole = false)
        sendCancel(g)
        log("pane $paneId/$generation: a gesture was cancelled: $why")
        if (reason != null) declined(reason, why)
    }

    private fun sendCancel(g: Gesture) {
        if (g.lastIds.isEmpty()) return
        val cancel = TouchIn(TouchIn.CANCEL, g.downTime, now(), g.lastIds, g.lastCoords)
        try {
            if (!port.inject(
                    displayId(),
                    cancel,
                    confirm = true
                )
            ) log("pane $paneId/$generation: no window took the cancel")
        } catch (e: Exception) {
            log("pane $paneId/$generation: cancel not injected: $e")
        }
    }

    private fun drop(g: Gesture, reason: DeclineReason, why: String) {
        g.phase = Phase.DROPPED
        ledger.declined(reason)
        declined(reason, why)
    }
}
