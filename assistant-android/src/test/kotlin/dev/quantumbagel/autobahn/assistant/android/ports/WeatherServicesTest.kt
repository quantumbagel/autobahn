// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.WeatherAnswer
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.core.Clock
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the weather services are sent, and that an answer they shouldn't give is no weather and no "all clear". */
class WeatherServicesTest {
    private var now = 1_798_653_900_000 // 13:05 on 30 December 2026 in New York.
    private val http = RecordingHttp()
    private val services = WeatherServices({ http }, Clock { now }, clientName("1.2"))
    private val here = Spot(null, 39.961, -82.999)
    private val newYork = ZoneId.of("America/New_York")

    private val forecast = """{"timezone":"America/New_York","current":{"time":1798653600,"temperature_2m":2.1,"weather_code":3},
        "hourly":{"time":[1798650000,1798653600,1798657200],"temperature_2m":[1,2,null],"precipitation_probability":[0,null,90]},
        "daily":{"time":[1798606800],"temperature_2m_min":[-3],"temperature_2m_max":[4],"weather_code":[71]}}"""

    @Test
    fun aServiceGetsARoundedPositionAndNothingOfThePersonAndIsAskedOnce() = runTest {
        http.respond = { HttpResponse(200, forecast) }
        val f = (services.forecast(here) as WeatherAnswer.Found).value
        services.forecast(Spot("Columbus", 39.958, -83.002))
        val sent = http.requests.single()
        assertTrue(sent.url, "latitude=39.96&longitude=-83.00&" in sent.url)
        assertEquals(
            "which app asks, and neither whose nor on what",
            mapOf("User-Agent" to "Autobahn/1.2 (+https://github.com/quantumbagel/autobahn)", "Accept" to "application/json"), sent.headers,
        )
        assertEquals("the hour that runs; one without a temperature is left out", listOf(2.0), f.hours.map { it.temperature })
        assertEquals("2026-12-30", f.days.single().date.toString())
        now += 21 * 60_000
        services.forecast(here)
        assertEquals("kept for a while only", 2, http.requests.size)
    }

    @Test
    fun whatCannotBeReadIsNeitherWeatherNorAllClear() = runTest {
        for (body in listOf("", "[]", "{}", """{"timezone":"Nowhere/Else"}""", """{"features":"none"}""")) {
            http.respond = { HttpResponse(200, body) }
            assertTrue(body, services.forecast(here) is WeatherAnswer.Unavailable)
            assertTrue(body, services.warnings(here, newYork) is WeatherAnswer.Unavailable)
        }
        http.respond = { HttpResponse(400, """{"features":[]}""") }
        assertTrue("outside its area", services.warnings(here, newYork) is WeatherAnswer.Unavailable)
        http.requests.clear()
        assertNull("nobody is asked for Toronto", services.warnings(Spot(null, 43.65, -79.38), ZoneId.of("America/Toronto")))
        assertTrue(http.requests.isEmpty())

        http.respond = {
            HttpResponse(
                200, """{"features":[{"properties":{"event":"Wind Advisory","severity":"Moderate","ends":"2026-12-31T06:00:00-05:00"}},
                {"properties":{"event":"Winter Storm Warning","severity":"Severe","onset":"2026-12-30T18:00:00-05:00","ends":null,"expires":"2026-12-30T23:00:00-05:00"}},
                {"properties":{"event":"Flood Warning","severity":"Severe","ends":"2026-12-30T06:00:00-05:00"}},{"properties":{"severity":"Extreme"}}]}""",
            )
        }
        val found = (services.warnings(here, newYork) as WeatherAnswer.Found).value
        assertEquals("the severe one first, none that is over", listOf("Winter Storm Warning" to true, "Wind Advisory" to false), found.map { it.event to it.severe })
    }
}
