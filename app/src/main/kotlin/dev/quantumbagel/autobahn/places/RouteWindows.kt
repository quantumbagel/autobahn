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
 * "Go" in the window that shows a map, on the display that asked and in that display's own layout. The car opens one if
 * none is there, because the phone may be in a pocket. On the phone the place then opens on its own screen.
 */
internal class RouteWindows(
    private val shown: (onCar: Boolean) -> Flow<ShownWindows>,
    private val mapApps: () -> List<MapApp>,
    /** The map app with a route now. */
    private val guiding: () -> String?,
    /** `WindowHost.openLink`: the index of the link the window's app took, or null. */
    private val open: suspend (number: Int, generation: Int, links: List<String>) -> Int?,
    /** Brings a minimized window back, or opens the app in one. */
    private val restore: (packageName: String, onCar: Boolean) -> Unit,
    /** The map app to open in the car when no window there has one; null while none can start there. */
    private val instead: (apps: List<MapApp>) -> MapApp? = { null },
    private val main: CoroutineContext,
    /** The map app the person wants routes in, while no other one has a route. Reads a file, so not on the main thread. */
    private val wanted: () -> String? = { null },
    /** That app took the route in its window. */
    private val started: (packageName: String, to: NavDestination) -> Unit = { _, _ -> },
) {
    /** The map app whose window would take a route now. On a worker. */
    fun taker(shown: ShownWindows, apps: List<MapApp>): MapApp? =
        apps.associateBy { it.packageName }.let { all -> choose(shown, all, wanted())?.let { all[it.packageName] } }

    /** Null when no window took it. */
    suspend fun open(destination: NavDestination, preview: Boolean, onCar: Boolean): WindowRoute? {
        val apps = mapApps().associateBy { it.packageName }
        // Asks Android too, so not on the main thread.
        val otherwise = if (onCar) instead(apps.values.toList())?.packageName else null
        val wanted = wanted()
        return withContext(main) {
            val now = shown(onCar)
            val there = choose(now.first(), apps, wanted)
            val chosen = there?.packageName ?: otherwise ?: return@withContext null
            if (there == null || there.minimized) restore(chosen, onCar)
            // Just added, restored or settling after a resize: a moment later it can take the place.
            val window = withTimeoutOrNull(READY_MS) {
                now.first { s -> s.windows.any { it.packageName == chosen && it.ready } }
            }?.windows?.first { it.packageName == chosen && it.ready } ?: return@withContext null
            val links = MapLinks.of(window.packageName, destination, preview)
            val taken = open(window.number, window.generation, links.map { it.uri }) ?: return@withContext null
            if (links[taken].route) started(window.packageName, destination)
            WindowRoute(apps.getValue(window.packageName).label, links[taken].route)
        }
    }

    /** Of several map windows: the one with a route already, the large one, one that can guide, the first. Of a chosen app only its own. */
    private fun choose(shown: ShownWindows, apps: Map<String, MapApp>, wanted: String?): AppWindow? {
        val maps = shown.windows.filter { it.packageName in apps }
        if (wanted != null && wanted in apps && guiding() == null) return maps.firstOrNull { it.packageName == wanted }
        return maps.firstOrNull { it.packageName == guiding() }
            ?: maps.firstOrNull { it.packageName == shown.large }
            ?: maps.firstOrNull { apps.getValue(it.packageName).guides }
            ?: maps.firstOrNull()
    }

    private companion object {
        /** A map app that starts for the first time took more than eight seconds. */
        const val READY_MS = 15_000L
    }
}
