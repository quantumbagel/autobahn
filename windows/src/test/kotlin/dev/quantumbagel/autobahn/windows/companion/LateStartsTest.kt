// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An app whose window was closed while it was starting, and what then comes to the front of the phone. */
class LateStartsTest {
    private val late = LateStarts(own = "autobahn", watchMs = 6_000)

    @Test
    fun onlyAnAppThatComesByItselfIsSentBack() {
        late.closed("music", front = "autobahn", now = 0)
        assertFalse(late.look("autobahn", emptySet(), now = 100))
        assertTrue(late.look("music", emptySet(), now = 1_400))
        assertFalse(late.look("autobahn", emptySet(), now = 1_500))
        assertTrue("and once more", late.look("music", emptySet(), now = 3_000))

        assertFalse("the home screen", late.look("launcher", emptySet(), now = 3_100))
        assertFalse("opened from there", late.look("music", emptySet(), now = 3_200))
        assertFalse(late.watches)
    }

    @Test
    fun nothingIsSentBackLaterOrWhereAutobahnWasNotInFrontOrTheAppHasAWindowAgain() {
        late.closed("music", front = "autobahn", now = 0)
        assertFalse(late.look("music", emptySet(), now = 6_000))

        late.closed("music", front = "launcher", now = 10_000)
        assertFalse(late.look("music", emptySet(), now = 10_100))

        late.closed("music", front = "autobahn", now = 20_000)
        assertFalse(late.look("music", setOf("music"), now = 20_100))
        assertFalse(late.watches)
    }
}
