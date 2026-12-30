// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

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
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SourceLink
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.WordsOut
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import dev.quantumbagel.autobahn.assistant.web.ScoreText
import dev.quantumbagel.autobahn.assistant.web.SummaryText
import dev.quantumbagel.autobahn.assistant.web.WebTimes
import dev.quantumbagel.autobahn.assistant.web.WebTimes.known
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset

private const val WEB_PAGE = "web_page"
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

private fun ResultItem.text(field: String): String? = (fields[field] as? JsonPrimitive)?.contentOrNull

private fun String.cut(most: Int): String = if (length <= most) this else take(most).substringBeforeLast(' ') + "\u2026"

/** An address the person gives. */
internal object PersonLinks {
    private val AROUND = "\"'()<>[]\u00ab\u00bb\u201c\u201d\u201e\u2018\u2019,;:!?.".toCharArray()

    private class Address(val url: String, val key: String)

    /**
     * [link] as an address, if it is, whole, one of the person's [words]. One with something added to it is not: that is how
     * private words would get out.
     */
    fun said(link: String, words: String): String? {
        val asked = address(link) ?: return null
        return asked.url.takeIf { words.split(Regex("\\s+")).any { address(it)?.key == asked.key } }
    }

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
internal class WebSource(
    val id: String, val url: String, val title: String, val text: String, val published: Long?, updated: Long? = null,
) {
    val site: String get() = siteOf(url)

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
            (listOfNotNull(title, item.text("snippet"), page?.about) + page?.paragraphs.orEmpty()).joinToString("\n"),
            (page?.publishedAtMs ?: WebTimes.parse(item.text("published")))?.known(nowMs), page?.updatedAtMs?.known(nowMs),
        )
    }

    /** Every other page this conversation still has. */
    fun others(selection: SelectionView, than: WebSource, nowMs: Long): List<WebSource> =
        selection.recentSets.flatMap { it.items }.filter { it.kind == WEB_PAGE && it.id != than.id }.distinctBy { it.id }.map { of(it, nowMs) }

    private companion object {
        const val MOST = 4
        const val KEPT_MS = 15 * 60_000L
    }
}

/** What a result says of a page's time: when, and how long ago that is, so that a model doesn't have to work it out. */
private fun time(ms: Long?, nowMs: Long): Map<String, JsonElement> = mapOf("age" to JsonPrimitive(ms?.let { WebTimes.age(it, nowMs) } ?: "unknown")) +
        if (ms == null) emptyMap() else mapOf("published" to JsonPrimitive(WebTimes.written(ms)))

private fun dated(site: String, ms: Long?, nowMs: Long) = if (ms == null) site else "$site \u00b7 ${WebTimes.age(ms, nowMs)} ago"

private fun action(label: String, tool: String, id: String, vararg more: Pair<String, JsonElement>) =
    CardAction(label, tool, JsonObject(mapOf<String, JsonElement>("page" to JsonPrimitive(id)) + more))

private fun read(id: String) = action("Read", "web_read", id)

/** What a card about a page offers: to open it, or, on a display where that can't be done, to read it right there. */
private fun PageOpener?.button(id: String, instead: CardAction? = read(id)): CardAction? =
    if (this == null || off() != null) instead else action("Open", "web_open", id)

private val PAGE = Param("page", ParamType.STRING, "Which result.", required = false, ref = RefKind.PAGE)
private val LINK = Param("link", ParamType.STRING, "Instead of page: a web address the person said, exactly.", required = false)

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
            ?: Wanted.None("Only a page that was found, or a link the person gave in this request, can be opened. Nothing was opened.")

        else -> Wanted.None("Which page? Search first, or ask the person for a link.")
    }
}

/** Current web results: title, URL, snippet and time, with sources. Page text is untrusted data. */
class WebSearchTool(private val port: WebSearchPort) : Tool {
    override val name = "web_search"
    override val plain = PlainWords.search("The web was searched.", "searching the web")
    override val outsideText = OutsideText.PAGE
    override val wordsOut = WordsOut("Search the web for", "query", "site")
    override val description =
        "Search the web for what is current or changes: news, scores, events, prices, facts you aren't sure of."
    override val guidance =
        "If it is about now or lately, set news or days. If nothing answers it, try other words, at most twice. Then say you couldn't find it, and don't guess."
    override val params = listOf(
        Param("query", ParamType.STRING, "What to search for."),
        Param("news", ParamType.BOOLEAN, "Only news.", required = false),
        Param("days", ParamType.INTEGER, "Nothing older than this many days.", required = false),
        Param("site", ParamType.STRING, "Only this site, such as example.com.", required = false),
        Param("country", ParamType.STRING, "Two letters, for results from there first.", required = false),
        Param("limit", ParamType.INTEGER, "1 to 8, default 5.", required = false),
    )
    override val capability = ToolCapability.WEB_SEARCH
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("published", "age", "count", "searched_at_ms")
    override val outsideFields = setOf("title", "url", "snippet")
    override val ownMessages = true

    override fun availability(): Availability =
        if (port.available) Availability.Available else Availability.Unavailable(
            "No web search service is set up. One can be added in Assistant settings, Search.",
        )

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val limit = (args.long("limit") ?: 5).toInt().coerceIn(1, 8)
        val days = args.long("days")?.coerceIn(1, 3650)?.toInt()
        val site = args.string("site")
        val host = site?.lowercase()?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")?.takeIf(HOST::matches)
        // A site that is only named, such as "the city's paper", is one more word to search for.
        val query = listOfNotNull(args.string("query").orEmpty(), site.takeIf { host == null }).joinToString(" ")
        val scope = SearchScope(args.bool("news") == true, days, host, args.string("country")?.uppercase()?.takeIf(COUNTRY::matches))
        return when (val r = port.search(query, limit, scope)) {
            is WebSearchResponse.Unavailable -> ctx.result(
                this,
                ResultStatus.UNAVAILABLE,
                "Web search isn't available. ${sentenceOf(r.reason)}",
                verified = false,
                unverifiedReason = sentenceOf(r.reason)
            )

            is WebSearchResponse.Results -> found(r, limit, days, ctx)
        }
    }

    private fun found(r: WebSearchResponse.Results, limit: Int, days: Int?, ctx: ToolContext): ToolResult {
        val now = ctx.nowMs
        val hits = r.hits.map { it to it.publishedAtMs?.known(now) }
            // Not every service can leave out what is too old. A day more, since pages often have only the day.
            .filter { (_, at) -> at == null || days == null || at >= now - (days + 1) * DAY_MS }.take(limit)
        val items = hits.map { (hit, at) -> item(hit, at, now) }
        // Who says so and when comes first: the car has room for one line. A press reads the page, for whoever can't or won't say it.
        val rows = hits.zip(items) { (hit, at), item ->
            Row(hit.title, listOf(dated(siteOf(hit.url), at, now), hit.snippet).filter { it.isNotBlank() }.joinToString("\n"), item.id, action = read(item.id))
        }
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            "${items.size} web results.",
            items = items,
            facts = mapOf(
                "count" to JsonPrimitive(items.size),
                "searched_at_ms" to JsonPrimitive(r.retrievedAtMs)
            ),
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
    }
}

/** The text of one page that was found or that the person gave the address of. */
internal class WebReadTool(private val port: WebPagePort, private val sources: WebSources, private val opener: PageOpener?) : Tool {
    override val name = "web_read"
    override val group = ToolGroup.WEB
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
        val text = read.page.paragraphs.filter { it.isNotBlank() }
        if (text.isEmpty()) return nothing("it has no text")
        val now = ctx.nowMs
        val lead = lead(read.page)
        val whole = text.filter { it != read.page.title }.joinToString("\n").cut(MOST_SHOWN)
        val shown = if (all) whole.ifEmpty { lead } else lead
        sources.keep(page.id, read.page, now)
        val (part, words) = excerpt(text, args.string("about"))
        val title = read.page.title ?: page.item?.text("title") ?: siteOf(read.page.url)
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
    private fun lead(page: WebPage): String {
        page.about?.takeIf { it.length >= SHORTEST_LEAD }?.let { return it.cut(MOST_LEAD) }
        val first = StringBuilder()
        for (p in page.paragraphs) {
            if (first.length >= SHORTEST_LEAD) break
            if (p != page.title) first.append(if (first.isEmpty()) "" else "\n").append(p)
        }
        return first.toString().ifEmpty { page.paragraphs.first() }.cut(MOST_LEAD)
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

/** Shows a page in a browser window. */
internal class WebOpenTool(private val opener: PageOpener, private val lock: PhoneLockPort) : Tool {
    override val name = "web_open"
    override val group = ToolGroup.WEB
    override val plain = PlainWords("The page was handed to the browser.", "opening a web page")
    override val outsideText = OutsideText.NAMES
    override val description = "Show a page that was found, or a link the person gave, in a browser window. Only when they ask to see it."
    override val params = listOf(PAGE, LINK)
    override val capability = ToolCapability.WEB_PAGES
    override val sensitivity = Sensitivity.CHANGE
    override val repeatable = true
    override val ownMessages = true

    override fun availability(): Availability = opener.off()?.let(Availability::Unavailable) ?: Availability.Available

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val page = when (val w = wanted(args, ctx)) {
            is Wanted.None -> return ctx.result(this, ResultStatus.REJECTED, w.why)
            is Wanted.Page -> w
        }
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "Nothing was opened. ${it.todo}, then ask again.", facts = it.fact()) }
        return when (val r = opener.open(page.url)) {
            is PageOpening.HandedOver -> ctx.result(
                this, ResultStatus.OK, "The page went to ${r.browser}, in its window.", verified = false,
                unverifiedReason = "Autobahn can't see whether it loaded.", outsideWords = true,
            )

            is PageOpening.NotOpened -> ctx.result(this, ResultStatus.UNAVAILABLE, "The page wasn't opened. ${sentenceOf(r.reason)}", outsideWords = true)
        }
    }
}

/** What the tools that show something from pages have in common: the pages it is from. */
private fun source(args: ToolArgs, name: String, sources: WebSources, nowMs: Long): WebSource? =
    args.item(name)?.item?.takeIf { it.kind == WEB_PAGE }?.let { sources.of(it, nowMs) }

/** The longer answer, on the screen. Its numbers and quotes have to stand in the pages it names. */
internal class WebAnswerTool(private val sources: WebSources, private val opener: PageOpener?) : Tool {
    override val name = "web_answer"
    override val group = ToolGroup.WEB
    override val plain = PlainWords("The answer is on the screen.", "showing an answer")
    override val outsideText = OutsideText.PAGE
    override val description = "Show a longer answer or a summary from pages on the screen. Then say only its gist, in one or two sentences."
    override val params = listOf(
        Param("text", ParamType.STRING, "Up to 100 words, only what these pages say."),
        Param("source", ParamType.STRING, "The page it is from.", ref = RefKind.PAGE),
        Param("source_2", ParamType.STRING, "Another page it is from.", required = false, ref = RefKind.PAGE),
    )
    override val capability = ToolCapability.WEB_PAGES
    override val sensitivity = Sensitivity.READ
    override val ownMessages = true

    override fun told(result: ToolResult): String = (result.card?.shape as? Card.Text)?.text ?: result.message

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val now = ctx.nowMs
        val from = listOfNotNull(source(args, "source", sources, now), source(args, "source_2", sources, now)).distinctBy { it.id }
        fun not(why: String, outside: Boolean = false) = ctx.result(this, ResultStatus.EMPTY, "Nothing was shown. $why", outsideWords = outside)
        if (from.isEmpty()) return not("Name a page that was found.")
        val text = args.string("text").orEmpty()
        if (text.length > MOST_CHARS) return not("It is too long.")
        val days = (listOf(now) + from.mapNotNull { it.asOf }).map { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC) }
        val wrong = SummaryText.unfounded(
            text, from.joinToString("\n") { it.text }, days.flatMap { listOf(it.year, it.monthValue, it.dayOfMonth) }.map(Int::toString).toSet(),
        )
        if (wrong.isNotEmpty()) return not("The pages don't have this: ${wrong.take(5).joinToString(", ").cut(200)}.", outside = true)
        val one = from.singleOrNull()
        return ctx.result(
            this, ResultStatus.OK, "The answer is on the screen.", sources = from.map { SourceLink(it.url, it.title) },
            card = Card(
                one?.title?.cut(200) ?: "From ${from.size} pages", Card.Text(text),
                source = from.joinToString(", ") { it.site }, asOfMs = from.mapNotNull { it.asOf }.minOrNull(),
                note = if (one != null) "Summed up by the assistant." else from.joinToString("\n") { "\u201c${it.title.cut(80)}\u201d, ${dated(it.site, it.asOf, now)}" },
                action = one?.let { opener.button(it.id) },
            ),
        )
    }

    private companion object {
        const val MOST_CHARS = 1_200
    }
}

/** A score on the screen, only where a page says just that and no other page says something else. */
internal class WebScoreTool(private val sources: WebSources, private val opener: PageOpener?) : Tool {
    override val name = "web_score"
    override val group = ToolGroup.WEB
    override val plain = PlainWords("The score is on the screen.", "showing a score")
    override val outsideText = OutsideText.PAGE
    override val description = "Show a game's score on the screen, as one page has it. Then say it in one sentence. Not for a game that hasn't begun."
    override val params = listOf(
        Param("source", ParamType.STRING, "The page with the score.", ref = RefKind.PAGE),
        Param("side", ParamType.STRING, "One side, named as on the page."),
        Param("points", ParamType.INTEGER, "Its score."),
        Param("other_side", ParamType.STRING, "The other side, named as on the page."),
        Param("other_points", ParamType.INTEGER, "Its score."),
        Param("progress", ParamType.STRING, "If it is still going on: how far, in the page's words.", required = false),
    )
    override val capability = ToolCapability.WEB_PAGES
    override val sensitivity = Sensitivity.READ
    override val ownMessages = true

    override fun told(result: ToolResult): String {
        val sides = (result.card?.shape as? Card.Facts)?.large ?: return result.message
        return "${sides.joinToString(", ") { "${it.label} ${it.value}" }}."
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val now = ctx.nowMs
        fun not(why: String, outside: Boolean = false) =
            ctx.result(this, ResultStatus.EMPTY, "No score was shown. $why Tell the person what the pages do say.", outsideWords = outside)

        val from = source(args, "source", sources, now) ?: return not("Name a page that was found.")
        val side = args.string("side").orEmpty().cut(MOST_NAME)
        val other = args.string("other_side").orEmpty().cut(MOST_NAME)
        val points = args.long("points")!!.toInt() to args.long("other_points")!!.toInt()
        fun Set<ScoreText.Score>.named() = filter { it.first to it.second == points }

        val here = ScoreText.find(from.text, side, other)
        val score = here.named().let { all -> all.firstOrNull { it.state == ScoreText.State.FINAL } ?: all.firstOrNull { it.state != null } ?: all.firstOrNull() }
            ?: return not("That page doesn't clearly say so. If the score is on it, name both sides as it does, or read it first.")
        val final = score.state == ScoreText.State.FINAL
        // A report of the whole game has the scores on the way, too.
        val open = here.filter { it.first to it.second != points && (!final || it.state == ScoreText.State.FINAL) }
        if (open.isNotEmpty()) return not("That page has more than one score for them.")
        sources.others(ctx.selection, from, now).firstOrNull { differs(it, from, side, other, points, final) }
            ?.let { return not("Another page, ${it.site}, has another score for them.", outside = true) }
        val at = from.asOf
        val live = score.state == ScoreText.State.LIVE
        if (live && at == null) return not("The game was going on, and the page doesn't say when.")
        if (live && now - at!! > LONGEST_GAME_MS) return not("The page is ${WebTimes.age(at, now)} old and the game was still going on then. Look for the result.")
        val progress = args.string("progress")?.takeIf { live && it.length <= MOST_NAME && ScoreText.says(from.text, it) }
        val state = when {
            final -> "Final"
            live -> listOfNotNull("Going on", progress).joinToString(", ")
            else -> "Not on the page"
        }
        return ctx.result(
            this, ResultStatus.OK, "The score is on the screen.", sources = listOf(SourceLink(from.url, from.title)),
            card = Card(
                "Score", Card.Facts(listOf(Fact("${points.first}", side), Fact("${points.second}", other)), listOf(Fact(state, "State of the game"))),
                source = from.site, asOfMs = at,
                note = if (at == null) "The page gives no date." else "It may have changed since.".takeIf { !final },
                action = opener.button(from.id), about = "score:" + listOf(side, other).map { it.lowercase() }.sorted().joinToString(":"),
            ),
        )
    }

    /** Whether [page] has another score for the same game, as far as its date tells. */
    private fun differs(page: WebSource, from: WebSource, side: String, other: String, points: Pair<Int, Int>, final: Boolean): Boolean {
        val there = ScoreText.find(page.text, side, other)
        if (there.isEmpty() || there.any { it.first to it.second == points }) return false
        val (theirs, ours) = (page.asOf ?: return true) to (from.asOf ?: return true)
        val earlierGame = ours - theirs > EARLIER_GAME_MS
        val onTheWay = final && theirs <= ours && there.all { it.state == ScoreText.State.LIVE }
        return !earlierGame && !onTheWay
    }

    private companion object {
        const val MOST_NAME = 60
        const val LONGEST_GAME_MS = 5 * HOUR_MS
        const val EARLIER_GAME_MS = 36 * HOUR_MS
    }
}
