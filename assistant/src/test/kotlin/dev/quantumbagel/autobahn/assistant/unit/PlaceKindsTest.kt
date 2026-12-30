// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.tools.PlaceKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What people say for a kind of place, and names that only sound like one. */
class PlaceKindsTest {
    @Test
    fun aKindIsUnderstoodInEveryLanguageOfTheAppAndANameStaysAName() {
        for (words in listOf(
            "the nearest gas station", "gas stations near me", "Tankstelle in der N\u00e4he", "die n\u00e4chste Tankstelle", "station-service la plus proche", "una gasolinera cerca de m\u00ed",
            "un benzinaio qui vicino", "posto de gasolina mais pr\u00f3ximo", "een tankstation in de buurt",
        )) assertEquals(words, setOf("fuel") to emptyList<String>(), PlaceKinds.of(words).let { it.kinds to it.name })
        for (words in listOf("a pharmacy that's open", "ge\u00f6ffnete Apotheke", "pharmacie ouverte", "farmacia abierta", "farmacia aperta", "farm\u00e1cia aberta", "apotheek open")) {
            assertTrue("$words: ${PlaceKinds.of(words)}", PlaceKinds.of(words).let { "pharmacy" in it.kinds })
        }
        assertEquals("mexican", PlaceKinds.of("a good Mexican restaurant").cuisine)
        assertEquals(listOf("kroger"), PlaceKinds.of("Kroger pharmacy").name)
        assertEquals("a name with a food in it", listOf("king"), PlaceKinds.of("Burger King").name)
        assertEquals(listOf("target"), PlaceKinds.of("the nearest Target").whole)
        assertEquals("its first word is no wish for the best", listOf("best", "buy"), PlaceKinds.of("Best Buy").whole)
        assertEquals(listOf("mcdonalds"), PlaceKinds.of("McDonald\u2019s near me").whole)
        assertTrue(listOf("a gas station", "some place to eat", "the nearest store", "a car wash").all(PlaceKinds::only))
        assertFalse(PlaceKinds.only("Riverbend Gardens") || PlaceKinds.only("the zoo"))
    }
}
