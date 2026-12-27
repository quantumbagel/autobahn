// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic links and addresses, in the formats the map services document or commonly use. */
class PlaceLinksTest {
    private fun place(text: String?) = (PlaceLinks.read(text) as? SharedPlace.Found)?.place

    private fun at(label: String, lat: Double = 39.96, lon: Double = -83.0) = Place(label, latitude = lat, longitude = lon)

    @Test
    fun geoLinksGiveAPositionANameOrWords() {
        assertEquals(at("39.96, -83.0"), place("geo:39.96,-83.0"))
        assertEquals(at("39.96, -83.0"), place("geo:39.96,-83.0;u=35?z=12"))
        assertEquals(at("Example Garden"), place("geo:0,0?q=39.96,-83.0(Example%20Garden)"))
        assertEquals(at("Example Garden"), place("geo:39.9,-83.1?q=39.96,-83.0(Example+Garden)&z=17"))
        assertEquals(Place("1 Example Road, Town"), place("geo:0,0?q=1%20Example%20Road%2C%20Town"))
        assertEquals(SharedPlace.Nothing, PlaceLinks.read("geo:0,0"))
        assertEquals(SharedPlace.Nothing, PlaceLinks.read("geo:95,10"))
        assertEquals(at("39.96, -83.0"), place("google.navigation:q=39.96,-83.0"))
        assertEquals(at("39.96, -83.0"), place("(geo:39.96,-83.0)."))
    }

    @Test
    fun mapWebsitesGiveWhatTheirLinkSays() {
        assertEquals(
            "the pin, not where the map was looking", at("Example Garden"),
            place("https://www.google.com/maps/place/Example+Garden/@39.9,-83.1,17z/data=!3m1!4b1!4m5!3m4!1s0x0:0x0!8m2!3d39.96!4d-83.0"),
        )
        assertEquals(at("Example Garden"), place("https://www.google.co.uk/maps/place/Example+Garden/@39.96,-83.0,17z"))
        assertEquals(Place("Example Garden"), place("https://www.google.com/maps/search/?api=1&query=Example%20Garden"))
        assertEquals(at("39.96, -83.0"), place("https://www.google.com/maps/dir/?api=1&destination=39.96%2C-83.0"))
        assertEquals(at("39.96, -83.0"), place("https://maps.google.com/?q=39.96,-83.0"))
        assertEquals(at("39.96, -83.0"), place("https://www.openstreetmap.org/?mlat=39.96&mlon=-83.0#map=17/1/2"))
        assertEquals(at("39.96, -83.0"), place("https://www.openstreetmap.org/#map=17/39.96/-83.0"))
        assertEquals(at("Example Garden"), place("https://maps.apple.com/?ll=39.96,-83.0&q=Example%20Garden"))
        assertEquals(
            Place("Example Garden", address = "1 Example Road"),
            place("https://maps.apple.com/?address=1%20Example%20Road&q=Example%20Garden"),
        )
        assertEquals(at("39.96, -83.0"), place("https://waze.com/ul?ll=39.96%2C-83.0&navigate=yes"))
        assertEquals(at("39.96, -83.0"), place("https://osmand.net/map?pin=39.96,-83.0#15/1/2"))
    }

    @Test
    fun aShortLinkIsNeverResolvedOnlyTheWordsBesideItCount() {
        assertEquals(
            Place("Example Garden", address = "1 Example Road, Town"),
            place("Example Garden\n1 Example Road, Town\nhttps://maps.app.goo.gl/AbCdEf123"),
        )
        assertEquals(
            SharedPlace.LinkOnly("https://maps.app.goo.gl/AbCdEf123"), PlaceLinks.read("https://maps.app.goo.gl/AbCdEf123"),
        )
        assertEquals(
            "words name it, the link knows the position", at("Example Garden"),
            place("Example Garden https://maps.google.com/?q=39.96,-83.0"),
        )
    }

    @Test
    fun theSubjectOnlyNamesAPlaceThatHasNoName() {
        fun named(text: String, subject: String?) = (PlaceLinks.read(text, subject) as SharedPlace.Found).place
        assertEquals(at("Example Garden"), named("https://maps.google.com/?q=39.96,-83.0", " Example Garden "))
        assertEquals(at("39.96, -83.0"), named("39.96, -83.0", "  "))
        assertEquals("the words in the text know better", at("Cafe"), named("Cafe https://maps.google.com/?q=39.96,-83.0", "Look at this"))
        assertEquals(Place("1 Example Road, Town"), named("1 Example Road, Town", "Look at this"))
        assertTrue("a subject alone is no destination", PlaceLinks.read("https://maps.app.goo.gl/AbCdEf123", "Look at this") is SharedPlace.LinkOnly)
    }

    @Test
    fun plainAddressesAndPositions() {
        assertEquals(Place("1 Example Road, Town"), place("  1 Example Road,  Town "))
        assertEquals(Place("Sam", address = "1 Example Road, Town"), place("Sam\n1 Example Road\nTown"))
        assertEquals(at("39.96, -83.0"), place("39.96, -83.0"))
        val long = "Flat 7, ".repeat(15)
        val found = place(long)!!
        assertTrue("cut only as a name", found.label.length <= PlacesService.MAX_LABEL)
        assertTrue(found.address!!.length > PlacesService.MAX_LABEL)
        assertEquals("the map app gets all of it", found.address, found.destination().label)
    }

    @Test
    fun otherLinksAndNonsenseAreNoPlace() {
        for (text in listOf(
            null, "", " \n ", "https://example.com/maps/place/x", "https://www.google.com/search?q=garden", "https://", "https://[bad",
            "https://maps.google.com.example.com/?q=1,2",
        )) assertEquals("$text", SharedPlace.Nothing, PlaceLinks.read(text))
        assertTrue(PlaceLinks.read("x".repeat(100_000)) is SharedPlace.Found)
        assertEquals(Place("a b"), place("a\u0000 b"))
    }
}
