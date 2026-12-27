// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionCodesTest {
    private val everyDecision: List<DrivingDecision> =
        ParkBasis.entries.map { DrivingDecision.VerifiedPark(it) } +
                DrivingDecision.OffTrip +
                DrivingReason.entries.map { DrivingDecision.Driving(it) } +
                UnknownCause.entries.map { DrivingDecision.Unknown(it) }

    @Test
    fun theWireNamesAreStable() {
        // Changing any of these is a breaking change for stored logs and for tools that branch on them.
        assertEquals(
            listOf(
                "verified_park_gear", "verified_park_brake", "off_trip", "driving_speed", "driving_car_restricts",
                "driving_gear_not_park", "unknown_link_lost", "unknown_no_fresh_data", "unknown_zero_speed_only",
                "unknown_no_trusted_park_evidence", "unknown_sensors_lost",
            ),
            DecisionCode.entries.map { it.wire },
        )
    }

    @Test
    fun everyDecisionHasItsOwnCodeAndTheCodeAgreesWithRestricted() {
        assertEquals(DecisionCode.entries.toSet(), everyDecision.map { it.code }.toSet())
        assertEquals(everyDecision.size, everyDecision.map { it.code }.distinct().size)
        everyDecision.forEach { assertEquals("$it", it.restricted, it.code.restricted) }
    }

    @Test
    fun specificDecisionsMapToTheDocumentedCodes() {
        assertEquals(DecisionCode.VERIFIED_PARK_GEAR, DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK).code)
        assertEquals(
            DecisionCode.VERIFIED_PARK_BRAKE,
            DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED).code
        )
        assertEquals(DecisionCode.DRIVING_SPEED, DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO).code)
        assertEquals(DecisionCode.UNKNOWN_NO_FRESH_DATA, DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA).code)
        assertEquals(DecisionCode.OFF_TRIP, DrivingDecision.OffTrip.code)
    }

    @Test
    fun theDeniedReasonKeepsItsOriginalValue() {
        val denied = Permission.Denied(
            Capability.DETAILED_LAYOUT_EDITING,
            DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)
        )
        assertEquals("DETAILED_LAYOUT_EDITING is not available: driving: speed is above zero", denied.reason)
    }

    @Test
    fun anAllowedCapabilitySaysSoAndHasTheCodeOfItsDecision() {
        val parked = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)
        everyDecision.forEach { assertEquals("You can type.", it.userMessage(Capability.TEXT_ENTRY)) }
        assertEquals("You can edit your layout.", parked.userMessage(Capability.DETAILED_LAYOUT_EDITING))
        assertEquals(DecisionCode.VERIFIED_PARK_GEAR, Permission.Allowed(parked).code)
        assertEquals(
            "Media controls always work.",
            DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO).userMessage(Capability.MEDIA_TRANSPORT)
        )
    }

    @Test
    fun theStatusIsAShortPhraseAndUnknownNeverReadsAsParkedOrMoving() {
        assertEquals("Parked", DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK).sentence)
        assertEquals("No car connected", DrivingDecision.OffTrip.sentence)
        assertEquals("Driving", DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO).sentence)
        assertEquals("Can't confirm Park yet", DrivingDecision.Unknown(UnknownCause.NO_TRUSTED_PARK_EVIDENCE).sentence)
        everyDecision.forEach { d ->
            val s = d.sentence
            assertTrue(s, s.split(' ').size <= 8)
            when (d) {
                is DrivingDecision.Unknown -> {
                    assertTrue(s, s.startsWith("Can't confirm Park"))
                    assertFalse(s, s.contains("Parked") || s.contains("Driving"))
                }

                is DrivingDecision.Driving -> assertTrue(s, s.startsWith("Driving"))
                is DrivingDecision.VerifiedPark -> assertTrue(s, s.startsWith("Parked"))
                DrivingDecision.OffTrip -> Unit
            }
        }
    }

    @Test
    fun everyCapabilityHasAStableCodeAndASentenceForDrivers() {
        assertEquals(
            listOf(
                "glanceable_tiles", "media_transport", "detailed_layout_editing", "arbitrary_app_interaction",
                "text_entry", "distracting_tiles", "automation_editing",
            ),
            Capability.entries.map { it.wire },
        )
        assertEquals(Capability.entries.size, Capability.entries.map { it.wire }.distinct().size)
        assertEquals(
            "Edit your layout any time.",
            Capability.DETAILED_LAYOUT_EDITING.availability
        )
    }

    @Test
    fun noUserFacingSentenceContainsAnEnumNameOrASnakeCaseIdentifier() {
        val sentences = ArrayList<String>()
        val clauses = ArrayList<String>()
        Capability.entries.forEach { c ->
            clauses += c.label
            sentences += c.availability
            everyDecision.forEach { d ->
                sentences += d.userMessage(c)
                sentences += Permission.Denied(c, d).userMessage
            }
        }
        val statuses = DecisionCode.entries.map { it.sentence } + everyDecision.map { it.sentence }
        clauses += DecisionCode.entries.map { it.becauseClause }

        val constants: List<String> = Capability.entries.map { it.name } + DecisionCode.entries.map { it.name } +
                ParkBasis.entries.map { it.name } + DrivingReason.entries.map { it.name } + UnknownCause.entries.map { it.name }
        val snake = Regex("[A-Za-z0-9]+_[A-Za-z0-9_]+")
        assertTrue(sentences.size > 50)
        clauses.forEach { c ->
            assertFalse(
                c,
                snake.containsMatchIn(c)
            ); constants.forEach { assertFalse(c.contains(it)) }
        }
        sentences.forEach { s ->
            assertFalse("snake case in: $s", snake.containsMatchIn(s))
            constants.forEach { name -> assertFalse("$name in: $s", s.contains(name)) }
            assertTrue("not a sentence: $s", s.first().isUpperCase() && s.endsWith("."))
        }
        statuses.forEach { s ->
            assertFalse("snake case in: $s", snake.containsMatchIn(s))
            constants.forEach { name -> assertFalse("$name in: $s", s.contains(name)) }
            assertTrue("not a phrase: $s", s.first().isUpperCase() && !s.endsWith(".."))
        }
    }

    @Test
    fun everyCapabilityHasAHumanLabel() {
        Capability.entries.forEach { assertTrue("$it", it.label.isNotBlank() && it.label.none { c -> c == '_' }) }
    }
}
