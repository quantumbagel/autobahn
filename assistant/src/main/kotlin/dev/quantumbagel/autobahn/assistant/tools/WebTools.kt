// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.SearchScope
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebPage
import dev.quantumbagel.autobahn.assistant.port.WebPagePort
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.AnswerAware
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SourceLink
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.WordsOut
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import dev.quantumbagel.autobahn.assistant.voice.ReplyLanguage
import dev.quantumbagel.autobahn.assistant.web.Snippets
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.assistant.web.WebTimes.known
import java.net.URI
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val WEB_PAGE = "web_page"
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

private fun ResultItem.text(field: String): String? = (fields[field] as? JsonPrimitive)?.contentOrNull

private fun String.cut(most: Int): String = if (length <= most) this else take(most).substringBeforeLast(' ') + "\u2026"

/** An address the person gives. */
internal object PersonLinks {
    private val AROUND = "\"'()<>[]\u00ab\u00bb\u201c\u201d\u201e\u2018\u2019,;:!?.".toCharArray()

    private class Address(val url: String, val key: String)

    /**
     * [link] as an address, if it is, whole, one of the person's [words], or the site they named: "NASA's website". One with something
     * added to it is not: that is how private words would get out.
     */
    fun said(link: String, words: String): String? {
        val asked = address(link) ?: return null
        return asked.url.takeIf { words.split(Regex("\\s+")).any { address(it)?.key == asked.key } || named(asked.key, words) }
    }

    /**
     * Whether [site] is nothing but a name put together from [words] and its ending: "nasa.gov", "cityzoo.co.uk". So no part of the
     * address can hold anything the person didn't say. What comes before the name (but www), and any path, port or question, could.
     */
    private fun named(site: String, words: String): Boolean {
        val labels = site.split('.')
        val ending = labels.drop(1)
        if (ending.isEmpty() || ending.size > 2 || ending.any { l -> l.length < 2 || !l.all { it in 'a'..'z' } }) return false
        if (ending.size == 2 && (ending[0] !in SECOND || ending[1].length != 2)) return false
        val said = PersonWords.of(words).flatMap { listOf(it, it.removeSuffix("'s"), it.replace("'", ""), if (it.length > 3) it.removeSuffix("s") else it) }.toSet()
        val name = labels[0].replace("-", "")
        // Every place in the name that words said by the person lead up to.
        val reached = BooleanArray(name.length + 1).also { it[0] = true }
        for (i in 1..name.length) reached[i] = said.any { it.isNotEmpty() && it.length <= i && reached[i - it.length] && name.startsWith(it, i - it.length) }
        return name.isNotEmpty() && reached[name.length]
    }

    /** What stands before a country's ending: "co.uk". */
    private val SECOND = setOf("co", "com", "org", "net", "gov", "gob", "gouv", "ac", "edu", "or", "ne", "go")

    private fun address(text: String): Address? {
        val t = text.trim().trimEnd(*AROUND).trimStart(*AROUND)
        val uri = runCatching { URI(if ("://" in t) t else "https://$t") }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.takeIf { '.' in it } ?: return null
        if (uri.scheme.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) return null
        val port = if (uri.port < 0) "" else ":${uri.port}"
        val rest = uri.rawPath.orEmpty().trimEnd('/') + uri.rawQuery?.let { "?$it" }.orEmpty()
        return Address("https://$host$port$rest", "${host.removePrefix("www.")}$port$rest")
    }
}

/** One page, with all that is known to stand in it. */
internal class WebSource(val id: String, val url: String, val title: String, val words: String, val published: Long?, updated: Long? = null) {
    val site: String get() = siteOf(url)

    /** The title is its first line. */
    val text: String get() = "$title\n$words"

    /** The time of what it says. */
    val asOf: Long? = updated ?: published
}

/** The pages that were read a moment ago, so that what is shown of them can be checked against them. Only in memory. */
internal class WebSources {
    private class Kept(val page: WebPage, val atMs: Long)

    private val read = LinkedHashMap<String, Kept>()

    fun keep(id: String, page: WebPage, nowMs: Long) {
        read.values.removeAll { nowMs - it.atMs > KEPT_MS }
        read.remove(id)
        read[id] = Kept(page, nowMs)
        while (read.size > MOST) read.remove(read.keys.first())
    }

    fun page(id: String, nowMs: Long): WebPage? = read[id]?.takeIf { nowMs - it.atMs <= KEPT_MS }?.page

    fun of(item: ResultItem, nowMs: Long): WebSource {
        val page = page(item.id, nowMs)
        val title = item.text("title").orEmpty()
        return WebSource(
            item.id, page?.url ?: item.text("url").orEmpty(), title,
            (listOfNotNull(item.text("snippet"), page?.about) + page?.paragraphs.orEmpty()).joinToString("\n"),
            (page?.publishedAtMs ?: WebTimes.parse(item.text("published")))?.known(nowMs), page?.updatedAtMs?.known(nowMs),
        )
    }

    private companion object {
        const val MOST = 4
        const val KEPT_MS = 15 * 60_000L
    }
}

/** What a result says of a page's time: when, and how long ago that is, so that a model doesn't have to work it out. */
private fun time(ms: Long?, nowMs: Long): Map<String, JsonElement> = mapOf("age" to JsonPrimitive(ms?.let { WebTimes.age(it, nowMs) } ?: "unknown")) +
        if (ms == null) emptyMap() else mapOf("published" to JsonPrimitive(WebTimes.written(ms)))

internal fun dated(site: String, ms: Long?, nowMs: Long) = if (ms == null) site else "$site \u00b7 ${WebTimes.age(ms, nowMs)} ago"

private fun action(label: String, tool: String, id: String, vararg more: Pair<String, JsonElement>) =
    CardAction(label, tool, JsonObject(mapOf<String, JsonElement>("page" to JsonPrimitive(id)) + more))

internal fun read(id: String) = action("Read", "web_read", id)

/** What a card about a page offers: to open it, or, on a display where that can't be done, to read it right there. */
internal fun PageOpener?.button(id: String, instead: CardAction? = read(id)): CardAction? =
    if (this == null || off() != null) instead else action("Open", "web_open", id)

private val PAGE = Param("page", ParamType.STRING, "Which result.", required = false, ref = RefKind.PAGE)
private val LINK = Param(
    "link", ParamType.STRING, "Instead of page: a web address the person said, exactly, or that of a site they named: https://www.nasa.gov for NASA's website.",
    required = false,
)

private sealed interface Wanted {
    data class Page(val id: String, val url: String, val item: ResultItem?) : Wanted

    data class None(val why: String) : Wanted
}

/** The page a call is about. An address comes from a search or from the person's own words, never from what a page says. */
private fun wanted(args: ToolArgs, ctx: ToolContext): Wanted {
    val found = args.item("page")?.item
    val link = args.string("link")
    return when {
        found != null -> found.text("url")?.takeIf { found.kind == WEB_PAGE }?.let { Wanted.Page(found.id, it, found) }
            ?: Wanted.None("That isn't a web page.")

        link != null -> PersonLinks.said(link, ctx.userText)?.let { Wanted.Page("web-" + sha(it), it, null) }
            ?: Wanted.None("Only a page that was found, a link the person gave in this request, or the plain address of a site they named in it, can be opened. Nothing was opened.")

        else -> Wanted.None("Which page? Search first, or ask the person for a link.")
    }
}

/** Current web results: title, URL, snippet and time, with sources. Page text is untrusted data. */
internal class WebSearchTool(
    private val port: WebSearchPort,
    private val answers: WebAnswers,
    /** The phone's language, for a question that doesn't show its own. */
    private val language: () -> Locale,
) : Tool, AnswerAware {
    override val name = WebAnswers.SEARCH
    override val sayings = Sayings(Topic.NEWS, "What’s in the news today?", "Who won the game last night?")
    override val plain = PlainWords.search("The web was searched.", "searching the web")
    override val outsideText = OutsideText.PAGE
    override val wordsOut = WordsOut("Search the web for", "query", "site")
    override val description =
        "Search the web for what is current or changes: news, scores, events, prices, facts you aren't sure of."
    override val guidance =
        "For something that happened lately, set news or days. Not for a record, standings, a total or a price: their pages are kept current under " +
                "an old date, so search without both for the page that has it, and read it if the snippet doesn't show the number. Never work one out " +
                "from other results. Answer as soon as something here does: they wait for every search, and can ask for more. If nothing does, try other " +
                "words, at most twice. Then say you couldn't find it, and don't guess."
    override val params = listOf(
        Param("query", ParamType.STRING, "What to search for, in the language they asked in."),
        Param("news", ParamType.BOOLEAN, "Only news.", required = false),
        Param("days", ParamType.INTEGER, "Only what was published in this many days.", required = false),
        Param("site", ParamType.STRING, "Only this site, such as example.com.", required = false),
        Param("country", ParamType.STRING, "Two letters, for results from there first.", required = false),
        Param("limit", ParamType.INTEGER, "1 to 8, default 8.", required = false),
        Param(WebAnswers.LIST, ParamType.BOOLEAN, "True only if they want pages to choose from, not an answer.", required = false),
    )
    override val capability = ToolCapability.WEB_SEARCH
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("published", "age", "count", "searched_at_ms", WebAnswers.LIST)
    override val outsideFields = setOf("title", "url", "snippet")
    override val ownMessages = true

    override fun availability(): Availability =
        if (port.available) Availability.Available else Availability.Unavailable(
            "No web search service is set up. One can be added in Assistant settings, Search.", where = OwnPage.SEARCH,
        )

    override fun onAnswer(question: String, reply: String, results: List<ToolResult>, selection: SelectionView, nowMs: Long): AnswerView? =
        answers.view(question, reply, results, selection, nowMs)

    override suspend fun suggestion(): Suggestion = Suggestion("What’s in the news today?")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val limit = (args.long("limit") ?: 8).toInt().coerceIn(1, 8)
        val days = args.long("days")?.coerceIn(1, 3650)?.toInt()
        val site = args.string("site")
        val host = site?.lowercase()?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")?.takeIf(HOST::matches)
        // A site that is only named, such as "the city's paper", is one more word to search for.
        val query = listOfNotNull(args.string("query").orEmpty(), site.takeIf { host == null }).joinToString(" ")
        val read = PageLanguages.of(ctx.userText, query, language())
        val scope = SearchScope(args.bool("news") == true, days, host, args.string("country")?.uppercase()?.takeIf(COUNTRY::matches), read.first)
        return when (val r = port.search(query, limit, scope)) {
            is WebSearchResponse.Unavailable -> ctx.result(
                this,
                ResultStatus.UNAVAILABLE,
                "Web search isn't available. ${sentenceOf(r.reason)}",
                verified = false,
                unverifiedReason = sentenceOf(r.reason)
            )

            is WebSearchResponse.Results -> found(r, query, limit, days, read, args.bool(WebAnswers.LIST) == true, ctx)
        }
    }

    private fun found(
        r: WebSearchResponse.Results, query: String, limit: Int, days: Int?, read: PageLanguages, list: Boolean, ctx: ToolContext,
    ): ToolResult {
        val now = ctx.nowMs
        val dated = r.hits.map { hit ->
            val title = Snippets.title(hit.title, hit.url).ifEmpty { siteOf(hit.url) }
            hit.copy(title = title, snippet = Snippets.plain(hit.snippet, title, MOST_SNIPPET)) to hit.publishedAtMs?.known(now)
            // Not every service can leave out what is too old. A day more, since pages often have only the day.
            // And a new page can be about an old game, which its title then says.
        }.filter { (hit, at) ->
            val about = WebTimes.day(hit.title, null)?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
            days == null || listOfNotNull(at, about).all { it >= now - (days + 1) * DAY_MS }
        }
        val hits = read.first(dated, limit) { (hit, _) -> "${hit.title}\n${hit.snippet}" }
        val items = hits.map { (hit, at) -> item(hit, at, now) }
        // Who says so and when comes first: the car has room for one line. A press reads the page, for whoever can't or won't say it.
        val rows = hits.zip(items).take(if (list) hits.size else MOST_SHOWN).map { (found, item) ->
            val (hit, at) = found
            Row(hit.title, listOfNotNull(dated(siteOf(hit.url), at, now), Snippets.glance(hit.snippet, query)).joinToString("\n"), item.id, action = read(item.id))
        }
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            // Fewer than there could be, so the model can try other words.
            (if (items.size == 1) "1 web result." else "${items.size} web results.") + (r.hits.size - dated.size).let { if (it == 0) "" else if (it == 1) " 1 more was too old." else " $it more were too old." },
            items = items,
            facts = mapOf(
                "count" to JsonPrimitive(items.size),
                "searched_at_ms" to JsonPrimitive(r.retrievedAtMs)
            ) + if (list) mapOf(WebAnswers.LIST to JsonPrimitive(true)) else emptyMap(),
            dataFacts = mapOf("service" to JsonPrimitive(r.service.take(80))),
            sources = hits.map { (hit, _) -> SourceLink(hit.url, hit.title) },
            selectable = true,
            card = Card("Web", Card.Rows(rows), source = r.service, asOfMs = r.retrievedAtMs),
        )
    }

    private fun item(hit: WebHit, at: Long?, nowMs: Long) = ResultItem(
        id = "web-" + sha(hit.url),
        kind = WEB_PAGE,
        fields = mapOf(
            "title" to JsonPrimitive(hit.title),
            "url" to JsonPrimitive(hit.url),
            "snippet" to JsonPrimitive(hit.snippet),
        ) + time(at, nowMs),
    )

    private companion object {
        val HOST = Regex("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62}")
        val COUNTRY = Regex("[A-Z]{2}")
        const val MOST_SNIPPET = 900

        /** The answer is what they asked for. The model reads more than anybody wants to scroll through while it is said. */
        const val MOST_SHOWN = 5
    }
}

/** The languages somebody reads: the one of their question, else the phone's, and that of a search in another script. */
internal class PageLanguages(val first: String, private val others: Set<String>) {
    /**
     * Up to [limit] of [found]. A page in a language they don't read comes after those they do, one in another script last of all, and neither if there
     * are enough without it. A page that doesn't show its language counts as one they read.
     */
    fun <T> first(found: List<T>, limit: Int, text: (T) -> String): List<T> {
        val foreign = found.associateWith { page ->
            val language = ReplyLanguage.detect(text(page))
            if (language == null || language == first || language in others) 0 else if (language in LATIN == first in LATIN) 1 else 2
        }
        val readable = found.filter { foreign.getValue(it) == 0 }
        return (if (readable.size >= minOf(ENOUGH, limit)) readable else found.sortedBy { foreign.getValue(it) }).take(limit)
    }

    companion object {
        private const val ENOUGH = 3
        private val LATIN = setOf("en", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "pl", "tr")

        fun of(question: String, query: String, phone: Locale): PageLanguages {
            val asked = spoken(question) ?: phone.language
            // A few words in Latin letters are mostly names. In another script they say what is wanted.
            return PageLanguages(asked, setOfNotNull(spoken(query)?.takeIf { it !in LATIN }))
        }

        /** A question in Chinese can have more letters in the name of an app than in all the rest. */
        private fun spoken(words: String): String? = ReplyLanguage.detect(words)
            ?: ReplyLanguage.detect(words.filterNot { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN })
    }
}

/** The text of one page that was found or that the person gave the address of. */
internal class WebReadTool(private val port: WebPagePort, private val sources: WebSources, private val opener: PageOpener?) : Tool {
    override val name = WebAnswers.READ
    override val group = ToolGroup.WEB
    override val sayings = Sayings(Topic.NEWS, "Read me the second one")
    override val plain = PlainWords("The page was read.", "reading a web page") {
        if (it.status == ResultStatus.EMPTY) "The page couldn't be read." else null
    }
    override val outsideText = OutsideText.PAGE
    override val description = "Read a page that was found, or a link the person gave: to sum it up, read it out or answer from it."
    override val guidance = "Use it when the snippets don't hold the answer, and for a second page where they may differ. Always say how old the information is."
    override val params = listOf(
        PAGE, LINK, Param("about", ParamType.STRING, "What to look for. Of a long page you then get the parts about it.", required = false),
        Param("show_all", ParamType.BOOLEAN, "Put all of its text on the screen, for the person to read.", required = false),
    )
    override val capability = ToolCapability.WEB_PAGES
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("published", "age", "part")
    override val outsideFields = setOf("title", "url", "text")
    override val ownMessages = true

    override fun told(result: ToolResult): String =
        listOfNotNull(result.message, (result.card?.shape as? Card.Text)?.let { "${result.card.title}. ${it.text}" }).joinToString(" ")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val page = when (val w = wanted(args, ctx)) {
            is Wanted.None -> return ctx.result(this, ResultStatus.REJECTED, w.why)
            is Wanted.Page -> w
        }
        // Another page may still have the answer, so this is a result without anything in it and no refusal.
        fun nothing(reason: String) = ctx.result(
            this, ResultStatus.EMPTY, "The page couldn't be read. ${sentenceOf(reason)}", verified = false, unverifiedReason = sentenceOf(reason),
        )
        val all = args.bool("show_all") == true
        // The rest of what is on the screen already.
        val kept = if (all) sources.page(page.id, ctx.nowMs) else null
        val read = if (kept != null) PageResponse.Read(kept) else when (val r = port.read(page.url)) {
            is PageResponse.Unreadable -> return nothing(r.reason)
            is PageResponse.Read -> r
        }
        val text = body(read.page)
        if (text.isEmpty()) return nothing("it has no text")
        val now = ctx.nowMs
        val lead = lead(read.page, text)
        val whole = Snippets.plain(text.joinToString("\n"), read.page.title.orEmpty(), MOST_SHOWN)
        val shown = if (all) whole.ifEmpty { lead } else lead
        sources.keep(page.id, read.page, now)
        val (part, words) = excerpt(text, args.string("about"))
        val title = (read.page.title?.let { Snippets.title(it, read.page.url) } ?: page.item?.text("title")).orEmpty().ifEmpty { siteOf(read.page.url) }
        val at = (read.page.publishedAtMs ?: read.page.updatedAtMs)?.known(now) ?: WebTimes.parse(page.item?.text("published"))
        val current = read.page.updatedAtMs?.known(now) ?: at
        return ctx.result(
            this, ResultStatus.OK, "The page was read.",
            items = listOf(
                ResultItem(
                    page.id, WEB_PAGE,
                    mapOf(
                        "title" to JsonPrimitive(title.cut(MOST_TITLE)), "url" to JsonPrimitive(read.page.url), "text" to JsonPrimitive(words),
                        "part" to JsonPrimitive(part),
                    ) + time(at, now) + ("age" to JsonPrimitive(current?.let { WebTimes.age(it, now) } ?: "unknown")),
                ),
            ),
            sources = listOf(SourceLink(read.page.url, title.cut(MOST_TITLE))),
            // One from a list stays in it, so that "the third one" goes on to mean that.
            selectable = page.item == null,
            select = page.id.takeIf { page.item == null },
            card = Card(
                title.cut(MOST_TITLE), Card.Text(shown), source = siteOf(read.page.url), asOfMs = at,
                note = listOfNotNull("The page gives no date.".takeIf { at == null }, read.through?.let { "Fetched by $it." }).joinToString(" ").ifEmpty { null },
                action = opener.button(page.id, action("Show all", "web_read", page.id, "show_all" to JsonPrimitive(true)).takeUnless { all || whole.length <= lead.length }),
                about = "web:${page.id}",
            ),
        )
    }

    /** The page's text without its heading, which the title says already: whole, or up to the name of the site. */
    private fun body(page: WebPage): List<String> {
        fun plain(text: String) = text.filter(Char::isLetterOrDigit).lowercase()
        val title = plain(page.title.orEmpty())
        val all = page.paragraphs.filter { it.isNotBlank() }
        return all.dropWhile { title.startsWith(plain(it)) }.ifEmpty { all }
    }

    /** What fits of a page, and which part of it that is. */
    private fun excerpt(paragraphs: List<String>, about: String?): Pair<String, String> {
        if (paragraphs.sumOf { it.length + 1 } <= MOST_TEXT) return ALL to paragraphs.joinToString("\n")
        val wanted = PersonWords.of(about).filter { it.length > 2 }.toSet()
        val order = if (wanted.isEmpty()) paragraphs.indices.toList() else listOf(0) +
                paragraphs.indices.drop(1).map { i -> i to PersonWords.of(paragraphs[i]).toSet().count { it in wanted } }
                    .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        var room = MOST_TEXT
        val taken = ArrayList<Int>()
        for (i in order) {
            if (room <= 0) break
            taken += i
            room -= paragraphs[i].length + 1
        }
        return (if (wanted.isEmpty()) "beginning" else "passages") to taken.sorted().joinToString("\n") { paragraphs[it] }.cut(MOST_TEXT)
    }

    /** The page's own words for what it is about, or how it begins. Not a word of it is the model's. */
    private fun lead(page: WebPage, text: List<String>): String {
        page.about?.takeIf { it.length >= SHORTEST_LEAD }?.let { return Snippets.plain(it, "", MOST_LEAD) }
        val title = page.title.orEmpty()
        val body = Snippets.plain(text.joinToString("\n") { it.removePrefix(title) }, title, MOST_LEAD * 4)
        return Snippets.glance(body, title, MOST_LEAD) ?: body.ifEmpty { title }.cut(MOST_LEAD)
    }

    private companion object {
        const val ALL = "all"
        const val MOST_TEXT = 6_000
        const val MOST_SHOWN = 12_000
        const val MOST_TITLE = 200
        const val SHORTEST_LEAD = 60
        const val MOST_LEAD = 400
    }
}

/** Shows a page in a browser window. Where that can't be done and [byTyping] is true, [AppActionTool] types the address into the browser. */
internal class WebOpenTool(private val opener: PageOpener, private val lock: PhoneLockPort, private val byTyping: () -> Boolean = { false }) : Tool {
    override val name = "web_open"
    override val group = ToolGroup.WEB
    override val sayings = Sayings(Topic.NEWS, "Open that page")
    override val plain = PlainWords("The page was handed to the browser.", "opening a web page")
    override val outsideText = OutsideText.NAMES
    override val description = "Open a website they named, a link they gave or a page that was found, in one step: it opens the browser's window, too. Only when they ask to see it."
    override val params = listOf(PAGE, LINK, Param("app", ParamType.STRING, "The browser, if they named one.", required = false, ref = RefKind.APP))
    override val capability = ToolCapability.WEB_PAGES
    override val sensitivity = Sensitivity.CHANGE
    override val repeatable = true
    override val ownMessages = true

    override fun availability(): Availability = opener.off()?.let { Availability.Unavailable(it, otherwise = byTyping()) } ?: Availability.Available

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val page = when (val w = wanted(args, ctx)) {
            is Wanted.None -> return ctx.result(this, ResultStatus.REJECTED, w.why)
            is Wanted.Page -> w
        }
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "Nothing was opened. ${it.todo}, then ask again.", facts = it.fact()) }
        return when (val r = opener.open(page.url, args.app("app")?.packageName)) {
            is PageOpening.HandedOver -> ctx.result(
                this, ResultStatus.OK, "The page went to ${r.browser}, in its window.", verified = false,
                unverifiedReason = "Autobahn can't see whether it loaded.", outsideWords = true,
            )

            is PageOpening.NotOpened -> ctx.result(this, ResultStatus.UNAVAILABLE, "The page wasn't opened. ${sentenceOf(r.reason)}", outsideWords = true)
        }
    }
}

/** The site an address belongs to, as a person would name it. */
internal fun siteOf(url: String): String = runCatching { URI(url).host }.getOrNull()?.removePrefix("www.") ?: url
