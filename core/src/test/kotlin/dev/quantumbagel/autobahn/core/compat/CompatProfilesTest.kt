// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.compat

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.rowDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatProfilesTest {
    private val table = """
        [ { "packageName": "org.example.wideplayer", "densityDpi": 200, "maxAspect": 1.6, "futureField": 1 } ]
    """.trimIndent()

    private val profiles = (CompatProfiles.parse(table) as Parsed.Ok).value

    @Test
    fun aProfileFromDataOverridesDensityAndNarrowsTooWideSurfaces() {
        val slot =
            LayoutSolver(profiles).solve(rowDoc(app("org.example.wideplayer")), DisplayProfiles.WIDE_CAR).panes.single()
        assertEquals(200, slot.densityDpi)
        assertEquals(480.0 * 1.6, slot.surfaceDp.width, 1e-6)
        assertEquals(slot.boundsDp.x + (slot.boundsDp.width - slot.surfaceDp.width) / 2, slot.surfaceDp.x, 1e-6)
    }

    @Test
    fun appsWithoutAProfileKeepTheDisplaysDensityAndTheirPane() {
        val slot =
            LayoutSolver(profiles).solve(rowDoc(app("org.example.other")), DisplayProfiles.WIDE_CAR).panes.single()
        assertEquals(240, slot.densityDpi)
        assertEquals(slot.boundsDp, slot.surfaceDp)
    }

    @Test
    fun anInvalidTableIsReportedNotThrown() {
        val r = CompatProfiles.parse("""[ { "densityDpi": 200 } ]""")
        assertTrue(r is Parsed.Invalid)
    }

    /** The table as it was shipped as a JSON resource; the built-in table in code must say exactly the same. */
    private val recorded = "/dev/quantumbagel/autobahn/core/compat/builtin-compat-recorded.json"

    @Test
    fun theBuiltInTableSaysWhatTheRecordedTableSaid() {
        val text = checkNotNull(javaClass.getResourceAsStream(recorded)).use { it.readBytes().toString(Charsets.UTF_8) }
        val parsed = (CompatProfiles.parse(text) as Parsed.Ok).value
        assertEquals(parsed.all, CompatProfiles.builtIn().all)
        assertTrue(CompatProfiles.builtIn().all.any { it.packageName == "com.amazon.mp3" })
    }

    /**
     * On Android a classpath resource is read by opening the APK as a jar, on whichever thread asks: at app start that
     * was the main thread (seen as StrictMode disk reads on a tablet). The built-in table is therefore code.
     */
    @Test
    fun theBuiltInTableNeedsNoClasspathResource() {
        assertNull(CompatProfiles::class.java.getResource("/dev/quantumbagel/autobahn/core/compat/builtin-compat.json"))
        assertSame("built once", CompatProfiles.builtIn(), CompatProfiles.builtIn())
    }
}
