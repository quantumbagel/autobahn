// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.web

import java.text.Normalizer
import java.time.LocalDate
import kotlin.math.abs

/**
 * What a text says of the score between two sides, found by code. Only such a score is ever shown as one.
 *
 * It knows the plain ways to write a score and reads nothing between the lines. "The Reds did it again, 3-1" names one side and
 * counts for nothing. Which side has which number has to follow from the words: numbers behind the names, a dash between the names in the order of the
 * score, or a verb. In "Browns lost to Steelers 24-17" the higher number is the winner's, whoever is named first. What somebody
 * predicts, and how it stood in between, is no score.
 *
 * @param text its first line is the title.
 * @param written when it is from, for "Dec. 24" without a year.
 */
class ScoreText(text: String, private val written: LocalDate? = null) {
    enum class State { FINAL, LIVE }

    /** The points of the first and the second side. [state] is null where the text doesn't say. */
    data class Score(val first: Int, val second: Int, val state: State?) {
        fun isNumbers(other: Score) = first == other.first && second == other.second
    }

    /** A [score] in a text. [moment]: how far the game was, in the text's words. [day]: the day the text gives for it. */
    class Found(val score: Score, val moment: String?, val day: LocalDate?)

    private val t = plain(text).replace(RECORD, " ")
    private val title = t.lineSequence().first()
    private val heading = WebTimes.day(title, null)
    private val predicts = PREDICTED.containsMatchIn(title)

    private val places = HashMap<String, List<Int>>()

    /** Where [name] stands in it as whole words, the first [MOST_PLACES] times. */
    private fun places(name: String): List<Int> = places.getOrPut(name) {
        val n = plain(name).trim()
        if (n.isEmpty()) emptyList() else generateSequence(t.indexOf(n)) { at -> t.indexOf(n, at + 1) }.takeWhile { it >= 0 }
            .filter { at -> t.getOrNull(at - 1)?.isLetterOrDigit() != true && t.getOrNull(at + n.length)?.isLetterOrDigit() != true }.take(MOST_PLACES).toList()
    }

    /** Whether [name] stands in it. */
    fun has(name: String): Boolean = places(name).isNotEmpty()

    /** Whether both stand so close together that a score of them could be there. Much quicker than [find]. */
    fun near(first: String, second: String): Boolean = places(second).let { all -> places(first).any { a -> all.any { b -> abs(a - b) in 1..WIDEST } } }

    /** Every score of [first] against [second] in it. */
    fun find(first: String, second: String): List<Found> {
        val marked = if (predicts) null else marked(first, second)
        return if (marked == null) emptyList() else read(marked, WAYS) +
                read(marked, BACK).map { Found(Score(it.score.second, it.score.first, it.score.state), it.moment, it.day) }
    }

    /**
     * The text with one sign in place of each name. So the patterns are the same for all names, and no word between two of them can be a
     * name itself. Null if one isn't there.
     */
    private fun marked(first: String, second: String): String? {
        val (a, b) = plain(first).trim() to plain(second).trim()
        if (a == b || places(first).isEmpty() || places(second).isEmpty()) return null
        val out = StringBuilder()
        var at = 0
        // Of "United" and "Manchester United" the longer one is meant where it stands.
        for ((from, name) in (places(first).map { it to a } + places(second).map { it to b }).sortedWith(compareBy({ it.first }, { -it.second.length }))) {
            if (from < at) continue
            out.append(t, at, from).append(if (name == a) A else B)
            at = from + name.length
        }
        return out.append(t, at, t.length).toString()
    }

    private fun read(s: String, ways: List<Way>): List<Found> = ways.flatMap { way ->
        way.pattern.findAll(s).mapNotNull { m ->
            val said = sentence(s, m.range)
            val points = way.points(m.groupValues[1].toInt(), m.groupValues[2].toInt())
            if (points == null || PREDICTED.containsMatchIn(said) || if (way.apart) goesOn(s, m) else isClock(s, m)) return@mapNotNull null
            val (state, moment) = state(s, m.range, way.verb, said)
            Found(Score(points.first, points.second, state), moment, WebTimes.day(said, written) ?: heading)
        }
    }

    /** One way to write a score. [apart]: each number behind its name. [points] are those of the first and the second side, or null if nobody can tell. */
    private class Way(pattern: String, val verb: State?, val apart: Boolean = false, val points: (Int, Int) -> Pair<Int, Int>?) {
        val pattern = Regex(pattern)
    }

    /** "19:30" is when they start. */
    private fun isClock(s: String, m: MatchResult): Boolean {
        val (x, y) = m.groups[1]!! to m.groups[2]!!
        return s.substring(x.range.last + 1, y.range.first).trim() == ":" && y.value.length == 2 && x.value.toInt() <= 24 && y.value.toInt() < 60
    }

    /** In "Ravens 30 Browns 24 Steelers 17" nobody can tell who played whom. */
    private fun goesOn(s: String, m: MatchResult): Boolean {
        val before = s.substring((m.range.first - AROUND).coerceAtLeast(0), m.range.first)
        val chain = CHAIN.find(if ('\n' in m.value) before else before.substringAfterLast('\n')) ?: return false
        return chain.groupValues[1] !in COUNTED
    }

    private fun sentence(s: String, at: IntRange): String {
        val from = END.findAll(s.substring((at.first - LONGEST).coerceAtLeast(0), at.first)).lastOrNull()?.let { (at.first - LONGEST).coerceAtLeast(0) + it.range.last + 1 }
        val to = END.find(s, at.last + 1)?.range?.first
        return s.substring(from ?: (at.first - LONGEST).coerceAtLeast(0), (to ?: s.length).coerceAtMost(at.last + 1 + LONGEST).coerceAtMost(s.length))
    }

    /** What the words around the score say, together with the [verb] it was said with. No state when that doesn't fit together. */
    private fun state(s: String, at: IntRange, verb: State?, said: String): Pair<State?, String?> {
        val around = s.substring((at.first - AROUND).coerceAtLeast(0), (at.last + 1 + AROUND).coerceAtMost(s.length))
        // "Live" also stands on pages about games that are over. A verb such as "beat" says more.
        val live = verb == State.LIVE || (if (verb == State.FINAL) MIDDLE else GOING_ON).containsMatchIn(around)
        val over = verb == State.FINAL || OVER.containsMatchIn(around)
        // Who scored in which part is told of a game that is over, too.
        val part = PART.find(said)?.value?.takeIf { "scor" !in said } ?: MOMENT.find(around)?.value ?: PART.find(around)?.value?.takeIf { live }
        return when {
            live && over -> null to null
            over -> State.FINAL to null
            live || part != null -> State.LIVE to part
            // "Full-time results" over a list says it of each.
            HEADING.containsMatchIn(title) && !GOING_ON.containsMatchIn(title) -> State.FINAL to null
            else -> null to null
        }
    }

    private companion object {
        /** They stand for the names. [plain] takes them out of every text, or a page could write a score for anybody. */
        private const val A = '\ue000'
        private const val B = '\ue001'
        private val WAYS = ways(A, B)
        private val BACK = ways(B, A)

        private fun ways(a: Char, b: Char): List<Way> = buildList {
            val inOrder = { x: Int, y: Int -> x to y }
            val higher = { x: Int, y: Int -> if (x == y) null else maxOf(x, y) to minOf(x, y) }
            val lower = { x: Int, y: Int -> if (x == y) null else minOf(x, y) to maxOf(x, y) }
            add(Way("$a$NEAR$N$NEXT$b$NEAR$N", null, apart = true, inOrder))
            add(Way("$a *- *$b$NEAR$PAIR", null, points = inOrder))
            add(Way("$a *(?:-|vs?\\.?|x|gegen|contre|contra) *$b${NEAR}$N *: *$N", null, points = inOrder))
            // Some put the winner's points first here, and then nobody can tell. With the lower ones first they didn't.
            add(Way("$a vs?\\.? $b *[:|]? *$PAIR", null) { x, y -> if (x > y) null else x to y })
            // Behind the second one no other pair: "Browns 10-6 Steelers 9-7" is how their seasons went.
            add(Way("$a[ ,:]{1,3}$PAIR[ ,:]{1,3}(?:$CITY)?$b(?!$NEAR\\d{1,3} ?[-:] ?\\d)", null, points = inOrder))
            for ((verbs, state, order) in listOf(
                Triple(WON, State.FINAL, higher), Triple(LOST, State.FINAL, lower), Triple(LEADS, State.LIVE, higher), Triple(TRAILS, State.LIVE, lower),
            )) {
                add(Way("$a (?:[\\p{L}]+ )?(?:$verbs) (?:$BETWEEN)?$b$FAR$PAIR", state, points = order))
                add(Way("$a (?:[\\p{L}]+ )?(?:$verbs) $PAIR (?:$BETWEEN)?$b", state, points = order))
                add(Way("(?:against|to|with|over) (?:the )?(?:$CITY)?$b,? (?:the )?(?:$CITY)?$a (?:$verbs) $PAIR", state, points = order))
            }
            add(Way("$a (?:past|over) (?:$BETWEEN)?$b$FAR$PAIR", State.FINAL, points = higher))
            add(Way("$a$FAR (?:falling|losing) (?:$BETWEEN)?$b$FAR$PAIR", State.FINAL, points = lower))
            add(Way("$a$FAR$PAIR (?:win|victory) (?:over|against) (?:the )?(?:$CITY)?$b", State.FINAL, points = higher))
            add(Way("$a$FAR$PAIR (?:loss|defeat) (?:to|against|by) (?:the )?(?:$CITY)?$b", State.FINAL, points = lower))
        }

        /** Lower case, without accents, and with one kind of dash, quote and space. Lines stay. */
        private fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+|[$A$B]"), "").lowercase()
            .replace(Regex("[\\u2010-\\u2015\\u2212]"), "-").replace(Regex("[\\u2018\\u2019\\u02bc]"), "'").replace(Regex("[ \\t\\u00a0\\u2009\\u202f]+"), " ")

        /** A season's wins and losses behind a name. */
        private val RECORD = Regex(" ?\\(\\d{1,3}-\\d{1,3}(-\\d{1,3})?\\)")

        /** How it stood in between, or how often they won, not how it ended. */
        private const val BETWEEN_TIMES = "(?! ?(?:half|lead|run|record|deficit|advantage|start|streak|series|spread|on aggregate|in (?:the )?series|in games|at (?:the )?half|after ))"

        /** A number by itself: no part of a date, a time, a decimal or "3rd". */
        private const val N = "(?<![\\d.,:/-])(\\d{1,3})(?![\\d\\p{L}%/]|[.,:-]\\d)"
        private const val PAIR = "(?<![\\d.,:/-])(\\d{1,3}) ?[-:] ?(\\d{1,3})(?![\\d\\p{L}%/]|[.,:-]\\d)$BETWEEN_TIMES"
        private const val NEAR = "[^\\d\\n.]{0,12}"

        /** From one side's points to the other's name, which can have its city before it. */
        private const val NEXT = "[\\s,|*-]{1,6}(?:\\p{L}[\\p{L}.'&]*\\s+){0,3}"
        /** A word before a name, as in "the visiting Otters", but none that begins something else. */
        private const val CITY =
            "(?!(?:and|as|while|before|after|but|when|past|over|against|to|at|with|for|in|on|by|from|win|victory|loss|defeat|und|et|y|e|en) )[\\p{L}.'-]+ "
        private const val BETWEEN = "(?:away (?:at|to|against)|the|against|over|to|by|at) (?:the )?(?:$CITY){0,2}|(?:$CITY){1,2}"
        private const val AROUND = 60
        private const val MOST_PLACES = 40
        private const val WIDEST = 160
        private const val LONGEST = 200

        private const val WON = "beat|beats|beating|defeat|defeats|defeated|edge|edges|edged|tops|topped|downs|downed|rout|routs|routed|win|wins|won|def\\.?|" +
                "schlug|schlagt|besiegte|besiegt|gewinnt|gewann|bat|a battu|vence|vencio|derroto|batte|ha battuto|venceu|verslaat|versloeg"
        private const val LOST = "lose|loses|lost|fall|falls|fell|verliert|verlor|perd|a perdu|pierde|perdio|perde|ha perso|perdeu|verliest|verloor"
        private const val LEADS = "lead|leads|leading|are ahead of|is ahead of|fuhrt|fuhren|mene|menent"
        private const val TRAILS = "trail|trails|trailing|are behind|is behind"

        /** Up to the score, but not past another game's verb. */
        private const val FAR = "(?:(?!(?<!\\p{L})(?:$WON|$LOST|$LEADS|$TRAILS|past|over|against)(?!\\p{L}))[^\\d\\n.;]){0,40}"
        private val CHAIN = Regex("([\\p{L}$A$B]+) \\d{1,3},?\\s+$")
        private val COUNTED = (
            "week round day game matchday january february march april may june july august september october november december jan feb mar apr jun jul " +
                "aug sep sept oct nov dec woche spieltag runde journee jornada giornata speelronde"
            ).split(' ').toSet()

        /** The end of a sentence, but not the full stop of "Dec. 24" or "vs. Ravens". */
        private val END = Regex("(?<!(?:^|[^\\p{L}])(?:jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec|vs|def|st|no))[.!?][\"')]*\\s|\\n")

        private fun words(all: String) = Regex("(?<![\\p{L}\\p{N}])(?:$all)(?![\\p{L}\\p{N}])")
        private val PREDICTED = words(
            "predict(s|ed|ion|ions)?|projected|projections?|forecast|odds|betting|simulat(ed|ion)|(would|could|will) (win|beat|lose)|tipp|prognose|pronostic(o|s)?|palpite",
        )
        private val OVER = words(
            "(?<!the |cup |semi-|semi |quarter-|grand |league |playoff )final(?! four| round| week| game| match| stage)|full[ -]time|ft|f/ot|ended|finished|aet|after extra time|" +
                    "endstand|abpfiff|beendet|score final|termine|finalizado|terminado|risultato finale|encerrado|eindstand|afgelopen",
        )
        private val HEADING = words("final scores?|full[ -]time|results?|ergebnisse|resultats?|resultados?|risultati|uitslagen")
        private const val STILL = "half[ -]?time|\\d{1,2}:\\d\\d (?:to play|to go|left|remaining)|halbzeit|mi-temps|descanso|intervallo|intervalo|rust"
        private val MOMENT = words("half[ -]?time|\\d{1,3}'|halbzeit|mi-temps|descanso|intervallo|intervalo|rust")
        private val GOING_ON = words(
            "live|ht|in progress|so far|under way|underway|still playing|\\d{1,3}'|" + STILL,
        )
        private val MIDDLE = words("in progress|so far|under way|underway|still playing|$STILL")
        private val PART = words("(\\d{1,2}(st|nd|rd|th)|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth) (quarter|period|inning|half)")
    }
}
