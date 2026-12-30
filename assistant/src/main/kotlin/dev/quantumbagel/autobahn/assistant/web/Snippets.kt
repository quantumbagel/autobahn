// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.web

import java.net.URI

/**
 * What search services take out of pages is Markdown in pieces: headings, half tables, marks for what was left out. This makes plain
 * lines of it, for the model and for the screen. Lines stay lines, since a score in a table is told by them.
 */
object Snippets {
    private val LEFT_OUT = Regex("\\s*\\[(?:\\.\\.\\.|\u2026)]\\s*")
    private val IMAGE = Regex("!\\[[^\\]\\n]{0,300}]\\([^)\\s]{0,2000}\\)")
    private val LINK = Regex("\\[([^\\]\\n]{0,300})]\\([^)\\s]{0,2000}(?: \"[^\"\\n]{0,200}\")?\\)")
    private val TAG = Regex("</?[a-zA-Z][^>\\n]{0,300}>")
    private val HEAD = Regex("^(?:\\s*(?:#{1,6}|>|[-*+\u2022\u25aa\u25cf\u25b2]|\\d{1,2}[.)])\\s+)+")
    private val STRONG = Regex("\\*\\*|__|`|(?<![\\p{L}\\p{N}])[*_](?=\\S)|(?<=\\S)[*_](?![\\p{L}\\p{N}])")
    private val ESCAPED = Regex("\\\\([\\\\`*_\\{\\}\\[\\]()#+.!|>~-])")
    private val RULE = Regex("[\\s|:=_-]*")

    /** Signs that say nothing when read out, and only take room. */
    private val PICTURES = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{25A0}-\\x{25FF}]")

    /** Where a sentence ends, which isn't in "1 p.m. ET", "vs. Otters" or "Oct. 28". */
    private val END = "jan feb mar apr jun jul aug sept sep oct nov dec vs no st mr mrs dr inc ltd approx".split(' ')
        .joinToString("|") { "[${it[0]}${it[0].uppercaseChar()}]${it.drop(1)}" }.let { short ->
            Regex("(?<!(?:^|[^\\p{L}])(?:\\p{L}|$short)\\.)(?<=[.!?\u2026][\"'\u201d\u2019)]{0,2})\\s+|(?<=[\u3002\uff01\uff1f])\\s*")
        }
    private val WORDS = Regex("[\\p{L}\\p{N}]+")

    /** [text] as plain lines, up to [most] characters. What the [title] says already isn't said again. */
    fun plain(text: String, title: String, most: Int): String {
        val out = StringBuilder()
        val seen = HashSet<String>().apply { add(letters(title)) }
        for (raw in text.replace(LEFT_OUT, "\n").lineSequence()) {
            val line = line(raw)
            // A line of rules, or one that was there already, as menus are on top and at the bottom.
            if (line.none(Char::isLetterOrDigit) || !seen.add(letters(line))) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
            if (out.length >= most) break
        }
        return if (out.length <= most) out.toString() else out.toString().take(most).substringBeforeLast(' ') + "\u2026"
    }

    private fun line(raw: String): String {
        if (RULE.matches(raw)) return ""
        var line = HtmlPage.entities(raw).replace(IMAGE, " ").replace(LINK, "$1").replace(TAG, " ").replace(HEAD, "").replace(STRONG, "")
            .replace("\\|", "/").replace(ESCAPED, "$1")
        if (line.count { it == '|' } >= 2) line = line.split('|').map { it.trim() }.filter { it.isNotEmpty() && !RULE.matches(it) }.joinToString(" | ")
        return HtmlPage.tidy(line.replace(PICTURES, " "))
    }

    /**
     * One or two whole sentences of [plain] for a glance, together no longer than [most]: those that are nearest to the [query]. Null where
     * there is none, only tables, names and numbers.
     */
    fun glance(plain: String, query: String, most: Int = 150): String? {
        val wanted = words(query)
        val all = plain.lines().filter { '|' !in it }.flatMap { it.split(END) }.map { it.trim() }.filter(::isSentence)
        // A heading that asks says less than its answer.
        val sentences = all.filter { it.last() != '?' && it.last() != '\uff1f' }.ifEmpty { all }
        // Two that follow each other, where both have room.
        val near = sentences.mapIndexed { i, s -> sentences.getOrNull(i + 1)?.takeIf { s.length + it.length < most }?.let { "$s $it" } ?: s }
        // The first of the best: that is where a page says what it is about.
        val best = near.maxByOrNull { s -> words(s).toSet().count { it in wanted } } ?: return null
        return best.let { if (it.length <= most) it else it.take(most).substringBeforeLast(' ').trimEnd(',', ';', ':', '-') + "\u2026" }
    }

    /**
     * It ends as one, and has a few words before that, not only names and numbers. Scripts without spaces have long words, and some have
     * no small letters.
     */
    private fun isSentence(s: String): Boolean {
        if (s.trimEnd('"', '\'', '\u201d', '\u2019', ')').lastOrNull() !in ENDS) return false
        val words = WORDS.findAll(s).map { it.value }.toList()
        if (words.size < 5) return s.length >= 15 && s.any { Character.isIdeographic(it.code) }
        return s.none(Char::isUpperCase) || words.count { it.length > 1 && it.first().isLowerCase() } * 3 >= words.size
    }

    private val ENDS = setOf('.', '!', '?', '\u3002', '\uff01', '\uff1f')

    /** A page's title without its site's name at the end, which stands beside it anyway. */
    fun title(raw: String, url: String): String {
        var title = HtmlPage.tidy(HtmlPage.entities(raw).replace(PICTURES, " "))
        val host = runCatching { URI(url).host }.getOrNull().orEmpty().lowercase().filter(Char::isLetterOrDigit)
        while (true) {
            val cut = SEPARATOR.findAll(title).lastOrNull() ?: return title
            val tail = words(title.substring(cut.range.last + 1))
            val site = tail.size in 1..4 && (tail.joinToString("") in host || tail.any { it.length > 2 && it !in COMMON && it in host }) || tail.all { it in COMMON }
            val rest = title.substring(0, cut.range.first).trim()
            if (!site || rest.length < SHORTEST) return title
            title = rest
        }
    }

    private val SEPARATOR = Regex("\\s+[|\u2013\u2014\u00b7:-]\\s+")
    private val COMMON = setOf("com", "net", "org", "www", "the", "news", "sport", "sports")
    private const val SHORTEST = 8

    private fun words(text: String): List<String> = WORDS.findAll(text.lowercase()).map { it.value }.toList()
    private fun letters(text: String): String = words(text).joinToString(" ")
}
