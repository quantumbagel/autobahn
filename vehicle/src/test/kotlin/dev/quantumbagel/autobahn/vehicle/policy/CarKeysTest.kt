// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarKeysTest {
    private fun key(make: String?, model: String?, year: String? = null, hum: String? = null, humo: String? = null) =
        CarKeys.of(make, model, year, hum, humo)

    @Test
    fun theSameCarGivesTheSameKeyWhateverTheCasePaddingOrExtraFields() {
        val canonical = "honda/accord/2023"
        val variants = listOf(
            key("Honda", "Accord", "2023"),
            key("HONDA", "ACCORD", "2023"),
            key("  honda  ", "\tAccord\n", " 2023 "),
            key("Honda", "Accord", "2023", "Visteon", "HU-17"),
            key("Honda", "Accord", "2023", null, "x"),
            key("Honda", "Acc\u0000ord".replace("\u0000", ""), "2023"),
            key("honda", "accord", "2023"),
        )
        assertEquals(setOf<String?>(canonical), variants.toSet())
        assertEquals("the built-in table's own key", canonical, BuiltInCars.STANDARD.all.single().key)
    }

    @Test
    fun innerWhiteSpaceControlCharactersAndDelimitersAreNormalised() {
        assertEquals("ford/f 150/2020", key("Ford", "F\u00a0\u00a0150", "2020"))
        assertEquals("ford/f 150/2020", key("Ford", "F  150", "2020"))
        assertEquals("ford/f 150/2020", key("Ford", "F/150", "2020"))
        assertEquals("ford/f 150/2020", key("Ford", "F;150", "2020"))
        assertEquals("ford/f 150/2020", key("Ford", "F=150\u0007", "2020"))
        assertEquals("a b/c d/unknown", key("A\tB", "C\r\nD"))
        assertEquals(
            "one-part key never contains a delimiter of the other form",
            3,
            key("a/b", "c", "d")!!.split('/').size
        )
    }

    @Test
    fun aMissingOrBlankYearIsUnknownAndIsADifferentKey() {
        assertEquals("honda/accord/unknown", key("Honda", "Accord", null))
        assertEquals("honda/accord/unknown", key("Honda", "Accord", ""))
        assertEquals("honda/accord/unknown", key("Honda", "Accord", "   "))
        assertNotEquals(key("Honda", "Accord", null), key("Honda", "Accord", "2023"))
        assertTrue(
            "the year-less Accord is not the listed car",
            BuiltInCars.STANDARD.lookup(key("Honda", "Accord", null)) == null
        )
    }

    @Test
    fun aMissingMakeOrModelGivesALabelledPartialKeyThatNeverShiftsAPart() {
        assertEquals("partial:make=honda", key("Honda", null))
        assertEquals("partial:model=accord;year=2023", key(null, "Accord", "2023"))
        assertEquals("partial:make=honda;year=2023", key("Honda", " ", "2023"))
        assertEquals("partial:hu-make=visteon;hu-model=hu-17", key(null, null, null, "Visteon", " HU-17 "))
        assertNotEquals("a model alone is not a make alone", key("Accord", null), key(null, "Accord"))
        assertNull(BuiltInCars.STANDARD.lookup(key("Honda", null)))
    }

    @Test
    fun nothingPresentIsNoKeyAtAll() {
        assertNull(key(null, null))
        assertNull(key("", " ", "\t", "\n", "  "))
        assertNull(key("\u0000;=", "/", null))
    }

    @Test
    fun keysAreBoundedAndStable() {
        val long = "x".repeat(500)
        val k = key(long, long, long)!!
        assertEquals(
            3 * CarKeys.MAX_PART + 2,
            k.length
        )
        assertEquals(k, key(long, long, long))
        assertEquals(CarKeys.MAX_PART, CarKeys.clean(long)!!.length)
    }

    @Test
    fun theThreeArgumentFormStillWorksAsBefore() {
        assertEquals("honda/accord/2023", CarKeys.of("  Honda ", "ACCORD", "2023"))
        assertEquals("ford/f 150/unknown", CarKeys.of("Ford", "F  150", null))
    }

    @Test
    fun theKeyCanBeUsedAsAnyOtherKeyByTheResolverAndTheFileStore() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore())
        val k = key("Honda", "Accord", "2023")
        assertEquals(DeliverySource.BUILT_IN, resolver.resolve(k).source)
        assertEquals(DeliverySource.BUILT_IN, resolver.resolve(key(" HONDA", "accord ", "2023")).source)
        assertEquals(DeliveryMode.UNDETERMINED, resolver.resolve(key("Honda", "Accord", null)).mode)
    }
}
