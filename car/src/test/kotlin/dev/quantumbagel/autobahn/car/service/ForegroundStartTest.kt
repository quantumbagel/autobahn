// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.content.pm.ServiceInfo
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Starting the projection service and putting it in the foreground can be refused by Android: from the background on
 * Android 12+ (and before, as a plain background-start refusal), or on Android 14+ when the `connectedDevice` type's
 * prerequisite is missing. Every refusal is a typed outcome with its own explanation, never a crash. The platform calls
 * are fakes here; what a phone really throws, and when, only a device can show.
 */
class ForegroundStartTest {
    /** Android 12's ForegroundServiceStartNotAllowedException is an IllegalStateException; this stands in for it. */
    private class NotAllowed :
        IllegalStateException("startForegroundService() not allowed due to mAllowStartForeground false")

    @Test
    fun aRefusedServiceStartIsAnOutcomeNotACrash() {
        assertEquals(ForegroundOutcome.Started, ForegroundStart.launch { })
        val bg = ForegroundStart.launch { throw NotAllowed() }
        assertEquals(ForegroundRefusal.NOT_ALLOWED_FROM_BACKGROUND, (bg as ForegroundOutcome.Refused).reason)
        val pre12 =
            ForegroundStart.launch { throw IllegalStateException("Not allowed to start service Intent: app is in background") }
        assertEquals(ForegroundRefusal.NOT_ALLOWED_FROM_BACKGROUND, (pre12 as ForegroundOutcome.Refused).reason)
        val sec = ForegroundStart.launch { throw SecurityException("not allowed") }
        assertEquals(ForegroundRefusal.FAILED, (sec as ForegroundOutcome.Refused).reason)
    }

    @Test
    fun theServiceAsksForTheConnectedDeviceTypeOnEveryLevel() {
        for (sdk in listOf(29, 30, 31, 33, 34, 35, 36, 37)) {
            var asked: Int? = null
            assertEquals(ForegroundOutcome.Started, ForegroundStart.enter(sdk) { type -> asked = type })
            assertEquals("API $sdk", ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, asked)
        }
    }

    @Test
    fun aMissingPrerequisiteOnAndroid14IsItsOwnRefusal() {
        val r34 =
            ForegroundStart.enter(34) { throw SecurityException("Starting FGS with type connectedDevice requires permissions") }
        assertEquals(ForegroundRefusal.MISSING_PREREQUISITE, (r34 as ForegroundOutcome.Refused).reason)
        val r33 = ForegroundStart.enter(33) { throw SecurityException("odd") }
        assertEquals(ForegroundRefusal.FAILED, (r33 as ForegroundOutcome.Refused).reason)
        val r31 = ForegroundStart.enter(31) { throw NotAllowed() }
        assertEquals(ForegroundRefusal.NOT_ALLOWED_FROM_BACKGROUND, (r31 as ForegroundOutcome.Refused).reason)
        val other = ForegroundStart.enter(36) { throw IllegalArgumentException("bad notification") }
        assertEquals(ForegroundRefusal.FAILED, (other as ForegroundOutcome.Refused).reason)
    }

    @Test
    fun eachRefusalIsExplainedApartInTheL01Family() {
        val explanations = ForegroundRefusal.entries.map { UsbExplainer.foregroundRefused(it) }
        assertTrue(explanations.all { it.code == "L01" })
        assertEquals(ForegroundRefusal.entries.size, explanations.map { it.sentence }.toSet().size)
        assertTrue(explanations.all { it.actions.isNotEmpty() })
    }
}
