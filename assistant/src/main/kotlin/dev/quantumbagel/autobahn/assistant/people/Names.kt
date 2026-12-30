// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.people

import java.text.Normalizer

/**
 * How well a name that was said fits one that is there. A recognizer writes names as it hears them: "Ana", "Kristof", "Steven".
 * So a name also fits by its sound and by nearly the same letters, but one that fits better always comes first.
 */
internal object Names {
    /** Best first. Everything after [SOME] may have been meant, and only the person can tell. */
    enum class Fit {
        /** All of the name, or a nickname. */
        WHOLE,

        /** Every word that was said is one of the name's: "Anna" for Anna Example. */
        SOME,

        /** The beginning of one: "Chris" for Christopher. */
        START,

        /** It sounds the same, or is off by a letter or two. */
        SOUND;

        val sure: Boolean get() = this <= SOME
    }

    fun fit(said: String, name: String): Fit? {
        val s = words(said).ifEmpty { return null }
        val n = words(name).ifEmpty { return null }
        return when {
            s == n || s.joinToString("") == n.joinToString("") -> Fit.WHOLE
            each(s, n) { a, b -> a == b } -> Fit.SOME
            each(s, n) { a, b -> a == b || a.length >= 3 && b.startsWith(a) } -> Fit.START
            each(s, n) { a, b -> a == b || alike(a, b) } -> Fit.SOUND
            else -> null
        }
    }

    /** The words of a name as they are compared: without accents, capitals and what stands between them. */
    fun words(text: String): List<String> =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace("ß", "ss").replace('\u2019', '\'')
            .replace("'s ", " ").removeSuffix("'s").replace("'", "")
            .split(BETWEEN).filter { it.isNotEmpty() && it !in TITLES }

    /** Each of [said] has one of [name] to itself. */
    private fun each(said: List<String>, name: List<String>, fits: (String, String) -> Boolean): Boolean {
        val left = name.toMutableList()
        return said.all { a -> left.indexOfFirst { fits(a, it) }.let { i -> (i >= 0).also { if (it) left.removeAt(i) } } }
    }

    private fun alike(a: String, b: String): Boolean {
        if (a.length < 3 || b.length < 2) return false
        val most = if (maxOf(a.length, b.length) >= 7) 2 else 1
        return sound(a) == sound(b) && kotlin.math.abs(a.length - b.length) <= 3 || a[0] == b[0] && a.length >= 4 && distance(a, b) <= most
    }

    /** The consonants as they sound, with voiced and unvoiced ones taken for the same. Of the vowels only one in front counts. */
    internal fun sound(word: String): String {
        var w = word
        for ((from, to) in SPELLINGS) w = w.replace(from, to)
        val out = StringBuilder()
        for ((i, c) in w.withIndex()) {
            val s = SOUNDS[c] ?: if (c in VOWELS) (if (i == 0) 'a' else null) else if (c == 'h' && i > 0) null else c
            if (s != null && out.lastOrNull() != s) out.append(s)
        }
        return out.toString()
    }

    private fun distance(a: String, b: String): Int {
        var before = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val now = IntArray(b.length + 1)
            now[0] = i
            for (j in 1..b.length) {
                now[j] = minOf(before[j] + 1, now[j - 1] + 1, before[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            before = now
        }
        return before[b.length]
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val BETWEEN = Regex("[^\\p{L}\\p{N}]+")

    /** Said with a name and not part of it. */
    private val TITLES = setOf("the", "my", "mr", "mrs", "ms", "dr", "herr", "frau")
    private const val VOWELS = "aeiouy"

    /** One after the other, so the longer ones come first. */
    private val SPELLINGS = listOf(
        Regex("^(kn|gn)") to "n", Regex("^wr") to "r", Regex("tsch|sch|tch|sh|ch|cz") to "x", Regex("^x(?=r)|ck") to "k",
        Regex("ph") to "f", Regex("gh(?=t|$)") to "", Regex("th") to "t", Regex("dg|j") to "x", Regex("c(?=[eiy])") to "s",
        Regex("qu|q") to "k",
    )
    private val SOUNDS = mapOf('b' to 'p', 'd' to 't', 'g' to 'k', 'c' to 'k', 'v' to 'f', 'z' to 's')
}
