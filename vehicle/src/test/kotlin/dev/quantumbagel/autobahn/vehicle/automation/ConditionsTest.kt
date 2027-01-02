// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** What must be so as well when a rule's trigger fires: only what is shown to be so lets it run. */
class ConditionsTest {
    private val day = LocalDateTime.of(2026, 12, 18, 0, 0) // a Friday

    /** Runs [rule] over [drive], and says "ran", or the reason and the words it was held back with. */
    private suspend fun outcome(rule: AutomationRule, drive: String, startsAt: LocalDateTime? = null): String {
        val s = ReplaySession(timeline(drive), startsAt = startsAt)
        s.install(rule)
        s.runToEnd()
        val run = s.ledger.records().single()
        assertEquals(if (run.status == RunStatus.EXECUTED) 1 else 0, s.recorder.calls.size)
        return if (run.status == RunStatus.EXECUTED) "ran" else "${run.holdReason}: ${run.detail}"
    }

    @Test
    fun aReadingThatIsMissingOldOrNotTheCarsNeverMakesALevelTrue() = runTest {
        suspend fun parkedWith(sample: String, direction: Trigger.Direction = Trigger.Direction.BELOW) = outcome(
            parkRule(conditions = listOf(Condition.Level("trip_distance", direction, 5.0))),
            """
            0 link up s1
            $sample
            0-13000/1000 gear drive car
            0-13000/1000 speed 30 car
            14000-17000/1000 gear park car
            14000-17000/1000 speed 0 car
            """,
        )
        assertEquals("ran", parkedWith("12000 trip_distance 3 car"))
        assertEquals(
            "CONDITION_FALSE: It runs only if the trip distance is above 5 km (trip distance is 3 km).",
            parkedWith("12000 trip_distance 3 car", Trigger.Direction.ABOVE),
        )
        val unchecked = "CONDITION_UNKNOWN: It runs only if the trip distance is below 5 km. That couldn't be checked"
        for (sample in listOf("", "12000 trip_distance 3 phone", "12000 trip_distance unknown:invalid car")) {
            val said = parkedWith(sample)
            assertTrue("$sample -> $said", said.startsWith(unchecked))
        }
        val old = outcome(
            parkRule(conditions = listOf(Condition.Level("speed", Trigger.Direction.BELOW, 5.0))),
            "0 link up s1\n0-3000/1000 gear drive car\n3500 speed 0 car\n5000-8000/1000 gear park car",
        )
        assertTrue(old, "too old" in old && old.startsWith("CONDITION_UNKNOWN"))
    }

    @Test
    fun aCarThatJustConnectedGetsAMomentToSayWhatTheRuleAsks() = runTest {
        suspend fun connecting(condition: Condition, says: String) = outcome(
            parkRule(conditions = listOf(condition)).copy(trigger = Trigger.CarConnected), "0 link up s1\n$says\n15000 mark end",
        ).substringBefore(':')

        val low = Condition.Level("fuel_level", Trigger.Direction.BELOW, 20.0)
        assertEquals("ran", connecting(low, "3000 fuel_level 10 car"))
        assertEquals("CONDITION_FALSE", connecting(low, "3000 fuel_level 40 car"))
        assertEquals("CONDITION_UNKNOWN", connecting(low, "12000 fuel_level 10 car"))
        assertEquals("ran", connecting(Condition.While(CarState.PARKED), "2000-14000/1000 gear park car"))
        assertEquals("POLICY_RESTRICTED", connecting(Condition.While(CarState.PARKED), "2000-14000/1000 speed 0 car"))
    }

    @Test
    fun aStateNobodyKnowsIsNeitherParkedNorDriving() = runTest {
        suspend fun at(state: CarState, drive: String) = outcome(
            parkRule(conditions = listOf(Condition.While(state))).copy(trigger = Trigger.TimeOfDay(18 * 60)),
            "$drive\n12000 mark end", day.withHour(17).withMinute(59).withSecond(50),
        ).substringBefore(':')

        val parked = "0 link up s1\n0-12000/1000 gear park car\n0-12000/1000 speed 0 car"
        val driving = "0 link up s1\n0-12000/1000 gear drive car\n0-12000/1000 speed 40 car"
        val held = "POLICY_RESTRICTED"
        assertEquals(listOf("ran", held), listOf(at(CarState.PARKED, parked), at(CarState.DRIVING, parked)))
        assertEquals(listOf(held, "ran"), listOf(at(CarState.PARKED, driving), at(CarState.DRIVING, driving)))
        for (unknown in listOf(
            "0 link up s1\n0-5000/1000 gear park car", "0 link up s1\n0-12000/1000 speed 0 car",
            "0 link up s1\n0-12000/1000 gear park phone", "0 link up s1\n0-12000/1000 gear park car\n9900 link down s1", "",
        )) assertEquals(unknown, listOf(held, held), CarState.entries.map { at(it, unknown) })
    }

    @Test
    fun aSpanOfTimeEndsWhenItSaysAndANightBelongsToTheDayItBeganOn() {
        fun Condition.Between.at(hour: Int, minute: Int, daysOn: Long = 0) = day.plusDays(daysOn).withHour(hour).withMinute(minute) in this
        val evening = Condition.Between(18 * 60)
        assertEquals(listOf(false, true, true, false), listOf(evening.at(17, 59), evening.at(18, 0), evening.at(23, 59), evening.at(0, 0)))
        val work = Condition.Between(8 * 60, 17 * 60, listOf(1, 2, 3, 4, 5))
        assertEquals(listOf(true, false, false), listOf(work.at(16, 59), work.at(17, 0), work.at(9, 0, daysOn = 1)))
        val fridayNight = Condition.Between(22 * 60, 6 * 60, listOf(5))
        assertEquals(
            listOf(true, true, false, false, false),
            listOf(fridayNight.at(22, 0), fridayNight.at(5, 59, daysOn = 1), fridayNight.at(6, 0, daysOn = 1), fridayNight.at(5, 0), fridayNight.at(23, 0, daysOn = 1)),
        )
        val words = RuleWords(SignalRegistry.standard())
        assertEquals(
            listOf("only between 18:00 and midnight", "only between 08:00 and 17:00 on weekdays", "only between 22:00 and 06:00 starting on Friday", "only before 09:00", "only on weekends"),
            listOf(evening, work, fridayNight, Condition.Between(0, 9 * 60), Condition.Between(days = listOf(6, 7))).map(words::condition),
        )
    }

    @Test
    fun aOneShotTimeCanBeMissedOrFailAndRestartDoesNotReplayIt() = runTest {
        suspend fun after(event: String): RuleExplanation {
            val session = ReplaySession(
                timeline("0 mark start\n$event"), startsAt = day.withHour(7).withMinute(59), tickMs = 1_000_000,
                executor = RecordingActionExecutor { ActionResult.Failed("Music needs access.") },
            )
            session.install(parkRule(conditions = emptyList()).copy(trigger = Trigger.TimeOfDay(480), once = true))
            session.runToEnd()
            return session.explain("on-park")
        }
        val late = after("900000 mark awake")
        late.assertHas<Reason.Paused>()
        assertEquals(HoldReason.MISSED, late.lastRun!!.holdReason)
        val failed = after("60000 mark awake")
        failed.assertHas<Reason.Paused>()
        assertEquals(RunStatus.FAILED, failed.lastRun!!.status)
        assertEquals(Outcome.NEVER_FIRED, after("900000 restart").outcome)
    }

    @Test
    fun withoutATimeNothingAboutTheTimeHolds() = runTest {
        val drive = "0 link up s1\n0-3000/1000 speed 30 car\n4000-7000/1000 gear park car\n4000-7000/1000 speed 0 car"
        assertEquals("CONDITION_UNKNOWN", outcome(parkRule(conditions = listOf(Condition.Between(18 * 60))), drive).substringBefore(':'))
    }

    @Test
    fun whatCouldNeverRunOrIsSaidTwiceIsRefused() {
        fun problems(trigger: Trigger, vararg conditions: Condition) =
            RuleValidator.validate(parkRule(conditions = conditions.toList()).copy(trigger = trigger), SignalRegistry.standard()).size
        val evening = Condition.Between(18 * 60)
        assertEquals(0, problems(Trigger.BecameParked(), evening, Condition.While(CarState.PARKED), Condition.Level("speed", Trigger.Direction.BELOW, 5.0)))
        assertEquals(1, problems(Trigger.BecameParked(), Condition.While(CarState.DRIVING)))
        assertEquals(1, problems(Trigger.CarConnected, Condition.While(CarState.DRIVING), Condition.While(CarState.PARKED)))
        assertEquals(1, problems(Trigger.TimeOfDay(420), evening))
        assertEquals(1, problems(Trigger.CarConnected, Condition.Between()))
        assertEquals(1, problems(Trigger.CarConnected, Condition.Level("warp", Trigger.Direction.ABOVE, 1.0)))
        assertEquals(1, problems(Trigger.CarConnected, Condition.Level("gear", Trigger.Direction.ABOVE, 1.0)))
    }
}
