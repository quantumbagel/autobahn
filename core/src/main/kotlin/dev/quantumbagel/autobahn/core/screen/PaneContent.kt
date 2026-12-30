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

/** An Android component (`package/class`) as plain strings, so `:core` stays free of Android types. */
@Serializable
data class ComponentRef(val packageName: String, val className: String)

/**
 * How an `app` pane gets the app onto the screen. Each mode states plainly what the user gets, so neither the UI nor
 * the assistant can claim more than happened: only [EMBEDDED] and [SYSTEM_SPLIT] are an independently running app.
 * A [MIRROR] or a [SHORTCUT] is never reported as one ([Presentation.isIndependentApp]).
 */
@Serializable
enum class HostingMode(val presentation: Presentation) {
    /** A cooperating app that opted in to embedding renders into Autobahn's own pane. */
    @SerialName("embedded")
    EMBEDDED(Presentation.EMBEDDED_APP),

    /** Launched beside Autobahn in Android's own split screen; Android, not Autobahn, owns that window. */
    @SerialName("system_split")
    SYSTEM_SPLIT(Presentation.SYSTEM_WINDOW),

    /** A user-consented mirror of the phone's screen showing the app. Pixels only. */
    @SerialName("mirror")
    MIRROR(Presentation.MIRROR),

    /** An icon that opens the app elsewhere. Nothing runs inside the pane. */
    @SerialName("shortcut")
    SHORTCUT(Presentation.SHORTCUT),
}

/** What a pane actually shows, in the words used for the user and the assistant. */
enum class Presentation(val isIndependentApp: Boolean, val words: String) {
    OWN_CONTENT(false, "tile"),
    WIDGET(false, "widget"),
    EMBEDDED_APP(true, "app in a window"),
    SYSTEM_WINDOW(true, "app in split screen"),
    MIRROR(false, "phone mirror"),
    SHORTCUT(false, "shortcut"),
    EMPTY(false, "empty window"),
}

/** What a pane holds. Content never carries a position; [Pane] binds it to a [PaneId]. */
@Serializable
sealed interface PaneContent {
    val presentation: Presentation

    /**
     * Autobahn's own content, drawn by the tile registered under [tileId]. Until 2026-12-29 people could open some; a stored
     * one is left out when it is read ([withoutTiles]).
     */
    @Serializable
    @SerialName("tile")
    data class Tile(val tileId: String) : PaneContent {
        override val presentation: Presentation get() = Presentation.OWN_CONTENT
    }

    /** A third-party app widget, identified by its provider component. */
    @Serializable
    @SerialName("widget")
    data class Widget(val provider: ComponentRef, val label: String? = null) : PaneContent {
        override val presentation: Presentation get() = Presentation.WIDGET
    }

    /** A third-party app, hosted the way [mode] says. */
    @Serializable
    @SerialName("app")
    data class App(val packageName: String, val mode: HostingMode, val label: String? = null) : PaneContent {
        override val presentation: Presentation get() = mode.presentation
    }

    /** Nothing yet: a target to tap and fill. */
    @Serializable
    @SerialName("empty")
    data object Empty : PaneContent {
        override val presentation: Presentation get() = Presentation.EMPTY
    }
}

/** One pane: a stable [id] bound to its [content]. Arrangements refer to panes by id only. */
@Serializable
data class Pane(val id: PaneId, val content: PaneContent)
