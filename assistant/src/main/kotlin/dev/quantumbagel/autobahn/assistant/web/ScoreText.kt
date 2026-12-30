// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.web

import java.text.Normalizer

/**
 * What a text says of the score between two sides, found by code. A score a model names is shown only if it is one of these.
 *
 * It knows the plain ways to write a score and reads nothing between the lines. "The Reds did it again, 3-1" names one side and
 * counts for nothing. Which side has which number has to follow from the words: numbers behind the names, a dash between the names in the order of the
 * score, or a verb. In "Browns lost to Steelers 24-17" the higher number is the winner's, whoever is named first.
 */
object ScoreText {
    enum class State { FINAL, LIVE }

    /** The points of the first and the second side. [state] is null where the text doesn't say. */
    data class Score(val first: Int, val second: Int, val state: State?)

    /** Every score of [first] against [second] in [text], and what is said about it. */
    fun find(text: String, first: String, second: String): Set<Score> {
        val a = pattern(first) ?: return emptySet()
        val b = pattern(second) ?: return emptySet()
        if (a == b) return emptySet()
        val t = plain(text).replace(RECORD, " ")
        return (scan(t, a, b) + scan(t, b, a).map { Score(it.second, it.first, it.state) }).toSet()
    }

    private fun scan(t: String, a: String, b: String): List<Score> = buildList {
        fun each(pattern: String, state: State?, of: (Int, Int) -> Pair<Int, Int>?) = Regex(pattern).findAll(t).forEach { m ->
            val (x, y) = of(m.groupValues[1].toInt(), m.groupValues[2].toInt()) ?: return@forEach
            if (!isClock(t, m)) add(Score(x, y, state(t, m.range, state)))
        }
        val inOrder = { x: Int, y: Int -> x to y }
        val higher = { x: Int, y: Int -> if (x == y) null else maxOf(x, y) to minOf(x, y) }
        val lower = { x: Int, y: Int -> if (x == y) null else minOf(x, y) to maxOf(x, y) }
        Regex("$a$NEAR$N[^\\d;]{0,12}$b$NEAR$N").findAll(t).filterNot { goesOn(t, it) }.forEach { m ->
            add(Score(m.groupValues[1].toInt(), m.groupValues[2].toInt(), state(t, m.range, null)))
        }
        each("$a\\s*-\\s*$b$NEAR$PAIR", null, inOrder)
        each("$a\\s*(?:-|vs?\\.?|x|gegen|contre|contra)\\s*$b${NEAR}$N\\s*:\\s*$N", null, inOrder)
        // Behind the second one no other pair: "Browns 10-6 Steelers 9-7" is how their seasons went.
        each("$a[\\s,:]{1,3}$PAIR[\\s,:]{1,3}$b(?!$NEAR\\d{1,3} ?[-:] ?\\d)", null, inOrder)
        for ((verbs, state, order) in listOf(
            Triple(WON, State.FINAL, higher), Triple(LOST, State.FINAL, lower), Triple(LEADS, State.LIVE, higher), Triple(TRAILS, State.LIVE, lower),
        )) {
            each("$a$SPACE(?:[\\p{L}]+$SPACE)?(?:$verbs)$SPACE(?:$BETWEEN)?$b$FAR$PAIR", state, order)
            each("$a$SPACE(?:[\\p{L}]+$SPACE)?(?:$verbs)$SPACE$PAIR$SPACE(?:$BETWEEN)?$b", state, order)
        }
        each("$a$FAR$PAIR$SPACE(?:win|victory)$SPACE(?:over|against)$SPACE(?:the$SPACE)?$b", State.FINAL, higher)
        each("$a$FAR$PAIR$SPACE(?:loss|defeat)$SPACE(?:to|against|by)$SPACE(?:the$SPACE)?$b", State.FINAL, lower)
    }

    /** "19:30" is when they start. */
    private fun isClock(t: String, m: MatchResult): Boolean {
        val (x, y) = m.groups[1]!! to m.groups[2]!!
        return t.substring(x.range.last + 1, y.range.first).trim() == ":" && y.value.length == 2 && x.value.toInt() <= 24 && y.value.toInt() < 60
    }

    /** In "Ravens 30 Browns 24 Steelers 17" nobody can tell who played whom. */
    private fun goesOn(t: String, m: MatchResult): Boolean {
        val before = t.substring((m.range.first - AROUND).coerceAtLeast(0), m.range.first)
        val chain = CHAIN.find(if ('\n' in m.value) before else before.substringAfterLast('\n')) ?: return false
        return chain.groupValues[1] !in COUNTED
    }

    /** What the words around the score say, together with the [verb] it was said with. Null when that doesn't fit together. */
    private fun state(t: String, at: IntRange, verb: State?): State? {
        val around = t.substring((at.first - AROUND).coerceAtLeast(0), (at.last + 1 + AROUND).coerceAtMost(t.length))
        val live = verb == State.LIVE || GOING_ON.containsMatchIn(around)
        val over = verb == State.FINAL || OVER.containsMatchIn(around)
        return when {
            live && over -> null
            live -> State.LIVE
            over -> State.FINAL
            // A report of a game that is over names them too.
            PART.containsMatchIn(around) -> State.LIVE
            else -> null
        }
    }

    /** Whether [words] stand in [text] as they are. */
    fun says(text: String, words: String): Boolean {
        val w = plain(words).trim()
        return w.isNotEmpty() && Regex("(?<![\\p{L}\\p{N}])${quoted(w)}(?![\\p{L}\\p{N}])").containsMatchIn(plain(text))
    }

    private fun pattern(side: String): String? {
        val name = plain(side).trim()
        return if (name.count(Char::isLetter) < 2) null else "(?<![\\p{L}\\p{N}])${quoted(name)}(?![\\p{L}\\p{N}])"
    }

    private fun quoted(words: String) = words.split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }

    /** Lower case, without accents, and with one kind of dash, quote and space. Lines stay. */
    private fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        .replace(Regex("[\\u2010-\\u2015\\u2212]"), "-").replace(Regex("[\\u2018\\u2019\\u02bc]"), "'").replace(Regex("[ \\t\\u00a0\\u2009\\u202f]+"), " ")

    /** A season's wins and losses behind a name. */
    private val RECORD = Regex(" ?\\(\\d{1,3}-\\d{1,3}(-\\d{1,3})?\\)")

    /** A number by itself: no part of a date, a time, a decimal or "3rd". */
    private const val N = "(?<![\\d.,:/-])(\\d{1,3})(?![\\d\\p{L}%/]|[.,:-]\\d)"
    private const val PAIR = "(?<![\\d.,:/-])(\\d{1,3}) ?[-:] ?(\\d{1,3})(?![\\d\\p{L}%/]|[.,:-]\\d)"
    private const val NEAR = "[^\\d\\n.]{0,12}"
    private const val SPACE = "\\s+"
    private const val BETWEEN = "(?:the|against|over|to|by)\\s+(?:the\\s+)?(?:[\\p{L}]+\\s+)?|[\\p{L}]+\\s+"
    private const val AROUND = 60

    private const val WON = "beat|beats|defeat|defeats|defeated|edge|edges|edged|top|tops|topped|down|downs|downed|rout|routs|routed|win|wins|won|def\\.?|" +
            "schlug|schlagt|besiegte|besiegt|gewinnt|gewann|bat|a battu|vence|vencio|derroto|batte|ha battuto|venceu|verslaat|versloeg"
    private const val LOST = "lose|loses|lost|fall|falls|fell|verliert|verlor|perd|a perdu|pierde|perdio|perde|ha perso|perdeu|verliest|verloor"
    private const val LEADS = "lead|leads|leading|are ahead of|is ahead of|fuhrt|fuhren|mene|menent"
    private const val TRAILS = "trail|trails|trailing|are behind|is behind"

    /** Up to the score, but not past another game's verb. */
    private const val FAR = "(?:(?!(?<!\\p{L})(?:$WON|$LOST|$LEADS|$TRAILS)(?!\\p{L}))[^\\d\\n.;]){0,40}"
    private val CHAIN = Regex("(\\p{L}+) \\d{1,3},?\\s+$")
    private val COUNTED = (
        "week round day game matchday january february march april may june july august september october november december jan feb mar apr jun jul " +
            "aug sep sept oct nov dec woche spieltag runde journee jornada giornata speelronde"
        ).split(' ').toSet()

    private fun words(all: String) = Regex("(?<![\\p{L}\\p{N}])(?:$all)(?![\\p{L}\\p{N}])")
    private val OVER = words(
        "(?<!the |cup |semi-|semi |quarter-|grand |league |playoff )final(?! four| round| week| game| match| stage)|full[ -]time|ft|f/ot|ended|finished|aet|after extra time|endstand|abpfiff|beendet|termine|finalizado|terminado|risultato finale|encerrado|eindstand|afgelopen",
    )
    private val GOING_ON = words(
        "live|half[ -]?time|ht|lead|leads|leading|trail|trails|trailing|in progress|so far|under way|underway|still playing|\\d{1,3}'|" +
                "halbzeit|mi-temps|descanso|intervallo|intervalo|rust",
    )
    private val PART = words("(\\d{1,2}(st|nd|rd|th)|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth) (quarter|period|inning|half)")
}

/** Whether a summary keeps to the pages it is from, as far as code can tell: its numbers and what it puts in quotes. */
object SummaryText {
    /** The numbers and quotes of [summary] that aren't in [sources]. Numbers that are no news, such as today's date, are [known]. */
    fun unfounded(summary: String, sources: String, known: Set<String> = emptySet()): List<String> {
        val said = numbers(sources) + spelled(sources) + known
        val text = letters(sources)
        val quotes = QUOTE.findAll(summary).map { m -> m.groupValues.drop(1).first { it.isNotEmpty() } }.filter { letters(it).isNotEmpty() && letters(it) !in text }
        return (NUMBER.findAll(summary).map { it.value }.filter { bare(it) !in said } + quotes).distinct().toList()
    }

    private val NUMBER = Regex("\\d+(?:[.,:]\\d+)*")
    private val GROUPED = Regex("\\d{1,3}([.,])\\d{3}(\\1\\d{3})*")
    private val QUOTE = Regex("\u201c([^\u201c\u201d]{3,300})\u201d|\u201e([^\u201c\u201e\u201d]{3,300})[\u201c\u201d]|\"([^\"]{3,300})\"|\u00ab([^\u00ab\u00bb]{3,300})\u00bb")
    private val SMALL = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val WORD = Regex("[\\p{L}\\p{N}]+")

    private fun bare(number: String) = if (GROUPED.matches(number)) number.filter(Char::isDigit) else number.replace(',', '.').trimStart('0').ifEmpty { "0" }

    /** Each as it stands, and its parts: a date and a time are written in many ways. */
    private fun numbers(text: String): Set<String> = NUMBER.findAll(text).flatMap { m -> sequenceOf(bare(m.value)) + m.value.split('.', ',', ':').map(::bare) }.toSet()

    private fun spelled(text: String): Set<String> = WORD.findAll(text.lowercase()).mapNotNull { w -> SMALL.indexOf(w.value).takeIf { it >= 0 }?.toString() }.toSet()

    private fun letters(text: String): String = WORD.findAll(text.lowercase()).joinToString(" ") { it.value }
}
