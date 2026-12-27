// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * An app string with the same name as a library's replaces the library's text everywhere at merge time, silently.
 * The emulator run found exactly that: the app's old "Talk will open the assistant in a later build" showed inside
 * `:assistant-android`'s Talk surface. This pins that no app string, plural or array shares a library's name.
 */
class ResourceNamesTest {
    private val pattern = Regex("""<(string|plurals|string-array)\s+name="([^"]+)"""")

    private fun names(dir: String): Set<String> = File(dir).walkTopDown()
        .filter { it.isFile && it.extension == "xml" && it.parentFile.name.startsWith("values") }
        .flatMap { f -> pattern.findAll(f.readText()).map { it.groupValues[2] } }
        .toSet()

    @Test
    fun noAppStringOverridesALibrarysString() {
        val app = names("src/main/res") + names("src/debug/res")
        for (lib in listOf("car", "assistant-android", "windows", "link")) {
            val clash = app intersect names("../$lib/src/main/res")
            assertEquals("app strings that replace :$lib's", emptySet<String>(), clash)
        }
    }
}
