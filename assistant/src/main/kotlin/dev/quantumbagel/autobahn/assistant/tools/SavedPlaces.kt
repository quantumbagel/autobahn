// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import java.util.Locale

/** Which kept place a person means by what they call it, for the model's calls and for commands without one alike. */
object SavedPlaces {
    /** The one of that name, or meant by that word; else every one that has the words in its name. */
    fun match(name: String, places: List<SavedPlace>): List<SavedPlace> {
        val wanted = plain(name).removePrefix("my ").removePrefix("the ")
        if (wanted.isEmpty()) return emptyList()
        places.filter { p -> (listOf(p.name, p.name.substringBefore(',')) + p.also).any { plain(it) == wanted } }
            .takeIf { it.isNotEmpty() }?.let { return it }
        return places.filter { " ${plain(it.name)} ".contains(" $wanted ") }
    }

    private fun plain(text: String): String = text.lowercase(Locale.ROOT).replace('\u2019', '\'')
        .replace(Regex("[^\\p{L}\\p{N}'&-]+"), " ").trim()
}
