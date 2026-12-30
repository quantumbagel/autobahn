// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class, ExperimentalSerializationApi::class)

package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.carlink.CarPreference
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.ComponentRef
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.home.OpenedStore
import dev.quantumbagel.autobahn.display.AppAlerts
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.FakeMessages
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.talk.FaultyStoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val music = "com.example.music"

    /** Three windows with apps that are installed everywhere, so that nothing but the test's own changes is missing. */
    private val three = TestTiles.screen().let { doc ->
        doc.copy(layout = doc.layout.copy(panes = doc.layout.panes.map {
            it.copy(content = PaneContent.App("com.example.${it.id.value}", HostingMode.SHORTCUT, it.id.value))
        }))
    }

    private inner class Rig(
        scope: TestScope,
        installed: Set<String> = setOf(music),
        val files: FaultyStoreFiles = FaultyStoreFiles(),
    ) {
        private val here = InstalledApps { it in installed || three.layout.panes.any { p -> it == (p.content as PaneContent.App).packageName } }
        val f = HomeFixture(scope, { OpenedStore(InMemoryScreenStore(three, Clock { 1_000L }), null) }, installed = installed)
        val carStore = InMemoryCarPreferenceStore()
        var assistant: ProfileAssistant? = ProfileAssistant("en-gb-x-voice", "BRIEF")
        val applied = mutableListOf<ProfileAssistant>()
        var assistantFails = false
        val personal = FakePersonalSettings()
        val solver = LayoutSolver()
        var ids = 0
        val service = ProfileService(
            editor = { f.controller.editor },
            cars = CarPreferences(carStore),
            assistant = object : AssistantPreferencesPort {
                override fun read() = assistant
                override fun apply(preferences: ProfileAssistant) {
                    check(!assistantFails) { "the assistant is not there" }
                    applied += preferences
                }
            },
            personal = personal,
            installed = here,
            capability = AppCapabilityCheck(here, FakeMessages) { false },
            fit = FitValidator(f.registry, solver),
            displays = { listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT) },
            backup = folder.root.toPath().resolve("profiles/before-import.json"),
            newRequestId = { "import-${++ids}" },
            files = files,
        )

        /** Applies, where what is here can be saved first. */
        suspend fun restore(preview: ProfilePreview, replaceExisting: Boolean) =
            service.apply(preview, replaceExisting) as ApplyOutcome.Applied
    }

    private fun TestScope.started(rig: Rig): Rig {
        rig.f.controller.start()
        runCurrent()
        return rig
    }

    @Test
    fun aProfileRoundTripsExactly() = runTest {
        val r = started(Rig(this))
        r.f.send(
            EditIntent.Pin(music, "Music"),
            EditIntent.SaveAs("Weekend"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
            EditIntent.SaveAs("Work"),
        )
        runCurrent()
        r.carStore.put("acme/roadster/2026", CarPreference("Weekend", ThemeMode.NIGHT, "Work"))
        r.personal.fill()
        val exported = r.service.export()
        assertEquals(listOf("Weekend", "Work"), exported.screens.map { it.name })
        assertEquals(1, exported.live.rail.shortcuts.size)
        val text = ProfileCodec.encode(exported)
        val decoded = ProfileCodec.decode(text.toByteArray())
        val read = decoded as? ProfileRead.Ok ?: throw AssertionError("$decoded\n$text")
        assertEquals(exported, read.profile)
        assertEquals(text, ProfileCodec.encode(read.profile))
    }

    // ------------------------------------------------------------------ automations, places, apps and units

    private val lowFuel = AutomationRule(
        id = "low-fuel", name = "Low fuel",
        trigger = Trigger.SignalCrossed("fuel_level", Trigger.Direction.BELOW, 15.0),
        conditions = listOf(Condition.Expr("speed < 5 km/h")),
        actions = listOf(ActionSpec("open_app", mapOf("package" to music, "label" to "Music"), Allowance.ANY_STATE)),
        limits = Limits(600_000, oncePerTrip = true),
    )

    /** One of everything a person can have made. */
    private fun FakePersonalSettings.fill() {
        engine.propose(lowFuel)
        engine.approve(lowFuel.id, lowFuel.fingerprint)
        places += listOf(ProfilePlace("Home", "1 Example Road", 39.96, -83.0, "HOME"), ProfilePlace("12 Example Street"))
        display.updateProfile(music) { it.copy(alerts = AppAlerts.SILENT, densityDpi = 240, preferredFps = 30) }
        display.setUnits(UnitChoice.UK)
    }

    @Test
    fun everythingAPersonMadeComesBackOnANewPhoneAndAutomationsWaitForApproval() = runTest {
        val source = started(Rig(this)).apply { personal.fill() }
        val bytes = ProfileCodec.encode(source.service.export()).toByteArray()
        val target = started(Rig(this))
        val preview = target.service.preview((ProfileCodec.decode(bytes) as ProfileRead.Ok).profile)
        assertEquals(listOf("Low fuel"), preview.automations)
        assertEquals(listOf(2, 1), listOf(preview.places, preview.apps))
        assertEquals(UnitChoice.UK, preview.units)
        assertTrue("a preview changes nothing", target.personal.automations().isEmpty() && target.personal.places.isEmpty())

        val report = target.restore(preview, replaceExisting = false)
        assertEquals(emptyList<NotApplied>(), report.refused)
        val rule = target.personal.automations().single()
        assertEquals(lowFuel.fingerprint, rule.fingerprint)
        assertEquals("it does nothing until it is approved here", false, rule.isApproved)
        assertEquals(source.personal.places, target.personal.places)
        assertEquals(source.personal.display.profiles.value, target.personal.display.profiles.value)
        assertEquals(UnitChoice.UK, target.personal.units())
        val text = String(bytes)
        for (word in listOf("approv", lowFuel.fingerprint)) assertTrue(word, !text.contains(word))
    }

    @Test
    fun anAutomationThatIsHereAlreadyStaysApprovedAndAnotherWithItsIdGetsItsOwn() = runTest {
        val r = started(Rig(this)).apply { personal.fill() }
        val mine = r.service.export()
        assertEquals(emptyList<String>(), r.service.preview(mine).automations)
        val other = mine.automations.single().copy(name = "Nearly empty", limits = Limits(1_000))
        val report = r.restore(r.service.preview(mine.copy(automations = mine.automations + other)), false)
        assertEquals("only one of an id is read", emptyList<NotApplied>(), report.refused)
        r.restore(r.service.preview(mine.copy(automations = listOf(other))), false)
        val rules = r.personal.automations()
        assertEquals(listOf("low-fuel" to true, "low-fuel-2" to false), rules.map { it.id to it.isApproved })
    }

    @Test
    fun whatCannotBeAddedIsSaidAndTheRestIs() = runTest {
        val r = started(Rig(this))
        val broken = ProfileAutomation("x", "Broken", Trigger.SignalCrossed("warp", Trigger.Direction.ABOVE, 1.0), actions = lowFuel.actions)
        val good = ProfileAutomation("y", "Good", lowFuel.trigger, actions = lowFuel.actions)
        r.personal.places += (1..11).map { ProfilePlace("Place $it") }
        val file = r.service.export().copy(
            automations = listOf(broken, good), places = listOf(ProfilePlace("Home"), ProfilePlace("Work")),
            apps = listOf(ProfileApp("com.example.x", alerts = "FROM_A_NEWER_BUILD", densityDpi = 9_999, preferredFps = 30)),
        )
        val report = r.restore(r.service.preview(file), replaceExisting = false)
        assertEquals(listOf("Good"), r.personal.automations().map { it.name })
        assertEquals(listOf("Broken", "Work"), report.refused.map { it.name })
        assertEquals(listOf("Good"), report.automations)
        assertEquals(12, r.personal.places.size)
        assertEquals(AppProfile(preferredFps = 30), r.personal.display.profile("com.example.x"))

        r.personal.storage = false
        val unsaved = r.restore(r.service.preview(file.copy(automations = listOf(good.copy(name = "Late")))), false)
        assertTrue("${unsaved.refused}", unsaved.refused.any { it.name == "Late" && "couldn't be saved" in it.reason })
    }

    @Test
    fun aBackupFromBeforeThisIsReadAsItAlwaysWasAndTouchesNoneOfIt() = runTest {
        val r = started(Rig(this)).apply { personal.fill() }
        val old = r.service.export().copy(automations = emptyList(), places = emptyList(), apps = emptyList(), units = null)
        val text = ProfileCodec.encode(old).replace("\"schema\": 2", "\"schema\": 1")
        assertTrue(text.contains("\"schema\": 1"))
        val read = (ProfileCodec.decode(text.toByteArray()) as ProfileRead.Ok).profile
        r.restore(r.service.preview(read), replaceExisting = false)
        assertEquals(1, r.personal.automations().size)
        assertEquals(2, r.personal.places.size)
        assertEquals(UnitChoice.UK, r.personal.units())
    }

    @Test
    fun listsInAFileAreBoundedAndCleaned() = runTest {
        val r = started(Rig(this))
        val a = ProfileAutomation("a", "A", lowFuel.trigger, actions = lowFuel.actions)
        val file = r.service.export().copy(
            automations = List(150) { a.copy(id = "a$it") } + a.copy(id = "b", name = "bad\u0007name"),
            places = listOf(ProfilePlace("  Home  "), ProfilePlace("home"), ProfilePlace("\u0007")) + List(40) { ProfilePlace("P$it") },
            apps = List(400) { ProfileApp("com.example.a$it") } + ProfileApp("not a package"),
        )
        val clean = ProfileCodec.sanitize(file)
        assertEquals(ProfileCodec.MAX_AUTOMATIONS, clean.automations.size)
        assertEquals(12, clean.places.size)
        assertEquals("Home", clean.places.first().label)
        assertEquals(ProfileCodec.MAX_APPS, clean.apps.size)
    }

    // ------------------------------------------------------------------ no secrets

    /**
     * Every field name the export model can serialize, at any depth, including every subtype of a sealed type. A new
     * field fails this test until it is reviewed and added here; a field whose name suggests a secret is refused.
     */
    private val allowed = setOf(
        // ProfileFile
        "format", "schema", "live", "screens", "cars", "assistant",
        // ProfileScreen, ProfileNamedScreen
        "layout", "rail", "theme", "activeScreen", "name",
        // ScreenLayout, Pane, LayoutNode
        "panes", "wide", "compact", "portrait", "id", "content", "type", "pane", "weight", "axis", "children",
        // ScreenLayout: the id of one of its own panes, nothing more
        "minimized",
        // PaneContent: Tile, App, Widget (ComponentRef)
        "tileId", "packageName", "mode", "label", "provider", "className",
        // RailConfig, Shortcut
        "dock", "shortcuts", "autoDock",
        // The same layout and pins again, where there are more than an earlier build accepts
        "whole", "alsoMinimized", "moreShortcuts",
        // ThemeRef
        "accent", "textScale", "iconScale", "wallpaper",
        // ProfileCar
        "car", "lastScreen", "defaultScreen", "themeMode",
        // ProfileAssistant
        "voice", "verbosity",
        // ProfileFile, since schema 2
        "automations", "places", "apps", "units",
        // ProfileAutomation with :vehicle's Trigger, Condition, ActionSpec and Limits. No approval and no run.
        "trigger", "conditions", "actions", "limits", "dwellMs", "parkedDwellMs", "signal", "direction", "threshold",
        "text", "command", "parameters", "allowance", "cooldownMs", "oncePerTrip",
        // ProfilePlace: an address or a position belongs to a place the person kept.
        "address", "latitude", "longitude", "pin",
        // ProfileApp
        "alerts", "densityDpi", "orientation", "preferredFps",
    )

    private val forbidden = listOf(
        "key", "token", "secret", "password", "credential", "endpoint", "url", "grant", "memory", "identity",
        "certificate", "vault", "access", "account", "location", "latitude", "longitude",
    )

    private fun walk(
        d: SerialDescriptor,
        names: MutableSet<String>,
        types: MutableSet<String>,
        seen: MutableSet<String>
    ) {
        if (!seen.add(d.serialName)) return
        types += d.serialName
        // Lists, maps and sealed wrappers contribute only their element types, not names.
        if ((d.kind == StructureKind.CLASS || d.kind == StructureKind.OBJECT) && !d.isInline) {
            for (i in 0 until d.elementsCount) names += d.getElementName(i)
        }
        for (child in d.elementDescriptors) walk(child, names, types, seen)
    }

    @Test
    fun noSecretBearingFieldOrTypeIsReachableFromTheExportModel() {
        val names = mutableSetOf<String>()
        val types = mutableSetOf<String>()
        walk(ProfileFile.serializer().descriptor, names, types, mutableSetOf())
        // Sealed types list their subtypes by serial name ("pane", "split", "tile", "app" ...); those are not fields.
        val fields = names.toList()
        val unexpected = fields.filterNot { it in allowed }
        assertEquals(
            "fields reachable from the export model that are not on the allowlist",
            emptyList<String>(),
            unexpected
        )
        for (f in fields) {
            val lower = f.lowercase()
            assertTrue("field '$f' looks secret-bearing", forbidden.none { lower.contains(it) } || f == "packageName")
        }
        val secretTypes = types.filter { t ->
            listOf("Credential", "Vault", "Identity", "Grant", "Memory", "Provider", "Settings", "Endpoint", "Secret")
                .any { t.contains(it) }
        }
        assertEquals("secret-bearing types reachable from the export model", emptyList<String>(), secretTypes)
    }

    private fun keysOf(e: JsonElement, out: MutableSet<String>) {
        when (e) {
            // An action's parameters are a map of data (bounded by its owner's limits), not fields.
            is JsonObject -> e.forEach { (k, v) -> out += k; if (k != "parameters") keysOf(v, out) }
            is JsonArray -> e.forEach { keysOf(it, out) }
            else -> Unit
        }
    }

    @Test
    fun theSerializedJsonOfAFullProfileUsesOnlyAllowlistedKeys() = runTest {
        val r = started(Rig(this))
        r.f.send(
            EditIntent.Pin(music, "Music"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(music, HostingMode.SHORTCUT, "Music")),
            EditIntent.SaveAs("Weekend"),
        )
        runCurrent()
        r.carStore.put("acme/roadster/2026", CarPreference("Weekend", ThemeMode.NIGHT, "Weekend"))
        r.personal.fill()
        val full = r.service.export().let { p ->
            p.copy(
                live = p.live.copy(
                    theme = p.live.theme.copy(wallpaper = "builtin-dusk"),
                    layout = p.live.layout.copy(
                        panes = p.live.layout.panes + dev.quantumbagel.autobahn.core.screen.Pane(
                            PaneId("w1"), PaneContent.Widget(ComponentRef("a.b", "a.b.W"), "W"),
                        ),
                    ),
                ),
            )
        }
        val keys = mutableSetOf<String>()
        keysOf(Json.parseToJsonElement(ProfileCodec.encode(full)), keys)
        assertEquals(emptySet<String>(), keys - allowed)
        assertTrue(
            "the car, the voice and the wallpaper's name are there",
            keys.containsAll(setOf("car", "voice", "wallpaper", "automations", "places", "apps", "units"))
        )
    }

    // ------------------------------------------------------------------ refusals

    @Test
    fun aNewerVersionIsRefusedWithASentence() {
        val r = ProfileCodec.decode("""{"format":"autobahn-profile","schema":3,"live":{}}""".toByteArray())
        val reason = (r as ProfileRead.Refused).reason
        assertTrue(reason, reason.contains("newer version") && reason.contains("version 3"))
    }

    @Test
    fun oversizedNestedMalformedAndForeignFilesAreRefused() {
        val big = ByteArray(ProfileCodec.MAX_BYTES + 1) { ' '.code.toByte() }
        assertTrue((ProfileCodec.decode(big) as ProfileRead.Refused).reason.contains("KB"))
        val deep = "[".repeat(ProfileCodec.MAX_DEPTH + 1) + "]".repeat(ProfileCodec.MAX_DEPTH + 1)
        assertTrue((ProfileCodec.decode(deep.toByteArray()) as ProfileRead.Refused).reason.contains("nested"))
        // Brackets inside strings do not count as depth.
        assertEquals(1, ProfileCodec.depthOf("""{"a":"[[[[\"[[["}"""))
        // Not JSON, and JSON without the format marker, are both "not a backup" to the person.
        assertTrue((ProfileCodec.decode("{not json".toByteArray()) as ProfileRead.Refused).reason.contains("isn't a backup"))
        assertTrue((ProfileCodec.decode("""{"schema":1}""".toByteArray()) as ProfileRead.Refused).reason.contains("isn't a backup"))
        val damaged = """{"format":"autobahn-profile","schema":1,"live":{"layout":42}}"""
        assertTrue((ProfileCodec.decode(damaged.toByteArray()) as ProfileRead.Refused).reason.contains("damaged"))
    }

    @Test
    fun namesAreSanitizedBeforeAnyUse() {
        val r = ProfileCodec.decode(
            """{"format":"autobahn-profile","schema":1,
               "live":{"layout":{"panes":[{"id":"p1","content":{"type":"empty"}}],"wide":{"type":"pane","pane":"p1"}},
                       "theme":{"wallpaper":"../../etc/passwd"}},
               "screens":[{"name":"  Week end  ","layout":{"panes":[{"id":"p1","content":{"type":"empty"}}],"wide":{"type":"pane","pane":"p1"}}},
                          {"name":"","layout":{"panes":[{"id":"p1","content":{"type":"empty"}}],"wide":{"type":"pane","pane":"p1"}}},
                          {"name":"week END","layout":{"panes":[{"id":"p1","content":{"type":"empty"}}],"wide":{"type":"pane","pane":"p1"}}}],
               "cars":[{"car":"bad\u0007key"}]}""".toByteArray(),
        ) as ProfileRead.Ok
        assertNull(r.profile.live.theme.wallpaper)
        assertEquals(listOf("Week end"), r.profile.screens.map { it.name })
        assertTrue(r.profile.cars.isEmpty())
        assertEquals("my-profile-v2", ProfileCodec.fileNamePart("my profile/v2"))
        assertEquals("profile", ProfileCodec.fileNamePart("../.."))
    }

    /** As an earlier version wrote them, for a backup and for a layout from someone else. */
    @Test
    fun widgetsAreLeftOutOfWhatIsImportedAndTheAppsBesideThemStay() {
        val trip = """{"type":"tile","tileId":"trip","config":{"format":"system"}}"""
        val app = """{"type":"app","packageName":"$music","mode":"embedded","label":"Music"}"""
        fun layout(first: String, second: String) =
            """{"panes":[{"id":"p1","content":$first},{"id":"p2","content":$second}],
                "wide":{"type":"split","axis":"row","children":[{"type":"pane","pane":"p1"},{"type":"pane","pane":"p2"}]}}"""
        val alone = ScreenLayout.single(Pane(PaneId("p2"), PaneContent.App(music, HostingMode.EMBEDDED, "Music")))

        val backup = ProfileCodec.decode(
            """{"format":"autobahn-profile","schema":2,"live":{"layout":${layout(trip, trip)}},
               "screens":[{"name":"Work","layout":${layout(trip, app)}},{"name":"Trip","layout":${layout(trip, trip)}}]}""".toByteArray(),
        ) as ProfileRead.Ok
        assertEquals(listOf(ProfileNamedScreen("Work", alone)), backup.profile.screens)
        assertEquals("nothing else was on screen", listOf(PaneContent.Empty), backup.profile.live.layout.panes.map { it.content })

        fun shared(layout: String) =
            LayoutFileCodec.decode("""{"format":"autobahn-layout","schema":1,"name":"Work","layout":$layout}""".toByteArray())
        assertEquals(alone, (shared(layout(trip, app)) as Parsed.Ok).value.layout)
        assertTrue((shared(layout(trip, trip)) as Parsed.Invalid).reason.contains("widgets"))
    }

    // ------------------------------------------------------------------ preview and apply

    @Test
    fun thePreviewNamesTheMissingAppAndApplyGoesThroughTheEditorAndIsUndoable() = runTest {
        // Made on a phone with Music installed...
        val source = started(Rig(this))
        source.f.send(
            EditIntent.Pin(music, "Music"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(music, HostingMode.SHORTCUT, "Music")),
            EditIntent.SaveAs("Weekend"),
        )
        runCurrent()
        val profile = source.service.export()

        // ... imported on one without it.
        val target = started(Rig(this, installed = emptySet()))
        val before = target.f.state.document!!
        val preview = target.service.preview(profile)
        assertEquals(listOf("Weekend"), preview.added)
        assertTrue(preview.missingApps.any { it.packageName == music && it.screen == ProfilePreview.LIVE })
        assertTrue(preview.missingApps.any { it.packageName == music && it.screen == "Weekend" })
        // The app keeps its window and its place on the rail, and both say that it is missing.
        val app = PaneContent.App(music, HostingMode.SHORTCUT, "Music")
        assertEquals(app, preview.live.layout.content(PaneId("p1")))
        assertEquals(listOf(music), preview.live.rail.shortcuts.map { it.packageName })
        assertEquals(1, preview.missingApps.count { it.pinned })

        val report = target.restore(preview, replaceExisting = false)
        runCurrent()
        assertEquals(emptyList<NotApplied>(), report.refused)
        assertEquals(listOf("Weekend"), target.f.state.namedScreens)
        assertEquals(app, target.f.state.document!!.layout.content(PaneId("p1")))
        assertEquals(app, target.f.state.savedScreens.single().layout.content(PaneId("p1")))
        assertTrue(target.service.backupAvailable())
        assertEquals(listOf(ProfileAssistant("en-gb-x-voice", "BRIEF")), target.applied)

        // Undo brings the previous live screen back.
        target.f.send(EditIntent.Undo)
        runCurrent()
        assertEquals(before.layout, target.f.state.document!!.layout)
    }

    @Test
    fun restoringWithAppWindowsOffKeepsEveryAppWindowAndSaysWhatItWaitsFor() = runTest {
        val r = started(Rig(this))
        val app = PaneContent.App(music, HostingMode.EMBEDDED, "Music")
        val widget = PaneContent.Widget(ComponentRef("a.b", "a.b.W"), "W")
        val mine = r.service.export()
        val layout = mine.live.layout.withContent(PaneId("p1"), app).withContent(PaneId("p2"), widget)
        val preview = r.service.preview(mine.copy(live = mine.live.copy(layout = layout)))
        assertEquals(listOf("Music", "W"), preview.unsupported.map { it.label })
        assertEquals(emptyList<MissingApp>(), preview.missingApps)
        val report = r.restore(preview, replaceExisting = false)
        runCurrent()
        assertEquals(emptyList<NotApplied>(), report.refused)
        val live = r.f.state.document!!.layout
        assertEquals(app, live.content(PaneId("p1")))
        assertEquals("nothing here can ever show a widget", PaneContent.Empty, live.content(PaneId("p2")))
    }

    @Test
    fun aSavedScreenOfTheSameNameIsKeptUnlessTheImportReplacesItAndTheBackupHasTheOldOne() = runTest {
        val r = started(Rig(this))
        r.f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val mine = r.f.controller.editor!!.namedScreenLayouts.single().layout
        val other = mine.copy(panes = mine.panes.map { it.copy(content = PaneContent.Empty) })
        val incoming = r.service.export().copy(screens = listOf(ProfileNamedScreen("weekend", other)))
        val preview = r.service.preview(incoming)
        assertEquals(listOf("weekend"), preview.replaced)

        val kept = r.restore(preview, replaceExisting = false)
        assertEquals(listOf("weekend"), kept.kept)
        assertEquals("keeping one's own is not a failure", emptyList<NotApplied>(), kept.refused)
        assertEquals(mine, r.f.controller.editor!!.namedScreenLayouts.single().layout)

        r.restore(preview, replaceExisting = true)
        assertEquals(other, r.f.controller.editor!!.namedScreenLayouts.single().layout)
        val backup = (r.service.readBackup() as ProfileRead.Ok).profile
        // The backup was written by the last import, before it replaced the screen.
        assertEquals(mine, backup.screens.single().layout)
        // Applying the backup's preview brings it back.
        r.restore(r.service.preview(backup), replaceExisting = true)
        assertEquals(mine, r.f.controller.editor!!.namedScreenLayouts.single().layout)
    }

    @Test
    fun aBackupThatCannotReachStorageImportsNothingAndKeepsThePreviousBackup() = runTest {
        val r = started(Rig(this))
        r.f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val mine = r.f.controller.editor!!.namedScreenLayouts.single().layout
        val other = mine.copy(panes = mine.panes.map { it.copy(content = PaneContent.Empty) })
        val preview = r.service.preview(r.service.export().copy(screens = listOf(ProfileNamedScreen("weekend", other))))
        r.restore(preview, replaceExisting = false)
        val path = folder.root.toPath().resolve("profiles/before-import.json")
        val firstBackup = java.nio.file.Files.readAllBytes(path)
        // The backup is written to a temporary file, forced to storage, then renamed.
        assertEquals(listOf("before-import.json.tmp"), r.files.writes)

        for (step in listOf(FaultyStoreFiles.Step.WRITE, FaultyStoreFiles.Step.FSYNC, FaultyStoreFiles.Step.RENAME)) {
            r.files.broken = step
            val outcome = r.service.apply(preview, replaceExisting = true)
            r.files.broken = null
            assertEquals(step.name, ApplyOutcome.NoSafetyCopy, outcome)
            assertEquals(step.name, mine, r.f.controller.editor!!.namedScreenLayouts.single().layout)
            org.junit.Assert.assertArrayEquals(step.name, firstBackup, java.nio.file.Files.readAllBytes(path))
            assertTrue(step.name, r.service.readBackup() is ProfileRead.Ok)
        }
    }

    @Test
    fun aBackgroundFromAnEarlierVersionIsLeftOut() = runTest {
        val r = started(Rig(this))
        val p = r.service.export()
        val preview = r.service.preview(p.copy(live = p.live.copy(theme = p.live.theme.copy(wallpaper = "user-1"))))
        assertEquals(p.live.theme, preview.live.theme)
    }

    @Test
    fun theEarlierSetupPutsAppsBackToTheirDefaultsAndRemovesNothing() = runTest {
        val r = started(Rig(this))
        r.personal.display.import(ProfileApp("com.example.mine", preferredFps = 30))
        val incoming = r.service.export().copy(
            places = listOf(ProfilePlace("Work")),
            apps = listOf(ProfileApp("com.example.mine"), ProfileApp("com.example.new", preferredFps = 30)),
        )
        r.restore(r.service.preview(incoming), replaceExisting = false)
        assertEquals(AppProfile(), r.personal.display.profile("com.example.mine"))
        assertEquals(AppProfile(preferredFps = 30), r.personal.display.profile("com.example.new"))

        val earlier = (r.service.readBackup() as ProfileRead.Ok).profile
        r.restore(r.service.preview(earlier), replaceExisting = true)
        assertEquals(AppProfile(preferredFps = 30), r.personal.display.profile("com.example.mine"))
        assertEquals(AppProfile(), r.personal.display.profile("com.example.new"))
        assertEquals("what was added stays, as the page says", listOf("Work"), r.personal.places.map { it.label })
    }

    @Test
    fun aFailurePartwaySaysWhatWasDoneAndThatItStopped() = runTest {
        val r = started(Rig(this))
        r.f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val preview = r.service.preview(r.service.export())
        r.assistantFails = true
        val outcome = r.restore(preview, replaceExisting = true)
        assertTrue(outcome.stopped)
        assertEquals(listOf("Weekend"), outcome.screens)
        assertEquals(r.f.controller.editor!!.live.revision, outcome.home?.after)
    }
}
