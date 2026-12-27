// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.android.control.UnavailableAppControl
import dev.quantumbagel.autobahn.assistant.android.settings.appWindowsText
import dev.quantumbagel.autobahn.assistant.android.settings.hostingText
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.FixedToday
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

class AppWindowsHostingTest {
    /** The host's live mode. [dropAfterRead] models App windows going off right after the catalog looked. */
    private class Hosting(var mode: EmbeddedPanes, var split: Boolean = false) : AppPaneHosting {
        var dropAfterRead = false
        var reads = 0

        override fun embedded(): EmbeddedPanes {
            reads++
            val now = mode
            if (dropAfterRead) mode = EmbeddedPanes.Off
            return now
        }

        override fun systemSplit() = split
    }

    private val clockApp =
        PackageEntry("org.example.clock", "Example Clock", launchable = true, mediaBrowserService = false)
    private val headless =
        PackageEntry("org.example.service", "Headless Player", launchable = false, mediaBrowserService = true)

    private fun catalog(
        hosting: AppPaneHosting,
        mode: DisplayMode = DisplayMode.LOCAL,
        entries: List<PackageEntry> = listOf(clockApp, headless)
    ) =
        AndroidAppCatalog(
            object : PackageSource {
                override fun entries() = entries
            },
            { mode },
            { null },
            { UnavailableAppControl() },
            { _, _ -> false },
            "dev.quantumbagel.autobahn",
            Clock { 0 },
            hosting = hosting,
        )

    /**
     * A session over a real `:core` editor whose capability check reads the same live mode, as the app's does:
     * shortcut yes, embedded only while App windows are on, split screen not built.
     */
    private class Rig(scope: TestScope, val hosting: Hosting, provider: ScriptedProvider, catalog: AndroidAppCatalog) {
        private val clock = Clock { scope.testScheduler.currentTime }
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        private val tiles = TileRegistry.builtIn()
        var capabilityChecks = 0
        private val check = CapabilityCheck { c ->
            capabilityChecks++
            when {
                c !is PaneContent.App || c.mode == HostingMode.SHORTCUT -> CapabilityVerdict.Supported
                c.mode != HostingMode.EMBEDDED -> CapabilityVerdict.Unsupported("${c.packageName} in a pane arrives later")
                hosting.mode != EmbeddedPanes.Available -> CapabilityVerdict.Unsupported("${c.packageName} needs App windows")
                else -> CapabilityVerdict.Supported
            }
        }
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:media")), clock), tiles, clock,
            { DisplayProfiles.WIDE_CAR }, VehicleBridge.parkGate { monitor }, check,
        )
        private val dashboard = DashboardHost(editor, tiles, { DisplayProfiles.WIDE_CAR })
        val session = AssistantSession(
            provider,
            AppWindowsTools.adapt(
                StandardTools.registry(
                    StandardPorts(apps = catalog, today = FixedToday(DayOfWeek.SATURDAY)),
                    clock,
                    monitor,
                    dashboard,
                    null,
                    null
                ),
                hosting, catalog,
            ),
            monitor, ScriptedConfirmations(), clock, scope.backgroundScope, dashboard = dashboard, apps = catalog,
        )
    }

    private val place =
        ScriptedProvider.call("layout_place", obj("content" to "app:org.example.clock", "beside" to "p1"))

    private suspend fun Rig.placeClock(): ToolResult =
        session.submit(UserInput.Typed("put Clock next to my music app")).executions.single { it.tool == "layout_place" }.result

    @Test
    fun `the catalog reads the mode at every call and reports embedded only while it is available`() {
        val hosting = Hosting(EmbeddedPanes.Off)
        val c = catalog(hosting)
        val off = c.capabilities().associateBy { it.packageName }
        assertEquals(setOf(HostingMode.SHORTCUT), off.getValue("org.example.clock").hostingModes)
        assertEquals(AppWindowsHint.OFF, off.getValue("org.example.clock").appWindows)
        assertNull("not launchable: nothing could run in a pane anyway", off.getValue("org.example.service").appWindows)

        hosting.mode = EmbeddedPanes.Available
        val on = c.installed().first { it.packageName == "org.example.clock" }
        assertEquals("no restart, no cache", setOf(HostingMode.EMBEDDED, HostingMode.SHORTCUT), on.hostingModes)
        assertNull(c.capabilities().first().appWindows)
        assertTrue(c.installed().first { it.packageName == "org.example.service" }.hostingModes.isEmpty())

        hosting.mode = EmbeddedPanes.Unsupported("needs Android 12")
        assertEquals(
            AppWindowsHint.UNSUPPORTED,
            c.capabilities().first { it.packageName == "org.example.clock" }.appWindows
        )
        assertEquals(
            setOf(HostingMode.EMBEDDED, HostingMode.SHORTCUT),
            catalog(Hosting(EmbeddedPanes.Available), DisplayMode.PROJECTED).installed().first().hostingModes
        )

        // A host that supplies nothing keeps the earlier behaviour exactly.
        val none = catalog(AppPaneHosting.NONE).capabilities().first { it.packageName == "org.example.clock" }
        assertEquals(setOf(HostingMode.SYSTEM_SPLIT, HostingMode.SHORTCUT), none.hostingModes)
        assertNull(none.appWindows)
    }

    @Test
    fun `off - placing an app pane is unsupported with the hint and nothing is committed`() = runTest {
        val hosting = Hosting(EmbeddedPanes.Off)
        val rig = Rig(
            this,
            hosting,
            ScriptedProvider().enqueue(place, ScriptedProvider.say("App windows are off.")),
            catalog(hosting)
        )
        val before = rig.editor.live
        val r = rig.placeClock()
        assertEquals(ResultStatus.UNSUPPORTED, r.status)
        assertEquals(JsonPrimitive("app_windows_off"), r.facts[AppWindowsTools.FIELD])
        assertTrue(r.message, r.message.contains("Settings, App windows"))
        assertEquals("nothing committed", before, rig.editor.live)
        assertEquals("nothing even submitted", 0, rig.capabilityChecks)

        hosting.mode = EmbeddedPanes.Unsupported("needs Android 12")
        val rig2 =
            Rig(this, hosting, ScriptedProvider().enqueue(place, ScriptedProvider.say("Not here.")), catalog(hosting))
        val u = rig2.placeClock()
        assertEquals(ResultStatus.UNSUPPORTED, u.status)
        assertEquals(JsonPrimitive("app_windows_unsupported"), u.facts[AppWindowsTools.FIELD])
        assertEquals(JsonPrimitive("needs Android 12"), u.facts["unsupported_reason"])
    }

    @Test
    fun `on - the edit is submitted with the embedded mode`() = runTest {
        val hosting = Hosting(EmbeddedPanes.Available)
        val rig = Rig(this, hosting, ScriptedProvider().enqueue(place, ScriptedProvider.say("Done.")), catalog(hosting))
        val r = rig.placeClock()
        assertEquals(r.message, ResultStatus.OK, r.status)
        val clock = rig.editor.live.layout.panes.mapNotNull { it.content as? PaneContent.App }.single()
        assertEquals(PaneContent.App("org.example.clock", HostingMode.EMBEDDED, "Example Clock"), clock)
        assertTrue(rig.capabilityChecks > 0)
    }

    @Test
    fun `the mode drops between the catalog read and the edit - the edit path refuses and nothing is half-applied`() =
        runTest {
            val hosting = Hosting(EmbeddedPanes.Available).apply { dropAfterRead = true }
            val catalog = catalog(hosting, entries = listOf(clockApp))
            val rig =
                Rig(this, hosting, ScriptedProvider().enqueue(place, ScriptedProvider.say("It went off.")), catalog)
            val before = rig.editor.live
            val r = rig.placeClock()
            assertTrue("the catalog saw it on", hosting.reads >= 1)
            assertEquals(EmbeddedPanes.Off, hosting.mode)
            assertEquals(r.message, ResultStatus.REJECTED, r.status)
            assertEquals(JsonPrimitive("capability"), r.facts["stage"])
            assertTrue(r.message, r.message.contains("needs App windows"))
            assertEquals("nothing half-applied", before, rig.editor.live)
        }

    @Test
    fun `the AssistantDeps input reaches the runtime's catalog, settings page and tools`() = runTest {
        val hosting = Hosting(EmbeddedPanes.Off)
        val kv = dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore()
        dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore(kv)
            .update { it.copy(enabled = true) }
        val platform =
            dev.quantumbagel.autobahn.assistant.android.AssistantRuntimeTest.CountingPlatform(backgroundScope, kv)
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:media")), clock), tiles, clock, { DisplayProfiles.WIDE_CAR },
            VehicleBridge.parkGate { monitor },
        )
        val runtime = dev.quantumbagel.autobahn.assistant.android.AssistantRuntime(
            platform, backgroundScope,
            dev.quantumbagel.autobahn.assistant.android.AssistantDeps(
                editor = { editor },
                tiles = tiles,
                profile = { DisplayProfiles.WIDE_CAR },
                monitor = monitor,
                rail = dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator(),
                clock = clock,
                appPaneHosting = hosting,
            ),
        )
        settle()
        assertTrue(runtime.session!!.registry["installed_apps"]!!.guidance!!.contains("App windows"))
        runtime.onSettingsIntent(dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent.RefreshApps)
        settle()
        assertEquals(AppWindowsHint.OFF, runtime.settings.value.apps.single().appWindows)
        hosting.mode = EmbeddedPanes.Available
        runtime.onSettingsIntent(dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent.RefreshApps)
        settle()
        assertTrue(HostingMode.EMBEDDED in runtime.settings.value.apps.single().hostingModes)
        runtime.close()
    }

    @Test
    fun `installed apps carry the hint per launchable app, and the settings words follow`() = runTest {
        val hosting = Hosting(EmbeddedPanes.Off)
        val rig = Rig(
            this,
            hosting,
            ScriptedProvider().enqueue(ScriptedProvider.call("installed_apps", obj()), ScriptedProvider.say("ok")),
            catalog(hosting)
        )
        val r = rig.session.submit(UserInput.Typed("what apps can run in a pane")).executions.single().result
        assertEquals(JsonPrimitive("off"), r.facts[AppWindowsTools.FIELD])
        val byPkg = r.items.associateBy { (it.fields["package"] as JsonPrimitive).content }
        assertEquals(
            JsonPrimitive("app_windows_off"),
            byPkg.getValue("org.example.clock").fields[AppWindowsTools.FIELD]
        )
        assertFalse(byPkg.getValue("org.example.service").fields.containsKey(AppWindowsTools.FIELD))
        assertTrue(rig.session.registry["installed_apps"]!!.guidance!!.contains("Settings, App windows"))

        val caps = catalog(hosting).capabilities().first { it.packageName == "org.example.clock" }
        assertEquals(R.string.assistant_apps_hosting_projected, hostingText(caps))
        assertEquals(R.string.assistant_apps_app_windows_off, appWindowsText(caps.appWindows!!))
        hosting.mode = EmbeddedPanes.Available
        assertEquals(R.string.assistant_apps_hosting_embedded, hostingText(catalog(hosting).capabilities().first()))
    }
}
