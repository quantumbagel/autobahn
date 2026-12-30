// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapLinks
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.home.HomeUiState
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An app running in a window of the layout, or in the temporary one. [ready]: it is on screen and takes touches. */
internal data class AppWindow(
    val packageName: String, val number: Int, val generation: Int, val ready: Boolean, val minimized: Boolean = false,
)

/** The windows one display shows now, in the layout's order. [large]: the one that fills the display, if one does. */
internal data class ShownWindows(val windows: List<AppWindow> = emptyList(), val large: String? = null)

/**
 * The apps open on [onCar]'s display, those in other sets too. An app that is open on both displays runs on the car's while there is one,
 * so its window on the phone does not count.
 */
internal fun shownWindows(ui: HomeUiState, onCar: Boolean): ShownWindows {
    val document = ui.document
    val apps = ui.appContext(onPhone = !onCar)
    if (!ui.appWindowsOn || !apps.liveHere || (onCar && !ui.appsOnCar) || document == null) return ShownWindows()
    val seen = document.layout.shownPanes.map { it.id }
    return ShownWindows(
        ui.appPanes.values.filter { it.pane !in apps.elsewhere }.sortedBy { it.pane !in seen }.map {
            val away = it.pane !in seen
            AppWindow(it.content.packageName, it.number, it.generation, ready = it.state == PaneState.INTERACTIVE && !away, away)
        },
        document.fullscreen?.let { ui.appPanes[it]?.content?.packageName },
    )
}

/** The map app in a window took the place. [route]: it was asked for a route, not only to show the place. */
data class WindowRoute(val app: String, val route: Boolean) {
    fun response() = NavigationResponse.Requested(
        app, guidanceObserved = false, if (route) NavigationShown.SHOWN_IN_PANE else NavigationShown.PLACE_ONLY,
    )
}

/**
 * "Go" in the window that shows a map, on the display that asked and in that display's own layout. Without one there the
 * place opens on the phone's own screen.
 */
internal class RouteWindows(
    private val shown: (onCar: Boolean) -> Flow<ShownWindows>,
    private val mapApps: () -> List<MapApp>,
    /** The map app with a route now. */
    private val guiding: () -> String?,
    /** `WindowHost.openLink`: the index of the link the window's app took, or null. */
    private val open: suspend (number: Int, generation: Int, links: List<String>) -> Int?,
    /** Brings a minimized window back. */
    private val restore: (packageName: String, onCar: Boolean) -> Unit,
    private val main: CoroutineContext,
) {
    /** Whether [open] would find a window with a map there now. */
    suspend fun shows(onCar: Boolean): Boolean {
        val apps = mapApps().associateBy { it.packageName }
        return withContext(main) { choose(shown(onCar).first(), apps) != null }
    }

    /** Null when no window took it. */
    suspend fun open(destination: NavDestination, preview: Boolean, onCar: Boolean): WindowRoute? {
        val apps = mapApps().associateBy { it.packageName }
        return withContext(main) {
            val now = shown(onCar)
            val chosen = choose(now.first(), apps) ?: return@withContext null
            if (chosen.minimized) restore(chosen.packageName, onCar)
            // Just added, restored or settling after a resize: a moment later it can take the place.
            val window = withTimeoutOrNull(READY_MS) {
                now.first { s -> s.windows.any { it.packageName == chosen.packageName && it.ready } }
            }?.windows?.first { it.packageName == chosen.packageName && it.ready } ?: return@withContext null
            val links = MapLinks.of(window.packageName, destination, preview)
            val taken = open(window.number, window.generation, links.map { it.uri }) ?: return@withContext null
            WindowRoute(apps.getValue(window.packageName).label, links[taken].route)
        }
    }

    /** Of several map windows: the one with a route already, the large one, one that can guide, the first. */
    private fun choose(shown: ShownWindows, apps: Map<String, MapApp>): AppWindow? {
        val maps = shown.windows.filter { it.packageName in apps }
        return maps.firstOrNull { it.packageName == guiding() }
            ?: maps.firstOrNull { it.packageName == shown.large }
            ?: maps.firstOrNull { apps.getValue(it.packageName).guides }
            ?: maps.firstOrNull()
    }

    private companion object {
        const val READY_MS = 8_000L
    }
}
