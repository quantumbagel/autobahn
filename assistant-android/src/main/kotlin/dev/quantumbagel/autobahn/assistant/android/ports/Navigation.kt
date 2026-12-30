// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.Display
import androidx.core.net.toUri
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import java.net.URLEncoder
import java.util.Locale

/** A VIEW intent as plain data, so the URI building is tested on the JVM. [packageName]: only that app may take it. */
data class ViewIntent(val uri: String, val packageName: String? = null)

/** A map app on this phone. [guides]: it takes a request for a route, not only a place to show. */
data class MapApp(val packageName: String, val label: String, val guides: Boolean)

interface IntentLauncher {
    /** The label of the app that would open [intent], or null when none would. */
    fun handlerLabel(intent: ViewIntent): String?

    /** Starts it as its own task on the phone's screen; false when Android refused. */
    fun launch(intent: ViewIntent): Boolean

    /** Every app here that opens map locations, Autobahn aside. */
    fun mapApps(): List<MapApp> = emptyList()
}

/** One way to ask a map app for a place. [route]: it asks for a route there, not only for the place on the map. */
data class MapLink(val uri: String, val route: Boolean)

/**
 * The links to try with a map app, best first. `google.navigation:` and `geo:` are understood widely. Waze, OsmAnd and
 * Organic Maps publish links of their own, which say more: OsmAnd's names the profile and replaces a route that is running,
 * where its answer to the common links is to ask. The formats are from those projects' public documentation and
 * **implemented but unverified**: which of them an installed version takes is asked of Android at every request.
 */
object MapLinks {
    fun of(packageName: String?, d: NavDestination, preview: Boolean = false): List<MapLink> {
        // Never one that leaves a stop out: it would replace the route by another one.
        if (d.way.stops.isNotEmpty()) return if (packageName == GOOGLE_MAPS && !preview) listOf(MapLink(wholeTrip(d), route = true)) else emptyList()
        val at = coordinates(d)
        val avoid = d.way.avoid
        val foot = d.way.onFoot
        val words = encoded(words(d))
        val name = encoded(d.label)
        val common = MapLink(
            IntentNavigation.navigationUri(d) + when {
                foot -> "&mode=w"
                packageName == GOOGLE_MAPS && avoid.isNotEmpty() -> "&avoid=" + avoid.joinToString("") { it.name.take(1).lowercase() }
                else -> ""
            },
            route = true,
        )
        val place = MapLink(IntentNavigation.geoUri(d), route = false)
        val links = when {
            packageName == null -> listOf(common, place)
            // It guides cars only.
            packageName == WAZE && foot -> listOf(place)
            packageName == WAZE -> listOf(
                if (at != null) MapLink("waze://?ll=${encoded(at)}&navigate=yes${wazeAvoids(avoid)}", route = true)
                else if (avoid.isNotEmpty()) MapLink("waze://?q=$words&navigate=yes${wazeAvoids(avoid)}", route = true)
                else MapLink("waze://?q=$words", route = false),
                common, place,
            ).sortedByDescending { it.route }

            packageName.startsWith(OSMAND) -> if (at != null) {
                val (lat, lon) = at.split(',')
                listOf(
                    MapLink(
                        "osmand.api://navigate?dest_lat=$lat&dest_lon=$lon&dest_name=$name&profile=${if (foot) "pedestrian" else "car"}&force=true",
                        route = true,
                    ),
                    common, place,
                )
            } else {
                // It searches, and the person picks from what it found.
                listOf(
                    common,
                    MapLink(
                        "osmand.api://navigate_search?dest_search_query=$words&profile=car&force=true" +
                            "&show_search_results=true",
                        route = false,
                    ),
                    place,
                )
            }

            // Its route link needs a starting point, which Autobahn does not know.
            packageName.startsWith(ORGANIC_MAPS) -> listOf(
                common,
                if (at != null) MapLink("om://map?v=1&ll=$at&n=$name", route = false)
                else MapLink("om://search?query=$words", route = false),
                place,
            )

            else -> listOf(common, place)
        }
        return if (preview) links.filterNot { it.route } else links
    }

    /**
     * Google's own address for a route with stops, which only its app is given. Without a start it begins where the phone is.
     * [Read 2026-12-30](https://developers.google.com/maps/documentation/urls/get-started).
     */
    private fun wholeTrip(d: NavDestination): String {
        // The line between two stops must not come out of a name.
        fun one(p: NavDestination) = encoded(coordinates(p) ?: words(p).replace('|', ' '))
        val stops = d.way.stops.joinToString("%7C", transform = ::one)
        val avoid = d.way.avoid.takeIf { it.isNotEmpty() }?.joinToString("%2C", "&avoid=") { it.words }.orEmpty()
        return "$GOOGLE_ROUTE&destination=${one(d)}&waypoints=$stops&travelmode=driving&dir_action=navigate$avoid"
    }

    /** [Read 2026-12-30](https://developers.google.com/waze/deeplinks). */
    private fun wazeAvoids(avoid: Set<Avoid>): String = avoid.joinToString("") {
        when (it) {
            Avoid.TOLLS -> "&avoid_tolls=true"
            Avoid.HIGHWAYS -> "&avoid_freeways=true"
            Avoid.FERRIES -> "&avoid_ferries=true"
        }
    }

    /** What [app] takes from another app's link, beyond where to go. */
    fun takes(app: MapApp): RouteApp = when (app.packageName) {
        GOOGLE_MAPS -> RouteApp(app.packageName, app.label, stops = 9, avoid = Avoid.entries.toSet())
        WAZE -> RouteApp(app.packageName, app.label, avoid = Avoid.entries.toSet())
        else -> RouteApp(app.packageName, app.label)
    }

    /** The link that ends the route of [packageName]. Only OsmAnd has one. */
    fun end(packageName: String): String? = "osmand.api://stop_navigation".takeIf { packageName.startsWith(OSMAND) }

    /** Whether [packageName] has a route link of its own. */
    fun guides(packageName: String): Boolean = packageName == WAZE || packageName.startsWith(OSMAND)

    internal fun encoded(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    internal fun coordinates(d: NavDestination): String? {
        val lat = d.latitude ?: return null
        val lon = d.longitude ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return String.format(Locale.ROOT, "%s,%s", lat.toString(), lon.toString())
    }

    internal fun words(d: NavDestination): String =
        listOfNotNull(d.label.takeIf { it.isNotBlank() }, d.address?.takeIf { it.isNotBlank() && it != d.label })
            .joinToString(", ")

    private const val GOOGLE_MAPS = "com.google.android.apps.maps"
    private const val GOOGLE_ROUTE = "https://www.google.com/maps/dir/?api=1"
    private const val WAZE = "com.waze"
    private const val OSMAND = "net.osmand"
    private const val ORGANIC_MAPS = "app.organicmaps"
}

/**
 * What the app around this module knows about maps, read at every request: the map app that is [guiding] now or that the person chose,
 * which a new route goes to, and a window that shows a map app on the display that asked. [window] answers null when there is none or it did
 * not take the place.
 */
class MapHost(
    val guiding: () -> String? = { null },
    val window: suspend (destination: NavDestination, preview: Boolean) -> NavigationResponse? = { _, _ -> null },
    /** A map app is running a route now, as far as the app may know. */
    val routeRunning: () -> Boolean = { false },
    /** The phone's own screen is locked or off: what opens there would run unseen, and Android doesn't even say whether it did. */
    val phoneAway: () -> Boolean = { false },
    /** A car shows Autobahn, and the phone is in a pocket: a route opens there or not at all. */
    val inCar: () -> Boolean = { false },
    /** [app] was given the route to `to`. Null when Android's chooser may have picked another. */
    val started: (app: String?, to: NavDestination) -> Unit = { _, _ -> },
) {
    companion object {
        /** Set once by the app, before the assistant starts. */
        @Volatile
        var current: MapHost = MapHost()
    }
}

/**
 * [NavigationPort] through public intents ([MapLinks]): a request for a route where an installed app takes one, otherwise
 * the place on its map.
 *
 * What really happens: where the [host] has a window with a map app on the display that asked, the place goes to that app
 * in that window ([NavigationShown.SHOWN_IN_PANE]). Otherwise the navigation app opens **as its own task on the phone's
 * screen** ([NavigationShown.OPENED_ON_PHONE]); in car-screen mode that is not in the car picture. Nothing is opened there
 * while that screen is locked or off ([MapHost.phoneAway]). A link that shows the
 * place and asks for no route is [NavigationShown.PLACE_ONLY]. Autobahn cannot see whether guidance started, so the
 * result is never reported as observed. [displayMode] is kept for callers; the result is the same in both modes. Android
 * may also hold back an activity start while Autobahn is not in the foreground on the phone (background activity launch
 * rules); that cannot be detected here.
 */
class IntentNavigation(
    private val launcher: IntentLauncher,
    private val host: () -> MapHost,
    private val displayMode: () -> DisplayMode,
) : NavigationPort {
    constructor(launcher: IntentLauncher, displayMode: () -> DisplayMode) : this(launcher, { MapHost.current }, displayMode)

    override val available: Boolean get() = launcher.handlerLabel(ViewIntent(PROBE)) != null

    override val routeRunning: Boolean get() = host().routeRunning()

    override suspend fun navigate(destination: NavDestination, preview: Boolean): NavigationResponse {
        val host = host()
        host.window(destination, preview)?.let { return it }
        if (host.inCar()) return NavigationResponse.Unavailable("the map didn't open on your car display")
        if (host.phoneAway()) return NavigationResponse.Unavailable("no map could open in a window, and your phone is locked or its screen is off")
        val apps = launcher.mapApps()
        // With no route running and no app chosen Android's own default takes it, or its chooser asks.
        val app = host.guiding()?.takeIf { guiding -> apps.any { it.packageName == guiding } }
        var refused: String? = null
        for (link in MapLinks.of(app, destination, preview)) {
            val intent = ViewIntent(link.uri, app)
            val label = launcher.handlerLabel(intent) ?: continue
            if (launcher.launch(intent)) {
                if (link.route) host.started(app ?: apps.firstOrNull { it.label == label }?.packageName, destination)
                return NavigationResponse.Requested(label, false, if (link.route) NavigationShown.OPENED_ON_PHONE else NavigationShown.PLACE_ONLY)
            }
            refused = label
        }
        return NavigationResponse.Unavailable(
            if (refused == null) "no app on this phone opens map locations" else "Android did not open $refused",
        )
    }

    companion object {
        private const val PROBE = "geo:0,0?q=0,0"

        fun geoUri(d: NavDestination): String =
            MapLinks.coordinates(d)?.let { "geo:$it?q=$it(${MapLinks.encoded(d.label)})" }
                ?: "geo:0,0?q=${MapLinks.encoded(MapLinks.words(d))}"

        fun navigationUri(d: NavDestination): String =
            "google.navigation:q=" + (MapLinks.coordinates(d) ?: MapLinks.encoded(MapLinks.words(d)))
    }
}

/** Autobahn itself takes `geo:` places that are shared with it. It never answers its own requests, nor offers itself. */
class AndroidIntentLauncher(private val context: Context) : IntentLauncher {
    private fun intent(v: ViewIntent) =
        Intent(Intent.ACTION_VIEW, v.uri.toUri()).setPackage(v.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun takers(v: ViewIntent): List<ActivityInfo> =
        context.packageManager.queryIntentActivities(intent(v), PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }

    /** Android's own answer to [v], unless that is Autobahn or its chooser: then the one other app, or null to ask. */
    private fun default(v: ViewIntent, others: List<ActivityInfo>): ActivityInfo? {
        val usual = context.packageManager.resolveActivity(intent(v), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        return others.firstOrNull { it.packageName == usual?.packageName } ?: others.distinctBy { it.packageName }.singleOrNull()
    }

    private fun others(v: ViewIntent) = takers(v).filter { it.packageName != context.packageName }

    override fun handlerLabel(intent: ViewIntent): String? {
        val others = others(intent)
        if (others.isEmpty()) return null
        // Several apps and no default: Android's chooser lets the person pick the app.
        val app = default(intent, others) ?: return "the map app you choose"
        return context.packageManager.getApplicationLabel(app.applicationInfo).toString()
    }

    override fun mapApps(): List<MapApp> {
        val guides = others(ViewIntent("google.navigation:q=0,0")).map { it.applicationInfo }
        val places = others(ViewIntent("geo:0,0?q=0,0")).map { it.applicationInfo }
        return (places + guides).distinctBy { it.packageName }.map { app ->
            MapApp(
                app.packageName, context.packageManager.getApplicationLabel(app).toString(),
                guides = guides.any { it.packageName == app.packageName } || MapLinks.guides(app.packageName),
            )
        }.sortedBy { it.label.lowercase() }
    }

    override fun launch(intent: ViewIntent): Boolean = try {
        val all = takers(intent)
        val (own, others) = all.partition { it.packageName == context.packageName }
        val app = default(intent, others)
        val asked = intent(intent)
        val start = if (app != null) asked.setPackage(app.packageName) else Intent.createChooser(asked, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.map { ComponentName(it.packageName, it.name) }.toTypedArray())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Named, or an app that runs in a window could take it there after Autobahn said "on your phone".
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        context.startActivity(start, options.toBundle())
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
