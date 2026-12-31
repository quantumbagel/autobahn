// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.core.screen.PaneId

/** Whether the host can run other apps inside its panes ([dev.quantumbagel.autobahn.core.screen.HostingMode.EMBEDDED]). */
sealed interface EmbeddedPanes {
    /** Apps run inside panes now. */
    data object Available : EmbeddedPanes

    /** The host has the mode, but it is not running now (never started, connecting, or lost); the person can turn it on. */
    data object Off : EmbeddedPanes

    /** The host has the mode, but this phone cannot run it; [reason] says what is missing. */
    data class Unsupported(val reason: String) : EmbeddedPanes

    /** The host has no such mode at all (the default for a host that supplies nothing). */
    data object Absent : EmbeddedPanes
}

/** A short machine-readable note on an app whose pane mode exists but cannot be used now. */
enum class AppWindowsHint(val wire: String) {
    /** App windows are off; Settings, App windows says how to turn them on. */
    OFF("app_windows_off"),

    /** App windows cannot run on this phone. */
    UNSUPPORTED("app_windows_unsupported"),
}

/**
 * An app running in one of the host's windows: the host's own number for it, the attempt it belongs to (a new one each
 * time the app is started there again), and the display it runs on, which is its alone.
 */
data class HostedWindow(val number: Int, val generation: Int, val displayId: Int)

/**
 * What the host app can do with app panes, **read at every call** (the mode can go on or off at any moment, so nothing
 * here may be cached). The app adapts its own mode source (for Autobahn, `:windows`' `WindowHost.mode`); this module
 * does not depend on it.
 */
interface AppPaneHosting {
    fun embedded(): EmbeddedPanes

    /** Whether the host offers Android's split screen for app panes. True keeps the earlier behaviour. */
    fun systemSplit(): Boolean = true

    /** Where the app of [pane]'s window runs now. Null while it runs in none of this display's, or was not seen there. Any thread. */
    fun window(pane: PaneId): HostedWindow? = null

    /** The app of [pane]'s window runs in a window of the other display now, which shows it in its stead. Any thread. */
    fun shownElsewhere(pane: PaneId): Boolean = false

    /** Presses Back in [window] and nowhere else. False when that window is gone, or runs another attempt by now. */
    fun back(window: HostedWindow): Boolean = false

    /** Whether [tap] and [enter] can be had at all. */
    val touches: Boolean get() = false

    /**
     * One press of a finger at [x], [y] of [window]'s own screen, in its pixels, and nowhere else. False when that window is gone, runs
     * another attempt by now or takes no touches, and then nothing was pressed. It is Autobahn's, so nobody is told of a touch by the person.
     */
    suspend fun tap(window: HostedWindow, x: Float, y: Float): Boolean = false

    /** As [tap], but the finger stays down for a long press at [at], and is let go at [to] where that is given. */
    suspend fun hold(window: HostedWindow, at: Pair<Float, Float>, to: Pair<Float, Float>? = null): Boolean = false

    /** The Enter key in the field of [window] that has the focus. False as for [tap]. */
    suspend fun enter(window: HostedWindow): Boolean = false

    /** The keys that open a browser's address bar (Ctrl and L), in [window]. False as for [tap]. */
    suspend fun addressBar(window: HostedWindow): Boolean = false

    /** Has the app in [window] show what it finds for [words]. False as for [tap], and where the app offers no search to others. */
    suspend fun search(window: HostedWindow, words: String): Boolean = false

    /**
     * What [window] shows, once it stands still or a moment has passed, for the caller to keep in memory only. Null when the app protects its
     * screen, or it can't be copied.
     */
    suspend fun picture(window: HostedWindow): WindowPicture? = null

    companion object {
        /** No App windows mode; split screen as before. What [dev.quantumbagel.autobahn.assistant.android.AssistantDeps] defaults to. */
        val NONE: AppPaneHosting = object : AppPaneHosting {
            override fun embedded(): EmbeddedPanes = EmbeddedPanes.Absent
        }
    }
}

/** A [picture] of a window, and the size of the display its app draws on: the pixels that [AppPaneHosting.tap] takes. */
class WindowPicture(val picture: Picture, val displayWidth: Int, val displayHeight: Int)
