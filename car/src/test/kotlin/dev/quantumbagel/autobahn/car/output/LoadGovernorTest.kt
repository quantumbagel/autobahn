// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.DOWN_STEP_MILLIS
import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.HOT_STEP_MILLIS
import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.LIGHT
import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.MODERATE
import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.SEVERE
import dev.quantumbagel.autobahn.car.output.LoadGovernor.Companion.UP_STEP_MILLIS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadGovernorTest {
    private var now = 1_000L
    private val governor = LoadGovernor { now }
    private val step get() = governor.load.step

    @Test
    fun aCoolPhoneHoldsNothingBack() {
        repeat(10) {
            assertTrue(governor.update(0, false).isEmpty())
            now += 5_000
        }
        assertEquals(Load(), governor.load)
    }

    @Test
    fun heatIsAnsweredOneStepAtATimeInThatOrder() {
        assertEquals(LoadStep.APPS_SLOWER, governor.update(MODERATE, false).single().load.step)
        now += DOWN_STEP_MILLIS - 1
        assertTrue("the first step gets time to help", governor.update(MODERATE, false).isEmpty())
        now += 1
        assertEquals(LoadStep.PICTURE_SLOWER, governor.update(MODERATE, false).single().load.step)
        now += DOWN_STEP_MILLIS * 5
        assertTrue("moderate heat goes no further", governor.update(MODERATE, false).isEmpty())
    }

    @Test
    fun severeHeatGoesAllTheWayQuickly() {
        val taken = ArrayList<LoadStep>()
        repeat(4) {
            taken += governor.update(SEVERE, false).map { it.load.step }
            now += HOT_STEP_MILLIS
        }
        assertEquals(listOf(LoadStep.APPS_SLOWER, LoadStep.PICTURE_SLOWER, LoadStep.FEWER_APPS), taken)
        assertTrue(governor.load.run { appsSlower && pictureSlower && fewerApps })
    }

    @Test
    fun itComesBackUpSlowlyAndOneStepAtATime() {
        repeat(3) { governor.update(SEVERE, false); now += HOT_STEP_MILLIS }
        assertEquals(LoadStep.FEWER_APPS, step)
        governor.update(0, false)
        now += UP_STEP_MILLIS - 1
        assertTrue(governor.update(0, false).isEmpty())
        now += 1
        assertEquals(LoadStep.PICTURE_SLOWER, governor.update(0, false).single().load.step)
        now += UP_STEP_MILLIS / 2
        assertTrue(governor.update(0, false).isEmpty())
        now += UP_STEP_MILLIS / 2
        assertEquals(LoadStep.APPS_SLOWER, governor.update(0, false).single().load.step)
    }

    @Test
    fun warmingUpAgainStartsTheWaitAfresh() {
        governor.update(LIGHT, false)
        now += 60_000
        governor.update(0, false)
        now += UP_STEP_MILLIS - 1_000
        governor.update(LIGHT, false)
        now += 2_000
        assertTrue("a phone on the edge does not swing", governor.update(0, false).isEmpty())
        assertEquals(LoadStep.APPS_SLOWER, step)
    }

    @Test
    fun coolingALittleOnlyGivesBackWhatIsNoLongerNeeded() {
        repeat(3) { governor.update(SEVERE, false); now += HOT_STEP_MILLIS }
        governor.update(LIGHT, false)
        repeat(4) {
            now += UP_STEP_MILLIS
            governor.update(LIGHT, false)
        }
        assertEquals(LoadStep.APPS_SLOWER, step)
    }

    @Test
    fun shortMemoryClosesAppsAtOnceAndLeavesThePictureAlone() {
        val change = governor.update(0, true).single()
        assertEquals(LoadReason.MEMORY, change.reason)
        assertTrue(change.load.fewerApps)
        assertFalse(change.load.pictureSlower || change.load.appsSlower)
        now += UP_STEP_MILLIS / 2
        governor.update(0, false)
        now += UP_STEP_MILLIS - 1
        assertTrue(governor.update(0, false).isEmpty())
        now += 1
        assertEquals(Load(), governor.update(0, false).single().load)
    }

    @Test
    fun heatAndMemoryAreToldApart() {
        val both = governor.update(LIGHT, true)
        assertEquals(listOf(LoadReason.HEAT, LoadReason.MEMORY), both.map { it.reason })
        assertEquals(Load(LoadStep.APPS_SLOWER, memoryLow = true), governor.load)
    }

    @Test
    fun aReconnectGoesOnWhereItWasButAnotherDriveStartsInFull() {
        governor.update(MODERATE, false)
        now += 30_000
        assertEquals("a dropped cable cools nothing", LoadStep.APPS_SLOWER, governor.resume().step)
        now += UP_STEP_MILLIS
        assertEquals(Load(), governor.resume())
        assertEquals("and steps down at once if it is still warm", 1, governor.update(MODERATE, false).size)
    }
}

class BitrateControlTest {
    private var now = 0L
    private val control = BitrateControl { now }

    private fun look(ms: Long?): Boolean {
        now += 1_000
        return control.update(ms)
    }

    @Test
    fun aLinkThatKeepsUpGetsTheFullBitrate() {
        repeat(100) { assertFalse(look(40)) }
        assertEquals(1.0, control.share, 0.0)
    }

    @Test
    fun twoLateLooksInARowOrOneStallBringItDownFast() {
        assertFalse("one late picture is no reason", look(400))
        assertTrue(look(400))
        assertEquals(0.6, control.share, 1e-9)
        assertTrue("a stall is one at once", look(1_200))
        assertEquals(0.36, control.share, 1e-9)
    }

    @Test
    fun itComesBackInSmallStepsOnlyWhileTheCarKeepsUp() {
        look(1_500)
        repeat(10) { look(50) }
        assertEquals("not yet", 0.6, control.share, 1e-9)
        look(50)
        assertEquals(0.7, control.share, 1e-9)
        look(200)
        repeat(10) { look(50) }
        assertEquals("a slower moment starts the wait afresh", 0.7, control.share, 1e-9)
        repeat(60) { look(50) }
        assertEquals(1.0, control.share, 1e-9)
    }

    @Test
    fun itNeverGoesBelowWhatCanBeRead() {
        repeat(50) { look(5_000) }
        assertEquals(BitrateControl.LEAST, control.share, 1e-9)
        assertFalse(look(5_000))
    }

    @Test
    fun aStillPictureSaysNothingAboutTheLink() {
        look(1_500)
        repeat(100) { assertFalse(look(null)) }
        assertEquals(0.6, control.share, 1e-9)
    }
}
