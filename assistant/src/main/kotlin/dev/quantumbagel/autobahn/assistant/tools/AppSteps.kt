// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import java.text.Normalizer

/** One step inside an app, as a person would say it. [said] is how it was written. */
internal sealed interface AppStep {
    val said: String

    data class Tap(override val said: String, val name: AppName) : AppStep

    /** [into]: the field by its name; null for the one that is there. */
    data class Type(override val said: String, val text: String, val into: AppName?) : AppStep
    data class Enter(override val said: String) : AppStep

    /** A long press. */
    data class Hold(override val said: String, val name: AppName) : AppStep

    /** The [n]th entry of the page's list. */
    data class Nth(override val said: String, val n: Int) : AppStep

    /** A slider, to [percent] of its way. */
    data class Set(override val said: String, val name: AppName, val percent: Int) : AppStep

    /** From one control onto another. "Add to queue to Bin" can be read in more than one way, and the screen says which one is meant. */
    data class Drag(override val said: String, val readings: List<Pair<AppName, AppName>>) : AppStep
    data class Back(override val said: String) : AppStep

    /** Until [to] shows, or one page [down] or up. */
    data class Scroll(override val said: String, val to: AppName?, val down: Boolean = true) : AppStep
    data class Wait(override val said: String, val name: AppName) : AppStep

    /** The way every media app has: its search, the title, then a season and an episode, until it plays. */
    data class Play(override val said: String, val title: String, val season: Int?, val episode: Int?) : AppStep

    /** A place in the picture of an app that draws its buttons itself, 0 to 1 from the left and from the top. [name]: what is to be seen there. */
    data class Place(override val said: String, val x: Float, val y: Float, val name: String) : AppStep

    /** Nothing that can be done in an app by itself: "buy the gems". The walk stops there and shows the app. */
    data class None(override val said: String) : AppStep

    /** For what only takes time: a game that loads. */
    data class Pause(override val said: String, val ms: Long) : AppStep

    companion object {
        private val PLACE = Regex(
            "(?:tap|press|click|touch|choose|select)(?: on| at)?\\s+(\\d{1,3}(?:\\.\\d+)?)\\s?%\\s*[,;x/]?\\s*(\\d{1,3}(?:\\.\\d+)?)\\s?%[\\s,:;-]*(.*)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val PAUSE = Regex("wait(?: for)? (\\d{1,2})\\s?(?:s|sec|secs|seconds?)?", RegexOption.IGNORE_CASE)
        private const val LONGEST_PAUSE_S = 10L
        private val QUOTES = "\"'\u201c\u201d\u201e\u2018\u2019\u00ab\u00bb".toCharArray()
        private fun verb(words: String) = Regex("(?:$words)[: ]\\s*(.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        /** "Song 2" and "Episode 2" are names, "the second song" and "result 2" are places in a list. */
        private const val PRESS = "(?:tap(?: on)?|press|click(?: on)?|open|choose|select|pick|play|watch)"
        private val NTH = Regex("$PRESS (?:the )?(\\p{L}+|\\d+(?:st|nd|rd|th)) (?:one|result|hit|entry|item|video|clip|film|song|track|link|row|article|post)(?: (?:in|of|on) the (?:list|results|page))?", RegexOption.IGNORE_CASE)
        private val RESULT = Regex("$PRESS (?:the )?(?:result|entry|item|hit)(?: number)? (\\d{1,2})", RegexOption.IGNORE_CASE)
        private val ORDINALS = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
        private fun nth(s: String): Int? = RESULT.matchEntire(s)?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }
            ?: NTH.matchEntire(s)?.groupValues?.get(1)?.lowercase()?.let { w -> (ORDINALS.indexOf(w) + 1).takeIf { it > 0 } ?: w.dropLast(2).toIntOrNull()?.takeIf { it in 1..MOST_COUNTED } }
        private const val MOST_COUNTED = 20
        private val HOLD = verb("long[- ]?(?:press|tap|click)(?: on)?|(?:press|tap|click|touch) and hold|hold(?: down)?")
        private val SET = Regex("(?:set|turn|put|move|drag|slide) (?:the )?(.+?)(?: slider)? to (\\d{1,3})\\s?(?:%|percent)", RegexOption.IGNORE_CASE)
        private val DRAG = verb("drag")
        private val ONTO = Regex(" (?:on)?to ", RegexOption.IGNORE_CASE)
        private val TAP = verb("tap(?: on)?|press|click(?: on)?|open|choose|select|pick|go to|visit|navigate to")

        /** "Go to example.com" is typing it into the address bar. */
        private val SITE = verb("go to|open|visit|navigate to")
        private val TYPE = verb("type|enter|write|search(?: for)?")
        private val INTO = Regex("[\"\u201c](.+)[\"\u201d] in(?:to)? (.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        /** Without quotes only before what a field is called for sure: a text can have an "in" of its own. */
        private val INTO_FIELD = Regex("(.+) in(?:to)? (.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ENTER = Regex("(press )?(enter|submit|return)", RegexOption.IGNORE_CASE)
        private val BACK = Regex("(go |press )?back", RegexOption.IGNORE_CASE)
        private val SCROLL_TO = verb("scroll (?:down |up )?(?:to|until|for)|find|look for")
        private val SCROLL = Regex("scroll( down| up)?", RegexOption.IGNORE_CASE)
        private val WAIT = verb("wait(?: for| until)?")
        private val PLAY = verb("play|watch|listen to")
        private val NUMBERS = Regex("^(.*?)[,:]?\\s*\\bseason (\\d+)(?:.*?\\bepisode (\\d+))?\\b.*$")

        fun of(said: String): AppStep = parsed(said) ?: None(said)

        private fun parsed(said: String): AppStep? {
            val s = said.trim().trimEnd('.')
            fun rest(r: Regex) = r.matchEntire(s)?.groupValues?.get(1)?.trim()
            PLACE.matchEntire(s)?.destructured?.let { (x, y, name) ->
                val at = x.toFloat() / 100 to y.toFloat() / 100
                val called = name.trim().trim(*QUOTES)
                // Without what it is nobody can judge the press, and outside the picture there is nothing.
                return if (at.first in 0f..1f && at.second in 0f..1f && called.any(Char::isLetterOrDigit)) Place(said, at.first, at.second, called) else null
            }
            PAUSE.matchEntire(s)?.let { return Pause(said, it.groupValues[1].toLong().coerceAtMost(LONGEST_PAUSE_S) * 1_000) }
            nth(s)?.let { return Nth(said, it) }
            SET.matchEntire(s)?.let { m -> return m.groupValues[2].toInt().takeIf { it <= 100 }?.let { Set(said, AppName(m.groupValues[1].trim(*QUOTES)), it) } }
            rest(DRAG)?.let { all ->
                val readings = ONTO.findAll(all).map { AppName(all.take(it.range.first).trim(*QUOTES)) to AppName(all.drop(it.range.last + 1).trim(*QUOTES)) }.toList()
                return if (readings.isEmpty()) null else Drag(said, readings)
            }
            rest(HOLD)?.let { return Hold(said, AppName(it.trim(*QUOTES))) }
            return when {
                ENTER.matches(s) -> Enter(said)
                BACK.matches(s) -> Back(said)
                SCROLL.matches(s) -> Scroll(said, null, down = !s.endsWith("up", ignoreCase = true))
                else -> rest(SCROLL_TO)?.let { Scroll(said, AppName(it.trim(*QUOTES))) }
                    ?: rest(WAIT)?.let { Wait(said, AppName(it.trim(*QUOTES))) }
                    ?: rest(PLAY)?.let { play(said, it.trim(*QUOTES)) }
                    ?: rest(TAP)?.let { it.trim(*QUOTES) }?.let { if (SITE.matches(s) && SpokenAddress.of(it) != null) Type(said, it, AppName("address bar")) else Tap(said, AppName(it)) }
                    ?: rest(TYPE)?.let { t ->
                        (INTO.matchEntire(t) ?: INTO_FIELD.matchEntire(t)?.takeIf { AppName(it.groupValues[2]).isFieldName })
                            ?.let { Type(said, it.groupValues[1].trim(*QUOTES), AppName(it.groupValues[2].trim(*QUOTES))) } ?: Type(said, t.trim(*QUOTES), null)
                    }
            }
        }

        /** "Skylark season 2 episode 2", "Skylark S2E2". The title stays as it was written. */
        private fun play(said: String, what: String): Play {
            val plain = NameWords.of(what).joinToString(" ")
            val numbers = NUMBERS.matchEntire(plain) ?: return Play(said, what, null, null)
            val title = numbers.groupValues[1].trim().ifEmpty { plain.substringAfter(numbers.groupValues[3].ifEmpty { numbers.groupValues[2] }).trim() }
            // As many words as the title has, from the person's own spelling.
            val words = what.split(Regex("[\\s,:]+")).filter { it.isNotEmpty() }
            val n = title.split(' ').size
            val spelled = words.windowed(n).firstOrNull { NameWords.of(it.joinToString(" ")).joinToString(" ") == title }?.joinToString(" ") ?: title
            return Play(said, spelled, numbers.groupValues[2].toInt(), numbers.groupValues[3].toIntOrNull())
        }
    }
}

/** What has to be true at the end. */
internal sealed interface AppGoal {
    data class Plays(val what: String?) : AppGoal
    data class Shows(val name: AppName) : AppGoal
    data class Gone(val name: AppName) : AppGoal
    data object Sent : AppGoal

    companion object {
        private val PLAYS = Regex("(?:it |something )?(?:plays|is playing|playing)(?: (.+))?", RegexOption.IGNORE_CASE)
        private val PLAYING = Regex("(.+?) (?:plays|(?:is |starts )?playing)(?: now)?", RegexOption.IGNORE_CASE)
        private val GONE = Regex("(.+?) (?:is|are) gone|gone (.+)", RegexOption.IGNORE_CASE)
        private val SENT = Regex("(?:it |the message )?(?:is |was )?sent", RegexOption.IGNORE_CASE)
        private val SHOWS = Regex("(?:it )?shows? (.+)", RegexOption.IGNORE_CASE)

        fun of(said: String): AppGoal {
            val s = said.trim().trimEnd('.')
            if (SENT.matches(s)) return Sent
            PLAYS.matchEntire(s)?.let { return Plays(it.groupValues[1].ifEmpty { null }) }
            PLAYING.matchEntire(s)?.let { return Plays(it.groupValues[1]) }
            GONE.matchEntire(s)?.let { m -> return Gone(AppName(m.groupValues[1].ifEmpty { m.groupValues[2] }.trim('"', '\''))) }
            return Shows(AppName((SHOWS.matchEntire(s)?.groupValues?.get(1) ?: s).trim('"', '\'')))
        }
    }
}

/** What names are compared by: words in one form, whatever way an app or a person writes them. */
internal object NameWords {
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")

    /** "S2:E2", "s02e02", "S2 E2". */
    private val SEASON_EPISODE = Regex("\\bs(\\d{1,2})\\W{0,2}e(p)?(\\d{1,3})\\b")
    private val SHORT = Regex("([se])(\\d{1,3})")
    private val ORDINAL = Regex("(\\d+)(st|nd|rd|th|er|e|\u00ba|\u00aa)")
    private val SEASON = setOf("season", "staffel", "saison", "temporada", "stagione", "seizoen")
    private val EPISODE = setOf("episode", "ep", "folge", "episodio", "aflevering")
    private val NUMBER = listOf(
        "one first eins erste ersten un une premier uno una primero primera primo prima um uma primeiro een eerste",
        "two second zwei zweite zweiten deux deuxieme dos segundo segunda due secondo seconda dois duas twee tweede",
        "three third drei dritte trois troisieme tres tercero tercera tre terzo terza terceiro drie derde",
        "four fourth vier vierte quatre cuatro cuarto quattro quarto quatro vierde",
        "five fifth funf funfte cinq cinco quinto cinque vijf vijfde",
        "six sixth sechs sechste sei sesto zes zesde",
        "seven seventh sieben siebte sept siete septimo sette settimo sete zeven zevende",
        "eight eighth acht achte huit ocho octavo otto ottavo oito achtste",
        "nine ninth neun neunte neuf nueve noveno nove nono negen negende",
        "ten tenth zehn zehnte dix diez decimo dieci dez tien tiende",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
    ).flatMapIndexed { i, all -> all.split(' ').map { it to (i + 1).toString() } }.toMap()

    fun of(text: String?): List<String> {
        val plain = Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace("\u2019", "'").replace("'s", "s").replace("'", "")
        return WORD.findAll(SEASON_EPISODE.replace(plain) { " season ${it.groupValues[1]} episode ${it.groupValues[3]} " }).flatMap { m ->
            val w = m.value
            val short = SHORT.matchEntire(w)
            when {
                short != null -> listOf(if (short.groupValues[1] == "s") "season" else "episode", number(short.groupValues[2]))
                w in SEASON -> listOf("season")
                w in EPISODE -> listOf("episode")
                else -> listOf(NUMBER[w] ?: number(ORDINAL.matchEntire(w)?.groupValues?.get(1) ?: w))
            }
        }.toList()
    }

    private fun number(w: String): String = if (w.all(Char::isDigit)) w.trimStart('0').ifEmpty { "0" } else w
}

/** The name of a control, or its [id] where it has none ("#0.2.1"). */
internal data class AppName(val said: String) {
    val id: String? = said.takeIf { it.startsWith("#") }?.drop(1)?.trim()
    private val words = NameWords.of(said)
    private val together = words.joinToString("")

    /** "Season 2" is one of several of a kind, told apart by a number. */
    val kind: String? = words.takeIf { it.size == 2 && !it[0].all(Char::isDigit) && it[1].all(Char::isDigit) }?.first()
    val number: Int? = words.takeIf { kind != null }?.last()?.toIntOrNull()

    private fun numbered(node: UiNode): Int? =
        node.label?.let { parts(it) + listOf(NameWords.of(it)) }?.firstOrNull { it.size == 2 && it[0] == kind }?.get(1)?.toIntOrNull()

    /** All of [text]'s words are among these. */
    fun mentions(text: String): Boolean = NameWords.of(text).let { it.isNotEmpty() && words.containsAll(it) }

    /** Another one of the kind. */
    fun isSibling(node: UiNode): Boolean = kind != null && numbered(node).let { it != null && it != number }
    fun numberOf(node: UiNode): Int = numbered(node) ?: 0

    /** How well [node] is what is meant, 0 for exactly; null if it isn't. */
    fun fits(node: UiNode): Int? {
        if (id != null) return if (node.id == id) 0 else null
        val label = node.label
        if (words.isEmpty()) return if (label?.trim() == said.trim()) 0 else null
        if (label != null) {
            val parts = parts(label)
            val whole = NameWords.of(label)
            if (parts.firstOrNull() == words || whole == words) return 0
            if (words in parts) return 1
            // A recognizer writes "sky lark" for Skylark, and the other way round.
            if (together.length >= SHORTEST_TOGETHER) {
                if (parts.any { it.joinToString("") == together }) return 1
                if (parts.any { p -> p.indices.any { i -> (i + 1..p.size).any { p.subList(i, it).joinToString("") == together } } }) return 3
            }
            if ((parts + listOf(whole)).any { it.size == words.size && it.sorted() == words.sorted() }) return 2
            if (parts.any { p -> p.size > words.size && p.windowed(words.size).any { it == words } }) return 3
            if (whole.containsAll(words)) return 4
            // An episode in a list that only numbers them: "2. Watch It All Burn".
            if (words.size == 2 && words[0] == "episode" && whole.size > 1 && NUMBERED.find(label.trim())?.groupValues?.get(1) == words[1]) return 5
        }
        return if (NameWords.of(node.name) == words) 1 else null
    }

    /** A browser's address bar, also by what stands in an empty one. */
    val isAddressBar: Boolean get() = ADDRESS.matches(said.trim())

    val isFieldName: Boolean get() = isAddressBar || SEARCH.matches(said.trim())

    /** Fields are called by what they are for, whatever stands in them: "the address bar", "search box". */
    fun isField(node: UiNode): Boolean =
        node.role == if (isAddressBar) InAppActions.ADDRESS_FIELD else if (SEARCH.matches(said.trim())) InAppActions.SEARCH_FIELD else return false

    companion object {
        private val SEARCH = Regex("(?:the )?search(?: (?:bar|field|box))?", RegexOption.IGNORE_CASE)
        private val ADDRESS = Regex(
            "(?:the )?(?:(?:web ?)?address|url|omnibox)(?: (?:and search )?(?:bar|field|box))?|search (?:google |the web )?or (?:type|enter) (?:an? |the )?(?:url|(?:web ?)?address|web ?site)", RegexOption.IGNORE_CASE,
        )
        private const val SHORTEST_TOGETHER = 5
        private val NUMBERED = Regex("^0*(\\d{1,3})\\s*[.):\\-\u2013\u00b7]")

        /** The lines of a label. A bare number among them (unseen episodes, a year) is about the thing and not its name. */
        fun parts(label: String): List<List<String>> {
            val all = label.split(InAppActions.ROW_PARTS, "\n", " \u2022 ").map(NameWords::of).filter { it.isNotEmpty() }
            return all.filterNot { p -> p.size == 1 && p[0].all(Char::isDigit) }.ifEmpty { all }
        }
    }
}

/** Which control of a screen a step means. */
internal sealed interface AppChoice {
    data class One(val node: UiNode) : AppChoice

    /** Equally good ones, and nothing tells them apart. */
    data class Several(val nodes: List<UiNode>) : AppChoice
    data object None : AppChoice

    companion object {
        /**
         * What takes a press on [node]: a text in a button is a part of that button, and "Skylark" in "Remove Skylark" removes. So the button is
         * found, judged and pressed. Null where it isn't among [here], and nobody could judge it.
         */
        fun takes(here: List<UiNode>, node: UiNode): UiNode? {
            if (UiActionKind.CLICK in node.actions) return node
            val around = here.filter { UiActionKind.CLICK in it.actions && node.id.startsWith(it.id + ".") }.maxByOrNull { it.id.length }
            return around ?: node.takeIf { it.within == null }
        }

        /** All that [name] fits and that can be pressed, the best first, without what somebody paid for. */
        fun all(screen: AppScreen, name: AppName, may: (UiNode) -> Boolean): List<UiNode> = screen.nodes
            .filter { !it.behind && UiActionKind.CLICK in it.actions && may(it) && !InAppWords.isAd(it.label) && !InAppWords.isAd(it.around) }
            .mapNotNull { n -> name.fits(n)?.let { it to n } }.sortedBy { it.first }.map { it.second }

        /** What only says something: a heading, a line of text. */
        private fun UiNode.onlyText() = UiActionKind.CLICK !in actions || role == "view" || role == "heading" || role.endsWith("text") || role.endsWith("textview")

        /**
         * The best of [screen] for [name] among those that [may] be it: how well the name fits comes first, then whether it can be pressed. Of
         * several under different headings it is the one under the first, because a page puts what is nearest first: an app's own library
         * comes before what other places have.
         */
        fun of(screen: AppScreen, name: AppName, may: (UiNode) -> Boolean): AppChoice {
            val here = screen.nodes.filter { !it.behind }
            val fitting = here.filter(may).mapNotNull { n ->
                val fit = name.fits(n) ?: return@mapNotNull null
                val takes = takes(here, n) ?: return@mapNotNull null
                fit * 2 + (if (UiActionKind.CLICK in takes.actions) 0 else 1) to takes
            }
            val best = fitting.minOfOrNull { it.first } ?: return None
            val equal = fitting.filter { it.first == best }.map { it.second }.distinctBy { it.id }
            val first = equal.first()
            if (equal.size == 1) return One(first)
            // The same thing twice in a row: a picture and the words under it.
            val at = here.indexOf(first)
            val rivals = equal.drop(1).filterNot { it.label == first.label && here.indexOf(it) == at + 1 }
            if (rivals.isEmpty()) return One(first)
            val between = here.subList(at + 1, here.indexOf(rivals.first()))
            return if (between.any { it.onlyText() && it.label != null && name.fits(it) == null }) One(first) else Several(listOf(first) + rivals)
        }
    }
}
