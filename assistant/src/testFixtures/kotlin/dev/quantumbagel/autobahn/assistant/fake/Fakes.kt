// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.dashboard.WindowApps
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.Forecast
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.MediaSearchResponse
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.NotHere
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.ParkedCarPort
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.RailNavigator
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteApps
import dev.quantumbagel.autobahn.assistant.port.RouteEnd
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.SourceName
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.Today
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.port.WeatherDay
import dev.quantumbagel.autobahn.assistant.port.WeatherHour
import dev.quantumbagel.autobahn.assistant.port.WeatherPort
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebPage
import dev.quantumbagel.autobahn.assistant.port.WebPagePort
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.pane.ContentIdentity
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

// Deterministic fakes of every port, driven by synthetic corpora. Used by the tests, the benchmark and a simulated
// drive. They never touch the network, a clock other than the injected one, or real apps.

private fun terms(query: String): List<String> =
    query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it !in STOP }

private val STOP = setOf("the", "and", "for", "near", "with", "open", "what", "why", "how", "are", "does")

class FakeWebSearch(pages: List<WebHit>, private val clock: Clock, private val latencyMs: Long = 120) :
    WebSearchPort {
    val pages = pages.toMutableList()
    override var available: Boolean = true
    val queries = ArrayList<String>()
    val scopes = ArrayList<SearchScope>()

    /** As some services do, it can't leave out what is too old. */
    override suspend fun search(query: String, limit: Int, scope: SearchScope): WebSearchResponse {
        queries += query
        scopes += scope
        if (!available) return WebSearchResponse.Unavailable("offline")
        delay(latencyMs)
        val t = terms(query)
        val ranked = pages.map { p -> p to t.count { (p.title + " " + p.snippet).lowercase().contains(it) } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
            .filter { p -> scope.site.let { it == null || "//$it/" in p.url || ".$it/" in p.url } }
        return WebSearchResponse.Results(ranked.take(limit + 3), clock.nowMillis(), "fake-web")
    }
}

/** The pages behind the addresses. One that isn't here can't be read, and [read] tells what was asked for all the same. */
class FakeWebPages : WebPagePort {
    val pages = HashMap<String, WebPage>()
    val read = ArrayList<String>()

    override suspend fun read(url: String): PageResponse {
        read += url
        delay(300)
        return pages[url]?.let { PageResponse.Read(it) } ?: PageResponse.Unreadable("the site didn't answer in time")
    }
}

class FakePageOpener : PageOpener {
    var why: String? = null
    val opened = ArrayList<String>()

    override fun off(): String? = why

    override suspend fun open(url: String, app: String?): PageOpening {
        opened += url
        return PageOpening.HandedOver("Surfer")
    }
}

class FakePlaces(places: List<PlaceRecord>, private val clock: Clock, private val latencyMs: Long = 150) :
    PlacesPort {
    val places = places.toMutableList()
    override var available: Boolean = true
    val queries = ArrayList<Pair<String, String?>>()

    /** Why it answers nothing now. */
    var refuses: String? = null

    /** Of the last query. */
    var towards: NavDestination? = null

    /** The positions that were sent along, one for each query. */
    val around = ArrayList<Here.At?>()

    override suspend fun search(query: String, near: String?, limit: Int, here: Here.At?, openNow: Boolean, towards: NavDestination?): PlacesResponse {
        this.towards = towards
        queries += query to near
        around += here
        if (!available) return PlacesResponse.Unavailable("offline")
        refuses?.let { return PlacesResponse.Unavailable(it) }
        delay(latencyMs)
        val t = terms(query)
        // "Columbus Ohio" and "near me" are said too: any word of the area will do, and one without a name is no limit.
        val area = terms(near.orEmpty().substringBefore(',')).filter { it != "current" && it != "location" }
        val found = places.filter { p ->
            val text = "${p.name} ${p.category.orEmpty()}".lowercase()
            t.any { text.contains(it.removeSuffix("s")) } && (area.isEmpty() || area.any { p.address.lowercase().contains(it) })
        }
        return PlacesResponse.Results(found.take(limit), clock.nowMillis(), "fake-places")
    }
}

/** The buttons of the app windows. [comesUp]: whether an app that is started again appears. */
class FakeWindowApps : WindowApps {
    val pressed = ArrayList<String>()
    val down = HashSet<PaneId>()
    var comesUp = true

    /** What Back does in the app of that window. */
    var onBack: (PaneId) -> Unit = {}

    override fun failed(): Set<PaneId> = down.toSet()

    override suspend fun retry(pane: PaneId): PaneObservation {
        pressed += "retry $pane"
        if (!comesUp) return PaneObservation.Failed("it closed again")
        down -= pane
        return PaneObservation.Appeared
    }

    override fun back(pane: PaneId): Boolean = (pane !in down).also {
        if (!it) return@also
        pressed += "back $pane"
        onBack(pane)
    }
}

class FakeAppCatalog(apps: List<InstalledApp>) : AppCatalogPort {
    private val all = apps.toMutableList()

    override fun installed(): List<InstalledApp> = all.toList()

    var versions: Map<String, Long> = emptyMap()
    var usual: (AppKind) -> String? = { null }

    override fun usual(kind: AppKind): String? = usual.invoke(kind)

    override fun version(packageName: String): Long = versions[packageName] ?: 1

    fun uninstall(packageName: String) = all.removeAll { it.packageName == packageName }

    fun install(app: InstalledApp) {
        uninstall(app.packageName)
        all += app
    }
}

/** One app's media catalog. [searchable] false models an app whose browser service rejects third-party callers. */
class FakeMediaApp(
    val packageName: String,
    var searchable: Boolean,
    val unsupportedReason: String = "its media library does not accept Autobahn as a browsing client",
    var items: List<MediaItem> = emptyList(),
    var playback: PlaybackState = PlaybackState(PlaybackStatus.PAUSED),
    /** With [searchable] false: it still plays what it is asked for by name, as such apps say of themselves. */
    var byName: Boolean = false,
) {
    /** What it shows after it was told to play an item. Real ones have ids of their own, play something else, or don't listen. */
    var told: (itemId: String) -> PlaybackState = { PlaybackState(PlaybackStatus.PLAYING, it) }
}

class FakeMediaCatalog(apps: List<FakeMediaApp>, private val clock: Clock, private val latencyMs: Long = 200) :
    MediaCatalogPort {
    private val byPackage = apps.associateBy { it.packageName }
    val controlCalls = ArrayList<Triple<String, MediaAction, String?>>()
    val searches = ArrayList<Pair<String, String>>()

    /** How many looks at an app's playback still show it as it was before a command: a real player says a moment later. */
    var looksBehind = 0
    private val before = HashMap<String, Pair<PlaybackState, Int>>()

    fun app(packageName: String): FakeMediaApp? = byPackage[packageName]

    override suspend fun search(packageName: String, query: String, limit: Int): MediaSearchResponse {
        searches += packageName to query
        val app = byPackage[packageName]
            ?: return MediaSearchResponse.Unsupported("this app has no media library Autobahn can reach")
        if (!app.searchable) return if (app.byName) {
            MediaSearchResponse.ByName(MediaItem("by-name:$query", query, null, MediaKind.OTHER), clock.nowMillis())
        } else MediaSearchResponse.Unsupported(app.unsupportedReason)
        delay(latencyMs)
        val q = query.lowercase().trim()
        val t = terms(query)
        val found = app.items.filter { item ->
            val text = "${item.title} ${item.artist.orEmpty()}".lowercase()
            text.contains(q) || (t.isNotEmpty() && t.all { text.contains(it) })
        }
        return MediaSearchResponse.Results(found.take(limit), clock.nowMillis())
    }

    override fun playback(packageName: String): PlaybackState {
        before[packageName]?.takeIf { it.second > 0 }?.let { (old, looks) ->
            before[packageName] = old to looks - 1
            return old
        }
        return byPackage[packageName]?.playback ?: PlaybackState(PlaybackStatus.UNKNOWN)
    }

    override suspend fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse {
        controlCalls += Triple(packageName, action, itemId)
        val app = byPackage[packageName] ?: return MediaControlResponse.Unsupported("no media session")
        before[packageName] = app.playback to looksBehind
        app.playback = when (action) {
            MediaAction.PLAY -> itemId?.let(app.told) ?: PlaybackState(PlaybackStatus.PLAYING, app.playback.itemId)
            MediaAction.PAUSE -> app.playback.copy(status = PlaybackStatus.PAUSED)
            MediaAction.NEXT, MediaAction.PREVIOUS, MediaAction.QUEUE -> app.playback
        }
        return MediaControlResponse.Sent
    }
}

/** The player the playback keys go to: the app of [media] that plays, else the one [last] on the edge. */
class FakePlayer(private val media: FakeMediaCatalog, private val apps: AppCatalogPort) : PlayerPort {
    var last: String? = null
    var access = true
    val presses = ArrayList<MediaAction>()

    private fun app(): FakeMediaApp? = apps.installed().mapNotNull { media.app(it.packageName) }
        .firstOrNull { it.playback.status == PlaybackStatus.PLAYING } ?: last?.let(media::app)

    override suspend fun current(): Player? = app()?.takeIf { access }?.let { app ->
        Player(
            app.packageName, apps.installed().first { it.packageName == app.packageName }.label,
            app.playback.status == PlaybackStatus.PLAYING,
        )
    }

    override fun last(): String? = last

    override suspend fun perform(action: MediaAction): PlayerAnswer {
        if (!access) return PlayerAnswer.NeedsAccess
        val app = app() ?: return PlayerAnswer.NothingPlaying
        presses += action
        when (action) {
            MediaAction.PLAY -> app.playback = app.playback.copy(status = PlaybackStatus.PLAYING)
            MediaAction.PAUSE -> app.playback = app.playback.copy(status = PlaybackStatus.PAUSED)
            else -> {}
        }
        last = app.packageName
        return PlayerAnswer.Sent
    }
}

/** The person's kept places. Going to one asks [navigation] for its name, as a place without an address does. */
class FakeSavedPlaces(kept: List<SavedPlace>, private val navigation: NavigationPort) : SavedPlacesPort {
    val kept = kept.toMutableList()
    val recent = ArrayList<SavedPlace>()

    override suspend fun list(): List<SavedPlace> = kept.toList()

    override suspend fun recent(): List<SavedPlace> = recent.toList()

    override suspend fun go(name: String, avoid: Set<Avoid>): NavigationResponse =
        navigation.navigate(NavDestination(null, (kept + recent).first { it.name == name }.name, null, null, null, Way(avoid = avoid)), preview = false)

    override suspend fun losing(place: SavedPlace): List<SavedPlace> =
        kept.filter { it != place && (it.name.equals(place.name, ignoreCase = true) || place.role != null && it.role == place.role) }

    override suspend fun keep(place: SavedPlace, losing: List<SavedPlace>): PlaceChange {
        if (losing(place) != losing) return PlaceChange.GONE
        kept -= losing.toSet()
        kept += place
        return PlaceChange.DONE
    }

    override suspend fun rename(place: SavedPlace, name: String): PlaceChange {
        if (kept.any { it.name.equals(name, ignoreCase = true) }) return PlaceChange.TAKEN
        val at = kept.indexOf(place).takeIf { it >= 0 } ?: return PlaceChange.GONE
        kept[at] = place.copy(name = name)
        return PlaceChange.DONE
    }

    override suspend fun forget(place: SavedPlace): PlaceChange = if (kept.remove(place) || recent.remove(place)) PlaceChange.DONE else PlaceChange.GONE

    override suspend fun clearRecent(): PlaceChange = PlaceChange.DONE.also { recent.clear() }
}

/** A map app's route, as its notification would tell it. Autobahn started it if [trip] is set. */
class FakeRoute(private val navigation: FakeNavigation) : RoutePort {
    var look: RouteLook = RouteLook.None
    var trip: NavDestination? by navigation::started
    var apps = listOf(RouteApp("com.example.waymark", "Waymark Maps", stops = 9, avoid = Avoid.entries.toSet()))
    var chosen: RouteApp? = null

    /** What the app does when it is told to end its route; null: it can't be told. */
    var ends: Boolean? = true
    var told = 0

    fun runs(now: RouteNow?, to: NavDestination? = null) {
        look = RouteLook.Running(navigation.app, now)
        navigation.routeRunning = true
        trip = to
    }

    override fun look(): RouteLook = look

    override fun trip(): NavDestination? = trip

    override fun app(): RouteApp? = chosen ?: apps.firstOrNull()

    override suspend fun end(): RouteEnd {
        if (look !is RouteLook.Running) return RouteEnd.NoRoute
        val works = ends ?: return RouteEnd.NoWay(navigation.app)
        told++
        if (!works) return RouteEnd.Told(navigation.app)
        look = RouteLook.None
        navigation.routeRunning = false
        trip = null
        return RouteEnd.Ended(navigation.app)
    }

    override fun apps() = RouteApps(apps, chosen, app().takeIf { look is RouteLook.Running })

    override fun choose(packageName: String?): Boolean {
        chosen = apps.firstOrNull { it.packageName == packageName }
        return true
    }
}

class FakeHere(var here: Here = Here.Unknown(NotHere.NOT_ALLOWED)) : HerePort {
    /** Whether each look had to be precise. */
    val asked = ArrayList<Boolean>()

    override suspend fun now(precise: Boolean): Here = here.also { asked += precise }
}

class FakeParkedCar : ParkedCarPort {
    override var on = true
    override var inCar = false
    var spot: ParkedSpot? = null

    override suspend fun spot(): ParkedSpot? = spot

    override suspend fun keep(at: Here.At): Boolean {
        spot = ParkedSpot(at.latitude, at.longitude, at.accuracyM, at.atMs, sure = true)
        return true
    }

    override suspend fun forget() {
        spot = null
    }
}

/** Dry and mild everywhere, except where a test says otherwise. A day has the same hours as every other. */
class FakeWeather(private val clock: Clock) : WeatherPort {
    override val source = SourceName("Weather data by weather.example.test", "https://weather.example.test/")
    var available = true
    val towns = HashMap<String, List<Spot>>()

    /** The chance of rain at an hour of any day, by the place's own clock. */
    var rain: (hour: Int) -> Int = { 0 }

    /** Null: nobody is asked there. */
    var warnings: List<WeatherWarning>? = emptyList()
    val sent = ArrayList<String>()
    var zone: ZoneId = ZoneOffset.UTC

    override suspend fun find(name: String): WeatherAnswer<List<Spot>> {
        sent += name
        if (!available) return WeatherAnswer.Unavailable("no connection")
        return WeatherAnswer.Found((towns[name.lowercase()] ?: towns[name.substringBefore(',').lowercase()]).orEmpty())
    }

    override suspend fun forecast(at: Spot): WeatherAnswer<Forecast> {
        sent += "${at.latitude},${at.longitude}"
        if (!available) return WeatherAnswer.Unavailable("no connection")
        val now = Instant.ofEpochMilli(clock.nowMillis()).atZone(zone).truncatedTo(ChronoUnit.HOURS)
        fun hour(i: Int) = now.plusHours(i.toLong()).let { t ->
            val chance = rain(t.hour)
            WeatherHour(t.toInstant().toEpochMilli(), 12.0, 10.0, chance, if (chance >= 50) 1.0 else 0.0, if (chance >= 50) 61 else 3, 12.0, 24.0)
        }
        val days = (0..7).map { d ->
            val chance = (0..23).maxOf(rain)
            WeatherDay(now.toLocalDate().plusDays(d.toLong()), 8.0, 15.0, chance, if (chance >= 50) 4.0 else 0.0, if (chance >= 50) 61 else 3, 24.0)
        }
        return WeatherAnswer.Found(Forecast(zone, hour(0), (0..180).map(::hour), days, clock.nowMillis()))
    }

    override suspend fun warnings(at: Spot, zone: ZoneId): WeatherAnswer<List<WeatherWarning>>? = warnings?.let { WeatherAnswer.Found(it) }
}

class FakeNavigation(var app: String = "Maps") : NavigationPort {
    override var available: Boolean = true
    val requests = ArrayList<Pair<NavDestination, Boolean>>()

    /** A map app is running a route. */
    override var routeRunning: Boolean = false

    /** Where the route goes that was handed over last. */
    var started: NavDestination? = null

    /** Where the fake says the request ended up (the default says nothing, as ports written before this field did). */
    var shown: NavigationShown = NavigationShown.UNSPECIFIED

    override suspend fun navigate(destination: NavDestination, preview: Boolean): NavigationResponse {
        requests += destination to preview
        if (!preview) started = destination
        return NavigationResponse.Requested(app, guidanceObserved = false, shown = shown)
    }
}

/**
 * A fake app UI: screens of nodes and where each action leads. Windows have tokens per pane; [replaceWindow] models
 * the app being swapped out under a run.
 */
class FakeAppUi(
    val packageName: String,
    val available: Boolean,
    val unavailableReason: String,
    val screens: MutableMap<String, List<UiNode>>,
    val transitions: Map<String, String>,
    start: String,
    val refuse: Set<String> = emptySet(),
    /** By screen and control: what the app's player shows once it was pressed. */
    val plays: Map<String, String> = emptyMap(),
) {
    var screen: String = start

    /** The screen a search from another app leads to. The same one: it takes the search and shows nothing for it. Null: it takes none. */
    var searchedFromOutside: String? = null
}

class FakeAppControl(
    apps: List<FakeAppUi>,
    private val embedded: (PaneId) -> Boolean = { false },
    private val panePackage: (PaneId) -> String?,
) : AppControlPort {
    private val byPackage = apps.associateBy { it.packageName }
    private val windows = HashMap<PaneId, Int>()
    val acts = ArrayList<Pair<PaneBinding, UiAction>>()

    /** What each act that was carried out does by the control it used; null where that is nothing in particular. */
    val done = ArrayList<ConsequenceKind?>()

    /** How long an app takes to show what a press leads to. 0: it is there at once, and nothing waits. */
    var slowMs = 0L
    var clock: Clock = Clock { 0 }
    var onPlay: (packageName: String, title: String) -> Unit = { _, _ -> }
    private var coming: Pair<Long, () -> Unit>? = null

    /** What was on its way is there, if its time has come. */
    private fun arrive() {
        val (at, change) = coming ?: return
        if (clock.nowMillis() < at) return
        coming = null
        change()
    }

    private fun later(change: () -> Unit) {
        if (slowMs == 0L) return change()
        coming?.second?.invoke()
        coming = clock.nowMillis() + slowMs to change
    }

    override suspend fun changed(binding: PaneBinding, withinMs: Long): Boolean {
        val at = coming?.first ?: return delay(withinMs).let { false }
        delay(minOf(withinMs, maxOf(0, at - clock.nowMillis())))
        arrive()
        return coming == null
    }

    /** So many touches the app takes no notice of, as one that has only just started. */
    var deaf = 0

    /** An app that doesn't show what was sent through it: false. */
    var showsSent = true
    private var typed: String? = null

    /** Runs the tool said are over. */
    val released = ArrayList<PaneBinding>()

    /** The next acts find that the control changed since it was read. */
    var staleActs = 0

    /** Fields that show text of their own by now; the corpus lists each with only its hint. */
    private val filled = HashSet<Pair<String, String>>()

    /** The person has written [text] in a field of the app's present screen. */
    fun write(packageName: String, node: String, text: String) {
        val ui = byPackage.getValue(packageName)
        val nodes = ui.screens.getValue(ui.screen)
        (ui.screens as MutableMap)[ui.screen] = nodes.map { if (it.id == node) it.copy(label = text) else it }
        filled += packageName to node
    }

    override fun emptyFields(binding: PaneBinding): Set<String> = byPackage[binding.packageName]?.let { ui ->
        ui.screens[ui.screen].orEmpty().filter { UiActionKind.TYPE in it.actions }.map { it.id }
            .filter { binding.packageName to it !in filled }.toSet()
    }.orEmpty()

    /** Called while the tool waits for the screen to settle after an act. */
    var onSettle: (PaneBinding) -> Unit = {}

    /** Called by a test when an act should be observed as happening late or the window changes. */
    var beforeAct: (PaneBinding, UiAction) -> Unit = { _, _ -> }
    var onInspect: (PaneBinding) -> Unit = {}

    /** The apps that draw their buttons themselves, by package. */
    val drawn = HashMap<String, DrawnGame>()

    override suspend fun picture(binding: PaneBinding): Picture? = drawn[binding.packageName]?.takeIf { windowToken(binding.pane) == binding.windowToken }?.picture()

    override suspend fun touch(binding: PaneBinding, x: Float, y: Float): ActOutcome {
        if (windowToken(binding.pane) != binding.windowToken) return ActOutcome.Gone
        val game = drawn[binding.packageName] ?: return ActOutcome.Refused("there is no picture")
        game.touch(x, y)
        done += ConsequenceKind.SPEND_MONEY.takeIf { game.page == "bought" }
        return ActOutcome.Done
    }

    fun ui(packageName: String): FakeAppUi? = byPackage[packageName]

    override var off: String? = null

    fun replaceWindow(pane: PaneId) {
        windows[pane] = (windows[pane] ?: 0) + 1
    }

    override fun availability(packageName: String): ControlAvailability {
        val ui = byPackage[packageName]
            ?: return ControlAvailability.Unavailable("operating other apps needs an accessibility service, which is not enabled for Autobahn")
        return if (ui.available) ControlAvailability.Available("accessibility (user-enabled)") else ControlAvailability.Unavailable(
            ui.unavailableReason
        )
    }

    /** Why the display an app in a window runs on cannot be seen, as a phone that does not report it says; null: it is. */
    var windowsUnseen: String? = null

    override fun reach(pane: PaneId, content: PaneContent.App): ControlAvailability =
        windowsUnseen?.takeIf { content.mode == HostingMode.EMBEDDED }?.let { ControlAvailability.Unavailable(it) }
            ?: ControlAvailability.Available("accessibility (user-enabled)")

    override fun windowToken(pane: PaneId): String? {
        val pkg = panePackage(pane) ?: return null
        if (byPackage[pkg] == null || (windowsUnseen != null && embedded(pane))) return null
        return "win-${pane.value}-${windows[pane] ?: 0}"
    }

    override suspend fun inspect(binding: PaneBinding, find: String?): AppScreen? {
        arrive()
        if (windowToken(binding.pane) != binding.windowToken) return null
        val ui = byPackage[binding.packageName] ?: return null
        val nodes = ui.screens[ui.screen].orEmpty()
        onInspect(binding)
        return AppScreen(binding.windowToken, binding.packageName, nodes, title = nodes.firstOrNull { it.role == "title" }?.label, notice = nodes.any { it.role == "notice" })
    }

    override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome {
        // Nothing happens in the app then, so it is no act.
        if (action.kind == UiActionKind.SEARCH && byPackage[binding.packageName]?.searchedFromOutside == null) return ActOutcome.Refused("it takes no search from other apps")
        beforeAct(binding, action)
        if (staleActs > 0) {
            staleActs--
            return ActOutcome.Stale
        }
        acts += binding to action
        if (windowToken(binding.pane) != binding.windowToken) return ActOutcome.Gone
        val ui = byPackage[binding.packageName] ?: return ActOutcome.Gone
        if (deaf > 0) {
            deaf--
            return ActOutcome.Done
        }
        if (action.kind == UiActionKind.SEARCH) {
            later { ui.screen = ui.searchedFromOutside!! }
            return ActOutcome.Done
        }
        val does = ui.screens[ui.screen].orEmpty().firstOrNull { it.id == action.nodeId }?.consequence
        val key = "${ui.screen}/${action.nodeId ?: "-"}/${action.kind.name.lowercase()}"
        if (key in ui.refuse) return ActOutcome.Refused("the control did not respond")
        val to = ui.transitions[key] ?: ui.transitions["${ui.screen}/-/${action.kind.name.lowercase()}"]
        val plays = ui.plays["${ui.screen}/${action.nodeId}"].takeIf { action.kind == UiActionKind.CLICK }
        // Typing is observed as the field's new text, at once.
        if (action.kind == UiActionKind.TYPE) {
            typed = action.text
            write(binding.packageName, action.nodeId!!, action.text.orEmpty())
        }
        if (to != null || plays != null) later {
            to?.let { ui.screen = it }
            if (action.kind == UiActionKind.TYPE) write(binding.packageName, action.nodeId!!, action.text.orEmpty())
            plays?.let { onPlay(binding.packageName, it) }
        }
        // A message that was sent stands in the chat.
        if (does == ConsequenceKind.SEND_MESSAGE && showsSent) typed?.let {
            (ui.screens as MutableMap)[ui.screen] = ui.screens.getValue(ui.screen) + UiNode("lbl_new", "text", it, emptySet())
        }
        done += does
        return ActOutcome.Done
    }

    /** The key at the edge of the window, which needs no permission for the app. */
    fun back(pane: PaneId) {
        val ui = panePackage(pane)?.let(byPackage::get) ?: return
        ui.transitions["${ui.screen}/-/back"]?.let { ui.screen = it }
    }

    /** As the real one: until the change came and nothing followed for a while, or until none can be expected any more. */
    override suspend fun settle(binding: PaneBinding) {
        if (slowMs > 0) {
            delay(coming?.let { maxOf(0, it.first - clock.nowMillis()) + 350 } ?: 1_200)
            arrive()
        }
        onSettle(binding)
    }

    override fun release(binding: PaneBinding) {
        released += binding
    }
}

/** Answers confirmations from a queue, then as [person] does, else [default]; [hold] makes the next one wait until [release]. */
class ScriptedConfirmations(
    vararg answers: ConfirmationAnswer,
    private val default: ConfirmationAnswer = ConfirmationAnswer.DECLINED
) : ConfirmationPort {
    private val queue = ArrayDeque(answers.toList())
    val asked = ArrayList<ConfirmationRequest>()
    var hold: Boolean = false

    /** Somebody who reads the question before answering it. */
    var person: ((ConfirmationRequest) -> ConfirmationAnswer)? = null
    private var waiting: CompletableDeferred<ConfirmationAnswer>? = null

    fun answer(vararg answers: ConfirmationAnswer) = queue.addAll(answers)

    fun release(answer: ConfirmationAnswer) {
        waiting?.complete(answer)
    }

    /** What was only shown before it went ahead by itself. [stops]: somebody who stops it, or turns to it. */
    val shown = ArrayList<ConfirmationRequest>()
    var stops: ((ConfirmationRequest) -> ConfirmationAnswer?)? = null

    override suspend fun confirm(request: ConfirmationRequest): ConfirmationAnswer {
        if (request.countdown != null) {
            shown += request
            return stops?.invoke(request) ?: awaitCancellation()
        }
        asked += request
        if (hold) {
            val d = CompletableDeferred<ConfirmationAnswer>()
            waiting = d
            return d.await()
        }
        return queue.removeFirstOrNull() ?: person?.invoke(request) ?: default
    }
}

/** Records audio calls; [captureOpen] is the truth the stranded-microphone tests check. */
class FakeAudio : AudioPort {
    override val way get() = "phone, on_device"
    var captureOpen = false
        private set
    var speaking = false
        private set
    val log = ArrayList<String>()
    var permissionRequests = 0
        private set
    val spoken = ArrayList<String>()
    val voices = ArrayList<String?>()

    override fun requestPermission() {
        permissionRequests++
        log += "request"
    }

    override fun openCapture() {
        captureOpen = true
        log += "open"
    }

    override fun closeCapture() {
        captureOpen = false
        log += "close"
    }

    override fun finishUtterance() {
        log += "finish"
    }

    override fun speak(text: String, voice: String?) {
        speaking = true
        spoken += text
        voices += voice
        log += "speak"
    }

    override fun stopSpeaking() {
        speaking = false
        log += "stop-speaking"
    }

    /** The person wants to hear that work goes on. Off unless a test is about that. */
    override var fillsWaits = false
    var waiting = false
        private set

    override fun startWaiting() {
        waiting = true
    }

    override fun stopWaiting() {
        waiting = false
    }
}

class FakeRailNavigator : RailNavigator {
    var homes = 0
        private set
    var backs = 0
        private set

    override fun home() {
        homes++
    }

    override fun back() {
        backs++
    }
}

class FixedToday(var day: DayOfWeek) : Today {
    var minute: Int? = null

    override fun weekday(): DayOfWeek = day

    override fun minuteOfDay(): Int? = minute
}

/**
 * The renderer as far as the assistant can tell: when an edit's panes are awaited it "shows" them, reporting each to
 * the editor as appeared, or failed when the pane's app is not installed (or listed in [failing]). With a
 * [PaneRuntime] it also walks each shown pane to interactive, so pane generations are real.
 */
class SimulatedPaneHost(
    private val installed: () -> Set<String>,
    private val runtime: PaneRuntime? = null,
    private val labels: (String) -> String = { it },
) : OutcomeWatcher {
    val failing = HashSet<String>()
    var leavePending = false

    /** When true, the wait for panes never ends (only cancellation ends it): a renderer that never reports. */
    var hang = false

    override suspend fun await(editor: ScreenEditor, requestId: String, panes: Set<PaneId>): EditOutcome? {
        if (hang) kotlinx.coroutines.awaitCancellation()
        if (leavePending) return editor.outcome(requestId)
        for (pane in panes) {
            val content = editor.live.layout.content(pane) ?: continue
            val pkg = (content as? PaneContent.App)?.packageName
            if (pkg != null && (pkg !in installed() || pkg in failing)) {
                runtime?.let { r -> r.failed(pane, r.request(pane, content), "not installed") }
                editor.report(requestId, pane, PaneObservation.Failed("${labels(pkg)} is not installed on this phone."))
            } else {
                show(pane, content)
                editor.report(requestId, pane, PaneObservation.Appeared)
            }
        }
        return editor.outcome(requestId)
    }

    /** Requests [content] in [pane] and walks it to interactive. */
    fun show(pane: PaneId, content: PaneContent) {
        val r = runtime ?: return
        val g = r.request(pane, content)
        r.attached(pane, g)
        r.frameObserved(pane, g)
        r.identityObserved(pane, g, ContentIdentity.expectedFor(content))
    }
}
