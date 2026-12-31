// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.ways

import dev.quantumbagel.autobahn.assistant.tools.AppStep
import dev.quantumbagel.autobahn.assistant.tools.InAppWords
import dev.quantumbagel.autobahn.assistant.tools.NameWords
import dev.quantumbagel.autobahn.assistant.tools.SpokenAddress
import java.text.Normalizer

/**
 * What a sentence that led somewhere looks like without what was said in it: "play {1} season {#2} episode {#3} in {app}".
 *
 * **Only words from the lists here are ever kept.** Whatever else the person said has to be a gap that a step fills again, and whatever else a step
 * says has to come from a gap. If a word is left over, there is no pattern and nothing is learned. So no name, title or address can get into one,
 * whatever a model wrote.
 */
internal object WayWords {
    const val APP = "{app}"

    /** A sentence is a request, not a story. */
    private const val MOST_WORDS = 40
    private val GAP = Regex("\\{(#?)(\\d)\\}")

    /** Words with one meaning here, in seven languages. "Watch X", "start X" and "play X" are the same way. */
    private val MEANS: Map<String, String> = mapOf(
        "play" to "play playing watch start listen spiel spiele spielen abspielen starte schau joue jouer lance lancer regarde pon reproduce mira riproduci metti guarda toca reproduz assiste speel speelt kijk",
        "open" to "open launch go switch offne starten geh ouvre ouvrir va abre abrir ve apri vai abra ga",
        "search" to "search find look suche such finde cherche chercher recherche busca buscar cerca procura procurar zoek",
        "show" to "show zeig zeige montre affiche muestra mostra toon",
        "season" to "season staffel saison temporada stagione seizoen",
        "episode" to "episode ep folge episodio aflevering",
        "in" to "in on inside using within auf bei dans sur en su nel em no na op",
        "of" to "of from von aus del della do da van",
    ).flatMap { (means, all) -> all.split(' ').map { it to means } }.toMap()

    /** They change nothing about what is meant, and nobody says them the same way twice. */
    private val ARTICLES = words("the a an der die das den dem le la les l el los las il lo gli os as um uma het een un une una")
    private val FILLERS = ARTICLES + words(
        "and then for to please can could would will you me i want id like just now up hey ok okay so lets let us also und dann bitte mir kannst du nach zu et puis moi peux tu y luego por favor e poi per",
    )

    private val FOR = words("for nach por per")
    private val DOES = setOf("play", "open", "search", "show")
    private val TO_ME = words("me mir moi")

    /** Names of what most apps have, for a step whose words the person didn't say: "tap Search". */
    private val EVERYWHERE = words(
        """search library home menu settings downloads queue play all resume shuffle season seasons episode episodes movies films series shows tv music songs albums artists playlists podcasts videos shorts live
        subscriptions history favorites favourites watchlist categories genres filter filters sort reviews details info description map directions layers traffic satellite reload tabs bookmarks address bar url box field
        the page tab back next more see show new recent popular trending top suche bibliothek mediathek start einstellungen filme serien musik recherche bibliotheque accueil biblioteca inicio cerca""",
    )

    /** Said of something that only the conversation or the app knows. Alone they are no title. */
    private val POINTING = ARTICLES + words(
        """it this that these those them one ones something anything someone some any first second third last next previous latest newest recent more again same other another else my your our his her their favorite favourite
        random new good best current song songs track episode season show movie film series video album playlist podcast music thing what where which who""",
    )
    private val KINDS = words("movie film show series song track album playlist podcast video app site website page")

    /** A second request, a condition or a "but": all of that is the model's. */
    private val ELSE = words("but without not dont if unless until instead after before while except aber ohne nicht wenn mais sans pas si pero sin ma senza mas sem maar zonder niet")
    private val VERBS = MEANS.filterValues { it == "play" || it == "open" || it == "search" || it == "show" }.keys +
            words("put close stop pause set turn navigate drive call text send tell read remind add delete remove make")

    private fun words(all: String) = all.trim().split(Regex("\\s+")).toSet()

    private class Word(val raw: String) {
        val plain: String = Normalizer.normalize(raw, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace(APOSTROPHES, "")
        val norm: String = NameWords.of(raw).joinToString("")
        val number: Boolean get() = norm.isNotEmpty() && norm.all(Char::isDigit)
        val means: String? = MEANS[plain]
    }

    private val MARKS = Regex("\\p{M}+")
    private val APOSTROPHES = Regex("['\u2019]")
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['\u2019.&-][\\p{L}\\p{M}\\p{N}]+)*")
    private val SHORT = Regex("\\bs(\\d{1,2})\\W{0,2}ep?(\\d{1,3})\\b", RegexOption.IGNORE_CASE)

    private fun read(text: String): List<Word> = WORD.findAll(SHORT.replace(text) { "season ${it.groupValues[1]} episode ${it.groupValues[2]}" }).map { Word(it.value) }.toList()

    private fun joined(text: String) = NameWords.of(text).joinToString("")

    /** Where [text] stands in [said], however it is divided into words: a recognizer hears "sky lark". */
    private fun span(said: List<Word>, text: String): IntRange? {
        val wanted = joined(text).ifEmpty { return null }
        for (from in said.indices) {
            var so = ""
            for (to in from until said.size) {
                so += said[to].norm
                if (so == wanted) return from..to
                if (so.length >= wanted.length) break
            }
        }
        return null
    }

    /** The number after [kind] ("season two") or before it ("second season"). */
    private fun numbered(said: List<Word>, kind: String, number: Int): IntRange? {
        val all = said.indices.filter { said[it].norm == number.toString() }
        return (all.firstOrNull { said.getOrNull(it - 1)?.means == kind } ?: all.firstOrNull { said.getOrNull(it + 1)?.means == kind })?.let { it..it }
    }

    // ---------------------------------------------------------------- learning

    /** A step or a goal in the making: its own words, and which of them are the person's. */
    private class Part(val text: String, val number: Boolean, val at: IntRange)

    /**
     * The pattern of [words], said about the app called [label], and [steps] and [then] as they follow from it. Null where anything in them is neither a
     * known word nor something the steps take from the person.
     */
    fun learn(words: String, label: String, steps: List<String>, then: String?): Learned? {
        val said = read(words)
        if (said.size > MOST_WORDS || !beginsAnywhere(steps)) return null
        val app = span(said, label) ?: return null
        val parts = ArrayList<Part>()
        /** [text] as a gap, or as it is where only known words are in it. */
        fun gap(text: String): String? {
            // "Search Reelhouse for ..." says what to do. It isn't the name of the button that does it.
            if (read(text).singleOrNull()?.means in DOES) return text
            span(said, text)?.takeIf { it.first > app.last || it.last < app.first }?.let { at ->
                if (parts.none { it.at == at }) parts += Part(text, false, at)
                return "<${at.first}>"
            }
            return text.takeIf { t -> read(t).let { w -> w.isNotEmpty() && w.all { it.plain in EVERYWHERE } } }
        }
        fun number(kind: String, n: Int): String? = numbered(said, kind, n)?.let { at ->
            if (parts.none { it.at == at }) parts += Part("$n", true, at)
            "<${at.first}>"
        }
        val made = steps.map { s -> step(AppStep.of(s), ::gap, ::number) ?: return null }
        val goal = then?.let { t -> if (made.singleOrNull()?.startsWith("play ") == true) "plays" else goal(t, ::gap) ?: return null }
        if (parts.sortedBy { it.at.first }.zipWithNext().any { (a, b) -> a.at.last >= b.at.first }) return null
        val names = parts.sortedBy { it.at.first }.withIndex().associate { (i, p) -> p.at.first to (if (p.number) "{#${i + 1}}" else "{${i + 1}}") }
        if (names.size > 9) return null
        val out = ArrayList<String>()
        var i = 0
        while (i < said.size) {
            val part = parts.firstOrNull { it.at.first == i }
            when {
                i == app.first -> { out += APP; i = app.last }
                part != null -> { out += names.getValue(i); i = part.at.last }
                said[i].plain in FILLERS && said[i].means == null -> Unit
                // "Start playing" is one thing to do.
                else -> said[i].means?.let { m -> if (out.lastOrNull() != m) out += m } ?: return null
            }
            i++
        }
        fun named(text: String) = names.entries.fold(text) { t, (at, name) -> t.replace("<$at>", name) }
        return Learned(out.joinToString(" "), made.map(::named), goal?.let(::named))
    }

    /**
     * Whether the first of [steps] is there wherever the app is. A result or an episode is only on the page that happened to be open, and what is called the
     * same on another page can be something else.
     */
    private fun beginsAnywhere(steps: List<String>): Boolean = when (val first = steps.firstOrNull()?.let(AppStep::of)) {
        is AppStep.Play, is AppStep.Type -> true
        is AppStep.Tap -> read(first.name.said).let { w -> w.isNotEmpty() && w.all { it.plain in EVERYWHERE } }
        else -> false
    }

    class Learned(val said: String, val steps: List<String>, val then: String?)

    private fun step(step: AppStep, gap: (String) -> String?, number: (String, Int) -> String?): String? = when (step) {
        is AppStep.Tap -> gap(step.name.said)?.let { "tap $it" }
        is AppStep.Type -> {
            val into = step.into?.said?.let { i -> if (step.into.isAddressBar) "address bar" else i.takeIf { t -> read(t).all { it.plain in EVERYWHERE } } ?: return null }
            // Text of the model's own making would be typed again, whatever is asked for.
            gap(step.text)?.takeIf { it.startsWith("<") }?.let { "type \"$it\"" + into?.let { i -> " into $i" }.orEmpty() }
        }
        is AppStep.Scroll -> if (step.to == null) if (step.down) "scroll down" else "scroll up" else gap(step.to.said)?.let { "scroll to $it" }
        is AppStep.Wait -> gap(step.name.said)?.let { "wait for $it" }
        is AppStep.Play -> gap(step.title)?.takeIf { it.startsWith("<") }?.let { title ->
            val season = step.season?.let { number("season", it) ?: return null }
            val episode = step.episode?.let { number("episode", it) ?: return null }
            "play $title" + season?.let { " season $it" }.orEmpty() + episode?.let { " episode $it" }.orEmpty()
        }
        is AppStep.Enter -> "enter"
        is AppStep.Back -> "back"
        // A place in a picture is that picture's, and waiting is for that day's network.
        is AppStep.Place, is AppStep.Pause, is AppStep.None -> null
        // Rare, and they change something.
        is AppStep.Hold, is AppStep.Set, is AppStep.Drag, is AppStep.Nth -> null
    }

    private val SHOWS = Regex("(?:it )?shows? (.+)", RegexOption.IGNORE_CASE)

    /** "Shows NASA's website" is a description, and can stay away. */
    private fun goal(then: String, gap: (String) -> String?): String? = when {
        Regex("(?:it )?(?:plays|is playing).*|.* (?:plays|is playing)", RegexOption.IGNORE_CASE).matches(then.trim()) -> "plays"
        else -> SHOWS.matchEntire(then.trim())?.let { m -> gap(m.groupValues[1])?.let { "shows $it" } } ?: ""
    }

    // ---------------------------------------------------------------- finding it again

    /** The ways to say "play it there" that a way which only plays is good for, whatever was said when it was learned. */
    private val PLAYS = listOf(
        "play {1} season {#2} episode {#3} in $APP", "open $APP play {1} season {#2} episode {#3}", "open $APP search {1} open season {#2} episode {#3}",
        "open $APP search {1} play season {#2} episode {#3}", "in $APP play {1} season {#2} episode {#3}", "play season {#2} episode {#3} of {1} in $APP",
        "open $APP play season {#2} episode {#3} of {1}", "play episode {#3} season {#2} of {1} in $APP", "play episode {#3} of season {#2} of {1} in $APP",
        "open $APP play episode {#3} of season {#2} of {1}",
    ).map { it to "play {1} season {#2} episode {#3}" } + listOf("play {1} in $APP", "open $APP play {1}", "in $APP play {1}", "open $APP search {1} play").map { it to "play {1}" }

    /** The steps of [way] for [words] about the app called [label]; null when they are another kind of request. */
    fun fill(way: Way, label: String, words: String): Pair<List<String>, String?>? {
        val said = read(words)
        if (said.isEmpty() || said.size > MOST_WORDS || span(said, label) == null || said.any { it.plain in ELSE }) return null
        val forms = (if (way.plays) PLAYS.map { (s, step) -> s to listOf(step) } else emptyList()) + (way.said to way.steps)
        for ((pattern, steps) in forms) {
            val found = match(pattern.split(' '), 0, said, 0, joined(label), emptyMap()) ?: continue
            // "The Office" is a title, and "the library" is a button called Library.
            val gaps = found.mapValues { (name, value) -> if (steps.any { name in it && (it.startsWith("play ") || it.startsWith("type ")) }) value else bare(value) }
            if (gaps.any { (name, value) -> !fits(name, value, steps) }) continue
            val filled = steps.map { put(it, gaps) }
            if (beginsAnywhere(filled)) return filled to way.then?.let { put(it, gaps) }
        }
        return null
    }

    private fun bare(value: String) = value.split(' ').let { w -> w.dropWhile { Word(it).plain in ARTICLES }.ifEmpty { w } }.joinToString(" ")

    private fun put(text: String, gaps: Map<String, String>) = GAP.replace(text) { gaps[it.value] ?: it.value }

    private fun fits(name: String, value: String, steps: List<String>): Boolean {
        if (name.startsWith("{#")) return true
        val words = read(value)
        // "The last one" is nobody's title, "the movie Skylark" isn't called that, and "Skylark and open Maps" is two requests.
        if (words.all { it.plain in POINTING || it.plain in FILLERS }) return false
        if (words.first().plain in KINDS || words.size > 1 && words[0].plain in ARTICLES && words[1].plain in KINDS) return false
        if (words.zipWithNext().any { (a, b) -> a.plain in FILLERS && a.plain !in ARTICLES && b.plain in VERBS }) return false
        if (steps.any { name in it && it.endsWith("into address bar") } && SpokenAddress.of(value) == null) return false
        return steps.none { name in it && !it.startsWith("play ") && !it.startsWith("type ") } || InAppWords.danger(value) == null
    }

    /** [pattern] from [p] on against [said] from [at] on: the gaps it leaves, by name. Of several ways the one with the shortest gaps. */
    private fun match(pattern: List<String>, p: Int, said: List<Word>, at: Int, app: String, gaps: Map<String, String>): Map<String, String>? {
        if (p == pattern.size) return gaps.takeIf { (at until said.size).all { said[it].plain in FILLERS } }
        val part = pattern[p]
        val text = part.startsWith("{") && part != APP && !part.startsWith("{#")
        // What is skipped before it: an article can belong to a title, and so can a "for", but not in "search for".
        fun skips(w: Word) = w.plain in FILLERS && w.means == null && !(text && w.plain in ARTICLES)
        var i = at
        while (text && i < said.size - 1 && (said[i].plain in TO_ME || said[i].plain in FOR && pattern.take(p).lastOrNull { !it.startsWith("{") } == "search")) i++
        while (i <= said.size) {
            if (i < said.size) tryHere(pattern, p, part, text, said, i, app, gaps)?.let { return it }
            if (i >= said.size || !skips(said[i])) return null
            i++
        }
        return null
    }

    private fun tryHere(pattern: List<String>, p: Int, part: String, text: Boolean, said: List<Word>, i: Int, app: String, gaps: Map<String, String>): Map<String, String>? {
        when {
            part == APP -> {
                var so = ""
                for (to in i until said.size) {
                    so += said[to].norm
                    if (so == app) return match(pattern, p + 1, said, to + 1, app, gaps)
                    if (so.length >= app.length) return null
                }
                return null
            }
            part.startsWith("{#") -> return if (said[i].number) match(pattern, p + 1, said, i + 1, app, gaps + (part to said[i].norm)) else null
            text -> {
                for (to in i until said.size) {
                    val value = said.subList(i, to + 1).joinToString(" ") { it.raw }
                    match(pattern, p + 1, said, to + 1, app, gaps + (part to value))?.let { return it }
                }
                return null
            }
            said[i].means != part -> return null
        }
        var next = i + 1
        while (next < said.size && said[next].means == part && part != "in") next++
        return match(pattern, p + 1, said, next, app, gaps) ?: if (next > i + 1) match(pattern, p + 1, said, i + 1, app, gaps) else null
    }

    /** Whether nothing but known words and gaps is in [way]: asked again when it is read, so that a file can hold nothing else either. */
    fun clean(way: Way): Boolean {
        val known = MEANS.values.toSet()
        if (way.said.split(' ').none { it in DOES }) return false
        fun plain(text: String) = GAP.replace(text, " ").replace("\"", " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return way.steps.isNotEmpty() && plain(way.said.replace(APP, " ")).all { it in known } &&
                (way.steps + listOfNotNull(way.then)).all { s -> plain(s).all { it.lowercase() in EVERYWHERE || it.lowercase() in STEP_WORDS } }
    }

    private val STEP_WORDS = words("tap type into scroll to down up wait for play season episode enter back plays shows")
}
