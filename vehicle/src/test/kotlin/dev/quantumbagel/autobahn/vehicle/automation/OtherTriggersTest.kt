// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherTriggersTest {

    private fun startedDriving(allowance: Allowance = Allowance.ANY_STATE) = AutomationRule(
        id = "on-go", name = "On start driving", trigger = Trigger.StartedDriving(),
        actions = listOf(ActionSpec("show_notice", mapOf("text" to "Drive safely"), allowance)), limits = Limits(0),
    )

    private fun lowFuel(threshold: Double = 15.0, direction: Trigger.Direction = Trigger.Direction.BELOW) =
        AutomationRule(
            id = "low-fuel",
            name = "Low fuel",
            trigger = Trigger.SignalCrossed("fuel_level", direction, threshold),
            actions = listOf(ActionSpec("show_notice", mapOf("text" to "Low fuel"), Allowance.ANY_STATE)),
            limits = Limits(0),
        )

    // ------------------------------------------------------------------ started driving

    @Test
    fun startedDrivingFiresOnTheFirstMovementAfterAVerifiedPark() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear park car
                0-3000/1000 speed 0 car
                3000 mark parked
                4000-6000/1000 gear drive car
                4000-6000/1000 speed 30 car
                6000 mark moving
                7000-9000/1000 gear park car
                7000-9000/1000 speed 0 car
                10000-12000/1000 gear drive car
                10000-12000/1000 speed 30 car
                12000 mark moving-again
                """,
            ),
        ).also { it.install(startedDriving()) }
        s.runTo("parked")
        assertEquals(0, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.Armed>()
        s.runTo("moving")
        assertEquals(1, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.NotArmed>()
        s.runTo("moving-again")
        assertEquals("it re-arms by a verified Park and fires on the next move", 2, s.recorder.calls.size)
    }

    @Test
    fun startedDrivingFiresOnMovementInACarThatNeverConfirmsParkAndNotAgainAtEveryLight() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 speed 0 car
                3000 mark standing
                4000-6000/1000 speed 30 car
                6000 mark moving
                7000-9000/1000 speed 0 car
                10000-12000/1000 speed 30 car
                12000 mark after-a-light
                """,
            ),
        ).also { it.install(startedDriving()) }
        s.runTo("standing")
        assertEquals("zero speed is no start", 0, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.Armed>()
        s.runTo("moving")
        assertEquals(1, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.NotArmed>()
        s.runTo("after-a-light")
        assertEquals("a light is not a new start", 1, s.recorder.calls.size)
    }

    @Test
    fun aGearAloneIsNoStartUntilParkWasConfirmed() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear neutral car
                0-3000/1000 speed 0 car
                3000 mark neutral
                4000 gear neutral car
                4000 speed 8 car
                4000 mark moving
                """,
            ),
        ).also { it.install(startedDriving()) }
        s.runTo("neutral")
        assertEquals("a manual car standing in neutral", 0, s.recorder.calls.size)
        s.runTo("moving")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun theCarsRestrictionFlagIsMovementForACarThatSendsNothingElse() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-2000/1000 driving_restricted off car
                3000 driving_restricted on car
                3000 mark moving
                """,
            ),
        ).also { it.install(startedDriving()) }
        s.runTo("moving")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun aRuleTurnedOnWhileMovingWaitsForTheNextParkButANewSessionStartsFresh() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 speed 40 car
                3000 mark moving
                4000-6000/1000 speed 0 car
                7000-9000/1000 speed 40 car
                9000 mark after-a-light
                10000 link released s1
                11000 link up s2
                12000 speed 20 car
                12000 mark next-trip
                """,
            ),
        )
        s.runTo("moving")
        s.install(startedDriving())
        s.explain("on-go").assertHas<Reason.NotArmed>()
        s.runTo("after-a-light")
        assertEquals("that drive began before the rule did", 0, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.NotArmed>()
        s.runTo("next-trip")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun startedDrivingAfterTheFirstStartNeedsAParkThatLastedLongEnough() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 30 car
                4000 gear park car
                4000 speed 0 car
                4400 gear drive car
                4400 speed 20 car
                5000-7000/1000 gear drive car
                5000-7000/1000 speed 40 car
                7000 mark end
                """,
            ),
        ).also { it.install(startedDriving()) }
        s.runToEnd()
        assertEquals("connecting while moving is this session's start; a 400 ms Park makes no second one", 1, s.recorder.calls.size)
        s.explain("on-go").assertHas<Reason.NotArmed>()
    }

    @Test
    fun anActionWithTheDefaultConservativeAllowanceNeverRunsOnceTheCarIsMoving() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear park car
                0-3000/1000 speed 0 car
                4000-6000/1000 gear drive car
                4000-6000/1000 speed 30 car
                """,
            ),
        ).also { it.install(startedDriving(Allowance.VERIFIED_PARK_ONLY)) }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        val record = s.ledger.records().single()
        assertEquals(HoldReason.POLICY_RESTRICTED, record.holdReason)
        assertTrue(record.why.contains("started driving"))
    }

    // ------------------------------------------------------------------ signal crossed

    @Test
    fun aSignalCrossingFiresOnceAndRearmsOnlyAfterItIsBackOnTheOtherSide() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0 fuel_level 60 car
                1000 fuel_level 40 car
                2000 fuel_level 14 car
                2000 mark crossed
                3000 fuel_level 10 car
                3000 mark below
                4000 fuel_level 50 car
                5000 fuel_level 12 car
                5000 mark again
                """,
            ),
        ).also { it.install(lowFuel()) }
        s.runTo("crossed")
        assertEquals(1, s.recorder.calls.size)
        s.runTo("below")
        assertEquals("still below: not a new crossing", 1, s.recorder.calls.size)
        s.explain("low-fuel").assertHas<Reason.NotArmed>()
        s.runTo("again")
        assertEquals(2, s.recorder.calls.size)
    }

    @Test
    fun theThresholdItselfIsNotACrossing() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0 fuel_level 60 car
                1000 fuel_level 15 car
                1000 mark end
                """,
            ),
        ).also { it.install(lowFuel()) }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
    }

    @Test
    fun aSessionThatStartsAlreadyAcrossTheThresholdIsNotACrossing() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0 fuel_level 10 car
                5000 fuel_level 9 car
                5000 mark end
                """,
            ),
        ).also { it.install(lowFuel()) }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        s.explain("low-fuel").also {
            assertEquals(
                Reason.NotArmed(NotArmedCause.OTHER_SIDE_NOT_OBSERVED),
                it.reasons.filterIsInstance<Reason.NotArmed>().single()
            )
        }
    }

    @Test
    fun anUnknownReadingIsNeitherSideOfTheThreshold() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0 fuel_level 60 car
                1000 fuel_level unknown:invalid car
                1000 mark invalid
                2000 fuel_level 10 car
                2000 mark end
                """,
            ),
        ).also { it.install(lowFuel()) }
        s.runTo("invalid")
        assertEquals(0, s.recorder.calls.size)
        s.runToEnd()
        assertEquals("a gap does not disarm it: the crossing is real", 1, s.recorder.calls.size)
    }

    @Test
    fun aboveWorksTheSameWayInTheOtherDirection() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0 outside_temp 20 car
                1000 outside_temp 31 car
                1000 mark hot
                """,
            ),
        ).also {
            it.install(
                lowFuel().copy(
                    id = "hot", trigger = Trigger.SignalCrossed("outside_temp", Trigger.Direction.ABOVE, 30.0),
                ),
            )
        }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
        assertEquals("show_notice", s.recorder.calls.single().action.command)
    }

    @Test
    fun anAnyStateActionRunsWhileDrivingButOnlyBecauseTheRuleSaysSo() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 80 car
                0 fuel_level 40 car
                2000 fuel_level 5 car
                """,
            ),
        ).also { it.install(lowFuel()) }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
        assertTrue(s.recorder.calls.single().context.decision.restricted)

        val strict = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 80 car
                0 fuel_level 40 car
                2000 fuel_level 5 car
                """,
            ),
        ).also { it.install(lowFuel().copy(actions = listOf(ActionSpec("show_notice")))) }
        strict.runToEnd()
        assertEquals(0, strict.recorder.calls.size)
    }
}
