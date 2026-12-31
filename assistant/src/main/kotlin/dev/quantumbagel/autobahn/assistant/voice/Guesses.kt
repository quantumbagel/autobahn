// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.voice

import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver

/**
 * Which of a recognizer's guesses to go by. Names are what it hears worst, and it doesn't know the person's: "open way mark
 * naps" is its first choice, and "open Waymark Maps" its third. Decided on the phone.
 *
 * Its first choice stays, unless the two differ in one stretch of words only, that stretch is nothing's name in the first and
 * exactly one thing's name in the other, and no other guess names something else. What comes before it must be the same,
 * because a name follows what to do with it.
 */
internal object Guesses {
    /** [names]: for each thing here, everything it is called. */
    fun pick(guesses: List<String>, names: List<Set<String>>): String {
        val first = guesses.first()
        val said = words(first)
        val things = names.map { all -> all.map { ReferenceResolver.normalize(it) }.filter { it.isNotEmpty() }.toSet() }
        val meant = guesses.drop(1).mapNotNull { guess -> named(said, words(guess), things)?.let { guess to it } }
        return meant.firstOrNull()?.first?.takeIf { meant.distinctBy { it.second }.size == 1 } ?: first
    }

    /** The one of [things] that [other] names where [said] names nothing. */
    private fun named(said: List<String>, other: List<String>, things: List<Set<String>>): Int? {
        val shorter = minOf(said.size, other.size)
        var from = 0
        while (from < shorter && said[from] == other[from]) from++
        var tail = 0
        while (tail < shorter - from && said[said.lastIndex - tail] == other[other.lastIndex - tail]) tail++
        if (from == 0 || from == said.size - tail || from == other.size - tail) return null
        // "Save this place as Work" makes a name, and one that is there already would be replaced.
        if (said[from - 1] in NEW_NAME) return null
        val differs = said.subList(from, said.size - tail).joinToString(" ")
        if (things.any { all -> all.any { differs in it } }) return null
        // The recognizer may have got part of a name right: "Google naps". The widest stretch that is a name counts.
        for (width in minOf(tail, NEIGHBORS) + minOf(from - 1, NEIGHBORS) downTo 0) {
            for (left in minOf(from - 1, NEIGHBORS, width) downTo 0) {
                val right = width - left
                if (right > minOf(tail, NEIGHBORS)) continue
                fun fits(words: List<String>): List<Int> {
                    val name = ReferenceResolver.normalize(words.subList(from - left, words.size - tail + right).joinToString(" "))
                    return things.indices.filter { name in things[it] }
                }
                if (fits(said).isNotEmpty()) return null
                val found = fits(other)
                if (found.isNotEmpty()) return found.singleOrNull()
            }
        }
        // "Maps", where only Waymark Maps is there.
        val part = " ${other.subList(from, other.size - tail).joinToString(" ")} "
        return if (part.length < SHORTEST + 2) null else things.indices.filter { i -> things[i].any { part in " $it " } }.singleOrNull()
    }

    /** As names are compared, but every word stays. */
    private fun words(text: String): List<String> =
        text.split(' ').map { ReferenceResolver.normalize(it) }.filter { it.isNotEmpty() }

    private const val NEIGHBORS = 2
    private const val SHORTEST = 3
    private val NEW_NAME = setOf("as", "called", "named", "als", "comme", "como", "come", "jako")
}
