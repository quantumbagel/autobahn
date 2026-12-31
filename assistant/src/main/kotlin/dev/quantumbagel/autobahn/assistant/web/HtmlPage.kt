// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.web

import dev.quantumbagel.autobahn.assistant.port.WebPage

/**
 * The text a person would read of an HTML page, as plain text.
 *
 * It goes through the page once from front to back, whatever is wrong with it, and runs nothing. It keeps what is inside `article`
 * or `main` where a page has that, and leaves out menus, forms, lists of links, an encyclopedia's notices and what the page's own markup
 * hides. What only a style sheet hides it can't tell. The box of facts beside an encyclopedia's article comes behind its text.
 */
object HtmlPage {
    private class Open(val name: String, val out: Boolean, val main: Boolean, val link: Boolean, val beside: Boolean)

    private class Block(val text: String, val links: Double, val main: Boolean, val beside: Boolean)

    private const val MOST_CHARS = 60_000
    private const val DEEPEST = 400
    private const val ENOUGH = 200
    private const val MOST_ATTRIBUTES = 60

    private val EMPTY = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr")
    private val OUT = setOf(
        "nav", "footer", "aside", "form", "noscript", "template", "svg", "iframe", "select", "button", "dialog", "menu", "object",
        "canvas", "audio", "video", "head", "figcaption",
    )
    private val RAW = setOf("script", "style", "title", "textarea")
    private val INLINE = setOf(
        "a", "abbr", "b", "bdi", "bdo", "cite", "code", "data", "del", "dfn", "em", "font", "i", "ins", "kbd", "mark", "q", "s", "samp",
        "small", "span", "strong", "sub", "sup", "time", "u", "var", "wbr", "br", "img", "td", "th", "label",
    )
    /** What isn't an article's text, as MediaWiki marks it, which Wikipedia runs on: "This article is about ...", or what is wrong with it. */
    private val NOTICES = setOf("hatnote", "ambox", "noprint", "mw-indicators")
    private val BESIDE = setOf("infobox", "taxobox")
    private val HIDDEN = Regex("display\\s*:\\s*none|visibility\\s*:\\s*hidden|opacity\\s*:\\s*0(\\.0*)?(\\D|$)|font-size\\s*:\\s*0(\\D|$)")
    private val PUBLISHED = listOf("article:published_time", "og:published_time", "datepublished", "date", "dc.date", "pubdate", "publishdate", "parsely-pub-date")
    private val UPDATED = listOf("article:modified_time", "og:updated_time", "datemodified", "last-modified")
    private val JSON_PUBLISHED = Regex("\"datePublished\"\\s*:\\s*\"([^\"]{8,40})\"")
    private val JSON_UPDATED = Regex("\"dateModified\"\\s*:\\s*\"([^\"]{8,40})\"")
    private val JSON_NEWS = Regex("\"@type\"\\s*:\\s*\\[?[^\\]}:]{0,80}(News|Blog)")
    private const val YEAR = 365 * 24 * 3_600_000L
    private val SPACES = Regex("[\\s\\u00a0]+")

    /** Without a width of their own, or not to be seen at all. Some scripts need the two joiners. */
    private val UNSEEN = Regex("(?![\\s\\u200c\\u200d])[\\p{Cc}\\p{Cf}]")

    fun read(url: String, html: String, nowMs: Long = System.currentTimeMillis()): WebPage = Reader(html).read(url, nowMs)

    /** A page that is text already. */
    fun plain(url: String, text: String): WebPage =
        WebPage(url, null, null, text.take(MOST_CHARS).split(Regex("\\n\\s*\\n")).map(::tidy).filter { it.isNotEmpty() })

    fun tidy(text: String): String = text.replace(UNSEEN, "").replace(SPACES, " ").trim()

    private class Reader(private val html: String) {
        private var at = 0
        private val open = ArrayList<Open>()
        private val blocks = ArrayList<Block>()
        private val text = StringBuilder()
        private var linked = 0
        private var kept = 0
        private var headline: String? = null
        private val meta = HashMap<String, String>()
        private var named: String? = null
        private var published: Long? = null
        private var updated: Long? = null
        private var firstTime: Long? = null
        private var news = false

        fun read(url: String, nowMs: Long): WebPage {
            while (at < html.length && kept < MOST_CHARS) {
                val next = html.indexOf('<', at).let { if (it < 0) html.length else it }
                if (next > at) words(html.substring(at, next))
                at = next
                if (at < html.length) markup()
            }
            flush()
            val main = blocks.filter { it.main }
            val from = if (main.sumOf { it.text.length } >= ENOUGH) main else blocks
            // A line that is all links is a way to somewhere else, unless it has numbers, as a list of results does.
            val read = from.filter { it.links < 0.6 || it.text.length > ENOUGH || it.text.any(Char::isDigit) }
                .sortedBy { it.beside }.map { it.text }
            fun dated(keys: List<String>) = keys.firstNotNullOfOrNull { WebTimes.parse(meta[it]) }
            val begun = dated(PUBLISHED) ?: published ?: firstTime
            val changed = dated(UPDATED) ?: updated
            // An article of an encyclopedia is as old as its last change. News is as old as the day it came out, whatever was corrected since.
            val old = !news && "article:published_time" !in meta && begun != null && if (changed != null) changed - begun > YEAR else nowMs - begun > 3 * YEAR
            return WebPage(
                url = url,
                title = (meta["og:title"] ?: named ?: headline)?.let(::tidy)?.takeIf { it.isNotEmpty() },
                about = (meta["og:description"] ?: meta["description"])?.let(::tidy)?.takeIf { it.isNotEmpty() },
                paragraphs = read.filterIndexed { i, line -> i == 0 || line != read[i - 1] },
                publishedAtMs = begun.takeUnless { old },
                updatedAtMs = changed,
            )
        }

        private fun words(raw: String) {
            val top = open.lastOrNull()
            if (top?.out == true) return
            val said = entities(raw)
            text.append(said)
            if (top?.link == true) linked += said.count { !it.isWhitespace() }
        }

        /** What was gathered is a paragraph. */
        private fun flush() {
            val line = tidy(text.toString())
            text.delete(0, text.length)
            val letters = line.count { !it.isWhitespace() }
            if (letters > 0) {
                blocks += Block(line, linked.toDouble() / letters, open.lastOrNull()?.main == true, open.lastOrNull()?.beside == true)
                kept += line.length
            }
            linked = 0
        }

        private fun markup() {
            when {
                html.startsWith("<!--", at) -> at = after("-->", at + 4)
                html.startsWith("<!", at) || html.startsWith("<?", at) -> at = after(">", at)
                html.startsWith("</", at) -> {
                    val name = name(at + 2)
                    at = after(">", at)
                    if (name.isNotEmpty()) close(name)
                }

                name(at + 1).isEmpty() -> {
                    words("<")
                    at++
                }

                else -> start()
            }
        }

        private fun after(mark: String, from: Int): Int = html.indexOf(mark, from).let { if (it < 0) html.length else it + mark.length }

        private fun name(from: Int): String {
            var end = from
            while (end < html.length && (html[end].isLetterOrDigit() || html[end] == '-')) end++
            return if (end > from && html[from].isLetter()) html.substring(from, end).lowercase() else ""
        }

        private fun start() {
            val name = name(at + 1)
            at += 1 + name.length
            val attributes = attributes()
            if (name == "meta") {
                val key = (attributes["property"] ?: attributes["name"] ?: attributes["itemprop"])?.lowercase()
                attributes["content"]?.let { if (key != null) meta.putIfAbsent(key, entities(it)) }
            }
            if (name == "time" && firstTime == null && open.lastOrNull()?.out != true) firstTime = WebTimes.parse(attributes["datetime"])
            if (name == "td" || name == "th" || name == "br") words(" ")
            if (name !in INLINE) flush()
            if (name in RAW) return raw(name, attributes["type"].orEmpty())
            if (name in EMPTY || open.size >= DEEPEST) return
            val around = open.lastOrNull()
            val main = around?.main == true || name == "article" || name == "main" || attributes["role"] == "main"
            val hidden = "hidden" in attributes || attributes["aria-hidden"] == "true" ||
                    attributes["style"]?.lowercase()?.let(HIDDEN::containsMatchIn) == true
            val marks = attributes["class"]?.lowercase()?.split(SPACES).orEmpty()
            // The number of a source, "[4]". On a link the same class means something else.
            val source = name == "sup" && "reference" in marks
            open += Open(
                name, around?.out == true || name in OUT || hidden || source || marks.any { it in NOTICES } || name == "header" && !main, main,
                around?.link == true || name == "a", around?.beside == true || marks.any { it in BESIDE },
            )
        }

        /** What is in these is no markup, up to their own end. */
        private fun raw(name: String, type: String) {
            val end = html.indexOf("</$name", at, ignoreCase = true).let { if (it < 0) html.length else it }
            val inside = html.substring(at, end)
            at = after(">", end)
            when {
                name == "title" && named == null -> named = entities(inside)
                name == "script" && "ld+json" in type -> {
                    if (published == null) published = JSON_PUBLISHED.find(inside)?.let { WebTimes.parse(it.groupValues[1]) }
                    if (updated == null) updated = JSON_UPDATED.find(inside)?.let { WebTimes.parse(it.groupValues[1]) }
                    if (JSON_NEWS.containsMatchIn(inside)) news = true
                }
            }
        }

        private fun close(name: String) {
            val before = blocks.size
            if (name !in INLINE) flush()
            if (name == "h1" && headline == null) headline = blocks.getOrNull(before)?.text
            val from = open.indexOfLast { it.name == name }
            if (from >= 0) while (open.size > from) open.removeAt(open.lastIndex)
        }

        /** From behind a tag's name to behind its `>`. */
        private fun attributes(): Map<String, String> {
            val found = HashMap<String, String>()
            while (at < html.length) {
                while (at < html.length && (html[at].isWhitespace() || html[at] == '/')) at++
                if (at >= html.length) break
                if (html[at] == '>') {
                    at++
                    break
                }
                val from = at
                while (at < html.length && html[at] !in "=>/" && !html[at].isWhitespace()) at++
                if (at == from) at++
                val key = html.substring(from, at).lowercase()
                while (at < html.length && html[at].isWhitespace()) at++
                var value = ""
                if (at < html.length && html[at] == '=') {
                    at++
                    while (at < html.length && html[at].isWhitespace()) at++
                    val quote = html.getOrNull(at)
                    if (quote == '"' || quote == '\'') {
                        val end = html.indexOf(quote, at + 1).let { if (it < 0) html.length else it }
                        value = html.substring(at + 1, end)
                        at = minOf(end + 1, html.length)
                    } else {
                        val begin = at
                        while (at < html.length && html[at] != '>' && !html[at].isWhitespace()) at++
                        value = html.substring(begin, at)
                    }
                }
                if (found.size < MOST_ATTRIBUTES) found.putIfAbsent(key, value)
            }
            return found
        }
    }

    // ------------------------------------------------------------------ entities

    private val ENTITY = Regex("&(#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,8});")

    /** The names of the characters from 160 to 255, in their order. */
    private val LATIN = (
        "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot " +
            "cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml " +
            "Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig " +
            "agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute " +
            "ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
        ).split(' ').withIndex().associate { (i, name) -> name to (160 + i).toChar().toString() }
    private val NAMED = LATIN + mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "ndash" to "\u2013", "mdash" to "\u2014",
        "lsquo" to "\u2018", "rsquo" to "\u2019", "ldquo" to "\u201c", "rdquo" to "\u201d", "bdquo" to "\u201e", "hellip" to "\u2026",
        "bull" to "\u2022", "euro" to "\u20ac", "trade" to "\u2122", "minus" to "\u2212", "prime" to "\u2032", "thinsp" to " ", "ensp" to " ", "emsp" to " ",
    )

    internal fun entities(text: String): String = if ('&' !in text) text else ENTITY.replace(text) { m ->
        val name = m.groupValues[1]
        val code = when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
            name.startsWith("#") -> name.drop(1).toIntOrNull()
            else -> return@replace NAMED[name] ?: m.value
        }
        code?.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) } ?: ""
    }
}
