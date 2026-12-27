// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which display a pane's app is on, as a caller outside the main thread may ask it. */
class PaneDisplaysTest {
    private val displays = PaneDisplays()

    private fun say(generation: Int, state: PaneState) =
        displays.follow(PaneEvent.StateChanged(1, generation, state))

    @Test
    fun onlyAnAppThatWasSeenHasADisplay() {
        say(3, PaneState.Requested)
        say(3, PaneState.Attached(12))
        say(3, PaneState.FrameSeen(12))
        assertNull("not the app yet", displays.of(1, 3))
        say(3, PaneState.Interactive(12, "org.example.music/.Main"))
        assertEquals(12, displays.of(1, 3))
        say(3, PaneState.Settling(12, "org.example.music/.Main"))
        assertEquals("still the same app while its window settles", 12, displays.of(1, 3))
        say(3, PaneState.FrameSeen(12))
        assertEquals("covered by a prompt: still there to be asked about", 12, displays.of(1, 3))
        say(3, PaneState.Suspended(12))
        assertNull("out of sight", displays.of(1, 3))
        say(3, PaneState.FrameSeen(12))
        assertNull("not seen again yet", displays.of(1, 3))
    }

    @Test
    fun aDisplayBelongsToOneGeneration() {
        say(3, PaneState.Interactive(12, "org.example.music/.Main"))
        assertNull(displays.of(1, 4))
        assertNull(displays.of(2, 3))
        say(4, PaneState.Interactive(13, "org.example.music/.Main"))
        assertNull(displays.of(1, 3))
        say(3, PaneState.Closed)
        assertEquals("the old generation's end is late news", 13, displays.of(1, 4))
        say(4, PaneState.Closed)
        assertNull(displays.of(1, 4))
    }
}
