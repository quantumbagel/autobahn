// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.gate.Provenance
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.web.ScoreText
import dev.quantumbagel.autobahn.assistant.web.Snippets
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * The card for an answer that came from web pages. The model does nothing for it, since a step that only fills a card is one it leaves out.
 *
 * Its reply says which score it means ("fell to the Otters 23-20"), and code finds that score in the pages. Without one, the card has
 * the page the answer is from, or the two or three pages. The list of all that was found is only for whoever asked for it or has to choose.
 */
internal class WebAnswers(private val sources: WebSources, private val opener: PageOpener?) {
    fun view(question: String, reply: String, results: List<ToolResult>, selection: SelectionView, nowMs: Long): AnswerView? {
        val web = results.filter { it.tool == SEARCH || it.tool == READ }
        if (web.any { it.facts[LIST] == JsonPrimitive(true) } || reply.trimEnd().lastOrNull() in ASKS) return null
        // A turn about something else, which an earlier page has nothing to do with.
        if (web.isEmpty() && results.isNotEmpty()) return null
        val mine = web.map { it.resultId }.toSet()
        val pages = (web.asReversed().flatMap { it.items } + selection.recentSets.asReversed().flatMap { it.items })
            .filter { it.kind == WEB_PAGE }.distinctBy { it.id }.take(MOST_PAGES).map { sources.of(it, nowMs) }
        if (pages.isEmpty()) return null
        scores(question, reply, pages, nowMs)?.let { return AnswerView(listOf(it), mine) }
        // Somebody who had one page read sees that page.
        val read = web.filter { it.tool == READ && it.status == ResultStatus.OK }
        read.singleOrNull()?.let { return AnswerView(emptyList(), mine - it.resultId) }
        val used = if (web.isEmpty() || !NOTHING.containsMatchIn(reply.substringBefore(". "))) used(question, reply, pages, web.isNotEmpty()) else emptyList()
        if (web.isEmpty() && used.isEmpty()) return null
        return AnswerView(listOfNotNull(used.singleOrNull()?.let { article(it, reply) } ?: used.takeIf { it.isNotEmpty() }?.let { few(it, nowMs) }), mine)
    }

    private fun article(page: WebSource, reply: String): Card {
        val words = Snippets.glance(page.words, reply, MOST_LEAD)
        return Card(
            page.title, if (words == null) Card.Rows(listOf(Row("Read this page", action = read(page.id)))) else Card.Text(words), source = page.site,
            asOfMs = page.published, note = "The page gives no date.".takeIf { page.published == null }, // Where it can only be read, the row does that already.
            action = if (words == null) opener.button(page.id, instead = null) else opener.button(page.id), about = "web:${page.id}",
        )
    }

    private fun few(pages: List<WebSource>, nowMs: Long) =
        Card("Sources", Card.Rows(pages.map { Row(it.title, dated(it.site, it.published, nowMs), it.id, action = read(it.id)) }))

    // ------------------------------------------------------------------ which pages

    /**
     * The pages that the reply has its words from: the one that has most of them, and up to two more that add something. Without a search in
     * this turn ([searched]) the reply can be about anything, so it takes more to say that it is from a page of an earlier one.
     */
    private fun used(question: String, reply: String, pages: List<WebSource>, searched: Boolean): List<WebSource> {
        val said = marks(reply) - marks(question)
        val left = said.toMutableSet()
        val theirs = pages.associateWith { page ->
            // "According to the Harbor Post" is as good as five words.
            val named = page.site.split('.').any { it.length > 3 && it in said }
            marks(page.text).intersect(said) to if (named) NAMED else 0
        }
        val used = ArrayList<WebSource>()
        while (used.size < MOST_USED) {
            val need = if (used.isNotEmpty()) MORE else if (searched) minOf(ENOUGH, said.size).coerceAtLeast(1) else ENOUGH_LATER
            fun adds(page: WebSource) = theirs.getValue(page).let { (words, named) -> words.count { it in left } + named - if (page.site in POSTS) 1 else 0 }
            val next = pages.filter { it !in used }.maxByOrNull(::adds)?.takeIf { adds(it) >= need } ?: break
            used += next
            left -= theirs.getValue(next).first
        }
        return used
    }

    /** The words that tell texts apart. Where no spaces are between them, any two signs in a row are one. */
    private fun marks(text: String): Set<String> {
        val signs = text.windowed(2).filter { two -> two.all { Character.isIdeographic(it.code) || it.code in KANA } }
        return (Provenance.telling(text).filter { (it.length > if (it.any(Char::isDigit)) 1 else 3) && it.none { c -> Character.isIdeographic(c.code) } } + signs).toSet()
    }

    // ------------------------------------------------------------------ scores

    private class Hit(val page: WebSource, val found: ScoreText.Found) {
        val written: LocalDate? = page.asOf?.let(::day)

        /** The day of the game as far as it can be told: the one the page names, else the page's own. */
        val day: LocalDate? = found.day ?: written
    }

    /** [at]: where the reply tells it. */
    private class Proven(val a: String, val b: String, val hit: Hit, val at: Int)

    /** The scores that the reply names and a page has. */
    private fun scores(question: String, reply: String, pages: List<WebSource>, nowMs: Long): Card? {
        val numbers = numbers(reply)
        if (numbers.isEmpty()) return null
        val texts = pages.map { it to ScoreText(it.text, it.asOf?.let(::day)) }
        val known = names(question, reply).map { name -> name to texts.filter { it.second.has(name.words) } }.filter { it.second.isNotEmpty() }
        // "Cleveland" alone only where no page has "Cleveland Browns" or "Browns".
        val names = known.filter { (name, _) -> name.part < 2 || known.none { it.first.at == name.at && it.first.part < 2 } }.take(MOST_NAMES)
        val own = ScoreText(reply)
        var work = MOST_WORK
        val proven = ArrayList<Proven>()
        // One that isn't shown for a reason isn't shown under another name either.
        val settled = HashSet<Set<Int>>()
        // Two sides are named close to each other, so those pairs come first.
        val pairs = names.flatMapIndexed { i, x -> names.drop(i + 1).map { x to it } }.sortedBy { (x, y) -> x.first.apart(y.first) }
        for ((x, y) in pairs) {
            val (a, b) = x.first.words to y.first.words
            // City and team of one name are no two sides.
            if (x.first.at != null && x.first.at == y.first.at || proven.any { it.covers(a, b) }) continue
            val both = x.second.filter { it in y.second && it.second.near(a, b) }
            if (both.isEmpty()) continue
            work -= both.size
            // Every score has two numbers, so with this many there is none left.
            if (work < 0 || proven.size * 2 >= NUMBER.findAll(reply).count()) break
            // Somebody's post is no source where a site has it, too.
            val hits = both.flatMap { (page, text) -> text.find(a, b).map { Hit(page, it) } }.sortedBy { it.page.site in POSTS }
            val named = hits.filter { h -> h.found.score.run { (first to second) in numbers && setOf(first, second) !in settled } }
            // "Harbor City" and "Gulls" with the same numbers against the same side are one game.
            if (named.isEmpty() || proven.any { p -> named.first().found.score.run { p.isAlso(a, b, setOf(first, second)) } }) continue
            val best = named.firstOrNull { it.found.score.state == ScoreText.State.FINAL } ?: named.maxBy { it.page.asOf ?: 0L }
            val claimed = own.find(a, b)
            val fits = claimed.isEmpty() || claimed.any { it.score.isNumbers(best.found.score) }
            if (fits && hits.none { differs(it, best, named) } && isFresh(best, nowMs)) proven += Proven(a, b, best, minOf(x.first.at ?: 0, y.first.at ?: 0))
            else settled += best.found.score.run { setOf(first, second) }
        }
        return when (proven.size) {
            0 -> null
            1 -> card(proven.single(), question)
            else -> Card(
                "Scores", Card.Rows(proven.sortedBy { it.at }.take(MOST_SCORES).map { p ->
                    val (one, two) = p.sides(question)
                    Row("${one.first} ${one.second}, ${two.first} ${two.second}", "${state(p.hit)} \u00b7 ${dated(p.hit.page.site, p.hit.page.asOf, nowMs)}", action = read(p.hit.page.id))
                }),
            )
        }
    }

    private fun card(p: Proven, question: String): Card {
        val page = p.hit.page
        val (one, two) = p.sides(question)
        val over = p.hit.found.score.state == ScoreText.State.FINAL
        // A page can be new and its game old.
        val other = p.hit.found.day?.takeIf { day -> p.hit.written?.let { ChronoUnit.DAYS.between(day, it) in -1..1 } != true }
        return Card(
            "Score",
            Card.Facts(
                listOf(Fact("${one.second}", one.first), Fact("${two.second}", two.first)),
                listOfNotNull(Fact(state(p.hit), "State of the game"), other?.let { Fact(it.format(DAY), "Date") }),
            ),
            source = page.site, asOfMs = page.asOf,
            note = if (page.asOf == null) "The page gives no date." else "It may have changed since.".takeIf { !over },
            action = opener.button(page.id), about = "score:" + listOf(p.a, p.b).map { it.lowercase() }.sorted().joinToString(":"),
        )
    }

    private fun state(hit: Hit): String = when (hit.found.score.state) {
        ScoreText.State.FINAL -> "Final"
        ScoreText.State.LIVE -> listOfNotNull("Going on", hit.found.moment).joinToString(", ")
        null -> "State not given"
    }

    /** Both sides as the page writes them. The one that was asked about comes first, else the one with more points. */
    private fun Proven.sides(question: String): List<Pair<String, Int>> {
        val score = hit.found.score
        val sides = listOf(written(a, hit.page.text) to score.first, written(b, hit.page.text) to score.second)
        val asked = sides.filter { (name, _) -> PersonWords.of(question).any { it in PersonWords.of(name) } }
        return if (asked.size == 1) asked + (sides - asked.toSet()) else sides.sortedByDescending { it.second }
    }

    /** "browns" as "Browns", where the page has it so. */
    private fun written(name: String, page: String): String {
        val all = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(name)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).findAll(page).map { it.value }.toList()
        return all.firstOrNull { it.first().isUpperCase() && it.any(Char::isLowerCase) } ?: all.firstOrNull() ?: name
    }

    private fun Proven.covers(x: String, y: String): Boolean {
        fun same(p: String, q: String) = PersonWords.of(p).any { it in PersonWords.of(q) }
        return same(a, x) && same(b, y) || same(a, y) && same(b, x)
    }

    private fun Proven.isAlso(x: String, y: String, points: Set<Int>): Boolean =
        points == hit.found.score.run { setOf(first, second) } && listOf(a, b).any { p -> listOf(x, y).any { q -> PersonWords.of(p).any { it in PersonWords.of(q) } } }

    /** Whether [other] has another score for the same game as [best], as far as days, states and points tell. [named]: the hits that agree with it. */
    private fun differs(other: Hit, best: Hit, named: List<Hit>): Boolean {
        val (theirs, ours) = other.found.score to best.found.score
        if (theirs.isNumbers(ours)) return false
        val over = ours.state == ScoreText.State.FINAL
        // A page that has the result, too, has the way there with it. Points are only ever added.
        val onTheWay = theirs.state != ScoreText.State.FINAL && theirs.first <= ours.first && theirs.second <= ours.second
        if (over && theirs.state != ScoreText.State.FINAL && named.any { it.page.id == other.page.id && it.found.score.state == ScoreText.State.FINAL }) return false
        val apart = ChronoUnit.DAYS.between(other.day ?: return !onTheWay, best.day ?: return !onTheWay)
        // Pages are often dated by the day only, and a game at night ends on the next one somewhere. So it takes two days to tell games
        // apart, unless both pages name the day. A newer page may have a newer result, unless the day of this one is known.
        return !onTheWay && when {
            best.found.day == null -> apart <= 1
            other.found.day == null -> apart in -1..1
            else -> apart == 0L
        }
    }

    /** A game that goes on is worth showing only with its time, and not when it must be over by now. */
    private fun isFresh(hit: Hit, nowMs: Long): Boolean =
        hit.found.score.state != ScoreText.State.LIVE || hit.page.asOf?.let { nowMs - it <= LONGEST_GAME_MS } == true

    /** Numbers of up to three digits that stand close together in [reply], in both orders. */
    private fun numbers(reply: String): Set<Pair<Int, Int>> {
        val all = NUMBER.findAll(reply).toList()
        return all.flatMapIndexed { i, x ->
            all.drop(i + 1).takeWhile { it.range.first - x.range.last <= CLOSE }.flatMap { y -> listOf(x.value.toInt() to y.value.toInt(), y.value.toInt() to x.value.toInt()) }
        }.toSet()
    }

    /** What can be the name of a side. [at]: where the reply has it; null: only the question does. [part]: it is less than the whole name there. */
    private class Name(val words: String, val at: Int?, val part: Int = 0, val asked: Boolean = false) {
        fun apart(other: Name): Int = part + other.part - (if (asked || other.asked) ASKED else 0) + if (at == null || other.at == null) UNKNOWN else abs(at - other.at)
    }

    /**
     * The names in [reply], and any word of the [question], which may have been spoken and so have no capitals. Of "Cleveland Browns" also each word by
     * itself, the last one first.
     */
    private fun names(question: String, reply: String): List<Name> {
        val said = NAME.findAll(reply).flatMap { m ->
            val words = m.value.removeSuffix("'s").removeSuffix("\u2019s").trimEnd('.', '\'', '\u2019').split(' ')
            if (words.size == 1) listOf(Name(words[0], m.range.first))
            else listOf(Name(words.joinToString(" "), m.range.first), Name(words.last(), m.range.first, 1)) + words.dropLast(1).map { Name(it, m.range.first, 2) }
        }
        val theirs = Provenance.telling(question)
        // What was asked about is a side more surely than anything else that is named near the score.
        return (said.map { n -> Name(n.words, n.at, n.part, asked = PersonWords.of(n.words).any { it in theirs }) } + theirs.map { Name(it, null) })
            .filter { it.words.count(Char::isLetter) > 2 && PersonWords.of(it.words).none { w -> w in NO_NAMES } }.distinctBy { it.words.lowercase() }.toList()
    }

    companion object {
        const val SEARCH = "web_search"
        const val READ = "web_read"

        /** The fact by which a search says that the person wanted the list itself. */
        const val LIST = "list"
        private const val MOST_PAGES = 16
        private const val MOST_USED = 3
        private const val ENOUGH = 3
        private const val ENOUGH_LATER = 5
        private const val MORE = 3
        private const val NAMED = 5
        private const val MOST_LEAD = 220
        private val KANA = 0x3040..0x30ff
        private const val MOST_NAMES = 30

        /** Texts looked through for a pair of names. It is the bound for a reply full of names. */
        private const val MOST_WORK = 100
        private const val UNKNOWN = 60
        private const val ASKED = 150
        private const val MOST_SCORES = 8
        private const val CLOSE = 60
        private const val LONGEST_GAME_MS = 5 * 3_600_000L
        private val POSTS = setOf("facebook.com", "instagram.com", "youtube.com", "tiktok.com", "x.com", "twitter.com", "reddit.com", "threads.net")
        private val ASKS = setOf('?', '\uff1f', '\u061f', ';')
        private val DAY = DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH)
        private val NUMBER = Regex("(?<![\\d.,/])\\d{1,3}(?![\\d%/]|[.,]\\d)")
        /** One word of a name. A full stop is part of it only in "St. Louis" and "F.C.": otherwise the sentence ends there. */
        private const val WORD = "(?:(?:St|Mt|Ft)\\.|\\p{Lu}[\\p{L}\\p{N}'\u2019&-]*(?:\\.\\p{L}+)*)"
        private val NAME = Regex("(?:$WORD|\\d{2}ers\\b)(?: (?:&|$WORD|0\\d(?!\\d)))*")

        /** It says first that it found nothing. */
        private val NOTHING = Regex(
            "(could ?n.t|could not|can.t|cannot|did ?n.t|did not|unable to|wasn.t able to) (\\w+ ){0,2}?find|(nichts|keine?n?) (\\w+ ){0,4}?(finden|gefunden)|" +
                    "nicht (\\w+ )?(finden|gefunden)|(pas|rien) (\\w+ )?trouv|no (he |pude |se )?encontr|non (ho |sono )?(\\w+ )?trova|n[a\u00e3]o (\\w+ )?encontr|(niet|geen|niets) (\\w+ ){0,3}?(gevonden|vinden)",
            RegexOption.IGNORE_CASE,
        )
        private val NO_NAMES = (
            "premier series league cup championship championships tournament playoff playoffs bowl division conference liga bundesliga serie ligue association baseball football " +
                "basketball hockey soccer major national american game games final finals score scores result results week win wins won lost loss last next match team teams quarter overtime season play played playing the they their " +
                "did does was were how what who and with but yes monday tuesday wednesday thursday friday saturday sunday january february march april may june july august " +
                "september october november december today yesterday tonight night afternoon evening half time period points"
            ).split(' ').toSet()

        private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
    }
}
