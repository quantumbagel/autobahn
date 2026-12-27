// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The exported attach activity's check: only an attach of a car Android itself lists is acted on. */
class AttachCheckTest {
    private data class Acc(val manufacturer: String?, val model: String?, val serial: String)

    private val car = Acc(AccessoryFilter.MANUFACTURER, AccessoryFilter.MODELS.first(), "real")
    private val other = Acc("Acme", "Dock", "dock")
    private val attachAction = "android.hardware.usb.action.USB_ACCESSORY_ATTACHED"

    private fun check(action: String? = attachAction, claimed: Acc?, attached: List<Acc>, live: Boolean = false) =
        AttachCheck.check(action, claimed, attached, { AccessoryFilter.matches(it.manufacturer, it.model) }, live)

    @Test
    fun anAttachedCarIsAcceptedAsAndroidsOwnInstance() {
        val listed = car.copy()
        val r = check(claimed = car, attached = listOf(other, listed))
        assertEquals(AttachVerdict.ACCEPTED, r.verdict)
        assertSame("the listed instance, not the intent's", listed, r.accessory)
    }

    @Test
    fun anotherActionIsIgnored() {
        for (action in listOf(
            null,
            "android.intent.action.MAIN",
            "android.hardware.usb.action.USB_ACCESSORY_DETACHED"
        )) {
            val r = check(action = action, claimed = car, attached = listOf(car))
            assertEquals(AttachVerdict.WRONG_ACTION, r.verdict)
            assertNull(r.accessory)
        }
    }

    @Test
    fun aForgedAccessoryThatIsNotAttachedIsIgnored() {
        val forged = car.copy(serial = "forged")
        assertEquals(AttachVerdict.NOT_ATTACHED, check(claimed = forged, attached = listOf(car)).verdict)
        assertEquals(AttachVerdict.NOT_ATTACHED, check(claimed = car, attached = emptyList()).verdict)
    }

    @Test
    fun anAttachedAccessoryThatIsNotACarIsIgnored() {
        assertEquals(AttachVerdict.NOT_A_CAR, check(claimed = other, attached = listOf(other, car)).verdict)
    }

    @Test
    fun whileASessionIsLiveTheAttachIsOnlyNoted() {
        val r = check(claimed = car, attached = listOf(car), live = true)
        assertEquals(AttachVerdict.LINK_LIVE, r.verdict)
        assertNull("nothing to replace the live session's accessory with", r.accessory)
    }

    @Test
    fun anIntentWithoutAnAccessoryTakesTheOneAttachedCarOnly() {
        assertSame(car, check(claimed = null, attached = listOf(other, car)).accessory)
        val second = car.copy(serial = "second")
        assertEquals(AttachVerdict.NOT_ATTACHED, check(claimed = null, attached = listOf(car, second)).verdict)
        assertEquals(AttachVerdict.NOT_ATTACHED, check(claimed = null, attached = listOf(other)).verdict)
    }
}
