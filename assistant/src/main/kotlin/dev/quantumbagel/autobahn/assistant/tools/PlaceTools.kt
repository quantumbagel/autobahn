// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.ParkedCarPort
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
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
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

private val PLACES = ToolGroup(
    "addresses",
    "what the person calls home, work and other places of their own: save, correct, rename or forget one, list them, and where they went lately; where the car is parked",
    results = setOf(SAVED_PLACE),
)

/** The words people call Home and Work by, as a model may pass them. */
private val ROLES = mapOf(
    PlaceRole.HOME to setOf("home", "my home", "house", "my house", "zuhause", "maison", "domicile", "casa", "thuis"),
    PlaceRole.WORK to setOf("work", "my work", "office", "my office", "arbeit", "travail", "bureau", "trabajo", "lavoro", "ufficio", "trabalho", "werk"),
)

private fun roleOf(name: String): PlaceRole? = name.trim().lowercase().let { n -> ROLES.entries.firstOrNull { n in it.value }?.key }

/** As the person is asked about it: "Home, 12 Example Street". */
private fun SavedPlace.whole() = listOfNotNull(name, address?.takeIf { it != name }).joinToString(", ")

/** The places the person keeps, and where they went lately. */
class SavedPlacesTool(private val places: SavedPlacesPort) : Tool {
    override val name = "saved_places"
    override val group = PLACES
    override val sayings = Sayings(Topic.ROUTES, "What places have I saved?")
    override val plain = PlainWords("The saved places were looked up.", "looking at the saved places")
    override val outsideText = OutsideText.KEPT_PLACE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description = "The places the person saved, with their addresses, or the last ones they went to without saving them."
    override val params = listOf(
        Param("which", ParamType.STRING, "saved (default) or recent.", required = false, allowed = listOf("saved", RECENT)),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("role", "count")
    override val outsideFields = setOf("name", "address")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val recent = args.string("which")?.lowercase() == RECENT
        val found = if (recent) places.recent() else places.list()
        val items = found.map { it.item() }
        val message = when {
            found.isEmpty() -> if (recent) "There are no recent places." else "No places are saved yet. You can say, for example, \"Home is\" and the address."
            recent -> if (found.size == 1) "1 recent place:" else "${found.size} recent places:"
            else -> if (found.size == 1) "1 saved place:" else "${found.size} saved places:"
        }
        return ctx.result(
            this, if (found.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK, message, items = items,
            facts = mapOf("count" to JsonPrimitive(found.size)), selectable = found.isNotEmpty(),
            card = Card(
                if (recent) "Recent places" else "Saved places",
                Card.Rows(found.zip(items) { place, item -> Row(place.name, place.address?.takeIf { it != place.name }, item.id) }), about = "places",
            ),
        )
    }

    private fun SavedPlace.item() = ResultItem(
        "saved-" + sha(name), SAVED_PLACE,
        buildMap {
            put("name", JsonPrimitive(name))
            address?.let { put("address", JsonPrimitive(it)) }
            role?.let { put("role", JsonPrimitive(it.name.lowercase())) }
        },
    )

    private companion object {
        const val RECENT = "recent"
    }
}

/**
 * Keeps, corrects, renames and forgets the person's places. It is the only way to do so. An address stays on the phone, where a kept
 * preference would go out with every request. What would be lost is named in the question, and only that is.
 */
class PlaceKeepTool(private val places: SavedPlacesPort, private val here: HerePort?, private val route: RoutePort?) : Tool, TakesBack {
    override val name = "place_keep"
    override val group = PLACES
    override val sayings = Sayings(Topic.ROUTES, "Save this place as Work")
    override val plain = PlainWords("The saved places changed.", "the saved places") {
        when ((it.facts["action"] as? JsonPrimitive)?.content) {
            SAVE -> "The place is saved."
            RENAME -> "The place has its new name."
            FORGET -> "The place is forgotten."
            else -> "The recent places are cleared."
        }.takeIf { _ -> it.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.KEPT_PLACE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE, PrivateData.CALENDAR)
    override val description =
        "Keep the person's places, home and work too. save: under a name, also when they only tell you (\"home is 12 Example Street\") or correct one. rename, forget: a saved place. clear_recent: forget where they went lately. " +
                "Addresses belong here and never in remember_preference. Autobahn asks before anything saved is lost."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(SAVE, RENAME, FORGET, CLEAR_RECENT)),
        Param("name", ParamType.STRING, "home, work, or what the person calls the place. Not for clear_recent.", required = false),
        Param(
            "place", ParamType.STRING, "For save: a found place, the address as the person said it, $HERE for where they are (\"this place\", if none was found), or $DESTINATION for where the route goes.",
            required = false, ref = RefKind.ITEM, orName = true, only = { it.isPlace },
        ),
        Param("new_name", ParamType.STRING, "For rename.", required = false),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("action")
    override val outsideFields = setOf("name", "address")
    override val ownMessages = true

    /** Only the list says what a call would lose, and reading it can take a file. So [execute] asks, about exactly what it has read. */
    override fun assess(args: ToolArgs, ctx: ToolContext) =
        Assessment(noConsequenceBecause = "It asks by itself, once it has read what would be lost.")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = args.string("action")!!.lowercase()
        val facts = mapOf<String, JsonElement>("action" to JsonPrimitive(action))
        return when (action) {
            SAVE -> save(args, ctx, facts)
            RENAME -> rename(args, ctx, facts)
            FORGET -> forget(args, ctx, facts)
            else -> {
                val sure = PlaceIntent.forgetRecent(ctx.userText) ||
                        ctx.confirm(Consequence(ConsequenceKind.FORGET_PLACE, "Forget where you went lately? Your saved places stay."))
                if (sure) end(ctx, places.clearRecent(), "Your recent places are cleared. The saved ones stay.", facts) else declined(ctx, facts)
            }
        }
    }

    /** The last changes that lost nothing, and what each was: a new place, or one with its name before. They hold addresses, so they stay in memory. */
    private val changes = object : LinkedHashMap<String, Pair<SavedPlace, String?>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<SavedPlace, String?>>?) = size > MOST_CHANGES
    }

    /** [now] is what the change left, and [before] its name until then; null: it wasn't there. */
    private fun ToolResult.canGoBack(ctx: ToolContext, now: SavedPlace, before: String? = null): ToolResult {
        if (status != ResultStatus.OK) return this
        changes[ctx.callId] = now to before
        return copy(undo = ctx.callId)
    }

    override suspend fun takeBack(token: String): TakenBack {
        val (place, before) = changes.remove(token) ?: return TakenBack(false, "Your saved places stay as they are.")
        // As it is kept: the app writes Home its own way.
        val now = places.list().firstOrNull { it.name == place.name || place.role != null && it.role == place.role }
            ?.takeIf { it.address == place.address && it.latitude == place.latitude && it.longitude == place.longitude }
        val done = now?.let { if (before == null) places.forget(it) else places.rename(it, before) }
        return if (done == PlaceChange.DONE) TakenBack(true, if (before == null) "The new place is forgotten again." else "The place has its name back.")
        else TakenBack(false, "That place was changed since, so it stays.")
    }

    private fun declined(ctx: ToolContext, facts: Map<String, JsonElement>) =
        ctx.result(this, ResultStatus.DECLINED, "Not confirmed. Your places are as they were.", facts = facts)

    private suspend fun save(args: ToolArgs, ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        val item = args.item("place")?.item
        val said = args.string("place")
        // "This place", with none found or chosen, is the one they are at.
        val where = said?.lowercase()?.takeIf { item == null }?.let { if (ReferenceResolver.saysThis(it)) HERE else it }
        val name = args.string("name") ?: item?.let(ReferenceResolver::label)
            ?: return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "What should the place be called?", facts = facts)
        var what: String? = null
        val to = when {
            item?.nowhere() != null -> return ctx.result(this, ResultStatus.REJECTED, "Nothing was saved. ${item.nowhere()}", facts = facts)
            item?.isPlace == true -> item.destination()!!
            // Also for a song or a message, which is what "that" pointed at.
            where == null -> return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "What is the address of $name?", facts = facts, outsideWords = true)
            where == HERE -> when (val now = here.look(ctx, precise = true)) {
                is Here.At -> NavDestination(null, name, null, now.latitude, now.longitude).also { what = "where you are now as $name" }
                is Here.Unknown -> return ctx.result(this, ResultStatus.UNAVAILABLE, "Nothing was saved. ${now.why.words}", facts = facts)
            }

            where == DESTINATION -> route?.trip() ?: return ctx.result(
                this, ResultStatus.REJECTED, "Nothing was saved. Autobahn didn't start this route, so it doesn't know where it goes. Say the address.", facts = facts,
            )

            else -> NavDestination(null, said, said, null, null)
        }
        val place = SavedPlace(
            // The found place's own name goes with its address: that is what a map app finds it by.
            name, address = to.address ?: to.label.takeIf { to.latitude == null && it != name }, latitude = to.latitude, longitude = to.longitude, role = roleOf(name),
        )
        val losing = places.losing(place)
        // An address that a page or a message brought in must not become where "home" is.
        val unsaid = item?.eventPlace() != null && !item.eventMeant(ctx) || ctx.read.isNotEmpty() && where != null && where != HERE && where != DESTINATION && !ctx.said(said)
        val question = "Save ${what ?: place.whole()}?"
        val asked = if (losing.isEmpty()) Consequence(ConsequenceKind.SAVE_PLACE, question, askedFor = PlaceIntent.save(ctx.userText) && !unsaid)
        else Consequence(
            ConsequenceKind.REPLACE_PLACE, "$question This replaces ${losing.joinToString(" and ") { it.whole() }}, which can't be brought back.", always = unsaid,
        )
        if (!ctx.confirm(asked)) return declined(ctx, facts)
        val named = facts + listOfNotNull("name" to JsonPrimitive(name), place.address?.let { "address" to JsonPrimitive(it) })
        val done = end(
            ctx, places.keep(place, losing), "Saved ${place.whole()}.", named,
            Card(name, Card.Text(place.address ?: "Saved by its position on the map."), about = "places"),
        )
        // What it replaced can't come back, so neither can this go.
        return if (losing.isEmpty()) done.canGoBack(ctx, place) else done
    }

    private suspend fun rename(args: ToolArgs, ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        val place = find(args, places.list()) ?: return unknown(args, ctx, facts)
        val name = args.string("new_name") ?: return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "What should its new name be?", facts = facts)
        val role = when (place.role) {
            PlaceRole.HOME -> " It is still your home."
            PlaceRole.WORK -> " It is still your work."
            null -> ""
        }
        return end(ctx, places.rename(place, name), "\"${place.name}\" is now called \"$name\".$role", facts + ("name" to JsonPrimitive(name)))
            // A place that was only its name keeps that as what the map app looks for, and stays so.
            .let { if (place.address == null && place.latitude == null) it else it.canGoBack(ctx, place.copy(name = name), before = place.name) }
    }

    private suspend fun forget(args: ToolArgs, ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        val kept = find(args, places.list())
        if (kept != null && !ctx.confirm(Consequence(ConsequenceKind.FORGET_PLACE, "Forget ${kept.whole()}? This can't be undone."))) return declined(ctx, facts)
        val place = kept ?: find(args, places.recent()) ?: return unknown(args, ctx, facts)
        return end(ctx, places.forget(place), "Forgot ${place.name}.", facts + ("name" to JsonPrimitive(place.name)))
    }

    /** The one of [all] that the call means. A name that fits several fits none. */
    private fun find(args: ToolArgs, all: List<SavedPlace>): SavedPlace? {
        args.item("place")?.item?.takeIf { it.kind == SAVED_PLACE }?.let { item -> return all.firstOrNull { it.name == ReferenceResolver.label(item) } }
        val name = args.string("name") ?: return null
        val role = roleOf(name)
        return all.firstOrNull { role != null && it.role == role } ?: SavedPlaces.match(name, all).singleOrNull()
    }

    private suspend fun unknown(args: ToolArgs, ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        val name = args.string("name") ?: return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "Which saved place?", facts = facts)
        val all = places.list()
        val fit = SavedPlaces.match(name, all)
        val words = when {
            all.isEmpty() -> "No places are saved."
            fit.isEmpty() -> "No saved place is called \"$name\". There are: ${all.take(MOST_NAMED).joinToString(", ") { it.name }}."
            else -> "Several saved places fit: ${fit.joinToString(", ") { it.name }}. Say which one."
        }
        return ctx.result(this, ResultStatus.REJECTED, words, facts = facts, outsideWords = true)
    }

    private fun end(ctx: ToolContext, done: PlaceChange, words: String, facts: Map<String, JsonElement>, card: Card? = null) = when (done) {
        PlaceChange.DONE -> ctx.result(this, ResultStatus.OK, words, facts = facts, outsideWords = true, card = card)
        PlaceChange.GONE -> ctx.result(this, ResultStatus.REJECTED, "Nothing changed. Your saved places aren't what they were. Ask again.", facts = facts)
        PlaceChange.TAKEN -> ctx.result(this, ResultStatus.REJECTED, "Nothing changed. Another place has that name already.", facts = facts)
        PlaceChange.FULL -> ctx.result(this, ResultStatus.REJECTED, "Nothing was saved. There is no room for another place. Forget one first.", facts = facts)
        PlaceChange.NOT_STORED -> ctx.result(this, ResultStatus.ERROR, "That couldn't be stored. Your saved places are as they were.", facts = facts)
    }

    companion object {
        const val SAVE: String = "save"
        const val RENAME: String = "rename"
        const val FORGET: String = "forget"
        const val CLEAR_RECENT: String = "clear_recent"
        private const val HERE = "here"
        private const val DESTINATION = "destination"
        private const val MOST_NAMED = 12
        private const val MOST_CHANGES = 20
    }
}

/** Which way that is, by the compass. */
internal fun direction(aLat: Double, aLon: Double, bLat: Double, bLon: Double): String {
    val east = (((bLon - aLon + 540) % 360) - 180) * cos(Math.toRadians((aLat + bLat) / 2))
    return COMPASS[(Math.toDegrees(atan2(east, bLat - aLat)) / 45).roundToInt().mod(8)]
}

private val COMPASS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

/** A stretch as a person would say it: "about 300 m". */
internal fun stretch(metres: Double, units: Units): String {
    fun round(value: Double, step: Int) = ((value / step).roundToInt() * step).coerceAtLeast(step)
    val metric = units.system == UnitSystem.METRIC
    return when {
        metric && metres < 1_000 -> "about ${round(metres, if (metres < 200) 10 else 50)} m"
        !metric && metres < 300 -> "about ${round(metres / FOOT, 50)} ft"
        else -> "about ${units.number(metres / 1_000, SignalUnit.KM)} ${units.symbol(SignalUnit.KM)}"
    }
}

private const val FOOT = 0.3048

/** Good to a metre over the few kilometres it is used for. */
fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double =
    hypot((bLat - aLat) * METRES_PER_DEGREE, (((bLon - aLon + 540) % 360) - 180) * METRES_PER_DEGREE * cos(Math.toRadians((aLat + bLat) / 2)))

private const val METRES_PER_DEGREE = 111_195.0

/** [atMs] by the person's clock, with its day where that isn't today. */
internal fun Units.moment(atMs: Long, nowMs: Long, zone: ZoneId): String {
    val at = Instant.ofEpochMilli(atMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val clock = time(at.hour * 60 + at.minute)
    return when (val days = ChronoUnit.DAYS.between(at.toLocalDate(), today)) {
        0L -> "at $clock"
        1L -> "yesterday at $clock"
        in 2L..6L -> "on ${at.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} at $clock"
        else -> "$days days ago"
    }
}

/** Where the car was left: the last spot, noted by the phone when the car said it was parked or its connection ended. */
class ParkedCarTool(
    private val parked: ParkedCarPort,
    private val here: HerePort?,
    private val navigation: NavigationPort?,
    private val lock: PhoneLockPort,
    private val units: () -> Units,
    private val memory: LongTermMemory? = null,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : Tool {
    override val name = "parked_car"
    override val group = PLACES
    override val sayings = Sayings(Topic.ROUTES, "Where did I park?")
    override val plain = PlainWords("The parking spot was looked up.", "the parking spot") {
        when ((it.facts["action"] as? JsonPrimitive)?.content) {
            GO -> "The map app got the way to the car."
            REMEMBER -> "The parking spot is remembered."
            FORGET -> "The parking spot is forgotten."
            else -> null
        }.takeIf { _ -> it.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.NAMES
    override val holds = setOf(PrivateData.LOCATION)
    override val description = "Where the person's car is parked. where: when and how far from here. go: shows the way there on foot. remember: the car is here now. forget: the spot."
    override val params = listOf(
        Param("action", ParamType.STRING, "Default: where.", required = false, allowed = listOf(WHERE, GO, REMEMBER, FORGET)),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("action", "parked", "distance", "sure", "driven_since", "shown")
    override val outsideFields = setOf("app")
    override val ownMessages = true

    private fun action(args: ToolArgs) = args.string("action")?.lowercase() ?: WHERE

    override fun changed(result: ToolResult): Boolean = (result.facts["action"] as? JsonPrimitive)?.content != WHERE

    /** What they had it remember about the spot, such as the level. They mean that, too, and are asked as [ForgetPreferenceTool] asks. */
    private val told = Assessed<Preference>()

    private fun told(): Preference? = runCatching { memory?.view()?.firstOrNull { SPOT.matches(it.key) } }.getOrNull()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment = when (action(args)) {
        GO -> if (NavigationIntent.asked(ctx.userText) || WALK.containsMatchIn(ctx.userText)) Assessment(noConsequenceBecause = "The person asked for the way.")
        else Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, "Show the way to your car in the map app.", always = NavigationIntent.forbidden(ctx.userText)))

        // It is noted anew with every drive. Only a stranger's words could be behind it otherwise.
        FORGET -> told().also { told.put(ctx, it) }?.let {
            Assessment(consequence = Consequence(ConsequenceKind.FORGET_PREFERENCE, "Forget ${it.key}: ${it.value}. This can't be undone."))
        } ?: if (ctx.read.isEmpty()) Assessment(noConsequenceBecause = "The person asked, and the next drive notes a new one.")
        else Assessment(consequence = Consequence(ConsequenceKind.FORGET_PLACE, "Forget where your car is parked?"))

        else -> Assessment(noConsequenceBecause = "It only looks, or notes the last spot, which every drive does.")
    }

    override fun lacks(): Availability.Unavailable? = if (parked.on) null else Availability.Unavailable(OFF, where = OwnPage.SETUP)

    override suspend fun suggestion(): Suggestion? = if (!parked.inCar && parked.spot()?.movedOn == false) Suggestion("Where did I park?", now = true) else null

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = action(args)
        val facts = mapOf<String, JsonElement>("action" to JsonPrimitive(action))
        if (action == FORGET) {
            parked.forget()
            told.take(ctx)?.let { if (it == told()) memory?.forget(it.key) }
            return ctx.result(this, ResultStatus.OK, "The parking spot is forgotten.", facts = facts)
        }
        val spot = parked.spot()
        return when {
            action == REMEMBER -> remember(ctx, facts)
            parked.inCar -> ctx.result(this, ResultStatus.OK, "Your phone is connected to your car right now.", facts = facts)
            spot == null -> ctx.result(
                this, if (parked.on) ResultStatus.EMPTY else ResultStatus.UNAVAILABLE,
                if (parked.on) "No parking spot is known yet. Autobahn notes it the next time you park." else OFF, facts = facts,
            )

            action == GO -> go(ctx, spot, facts)
            else -> where(ctx, spot, facts)
        }
    }

    private suspend fun where(ctx: ToolContext, spot: ParkedSpot, facts: Map<String, JsonElement>): ToolResult {
        val u = units()
        val time = u.moment(spot.atMs, ctx.nowMs, zone())
        val now = here.look(ctx, precise = false)
        // Less than both positions are off by says nothing.
        val far = (now as? Here.At)?.let { metres(it.latitude, it.longitude, spot.latitude, spot.longitude).takeIf { m -> m > it.accuracyM + spot.accuracyM } }
        val distance = far?.let { stretch(it, u) }
        val words = when {
            spot.movedOn -> "I don't know where your car is now. The last spot I have is from ${time.removePrefix("at ")}, and it was driven after that."
            spot.sure -> "You parked $time${distance?.let { ", $it from here" }.orEmpty()}."
            else -> "The connection to your car ended $time${distance?.let { ", $it from here" }.orEmpty()}. It's probably there."
        } + if (spot.accuracyM > ROUGH_M) " The spot can be off by ${stretch(spot.accuracyM, u).removePrefix("about ")}." else ""
        val more = buildMap {
            putAll(facts)
            put("parked", JsonPrimitive(time))
            distance?.let { put("distance", JsonPrimitive(it)) }
            put("sure", JsonPrimitive(spot.sure))
            put("driven_since", JsonPrimitive(spot.movedOn))
        }
        val noted = Fact(time.replaceFirstChar { it.uppercase() }, if (spot.movedOn) "Last known spot" else "Parked")
        return ctx.result(
            this, ResultStatus.OK, words, facts = more,
            card = Card(
                "Your car", Card.Facts(listOfNotNull(distance?.let { Fact(it, "From here") }).ifEmpty { listOf(noted) }, if (distance == null) emptyList() else listOf(noted)),
                action = CardAction("Show the way", name, obj("action" to GO)).takeIf { navigation != null }, about = "parked",
            ),
        )
    }

    private suspend fun remember(ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        if (!parked.on) return ctx.result(this, ResultStatus.UNAVAILABLE, OFF, facts = facts)
        return when (val now = here.look(ctx, precise = true)) {
            is Here.Unknown -> ctx.result(this, ResultStatus.UNAVAILABLE, "The spot wasn't noted. ${now.why.words}", facts = facts)
            is Here.At -> if (parked.keep(now)) ctx.result(this, ResultStatus.OK, "Noted: your car is here.", facts = facts)
            else ctx.result(this, ResultStatus.ERROR, "The spot couldn't be stored.", facts = facts)
        }
    }

    private suspend fun go(ctx: ToolContext, spot: ParkedSpot, facts: Map<String, JsonElement>): ToolResult {
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "No map was opened. ${it.todo}, then ask again.", facts = facts + it.fact()) }
        val to = NavDestination(null, "Your car", null, spot.latitude, spot.longitude, Way(onFoot = true))
        return when (val r = navigation?.navigate(to, preview = false) ?: NavigationResponse.Unavailable("no map app is there")) {
            is NavigationResponse.Unavailable -> ctx.result(
                this, ResultStatus.UNAVAILABLE, "No map was opened. ${sentenceOf(r.reason)}", verified = false, unverifiedReason = r.reason, facts = facts, outsideWords = true,
            )

            is NavigationResponse.Requested -> ctx.result(
                this, ResultStatus.OK,
                if (r.shown == NavigationShown.PLACE_ONLY) "Showed your car's spot in ${r.app}." else "Asked ${r.app} for the way to your car on foot.",
                verified = r.guidanceObserved, unverifiedReason = "I can't see what ${r.app} shows.".takeUnless { r.guidanceObserved },
                facts = facts + mapOf("app" to JsonPrimitive(r.app), "shown" to JsonPrimitive(r.shown.name.lowercase())), outsideWords = true,
            )
        }
    }

    private companion object {
        const val WHERE = "where"
        const val GO = "go"
        const val REMEMBER = "remember"
        const val FORGET = "forget"
        
        /** "parking_spot", "where_i_parked", "parked_car", and not "parking_permit". */
        val SPOT = Regex("(?:(?:my|the|car|where|i|is|we)_)*park(?:ed|ing)(?:_(?:spot|space|place|location|level|floor|garage|lot|car|here|at))*")

        /** From here on it isn't the next parking space but the next street. */
        const val ROUGH_M = 100.0
        const val OFF = "Autobahn may not remember where you park yet. You can allow your precise location on your phone, in Settings, Setup."
        val WALK = Regex("\\b(walk|show me the way|on foot|zu fuss|zu fu\u00df|\u00e0 pied|a pie|a piedi|a p\u00e9|te voet)\\b", RegexOption.IGNORE_CASE)
    }
}
