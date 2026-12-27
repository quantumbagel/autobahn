// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.theme.ThemeResolver.contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeResolverTest {
    @Test
    fun followSystemUsesTheHostsLightAndExplicitModesDoNot() {
        assertEquals(Appearance.DAY, ThemeResolver.appearance(ThemeMode.AUTO, hostDark = false))
        assertEquals(Appearance.NIGHT, ThemeResolver.appearance(ThemeMode.AUTO, hostDark = true))
        for (dark in listOf(false, true)) {
            assertEquals(Appearance.DAY, ThemeResolver.appearance(ThemeMode.DAY, dark))
            assertEquals(Appearance.NIGHT, ThemeResolver.appearance(ThemeMode.NIGHT, dark))
            assertEquals(Appearance.HIGH_CONTRAST, ThemeResolver.appearance(ThemeMode.HIGH_CONTRAST, dark))
        }
        assertEquals(
            Appearance.NIGHT,
            ThemeResolver.resolve(ThemeRef(mode = ThemeMode.AUTO), hostDark = true).appearance
        )
    }

    @Test
    fun textHasAdequateContrastInEveryAppearance() {
        for (appearance in Appearance.entries) {
            val p = ThemeResolver.palette(appearance, AccentChoice.BLUE.hex)
            val body = if (appearance == Appearance.HIGH_CONTRAST) 15.0 else 7.0
            assertTrue("$appearance text on background", contrast(p.onSurface, p.background) >= body)
            assertTrue("$appearance text on surface", contrast(p.onSurface, p.surface) >= body)
            assertTrue("$appearance text on raised", contrast(p.onSurface, p.surfaceRaised) >= 4.5)
            assertTrue("$appearance muted on surface", contrast(p.onSurfaceMuted, p.surface) >= 4.5)
            assertTrue("$appearance muted on raised", contrast(p.onSurfaceMuted, p.surfaceRaised) >= 4.5)
            assertTrue("$appearance rail", contrast(p.onRail, p.rail) >= 7.0)
            assertTrue("$appearance warning", contrast(p.warning, p.surface) >= 4.5)
        }
    }

    @Test
    fun everyAccentStandsOutAndCarriesReadableText() {
        for (appearance in Appearance.entries) {
            for (accent in AccentChoice.entries) {
                val p = ThemeResolver.palette(appearance, accent.hex)
                val minimum = if (appearance == Appearance.HIGH_CONTRAST) 4.5 else 3.0
                assertTrue("$appearance $accent on background", contrast(p.accent, p.background) >= minimum)
                assertTrue("$appearance $accent on surface", contrast(p.accent, p.surface) >= 3.0)
                assertTrue("$appearance text on $accent", contrast(p.onAccent, p.accent) >= 4.5)
            }
        }
    }

    /** Every palette anything is drawn in: each appearance and Talk's own, in every accent offered and some that are not. */
    private fun everyPalette(): List<Pair<String, Palette>> {
        val accents = AccentChoice.entries.map { it.hex } + listOf("#000000", "#FFFFFF", "#FFFF00", "#00008B", "#808080")
        return accents.flatMap { accent ->
            Appearance.entries.map { "$it $accent" to ThemeResolver.palette(it, accent) } +
                    listOf(false, true).map { dark ->
                        "Talk $accent dark=$dark" to ThemeResolver.overlay(ThemeRef(accent = accent), dark)
                    } + ("Talk high contrast $accent" to
                    ThemeResolver.overlay(ThemeRef(accent = accent, mode = ThemeMode.HIGH_CONTRAST), false))
        }
    }

    @Test
    fun accentTextAndFieldOutlinesCanBeReadInEveryThemeAndAccent() {
        for ((name, p) in everyPalette()) {
            for ((ground, color) in listOf("windows and pages" to p.surface, "raised rows" to p.surfaceRaised)) {
                assertTrue("$name: accent text on $ground ${contrast(p.accent, color)}", contrast(p.accent, color) >= 4.5)
                assertTrue("$name: muted text on $ground", contrast(p.onSurfaceMuted, color) >= 4.5)
                assertTrue("$name: warning on $ground ${contrast(p.warning, color)}", contrast(p.warning, color) >= 4.5)
                assertTrue("$name: field on $ground ${contrast(p.control, color)}", contrast(p.control, color) >= 3.0)
            }
            assertTrue("$name: field on the background", contrast(p.control, p.background) >= 3.0)
            assertTrue("$name: accent on the background", contrast(p.accent, p.background) >= 3.0)
            assertTrue("$name: accent marks on the rail ${contrast(p.accent, p.rail)}", contrast(p.accent, p.rail) >= 3.0)
            assertTrue("$name: text on the accent", contrast(p.onAccent, p.accent) >= 4.5)
        }
    }

    @Test
    fun materialDrawsFieldsAndAccentTextInThoseColours() {
        for ((name, p) in everyPalette()) {
            val c = colorScheme(p)
            assertEquals(name, p.control.toColor(), c.outline)
            assertEquals(name, p.outline.toColor(), c.outlineVariant)
            assertEquals(name, p.accent.toColor(), c.primary)
            assertEquals(name, p.onSurfaceMuted.toColor(), c.onSurfaceVariant)
        }
    }

    @Test
    fun hexParsingAndContrastAreExact() {
        assertEquals(0xFF3D7BFF.toInt(), ThemeResolver.parseHex("#3D7BFF"))
        assertNull(ThemeResolver.parseHex("3D7BFF"))
        assertNull(ThemeResolver.parseHex("#3D7BFG"))
        assertEquals(21.0, contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
        assertEquals(1.0, contrast(0xFF777777.toInt(), 0xFF777777.toInt()), 0.0001)
        // An unknown accent falls back to the document default rather than failing.
        assertEquals(
            ThemeResolver.palette(Appearance.DAY, ThemeRef().accent),
            ThemeResolver.palette(Appearance.DAY, "nope")
        )
    }
}
