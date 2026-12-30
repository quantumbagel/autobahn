// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.Today
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.ResultSet
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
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
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.dayWord
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.time.DayOfWeek
import java.util.Locale

/** Structured opening hours to and from JSON, and "open on a day", computed by code. */
object PlaceHours {
    enum class OnDay { OPEN, CLOSED, UNKNOWN }

    fun status(hours: WeeklyHours?, day: DayOfWeek): OnDay = when (hours?.on(day)) {
        null -> OnDay.UNKNOWN
        DayHours.Closed -> OnDay.CLOSED
        is DayHours.Open -> OnDay.OPEN
    }

    /** The same at one [minute] of [day]. The night before can still be going on. */
    fun statusAt(hours: WeeklyHours?, day: DayOfWeek, minute: Int): OnDay {
        fun open(on: DayOfWeek, at: Int) = (hours?.on(on) as? DayHours.Open)?.intervals.orEmpty().any { at >= it.opensMin && at < it.closesMin }
        return if (open(day, minute) || open(day.minus(1), minute + 1_440)) OnDay.OPEN else if (status(hours, day) == OnDay.UNKNOWN) OnDay.UNKNOWN else OnDay.CLOSED
    }

    fun clock(minutes: Int): String = String.format(Locale.ROOT, "%02d:%02d", (minutes / 60) % 24, minutes % 60) +
            if (minutes >= 1440) "+1" else ""

    fun parseClock(text: String): Int? {
        val m = Regex("(\\d{1,2}):(\\d{2})(\\+1)?").matchEntire(text.trim()) ?: return null
        val hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toInt()
        // Both 26:00 and 02:00+1 are valid closing times; never normalize malformed minutes.
        if (minute > 59) return null
        val minutes = hour * 60 + minute + if (m.groupValues[3].isNotEmpty()) 1440 else 0
        return minutes.takeIf { it <= 2880 }
    }

    fun toJson(hours: WeeklyHours?): JsonObject = JsonObject(
        DayOfWeek.entries.associate { day ->
            day.name.lowercase() to when (val h = hours?.on(day)) {
                null -> obj("status" to "unknown")
                DayHours.Closed -> obj("status" to "closed")
                is DayHours.Open -> obj(
                    "status" to "open",
                    "intervals" to h.intervals.map {
                        obj(
                            "opens" to clock(it.opensMin),
                            "closes" to clock(it.closesMin)
                        )
                    },
                )
            }
        },
    )

    /**
     * Reads hours written by [toJson] (or by a places service in the same shape), **one weekday at a time**: a weekday that
     * is missing or cannot be read (an interval that is not a pair of clock times, closes before it opens, or is out of
     * range) is *unknown* (absent from the result), and every other weekday survives. Nothing is assumed about a bad day, and
     * one bad interval makes its whole day unknown rather than leaving the rest of that day looking complete. Null only when
     * [json] is not an object at all.
     */
    fun fromJson(json: JsonElement?): WeeklyHours? {
        val o = json as? JsonObject ?: return null
        val days = HashMap<DayOfWeek, DayHours>()
        for (day in DayOfWeek.entries) {
            val d = o[day.name.lowercase()] as? JsonObject ?: continue
            val parsed = try {
                dayFrom(d)
            } catch (e: IllegalArgumentException) {
                null // an interval the model class refuses (closes before it opens, past 02:00 the next day, ...)
            }
            if (parsed != null) days[day] = parsed
        }
        return WeeklyHours(days)
    }

    /** One weekday, or null when it is unknown or unreadable. May throw [IllegalArgumentException] for a bad interval. */
    private fun dayFrom(d: JsonObject): DayHours? = when ((d["status"] as? JsonPrimitive)?.content) {
        "closed" -> DayHours.Closed
        "open" -> {
            val raw = d["intervals"] as? JsonArray
            val intervals = raw?.map { i ->
                val io = i as? JsonObject ?: return null
                val opens = (io["opens"] as? JsonPrimitive)?.content?.let(::parseClock) ?: return null
                val closes = (io["closes"] as? JsonPrimitive)?.content?.let(::parseClock) ?: return null
                OpenInterval(opens, closes)
            }
            if (intervals.isNullOrEmpty()) null else DayHours.Open(intervals)
        }

        else -> null
    }

    fun parseDay(text: String?, today: Today): DayOfWeek? = when (val t = text?.trim()?.lowercase()) {
        null, "" -> null
        "today" -> today.weekday()
        "tomorrow" -> today.weekday().plus(1)
        else -> DayOfWeek.entries.firstOrNull { it.name.lowercase() == t || it.name.lowercase().take(3) == t }
    }

    val DAY_WORDS: List<String> = DayOfWeek.entries.map { it.name.lowercase() } + listOf("today", "tomorrow")
}

/** The site an address belongs to, as a person would name it. */
internal fun siteOf(url: String): String = runCatching { URI(url).host }.getOrNull()?.removePrefix("www.") ?: url

private fun PlacesPort.availability(): Availability = if (available) Availability.Available else Availability.Unavailable(
    "No places service is set up. One can be added in Assistant settings, Search.",
)

/**
 * Places with structured opening hours per weekday. "Open on a day" is computed here from the hours; a place without
 * hours for that day is reported as unknown (listed separately), never assumed open or closed.
 */
class PlacesSearchTool(
    private val port: PlacesPort,
    private val today: Today,
    private val here: HerePort? = null,
    /** Shows a search on the map, which knows where the person is, where Autobahn can't search itself. */
    private val map: NavigationPort? = null,
    private val lock: PhoneLockPort = PhoneLockPort { null },
) : Tool {
    override val name = "places_search"
    override val plain = PlainWords.search("Places were searched.", "searching for places") {
        "The map app got the search. What it found is on the map.".takeIf { _ -> SHOWN_ON_MAP in it.facts }
    }
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val wordsOut = WordsOut("Search for places:", "query", "near")
    override val description =
        "Find places (parks, shops, gas stations...) with their address, opening hours per weekday and source. Without a places service it shows the search on the map."
    override val params = listOf(
        Param("query", ParamType.STRING, "What kind of place or its name."),
        Param("near", ParamType.STRING, "A city or area, or $ME for around the person, also when they name none.", required = false),
        Param("on_route", ParamType.BOOLEAN, "true if it should be on the way.", required = false),
        Param(
            "open_on",
            ParamType.STRING,
            "Keep only places known to be open on this day, or now. Those with unknown hours are listed apart.",
            required = false,
            allowed = PlaceHours.DAY_WORDS + NOW
        ),
        Param("limit", ParamType.INTEGER, "1 to 10, default 5.", required = false),
    )
    override val capability = ToolCapability.PLACES
    override val sensitivity get() = if (port.available) Sensitivity.READ else Sensitivity.CHANGE
    override val ownFields = setOf(
        "hours", "latitude", "longitude", "day", "open_on_day", "opens_at", "closes_at", "count", "searched_at_ms", "open_on",
        "excluded_closed_ids", "hours_unknown_ids", "around_person", SHOWN_ON_MAP,
    )
    override val outsideFields = setOf("name", "address", "source", "category", "app")
    override val ownMessages = true
    override val guidance =
        "Use only the requested search terms and named area. Cite sources. These are regular hours, not holiday guarantees. Don't search again for a follow-up about the same places."

    override fun availability(): Availability =
        if (!port.available && map?.available == true) Availability.Available else port.availability()

    override fun changed(result: ToolResult): Boolean = SHOWN_ON_MAP in result.facts

    private fun onMap(args: ToolArgs) =
        listOfNotNull(args.string("query"), args.string("near")?.takeUnless { it.lowercase() in AROUND_ME }).joinToString(" near ")

    /**
     * The map app looks for it, around where the person is if they named no place. It counts like a preview of a route. While one runs, nobody can tell
     * what that app does with it, which is said.
     */
    private suspend fun showOnMap(args: ToolArgs, ctx: ToolContext, why: String): ToolResult {
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "$why ${it.todo}, then ask again to see the search on the map.", facts = it.fact()) }
        val words = onMap(args)
        val runs = map?.routeRunning == true
        val question = "Search the map for $words? " + if (runs) "This can end the route you are on." else "No route is started."
        if (!ctx.confirm(Consequence(ConsequenceKind.START_NAVIGATION, question, askedFor = ctx.said(args.string("query"))))) {
            return ctx.result(this, ResultStatus.DECLINED, "Not confirmed. The map stays as it is.")
        }
        return when (val r = map?.navigate(NavDestination(null, words, null, null, null), preview = true) ?: NavigationResponse.Unavailable("there is no map app")) {
            is NavigationResponse.Unavailable -> ctx.result(
                this, ResultStatus.UNAVAILABLE, "$why The map couldn't show it either: ${r.reason}.", verified = false, unverifiedReason = r.reason, outsideWords = true,
            )

            is NavigationResponse.Requested -> ctx.result(
                this, ResultStatus.OK, "$why So I opened \"$words\" as a search in ${r.app}. Choose one there." + if (runs) " If that ended your route, ask me to start it again." else "",
                verified = false,
                unverifiedReason = "I can't see what ${r.app} found.",
                facts = mapOf(SHOWN_ON_MAP to JsonPrimitive(true), "app" to JsonPrimitive(r.app)), outsideWords = true,
            )
        }
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (!port.available) return showOnMap(args, ctx, "No places service is set up.")
        val limit = (args.long("limit") ?: 5).toInt().coerceIn(1, 10)
        val openNow = args.string("open_on")?.lowercase() == NOW
        val day = if (openNow) today.weekday() else PlaceHours.parseDay(args.string("open_on"), today)
        val area = args.string("near")?.takeUnless { it.lowercase() in AROUND_ME }
        val onRoute = args.bool("on_route") == true
        // The position goes to the service only if they want what is near them.
        val around = if (area != null || !onRoute && args.string("near") == null) null else here.look(ctx, precise = false)
        if (around is Here.Unknown) {
            val why = "${around.why.words} "
            return if (map?.available == true && ctx.said(args.string("query"))) showOnMap(args, ctx, why.trim())
            else ctx.result(this, ResultStatus.UNAVAILABLE, "${why}Or name a town.", verified = false, unverifiedReason = around.why.words)
        }
        val position = around as? Here.At
        val response = port.search(args.string("query").orEmpty(), area, maxOf(limit * 3, 10), position, openNow)
        val r = when (response) {
            is PlacesResponse.Unavailable -> return ctx.result(
                this,
                ResultStatus.UNAVAILABLE,
                "Places search isn't available. ${sentenceOf(response.reason)}",
                verified = false,
                unverifiedReason = sentenceOf(response.reason)
            )

            is PlacesResponse.Results -> response
        }
        val minute = if (openNow) today.minuteOfDay() else null
        val byStatus = r.places.groupBy {
            if (day == null) PlaceHours.OnDay.OPEN else if (minute != null) PlaceHours.statusAt(it.hours, day, minute) else PlaceHours.status(it.hours, day)
        }
        val kept = byStatus[PlaceHours.OnDay.OPEN].orEmpty().take(limit)
        val closed = byStatus[PlaceHours.OnDay.CLOSED].orEmpty()
        val unknown = byStatus[PlaceHours.OnDay.UNKNOWN].orEmpty()
        val items = kept.map { item(it, day) }
        val facts = linkedMapOf<String, JsonElement>(
            "count" to JsonPrimitive(items.size),
            "searched_at_ms" to JsonPrimitive(r.retrievedAtMs),
        )
        val dataFacts = linkedMapOf<String, JsonElement>("service" to JsonPrimitive(r.service.take(80)))
        if (day != null) {
            facts["open_on"] = JsonPrimitive(day.name.lowercase())
            facts["excluded_closed_ids"] = JsonArray(closed.map { JsonPrimitive(placeId(it.id)) })
            facts["hours_unknown_ids"] = JsonArray(unknown.map { JsonPrimitive(placeId(it.id)) })
            if (unknown.isNotEmpty()) {
                dataFacts["hours_unknown"] = JsonArray(unknown.map { obj("id" to placeId(it.id), "name" to it.name) })
            }
        }
        if (position != null) facts["around_person"] = JsonPrimitive(true)
        val dayWords = if (openNow) " open now" else day?.let { " open on ${dayWord(it.name.lowercase())}" } ?: ""
        val extra = buildList {
            if (closed.isNotEmpty()) add(" ${closed.size} closed ${if (openNow) "now" else "that day"} and left out.")
            if (unknown.isNotEmpty()) add(" ${unknown.size} with unknown hours ${if (openNow) "" else "that day "}listed separately.")
            if (onRoute && position != null) add(" They are near where you are now. I can't check which ones are on your route.")
        }.joinToString("")
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            "${items.size} places$dayWords.$extra",
            items = items, facts = facts, dataFacts = dataFacts,
            sources = kept.map { SourceLink(it.sourceUrl) },
            selectable = true,
            card = Card(
                "Places", Card.Rows(kept.zip(items) { place, item -> row(place, item.id, day) }), source = r.service, asOfMs = r.retrievedAtMs,
            ),
        )
    }

    private fun row(p: PlaceRecord, id: String, day: DayOfWeek?): Row {
        val hours = (day?.let { p.hours?.on(it) } as? DayHours.Open)?.let { "${PlaceHours.clock(it.opensMin)}-${PlaceHours.clock(it.closesMin)}" }
        return Row(p.name, listOfNotNull(p.address.ifBlank { null }, hours).joinToString(" \u00b7 ").ifEmpty { null }, id, siteOf(p.sourceUrl))
    }

    private fun item(p: PlaceRecord, day: DayOfWeek?): ResultItem {
        val fields = linkedMapOf<String, JsonElement>(
            "name" to JsonPrimitive(p.name),
            "address" to JsonPrimitive(p.address),
            "source" to JsonPrimitive(p.sourceUrl),
            "hours" to PlaceHours.toJson(p.hours),
        )
        p.category?.let { fields["category"] = JsonPrimitive(it) }
        if (p.latitude != null && p.longitude != null) {
            fields["latitude"] = JsonPrimitive(p.latitude)
            fields["longitude"] = JsonPrimitive(p.longitude)
        }
        if (day != null) {
            fields["day"] = JsonPrimitive(day.name.lowercase())
            val open = p.hours?.on(day) as? DayHours.Open
            fields["open_on_day"] = JsonPrimitive(PlaceHours.status(p.hours, day).name.lowercase())
            open?.let {
                fields["opens_at"] = JsonPrimitive(PlaceHours.clock(it.opensMin))
                fields["closes_at"] = JsonPrimitive(PlaceHours.clock(it.closesMin))
            }
        }
        val id = placeId(p.id)
        return ResultItem(id = id, kind = "place", fields = fields)
    }

    private companion object {
        const val ME = "me"
        const val NOW = "now"
        const val SHOWN_ON_MAP = "shown_on_map"

        /** What a model may put where a town belongs. */
        val AROUND_ME = setOf(ME, "here", "nearby", "near me", "my location", "current location", "around me", "my current location", "close by")
    }
}

/** Reuse the selected result, including split shifts, without sending another query or changing the list. */
class PlaceHoursTool(private val port: PlacesPort, private val today: Today) : Tool {
    override val name = "place_hours"
    override val group = ToolGroup.PLACES
    override val plain = PlainWords("The opening hours were looked up.", "looking up opening hours")
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description = "Read one found place's regular opening hours, with breaks."
    override val params = listOf(
        Param("place", ParamType.STRING, "The place.", ref = RefKind.ITEM),
        Param("day", ParamType.STRING, "Default: the search day, otherwise today.", required = false, allowed = PlaceHours.DAY_WORDS),
    )
    override val capability = ToolCapability.PLACES
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("place_id", "day", "hours", "searched_at_ms")
    override val ownMessages = true

    override fun availability(): Availability = port.availability()

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val target = args.item("place")?.takeIf { it.item.kind == "place" && it.set.tool == "places_search" }
            ?: return ctx.result(this, ResultStatus.REJECTED, "Choose a place from the search results first.")
        val item = target.item
        val day = PlaceHours.parseDay(args.string("day") ?: (item.fields["day"] as? JsonPrimitive)?.content, today)
            ?: today.weekday()
        val hours = PlaceHours.fromJson(item.fields["hours"])
        val name = day.name.lowercase()
        val schedule = when (val h = hours?.on(day)) {
            null -> "Hours unknown for ${dayWord(name)}."
            DayHours.Closed -> "Normally closed on ${dayWord(name)}."
            is DayHours.Open -> "Regular hours on ${dayWord(name)}: " + h.intervals.sortedBy { it.opensMin }
                .joinToString(", ") { "${PlaceHours.clock(it.opensMin)} to ${PlaceHours.clock(it.closesMin)}" } + "."
        }
        val known = hours?.on(day) != null
        return ctx.result(
            this, if (known) ResultStatus.OK else ResultStatus.EMPTY, schedule,
            verified = known, unverifiedReason = schedule.takeUnless { known },
            facts = mapOf("place_id" to JsonPrimitive(item.id), "day" to JsonPrimitive(name),
                "hours" to PlaceHours.toJson(hours).getValue(name), "searched_at_ms" to JsonPrimitive(target.set.atMs)),
            sources = listOfNotNull((item.fields["source"] as? JsonPrimitive)?.let { SourceLink(it.content) }),
        )
    }
}

/** Compares the places of a result set by their structured hours on one day, in code. */
class PlacesCompareTool(private val port: PlacesPort, private val today: Today) : Tool {
    override val name = "places_compare"
    override val group = ToolGroup.PLACES
    override val plain = PlainWords("The places were compared.", "comparing the places")
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description =
        "Tell which of the found places closes latest or opens earliest. That one is then \"that one\"."
    override val params = listOf(
        Param("by", ParamType.STRING, "What to compare.", allowed = listOf("closes_latest", "opens_earliest")),
        Param(
            "day",
            ParamType.STRING,
            "Default: the search day, otherwise today.",
            required = false,
            allowed = PlaceHours.DAY_WORDS
        ),
        Param("result_id", ParamType.STRING, "Which results, default the current ones.", required = false),
    )
    override val capability = ToolCapability.PLACES
    override val sensitivity = Sensitivity.READ
    override val ownFields =
        setOf("day", "by", "compared_result_id", "ranking", "hours_unknown_ids", "closed_ids", "winner_id")
    override val ownMessages = true

    override fun availability(): Availability = port.availability()

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val requested = args.string("result_id")
        val set: ResultSet = ctx.selection.activeSet
            ?.takeIf { s -> (requested == null || requested == s.resultId) && s.items.any { it.kind == "place" } }
            ?: return ctx.result(this, ResultStatus.REJECTED, "There are no places to compare yet.")
        val places = set.items.filter { it.kind == "place" }
        val day = PlaceHours.parseDay(args.string("day"), today)
            ?: places.firstNotNullOfOrNull { (it.fields["day"] as? JsonPrimitive)?.content }
                ?.let { PlaceHours.parseDay(it, today) }
            ?: today.weekday()
        val latest = args.string("by") != "opens_earliest"
        val known = ArrayList<Pair<ResultItem, Int>>()
        val unknown = ArrayList<ResultItem>()
        val closed = ArrayList<ResultItem>()
        for (p in places) {
            when (val h = PlaceHours.fromJson(p.fields["hours"])?.on(day)) {
                null -> unknown += p
                DayHours.Closed -> closed += p
                is DayHours.Open -> known += p to if (latest) h.closesMin else h.opensMin
            }
        }
        val ranked = if (latest) known.sortedByDescending { it.second } else known.sortedBy { it.second }
        val best = ranked.firstOrNull()?.second
        val winners = ranked.filter { it.second == best }
        val winner = winners.singleOrNull()?.first
        val facts = linkedMapOf<String, JsonElement>(
            "day" to JsonPrimitive(day.name.lowercase()),
            "by" to JsonPrimitive(if (latest) "closes_latest" else "opens_earliest"),
            "compared_result_id" to JsonPrimitive(set.resultId),
            "ranking" to JsonArray(ranked.map {
                obj(
                    "id" to it.first.id,
                    if (latest) "closes_at" to PlaceHours.clock(it.second) else "opens_at" to PlaceHours.clock(it.second)
                )
            }),
            "hours_unknown_ids" to JsonArray(unknown.map { JsonPrimitive(it.id) }),
            "closed_ids" to JsonArray(closed.map { JsonPrimitive(it.id) }),
        )
        winner?.takeIf { unknown.isEmpty() }?.let { facts["winner_id"] = JsonPrimitive(it.id) }
        val message = when {
            unknown.isNotEmpty() -> "I can’t verify a winner. Hours are unknown for ${unknown.size}."
            closed.size == places.size -> "All the listed places are closed on ${dayWord(day.name.lowercase())}."
            winner != null -> "${winner.id} ${if (latest) "closes latest" else "opens earliest"} on ${dayWord(day.name.lowercase())}, at ${
                PlaceHours.clock(
                    best!!
                )
            }."

            winners.size > 1 -> "${winners.size} places tie at ${PlaceHours.clock(best!!)}."
            else -> "No place has known hours on ${dayWord(day.name.lowercase())}."
        }
        return ctx.result(
            this, if (winner != null || winners.size > 1) ResultStatus.OK else ResultStatus.EMPTY, message,
            verified = unknown.isEmpty(),
            unverifiedReason = if (unknown.isEmpty()) null else "Hours are unknown for some places, so they could not be compared.",
            facts = facts, select = winner?.id?.takeIf { unknown.isEmpty() },
            card = winner?.takeIf { unknown.isEmpty() }?.let {
                val what = "${if (latest) "Closes" else "Opens"} on ${dayWord(day.name.lowercase())}"
                Card(ReferenceResolver.label(it), Card.Facts(listOf(Fact(PlaceHours.clock(best!!), what))))
            },
        )
    }

    /** The message has the winner's id for the model. A person reads its name. */
    override fun told(result: ToolResult): String {
        val id = (result.facts["winner_id"] as? JsonPrimitive)?.content ?: return result.message
        return result.card?.let { result.message.replaceFirst(id, it.title) } ?: result.message
    }
}

/**
 * A place id as Autobahn uses it in trusted fields (item ids, facts, the code-written message): the endpoint's id when it
 * is a short plain token, otherwise a stable hash of it, as web ids are. An endpoint-controlled id never carries
 * spaces, instructions or unbounded text into a trusted field (F-28).
 */
internal fun placeId(raw: String): String = if (SAFE_ID.matches(raw)) raw else "place-" + sha(raw)

private val SAFE_ID = Regex("[A-Za-z0-9._:-]{1,64}")
