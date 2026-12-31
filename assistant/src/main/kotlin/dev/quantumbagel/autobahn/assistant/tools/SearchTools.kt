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
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.RoutePort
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
import dev.quantumbagel.autobahn.assistant.tool.dayWord
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.net.URI
import java.time.DayOfWeek
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    "No places service is set up. One can be added in Assistant settings, Search.", where = OwnPage.SEARCH,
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
    private val route: RoutePort? = null,
    private val units: () -> Units = { Units(UnitSystem.METRIC, Locale.ROOT) },
) : Tool {
    override val name = "places_search"
    override val sayings = Sayings(Topic.ROUTES, "Find a gas station near me", "Find coffee on the way")
    override val plain = PlainWords.search("Places were searched.", "searching for places") {
        "The map app got the search. What it found is on the map.".takeIf { _ -> SHOWN_ON_MAP in it.facts }
    }
    override val outsideText = OutsideText.PAGE

    // How far several places are from somebody says where they are.
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE, PrivateData.LOCATION)
    override val wordsOut = WordsOut("Search for places:", "query", "near")
    override val description =
        "Find places (parks, shops, gas stations...) with how far they are, address, opening hours and source. Without a places service it shows the search on the map."
    override val params = listOf(
        Param("query", ParamType.STRING, "What kind of place or its name, in the person's words."),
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
        "excluded_closed_ids", "hours_unknown_ids", "around_person", "distance", "direction", NEAREST, NO_HOURS, SHOWN_ON_MAP,
    )
    override val outsideFields = setOf("name", "address", "source", "category", "app", "area")
    override val ownMessages = true
    override val guidance =
        "Use only the requested search terms and named area. Cite sources. These are regular hours, not holiday guarantees. Don't search again for a follow-up about the same places. Never guess unknown hours. " +
                "If nothing was found, offer to show the search on the map: navigate with mode preview and the words as address."

    override fun availability(): Availability =
        if (!port.available && map?.available == true) Availability.Available else port.availability()

    override fun changed(result: ToolResult): Boolean = SHOWN_ON_MAP in result.facts

    /** The sentences about what is near have the names in them. */
    override fun told(result: ToolResult): String = if (NEAREST in result.facts) result.message else super.told(result)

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
        // Who drives by a route loses it to a search that the model thought of on the way.
        if (!ctx.confirm(Consequence(ConsequenceKind.START_NAVIGATION, question, askedFor = !runs && ctx.said(args.string("query")), always = runs))) {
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

    override suspend fun suggestion(): Suggestion = Suggestion("Find a gas station near me")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (!port.available) return showOnMap(args, ctx, "No places service is set up.")
        val limit = (args.long("limit") ?: 5).toInt().coerceIn(1, 10)
        val openNow = args.string("open_on")?.lowercase() == NOW
        val day = if (openNow) today.weekday() else PlaceHours.parseDay(args.string("open_on"), today)
        val area = args.string("near")?.takeUnless { it.lowercase() in AROUND_ME }
        val onRoute = args.bool("on_route") == true
        // The position goes to the service only if they want what is near them. One that knows no other way takes no town for "here".
        val wantsHere = onRoute || args.string("near") != null || port.needsArea && !IN_TOWN.containsMatchIn(args.string("query").orEmpty())
        val around = if (area != null || !wantsHere) null else here.look(ctx, precise = false)
        if (around is Here.Unknown) {
            val why = "${around.why.words} "
            return if (map?.available == true && ctx.said(args.string("query"))) showOnMap(args, ctx, why.trim())
            else ctx.result(this, ResultStatus.UNAVAILABLE, "${why}Or name a town.", verified = false, unverifiedReason = around.why.words)
        }
        val position = around as? Here.At
        val response = port.search(args.string("query").orEmpty(), area, maxOf(limit * 3, 10), position, openNow, if (onRoute) route?.trip() else null)
        val r = when (response) {
            is PlacesResponse.Unavailable -> return if (map?.available == true && ctx.said(args.string("query"))) showOnMap(args, ctx, "Places search didn't work: ${response.reason}.")
            else ctx.result(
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
        val open = byStatus[PlaceHours.OnDay.OPEN].orEmpty().take(limit)
        val closed = byStatus[PlaceHours.OnDay.CLOSED].orEmpty()
        // Where nobody knows any hours, the places are still worth having, as long as that is said.
        val nobodyKnows = open.isEmpty() && PlaceHours.OnDay.UNKNOWN in byStatus
        val kept = if (nobodyKnows) byStatus.getValue(PlaceHours.OnDay.UNKNOWN).take(limit) else open
        val unknown = if (nobodyKnows) emptyList() else byStatus[PlaceHours.OnDay.UNKNOWN].orEmpty()
        val away = kept.map { p -> position?.let { away(it, p) } }
        val items = kept.zip(away) { p, a -> item(p, day, a) }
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
        r.area?.let { dataFacts["area"] = JsonPrimitive(it) }
        if (r.noHours) facts[NO_HOURS] = JsonPrimitive(true)
        val dayWords = if (nobodyKnows) "" else if (openNow) " open now" else day?.let { " open on ${dayWord(it.name.lowercase())}" } ?: ""
        val near = if (kept.isNotEmpty() && away.all { it != null }) nearest(kept.zip(away.filterNotNull()), dayWords, r.onTheWay) else null
        if (near != null) facts[NEAREST] = JsonPrimitive(true)
        val extra = buildList {
            val whose = if (kept.size == 1) "its" else "their"
            if (nobodyKnows) add(if (r.noHours) " I couldn't look up $whose opening hours just now." else " I don't know $whose hours${if (openNow) "" else " that day"}.")
            if (closed.isNotEmpty()) add(" ${closed.size} closed ${if (openNow) "now" else "that day"} and left out.")
            if (unknown.isNotEmpty()) add(" ${unknown.size} with unknown hours ${if (openNow) "" else "that day "}listed separately.")
            if (onRoute && position != null && kept.isNotEmpty()) add(
                if (r.onTheWay) " They lie towards your destination. I can't check the exact detour."
                else " They are near where you are now. I can't check which ones are on your route.",
            )
            r.doubt?.let { add(" $it.") }
        }.joinToString("")
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            (near ?: if (items.isEmpty() && position != null) "I found nothing like that near you$dayWords." else "${items.size} places$dayWords${r.area?.let { " in $it" }.orEmpty()}.") + extra,
            items = items, facts = facts, dataFacts = dataFacts, outsideWords = near != null || r.area != null || r.doubt != null,
            sources = kept.map { SourceLink(it.sourceUrl) },
            selectable = true,
            card = Card(
                "Places", Card.Rows(kept.indices.map { row(kept[it], items[it].id, day, away[it]) }),
                source = r.credit?.words ?: r.service, sourceUrl = r.credit?.url, asOfMs = r.retrievedAtMs,
            ),
        )
    }

    /** How far a place is, and which way. [direction] is null where the person's own position isn't known well enough to tell. */
    private class Away(val metres: Double, val distance: String, val direction: String?) {
        val words get() = listOfNotNull(distance, direction).joinToString(" ")
    }

    private fun away(from: Here.At, p: PlaceRecord): Away? {
        val lat = p.latitude ?: return null
        val lon = p.longitude ?: return null
        val far = metres(from.latitude, from.longitude, lat, lon)
        return if (far <= from.accuracyM) Away(far, "close by", null) else Away(far, stretch(far, units()), direction(from.latitude, from.longitude, lat, lon))
    }

    /** "The nearest is Marathon, about 0.4 mi south. Then BP, about 0.6 mi east, and Shell, about 1 mi west." In the order of the list. */
    private fun nearest(places: List<Pair<PlaceRecord, Away>>, dayWords: String, onTheWay: Boolean): String {
        val (first, away) = places.first()
        val begins = when {
            onTheWay -> "The first$dayWords is"
            places.all { it.second.metres >= away.metres } -> "The nearest$dayWords is"
            else -> "There is"
        }
        val more = places.drop(1).take(MORE_SAID).joinToString(", and ") { (p, a) -> "${p.name}, ${a.words}" }
        return "$begins ${first.name}, ${away.words}." + if (more.isEmpty()) "" else " Then $more."
    }

    private fun row(p: PlaceRecord, id: String, day: DayOfWeek?, away: Away?): Row {
        val hours = when (val h = p.hours?.on(day ?: today.weekday())) {
            null -> "hours unknown"
            DayHours.Closed -> if (day == null) "closed today" else "closed"
            is DayHours.Open -> if (h.opensMin == 0 && h.closesMin >= 1_440) "open 24 hours"
            else h.intervals.sortedBy { it.opensMin }.joinToString(", ") { "${units().time(it.opensMin % 1_440)} to ${units().time(it.closesMin % 1_440)}" } + if (day == null) " today" else ""
        }
        val far = away?.words?.removePrefix("about ")
        return Row(p.name, listOfNotNull(far, p.address.ifBlank { null }, hours).joinToString(" \u00b7 "), id, siteOf(p.sourceUrl))
    }

    private fun item(p: PlaceRecord, day: DayOfWeek?, away: Away?): ResultItem {
        val fields = linkedMapOf<String, JsonElement>(
            "name" to JsonPrimitive(p.name),
            "source" to JsonPrimitive(p.sourceUrl),
            "hours" to PlaceHours.toJson(p.hours),
        )
        if (p.address.isNotBlank()) fields["address"] = JsonPrimitive(p.address)
        away?.let { fields["distance"] = JsonPrimitive(it.distance) }
        away?.direction?.let { fields["direction"] = JsonPrimitive(it) }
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

        /** A fact, true where the message tells the first places with their names. */
        const val NEAREST = "nearest_told"

        /** A fact, true where the service for opening hours didn't answer. */
        const val NO_HOURS = "hours_not_looked_up"

        /** After the first. A list is no pleasure to hear. */
        const val MORE_SAID = 2

        /** "Gas stations in Columbus": the town is in the words. */
        val IN_TOWN = Regex("(?i)\\S\\s+(?:in|near)\\s+\\S")

        /** What a model may put where a town belongs. */
        val AROUND_ME = setOf(ME, "here", "nearby", "near me", "my location", "current location", "around me", "my current location", "close by")
    }
}

/** Reuse the selected result, including split shifts, without sending another query or changing the list. */
class PlaceHoursTool(private val port: PlacesPort, private val today: Today) : Tool {
    override val name = "place_hours"
    override val group = ToolGroup.PLACES
    override val sayings = Sayings(Topic.ROUTES, "When does it close?")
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
    override val sayings = Sayings(Topic.ROUTES, "Which one closes last?")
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
