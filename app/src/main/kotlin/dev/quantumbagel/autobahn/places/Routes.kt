// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapLinks
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteApps
import dev.quantumbagel.autobahn.assistant.port.RouteEnd
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.banners.belongsTo
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The route that runs, for the assistant: read from the map app's notification, ended by that app's own means. */
internal class AppRoutes(
    private val ahead: RouteAhead,
    private val mapApps: () -> List<MapApp>,
    private val choice: MapChoice,
    /** The app that takes a route where none runs and none was chosen. */
    private val usual: (List<MapApp>) -> MapApp?,
    /** The person lets Autobahn read map apps' notifications. */
    private val sees: () -> Boolean,
    /** Hands a link to that app where it can be seen: false when it isn't open anywhere, or didn't take it. */
    private val hand: suspend (packageName: String, link: String) -> Boolean,
    private val main: CoroutineContext,
) : RoutePort {
    private fun label(packageName: String, apps: List<MapApp> = mapApps()) = apps.firstOrNull { it.packageName == packageName }?.label ?: "your map app"

    override fun look(): RouteLook {
        val running = ahead.running.value ?: return if (sees()) RouteLook.None else RouteLook.Unseen
        return RouteLook.Running(label(running), ahead.turn.value?.let { RouteNow(it.distance, it.turn, it.road, it.eta, it.left, it.distanceLeft) })
    }

    override fun trip(): NavDestination? = ahead.trip(sees())

    override fun app(): RouteApp? {
        val apps = mapApps()
        val taker = ahead.running.value?.let { r -> apps.firstOrNull { it.packageName == r } } ?: choice.among(apps) ?: usual(apps)
        return taker?.let(MapLinks::takes)
    }

    override fun apps(): RouteApps {
        val apps = mapApps()
        return RouteApps(
            apps.map(MapLinks::takes), choice.among(apps)?.let(MapLinks::takes),
            ahead.running.value?.let { r -> apps.firstOrNull { it.packageName == r } }?.let(MapLinks::takes),
        )
    }

    override fun choose(packageName: String?): Boolean = choice.write(packageName)

    override fun activeRoute(): Any? = ahead.identity.takeIf { ahead.running.value != null }

    override suspend fun end(expected: Any?): RouteEnd {
        val running = ahead.running.value ?: return RouteEnd.NoRoute
        val name = label(running)
        // Revalidate on the same thread that receives the notification and dispatches its action.
        val told = withContext(main) {
            if (expected == null || expected !== activeRoute() || ahead.running.value != running) return@withContext null
            if (ahead.exit?.invoke() == true) return@withContext true
            if (expected !== activeRoute()) return@withContext null
            MapLinks.end(running)?.let { hand(running, it) } == true
        } ?: return RouteEnd.Changed
        if (!told) return RouteEnd.NoWay(name)
        return if (withTimeoutOrNull(ENDS_MS) { ahead.running.first { it != running } } != null || ahead.running.value == null) RouteEnd.Ended(name).also { if (ahead.identity == null) ahead.over() }
        else RouteEnd.Told(name)
    }

    private companion object {
        /** A map app takes its notification down within a moment. */
        const val ENDS_MS = 4_000L
    }
}

/** Which button of a map app's own notification ends its route. */
internal object RouteExit {
    /**
     * Whole labels that say nothing else, in the languages Autobahn's own words are in. Android marks no such button, so one in another
     * wording or language is left alone. **Unconfirmed** on a device.
     */
    private val ENDS = setOf(
        "exit", "exit navigation", "end", "end navigation", "end route", "stop", "stop navigation", "stop route", "cancel navigation", "cancel route",
        "beenden", "navigation beenden", "route beenden", "navigation stoppen", "quitter", "quitter la navigation", "arr\u00eater la navigation", "arr\u00eater",
        "salir", "salir de la navegaci\u00f3n", "finalizar navegaci\u00f3n", "detener navegaci\u00f3n", "esci", "esci dalla navigazione", "termina navigazione", "interrompi navigazione",
        "sair", "sair da navega\u00e7\u00e3o", "encerrar navega\u00e7\u00e3o", "stoppen", "navigatie stoppen", "navigatie afsluiten", "navigatie be\u00ebindigen",
    )

    fun ends(label: String?): Boolean = label?.trim()?.lowercase(Locale.ROOT) in ENDS
}

/**
 * Presses that button, or null where there is none that is surely it: of the map app itself, one that opens no screen, wants no text and no
 * unlocking.
 */
internal fun Notification.routeExit(context: Context, pkg: String): (() -> Boolean)? {
    val exit = actions.orEmpty().filter { a ->
        RouteExit.ends(a.title?.toString()) && a.remoteInputs.isNullOrEmpty() && !a.isAuthenticationRequired &&
                a.actionIntent?.let { it.belongsTo(pkg) && !it.isActivity } == true
    }.singleOrNull()?.actionIntent ?: return null
    return {
        try {
            exit.send(context, 0, null)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}
