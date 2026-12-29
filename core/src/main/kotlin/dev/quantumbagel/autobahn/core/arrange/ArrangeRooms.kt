// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.arrange

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver.Companion.GAP_DP
import dev.quantumbagel.autobahn.core.geometry.PaneMinimums
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.Side

/** The room for windows on a real display, with resting places worked out from how long it is. */
object ArrangeRooms {
    /** [content] is where the windows of [profile] go, beside the strip on its [dock] side. */
    fun of(profile: DisplayProfile, dock: DockPosition, content: RectDp): ArrangeRoom {
        val edge = when (dock) {
            DockPosition.START -> Side.START
            DockPosition.END -> Side.END
            DockPosition.TOP -> Side.TOP
            DockPosition.BOTTOM -> Side.BOTTOM
        }
        val stops = if (edge.axis == Axis.ROW) across(content.width) else down(content.height)
        return ArrangeRoom(content, edge, stops, home = if (edge.axis == Axis.ROW) stops.first() else stops[1], profile.maxWindows)
    }

    /** Beside each other: a narrow window at the edge, both even, a narrow window at the far side. */
    private fun across(length: Double): List<Double> {
        val both = length - GAP_DP
        val wide = maxOf(MUSIC_DP, length * NARROW)
        val near = if (both >= 2 * wide + APART_DP) wide else PaneMinimums.APP.width + GAP_DP
        return listOf(near, both / 2, both - near).filterIndexed { i, at -> i != 1 || at - near >= APART_DP }.sorted()
    }

    /** Under each other, where the far one is looked at and the near one is in reach. */
    private fun down(length: Double): List<Double> {
        val near = maxOf(PaneMinimums.APP.height + GAP_DP, length * LOW)
        return listOf(near, maxOf(near, length * REACH), maxOf(near, length - GAP_DP - near)).sorted()
    }

    /** A music player beside something else needs 374.4 dp on a 480 dp high display (`CompatProfiles`). */
    private const val MUSIC_DP = 376.0
    private const val NARROW = 0.3356
    private const val LOW = 0.3264
    private const val REACH = 0.5363

    /** Even is left out where it would hardly differ from narrow. */
    private const val APART_DP = 60.0
}
