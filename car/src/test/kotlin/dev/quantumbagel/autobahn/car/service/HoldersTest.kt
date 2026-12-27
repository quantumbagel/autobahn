// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import org.junit.Assert.assertEquals
import org.junit.Test

class HoldersTest {
    @Test
    fun setupSessionAndPictureOverlapWithoutLettingThePhoneSleepBetweenThem() {
        val calls = ArrayList<String>()
        val h = Holders({ calls += "on" }, { calls += "off" })
        h.add("setup")
        h.add("link")
        h.remove("setup")
        h.add("picture")
        h.add("picture")
        h.remove("picture")
        assertEquals("held throughout", listOf("on"), calls)
        h.remove("link")
        h.remove("link")
        assertEquals(listOf("on", "off"), calls)
        h.add("setup")
        assertEquals(listOf("on", "off", "on"), calls)
    }
}
