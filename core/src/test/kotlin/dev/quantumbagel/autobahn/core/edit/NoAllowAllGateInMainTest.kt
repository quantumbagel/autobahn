// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Driving state restricts nothing, and that is decided in one place, `:vehicle`'s `CapabilityPolicy`. Every other gate
 * must still look at something (CONTRIBUTING.md). This reads every Kotlin file of every module's `src/main` and fails on a gate that answers
 * yes without looking at anything, and on a parameter default that is one. Test gates live in `:core`'s test fixtures.
 */
class NoAllowAllGateInMainTest {
    private val root: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val mainSources: List<File> = root.listFiles().orEmpty()
        .map { File(it, "src/main") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walk().filter { it.isFile && it.extension == "kt" }.toList() }

    /** A lambda that ignores its argument and allows: `DrivingCheck { DrivingVerdict.Allowed }`, `{ _ -> ... }`. */
    private val allowAll = listOf(
        Regex("""DrivingCheck\s*\{\s*(\w+\s*->\s*)?DrivingVerdict\.Allowed\s*}"""),
        Regex("""CapabilityCheck\s*\{\s*(\w+\s*->\s*)?CapabilityVerdict\.Supported\s*}"""),
        Regex("""ParkGate\s*\{\s*(\w+\s*->\s*)?DriveState\.(PARKED_VERIFIED|OFF_TRIP)\s*}"""),
        Regex("""\bUNRESTRICTED\b"""),
        Regex("""CapabilityCheck\.ANY\b"""),
    )

    @Test
    fun theScanSeesEveryModulesMainSources() {
        val modules = mainSources.map { it.relativeTo(root).path.substringBefore(File.separator) }.toSet()
        assertTrue(modules.toString(), modules.containsAll(listOf("core", "vehicle", "app", "assistant", "windows")))
    }

    @Test
    fun noMainSourceHasAnAllowAllGate() {
        val found = mainSources.flatMap { file ->
            val text = file.readText()
            allowAll.flatMap { r ->
                r.findAll(text).map { m ->
                    "${file.relativeTo(root)}:${text.substring(0, m.range.first).count { it == '\n' } + 1}: ${m.value}"
                }
            }
        }
        assertEquals("allow-all gates in main source sets", emptyList<String>(), found)
    }

    @Test
    fun anEditorGivenNoCapabilityCheckRefusesAppsAndKeepsTiles() {
        val clock = FakeClock()
        val editor = ScreenEditor(
            InMemoryScreenStore(rowDoc(tile("clock"), tile("trip")), clock),
            TileRegistry.builtIn(), clock, { DisplayProfiles.WIDE_CAR }, ParkGate { DriveState.OFF_TRIP },
        )
        val app = editor.submit(
            EditRequest("r1", EditSource.TOUCH, editor.live.revision,
                EditOp.ReplaceContent(id("b"), app("com.example.maps", HostingMode.SHORTCUT))),
        )
        assertEquals(Stage.CAPABILITY, (app as EditResult.Rejected).stage)
        val tile = editor.submit(
            EditRequest("r2", EditSource.TOUCH, editor.live.revision, EditOp.ReplaceContent(id("b"), tile("counter"))),
        )
        assertTrue(tile.toString(), tile !is EditResult.Rejected)
    }
}
