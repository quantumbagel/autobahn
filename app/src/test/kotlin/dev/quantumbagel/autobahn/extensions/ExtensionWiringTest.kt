// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.extensions

import dev.quantumbagel.autobahn.assistant.android.BuiltInToolNames
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.examples.tirepressure.TirePressureExample
import dev.quantumbagel.autobahn.examples.tirepressure.TirePressureReading
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The extensibility proof: the tire-pressure example is a signal and an assistant tool that reach `:vehicle`'s signal
 * registry and `AssistantDeps.extraTools` through its registration alone, and nothing in the shell, the solver, the edit
 * pipeline or the prompt builder names it.
 */
class ExtensionWiringTest {
    private val clock = ManualClock(10_000)
    private val example = listOf(TirePressureExample)

    @Test
    fun itsRegistrationAloneAddsSignalAndTool() {
        assertNull(Extensions.signals(SignalRegistry.standard(), emptyList())[TirePressureExample.SIGNAL])
        val signals = Extensions.signals(SignalRegistry.standard(), example)
        assertEquals("Lowest tire pressure", signals[TirePressureExample.SIGNAL]?.label)

        val monitor = DrivingMonitor(SignalStore(signals, clock), clock)
        val tools = Extensions.tools(ExtensionContext { monitor }, example)
        assertEquals(listOf(TirePressureExample.TOOL_NAME), tools.map { it.name })
        // AssistantDeps refuses built-in names and invalid tools with these same checks.
        assertFalse(TirePressureExample.TOOL_NAME in BuiltInToolNames.ALL)
        ToolRegistry.of(tools)
    }

    @Test
    fun itsSignalFlowsThroughVehicle() {
        val monitor = DrivingMonitor(SignalStore(Extensions.signals(SignalRegistry.standard(), example), clock), clock)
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
    fun theShellTheSolverTheEditPipelineAndThePromptBuilderNeverNameTheExample() {
        val app = "src/main/kotlin/dev/quantumbagel/autobahn"
        val core = "../core/src/main/kotlin/dev/quantumbagel/autobahn/core"
        val files = listOf(
            "$app/home/HomeController.kt", "$app/home/HomeIntent.kt", "$app/home/HomeUiState.kt",
            "$app/render/DeskSurface.kt", "$app/render/RenderModel.kt",
            "$app/ui/HomeScreen.kt", "$app/ui/DeskHost.kt", "$app/ui/HomeSheets.kt", "$app/ui/AutobahnApp.kt", "$app/ui/CarDashboard.kt",
            "$app/app/AppContainer.kt", "$app/talk/AssistantHost.kt",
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
