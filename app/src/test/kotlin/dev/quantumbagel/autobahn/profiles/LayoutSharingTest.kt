// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class, ExperimentalSerializationApi::class)

package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.StoreRules
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.OpenedStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One layout to and from another person: what is in the file, what is not, and what happens with it here. */
class LayoutSharingTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val maps = PaneContent.App("org.example.maps", HostingMode.EMBEDDED, "Example Maps")
    private val music = PaneContent.App("org.example.tunes", HostingMode.EMBEDDED, "Example Tunes")
    private val mine: ScreenLayout =
        StarterLayouts.layout(StarterLayout.TWO_APPS).withContent(p1, maps).withContent(p2, music)

    private class Rig(
        scope: TestScope, val f: HomeFixture, installed: Set<String>, apps: Map<AppKind, List<LaunchableApp>>,
    ) {
        private var n = 0
        val sharing = LayoutSharing(
            scope = scope.backgroundScope,
            worker = StandardTestDispatcher(scope.testScheduler),
            editor = { f.controller.editor },
            registry = f.registry,
            installed = InstalledApps { it in installed },
            kinds = object : AppKinds {
                override fun kindOf(packageName: String): AppKind? =
                    apps.entries.firstOrNull { (_, of) -> of.any { it.packageName == packageName } }?.key

                override fun apps(kind: AppKind) = apps[kind].orEmpty().filter { it.packageName in installed }
            },
            newRequestId = { "share-${++n}" },
        )
        val ready get() = (sharing.stage.value as SharedStage.Ready).shared
    }

    private fun TestScope.rig(
        saved: List<NamedScreen> = emptyList(), installed: Set<String> = emptySet(),
        apps: Map<AppKind, List<LaunchableApp>> = emptyMap(), profile: DisplayProfile = DisplayProfiles.TABLET,
        doc: ScreenDocument = StarterLayouts.document(StarterLayout.CLOCK_MEDIA),
    ): Rig {
        val store = InMemoryScreenStore(StoreRules.initial(doc, Clock { 0L }).copy(named = saved))
        val f = HomeFixture(this, openStore = { OpenedStore(store, null) }, profile = profile)
        f.controller.start()
        runCurrent()
        return Rig(this, f, installed, apps)
    }

    private fun app(content: PaneContent.App) = LaunchableApp(content.packageName, content.label!!)
    private val kinds = mapOf(AppKind.MAPS to listOf(app(maps)), AppKind.MUSIC to listOf(app(music)))

    @Test
    fun aLayoutArrivesOnAnotherPhoneAsItWas() = runTest {
        val file = rig(saved = listOf(NamedScreen("Commute", mine)), apps = kinds).sharing.export("commute")!!
        assertEquals("Commute.autobahn.json", file.fileName)
        val other = rig(installed = setOf(maps.packageName, music.packageName))
        val onScreen = other.f.state.document!!
        other.sharing.open(file.bytes, fromOutside = true)
        runCurrent()
        assertTrue(other.sharing.arrived.value)
        assertEquals(SharedLayout("Commute", mine, emptyList()), other.ready)
        assertEquals("nothing happens before Add", emptyList<String>(), other.f.state.namedScreens)
        other.sharing.add()
        runCurrent()
        assertEquals(SharedStage.Added("Commute"), other.sharing.stage.value)
        assertEquals(mine, other.f.state.savedScreens.single().layout)
        assertEquals("what is on screen stays", onScreen.layout, other.f.state.document!!.layout)
    }

    // ------------------------------------------------------------------ nothing personal

    private fun keysOf(e: JsonElement, out: MutableSet<String>) {
        when (e) {
            is JsonObject -> e.forEach { (k, v) -> out += k; if (k != "kinds" && k != "config") keysOf(v, out) }
            is JsonArray -> e.forEach { keysOf(it, out) }
            else -> Unit
        }
    }

    @Test
    fun theFileHasTheLayoutAndNothingAboutTheCarThePersonOrThePhone() = runTest {
        val personal = mine.copy(minimized = p2).withContent(
            p1, PaneContent.Tile("vehicle", mapOf("reading" to "gear", "home" to "12 Example Street")),
        )
        val doc = StarterLayouts.document(StarterLayout.CLOCK_MEDIA).let {
            it.copy(rail = it.rail.copy(shortcuts = listOf(Shortcut("org.example.bank", "Bank"))), theme = it.theme.copy(wallpaper = "user-1"))
        }
        val r = rig(saved = listOf(NamedScreen("Commute", personal), NamedScreen("Private", mine)), apps = kinds, doc = doc)
        val text = String(r.sharing.export("Commute")!!.bytes)
        val keys = mutableSetOf<String>()
        keysOf(Json.parseToJsonElement(text), keys)
        val allowed = setOf(
            "format", "schema", "name", "layout", "kinds", "panes", "wide", "portrait", "id", "content", "type", "tileId",
            "config", "packageName", "mode", "label", "axis", "children", "pane", "weight",
        )
        assertEquals(emptySet<String>(), keys - allowed)
        for (word in listOf("Example Street", "bank", "user-1", "Private", "minimized", "\"rail\"", "\"theme\"")) {
            assertFalse(word, text.contains(word, ignoreCase = true))
        }
        assertTrue("a tile's own choice is part of the layout", text.contains("gear"))
        // Any field the format can ever write is one of these.
        val fields = LayoutFile.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName) }
        assertEquals(listOf("format", "schema", "name", "layout", "kinds"), fields)
        assertNull(r.sharing.export("No such layout"))
    }

    // ------------------------------------------------------------------ another phone's apps

    @Test
    fun aMissingMapsAppIsReplacedByTheOneHereAndAnotherMissingAppKeepsItsWindow() = runTest {
        val file = rig(saved = listOf(NamedScreen("Commute", mine)), apps = mapOf(AppKind.MAPS to listOf(app(maps))))
            .sharing.export("Commute")!!
        val ours = LaunchableApp("org.example.atlas", "Atlas")
        val r = rig(installed = setOf(ours.packageName), apps = mapOf(AppKind.MAPS to listOf(ours)))
        r.sharing.open(file.bytes)
        runCurrent()
        assertFalse(r.sharing.arrived.value)
        val shared = r.ready
        assertEquals(PaneContent.App(ours.packageName, HostingMode.EMBEDDED, "Atlas"), shared.layout.content(p1))
        assertEquals(music, shared.layout.content(p2))
        assertEquals(listOf(SharedAppNote("Example Maps", "Atlas"), SharedAppNote("Example Tunes", null)), shared.notes)
        r.sharing.add()
        runCurrent()
        assertEquals(shared.layout, r.f.state.savedScreens.single().layout)
    }

    @Test
    fun oneAppNeverStandsInTwice() = runTest {
        val second = PaneContent.App("org.example.maps2", HostingMode.EMBEDDED, "Other Maps")
        val both = mapOf(AppKind.MAPS to listOf(app(maps), app(second)))
        val file = rig(saved = listOf(NamedScreen("Two", mine.withContent(p2, second))), apps = both).sharing.export("Two")!!
        val ours = LaunchableApp("org.example.atlas", "Atlas")
        val r = rig(installed = setOf(ours.packageName), apps = mapOf(AppKind.MAPS to listOf(ours)))
        r.sharing.open(file.bytes)
        runCurrent()
        assertEquals(listOf("Atlas", null), r.ready.notes.map { it.instead })
        r.sharing.add()
        runCurrent()
        assertTrue("${r.sharing.stage.value}", r.sharing.stage.value is SharedStage.Added)
    }

    // ------------------------------------------------------------------ names, fit and damaged files

    @Test
    fun aNameThatIsTakenGetsTheNextNumberAndNothingIsReplaced() = runTest {
        val file = rig(saved = listOf(NamedScreen("Commute", mine))).sharing.export("Commute")!!
        val own = StarterLayouts.layout(StarterLayout.ONE_APP)
        val r = rig(saved = listOf(NamedScreen("commute", own)))
        r.sharing.open(file.bytes)
        runCurrent()
        assertEquals("Commute 2", r.ready.name)
        r.sharing.add()
        runCurrent()
        assertEquals(listOf("commute", "Commute 2"), r.f.state.namedScreens)
        assertEquals(own, r.f.state.savedScreens.first().layout)
    }

    @Test
    fun aLayoutFromALargerDisplayIsSizedForThisOneAndOneWithNoRoomSaysSo() = runTest {
        // 20 % of a 1280 dp tablet is enough for an app. On this 800 dp display it takes some of its neighbour's room.
        val uneven = mine.copy(
            wide = (mine.wide as dev.quantumbagel.autobahn.core.screen.LayoutNode.Split).let { s ->
                s.copy(children = listOf(s.children[0].withWeight(3.0), s.children[1].withWeight(1.0)))
            },
        )
        val file = rig(saved = listOf(NamedScreen("Uneven", uneven))).sharing.export("Uneven")!!
        val compact = rig(profile = DisplayProfiles.COMPACT)
        compact.sharing.open(file.bytes)
        compact.sharing.add()
        runCurrent()
        assertEquals(SharedStage.Added("Uneven"), compact.sharing.stage.value)
        val fit = FitValidator(compact.f.registry, LayoutSolver(CompatProfiles.builtIn()))
        val added = StarterLayouts.document(StarterLayout.CLOCK_MEDIA).copy(layout = compact.f.state.savedScreens.single().layout)
        assertEquals(emptyList<Any>(), fit.validate(added, listOf(DisplayProfiles.COMPACT)))

        val small = rig(profile = DisplayProfile("This device", 420, 340, 160))
        small.sharing.open(file.bytes)
        small.sharing.add()
        runCurrent()
        val refused = small.sharing.stage.value as SharedStage.Refused
        assertTrue(refused.reason, refused.reason.contains("needs more room on This device"))
        assertEquals(emptyList<String>(), small.f.state.namedScreens)
    }

    private fun refusal(text: String) = (LayoutFileCodec.decode(text.toByteArray()) as Parsed.Invalid).reason

    @Test
    fun aFileThatIsNotALayoutIsRefusedInWordsAndNeverCrashes() = runTest {
        val good = String(rig(saved = listOf(NamedScreen("Commute", mine)), apps = kinds).sharing.export("Commute")!!.bytes)
        assertTrue(LayoutFileCodec.decode(good.toByteArray()) is Parsed.Ok)
        assertTrue(refusal("{not json").contains("isn't a shared layout"))
        assertTrue(refusal("[]").contains("isn't a shared layout"))
        assertTrue(refusal("""{"format":"autobahn-profile","schema":1}""").contains("Backup page"))
        assertTrue(refusal(good.replace("\"schema\": 1", "\"schema\": 2")).contains("newer version"))
        assertTrue(refusal(good.replace("\"pane\": \"p2\"", "\"pane\": \"p9\"")).contains("damaged"))
        assertTrue(refusal(good.replace("\"name\": \"Commute\"", "\"name\": \"\\u0007\"")).contains("damaged"))
        assertTrue(refusal(" ".repeat(LayoutFileCodec.MAX_BYTES + 1)).contains("too large"))
        assertTrue(refusal("[".repeat(40) + "]".repeat(40)).contains("isn't a shared layout"))
        // A kind from a newer build is not a reason to refuse a layout.
        val newer = LayoutFileCodec.decode(good.replace("\"music\"", "\"podcasts\"").toByteArray()) as Parsed.Ok
        assertEquals(mapOf(maps.packageName to AppKind.MAPS), newer.value.kinds)

        val r = rig()
        r.sharing.open(null)
        runCurrent()
        assertTrue(r.sharing.stage.value is SharedStage.Refused)
        r.sharing.dismiss()
        assertEquals(SharedStage.Idle, r.sharing.stage.value)
    }
}
