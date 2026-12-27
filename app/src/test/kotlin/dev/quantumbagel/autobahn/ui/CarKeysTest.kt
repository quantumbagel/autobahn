// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarKeysTest {
    private fun write(word: String): String = word.fold("") { text, c ->
        if (c == ' ') CarKeys.space(text, 80) else CarKeys.type(text, c, CarKeys.capital(text, shift = false), 80, Locale.ROOT)
    }

    @Test
    fun namesGetTheirCapitalsAndSingleSpaces() {
        assertEquals("Example Road 5", write("example  road 5"))
        assertEquals("", CarKeys.space("", 80))
        assertTrue(CarKeys.capital("Example ", shift = false))
        assertFalse("Shift turns it round, both ways", CarKeys.capital("Example ", shift = true))
        assertTrue(CarKeys.capital("Mc", shift = true))
    }

    @Test
    fun nothingGrowsPastTheLimitAlsoWhereACapitalIsLonger() {
        assertEquals("abc", CarKeys.type("abc", 'd', false, 3, Locale.ROOT))
        assertEquals("abc", CarKeys.space("abc", 3))
        assertEquals("ab", CarKeys.type("ab", '\u00df', true, 3, Locale.ROOT))
    }

    @Test
    fun deletingTakesALetterOrAWord() {
        assertEquals("ab", CarKeys.delete("abc"))
        assertEquals("", CarKeys.delete(""))
        assertEquals("a", CarKeys.delete("a\ud83d\ude80"))
        assertEquals("Example ", CarKeys.deleteWord("Example Road "))
        assertEquals("", CarKeys.deleteWord("Example"))
    }

    @Test
    fun everyLetterAndFigureIsThereAndNoRowIsTooWideForAFinger() {
        for (language in listOf("en", "de", "fr", "tr")) {
            assertEquals(('a'..'z').toSet(), CarKeys.rows(KeyPage.LETTERS, language).joinToString("").toSet())
        }
        assertTrue(CarKeys.rows(KeyPage.NUMBERS, "en").joinToString("").toSet().containsAll(('0'..'9').toSet()))
        for (page in KeyPage.entries) for (language in listOf("en", "de", "fr")) {
            val rows = CarKeys.rows(page, language)
            assertEquals(3, rows.size)
            assertEquals(rows.joinToString("").length, rows.joinToString("").toSet().size)
            // Shift and Delete beside the last row are as wide as 1.4 keys each.
            assertTrue(rows[0].length <= 10 && rows[1].length <= 10 && rows[2].length + 2.8 <= 11)
        }
    }
}
