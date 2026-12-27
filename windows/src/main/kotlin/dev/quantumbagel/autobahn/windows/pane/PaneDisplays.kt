// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import java.util.concurrent.ConcurrentHashMap

/**
 * The display each pane's app runs on now, by pane id and generation: written from the panes' own events (main thread),
 * read from any thread. The app has to have been seen there: a pane that is still starting, out of sight or ended has no
 * display. One whose app is covered (a permission prompt, another app) keeps it, so a caller can find out by what.
 */
internal class PaneDisplays {
    private class Shown(val generation: Int, val displayId: Int)

    private val shown = ConcurrentHashMap<Int, Shown>()

    fun follow(event: PaneEvent) {
        val state = (event as? PaneEvent.StateChanged)?.state ?: return
        shown.compute(event.paneId) { _, now ->
            when {
                state is PaneState.Interactive -> Shown(event.generation, state.displayId)
                state is PaneState.Settling -> Shown(event.generation, state.displayId)
                state is PaneState.FrameSeen && now?.generation == event.generation -> now
                // A late word about an earlier generation says nothing about the one shown.
                now != null && now.generation > event.generation -> now
                else -> null
            }
        }
    }

    fun of(paneId: Int, generation: Int): Int? = shown[paneId]?.takeIf { it.generation == generation }?.displayId
}
