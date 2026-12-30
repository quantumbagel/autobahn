// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.NotHere
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteEnd
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Assessment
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
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What a found or kept place, or an event, comes to for a map app. Null for an event that is nowhere ([nowhere]). */
internal fun ResultItem.destination(): NavDestination? {
    eventPlace()?.let { return (it as? EventPlace.There)?.let { there -> NavDestination(null, there.text, there.text, null, null) } }
    fun text(field: String) = (fields[field] as? JsonPrimitive)?.content
    return NavDestination(id, ReferenceResolver.label(this), text("address"), text("latitude")?.toDoubleOrNull(), text("longitude")?.toDoubleOrNull())
}

/** Where the person is. Android may ask them first whether Autobahn may know, which takes none of the tool's time. */
internal suspend fun HerePort?.look(ctx: ToolContext, precise: Boolean): Here =
    if (this == null) Here.Unknown(NotHere.NO_FIX) else ctx.whileAsked { now(precise) }

/** The person's own name for an address would only mislead a map app's search. */
internal fun SavedPlace.destination(): NavDestination =
    if (latitude != null && longitude != null || address == null) NavDestination(null, name, null, latitude, longitude)
    else NavDestination(null, address, null, null, null)

/** The kind of a [ResultItem] that is one of the person's places. It carries their name for it, and no position. */
internal const val SAVED_PLACE: String = "saved_place"

private val ROUTE = ToolGroup(
    "route", "the route that runs: next turn, arrival, how far; add a stop, avoid tolls or highways, end it; which map app takes routes",
    "next turn", "turn next", "next exit", "arriv*", "eta", "how far", "how much longer", "how long until", "how long till", "will it take", "get there", "be there",
    "stop at", "stop by", "stop for", "a stop", "on the way", "along the way", "gas station*", "toll*", "highway*", "freeway*", "motorway*", "ferry", "ferries",
    "navigation", "navigating", "route*", "guidance", "waze", "google maps", "osmand", "map app",
    "abbieg*", "ankunft", "ankommen", "kommen wir an", "wie weit", "wie lange noch", "zwischenstopp", "unterwegs", "maut*", "autobahnen", "tankstelle*",
    "prochain virage", "combien de temps", "a quelle distance", "etape", "arret", "peage*", "autoroute*", "itineraire", "station service",
    "proximo giro", "lleg*", "cuanto falta", "parada", "peaje*", "autopista*", "ruta", "gasolinera*", "navegacion",
    "prossima svolta", "quanto manca", "sosta", "tappa", "pedagg*", "autostrad*", "percorso", "benzinaio", "navigazione",
    "proxima curva", "cheg*", "quanto falta", "pedagio*", "portagem", "rota", "posto de gasolina", "navegacao",
    "afslag", "aankomst", "hoe ver", "hoe lang nog", "tussenstop", "onderweg", "tol", "snelweg*", "tankstation*", "navigatie",
)

/** Where it goes can be an event's place. */
private val ROUTE_HOLDS = setOf(PrivateData.PLACES_AND_ROUTE, PrivateData.CALENDAR)

private const val UNSEEN =
    "I can't see the map app's route. You can let Autobahn see it on your phone, in Settings, Notifications, Show the next turn."

private fun RouteLook.Running.unclear() = "A route is running in $app, but $app doesn't tell Autobahn"

/**
 * The routes that others took the place of, or that were ended, so that "undo that" brings one back. A map app has no way back of its own:
 * it gets the whole trip again. All that one request does to the route is one change. Only in memory, since it says where someone drives.
 */
class RoutesBefore(private val navigation: NavigationPort, private val route: RoutePort?, private val lock: PhoneLockPort) {
    /** The route at one moment: whether one is seen to run, and where it goes, if Autobahn knows. */
    class Then internal constructor(internal val runs: Boolean, internal val trip: NavDestination?)

    private class Change(val was: Then) {
        /** Where the route went right after it. */
        var left: NavDestination? = null
        var told: TakenBack? = null
    }

    private val changes = object : LinkedHashMap<String, Change>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Change>?) = size > MOST_CHANGES
    }

    internal fun now() = Then(navigation.routeRunning, route?.trip())

    /** The route isn't [was] any more. Returns what "undo" knows this by. */
    internal fun changed(ctx: ToolContext, was: Then): String {
        val token = ctx.chosenIn?.let { "request-$it" } ?: ctx.callId
        changes.getOrPut(token) { Change(was) }.left = route?.trip()
        return token
    }

    internal suspend fun takeBack(token: String): TakenBack {
        val change = changes[token] ?: return TakenBack(false, HANDED_OVER)
        // Two tools may each have had a part in it, and both are asked.
        return change.told ?: takeBack(change).also { change.told = it }
    }

    private suspend fun takeBack(change: Change): TakenBack {
        val trip = change.was.trip
        val now = route?.trip()
        return when {
            now != change.left || now == null && trip != null && navigation.routeRunning -> TakenBack(false, "The route is another one now, so it stays as it is.")
            trip != null -> again(trip)
            change.was.runs -> TakenBack(false, "The route from before can't come back: Autobahn didn't start it, so it doesn't know where it went.")
            now == null -> TakenBack(false, HANDED_OVER)
            else -> when (route.end()) {
                is RouteEnd.Ended -> TakenBack(true, "The route has ended.")
                RouteEnd.NoRoute -> TakenBack(false, HANDED_OVER)
                else -> TakenBack(false, "The route still runs. You can end it in the map's own window.")
            }
        }
    }

    private suspend fun again(trip: NavDestination): TakenBack {
        lock.away()?.let { return TakenBack(false, "The route stays as it is. ${it.todo}, then say where you want to go.") }
        return when (val r = navigation.navigate(trip, preview = false)) {
            is NavigationResponse.Unavailable -> TakenBack(false, "The route from before didn't start. ${sentenceOf(r.reason)}")
            is NavigationResponse.Requested ->
                TakenBack(true, "Your map app has the route from before again.${if (r.shown == NavigationShown.OPENED_ON_PHONE) " It opened on your phone." else ""}")
        }
    }

    internal companion object {
        const val HANDED_OVER = "The navigation app already has the destination."
        private const val MOST_CHANGES = 20
    }
}

/** What the map app says of its route in its own notification, as sentences and as a card. */
class RouteStatusTool(private val route: RoutePort) : Tool {
    override val name = "route_status"
    override val group = ROUTE
    override val plain = PlainWords("The route was looked up.", "looking at the route")
    override val outsideText = OutsideText.ROUTE
    override val holds = ROUTE_HOLDS
    override val description = "The route that a map app runs now: the next turn, when the person arrives, how far it still is, and where it goes if Autobahn started it."
    override val params = listOf(
        Param("about", ParamType.STRING, "What was asked.", required = false, allowed = listOf(TURN, ARRIVAL, DISTANCE, ALL)),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("running")
    override val outsideFields = setOf("app", "next_turn_in", "turn", "road", "arrives_at", "time_left", "distance_left", "goes_to", "stops")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val look = route.look()
        val running = look as? RouteLook.Running ?: return ctx.result(
            this, if (look == RouteLook.None) ResultStatus.EMPTY else ResultStatus.UNAVAILABLE,
            if (look == RouteLook.None) "No route is running, as far as Autobahn can see." else UNSEEN,
            facts = mapOf("running" to JsonPrimitive(if (look == RouteLook.None) "no" else "unknown")),
        )
        val now = running.now ?: RouteNow()
        val trip = route.trip()
        val asked = args.string("about")?.lowercase() ?: ALL
        val turn = now.distance?.let { d -> "In $d: ${listOfNotNull(now.turn, now.road).joinToString(", ").ifEmpty { "the next turn" }}." }
        val arrival = when {
            now.eta != null -> "You arrive at ${now.eta}${now.timeLeft?.let { ", in $it" }.orEmpty()}."
            now.timeLeft != null -> "It's ${now.timeLeft} to go."
            else -> null
        }
        val left = now.distanceLeft?.let { "It's $it to go${now.timeLeft?.let { t -> ", $t" }.orEmpty()}." }
        val said = when (asked) {
            TURN -> turn ?: "${running.unclear()} the next turn."
            ARRIVAL -> arrival ?: "${running.unclear()} when you arrive."
            DISTANCE -> left ?: now.timeLeft?.let { "It's $it to go. ${running.app} doesn't tell Autobahn how far." } ?: "${running.unclear()} how far it still is."
            else -> listOfNotNull(turn, arrival, left.takeIf { arrival == null }).joinToString(" ").ifEmpty { "${running.unclear()} more than that." }
        }
        val known = when (asked) {
            TURN -> turn
            ARRIVAL -> arrival
            DISTANCE -> left ?: now.timeLeft
            else -> turn ?: arrival ?: left
        } != null
        val facts = linkedMapOf<String, JsonElement>("running" to JsonPrimitive("yes"), "app" to JsonPrimitive(running.app))
        fun put(name: String, value: String?) = value?.let { facts[name] = JsonPrimitive(it) }
        put("next_turn_in", now.distance)
        put("turn", now.turn)
        put("road", now.road)
        put("arrives_at", now.eta)
        put("time_left", now.timeLeft)
        put("distance_left", now.distanceLeft)
        put("goes_to", trip?.label)
        trip?.way?.stops?.takeIf { it.isNotEmpty() }?.let { s -> facts["stops"] = JsonArray(s.map { JsonPrimitive(it.label) }) }
        return ctx.result(
            this, if (known) ResultStatus.OK else ResultStatus.PARTIAL, said, facts = facts, outsideWords = true, card = card(running.app, now, trip, asked),
        )
    }

    /** What was asked is large, the rest is under it. */
    private fun card(app: String, now: RouteNow, trip: NavDestination?, asked: String): Card? {
        val turn = now.distance?.let { Fact(it, listOfNotNull(now.turn, now.road).joinToString(", ").ifEmpty { "Next turn" }) }
        val arrival = now.eta?.let { Fact(it, "Arrival") }
        val left = now.distanceLeft?.let { Fact(it, "To go") }
        val time = now.timeLeft?.let { Fact(it, "Time left") }
        val all = when (asked) {
            ARRIVAL -> listOf(arrival, time, left, turn)
            DISTANCE -> listOf(left, time, arrival, turn)
            else -> listOf(turn, arrival, time, left)
        }.filterNotNull()
        if (all.isEmpty()) return null
        return Card(trip?.let { "To ${it.label}" } ?: "Your route", Card.Facts(all.take(1), all.drop(1)), source = app, about = "route")
    }

    companion object {
        const val TURN: String = "next_turn"
        const val ARRIVAL: String = "arrival"
        const val DISTANCE: String = "distance"
        const val ALL: String = "all"
    }
}

/**
 * Changes the route that runs. A map app takes a stop only as part of a whole new route, so where it goes has to be known: from the
 * route Autobahn started, or from the person. What is said, and what is asked, names all of the new route, so that none ever loses its end
 * unnoticed.
 */
class RouteChangeTool(
    private val route: RoutePort,
    private val navigation: NavigationPort,
    private val places: SavedPlacesPort?,
    private val lock: PhoneLockPort,
    private val before: RoutesBefore = RoutesBefore(navigation, route, lock),
) : Tool, TakesBack {
    override val name = "route_change"
    override val group = ROUTE
    override val plain = PlainWords("The map app got the changed route.", "changing the route") { r ->
        "The route was ended.".takeIf { (r.facts["action"] as? JsonPrimitive)?.content == END && r.status == ResultStatus.OK && r.verified }
    }
    override val outsideText = OutsideText.ROUTE
    override val holds = ROUTE_HOLDS
    override val description =
        "Change the route that runs, or start one with stops. add_stop: goes to one particular place first; for a kind of place such as a gas station, find one with places_search first. " +
                "avoid: leaves out tolls, highways or ferries. end: stops the navigation. To go somewhere else instead, use navigate."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(ADD_STOP, AVOID, END)),
        Param("stop", ParamType.STRING, "For add_stop: the place, a saved place, a calendar event, or an address.", required = false, ref = RefKind.ITEM, orName = true),
        Param("avoid", ParamType.STRING, "tolls, highways, ferries, or several of them. none allows all again.", required = false),
        Param(
            "destination", ParamType.STRING, "Where the route ends, only if the person said so. Autobahn knows it for a route it started, and asks otherwise.",
            required = false, ref = RefKind.ITEM, orName = true,
        ),
        Param("earlier_stops_done", ParamType.BOOLEAN, "true if the person says that the stops added before are done.", required = false),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("action", "shown", "avoid", "stop_count")
    override val outsideFields = setOf("app")
    override val ownMessages = true

    /** The route each question was about, so that a yes to it is never used for another one. */
    private class Asked(val from: NavDestination?)

    private val assessed = Assessed<Asked>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val action = args.string("action")?.lowercase()
        if (action == END) return assessEnd(ctx)
        if (lock.away() != null) return Assessment(noConsequenceBecause = "Behind the phone's lock no route starts.")
        val from = route.trip()
        assessed.put(ctx, Asked(from))
        if (refusal(action, args) != null) return Assessment(noConsequenceBecause = "It can't be done, and nothing is started.")
        val end = words(args, "destination") ?: from?.let(::name) ?: return Assessment(noConsequenceBecause = "Where it ends isn't known, so nothing is started.")
        val stops = listOfNotNull(words(args, "stop").takeIf { action == ADD_STOP }) + earlier(args, from).map(::name)
        val without = avoid(action, args, from)
        val whole = (stops + end).joinToString(", then ") + without.sentence()
        val places = listOf(args.item("stop")?.item, args.item("destination")?.item)
        val own = wish(action, ctx) && theirs(args, ctx, "stop") && theirs(args, ctx, "destination")
        if (!navigation.routeRunning && from == null && own) return Assessment(noConsequenceBecause = "The person asked for this route, and none is running.")
        val words = (if (navigation.routeRunning) "Start the route again, to $whole." else "Start navigation to $whole.") + unclearPlace(*places.toTypedArray())
        // An event's place is a stranger's text, also where the model hasn't read it.
        val always = NavigationIntent.forbidden(ctx.userText) || places.any { it?.eventPlace() != null && !it.eventMeant(ctx) }
        return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, words, askedFor = own, always = always))
    }

    private fun assessEnd(ctx: ToolContext): Assessment {
        val look = route.look() as? RouteLook.Running ?: return Assessment(noConsequenceBecause = "No route is seen to run, so there is none to end.")
        return if (RouteIntent.end(ctx.userText)) Assessment(noConsequenceBecause = "The person asked to end it.")
        else Assessment(consequence = Consequence(ConsequenceKind.END_ROUTE, "End the route in ${look.app}."))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = args.string("action")!!.lowercase()
        if (action == END) return end(ctx)
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "The route stays as it is. ${it.todo}, then ask again.", facts = it.fact()) }
        val asked = assessed.take(ctx)
        val was = before.now()
        val from = was.trip
        refusal(action, args)?.let { return it(ctx) }
        val to = when (val found = place(args, "destination")) {
            is Meant.One -> found.to
            is Meant.Several -> return which(ctx, found)
            null -> from ?: return ctx.result(
                this, ResultStatus.NEEDS_CLARIFICATION,
                if (navigation.routeRunning) "Where should the route end? Autobahn didn't start this one, so it doesn't know." else "Where should the route end?",
            )
        }
        if (place(args, "destination") == null && asked?.from != from) {
            return ctx.result(this, ResultStatus.REJECTED, "Nothing changed. The route is another one now. Ask again to change it.")
        }
        val stop = if (action != ADD_STOP) null else when (val found = place(args, "stop")) {
            is Meant.One -> found.to.copy(way = Way.PLAIN)
            is Meant.Several -> return which(ctx, found)
            null -> return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "Where should it stop?")
        }
        val app = route.app()!!
        val stops = listOfNotNull(stop) + earlier(args, from)
        if (stops.size > app.stops) return ctx.result(
            this, ResultStatus.UNSUPPORTED, "${app.label} takes ${app.stops} stops at most. The route stays as it is.", outsideWords = true,
        )
        val without = avoid(action, args, from)
        val whole = to.copy(way = Way(stops, without))
        return when (val r = navigation.navigate(whole, preview = false)) {
            is NavigationResponse.Unavailable -> ctx.result(
                this, ResultStatus.UNAVAILABLE, "The route stays as it is. ${sentenceOf(r.reason)}", verified = false, unverifiedReason = r.reason, outsideWords = true,
            )

            is NavigationResponse.Requested -> ctx.result(
                this, ResultStatus.OK,
                "Sent to ${r.app}: ${(stops + to).joinToString(", then ", transform = ::name)}${without.sentence()}." +
                        if (r.shown == NavigationShown.OPENED_ON_PHONE) " It opened on your phone." else "",
                verified = r.guidanceObserved, unverifiedReason = if (r.guidanceObserved) null else "I can't see whether ${r.app} started it.",
                facts = mapOf(
                    "action" to JsonPrimitive(action), "app" to JsonPrimitive(r.app), "shown" to JsonPrimitive(r.shown.name.lowercase()),
                    "stop_count" to JsonPrimitive(stops.size), "avoid" to JsonArray(without.map { JsonPrimitive(it.words) }),
                ),
                outsideWords = true,
            ).copy(undo = before.changed(ctx, was))
        }
    }

    private suspend fun end(ctx: ToolContext): ToolResult {
        val facts = mapOf("action" to JsonPrimitive(END))
        if (route.look() == RouteLook.Unseen) return ctx.result(this, ResultStatus.UNAVAILABLE, "$UNSEEN You can end the route in the map's own window.", facts = facts)
        val was = before.now()
        return when (val r = route.end()) {
            is RouteEnd.Ended -> ctx.result(this, ResultStatus.OK, "The route in ${r.app} has ended.", facts = facts, outsideWords = true)
                .copy(undo = before.changed(ctx, was))

            is RouteEnd.Told -> ctx.result(
                this, ResultStatus.OK, "I told ${r.app} to end the route, but it still shows one. You can end it in its window.",
                verified = false, unverifiedReason = "${r.app} still shows a route.", facts = facts, outsideWords = true,
            )

            is RouteEnd.NoWay -> ctx.result(
                this, ResultStatus.UNSUPPORTED, "${r.app} doesn't let Autobahn end its route. End it in ${r.app}'s window, with the map's own button.",
                facts = facts, outsideWords = true,
            )

            RouteEnd.NoRoute -> ctx.result(this, ResultStatus.EMPTY, "No route is running, as far as Autobahn can see.", facts = facts)
        }
    }

    override suspend fun takeBack(token: String): TakenBack = before.takeBack(token)

    /** Why it can't be done, whatever the person says. Asked before the question, so that nobody says yes to nothing. */
    private fun refusal(action: String?, args: ToolArgs): (suspend (ToolContext) -> ToolResult)? {
        val app = route.app() ?: return { it.result(this, ResultStatus.UNAVAILABLE, "There is no map app on this phone that takes routes.") }
        if (action == AVOID) {
            val said = args.string("avoid")
            val wanted = Avoid.of(said)
            if (wanted.isEmpty() && said?.lowercase() != NONE) return { it.result(this, ResultStatus.NEEDS_CLARIFICATION, "What should the route avoid: tolls, highways or ferries?") }
            val not = wanted - app.avoid
            if (not.isNotEmpty() || app.avoid.isEmpty()) return {
                it.result(
                    this, ResultStatus.UNSUPPORTED,
                    "${app.label} doesn't take that from another app. You can choose what to avoid in ${app.label}'s own route settings.", outsideWords = true,
                )
            }
            return null
        }
        listOf("stop", "destination").firstNotNullOfOrNull { args.item(it)?.item?.nowhere() }?.let { why -> return { it.result(this, ResultStatus.REJECTED, why) } }
        val stop = args.string("stop")
        if (args.item("stop") == null && stop != null && KindsOfPlaces.only(stop)) return {
            it.result(this, ResultStatus.REJECTED, "That is a kind of place. Let me look for one first, then I can add the one you mean.")
        }
        if (app.stops == 0) return {
            it.result(
                this, ResultStatus.UNSUPPORTED,
                "${app.label} doesn't take stops from another app, so the route stays as it is. You can add it in ${app.label}'s window, or go there first as a route of its own.",
                outsideWords = true,
            )
        }
        return null
    }

    private fun earlier(args: ToolArgs, from: NavDestination?) =
        if (args.bool("earlier_stops_done") == true || args.string("destination") != null) emptyList() else from?.way?.stops.orEmpty()

    private fun avoid(action: String?, args: ToolArgs, from: NavDestination?): Set<Avoid> {
        val before = from?.way?.avoid.orEmpty()
        return if (action != AVOID) before + Avoid.of(args.string("avoid")).filter { it in route.app()?.avoid.orEmpty() }
        else if (args.string("avoid")?.lowercase() == NONE) emptySet() else before + Avoid.of(args.string("avoid"))
    }

    /** The person's words ask for a change like this one. */
    private fun wish(action: String?, ctx: ToolContext) =
        NavigationIntent.asked(ctx.userText) || if (action == ADD_STOP) RouteIntent.stop(ctx.userText) else Avoid.of(ctx.userText).isNotEmpty()

    /** What the question calls it. */
    private fun words(args: ToolArgs, param: String): String? = args.item(param)?.item?.destination()?.let(::name) ?: args.string(param)

    private fun name(d: NavDestination) = listOfNotNull(d.label, d.address?.takeIf { it != d.label }).joinToString(", ")

    private fun theirs(args: ToolArgs, ctx: ToolContext, param: String) =
        args.item(param)?.item?.let { it.eventPlace() == null || it.eventMeant(ctx) } ?: args.string(param).let { it == null || ctx.said(it) }

    private sealed interface Meant {
        class One(val to: NavDestination) : Meant
        class Several(val names: List<String>) : Meant
    }

    private suspend fun place(args: ToolArgs, param: String): Meant? {
        val item = args.item(param)?.item
        val said = args.string(param)
        if (item != null && item.kind != SAVED_PLACE) return item.destination()?.let { Meant.One(it) }
        val wanted = item?.let(ReferenceResolver::label) ?: said ?: return null
        val kept = places?.let { it.list() + it.recent() }.orEmpty()
        val found = SavedPlaces.match(wanted, kept)
        return when (found.size) {
            0 -> Meant.One(NavDestination(null, wanted, wanted, null, null))
            1 -> Meant.One(found.single().destination())
            else -> Meant.Several(found.map { it.name })
        }
    }

    private fun which(ctx: ToolContext, found: Meant.Several) = ctx.result(
        this, ResultStatus.REJECTED, "Several saved places fit: ${found.names.take(5).joinToString(", ")}. Say which one.", outsideWords = true,
    )

    private fun Set<Avoid>.sentence() = if (isEmpty()) "" else ", without ${joinToString(" or ") { it.words }}"

    companion object {
        const val ADD_STOP: String = "add_stop"
        const val AVOID: String = "avoid"
        const val END: String = "end"
        private const val NONE = "none"
    }
}

/** Words for a kind of place. As a stop, a map app would take one for the name of some place far away. */
internal object KindsOfPlaces {
    private val KINDS = setOf(
        "gas station", "gas", "petrol station", "fuel", "charger", "charging station", "ev charger", "rest stop", "rest area", "restroom", "toilet", "bathroom",
        "pharmacy", "drugstore", "supermarket", "grocery store", "store", "shop", "restaurant", "cafe", "coffee", "coffee shop", "fast food", "food", "bakery", "bank",
        "atm", "hospital", "hotel", "parking", "parking lot", "car wash", "post office", "park", "bar", "tankstelle", "apotheke", "supermarkt", "station service",
        "pharmacie", "gasolinera", "farmacia", "benzinaio", "posto de gasolina", "tankstation", "apotheek",
    )
    private val AROUND = Regex("^(a|an|the|some|any|nearest|closest|next|ein|eine|einer|une?|una?|um|uma|een) ")

    fun only(text: String): Boolean {
        var t = ReferenceResolver.normalize(text)
        while (AROUND.containsMatchIn(t)) t = t.replaceFirst(AROUND, "")
        return t in KINDS || t.removeSuffix("s") in KINDS
    }
}

/** Which map app takes routes: tells it, sets it, and goes back to Android's own choice. */
class MapAppTool(private val route: RoutePort) : Tool, TakesBack {
    override val name = "map_app"
    override val group = ROUTE
    override val plain = PlainWords("The map app for routes was looked up or changed.", "the map app for routes")
    override val outsideText = OutsideText.NAMES
    override val description = "Tell or choose the map app that routes open in from now on. Without app it only tells. This doesn't open the app or start a route."
    override val params = listOf(
        Param("app", ParamType.STRING, "The app's name, or $AUTOMATIC to let Android decide again.", required = false),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf("chosen")
    override val outsideFields = setOf("app", "map_apps")
    override val ownMessages = true

    override fun changed(result: ToolResult): Boolean = (result.facts["chosen"] as? JsonPrimitive)?.content == "now"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val apps = route.apps()
        val wanted = args.string("app")
        fun facts(app: RouteApp?, chosen: String) = buildMap<String, JsonElement> {
            put("chosen", JsonPrimitive(chosen))
            app?.let { put("app", JsonPrimitive(it.label)) }
            put("map_apps", JsonArray(apps.all.map { JsonPrimitive(it.label) }))
        }
        if (apps.all.isEmpty()) return ctx.result(this, ResultStatus.UNAVAILABLE, "There is no map app on this phone that takes routes.")
        if (wanted == null) return ctx.result(
            this, ResultStatus.OK, apps.chosen?.let { "Routes open in ${it.label}." } ?: "Android decides which map app takes a route.",
            facts = facts(apps.chosen, "no"), outsideWords = true,
        )
        val automatic = ReferenceResolver.normalize(wanted) in setOf(AUTOMATIC, "android", "default", "none")
        // "Way mark" is Waymark: how a name is split is only how it was heard.
        fun together(text: String) = ReferenceResolver.normalize(text).replace(" ", "")
        val name = together(wanted)
        val app = if (automatic) null else apps.all.firstOrNull { together(it.label) == name || it.packageName == wanted }
            ?: apps.all.filter { name in together(it.label) || together(it.label) in name }.singleOrNull()
            ?: return ctx.result(
                this, ResultStatus.REJECTED, "There is no map app called \"$wanted\" on this phone. Here are: ${apps.all.joinToString(", ") { it.label }}.",
                facts = facts(null, "no"), outsideWords = true,
            )
        if (app == apps.chosen) return ctx.result(
            this, ResultStatus.EMPTY, app?.let { "Routes open in ${it.label} already." } ?: "Android decides already.", facts = facts(app, "no"), outsideWords = true,
        )
        if (!route.choose(app?.packageName)) return ctx.result(this, ResultStatus.ERROR, "That couldn't be saved. Nothing changed.")
        val goesOn = apps.running?.takeIf { it != app }?.let { " The one that runs in ${it.label} goes on there." }.orEmpty()
        return ctx.result(
            this, ResultStatus.OK, (if (app == null) "Android decides again which map app takes a route." else "Routes open in ${app.label} from now on.") + goesOn,
            facts = facts(app, "now"), outsideWords = true,
        ).copy(undo = "${apps.chosen?.packageName.orEmpty()} ${app?.packageName.orEmpty()}")
    }

    /** [token]: the app before and the one that was chosen, each empty for Android's choice. */
    override suspend fun takeBack(token: String): TakenBack {
        val (before, now) = token.split(' ')
        val same = route.apps().chosen?.packageName.orEmpty() == now
        return if (same && route.choose(before.ifEmpty { null })) TakenBack(true, "Routes open where they did before.")
        else TakenBack(false, "The map app for routes stays.")
    }

    private companion object {
        const val AUTOMATIC = "automatic"
    }
}
