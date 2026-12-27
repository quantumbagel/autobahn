// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadUnitIdentityTest {
    private fun response(identity: HeadUnitIdentity) = ServiceDiscoveryResponse(
        services = listOf(ServiceDescriptor(1, sensorSource = SensorSourceService(listOf(SensorType.SPEED)))),
        make = identity.make, model = identity.model, year = identity.year,
        headUnitMake = identity.headUnitMake, headUnitModel = identity.headUnitModel,
        softwareBuild = identity.softwareBuild, softwareVersion = identity.softwareVersion,
        displayName = identity.displayName,
    )

    private val full = HeadUnitIdentity(
        make = "Acme", model = "Roadster", year = "2026", headUnitMake = "Gizmo", headUnitModel = "G-9",
        softwareBuild = "b77", softwareVersion = "3.1", displayName = "Acme Roadster",
    )

    @Test
    fun everyFieldTheDiscoveryAnswerCarriesSurvivesTheWire() {
        val decoded = ServiceDiscoveryResponse.decode(response(full).encode())
        assertEquals(full, decoded.identity)
    }

    @Test
    fun aHeadUnitThatSaysNothingGivesAnEmptyIdentityNotAMissingOne() {
        val decoded = ServiceDiscoveryResponse.decode(response(HeadUnitIdentity()).encode())
        assertEquals(HeadUnitIdentity(), decoded.identity)
        assertTrue(decoded.identity.isEmpty)
        assertNull(decoded.identity.carKey())
        assertNull(decoded.identity.describe())
    }

    @Test
    fun everyFieldIsNullableAndAPartialIdentityStillKeys() {
        val onlyModel = HeadUnitIdentity(model = "Roadster")
        assertFalse(onlyModel.isEmpty)
        assertEquals("car:model=roadster", onlyModel.carKey())
        assertEquals("car:make=acme;year=2026", HeadUnitIdentity(make = "Acme", year = "2026").carKey())
    }

    @Test
    fun theKeyIsStableAcrossCaseSpacingAndSoftwareUpdates() {
        val key = full.carKey()
        assertEquals("car:make=acme;model=roadster;year=2026;hu-make=gizmo;hu-model=g-9", key)
        assertEquals(key, full.copy(make = "  ACME ", model = "Roadster\t", headUnitModel = "G-9").carKey())
        assertEquals(
            "an update does not make the car a stranger",
            key,
            full.copy(softwareVersion = "4.0", softwareBuild = "b99").carKey()
        )
        assertEquals("nor does a different display name", key, full.copy(displayName = "Fred's car").carKey())
        assertEquals(key, full.copy(model = "roadster   ").carKey())
        assertEquals(
            "inner white space collapses",
            "car:model=grand roadster",
            HeadUnitIdentity(model = "Grand \n  Roadster").carKey()
        )
    }

    @Test
    fun differentCarsGetDifferentKeysAndAMissingPartNeverShiftsAnother() {
        assertNotEquals(full.carKey(), full.copy(year = "2027").carKey())
        assertNotEquals(full.carKey(), full.copy(headUnitModel = "G-10").carKey())
        assertNotEquals(
            "make Acme alone is not model Acme alone",
            HeadUnitIdentity(make = "Acme").carKey(), HeadUnitIdentity(model = "Acme").carKey(),
        )
        assertNull("blank parts are missing parts", HeadUnitIdentity(make = " ", model = "", year = "\n").carKey())
    }

    @Test
    fun aHostileHeadUnitCannotMakeAnAmbiguousOrUnboundedKey() {
        val hostile =
            HeadUnitIdentity(make = "evil;model=Roadster", model = "a=b\u0000c\u0007d", year = "x".repeat(5_000))
        val key = hostile.carKey()!!
        assertFalse(
            "no raw delimiter from the car's text: $key",
            key.removePrefix("car:").split(";").any { it.count { c -> c == '=' } != 1 })
        assertEquals("make=evil model roadster", key.removePrefix("car:").split(";")[0])
        assertEquals(3, key.removePrefix("car:").split(";").size)
        assertTrue(key.none { it.code < 0x20 })
        assertTrue("each part is cut: ${key.length}", key.length < 3 * (HeadUnitIdentity.MAX_PART + 10))
    }

    @Test
    fun theIdentityIsNeverPrintedByToString() {
        val text = full.toString()
        listOf("Acme", "Roadster", "2026", "Gizmo", "G-9", "b77", "3.1").forEach {
            assertFalse("$it leaked: $text", text.contains(it))
        }
        assertTrue(text.contains("make") && text.contains("model"))
        assertFalse(response(full).identity.toString().contains("Acme"))
        assertEquals("Acme Roadster 2026", full.describe())
    }
}
