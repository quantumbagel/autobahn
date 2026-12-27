// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.home.HomeUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The words of a map app's ongoing notification, already plain and bounded. */
internal data class RouteNotice(val packageName: String, val title: String?, val text: String?, val sub: String?)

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
) {
    // Where someone drives does not belong in a log.
    override fun toString(): String = "NextTurn($packageName)"
}

/**
 * Reads [RouteNotice]s of the common map apps. All of them are taken to lead the title with the distance to the turn,
 * alone or followed by what to do, and to separate facts with a dot or a line:
 *
 * | App | Title | Text | Beside the app's name |
 * | --- | --- | --- | --- |
 * | Google Maps | `300 m`, `300 m – Turn left` | the road or the turn | `12 min · 5.6 km · 10:45 ETA` |
 * | OsmAnd | `200 m • Turn left` | the road, then `5.6 km • 12 min • 10:45` | |
 * | Organic Maps | `200 m` | the road | |
 *
 * These formats are **unconfirmed**: they were written down without a device. Whatever does not fit them gives null, and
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
        val distance = led?.groupValues?.get(1) ?: title.firstOrNull()?.takeIf(DISTANCE::matches) ?: return null
        val said = (listOfNotNull(led?.groupValues?.get(2)) + title.drop(1)).filterNot(::isFigure).joinToString(" ")
        val rest = facts(notice.text) + facts(notice.sub)
        val road = facts(notice.text).firstOrNull { !isFigure(it) }
        if (said.isEmpty() && road == null) return null
        return NextTurn(
            notice.packageName, distance,
            turn = said.ifEmpty { null }, road = road.takeUnless { it == said },
            eta = rest.firstNotNullOfOrNull(::clock), left = rest.firstOrNull(DURATION::matches),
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
internal class RouteAhead(private val scope: CoroutineScope) {
    private val current = MutableStateFlow<NextTurn?>(null)

    /** Null also when the app's words were not understood, or are old. */
    val turn: StateFlow<NextTurn?> = current.asStateFlow()
    private val active = MutableStateFlow<String?>(null)

    /** The map app with a route now, understood or not. */
    val running: StateFlow<String?> = active.asStateFlow()
    private var key: String? = null
    private var expiry: Job? = null

    fun update(key: String, packageName: String, turn: NextTurn?) {
        this.key = key
        active.value = packageName
        current.value = turn
        expiry?.cancel()
        expiry = if (turn == null) null else scope.launch {
            delay(STALE_MS)
            current.value = null
        }
    }

    fun end(key: String) {
        if (key == this.key) clear()
    }

    fun clear() {
        key = null
        expiry?.cancel()
        active.value = null
        current.value = null
    }

    companion object {
        /** Map apps post at least every few hundred metres. Silent this long, the turn may be behind. */
        const val STALE_MS: Long = 180_000
    }
}

/**
 * Whether one window fills the display and hides the next turn: neither the map app that guides nor the Navigation tile.
 * [front]: the app of a window that was brought to the front.
 */
internal fun turnHidden(ui: HomeUiState, guest: Guest?, front: String?, onCar: Boolean, guide: String): Boolean {
    val over = guest?.takeIf { ui.appsOnCar == onCar && it.hosted && it.expanded && it.pane().isNotEmpty() }?.packageName
    val app = over ?: front
    if (app != null) return app != guide
    val document = ui.document ?: return false
    return when (val large = document.fullscreen?.let(document.layout::content)) {
        null -> false
        is PaneContent.App -> large.packageName != guide
        is PaneContent.Tile -> large.tileId != BuiltInTiles.PLACES
        else -> true
    }
}

/** Whether the Navigation tile is on screen, where it asks its own questions. [front] as in [turnHidden]. */
internal fun placesTileShown(ui: HomeUiState, front: String?): Boolean {
    val layout = ui.document?.layout ?: return false
    if (front != null || ui.editing) return false
    return layout.panes.any {
        (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.PLACES && !layout.isMinimized(it.id) &&
                (ui.document.fullscreen == null || ui.document.fullscreen == it.id)
    }
}
