// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colours for a host without the app's own theme: words 4.5:1, the edge of a text field 3:1, on every ground. */
class AssistantThemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    @Test
    fun everyWordAndFieldCanBeReadInEveryAppearance() {
        for (look in AssistantAppearance.entries) {
            val c = AssistantSchemes.of(look, AssistantSchemes.accent(look), AssistantSchemes.onAccent(look))
            for (ground in listOf(c.background, c.surface, c.surfaceVariant)) {
                for ((name, ink) in listOf(
                    "text" to c.onSurface, "muted" to c.onSurfaceVariant, "accent" to c.primary, "warning" to c.error,
                )) assertTrue("$look $name: ${contrast(ink, ground)}", contrast(ink, ground) >= 4.5f)
                assertTrue("$look field: ${contrast(c.outline, ground)}", contrast(c.outline, ground) >= 3f)
            }
            assertTrue("$look on accent", contrast(c.onPrimary, c.primary) >= 4.5f)
        }
    }

    @Test
    fun aNameTakesASecondLineOnceTextIsLarge() {
        assertEquals(1, labelLines(1.3f))
        assertEquals(2, labelLines(2f))
    }
}
