// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * A pane's identity, independent of where the pane sits in any arrangement. Moving, swapping or resizing a pane keeps
 * its id, and so does replacing its content; only closing ends it. Runtime state, edit outcomes and voice references
 * ("that one") are keyed by this, never by a position in the tree.
 */
@Serializable
@JvmInline
value class PaneId(val value: String) {
    init {
        require(PATTERN.matches(value)) { "pane id must match ${PATTERN.pattern}: '$value'" }
    }

    override fun toString(): String = value

    companion object {
        val PATTERN: Regex = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,47}")
    }
}

/** A size in density-independent pixels. */
@Serializable
data class DpSize(val width: Double, val height: Double) {
    override fun toString(): String = "${formatDp(width)} × ${formatDp(height)} dp"
}

/** One dp value as people read it: whole numbers plain, others to one decimal. */
fun formatDp(value: Double): String =
    if (Math.abs(value - Math.rint(value)) < 0.05) Math.rint(value).toLong().toString()
    else String.format(Locale.ROOT, "%.1f", value)

/** What a pane holds. Content never carries a position; [Pane] binds it to a [PaneId]. */
@Serializable
sealed interface PaneContent {
    /** Autobahn's own content, drawn by the tile registered under [tileId]: the note of a safe start. Nobody can open one. */
    @Serializable
    @SerialName("tile")
    data class Tile(val tileId: String) : PaneContent

    /** Another app, running in the pane through App windows. */
    @Serializable
    @SerialName("app")
    data class App(val packageName: String, val label: String? = null) : PaneContent

    /** Nothing yet: a target to tap and fill. */
    @Serializable
    @SerialName("empty")
    data object Empty : PaneContent
}

/** One pane: a stable [id] bound to its [content]. Arrangements refer to panes by id only. */
@Serializable
data class Pane(val id: PaneId, val content: PaneContent)
