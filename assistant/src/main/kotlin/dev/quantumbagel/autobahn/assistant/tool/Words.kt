// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

/**
 * Small helpers for the sentences the assistant says or shows. A reason handed over by a port is a clause such as
 * "its media library did not answer", so it needs a capital letter and a full stop to stand as a sentence.
 */
internal fun sentenceOf(reason: String): String {
    val t = reason.trim()
    if (t.isEmpty()) return ""
    val capital = t.replaceFirstChar { it.uppercase() }
    return if (capital.last() in ".!?") capital else "$capital."
}

/** Why nothing was done to a minimized window, in `:core`'s own words for it. */
internal const val WINDOW_MINIMIZED: String = "That window is minimized. Restore it first."

/** "1 window", "2 windows". */
internal fun windows(count: Int): String = if (count == 1) "1 window" else "$count windows"

/** "Friday" for a day name kept as an enum in lower case. */
internal fun dayWord(lower: String): String = lower.replaceFirstChar { it.uppercase() }
