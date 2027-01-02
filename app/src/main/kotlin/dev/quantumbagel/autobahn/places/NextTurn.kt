// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The words of a map app's ongoing notification, already plain and bounded. */
internal data class RouteNotice(
    val packageName: String, val title: String?, val text: String?, val sub: String?,
    /** The few characters for the status bar. */
    val short: String? = null,
)

/**
 * The next turn as the map app words it. [turn] is what to do or, where the app does not say, the [road] alone. [eta] is
 * the time of arrival and [left] how long that is, where the app gives them.
 */
data class NextTurn(
    val packageName: String,
    val distance: String,
    val turn: String?,
    val road: String?,
    val eta: String?,
    val left: String?,
    /** All the way to the end of the route, unlike [distance]. */
    val distanceLeft: String? = null,
) {
    // Where someone drives does not belong in a log.
    override fun toString(): String = "NextTurn($packageName)"
}

/**
 * Reads [RouteNotice]s of the common map apps. Google Maps of January 2027, seen on a Galaxy Tab S11 with Android 17, says what
 * to do in the title (`Head toward First Street`), how far it is in the status bar (`300 ft`) and `Arrive 10:45 AM` beside the
 * app's name. The others, and Google Maps before, are taken to lead the title with the distance, alone or followed by what to do,
 * and to separate facts with a dot or a line:
 *
 * | App | Title | Text | Beside the app's name |
 * | --- | --- | --- | --- |
 * | Google Maps | `300 m`, `300 m – Turn left` | the road or the turn | `12 min · 5.6 km · 10:45 ETA` |
 * | OsmAnd | `200 m • Turn left` | the road, then `5.6 km • 12 min • 10:45` | |
 * | Organic Maps | `200 m` | the road | |
 *
 * The formats in the table are **unconfirmed**: they were written down without a device. Whatever does not fit them gives null, and
 * Autobahn then shows nothing: rerouting, a search for satellites, another wording, another app.
 */
internal object RouteNotices {
    private val APPS = listOf(
        "com.google.android.apps.maps", "net.osmand", "app.organicmaps", "com.waze", "com.here.app.maps",
        "com.generalmagic.magicearth", "com.tomtom", "com.sygic",
    )
    private const val NUMBER = """\d{1,4}(?:[.,]\d{1,3})?"""
    private const val LENGTH = """(?:km|m|mi|ft|yd|miles?|feet|yards|met(?:er|re)s|км|м)\.?"""
    private const val SPAN = """(?:h|hrs?|hours?|min|mins|minutes?|d|days?|ч|мин|Std)\.?"""
    private val ignoreCase = setOf(RegexOption.IGNORE_CASE)
    private val DISTANCE = Regex("$NUMBER\\s?$LENGTH", ignoreCase)
    private val LEADING = Regex("($NUMBER\\s?$LENGTH)\\s*[\u2013\u2014-]\\s*(.+)", ignoreCase)
    private val DURATION = Regex("(?:\\d{1,3}\\s?$SPAN\\s?)+", ignoreCase)
    private val CLOCK = Regex("""(?<!\d)(?:[01]?\d|2[0-3]):[0-5]\d(?:\s?[ap]\.?\s?m\.?)?(?!\d)""", ignoreCase)
    private val SEPARATOR = Regex("[\u00b7\u2022|\\n]")

    fun known(packageName: String): Boolean =
        APPS.any { packageName == it || packageName.startsWith("$it.") }

    fun parse(notice: RouteNotice): NextTurn? {
        if (!known(notice.packageName)) return null
        val title = facts(notice.title)
        val led = title.firstOrNull()?.let(LEADING::matchEntire)
        val first = led?.groupValues?.get(1) ?: title.firstOrNull()?.takeIf(DISTANCE::matches)
        val distance = first ?: facts(notice.short).firstOrNull(DISTANCE::matches) ?: return null
        val said = (if (first == null) title else listOfNotNull(led?.groupValues?.get(2)) + title.drop(1)).filterNot(::isFigure).joinToString(" ")
        val rest = facts(notice.text) + facts(notice.sub)
        val road = facts(notice.text).firstOrNull { !isFigure(it) }
        if (said.isEmpty() && road == null) return null
        return NextTurn(
            notice.packageName, distance,
            turn = said.ifEmpty { null }, road = road.takeUnless { it == said },
            eta = rest.firstNotNullOfOrNull(::clock), left = rest.firstOrNull(DURATION::matches),
            distanceLeft = rest.firstOrNull(DISTANCE::matches),
        )
    }

    private fun facts(source: String?): List<String> =
        source.orEmpty().replace('\u00a0', ' ').replace('\u202f', ' ').split(SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }

    private fun isFigure(fact: String) = DISTANCE.matches(fact) || DURATION.matches(fact) || clock(fact) != null

    /** A time of day, alone or with one word beside it ("ETA", "Ankunft"). A road can have a time in its name. */
    private fun clock(fact: String): String? {
        val found = CLOCK.find(fact) ?: return null
        val beside = fact.removeRange(found.range).trim()
        return found.value.takeIf { ' ' !in beside && beside.none(Char::isDigit) }
    }
}

internal val routeAhead by lazy { RouteAhead(InternalProblems.mainScope()) }

/** The route a map app is running, as its own notification says. Only in memory. Main thread. */
internal class RouteAhead(private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    private val current = MutableStateFlow<NextTurn?>(null)

    /** Null also when the app's words were not understood, or are old. */
    val turn: StateFlow<NextTurn?> = current.asStateFlow()
    private val active = MutableStateFlow<String?>(null)

    /** The map app with a route now, understood or not. */
    val running: StateFlow<String?> = active.asStateFlow()
    private var key: String? = null

    @Volatile
    var identity: Any? = null
        private set
    private var expiry: Job? = null

    /** Presses the app's own button that ends its route. Null when its notification has none that is surely it. */
    var exit: (() -> Boolean)? = null
        private set

    private class Started(val app: String?, val to: NavDestination, val atMs: Long)

    @Volatile
    private var started: Started? = null

    /** Autobahn gave [app] the route to [to]. Null: Android's chooser may have picked another app. Any thread. */
    fun started(app: String?, to: NavDestination) {
        identity = Any()
        started = Started(app, to, now())
    }

    /**
     * Where the route goes that Autobahn asked for last. Null once it has ended, or when another app guides now. Any thread. [seen]: map apps'
     * notifications can be read, so one that shows no route soon after it was asked has none. Otherwise it counts for the length of a long drive.
     */
    fun trip(seen: Boolean): NavDestination? = started?.takeIf { s ->
        when (active.value) {
            null -> now() - s.atMs in 0..(if (seen) BEGINS_MS else UNSEEN_MS)
            s.app -> true
            else -> s.app == null
        }
    }?.to

    fun update(key: String, packageName: String, turn: NextTurn?, exit: (() -> Boolean)? = null) {
        if (this.key != key || active.value != packageName) identity = Any()
        this.key = key
        this.exit = exit
        active.value = packageName
        current.value = turn
        expiry?.cancel()
        expiry = if (turn == null) null else scope.launch {
            delay(STALE_MS)
            current.value = null
        }
    }

    fun end(key: String) {
        if (key != this.key) return
        clear()
        // A map app that has just got another route takes the old one's notification down first.
        started = started?.takeIf { now() - it.atMs in 0..TAKES_OVER_MS }
    }

    /** Its app ended it, as Autobahn asked it to. */
    fun over() {
        started = null
    }

    /** It can't be seen any more, which doesn't say that it is over. */
    fun clear() {
        identity = null
        key = null
        exit = null
        expiry?.cancel()
        active.value = null
        current.value = null
    }

    companion object {
        /** Map apps post at least every few hundred metres. Silent this long, the turn may be behind. */
        const val STALE_MS: Long = 180_000

        private const val TAKES_OVER_MS = 10_000L

        /** The person may have to press Start in the map app first. */
        private const val BEGINS_MS = 3 * 60_000L
        private const val UNSEEN_MS = 6 * 60 * 60_000L
    }
}
