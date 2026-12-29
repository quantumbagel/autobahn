// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.extensions

import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.assistant.android.BuiltInToolNames
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.SimpleTile
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.drive.VehicleFeed
import dev.quantumbagel.autobahn.examples.tirepressure.TirePressureExample
import dev.quantumbagel.autobahn.examples.tirepressure.TirePressureReading
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The extensibility proof: the tire-pressure example is a tile, a signal and an assistant tool that reach `:core`'s
 * tile registry, the app's renderer registry, `:vehicle`'s signal registry and `AssistantDeps.extraTools` through its
 * registration alone, and nothing in the shell, the solver, the edit pipeline or the prompt builder names it.
 */
class ExtensionWiringTest {
    private val clock = ManualClock(10_000)

    private object Blank : TileRenderer {
        override val title: Int get() = 0

        @Composable
        override fun Content(context: TileContext) = Unit
    }

    private fun wiring(all: List<AutobahnExtension>): Triple<SignalRegistry, TileRegistry, TileRenderers> {
        val signals = Extensions.signals(SignalRegistry.standard(), all)
        val monitor = DrivingMonitor(SignalStore(signals, clock), clock)
        val context = ExtensionContext({ monitor }, { VehicleFeed(monitor, MutableStateFlow(false)).frames })
        return Triple(
            signals,
            Extensions.tiles(TileRegistry.builtIn(), all),
            Extensions.renderers(TileRenderers.of(Blank), context, all),
        )
    }

    @Test
    fun theAppListsTheExampleAndItsRegistrationAloneAddsTileRendererSignalAndTool() {
        assertTrue(TirePressureExample in Extensions.ALL)

        val (noSignals, noTiles, noRenderers) = wiring(emptyList())
        assertNull(noSignals[TirePressureExample.SIGNAL])
        assertNull(noTiles[TirePressureExample.TILE_ID])
        assertFalse(noRenderers.isRegistered(TirePressureExample.TILE_ID))

        val (signals, tiles, renderers) = wiring(listOf(TirePressureExample))
        assertEquals("Lowest tire pressure", signals[TirePressureExample.SIGNAL]?.label)
        assertEquals(DpSize(160.0, 120.0), tiles[TirePressureExample.TILE_ID]?.minSize)
        assertTrue(renderers.isReady(TirePressureExample.TILE_ID))

        val monitor = DrivingMonitor(SignalStore(signals, clock), clock)
        val tools = Extensions.tools(
            ExtensionContext(
            { monitor },
            { MutableStateFlow(VehicleFeed(monitor, MutableStateFlow(false)).frames.value) }),
            listOf(TirePressureExample)
        )
        assertEquals(listOf(TirePressureExample.TOOL_NAME), tools.map { it.name })
        // AssistantDeps refuses built-in names and invalid tools with these same checks.
        assertFalse(TirePressureExample.TOOL_NAME in BuiltInToolNames.ALL)
        ToolRegistry.of(tools)
    }

    @Test
    fun theNewTileIsPlacedFitCheckedAndTappedByCoreAndItsSignalFlowsThroughVehicle() {
        val (signals, tiles, _) = wiring(listOf(TirePressureExample))
        val panes = listOf(
            Pane(PaneId("t"), PaneContent.Tile(TirePressureExample.TILE_ID)),
            Pane(PaneId("c"), PaneContent.Tile("clock"))
        )
        val doc = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) }))
        )
        val fit = FitValidator(tiles, LayoutSolver(CompatProfiles.builtIn()))
        assertEquals(emptyList<Any>(), fit.validate(doc, listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)))
        val dash = HeadlessDashboard({ doc }, tiles, DisplayProfiles.WIDE_CAR)
        val px = dash.layout().pane(PaneId("t"))!!.boundsPx
        assertEquals(
            TapResult.Tile(PaneId("t"), TirePressureExample.TILE_ID, TapEffect.None),
            dash.tap(px.left + 1, px.top + 1)
        )

        val monitor = DrivingMonitor(SignalStore(signals, clock), clock)
        assertEquals("missing", TirePressureReading.from(monitor.view()).unknownReason)
        monitor.onLink(LinkEvent.LinkUp("s"))
        val car = SignalSource("head unit", trusted = true, simulated = false)
        monitor.onSample(SignalSample(TirePressureExample.SIGNAL, SignalValue.Numeric(231.0, null), car, 9_000))
        assertEquals(
            TirePressureReading("231", null, "head unit", 1_000),
            TirePressureReading.from(monitor.view(), Locale.US)
        )
        clock.advance(61_000)
        assertNull(TirePressureReading.from(monitor.view()).kpa)
    }

    @Test
    fun anExtensionTileWithoutItsRendererIsRefusedSoNothingAppearsAsUnknown() {
        val broken = object : AutobahnExtension {
            override val tiles: List<TileDefinition> = listOf(SimpleTile("orphan", "Orphan", DpSize(100.0, 100.0)))
        }
        try {
            wiring(listOf(broken))
            throw AssertionError("a tile without a renderer was registered")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!, expected.message!!.contains("orphan"))
        }
    }

    @Test
    fun theShellTheSolverTheEditPipelineAndThePromptBuilderNeverNameTheExample() {
        val app = "src/main/kotlin/dev/quantumbagel/autobahn"
        val core = "../core/src/main/kotlin/dev/quantumbagel/autobahn/core"
        val files = listOf(
            "$app/home/HomeController.kt", "$app/home/HomeIntent.kt", "$app/home/HomeUiState.kt",
            "$app/render/DeskSurface.kt", "$app/render/RenderModel.kt",
            "$app/ui/HomeScreen.kt", "$app/ui/DeskHost.kt", "$app/ui/HomeSheets.kt", "$app/ui/AutobahnApp.kt", "$app/ui/CarDashboard.kt",
            "$app/app/AppContainer.kt", "$app/talk/AssistantHost.kt", "$app/tiles/TileRenderers.kt",
            "$core/geometry/LayoutSolver.kt", "$core/geometry/FitValidator.kt", "$core/headless/HeadlessDashboard.kt",
            "../assistant/src/main/kotlin/dev/quantumbagel/autobahn/assistant/prompt/Prompt.kt",
        ).map(::File) + File("$core/edit").listFiles()!!.filter { it.extension == "kt" }
        val example = Regex("(?i)\\btire|TirePressure|examples\\.tirepressure")
        files.forEach { f ->
            assertTrue("missing ${f.path}", f.isFile)
            val hits = f.readLines().withIndex().filter { example.containsMatchIn(it.value) }
            assertEquals("${f.path} names the example: ${hits.map { it.index + 1 }}", emptyList<Any>(), hits)
        }
        assertTrue(files.size >= 20)
    }
}
