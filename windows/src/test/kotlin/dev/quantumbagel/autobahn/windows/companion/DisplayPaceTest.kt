// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayPaceTest {
    private var now = 5_000L
    private val waiting = ArrayList<Pair<Long, () -> Unit>>()
    private val seen = ArrayList<String>()
    private val pace = DisplayPace({ now }, { now += it }, { ms, then -> waiting += now + ms to then })

    private fun make(name: String) = pace.change(new = true) { seen += "$name made $now" }
    private fun end(name: String) = pace.end { seen += "$name gone $now" }
    private fun until(end: Long) {
        while (true) {
            val next = waiting.filter { it.first <= end }.minByOrNull { it.first } ?: break
            waiting.remove(next)
            now = next.first
            next.second()
        }
        now = end
    }

    /** Otherwise the phone can get stuck behind its lock screen: see [DisplayPace]. */
    @Test
    fun aDisplayGoesByItselfWhileNothingElseHappens() {
        // Two windows get new displays, one after the other. The old ones go a second after the last new one, each by itself, and not while any display changes.
        make("new 1"); end("old 1")
        until(5_900)
        make("new 2"); end("old 2")
        until(6_850)
        pace.stirred()
        until(7_200)
        assertEquals(listOf("new 1 made 5000", "new 2 made 5900", "old 1 gone 7000", "old 2 gone 7150"), seen)
        // One has only just gone: the next change waits a moment.
        make("new 3")
        assertEquals("new 3 made 7300", seen.last())
        // A window that changes its app ends the old display first. The new one doesn't wait for that, and the old one goes later.
        until(20_000)
        end("old 3"); make("new 4")
        until(30_000)
        assertEquals(listOf("new 4 made 20000", "old 3 gone 21000"), seen.takeLast(2))
        // Changes without an end: it goes after all, or the old ones would pile up.
        end("old 4")
        for (at in 30_000L..42_000L step 100) { until(at); pace.stirred() }
        assertEquals("old 4 gone 40000", seen.last())
    }
}
