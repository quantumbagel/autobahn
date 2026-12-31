// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The licenses as Settings shows them. That none is missing is for `tools/release.py --verify`, which has the APK. */
class LicensePagesTest {
    private val files = File("src/main/assets/licenses")

    @Test
    fun everyLicenseIsReadWholeWhateverItsLineBreaks() {
        val index = files.resolve("index.txt").readText()
        val notices = parseNotices(index)
        assertEquals(Regex("(?m)^\\[").findAll(index).count(), notices.size)
        assertEquals(Regex("(?m)^library ").findAll(index).count(), notices.sumOf { it.libraries.size })
        fun words(text: String) = text.split(Regex("\\s+")).filter(String::isNotEmpty)
        for (file in notices.flatMap { it.texts }.toSet()) {
            val text = files.resolve(file).readText()
            val shown = licenseParagraphs(text)
            assertEquals(file, words(text), words(shown.joinToString(" ")))
            assertTrue(file, shown.size > 3 && shown.none { it.isEmpty() })
        }
    }
}
