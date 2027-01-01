// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import dev.quantumbagel.autobahn.windows.pane.PaneSizes.Answer
import dev.quantumbagel.autobahn.windows.pane.PaneSizes.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Resizes that overtook each other left a pane settling behind Android's transition timeouts until it failed. */
class PaneSizesTest {
    @Test
    fun oneSizeSettlesAtATimeAndOnlyTheLatestFollows() {
        val sizes = PaneSizes()
        val (first, second, third) = listOf(Size(1576, 720, 240), Size(1548, 720, 280), Size(1590, 720, 220))
        sizes.give(first)
        assertEquals("opened with it", Answer.HasIt, sizes.ask(first))
        assertEquals(Answer.Give(second), sizes.ask(second))
        assertEquals(Answer.Later, sizes.ask(Size(1548, 720, 220)))
        assertEquals(Answer.Later, sizes.ask(third))
        assertNull("a late word about the size before", sizes.settled())
        sizes.begun()
        assertEquals("the one between is never given", third, sizes.settled())
        assertEquals(Answer.Give(third), sizes.ask(third))
        sizes.begun()
        assertNull(sizes.settled())

        // Back to the size that is settling: nothing more to give.
        assertEquals(Answer.Give(first), sizes.ask(first))
        sizes.begun()
        sizes.ask(second)
        sizes.ask(first)
        assertEquals(Answer.HasIt, sizes.ask(checkNotNull(sizes.settled())))
        // A surface of its own size ends the wait for any other.
        sizes.ask(second)
        sizes.ask(third)
        sizes.give(first)
        sizes.begun()
        assertNull(sizes.settled())
        // A change that failed holds nothing up.
        assertEquals(Answer.Give(second), sizes.ask(second))
        sizes.failed()
        assertEquals(Answer.Give(third), sizes.ask(third))
    }
}
