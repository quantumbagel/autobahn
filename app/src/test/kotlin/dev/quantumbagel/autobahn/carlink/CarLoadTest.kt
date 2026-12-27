// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.output.LoadStep
import dev.quantumbagel.autobahn.car.service.ProjectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarLoadTest {
    private val warm = Load(LoadStep.APPS_SLOWER)
    private val picture = Load(LoadStep.PICTURE_SLOWER)
    private val hot = Load(LoadStep.FEWER_APPS)

    @Test
    fun aWarmPhoneAsksEveryHostedWindowForThirtyWhateverWasChosen() {
        for (chosen in listOf(null, 30, 60)) {
            assertEquals(chosen, paneFps(chosen, Load()))
            assertEquals(chosen, paneFps(chosen, Load(memoryLow = true)))
            for (load in listOf(warm, picture, hot)) assertEquals(30, paneFps(chosen, load))
        }
    }

    @Test
    fun everythingHeldBackIsSaidInOneLineAndNothingElseIs() {
        assertNull(loadLine(Load()))
        assertEquals(R.string.load_warm_apps, loadLine(warm))
        assertEquals(R.string.load_warm_picture, loadLine(picture))
        assertEquals(R.string.load_hot, loadLine(hot))
        assertEquals(R.string.load_memory, loadLine(Load(memoryLow = true)))
        assertEquals("closed apps matter more than slower ones", R.string.load_memory, loadLine(warm.copy(memoryLow = true)))
        assertEquals(R.string.load_warm_picture_memory, loadLine(picture.copy(memoryLow = true)))
        assertEquals("closing them is part of it", R.string.load_hot, loadLine(hot.copy(memoryLow = true)))
    }

    @Test
    fun theLoadIsThatOfTheSourceInUse() = runTest {
        val usb = MutableStateFlow(ProjectionState())
        val bench = MutableStateFlow(ProjectionState(load = picture))
        fun source(state: MutableStateFlow<ProjectionState>) = CarSource("test", state, emptyFlow(), MutableStateFlow(null), simulated = true)
        val sources = MutableStateFlow(source(usb))
        val load = carLoad(sources, backgroundScope)
        runCurrent()
        assertEquals(Load(), load.value)
        sources.value = source(bench)
        runCurrent()
        assertEquals(picture, load.value)
        bench.value = ProjectionState()
        runCurrent()
        assertEquals("the session is over", Load(), load.value)
    }
}
