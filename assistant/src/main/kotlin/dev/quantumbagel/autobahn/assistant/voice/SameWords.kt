// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.voice

import java.util.Locale

/**
 * Whether two readings of one utterance say the same. A recognizer changes capitals, punctuation and spaces to the end ("open moon fin" and
 * "Open Moonfin."), and none of that is another request. Before a digit they do count: "1.5" isn't "15", and "-5" isn't "5". When in
 * doubt it is not the same, which only costs time.
 */
internal object SameWords {
    fun same(a: String, b: String): Boolean = a == b || plain(a) == plain(b)

    private fun plain(said: String): String = buildString {
        val text = said.lowercase(Locale.ROOT)
        var gap = -1
        for ((i, c) in text.withIndex()) {
            if (between(c)) {
                if (gap < 0) gap = i
                continue
            }
            if (gap >= 0 && c.isDigit()) {
                val mark = text.substring(gap, i).firstOrNull { !it.isWhitespace() }
                if (lastOrNull()?.isDigit() == true) append(mark ?: ' ')
                else if (mark?.category == CharCategory.DASH_PUNCTUATION) append(mark)
            }
            gap = -1
            append(c)
        }
    }

    /** A sign such as "$" or "+" isn't one of these: it is said. */
    private fun between(c: Char) = c != '%' && (c.isWhitespace() || c.category in MARKS)

    private val MARKS = setOf(
        CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION, CharCategory.CONNECTOR_PUNCTUATION,
        CharCategory.OTHER_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
    )
}
