// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.control.ControlReasons
import dev.quantumbagel.autobahn.assistant.android.control.UnavailableAppControl
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneOffset

class PlatformPortsTest {
    private class Source(var entries: List<PackageEntry>) : PackageSource {
        var queries = 0

        override fun entries(): List<PackageEntry> {
            queries++
            return entries
        }
    }

    private val entries = listOf(
        PackageEntry("org.example.music", "Example Music", launchable = true, mediaBrowserService = true),
        PackageEntry("org.example.clock", "Example Clock", launchable = true, mediaBrowserService = false),
        PackageEntry("org.example.headless", "Headless Player", launchable = false, mediaBrowserService = true),
        PackageEntry("org.example.closed", "Closed Music", launchable = true, mediaBrowserService = true),
        PackageEntry("dev.quantumbagel.autobahn", "Autobahn", launchable = true, mediaBrowserService = false),
    )

    private fun catalog(
        mode: DisplayMode = DisplayMode.LOCAL,
        control: AppControlPort = UnavailableAppControl(),
        grants: Set<Pair<String, Grant>> = emptySet(),
        now: () -> Long = { 0L },
        source: Source = Source(entries),
    ) = AndroidAppCatalog(
        source, { mode },
        MediaAcceptance { pkg -> mapOf("org.example.music" to true, "org.example.closed" to false)[pkg] },
        { control }, { pkg, g -> (pkg to g) in grants }, "dev.quantumbagel.autobahn", Clock { now() },
    )

    @Test
    fun `capabilities come from data - hosting by mode, browsing by observation, control by port`() {
        val caps =
            catalog(grants = setOf("org.example.music" to Grant.CONTROL)).capabilities().associateBy { it.packageName }
        assertFalse("Autobahn never lists itself", "dev.quantumbagel.autobahn" in caps)
        assertEquals(
            listOf("Closed Music", "Example Clock", "Example Music", "Headless Player"),
            caps.values.map { it.label })

        val music = caps.getValue("org.example.music")
        assertEquals(setOf(HostingMode.SYSTEM_SPLIT, HostingMode.SHORTCUT), music.hostingModes)
        assertEquals(MediaBrowsing.ACCEPTED, music.mediaBrowsing)
        assertTrue(music.controlGranted)
        assertFalse(music.shareGranted)
        assertEquals(ControlAvailability.Unavailable(ControlReasons.OFF), music.control)

        assertEquals(MediaBrowsing.REFUSED, caps.getValue("org.example.closed").mediaBrowsing)
        assertEquals(MediaBrowsing.NO_SERVICE, caps.getValue("org.example.clock").mediaBrowsing)
        assertEquals(emptySet<HostingMode>(), caps.getValue("org.example.headless").hostingModes)
        assertEquals(
            MediaBrowsing.NOT_TRIED,
            catalog().capabilitiesOf(PackageEntry("x.y", "X", true, true)).mediaBrowsing
        )

        val projected = catalog(DisplayMode.PROJECTED).capabilities().first { it.packageName == "org.example.music" }
        assertEquals(
            "third-party windows cannot be placed in the car picture",
            setOf(HostingMode.SHORTCUT),
            projected.hostingModes
        )
    }

    @Test
    fun `the host's own list of apps is the one the catalog uses, with the platform's media services`() {
        var own = listOf(ResolvedComponent("org.example.maps", "Maps"))
        val platform = object : PackageQueries {
            override fun launcherActivities(flags: Int): List<ResolvedComponent> = error("a second list")
            override fun mediaBrowserServices() = listOf(ResolvedComponent("org.example.maps", "Maps player"))
        }
        val source = AndroidPackageSource(AndroidPackageSource.SharedQueries({ own }, platform))
        assertEquals(listOf(PackageEntry("org.example.maps", "Maps", launchable = true, mediaBrowserService = true)), source.entries())

        val catalog = AndroidAppCatalog(
            source, { DisplayMode.LOCAL }, { null }, { UnavailableAppControl() }, { _, _ -> false },
            "dev.quantumbagel.autobahn", Clock { 0L },
        )
        assertEquals(1, catalog.installed().size)
        own = own + ResolvedComponent("org.example.new", "New")
        assertEquals("remembered for a while", 1, catalog.installed().size)
        catalog.refresh()
        assertEquals("until an app was installed", listOf("Maps", "New"), catalog.installed().map { it.label })
    }

    @Test
    fun `installed apps never claim embedding, a mirror, or browsing that was not accepted`() {
        val apps = catalog().installed().associateBy { it.packageName }
        apps.values.forEach {
            assertFalse(HostingMode.EMBEDDED in it.hostingModes)
            assertFalse(HostingMode.MIRROR in it.hostingModes)
            assertNull("control is unavailable by default", it.controlMechanism)
        }
        assertTrue(apps.getValue("org.example.music").mediaBrowsable)
        assertFalse(apps.getValue("org.example.closed").mediaBrowsable)
        assertFalse(
            "a service that was never tried is not browsable yet",
            apps.getValue("org.example.headless").mediaBrowsable
        )

        val available = object : AppControlPort by UnavailableAppControl() {
            override fun availability(packageName: String) = ControlAvailability.Available("assisted control")
        }
        assertEquals("assisted control", catalog(control = available).installed().first().controlMechanism)
    }

    @Test
    fun `the package list is cached briefly and refreshable`() {
        var now = 0L
        val source = Source(entries)
        val c = catalog(now = { now }, source = source)
        c.installed()
        c.installed()
        assertEquals(1, source.queries)
        now = 31_000
        c.installed()
        assertEquals(2, source.queries)
        c.refresh()
        c.installed()
        assertEquals(3, source.queries)
    }

    @Test
    fun `the default control port is unavailable with the reason and touches nothing`() = runTest {
        val port = UnavailableAppControl()
        assertTrue((port.availability("org.example.music") as ControlAvailability.Unavailable).reason.contains("accessibility service"))
        assertTrue(ControlReasons.OFF.contains("Assistant settings"))
        assertNull(port.windowToken(PaneId("p1")))
        val binding = PaneBinding(PaneId("p1"), 1, "w", "org.example.music")
        assertNull(port.inspect(binding))
        assertTrue(port.act(binding, UiAction(UiActionKind.CLICK, "0")) is ActOutcome.Refused)
    }

    private class Launcher(val handlers: Map<String, String>, var accept: Boolean = true) : IntentLauncher {
        val launched = ArrayList<String>()

        override fun handlerLabel(intent: ViewIntent): String? = handlers[intent.uri.substringBefore(':')]

        override fun launch(intent: ViewIntent): Boolean {
            launched += intent.uri
            return accept
        }
    }

    private val garden =
        NavDestination("garden-a", "Example Botanical Garden", "1 Park Road, Columbus, OH", 39.96, -83.00)

    @Test
    fun `navigation builds public intents and says it opens the app on the phone`() = runTest {
        assertEquals("geo:39.96,-83.0?q=39.96,-83.0(Example%20Botanical%20Garden)", IntentNavigation.geoUri(garden))
        assertEquals("google.navigation:q=39.96,-83.0", IntentNavigation.navigationUri(garden))
        val noCoords = garden.copy(latitude = null, longitude = null)
        assertEquals(
            "geo:0,0?q=Example%20Botanical%20Garden%2C%201%20Park%20Road%2C%20Columbus%2C%20OH",
            IntentNavigation.geoUri(noCoords)
        )

        val both = Launcher(mapOf("geo" to "Maps", "google.navigation" to "Maps"))
        val local = IntentNavigation(both) { DisplayMode.LOCAL }
        assertTrue(local.available)
        val start = local.navigate(garden, preview = false) as NavigationResponse.Requested
        assertFalse("guidance is never reported as observed", start.guidanceObserved)
        assertEquals("the label is the app's name only", "Maps", start.app)
        assertEquals(NavigationShown.OPENED_ON_PHONE, start.shown)
        assertEquals(listOf("google.navigation:q=39.96,-83.0"), both.launched)

        val projected = IntentNavigation(both) { DisplayMode.PROJECTED }.navigate(
            garden,
            preview = true
        ) as NavigationResponse.Requested
        assertEquals("Maps", projected.app)
        assertEquals("a geo: preview shows the place, it starts no route", NavigationShown.PLACE_ONLY, projected.shown)
        assertTrue(both.launched.last().startsWith("geo:"))
    }

    @Test
    fun `without a guidance handler start falls back to showing the place, and says so`() = runTest {
        val geoOnly = Launcher(mapOf("geo" to "Open Maps"))
        val r = IntentNavigation(geoOnly) { DisplayMode.LOCAL }.navigate(
            garden,
            preview = false
        ) as NavigationResponse.Requested
        assertEquals(
            NavigationResponse.Requested(
                "Open Maps",
                guidanceObserved = false,
                shown = NavigationShown.PLACE_ONLY
            ), r
        )

        assertFalse(IntentNavigation(Launcher(emptyMap())) { DisplayMode.LOCAL }.available)
        assertTrue(
            IntentNavigation(Launcher(emptyMap())) { DisplayMode.LOCAL }.navigate(
                garden,
                false
            ) is NavigationResponse.Unavailable
        )
        val refusing = Launcher(mapOf("geo" to "Maps"), accept = false)
        assertEquals(
            NavigationResponse.Unavailable("Android did not open Maps"),
            IntentNavigation(refusing) { DisplayMode.LOCAL }.navigate(garden, false),
        )
    }

    private fun links(app: String?, d: NavDestination, preview: Boolean = false) = MapLinks.of(app, d, preview)

    @Test
    fun `a map app is asked in its own words first and never for less than it can do`() {
        val words = garden.copy(latitude = null, longitude = null, address = null)
        assertEquals(listOf("google.navigation", "geo"), links(null, garden).map { it.uri.substringBefore(':') })
        assertEquals(
            MapLink("waze://?ll=39.96%2C-83.0&navigate=yes", route = true), links("com.waze", garden).first(),
        )
        assertEquals(
            "words are searched, which is no route yet", MapLink("waze://?q=Example%20Botanical%20Garden", route = false),
            links("com.waze", words).first { it.uri.startsWith("waze") },
        )
        assertEquals(
            MapLink(
                "osmand.api://navigate?dest_lat=39.96&dest_lon=-83.0&dest_name=Example%20Botanical%20Garden" +
                    "&profile=car&force=true",
                route = true,
            ),
            links("net.osmand.plus", garden).first(),
        )
        assertFalse(links("net.osmand", words).first { it.uri.startsWith("osmand") }.route)
        val organic = links("app.organicmaps.web", garden)
        assertEquals("om://map?v=1&ll=39.96,-83.0&n=Example%20Botanical%20Garden", organic.first { !it.route }.uri)
        assertEquals(
            "om://search?query=Example%20Botanical%20Garden",
            links("app.organicmaps", words).first { it.uri.startsWith("om:") }.uri,
        )
        for (app in listOf(null, "com.waze", "net.osmand", "app.organicmaps", "org.example.maps")) for (d in listOf(garden, words)) {
            val all = links(app, d)
            assertTrue("$app can always show the place", all.last().uri.startsWith("geo:"))
            assertEquals("routes first", all.sortedByDescending { it.route }, all)
            assertTrue("a preview asks for no route", links(app, d, preview = true).let { p -> p.isNotEmpty() && p.none { it.route } })
        }
    }

    /** Several map apps: each takes the schemes listed for it. */
    private class Apps(private val takes: Map<String, Set<String>>) : IntentLauncher {
        val launched = mutableListOf<ViewIntent>()
        override fun mapApps() = takes.keys.map { MapApp(it, it, guides = true) }
        override fun handlerLabel(intent: ViewIntent) =
            if (intent.packageName == null) "the map app you choose"
            else intent.packageName.takeIf { intent.uri.substringBefore(':') in takes[it].orEmpty() }

        override fun launch(intent: ViewIntent): Boolean {
            launched += intent
            return true
        }
    }

    @Test
    fun `the chosen map app gets the place, and an uninstalled choice asks again`() = runTest {
        val apps = Apps(mapOf("net.osmand" to setOf("osmand.api", "geo"), "app.organicmaps" to setOf("om", "geo")))
        fun navigation(chosen: String?) = IntentNavigation(apps, { MapHost(preferred = { chosen }) }) { DisplayMode.LOCAL }
        val route = navigation("net.osmand").navigate(garden, preview = false) as NavigationResponse.Requested
        assertEquals("net.osmand" to NavigationShown.OPENED_ON_PHONE, route.app to route.shown)
        val place = navigation("app.organicmaps").navigate(garden, preview = false) as NavigationResponse.Requested
        assertEquals("it takes no route link here", NavigationShown.PLACE_ONLY, place.shown)
        assertEquals(listOf("net.osmand", "app.organicmaps"), apps.launched.map { it.packageName })
        navigation("gone").navigate(garden, preview = false)
        assertEquals(null, apps.launched.last().packageName)
    }

    @Test
    fun `a map window on the display that asked comes before the phone`() = runTest {
        val apps = Apps(mapOf("maps" to setOf("geo")))
        val shown = NavigationResponse.Requested("Maps", false, NavigationShown.SHOWN_IN_PANE)
        var answer: NavigationResponse? = shown
        val navigation = IntentNavigation(apps, { MapHost(window = { _, _ -> answer }) }) { DisplayMode.PROJECTED }
        assertEquals(shown, navigation.navigate(garden, preview = false))
        assertTrue(apps.launched.isEmpty())
        answer = null
        navigation.navigate(garden, preview = false)
        assertEquals(1, apps.launched.size)
    }

    @Test
    fun `today, rail and preference adapters are thin and correct`() {
        // 2026-12-19 is a Saturday; 23:30 UTC is still Saturday in UTC and already Sunday at UTC+2.
        val t = java.time.Instant.parse("2026-12-19T23:30:00Z").toEpochMilli()
        assertEquals(DayOfWeek.SATURDAY, ClockToday(Clock { t }) { ZoneOffset.UTC }.weekday())
        assertEquals(DayOfWeek.SUNDAY, ClockToday(Clock { t }) { ZoneOffset.ofHours(2) }.weekday())

        val calls = ArrayList<String>()
        val rail = CallbackRailNavigator({ calls += "home" }, { calls += "back" })
        rail.home()
        rail.back()
        assertEquals(listOf("home", "back"), calls)

        val dir = java.nio.file.Files.createTempDirectory("prefs").toFile()
        val store = PreferenceFiles.store(dir)
        val memory = dev.quantumbagel.autobahn.assistant.memory.LongTermMemory(store, Clock { 1 })
        memory.remember("weekend screen", "wide")
        assertTrue(java.io.File(dir, "assistant/preferences.json").exists())
        assertEquals(
            "wide",
            dev.quantumbagel.autobahn.assistant.memory.LongTermMemory(PreferenceFiles.store(dir), Clock { 2 }).view()
                .single().value
        )
        dir.deleteRecursively()
    }
}
