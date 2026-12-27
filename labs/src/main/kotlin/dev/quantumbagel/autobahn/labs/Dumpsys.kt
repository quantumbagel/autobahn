// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

/**
 * Read-only helpers for `dumpsys` text captured through [LabEnvironment.shell] (instrumented runs only).
 * dumpsys is an *observation* channel: it is never consulted to decide whether an app call succeeded,
 * only recorded next to it so a human can compare "what an ordinary app saw" with "what the system says".
 */
object Dumpsys {
    private val displayHeader = Regex("""Display #(\d+)""")

    /** Capture `dumpsys activity activities`, or null when no shell observer is attached. */
    fun activities(): String? = LabEnvironment.shell?.capture("dumpsys activity activities")

    /**
     * Display ids on which an ActivityRecord of [packageName] is listed in `dumpsys activity activities`.
     * Empty when the package has no activity record at all.
     */
    fun activityDisplays(dump: String, packageName: String): Set<Int> {
        val result = linkedSetOf<Int>()
        var currentDisplay = -1
        for (line in dump.lineSequence()) {
            displayHeader.find(line)?.let { currentDisplay = it.groupValues[1].toInt() }
            if (line.contains("ActivityRecord{") && line.contains("$packageName/") && currentDisplay >= 0) {
                result += currentDisplay
            }
        }
        return result
    }

    /** Distinct `FLAG_*` names appearing on lines of [dump] that mention [name] (e.g. a virtual display's name). */
    fun flagTokens(dump: String, name: String): String =
        dump.lineSequence().filter { it.contains(name) }
            .flatMap { line -> Regex("FLAG_[A-Z_0-9]+").findAll(line).map { it.value } }
            .distinct().take(24).joinToString(",")
            .ifEmpty { "no FLAG_ tokens on lines naming the display" }

    /** At most [max] lines of [dump] matching [pattern], trimmed and truncated; a bounded excerpt, never the full dump. */
    fun excerpt(dump: String, pattern: Regex, max: Int = 12): String =
        dump.lineSequence().filter { pattern.containsMatchIn(it) }.take(max).joinToString(" | ") { it.trim().take(220) }
}
