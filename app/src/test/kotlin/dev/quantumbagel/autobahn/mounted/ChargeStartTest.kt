// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import dev.quantumbagel.autobahn.mounted.ChargeStart.Companion.LOOK_MILLIS
import dev.quantumbagel.autobahn.mounted.ChargeStart.Companion.SAME_CHARGE_MILLIS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeStartTest {
    private var now = 1_000_000L
    private val store = object : ChargeStart.Store {
        override var on = true
        override var dueAt = 0L
    }
    private val charge = ChargeStart({ now }, store)
    private val later = Rearm.Later(LOOK_MILLIS)

    @Test
    fun turnedOnWithoutPowerTheFirstChargingJobIsAStart() {
        assertEquals(Rearm.NextCharge, charge.arm(charging = false))
        now += 3 * 3_600_000
        assertEquals(true to later, charge.jobRan())
    }

    @Test
    fun turnedOnWhileChargingNothingOpensUntilTheNextTime() {
        assertEquals(later, charge.arm(charging = true))
        now += LOOK_MILLIS + 20_000
        assertFalse("still the same charge", charge.jobRan().first)
    }

    @Test
    fun aLongChargeIsOneStart() {
        charge.arm(charging = false)
        assertTrue(charge.jobRan().first)
        repeat(20) {
            now += LOOK_MILLIS + 30_000
            assertFalse(charge.jobRan().first)
        }
    }

    @Test
    fun aJobThatHadToWaitForPowerFoundANewCharge() {
        charge.connected()
        // The car was switched off after ten minutes and on again in the evening; Autobahn was not running.
        now += 9 * 3_600_000
        assertTrue(charge.jobRan().first)
    }

    @Test
    fun aJobAndTheBroadcastForOneChargeAreOneStart() {
        charge.arm(charging = false)
        now += 60_000
        assertEquals("the broadcast is a start by itself", later, charge.connected())
        now += LOOK_MILLIS + SAME_CHARGE_MILLIS
        assertFalse(charge.jobRan().first)
        assertEquals(Rearm.NextCharge, charge.unplugged())
        now += 60_000
        assertTrue(charge.jobRan().first)
    }

    @Test
    fun onlyTheHomeAppOpensByItselfAndWithoutNotificationsNothingWould() {
        assertEquals(OpenWay.BY_ITSELF, OpenWay.of(homeApp = true, notifications = false))
        assertEquals(OpenWay.NOTIFICATION, OpenWay.of(homeApp = false, notifications = true))
        assertEquals(OpenWay.NONE, OpenWay.of(homeApp = false, notifications = false))
    }

    @Test
    fun asTheHomeAppThereIsOneDashboardInAndroidsHomeTask() {
        assertEquals(OneDashboard.Start.GO_TO_HOME, OneDashboard.startOf(isHome = false, homeAppHeld = true))
        assertEquals(OneDashboard.Start.STAY, OneDashboard.startOf(isHome = true, homeAppHeld = true))
        assertEquals(OneDashboard.Start.STAY, OneDashboard.startOf(isHome = false, homeAppHeld = false))
        assertEquals("the first start as Home, before Android has written it down", OneDashboard.Start.STAY,
            OneDashboard.startOf(isHome = true, homeAppHeld = false))
    }
}
