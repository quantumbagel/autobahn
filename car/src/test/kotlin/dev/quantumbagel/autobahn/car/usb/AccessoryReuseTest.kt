// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F15: re-opening the same accessory without a replug can hand the new session bytes the previous session's read left
 * in the accessory driver. Autobahn refuses to reuse a handle a session of this process already opened until Android
 * reports the car attached or detached again, and says to plug in again.
 */
class AccessoryReuseTest {
    private val car = AccessoryFacts("Android", "Android Auto", "1.0")

    @Test
    fun aFreshAttachMayBeOpenedOnceThenOnlyAfterTheNextCableEvent() {
        val handles = AccessoryHandles<AccessoryFacts>()
        assertTrue("an accessory this process never opened", handles.mayOpen(car))
        handles.opened(car)
        assertFalse("the same handle again, without a replug", handles.mayOpen(car))
        handles.attached(car)
        assertTrue("Android reported it attached again", handles.mayOpen(car))
        handles.opened(car)
        handles.detached()
        assertTrue("after a detach", handles.mayOpen(car))
    }

    @Test
    fun aLateFailedOpenCannotReleaseTheNewCableReservation() {
        val handles = AccessoryHandles<AccessoryFacts>()
        val first = checkNotNull(handles.claim(car))
        assertFalse(handles.mayOpen(car))
        handles.detached()
        val next = checkNotNull(handles.claim(car))
        handles.failed(first)
        assertFalse(handles.mayOpen(car))
        handles.failed(next)
        assertTrue(handles.mayOpen(car))
    }

    @Test
    fun aReplugNoticedOnlyAsADetachIsEnoughForFindMyCar() {
        val handles = AccessoryHandles<AccessoryFacts>()
        checkNotNull(handles.claim(car))
        assertNull("the session ended, the cable is still in", handles.claim(car))
        handles.detached() // the process-wide receiver; the new attach went to another app
        assertNotNull(handles.claim(car))
    }

    @Test
    fun aRefusedReuseIsExplainedAsPlugInAgain() {
        val e = UsbExplainer.explain(
            Diagnosis(DiagnosisCode.ACCESSORY_NOT_OFFERED, detail = "Android would not open the accessory"),
            listOf(UsbObservation.Scan(listOf(car), true), UsbObservation.OpenResult(false, reuseRefused = true)),
        )
        assertEquals("L01", e.code)
        assertEquals("Plug in again", e.title)
        assertTrue(e.actions.toString(), e.actions.any { "Unplug" in it })
        val busy = UsbExplainer.explain(
            Diagnosis(DiagnosisCode.ACCESSORY_NOT_OFFERED), listOf(UsbObservation.OpenResult(false)),
        )
        assertEquals("Connection busy", busy.title)
    }
}
