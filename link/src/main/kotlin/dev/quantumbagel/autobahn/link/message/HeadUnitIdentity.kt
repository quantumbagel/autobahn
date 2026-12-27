// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import java.util.Locale

/**
 * What a head unit says about itself in its service discovery answer (the car's make, model and year, and the head
 * unit's make, model and software). Every field is optional: a car may leave any of them out, and the text is the car's
 * own, so it is untrusted input (any length, any characters).
 *
 * **Treat it as identifying.** It says which car the person drives, so it is never logged at info level or above by
 * Autobahn, and [toString] shows only which parts are present. Use [describe] when the text itself is to be shown to the
 * person, and [carKey] to remember per-car settings.
 */
data class HeadUnitIdentity(
    val make: String? = null,
    val model: String? = null,
    val year: String? = null,
    val headUnitMake: String? = null,
    val headUnitModel: String? = null,
    val softwareBuild: String? = null,
    val softwareVersion: String? = null,
    /** A name the head unit offers for itself (shown by some cars as the connection's name). */
    val displayName: String? = null,
) {
    /** True when the head unit said nothing usable about itself (every part missing or blank). */
    val isEmpty: Boolean
        get() = listOf(make, model, year, headUnitMake, headUnitModel, softwareBuild, softwareVersion, displayName)
            .all { clean(it) == null }

    /**
     * A stable key for remembering settings per car, from the parts that say **which car and head unit** this is:
     * make, model, year, head-unit make and head-unit model. The software build and version are left out on purpose
     * (an update would otherwise make the car a stranger), and so is the display name.
     *
     * Each part is trimmed, lower-cased, has runs of white space collapsed and control characters, `;` and `=` replaced
     * by a space, and is cut at [MAX_PART] characters, so the same car gives the same key whatever the head unit's
     * capitalisation or spacing, and a hostile head unit cannot make an unbounded or ambiguous key. Parts that are
     * missing are omitted, with labels, so a missing part never shifts another's meaning:
     * `car:make=acme;model=roadster;year=2026`. Returns null when none of the five parts is present: no key then, not a
     * shared "unknown car" key.
     */
    fun carKey(): String? {
        val parts = listOf(
            "make" to make,
            "model" to model,
            "year" to year,
            "hu-make" to headUnitMake,
            "hu-model" to headUnitModel,
        ).mapNotNull { (label, value) -> clean(value)?.let { "$label=$it" } }
        return if (parts.isEmpty()) null else KEY_PREFIX + parts.joinToString(";")
    }

    /** The parts people would recognise, for showing to the person ("Acme Roadster 2026"), or null when none. */
    fun describe(): String? =
        listOf(make, model, year).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_PART) }
            .joinToString(" ").ifEmpty { null }

    /** Which parts are present, never their text: safe in a log line. */
    override fun toString(): String {
        val present = listOf(
            "make" to make, "model" to model, "year" to year, "headUnitMake" to headUnitMake,
            "headUnitModel" to headUnitModel, "softwareBuild" to softwareBuild,
            "softwareVersion" to softwareVersion, "displayName" to displayName,
        ).filter { clean(it.second) != null }.map { it.first }
        return "HeadUnitIdentity(present=$present)"
    }

    companion object {
        const val KEY_PREFIX: String = "car:"
        const val MAX_PART: Int = 64

        private val WHITE_SPACE = Regex("\\s+")
        private val CONTROL_OR_DELIMITER = Regex("[\\p{Cntrl};=]")

        internal fun clean(raw: String?): String? {
            if (raw == null) return null
            val s = raw.replace(CONTROL_OR_DELIMITER, " ").replace(WHITE_SPACE, " ").trim().lowercase(Locale.ROOT)
            if (s.isEmpty()) return null
            return if (s.length <= MAX_PART) s else s.take(MAX_PART).trim()
        }
    }
}
