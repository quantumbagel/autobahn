// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPositionTest {
    private val key = RunKey("on-park", "s1", 1)

    // The same command twice: only the position tells the two requests apart.
    private fun threeActions() = parkRule().copy(
        actions = listOf(
            ActionSpec("open_app", mapOf("app" to "a")),
            ActionSpec("open_app", mapOf("app" to "a")),
            ActionSpec("go_home"),
        ),
    )

    @Test
    fun theEnginePassesEachActionsIndexCountAndRunKey() = runTest {
        val s = ReplaySession(fixture("acceptance-drive-light-gap-park")).also { it.install(threeActions()) }
        s.runTo("fired")
        val positions = s.recorder.calls.map { it.position!! }
        assertEquals(listOf(0, 1, 2), positions.map { it.index })
        assertEquals(setOf(3), positions.map { it.count }.toSet())
        assertEquals(setOf(key), positions.map { it.runKey }.toSet())
        assertEquals(listOf(false, false, true), positions.map { it.isLast })
        assertEquals(key, s.recorder.calls.first().context.runKey)
    }

    @Test
    fun requestIdsAreStableAndDistinctEvenForTheSameCommand() = runTest {
        val ids = ArrayList<List<String>>()
        repeat(2) {
            val s = ReplaySession(fixture("acceptance-drive-light-gap-park")).also { it.install(threeActions()) }
            s.runTo("fired")
            ids += s.recorder.calls.map { it.position!!.requestId }
        }
        assertEquals(listOf("on-park/s1#1/0", "on-park/s1#1/1", "on-park/s1#1/2"), ids[0])
        assertEquals("a replay of the same drive derives the same ids", ids[0], ids[1])
    }

    @Test
    fun secondEdgesGetTheirOwnIds() = runTest {
        val s = ReplaySession(fixture("park-drive-park")).also { it.install(parkRule(cooldownMs = 5_000)) }
        s.runToEnd()
        assertEquals(listOf("on-park/s1#1/0", "on-park/s1#2/0"), s.recorder.calls.map { it.position!!.requestId })
    }

    @Test
    fun anExecutorWrittenBeforePositionsStillWorksUnchanged() = runTest {
        var calls = 0
        val legacy = object : ActionExecutor {
            override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult {
                calls++
                return ActionResult.Done()
            }
        }
        val s = ReplaySession(
            fixture("acceptance-drive-light-gap-park"),
            executor = legacy
        ).also { it.install(threeActions()) }
        s.runTo("fired")
        assertEquals(3, calls)
        assertEquals(RunStatus.EXECUTED, s.ledger.records().single().status)
    }

    @Test
    fun anExecutorThatImplementsOnlyThePositionedCallGetsPositions() = runTest {
        val seen = ArrayList<String>()
        val positioned = object : PositionedActionExecutor() {
            override suspend fun execute(
                action: ActionSpec,
                context: ActionContext,
                position: ActionPosition
            ): ActionResult {
                seen += "${action.command}:${position.requestId}"
                return ActionResult.Done()
            }
        }
        val s = ReplaySession(fixture("acceptance-drive-light-gap-park"), executor = positioned).also {
            it.install(threeActions())
        }
        s.runTo("fired")
        assertEquals(listOf("open_app:on-park/s1#1/0", "open_app:on-park/s1#1/1", "go_home:on-park/s1#1/2"), seen)
        // The plain call (not made by the engine) assumes a one-action run.
        val direct = positioned.execute(
            ActionSpec("x"),
            ActionContext(key, "s1", dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision.OffTrip, 0)
        )
        assertTrue(direct is ActionResult.Done)
        assertEquals("x:on-park/s1#1/0", seen.last())
    }

    @Test
    fun theRecordingExecutorKeepsOldStyleCallsWithoutAPosition() = runTest {
        val recorder = RecordingActionExecutor()
        val context = ActionContext(key, "s1", dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision.OffTrip, 0)
        recorder.execute(ActionSpec("a"), context)
        recorder.execute(ActionSpec("b"), context, ActionPosition(key, 0, 1))
        assertNull(recorder.calls[0].position)
        assertEquals(ActionPosition(key, 0, 1), recorder.calls[1].position)
    }

    @Test
    fun aPositionMustBeInsideItsRun() {
        assertThrows(IllegalArgumentException::class.java) { ActionPosition(key, 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { ActionPosition(key, -1, 2) }
        assertThrows(IllegalArgumentException::class.java) { ActionPosition(key, 0, 0) }
        assertFalse(ActionPosition(key, 0, 2).isLast)
    }
}
