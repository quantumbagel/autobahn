// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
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
import dev.quantumbagel.autobahn.assistant.tool.saved
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.sha
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

private val PLACES = ToolGroup(
    "addresses",
    "what the person calls home, work and other places of their own: save, correct, rename or forget one, list them",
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

/** The places the person keeps. */
class SavedPlacesTool(private val places: SavedPlacesPort) : Tool {
    override val name = "saved_places"
    override val group = PLACES
    override val sayings = Sayings(Topic.ROUTES, "What places have I saved?")
    override val plain = PlainWords("The saved places were looked up.", "looking at the saved places")
    override val outsideText = OutsideText.KEPT_PLACE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description = "The places the person saved, with their addresses."
    override val params = emptyList<Param>()
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("role", "count")
    override val outsideFields = setOf("name", "address")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val found = places.list()
        val items = found.map { it.item() }
        val message = when {
            found.isEmpty() -> "No places are saved yet. You can say, for example, \"Home is\" and the address."
            found.size == 1 -> "1 saved place:"
            else -> "${found.size} saved places:"
        }
        return ctx.result(
            this, if (found.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK, message, items = items,
            facts = mapOf("count" to JsonPrimitive(found.size)), selectable = found.isNotEmpty(),
            card = Card(
                "Saved places",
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
            else -> "The place is forgotten."
        }.takeIf { _ -> it.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.KEPT_PLACE
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE, PrivateData.CALENDAR)
    override val description =
        "Keep the person's places, home and work too. save: under a name, also when they only tell you (\"home is 12 Example Street\") or correct one. rename, forget: a saved place. " +
                "Autobahn asks before anything saved is lost."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(SAVE, RENAME, FORGET)),
        Param("name", ParamType.STRING, "home, work, or what the person calls the place.", required = false),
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
            else -> forget(args, ctx, facts)
        }
    }

    /** The last changes that lost nothing, and what each was: a new place, or one with its name before. They hold addresses, so they stay in memory. */
    private val changes = object : LinkedHashMap<String, Pair<SavedPlace, String?>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<SavedPlace, String?>>?) = size > MOST_CHANGES
    }

    /** [now] is what the change left, and [before] its name until then; null: it wasn't there. */
    private fun ToolResult.canGoBack(ctx: ToolContext, now: SavedPlace, before: String? = null): ToolResult {
        if (status != ResultStatus.OK) return this
        // Not the call's own id, which a service can give to another call later.
        changes[ctx.requestId] = now to before
        return copy(undo = ctx.requestId)
    }

    override suspend fun takeBack(token: String): TakenBack {
        val (place, before) = changes.remove(token) ?: return TakenBack(false, "Your saved places stay as they are.")
        val now = places.list().kept(place)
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
        val done = end(ctx, places.keep(place, losing), "Saved ${place.whole()}.", named)
        // What it replaced can't come back, so neither can this go.
        return (if (losing.isEmpty()) done.canGoBack(ctx, place) else done).shown(ctx, place)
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
            .shown(ctx, place.copy(name = name))
    }

    /** With [place] as the list has it now. */
    private suspend fun ToolResult.shown(ctx: ToolContext, place: SavedPlace): ToolResult {
        if (status != ResultStatus.OK) return this
        val stored = places.list().kept(place) ?: return ctx.result(
            this@PlaceKeepTool, ResultStatus.PARTIAL, "I saved ${place.name}, but it isn't among your places. Look there when you can.",
            verified = false, unverifiedReason = "It isn't among your saved places.", facts = facts, outsideWords = true,
        )
        return saved(stored.name, stored.address ?: "Saved by its position on the map.", "Saved place", about = "place:${stored.name}")
    }

    /** As it is kept: the app writes Home its own way. */
    private fun List<SavedPlace>.kept(place: SavedPlace) = firstOrNull { it.name == place.name || place.role != null && it.role == place.role }

    private suspend fun forget(args: ToolArgs, ctx: ToolContext, facts: Map<String, JsonElement>): ToolResult {
        val place = find(args, places.list()) ?: return unknown(args, ctx, facts)
        if (!ctx.confirm(Consequence(ConsequenceKind.FORGET_PLACE, "Forget ${place.whole()}? This can't be undone."))) return declined(ctx, facts)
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

    private fun end(ctx: ToolContext, done: PlaceChange, words: String, facts: Map<String, JsonElement>) = when (done) {
        PlaceChange.DONE -> ctx.result(this, ResultStatus.OK, words, facts = facts, outsideWords = true)
        PlaceChange.GONE -> ctx.result(this, ResultStatus.REJECTED, "Nothing changed. Your saved places aren't what they were. Ask again.", facts = facts)
        PlaceChange.TAKEN -> ctx.result(this, ResultStatus.REJECTED, "Nothing changed. Another place has that name already.", facts = facts)
        PlaceChange.FULL -> ctx.result(this, ResultStatus.REJECTED, "Nothing was saved. There is no room for another place. Forget one first.", facts = facts)
        PlaceChange.NOT_STORED -> ctx.result(this, ResultStatus.ERROR, "That couldn't be stored. Your saved places are as they were.", facts = facts)
    }

    companion object {
        const val SAVE: String = "save"
        const val RENAME: String = "rename"
        const val FORGET: String = "forget"
        private const val HERE = "here"
        private const val DESTINATION = "destination"
        private const val MOST_NAMED = 12
        private const val MOST_CHANGES = 20
    }
}

/** Good to a metre over the few kilometres it is used for. */
fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double =
    hypot((bLat - aLat) * METRES_PER_DEGREE, (((bLon - aLon + 540) % 360) - 180) * METRES_PER_DEGREE * cos(Math.toRadians((aLat + bLat) / 2)))

private const val METRES_PER_DEGREE = 111_195.0

/**
 * Opens a search in the person's map app, which knows where they are and what is there. Autobahn looks for no place itself and never sees
 * what was found, so nothing is said about it.
 */
class MapSearchTool(private val navigation: NavigationPort, private val lock: PhoneLockPort) : Tool {
    override val name = "map_search"
    override val sayings = Sayings(Topic.ROUTES, "Find a gas station near me", "Find coffee on the way")
    override val plain = PlainWords("The map app got the search. What it found is on the map.", "searching the map")
    override val outsideText = OutsideText.NAMES
    override val description =
        "Find places such as coffee, a pharmacy near me or gas on the way: opens the search in the person's map app, which shows what it finds. You don't see the results."
    override val params = listOf(
        Param("query", ParamType.STRING, "The kind of place or its name, in the person's words, with the town if they named one."),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("app")
    override val ownMessages = true
    override val guidance =
        "Say that the search is open in that app. Never name or make up a place. To choose a result, such as the first one, use app_action in that app. For opening hours, search the web."

    override fun availability(): Availability =
        if (navigation.available) Availability.Available else Availability.Unavailable("No navigation app is available.")

    /** It counts like a preview of a route. While one runs, nobody can tell what the map app does with it, which is said. */
    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        if (lock.away() != null) return Assessment(noConsequenceBecause = "Behind the phone's lock no map opens.")
        val query = args.string("query")
        val runs = navigation.routeRunning
        if (ctx.said(query)) return Assessment(noConsequenceBecause = "The person asked for this search.")
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.START_NAVIGATION, "Search the map for $query. " + if (runs) "This can end the route you are on." else "No route is started.",
                // Who drives by a route loses it to a search that the model thought of on the way.
                always = runs,
            ),
        )
    }

    override suspend fun suggestion(): Suggestion = Suggestion("Find a gas station near me")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "No map was opened. ${it.todo}, then ask again.", facts = it.fact()) }
        val query = args.string("query")!!
        val runs = navigation.routeRunning
        return when (val r = navigation.navigate(NavDestination(null, query, null, null, null), preview = true)) {
            is NavigationResponse.Unavailable -> ctx.result(
                this, ResultStatus.UNAVAILABLE, "No map was opened. ${sentenceOf(r.reason)}", verified = false, unverifiedReason = r.reason, outsideWords = true,
            )

            is NavigationResponse.Requested -> ctx.result(
                this, ResultStatus.OK, "I opened \"$query\" as a search in ${r.app}." + if (runs) " If that ended your route, ask me to start it again." else "",
                verified = false, unverifiedReason = "I can't see what ${r.app} found.", facts = mapOf("app" to JsonPrimitive(r.app)), outsideWords = true,
            )
        }
    }
}
