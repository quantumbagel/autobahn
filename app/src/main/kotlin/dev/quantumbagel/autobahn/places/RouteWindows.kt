// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapLinks
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.home.HomeUiState
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An app running in a window. [ready]: it is on screen and takes touches. [away]: its window is in another set. */
internal data class AppWindow(
    val packageName: String, val number: Int, val generation: Int, val ready: Boolean, val away: Boolean = false, val failed: Boolean = false,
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
    val seen = document.fullscreen?.let(::listOf) ?: document.layout.ids
    // Closed panes can still have a running display during Undo. They aren't navigation targets.
    return ShownWindows(
        document.openPanes.mapNotNull { ui.appPanes[it.id] }.filter { it.pane !in apps.elsewhere }.sortedBy { it.pane !in seen }.map {
            val away = it.pane !in seen
            AppWindow(
                it.content.packageName, it.number, it.generation, ready = it.state == PaneState.INTERACTIVE && !away,
                away = away, failed = it.state == PaneState.FAILED,
            )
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
 * Open a route on the display that asked. When a dashboard is in use, the host can supply a map to
 * open in a window. A request outside the dashboard keeps the phone's normal map handoff.
 */
internal class RouteWindows(
    private val shown: (onCar: Boolean) -> Flow<ShownWindows>,
    private val mapApps: () -> List<MapApp>,
    /** The map app with a route now. */
    private val guiding: () -> String?,
    /** `WindowHost.openLink`: the index of the link the window's app took, or null. */
    private val open: suspend (number: Int, generation: Int, links: List<String>) -> Int?,
    /** Goes to the window, or opens the app in one. */
    private val restore: (packageName: String, onCar: Boolean) -> Unit,
    /** The map app to show when there is no matching window on this display. */
    private val instead: (apps: List<MapApp>, onCar: Boolean) -> MapApp? = { _, _ -> null },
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
    suspend fun open(destination: NavDestination, preview: Boolean, onCar: Boolean, current: () -> Boolean = { true }): WindowRoute? {
        val apps = mapApps().associateBy { it.packageName }
        // Asks Android too, so not on the main thread.
        val otherwise = instead(apps.values.toList(), onCar)?.packageName
        val wanted = wanted()
        return withContext(main) {
            val now = shown(onCar)
            val there = choose(now.first(), apps, wanted)
            val chosen = there?.packageName ?: otherwise ?: return@withContext null
            if (!current()) return@withContext null
            if (there == null || there.away || there.failed) restore(chosen, onCar)
            // Just added, restored or settling after a resize: a moment later it can take the place.
            val window = withTimeoutOrNull(READY_MS) {
                now.first { s -> s.windows.any { it.packageName == chosen && it.ready } }
            }?.windows?.first { it.packageName == chosen && it.ready } ?: return@withContext null
            val links = MapLinks.of(window.packageName, destination, preview)
            if (!current()) return@withContext null
            val taken = open(window.number, window.generation, links.map { it.uri }) ?: return@withContext null
            if (links[taken].route) started(window.packageName, destination)
            WindowRoute(apps.getValue(window.packageName).label, links[taken].route)
        }
    }

    /** Of several map windows: the one with a route already, the large one, one that can guide, the first. Of a chosen app only its own. */
    private fun choose(shown: ShownWindows, apps: Map<String, MapApp>, wanted: String?): AppWindow? {
        val maps = shown.windows.filter { it.packageName in apps }
        // A different map on screen mustn't steal a replacement route from the app that's guiding.
        val preferred = guiding()?.takeIf { it in apps } ?: wanted?.takeIf { it in apps }
        if (preferred != null) return maps.firstOrNull { it.packageName == preferred }
        return maps.firstOrNull { it.packageName == shown.large }
            ?: maps.firstOrNull { apps.getValue(it.packageName).guides }
            ?: maps.firstOrNull()
    }

    private companion object {
        /** A map app that starts for the first time took more than eight seconds. */
        const val READY_MS = 15_000L
    }
}
