// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.LoadChange
import dev.quantumbagel.autobahn.car.output.LoadGovernor
import dev.quantumbagel.autobahn.car.output.LoadStep
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoadSignalsTest {
    private class Fake(override val thermal: Flow<Int>, var low: () -> Boolean = { false }) : LoadSignals {
        override fun lowMemory() = low()
    }

    private fun TestScope.watch(signals: LoadSignals): List<LoadChange> {
        val changes = ArrayList<LoadChange>()
        val governor = LoadGovernor { testScheduler.currentTime }
        backgroundScope.launch {
            watchLoad(signals, governor, StandardTestDispatcher(testScheduler)) { changes += it }
        }
        runCurrent()
        return changes
    }

    @Test
    fun aChangeIsAnsweredAtOnceAndTheNextStepsComeByThemselves() = runTest {
        val thermal = MutableStateFlow(0)
        val changes = watch(Fake(thermal))
        assertTrue(changes.isEmpty())
        advanceTimeBy(1_000)
        thermal.value = LoadGovernor.MODERATE
        runCurrent()
        assertEquals("no wait for the next look", listOf(1_000L), changes.map { it.atMs })
        advanceTimeBy(60_000)
        assertEquals(listOf(LoadStep.APPS_SLOWER, LoadStep.PICTURE_SLOWER), changes.map { it.load.step })
        thermal.value = 0
        advanceTimeBy(20 * 60_000)
        assertEquals(LoadStep.FULL, changes.last().load.step)
        assertEquals("up in as many steps as down", 4, changes.size)
    }

    @Test
    fun shortMemoryIsFoundWithoutAnyWordFromAndroid() = runTest {
        val signals = Fake(MutableStateFlow(0))
        val changes = watch(signals)
        signals.low = { true }
        advanceTimeBy(LOAD_LOOK_MILLIS + 1)
        assertTrue(changes.single().load.memoryLow)
    }

    @Test
    fun signalsThatFailHoldNothingBackAndEndNothing() = runTest {
        val signals = Fake(flow { throw SecurityException("no thermal service") }) { throw IllegalStateException("none") }
        val changes = watch(signals)
        advanceTimeBy(60_000)
        assertTrue(changes.isEmpty())
        signals.low = { true }
        advanceTimeBy(LOAD_LOOK_MILLIS + 1)
        assertEquals("still looking", 1, changes.size)
    }
}
