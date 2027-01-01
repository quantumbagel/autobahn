// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeCardTest {
    @Test
    fun aCardStandsInTheNearerCornerAndASmallOneBesideItsPlace() {
        // The time begins the edge, and Talk is the last but one of its places.
        assertEquals(0, cardStart(size = 400, room = 750, middle = 48, reach = 28))
        assertEquals(350, cardStart(size = 400, room = 750, middle = 606, reach = 28))
        assertEquals(610, cardStart(size = 140, room = 750, middle = 606, reach = 28))
        assertEquals(578, cardStart(size = 80, room = 750, middle = 606, reach = 28))
    }

    @Test
    fun aTabletKeepsMostOfItsWidthAndAPhoneGivesAllOfIt() {
        assertEquals(440.dp, cardWidth(PAGE_WIDTH, room = 752.dp, high = 1109.dp, side = false, large = false))
        assertEquals(480.dp, cardWidth(640.dp, room = 752.dp, high = 1109.dp, side = false, large = false))
        assertEquals(411.dp, cardWidth(PAGE_WIDTH, room = 411.dp, high = 830.dp, side = false, large = false))
        assertEquals(480.dp, cardWidth(640.dp, room = 1109.dp, high = 752.dp, side = true, large = false))
    }
}
