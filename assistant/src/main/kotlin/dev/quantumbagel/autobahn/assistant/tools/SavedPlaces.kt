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

/** Words that say where somebody lives or works. Kept as a preference they would go to the AI service with every request. */
internal object Addresses {
    private const val STREET = "street|st|avenue|ave|av|road|rd|boulevard|blvd|drive|dr|lane|ln|way|parkway|pkwy|court|ct|circle|cir|place|pl|square|sq|highway|hwy|terrace|" +
            "stra\u00dfe|strasse|str|weg|platz|allee|gasse|rue|chemin|impasse|calle|avenida|carrera|paseo|via|viale|piazza|corso|rua|travessa|pra\u00e7a|straat|laan|plein|gracht"
    private val NUMBER_FIRST = Regex("(?<![\\p{L}\\p{N}])\\d{1,5}[a-z]?,?\\s+([\\p{L}'.]+\\s+){0,4}?($STREET)\\b", RegexOption.IGNORE_CASE)
    private val STREET_FIRST = Regex("(\\b($STREET)\\.?\\s+([\\p{L}'.]+\\s+){0,4}?|[\\p{L}]+(stra\u00dfe|strasse|str\\.|weg|platz|allee|gasse|straat|laan|plein|gracht)\\s+)\\d{1,5}(?!\\p{L}{2})", RegexOption.IGNORE_CASE)
    private val POSITION = Regex("[+-]?\\d{1,3}\\.\\d{3,}\\s*,\\s*[+-]?\\d{1,3}\\.\\d{3,}")

    /** A name that says that its value is where a place is. */
    private val KEY = Regex("(^|_)(address|adresse|direccion|indirizzo|endereco|adres)($|_)|^(my_)?(home|work|office|house)(_location)?$")

    fun isOne(key: String?, value: String?): Boolean {
        val v = value.orEmpty()
        if (NUMBER_FIRST.containsMatchIn(v) || STREET_FIRST.containsMatchIn(v) || POSITION.containsMatchIn(v)) return true
        return KEY.containsMatchIn(key.orEmpty().trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "_")) && v.isNotBlank()
    }
}
