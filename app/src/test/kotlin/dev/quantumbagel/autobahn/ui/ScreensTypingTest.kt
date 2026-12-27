// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.home.DriveStatus
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Home's Screens sheet offers Rename and a name for Save: on both displays, in every driving state. */
class ScreensTypingTest {
    private val moving = DriveStatus(restricted = true, summary = "Driving", simulated = false)
    private val parked = DriveStatus(restricted = false, summary = "Parked.", simulated = false)

    @Test
    fun layoutsAreNamedWhetherTheCarIsParkedOrMoving() {
        for (drive in listOf(parked, moving)) {
            assertTrue(ScreensTyping.allowed(drive))
            assertNull(ScreensTyping.blockedBecause(drive))
        }
    }
}
