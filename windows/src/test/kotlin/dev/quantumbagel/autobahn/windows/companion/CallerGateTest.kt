// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerGateTest {
    @Test
    fun nobodyIsAdmittedBeforeTheAppConnected() {
        val gate = SingleUidGate()
        assertFalse(gate.admit(10158))
        assertFalse(gate.admit(2000))
        assertEquals(2, gate.refused)
    }

    @Test
    fun onlyTheAppsUidIsAdmittedAndEveryOtherCallIsCounted() {
        val check: CallerCheck = SingleUidGate().apply { allow(10158) }
        assertTrue(check.admit(10158))
        assertFalse(check.admit(10159))
        assertFalse("not even the shell itself", check.admit(2000))
        assertFalse("nor root", check.admit(0))
        assertTrue(check.admit(10158))
        assertEquals(3, check.refused)
    }

    @Test
    fun clearingRevokes() {
        val gate = SingleUidGate().apply { allow(10158) }
        gate.clear()
        assertFalse(gate.admit(10158))
    }

    @Test
    fun requestRules() {
        assertNull(RequestRules.checkPane(0, 0))
        assertNotNull(RequestRules.checkPane(-1, 0))
        assertNull(RequestRules.checkSize(528, 528, 176))
        assertNotNull(RequestRules.checkSize(8, 528, 176))
        assertNotNull(RequestRules.checkSize(528, 528, 1000))
        assertNull(RequestRules.checkTarget("com.android.deskclock", null))
        assertNull(RequestRules.checkTarget("dev.quantumbagel.autobahn.probe", ".EmbeddableActivity"))
        assertNotNull("no shell syntax in a package", RequestRules.checkTarget("a.b;reboot", null))
        assertNotNull(RequestRules.checkTarget("nodots", null))
        assertNotNull(RequestRules.checkTarget("a.b", "x y"))
        assertEquals("a.b.C", RequestRules.fullClassName("a.b", ".C"))
        assertEquals("x.Y", RequestRules.fullClassName("a.b", "x.Y"))
    }

    @Test
    fun onlyTouchActions() {
        assertNull(RequestRules.checkTouch(0, 1, 4))
        assertNull("POINTER_DOWN of pointer 1", RequestRules.checkTouch(5 or (1 shl 8), 2, 8))
        assertNotNull("pointer index out of range", RequestRules.checkTouch(5 or (2 shl 8), 2, 8))
        assertNotNull("hover is not a touch", RequestRules.checkTouch(7, 1, 4))
        assertNotNull(RequestRules.checkTouch(0, 17, 68))
        assertNotNull(RequestRules.checkTouch(0, 2, 4))
    }

    /** The companion opens links as the shell user, so it takes places and routes and nothing else. */
    @Test
    fun onlyLinksToAPlaceOrARoute() {
        for (link in listOf(
            "geo:39.96,-83.0?q=39.96,-83.0(Garden)", "google.navigation:q=1%20Park%20Road",
            "waze://?ll=39.96%2C-83.0&navigate=yes", "om://search?query=garden",
            "osmand.api://navigate?dest_lat=39.96&dest_lon=-83.0",
            "https://www.google.com/maps/dir/?api=1&destination=Home&waypoints=Garden&dir_action=navigate",
        )) assertNull(link, RequestRules.checkLink(link))
        for (link in listOf(
            null, "", "geo", "https://example.com", "https://www.google.com/search?q=x", "https://www.google.com.example.com/maps/dir/?api=1&x", "intent://x#Intent;end", "file:///sdcard/x", "content://x/y", "tel:1",
            "GEO:1,2", " geo:1,2", "geo:1,2\nx", "geo:1 2", "geo:" + "1".repeat(2_000),
        )) assertNotNull("$link", RequestRules.checkLink(link))
    }

    /** What Autobahn hands an app to search for is a few words on one line, whatever they say. */
    @Test
    fun aSearchIsAFewWordsOnOneLine() {
        for (words in listOf("Skylark", "Tom & Jerry's: 2 \u2013 caf\u00e9?", "https://example.com", "x".repeat(200))) assertNull(words, RequestRules.checkWords(words))
        for (words in listOf(null, "", "  ", "a\nb", "a\u0000", "a\u2028b", "x".repeat(201))) assertNotNull("$words", RequestRules.checkWords(words))
    }

    /** Security review N3: NaN passes `coerceIn`; a non-finite value is refused before any event is made. */
    @Test
    fun onlyFiniteCoordinates() {
        assertNull(RequestRules.checkCoords(floatArrayOf(10f, 20f, 1f, 0.5f)))
        assertNotNull(RequestRules.checkCoords(floatArrayOf(Float.NaN, 20f, 1f, 0.5f)))
        assertNotNull(RequestRules.checkCoords(floatArrayOf(10f, Float.POSITIVE_INFINITY, 1f, 0.5f)))
        assertNotNull(RequestRules.checkCoords(floatArrayOf(10f, 20f, Float.NaN, 0.5f)))
        assertNotNull(RequestRules.checkCoords(floatArrayOf(10f, 20f, 1f, Float.NEGATIVE_INFINITY)))
    }

    /** Security review N1: a late death notice of an earlier app process must not close a newer connection. */
    @Test
    fun onlyTheCurrentConnectionsDeathReleasesThePanes() {
        val earlier = Any()
        val current = Any()
        assertTrue(DeathNotices.isCurrent(current, current))
        assertFalse(
            "an earlier process's notice, after the app connected again",
            DeathNotices.isCurrent(current, earlier)
        )
        assertFalse("after the release there is no connection", DeathNotices.isCurrent(null, current))
    }
}
