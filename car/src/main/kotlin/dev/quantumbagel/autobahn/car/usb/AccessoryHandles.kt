// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

/**
 * Whether an accessory may be opened for a new session (F15). The accessory driver can keep a read the previous
 * session started and never collected, and hand its bytes to the next read: a session re-opening the same accessory
 * without a replug may begin with the old session's leftovers. The conservative choice is made: a handle a session of
 * this process already opened is not opened again until Android reports the car attached or detached again; the person
 * is asked to plug in again. (The alternative, discarding bytes until something that looks like a version request,
 * would guess frame boundaries in bytes nobody asked for, and a car that ended a session on this connection is not known
 * to start another without a replug anyway.) The one exception is the bounded reconnect after a drop
 * ([UsbAccessoryPort.reopen]). A new process starts with nothing opened. Equality is the accessory's own
 * (`UsbAccessory.equals` compares its strings). Thread-safe.
 */
class AccessoryHandles<A> {
    private var used: A? = null
    private var reservation: Any? = null

    /** Reserve before a blocking open, even across service restarts. Only this open may undo its claim. */
    @Synchronized
    internal fun claim(accessory: A): Any? {
        if (!mayOpen(accessory)) return null
        used = accessory
        return Any().also { reservation = it }
    }

    @Synchronized
    internal fun failed(claim: Any) {
        if (claim === reservation) detached()
    }

    /** Android delivered [accessory] in an attach (a new cable event): it is fresh. */
    @Synchronized
    fun attached(accessory: A) {
        if (used == accessory) detached()
    }

    /** The car was unplugged: whatever comes next is fresh. */
    @Synchronized
    fun detached() {
        reservation = null
        used = null
    }

    @Synchronized
    fun mayOpen(accessory: A): Boolean = used != accessory

    /** A session opened [accessory]. */
    @Synchronized
    fun opened(accessory: A) {
        reservation = null
        used = accessory
    }
}
