// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticNameTest {
    private fun name(vararg windows: String, taken: List<String> = emptyList()) =
        ScreenNames.automatic(windows.toList(), taken, "%1\$s and %2\$s", "%1\$s, %2\$s", "My layout")

    @Test
    fun theWindowsAreTheName() {
        assertEquals("Maps", name("Maps"))
        assertEquals("Maps and Music", name("Maps", "Music"))
        assertEquals("Maps, Music and Clock", name("Maps", "Music", "Clock"))
        assertEquals("Maps, Music, Clock and Trip", name("Maps", "Music", "Clock", "Trip"))
        assertEquals("My layout", name())
        assertEquals("two of the same say it once", "Clock", name("Clock", "clock"))
    }

    @Test
    fun aTakenNameGetsTheNextNumberWhateverItsCase() {
        assertEquals("Maps and Music 2", name("Maps", "Music", taken = listOf("MAPS AND MUSIC")))
        assertEquals("Maps and Music 3", name("Maps", "Music", taken = listOf("Maps and Music", "Maps and Music 2")))
        assertEquals("My layout 2", name(taken = listOf("My layout")))
    }

    @Test
    fun everyNameIsOneTheEditorAccepts() {
        val long = "An app with quite a remarkably long name"
        val cases = listOf(
            name("Navigation Pro", "Internet Radio", "Vehicle") to "Navigation Pro",
            name(long, "Music") to long.take(32).trim(),
            name(long, taken = listOf(long.take(32).trim())) to long.take(30).trim() + " 2",
            name("50% \$1 %s", "Mu\nsic") to "50% \$1 %s and Music",
            name("  ", "Music") to "Music",
        )
        for ((actual, expected) in cases) {
            assertTrue("$actual starts with $expected", actual.startsWith(expected))
            assertEquals(actual, ScreenNames.normalize(actual))
        }
        // Both names are 33 characters, one too many, so only the first is left.
        assertEquals("Navigation Pro", name("Navigation Pro", "Internet Radio", "Vehicle"))
    }
}
