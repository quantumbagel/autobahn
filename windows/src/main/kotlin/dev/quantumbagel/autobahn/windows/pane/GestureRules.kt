// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/** The bounds of the touch path, on both sides of the wire. */
internal object GestureRules {
    /**
     * A touch-down older than this when the companion is about to inject it waited in a queue: its gesture is declined
     * ([DeclineReason.BACKLOG]) instead of reaching the app late, with stale timestamps.
     */
    const val MAX_DOWN_LAG_MS = 300L

    /** Touch events one pane may have queued in the companion; more drop whole gestures ([DeclineReason.BACKLOG]). */
    const val COMPANION_QUEUE = 64

    /** The same on the app's side, before the one-way call. */
    const val HOST_QUEUE = 64

    /** How long a two-way call waits for its pane's lane in the companion (only touches can be ahead of it). */
    const val LANE_CALL_MS = 3_000L
}
