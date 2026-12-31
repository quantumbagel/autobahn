// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.SourceName
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.tools.PlaceKinds
import dev.quantumbagel.autobahn.assistant.tools.PlaceWish
import dev.quantumbagel.autobahn.assistant.tools.Towns
import dev.quantumbagel.autobahn.assistant.tools.metres
import dev.quantumbagel.autobahn.core.Clock
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Places from OpenStreetMap, without a key and there from the start. Three services, each for what its operator offers to any app:
 *
 * - **[OpenFreeMap](https://openfreemap.org/tos/)** has the map as tiles, plain files behind a network made for many. It sets no limit on requests, allows
 *   commercial use and wants OpenMapTiles and OpenStreetMap named ([CREDIT]). An app may load an area with up to 4 requests at a time and a
 *   User-Agent of its own; collecting data without a person asking is not allowed. The phone picks the places out of the tiles, so that the
 *   service learns which squares of the map were asked for and never what for.
 * - **[Overpass by Private.coffee](https://overpass.private.coffee/)** has everything else OpenStreetMap knows of a place: opening hours, address, cuisine. Any project may
 *   use it, best with POST and a User-Agent with a link. It gets one small request with the numbers of the places in question.
 *   Several machines answer for it, and about half of all requests get "too busy" (504) from one within 0.4 s, however small the question is and whatever limits it
 *   names (tried on 2026-12-31). After some 20 requests in a minute it turns an address away for a while (429). It asks to be left alone for 10 s then, and is.
 * - **[Nominatim](https://operations.osmfoundation.org/policies/nominatim/)**, only where that one fails. It has the same by the same numbers. Its policy allows one
 *   request a second for all of an app's users together, asks for answers to be kept, and wants to be able to switch an app off without an
 *   update. A phone can only keep to its own share: one request a second at most, one for each search, none while the other one answers. If Nominatim turns it away,
 *   it isn't asked again for a day, which is the switch its operators have.
 *
 * Who runs an Overpass server of their own ([own]) has it asked instead of those two.
 *
 * Read on 2026-12-31. The other public servers don't fit an app that many install: Overpass's main one and Geofabrik's Postpass rule it out, and Photon
 * allows "very occasional" requests.
 *
 * Tiles stay in memory only, since they would tell where somebody was.
 */
internal class OpenPlaces(
    private val http: () -> HttpPort,
    /** The names of towns, from the weather's service. */
    private val towns: suspend (String) -> WeatherAnswer<List<Spot>>,
    private val clock: Clock,
    private val client: String,
    /** The address of the person's own Overpass server. Blank: none. */
    private val own: () -> String = { "" },
    private val language: () -> String = { Locale.getDefault().language },
    private val work: CoroutineContext = Dispatchers.Default,
) : PlacesPort {
    private class Kept<T>(val atMs: Long, val value: T)

    private class Lru<K, V>(private val most: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > most
    }

    private var address: Kept<String>? = null
    private val tiles = Lru<TileId, Kept<List<TilePlace>>>(MOST_TILES)
    private val details = Lru<String, Kept<Map<String, String>>>(MOST_DETAILS)

    /** Until then Private.coffee isn't asked, and Nominatim not. */
    private var busyUntilMs = 0L
    private var refusedUntilMs = 0L
    private val turn = Mutex()
    private var askedAtMs = -SECOND_MS

    private class Refused(val reason: String) : Exception()

    override suspend fun search(query: String, near: String?, limit: Int, here: Here.At?, towards: NavDestination?): PlacesResponse {
        if (query.length > 400 || (near?.length ?: 0) > 160) return PlacesResponse.Unavailable("use a shorter query and area")
        val (what, area) = if (near == null && here == null) IN_TOWN.matchEntire(query)?.destructured?.let { (a, b) -> a to b } ?: (query to null) else query to near
        return try {
            val town = area?.let { town(it) ?: return PlacesResponse.Unavailable("it doesn't know a town called \"${it.take(60)}\"") }
            val from = town ?: here?.let { Spot(null, it.latitude, it.longitude) }
                ?: return PlacesResponse.Unavailable("it needs a town to look in, or where you are")
            val wish = PlaceKinds.of(what)
            if (wish.whole.isEmpty()) return PlacesResponse.Unavailable("it needs to know what to look for")
            val end = towards?.takeIf { town == null }?.let { end(it, from) }
            val found = find(wish, from, end)
            val known = details(found, wish)
            val fitting = found.filter { fits(it, wish, known) }.filter { known[it.osm]?.get("access") !in PRIVATE }.take(limit)
            PlacesResponse.Results(
                fitting.mapNotNull { record(it, known[it.osm]) }, clock.nowMillis(), SERVICE, credit = CREDIT, area = town?.name, onTheWay = end != null,
                doubt = "I don't know what the other restaurants serve".takeIf { wish.cuisine != null && known.isEmpty() }, noHours = found.isNotEmpty() && known.isEmpty(),
            )
        } catch (e: Refused) {
            PlacesResponse.Unavailable(e.reason)
        }
    }

    private suspend fun town(name: String): Spot? {
        val asked = if (name.any(Char::isDigit)) Towns.of(name) ?: return null else name
        suspend fun ask(words: String) = when (val a = towns(words)) {
            is WeatherAnswer.Found -> a.value.firstOrNull()
            is WeatherAnswer.Unavailable -> throw Refused("the town couldn't be looked up")
        }
        // The service wants a comma before a state. People don't say one.
        return ask(asked) ?: asked.trim().takeIf { ' ' in it && ',' !in it }?.let { ask("${it.substringBeforeLast(' ')}, ${it.substringAfterLast(' ')}") }
    }

    /** Where a route ends, if that says anything of the way there: of an address only the town is looked up, which is no direction within it. */
    private suspend fun end(to: NavDestination, from: Spot): Spot? {
        val (lat, lon) = to.latitude to to.longitude
        if (lat != null && lon != null) return Spot(null, lat, lon)
        val found = Towns.of(to.address ?: to.label)?.let { (towns(it) as? WeatherAnswer.Found)?.value?.firstOrNull() } ?: return null
        return found.takeIf { distance(from, it.latitude, it.longitude) > FAR_M }
    }

    // ---- the tiles

    /** The places that may be meant, best first. It looks further out, a ring at a time, until there are some that nothing nearer can beat. */
    private suspend fun find(wish: PlaceWish, from: Spot, end: Spot?): List<TilePlace> {
        val ring = if (end == null) rings(from) else ahead(from, end)
        val all = ArrayList<TilePlace>()
        val seen = HashSet<TileId>()
        val enough = if (wish.cuisine != null) MOST_FOUND else if (wish.name.isEmpty()) ENOUGH else ENOUGH_NAMED
        val began = clock.nowMillis()
        var good = emptyList<TilePlace>()
        for ((i, wave) in ring.withIndex()) {
            val got = try {
                withTimeoutOrNull(SEARCH_MS - (clock.nowMillis() - began)) { load(wave.filter(seen::add)) } ?: throw Refused("the map service didn't answer in time")
            } catch (e: Refused) {
                // What was found nearer by is still right.
                return good.ifEmpty { throw e }
            }
            all += got.flatten()
            good = candidates(wish, all, from, end)
            val sure = if (end != null) Double.MAX_VALUE else edge(from, i + 1)
            if (good.count { distance(from, it.latitude, it.longitude) <= sure } >= enough) return good
            // In a big town the tiles are large, and out in the country there are many of them.
            if (good.isNotEmpty() && (all.size > MANY_PLACES || clock.nowMillis() - began > LONG_MS) || all.size > MOST_PLACES) return good
        }
        return good
    }

    /** How far around [from] everything is known with [ring] rings around its tile. */
    private fun edge(from: Spot, ring: Int): Double {
        val (x, y) = TileId.position(from.latitude, from.longitude)
        val tile = TileId.of(from.latitude, from.longitude)
        val left = minOf(x - tile.x + ring, tile.x + 1 + ring - x, y - tile.y + ring, tile.y + 1 + ring - y)
        return left * distance(from, from.latitude, from.longitude + 360.0 / TileId.COUNT)
    }

    private fun square(x: Int, y: Int, around: Int) = (-around..around).flatMap { dx -> (-around..around).map { dy -> Triple(dx, dy, maxOf(abs(dx), abs(dy))) } }
        .filter { y + it.second in 0 until TileId.COUNT }.map { TileId((x + it.first).mod(TileId.COUNT), y + it.second) to it.third }

    private fun rings(from: Spot): List<List<TileId>> {
        val at = TileId.of(from.latitude, from.longitude)
        return (1..MOST_RINGS).map { r -> square(at.x, at.y, r).filter { it.second == r || r == 1 }.map { it.first } }
    }

    /** Along the straight line to [end], as far as is worth a stop now. */
    private fun ahead(from: Spot, end: Spot): List<List<TileId>> {
        val (x, y) = TileId.position(from.latitude, from.longitude)
        val (toX, toY) = TileId.position(end.latitude, end.longitude)
        val far = hypot(toX - x, toY - y)
        return (0..minOf(MOST_AHEAD, ceil(far).toInt())).map { step ->
            val part = if (far == 0.0) 0.0 else (step / far).coerceAtMost(1.0)
            square((x + (toX - x) * part).toInt(), (y + (toY - y) * part).toInt(), 1).map { it.first }
        }
    }

    private suspend fun load(wanted: List<TileId>): List<List<TilePlace>> = coroutineScope {
        val now = clock.nowMillis()
        val base = address()
        val gate = Semaphore(AT_ONCE)
        wanted.map { id ->
            async {
                synchronized(tiles) { tiles[id] }?.takeIf { now - it.atMs in 0 until TILES_MS }?.value ?: gate.withPermit {
                    val response = asked { http().bytes(base.replace("{z}", "${TileId.ZOOM}").replace("{x}", "${id.x}").replace("{y}", "${id.y}"), mapOf("User-Agent" to client)) }
                    // The sea has no tiles.
                    val read = if (response.status == 404 || response.status == 204) emptyList() else {
                        if (response.status !in 200..299) throw Refused("the map service answered with an error")
                        withContext(work) { runCatching { PlaceTile.read(id, response.body, language()).filter { it.kind !in NEVER_ASKED } }.getOrNull() } ?: throw Refused("the map service's answer couldn't be read")
                    }
                    read.also { synchronized(tiles) { tiles[id] = Kept(now, it) } }
                }
            }
        }.awaitAll()
    }

    /** Where this week's tiles are. */
    private suspend fun address(): String {
        val now = clock.nowMillis()
        address?.takeIf { now - it.atMs in 0 until ADDRESS_MS }?.let { return it.value }
        val response = asked { http().get(TILES, mapOf("User-Agent" to client, "Accept" to "application/json")) }
        val root = if (response.status in 200..299) runCatching { AssistantJson.parseToJsonElement(response.body) as? JsonObject }.getOrNull() else null
        val found = ((root?.get("tiles") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content
        // Where somebody is goes to that host and no other, whatever the answer says.
        if (found == null || !found.startsWith(TILES_HOST) || "{z}" !in found || "{x}" !in found || "{y}" !in found) throw Refused("the map service's answer couldn't be read")
        address = Kept(now, found)
        return found
    }

    private suspend fun <T> asked(call: suspend () -> T): T = try {
        call()
    } catch (_: IOException) {
        throw Refused("the map service couldn't be reached")
    }

    // ---- which of them

    private fun candidates(wish: PlaceWish, all: List<TilePlace>, from: Spot, end: Spot?): List<TilePlace> {
        val byKind = wish.kinds - ONLY_BY_NAME
        val named = all.filter { it.kind !in NEVER_BY_NAME }
        val whole = if (wish.whole.isEmpty()) emptyList() else named.filter { called(it, wish.whole) }
        val found = when {
            // "Gas station", "Mexican restaurant".
            wish.name.isEmpty() && byKind.isNotEmpty() -> all.filter { it.kind in byKind }
            // "Kroger pharmacy", also where the name on the map is only one of the two words.
            byKind.isNotEmpty() -> whole.ifEmpty { all.filter { it.kind in byKind && called(it, wish.name) } }
            else -> whole
        }
        val order = if (end == null) compareBy { distance(from, it.latitude, it.longitude) } else {
            val straight = distance(from, end.latitude, end.longitude)
            // What leads off the way counts most, then how soon it comes.
            compareBy<TilePlace> { p -> distance(from, p.latitude, p.longitude).let { it + distance(end, p.latitude, p.longitude) - straight + it / 4 } }
        }
        return (if (wish.name.isEmpty()) found else closest(found, wish.whole.joinToString(" "))).sortedWith(order)
            // One place can be on the map as a point and as a building, and only one of them with its name.
            .let { sorted ->
                sorted.filterIndexed { i, p ->
                    sorted.withIndex().none { (j, o) ->
                        i != j && o.kind == p.kind && metres(o.latitude, o.longitude, p.latitude, p.longitude) < SAME_M &&
                                (if (o.name == p.name) j < i else p.name == null)
                    }
                }
            }.take(MOST_FOUND)
    }

    /** "Target" is no "Police Target Substation", and not the optician inside it either where the store itself is there. */
    private fun closest(found: List<TilePlace>, name: String): List<TilePlace> {
        fun names(p: TilePlace) = p.names.map(PlaceKinds::plain).map { it.removePrefix("the ") }
        val exact = found.filter { name in names(it) }
        val begins = found.filter { p -> names(p).any { it.startsWith("$name ") } && exact.none { metres(it.latitude, it.longitude, p.latitude, p.longitude) < INSIDE_M } }
        return (exact + begins).ifEmpty { found }
    }

    /** Every word that was said begins a word of its name. */
    private fun called(p: TilePlace, words: List<String>) = p.names.any { n ->
        val name = PlaceKinds.plain(n).split(' ')
        words.all { w -> name.any { if (w.length < 4) it == w else it.startsWith(w) } }
    }

    private fun fits(p: TilePlace, wish: PlaceWish, known: Map<String?, Map<String, String>>): Boolean {
        val cuisine = wish.cuisine ?: return true
        if (wish.name.isNotEmpty()) return true
        val serves = known[p.osm]?.get("cuisine").orEmpty().split(';').map { it.trim().lowercase() }
        return cuisine in serves || cuisine == "sushi" && "japanese" in serves || p.names.any { PlaceKinds.of(it).cuisine == cuisine }
    }

    // ---- what else is known of them

    /** By [TilePlace.osm]: OpenStreetMap's tags. Empty where nobody answered. */
    private suspend fun details(found: List<TilePlace>, wish: PlaceWish): Map<String?, Map<String, String>> {
        val ids = found.take(if (wish.cuisine != null) MOST_FOUND else MOST_ASKED).mapNotNull { it.osm }
        val now = clock.nowMillis()
        val known = synchronized(details) { ids.mapNotNull { id -> details[id]?.takeIf { now - it.atMs in 0 until DETAILS_MS }?.let { id to it.value } } }.toMap()
        val missing = ids - known.keys
        if (missing.isEmpty()) return known.toMap<String?, Map<String, String>>()
        val server = own().trim()
        val rows = withTimeoutOrNull(DETAILS_WAIT_MS) {
            if (server.isNotEmpty()) overpass(overpassAt(server), missing) else publicOverpass(missing) ?: nominatim(missing)
        }.orEmpty()
        // One that has no tags any more is gone, and known to have none.
        if (rows.isNotEmpty()) synchronized(details) { missing.forEach { details[it] = Kept(now, rows[it].orEmpty()) } }
        return known + if (rows.isEmpty()) emptyMap() else missing.associateWith { rows[it].orEmpty() }
    }

    private suspend fun publicOverpass(ids: List<String>): Map<String, Map<String, String>>? {
        if (clock.nowMillis() < busyUntilMs) return null
        // It answers within a second, or not soon. The rest of the time is for the other service.
        val rows = withTimeoutOrNull(OVERPASS_WAIT_MS) { overpass(DETAILS, ids) }
        if (rows == null) busyUntilMs = clock.nowMillis() + BUSY_MS
        return rows
    }

    /** Null where it didn't answer. */
    private suspend fun overpass(url: String, ids: List<String>): Map<String, Map<String, String>>? {
        fun of(letter: Char, word: String) = ids.filter { it[0] == letter }.takeIf { it.isNotEmpty() }?.joinToString(",", "$word(id:", ");") { it.drop(1) }.orEmpty()
        val question = "[out:json][timeout:3][maxsize:4194304];(${of('n', "node")}${of('w', "way")}${of('r', "rel")});out tags;"
        val answer = reached { http().post(HttpRequest(url, mapOf("User-Agent" to client, "Content-Type" to "application/x-www-form-urlencoded"), "data=" + URLEncoder.encode(question, "UTF-8"))) }
        val root = answer?.takeIf { it.status in 200..299 }?.let { json(it.body) as? JsonObject }
        return (root?.get("elements") as? JsonArray)?.objects()?.associate { o -> id(o.str("type"), o["id"]) to tags(o.objOrNull("tags")) }?.ifEmpty { null }
    }

    /** What Nominatim has of the same places, with the names OpenStreetMap gives it. https://nominatim.org/release-docs/latest/api/Lookup/ */
    private suspend fun nominatim(ids: List<String>): Map<String, Map<String, String>>? = turn.withLock {
        if (clock.nowMillis() < refusedUntilMs) return null
        delay(askedAtMs + SECOND_MS - clock.nowMillis())
        askedAtMs = clock.nowMillis()
        val list = ids.take(MOST_LOOKED_UP).joinToString(",") { it[0].uppercaseChar() + it.drop(1) }
        val answer = reached { http().get("$LOOKUP?osm_ids=$list&format=jsonv2&extratags=1&addressdetails=1", mapOf("User-Agent" to client, "Accept" to "application/json")) }
        if (answer?.status in REFUSED) refusedUntilMs = clock.nowMillis() + DAY_MS
        (answer?.takeIf { it.status in 200..299 }?.let { json(it.body) as? JsonArray })?.objects()?.associate { o ->
            val at = o.objOrNull("address")
            // Without a number the street is only the nearest one, which nobody wrote down.
            val address = at?.str("house_number")?.let { house ->
                mapOf("addr:housenumber" to house, "addr:street" to at.str("road"), "addr:city" to TOWNS.firstNotNullOfOrNull(at::str))
            }.orEmpty().mapNotNull { (k, v) -> v?.let { k to it } }
            id(o.str("osm_type"), o["osm_id"]) to tags(o.objOrNull("extratags")) + address
        }?.ifEmpty { null }
    }

    private suspend fun reached(call: suspend () -> HttpResponse): HttpResponse? = try {
        call()
    } catch (_: IOException) {
        null
    }

    private fun json(text: String) = runCatching { AssistantJson.parseToJsonElement(text) }.getOrNull()
    private fun JsonArray.objects() = mapNotNull { it as? JsonObject }
    private fun id(type: String?, number: JsonElement?) = "${type?.firstOrNull()}${(number as? JsonPrimitive)?.content}"
    private fun tags(of: JsonObject?) = of.orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.take(MOST_TAG)?.let { k to it } }.toMap()

    private fun record(p: TilePlace, tags: Map<String, String>?): PlaceRecord? {
        val (type, number) = when (p.osm?.first()) {
            'n' -> "node" to p.osm.drop(1)
            'w' -> "way" to p.osm.drop(1)
            'r' -> "relation" to p.osm.drop(1)
            else -> null to null
        }
        val house = listOfNotNull(tags?.get("addr:housenumber"), tags?.get("addr:street")).takeIf { tags?.get("addr:street") != null }?.joinToString(" ")
        return PlaceRecord(
            id = p.osm ?: "${p.latitude},${p.longitude}", name = p.name ?: tags?.get("brand") ?: tags?.get("operator") ?: PlaceKinds.label(p.kind),
            address = house?.let { listOfNotNull(it, tags?.get("addr:city")).joinToString(", ") }.orEmpty(), latitude = p.latitude, longitude = p.longitude,
            hours = OsmHours.read(tags?.get("opening_hours")), sourceUrl = if (type != null) "https://www.openstreetmap.org/$type/$number" else CREDIT.url, category = p.kind,
        )
    }

    private fun distance(from: Spot, latitude: Double, longitude: Double) = metres(from.latitude, from.longitude, latitude, longitude)

    internal companion object {
        const val SERVICE = "OpenStreetMap"
        val CREDIT = SourceName("\u00a9 OpenMapTiles, \u00a9 OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")

        const val TILES_HOST = "https://tiles.openfreemap.org/"
        const val TILES = "${TILES_HOST}planet"
        const val DETAILS = "https://overpass.private.coffee/api/interpreter"
        const val LOOKUP = "https://nominatim.openstreetmap.org/lookup"

        /** It can be typed as people know it, without the last part. */
        fun overpassAt(server: String) = server.trimEnd('/').let { if (it.endsWith("/interpreter")) it else "${it.removeSuffix("/api")}/api/interpreter" }

        /** What the operator lets one app load at a time. */
        const val AT_ONCE = 4
        const val SEARCH_MS = 9_000L
        const val LONG_MS = 4_000L
        const val DETAILS_WAIT_MS = 3_500L
        const val OVERPASS_WAIT_MS = 1_500L
        const val BUSY_MS = 10_000L
        const val SECOND_MS = 1_000L
        const val DAY_MS = 24 * 60 * 60_000L

        /** By which a server says that it doesn't want this app, or no more of it. */
        val REFUSED = setOf(403, 418, 429)
        const val MOST_LOOKED_UP = 50
        val TOWNS = listOf("city", "town", "village", "municipality", "hamlet")

        /** New tiles come once a week. */
        const val ADDRESS_MS = 12 * 60 * 60_000L
        const val TILES_MS = 60 * 60_000L
        const val DETAILS_MS = 6 * 60 * 60_000L
        const val MOST_TILES = 130
        const val MOST_DETAILS = 400

        /** 121 tiles, 7 to 11 km in each direction in most of the US and Europe. */
        const val MOST_RINGS = 5
        const val MOST_AHEAD = 10
        const val ENOUGH = 5
        const val ENOUGH_NAMED = 2

        /** About 1.5 MB of tiles in a big town, and twice that. */
        const val MANY_PLACES = 6_000
        const val MOST_PLACES = 12_000
        const val MOST_FOUND = 40
        const val MOST_ASKED = 15
        const val MOST_TAG = 300
        const val SAME_M = 60.0
        const val INSIDE_M = 150.0
        const val FAR_M = 10_000.0

        val PRIVATE = setOf("private", "no", "employees", "permit")

        /** The tiles have no such kind. */
        val ONLY_BY_NAME = setOf("car_wash", "rest_area")

        /** Most of what is on a tile. No kind that can be asked for, and at most named after what it stands at. */
        val NEVER_ASKED = setOf(
            "bus_stop", "tram_stop", "subway_entrance", "train_station_entrance", "bicycle_parking", "motorcycle_parking", "bicycle_rental", "gate", "lift_gate", "sally_port", "bollard",
            "cycle_barrier", "waste_basket", "recycling", "post_box", "telephone", "shelter", "swimming_pool", "basin", "brownfield", "board", "sign", "map", "guidepost", "route_marker",
            "cemetery", "grave_yard", "drinking_water",
        )

        /** Things that carry the name of what they stand at. */
        val NEVER_BY_NAME = setOf("parking", "atm", "charging_station", "toilets")
        private val IN_TOWN = Regex("(?i)(.+?)\\s+(?:in|near)\\s+(\\S.*)")
    }
}
