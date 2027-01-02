// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.render.PLAYBACK_SCRIM
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/** Words can be read in every theme, by WCAG 2's measure: 4.5 for text, 3 for what only has to be seen. */
class PaletteTest {
    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun contrast(a: Int, b: Int): Double = listOf(luminance(a), luminance(b)).sorted().let { (dark, light) -> (light + 0.05) / (dark + 0.05) }

    @Test
    fun everyInkIsReadOnEverythingItIsWrittenOn() {
        val brightestArt = (255 * (1 - PLAYBACK_SCRIM)).roundToInt() * 0x010101
        assertTrue("white playback symbol over white artwork", contrast(0xFFFFFF, brightestArt) >= 3)
        for (p in Appearance.entries.map(ThemeResolver::palette)) {
            val inks = mapOf("text" to p.onSurface, "quiet text" to p.onSurfaceMuted, "the accent" to p.accent, "a warning" to p.warning)
            for (ground in listOf(p.background, p.surface, p.surfaceRaised)) for ((what, ink) in inks)
                assertTrue("$what in ${p.appearance}: ${contrast(ink, ground)}", contrast(ink, ground) >= 4.5)
            assertTrue("on the accent in ${p.appearance}", contrast(p.onAccent, p.accent) >= 4.5)
            assertTrue("on the main button in ${p.appearance}", contrast(p.onSignal, p.signal) >= 4.5)
            assertTrue("on the button that deletes in ${p.appearance}", contrast(p.onDanger, p.danger) >= 4.5)
            assertTrue("deleting as a word in ${p.appearance}", contrast(p.dangerInk, p.surface) >= 4.5)
            assertTrue("what can't be pressed yet in ${p.appearance}", contrast(p.onSurfaceMuted, p.sunk) >= 4.5)
            assertTrue("the edge of a control in ${p.appearance}", contrast(p.control, p.surface) >= 3)
        }
    }
}
