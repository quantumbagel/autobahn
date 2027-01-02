// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A switch in the person's Bluetooth settings: borrowed, and always given back. */
class CarBluetoothTest {
    private class Phone(var allowed: Boolean?) : CarBluetooth.Android {
        override var note: String? = null
        override fun musicAllowed(address: String) = allowed
        override fun allowMusic(address: String, allowed: Boolean): Boolean {
            this.allowed = allowed
            return true
        }
    }

    private val car = "02:00:00:00:00:01"

    @Test
    fun whatWasSwitchedOffComesBackAlsoAfterACrash() {
        val phone = Phone(allowed = true)
        CarBluetooth(phone) {}.quiet(car)
        assertEquals(false, phone.allowed)
        // That companion is gone. Bluetooth is off when the next one starts, and on a little later.
        phone.allowed = null
        val next = CarBluetooth(phone) {}
        next.restore()
        assertEquals("not forgotten", car, phone.note)
        phone.allowed = false
        next.restore()
        assertEquals(true, phone.allowed)
        assertNull(phone.note)
    }

    @Test
    fun whatThePersonSwitchedOffStaysOff() {
        val phone = Phone(allowed = false)
        val bluetooth = CarBluetooth(phone) {}
        bluetooth.quiet(car)
        bluetooth.restore()
        assertEquals(false, phone.allowed)
    }
}
