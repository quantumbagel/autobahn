// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.android.ports.WindowPicture
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.windows.ModeState

/**
 * App windows mode as the assistant and the edit pipeline see it, from `WindowHost.mode`, read at every call. Both the
 * assistant's catalog and Home's [dev.quantumbagel.autobahn.home.AppCapabilityCheck] ask this one object, so they agree.
 * Split screen is not built in this app, so it is never offered.
 *
 * [hosted] says where the app of a window runs now, [sendBack] presses Back there and [hand] presses a place or Enter, for assisted control. [elsewhere]
 * are the windows whose app the other display shows meanwhile: one that is asked for here is not operated there.
 */
class AppWindowsHosting(
    private val hosted: (PaneId) -> HostedWindow? = { null },
    private val sendBack: (HostedWindow) -> Unit = {},
    private val elsewhere: (PaneId) -> Boolean = { false },
    private val mode: () -> ModeState,
    private val hand: WindowHand? = null,
) : AppPaneHosting {
    /**
     * Over [home]'s two layouts, for the display the person asks from ([askedOnCar]): both use the same pane ids, and an app
     * that is in both runs once. [displayOf] is the virtual display of a running app, by its number and attempt.
     */
    constructor(
        home: () -> HomeController,
        askedOnCar: () -> Boolean,
        displayOf: (number: Int, generation: Int) -> Int?,
        sendBack: (HostedWindow) -> Unit,
        mode: () -> ModeState,
        hand: WindowHand? = null,
    ) : this(
        hosted = { pane ->
            home().stateOn(askedOnCar()).value.appPanes[pane]?.let { app ->
                displayOf(app.number, app.generation)?.let { HostedWindow(app.number, app.generation, it) }
            }
        },
        sendBack = sendBack,
        elsewhere = { pane -> askedOnCar().let { onCar -> home().stateOn(onCar).value.runsElsewhere(pane, onCar) } },
        hand = hand,
        mode = mode,
    )

    override fun embedded(): EmbeddedPanes = of(mode())

    override fun systemSplit(): Boolean = false

    override fun window(pane: PaneId): HostedWindow? = if (on() && !elsewhere(pane)) hosted(pane) else null

    override fun shownElsewhere(pane: PaneId): Boolean = on() && elsewhere(pane)

    override fun back(window: HostedWindow): Boolean {
        if (!on()) return false
        sendBack(window)
        return true
    }

    override val touches: Boolean get() = hand != null

    override suspend fun tap(window: HostedWindow, x: Float, y: Float): Boolean = on() && hand?.tap(window, x, y) == true

    override suspend fun hold(window: HostedWindow, at: Pair<Float, Float>, to: Pair<Float, Float>?): Boolean = on() && hand?.hold(window, at, to) == true

    override suspend fun enter(window: HostedWindow): Boolean = on() && hand?.enter(window) == true

    override suspend fun addressBar(window: HostedWindow): Boolean = on() && hand?.addressBar(window) == true

    override suspend fun search(window: HostedWindow, words: String): Boolean = on() && hand?.search(window, words) == true

    override suspend fun picture(window: HostedWindow): WindowPicture? = if (on()) hand?.picture(window) else null

    /** True while apps can run inside panes. */
    fun on(): Boolean = embedded() == EmbeddedPanes.Available

    companion object {
        fun of(state: ModeState): EmbeddedPanes = when (state) {
            is ModeState.On -> EmbeddedPanes.Available
            // Not running now, and the owner can start it (again): the hint says how.
            ModeState.Off, ModeState.Connecting, is ModeState.Lost -> EmbeddedPanes.Off
            is ModeState.Unsupported -> EmbeddedPanes.Unsupported(state.reason)
        }
    }
}

/** What Autobahn itself can press in a window, the way a finger's touch goes in. */
interface WindowHand {
    suspend fun tap(window: HostedWindow, x: Float, y: Float): Boolean

    suspend fun hold(window: HostedWindow, at: Pair<Float, Float>, to: Pair<Float, Float>?): Boolean

    suspend fun enter(window: HostedWindow): Boolean

    suspend fun addressBar(window: HostedWindow): Boolean

    suspend fun search(window: HostedWindow, words: String): Boolean

    suspend fun picture(window: HostedWindow): WindowPicture?
}
