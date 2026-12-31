// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpBytes
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.core.Clock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.time.DayOfWeek
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the open map services are sent, and what is made of their answers. The map here is made up. */
class OpenPlacesTest {
    private class Dot(val id: Long, val name: String?, val kind: String, val latitude: Double, val longitude: Double)

    private val here = Here.At(40.004, -83.004, 30.0, 0)
    private val dots = arrayListOf(
        Dot(21, "Far Fuel", "fuel", 40.012, -83.004), Dot(12, "Near Fuel", "fuel", 40.005, -83.004), Dot(31, null, "fuel", 40.0051, -83.004),
        Dot(41, "Lantern Pharmacy", "pharmacy", 40.006, -83.0), Dot(51, "Target", "department_store", 40.02, -83.0), Dot(61, "Target Optical", "optician", 40.0201, -83.0),
        Dot(71, "Police Target Range", "police", 40.004, -83.003), Dot(81, "Casa Azul", "restaurant", 40.0, -83.01), Dot(91, "Noodle House", "restaurant", 40.003, -83.004),
        Dot(101, "Target", "bus_stop", 40.004, -83.005),
    )
    private val sent = ArrayList<HttpRequest>()
    private var index = """{"tiles":["https://tiles.openfreemap.org/planet/v1/{z}/{x}/{y}.pbf"]}"""
    private var tags: String? = """{"elements":[
        {"type":"way","id":1,"tags":{"addr:housenumber":"12","addr:street":"Example Street","addr:city":"Columbus","opening_hours":"Mo-Fr 06:00-22:00; Sa,Su off"}},
        {"type":"node","id":4,"tags":{"opening_hours":"sunrise-sunset"}},{"type":"node","id":8,"tags":{"cuisine":"mexican;tex-mex"}}]}"""
    private var lookup: String? = null
    private var own = ""
    private var now = 1_000L
    private var broken: ByteArray? = null
    private var down = false

    private val http = object : HttpPort {
        override suspend fun post(request: HttpRequest): HttpResponse {
            sent += request
            return tags?.let { HttpResponse(200, it) } ?: HttpResponse(504, "<html>too busy</html>")
        }

        override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
            sent += HttpRequest(url, headers, "")
            if (down) throw IOException("no route")
            if ("nominatim" in url) return lookup?.let { HttpResponse(200, it) } ?: HttpResponse(403, "blocked")
            return HttpResponse(200, index)
        }

        override suspend fun bytes(url: String, headers: Map<String, String>): HttpBytes {
            sent += HttpRequest(url, headers, "")
            val (x, y) = url.removeSuffix(".pbf").split('/').takeLast(2).map { it.toInt() }
            return HttpBytes(200, broken ?: tile(TileId(x, y)))
        }

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int = error("not here")
    }
    private val towns = HashMap<String, Spot>()
    private val open = OpenPlaces({ http }, { WeatherAnswer.Found(listOfNotNull(towns[it])) }, Clock { now }, clientName("1.2"), { own }, { "en" }, EmptyCoroutineContext)

    // ---- a tile, as the format has it: field and type, then a number or a length and that much

    private fun ByteArrayOutputStream.number(value: Long) = apply {
        var v = value
        while (v and 0x7fL.inv() != 0L) { write((v and 0x7f or 0x80).toInt()); v = v ushr 7 }
        write(v.toInt())
    }

    private fun message(vararg fields: Pair<Int, Any>) = ByteArrayOutputStream().apply {
        for ((field, value) in fields) {
            val bytes = when (value) { is Long -> null; is String -> value.toByteArray(); else -> value as ByteArray }
            number(field * 8L + if (bytes == null) 0 else 2)
            if (bytes == null) number(value as Long) else { number(bytes.size.toLong()); write(bytes) }
        }
    }.toByteArray()

    private fun numbers(vararg values: Long) = ByteArrayOutputStream().apply { values.forEach { number(it) } }.toByteArray()

    private fun tile(at: TileId): ByteArray {
        val there = dots.filter { TileId.of(it.latitude, it.longitude) == at }
        val values = there.flatMap { listOfNotNull(it.name, it.kind) }.distinct()
        val features = there.map { d ->
            val (x, y) = TileId.position(d.latitude, d.longitude)
            val tags = listOfNotNull(d.name?.let { 0L to values.indexOf(it).toLong() }, 1L to values.indexOf(d.kind).toLong()).flatMap { it.toList() }
            2 to message(1 to d.id, 2 to numbers(*tags.toLongArray()), 3 to 1L, 4 to numbers(9, ((x - at.x) * 4096).toLong() * 2, ((y - at.y) * 4096).toLong() * 2)) as Any
        }
        val poi = message(15 to 2L, 1 to "poi", *features.toTypedArray(), 3 to "name", 3 to "subclass", *values.map { 4 to message(1 to it) as Any }.toTypedArray(), 5 to 4096L)
        return message(3 to message(15 to 2L, 1 to "building", 2 to message(1 to 7L)), 3 to poi)
    }

    private suspend fun ask(query: String, near: String? = null, from: Here.At? = here, towards: NavDestination? = null) = open.search(query, near, 5, from, towards)

    private suspend fun names(query: String, near: String? = null, from: Here.At? = here, towards: NavDestination? = null) =
        (ask(query, near, from, towards) as PlacesResponse.Results).places.map { it.name }

    @Test
    fun theMapServiceLearnsSquaresOfTheMapAndNeverWhatIsLookedForNorWhere() = runTest {
        val found = ask("the nearest gas station") as PlacesResponse.Results
        assertEquals("nearest first, and one that is there twice only once", listOf("Near Fuel", "Far Fuel"), found.places.map { it.name })
        val near = found.places.first()
        assertEquals("12 Example Street, Columbus" to "https://www.openstreetmap.org/way/1", near.address to near.sourceUrl)
        assertEquals(DayHours.Open(listOf(OpenInterval(360, 1320))) to DayHours.Closed, near.hours!!.on(DayOfWeek.MONDAY) to near.hours!!.on(DayOfWeek.SATURDAY))
        assertNull("nobody knows", found.places.last().hours)
        assertEquals(40.005, near.latitude!!, 0.0001)
        assertTrue(found.credit!!.words.contains("OpenStreetMap contributors"))

        val tiles = sent.filter { it.url.endsWith(".pbf") }
        assertTrue(tiles.all { Regex("https://tiles\\.openfreemap\\.org/planet/v1/14/\\d+/\\d+\\.pbf").matches(it.url) })
        assertEquals(tiles.size, tiles.map { it.url }.toSet().size)
        assertTrue(sent.all { it.headers["User-Agent"] == "Autobahn/1.2 (+https://github.com/quantumbagel/autobahn)" })
        val asked = sent.single { it.body.isNotEmpty() }
        assertEquals("https://overpass.private.coffee/api/interpreter", asked.url)
        assertEquals("data=[out:json][timeout:3][maxsize:4194304];(node(id:2);way(id:1););out tags;", URLDecoder.decode(asked.body, "UTF-8"))
        assertFalse(sent.any { r -> listOf("40.0", "83.0", "gas", "fuel").any { it in r.url + r.body } })
        sent.clear()
        ask("gas station")
        assertTrue("kept in memory for a while", sent.isEmpty())
    }

    @Test
    fun aNameIsFoundAsItIsCalledAndACuisineByWhatThePlaceServes() = runTest {
        assertEquals(listOf("Target"), names("the nearest Target"))
        assertEquals(listOf("Casa Azul"), names("a Mexican restaurant"))
        assertEquals(listOf("Lantern Pharmacy"), names("lantern pharmacy"))
        assertEquals(emptyList<String>(), names("Zorblatt Emporium"))
        val busy = OpenPlacesTest().apply { tags = null }
        val unsure = busy.ask("a Mexican restaurant") as PlacesResponse.Results
        assertTrue(unsure.places.isEmpty() && unsure.doubt != null)
        val fuel = busy.ask("gas station") as PlacesResponse.Results
        assertTrue("too busy means unknown", fuel.places.first().hours == null && fuel.noHours)
    }

    @Test
    fun whereTheHoursServerIsTooBusyNominatimIsAskedOnceASecondAndNeverAgainThatDayIfItSaysNo() = runTest {
        fun asked(where: String) = sent.count { where in it.url }
        tags = null
        lookup = """[{"osm_type":"way","osm_id":1,"address":{"house_number":"12","road":"Example Street","town":"Columbus"},"extratags":{"opening_hours":"Mo-Fr 06:00-22:00"}},
            {"osm_type":"node","osm_id":2,"address":{"road":"Only Near It"},"extratags":null}]"""
        val found = ask("gas station") as PlacesResponse.Results
        assertEquals("12 Example Street, Columbus" to DayHours.Open(listOf(OpenInterval(360, 1320))), found.places.first().let { it.address to it.hours!!.on(DayOfWeek.MONDAY) })
        assertEquals("the nearest street is no address", "", found.places.last().address)
        assertFalse(found.noHours)
        val request = sent.last()
        assertEquals("https://nominatim.openstreetmap.org/lookup?osm_ids=W1,N2&format=jsonv2&extratags=1&addressdetails=1", request.url)
        assertEquals("Autobahn/1.2 (+https://github.com/quantumbagel/autobahn)", request.headers["User-Agent"])

        lookup = null
        val before = testScheduler.currentTime
        assertTrue((ask("pharmacy") as PlacesResponse.Results).noHours)
        assertEquals("a second after the last one", 1_000, testScheduler.currentTime - before)
        assertEquals("it wanted to be left alone for ten seconds", 1, asked("private.coffee"))
        now += 60 * 60_000
        assertTrue((ask("Target") as PlacesResponse.Results).noHours)
        assertEquals("Private.coffee is tried again, and Nominatim, which said no, isn't", 2 to 2, asked("private.coffee") to asked("nominatim"))

        val home = OpenPlacesTest().apply { own = "https://maps.example.test/api/" }
        assertFalse((home.ask("gas station") as PlacesResponse.Results).noHours)
        home.tags = null
        assertTrue((home.ask("pharmacy") as PlacesResponse.Results).noHours)
        assertEquals("who has a server of their own asks nobody else", setOf("https://maps.example.test/api/interpreter"), home.sent.filter { "openfreemap" !in it.url }.map { it.url }.toSet())
    }

    @Test
    fun aTownIsLookedInAndOnTheWayMeansTowardsTheDestination() = runTest {
        towns["Columbus, Ohio"] = Spot("Columbus, Ohio", 40.004, -83.004)
        val found = ask("gas station", "Columbus Ohio", null) as PlacesResponse.Results
        assertEquals("Columbus, Ohio" to 2, found.area to found.places.size)
        assertEquals(2, names("gas stations in Columbus Ohio", from = null).size)
        assertTrue(ask("gas station", "Nowhere", null) is PlacesResponse.Unavailable)
        dots += Dot(111, "South Fuel", "fuel", 39.998, -83.004)
        assertEquals("Near Fuel", names("gas").first())
        val south = NavDestination(null, "Lake", null, 39.5, -83.004)
        assertEquals(listOf("South Fuel", "Near Fuel", "Far Fuel"), OpenPlacesTest().also { it.dots += dots.last() }.names("gas", towards = south))
    }

    @Test
    fun aWrongAnswerIsSaidToBeOneAndSendsThePhoneNowhereElse() = runTest {
        index = """{"tiles":["https://elsewhere.example.test/{z}/{x}/{y}.pbf"]}"""
        assertTrue(ask("gas") is PlacesResponse.Unavailable)
        assertTrue(sent.all { it.url.startsWith("https://tiles.openfreemap.org/") })
        for (bytes in listOf(byteArrayOf(26, 127), byteArrayOf(26, 4, 10, 3, 112), ByteArray(40) { -1 })) {
            val r = OpenPlacesTest().apply { broken = bytes }.ask("gas")
            assertEquals("the map service's answer couldn't be read", (r as? PlacesResponse.Unavailable)?.reason)
        }
        assertEquals("the map service couldn't be reached", (OpenPlacesTest().apply { down = true }.ask("gas") as PlacesResponse.Unavailable).reason)
    }

    @Test
    fun hoursAreReadOnlyWhereAWeekSaysAllOfThem() {
        fun on(text: String, day: DayOfWeek) = OsmHours.read(text)?.on(day)
        fun open(vararg spans: Pair<Int, Int>) = DayHours.Open(spans.map { OpenInterval(it.first * 60, it.second * 60) })
        assertEquals(open(0 to 24), on("24/7", DayOfWeek.SUNDAY))
        assertEquals(open(6 to 25), on("Mo-Fr 06:00-01:00, Sa,Su 07:00-01:00", DayOfWeek.FRIDAY))
        assertEquals(open(7 to 25), on("Mo-Fr 06:00-01:00, Sa,Su 07:00-01:00", DayOfWeek.SATURDAY))
        assertEquals(open(10 to 14, 16 to 20), on("Mo-Su,PH 10:00-14:00,16:00-20:00; We off", DayOfWeek.TUESDAY))
        assertEquals(DayHours.Closed, on("Mo-Su 10:00-14:00; We off; PH off", DayOfWeek.WEDNESDAY))
        assertEquals("over the weekend", open(9 to 12), on("Fr-Mo 09:00-12:00", DayOfWeek.SUNDAY))
        for (more in listOf("Mo-Fr sunrise-sunset", "Apr-Oct: Mo-Su 08:00-20:00", "Mo-Fr 08:00+", "Mo[1] 10:00-12:00", "\"by appointment\"", "Mo-Fr 08:00-18:00 || \"call us\"", "Sa", "")) {
            assertNull(more, OsmHours.read(more))
        }
    }
}
