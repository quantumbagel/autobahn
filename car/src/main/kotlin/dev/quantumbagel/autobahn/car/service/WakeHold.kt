// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import dev.quantumbagel.autobahn.car.output.CarResources

/** Who needs the CPU awake. [onFirst] runs when the first holder comes, [onLast] when the last one has gone. */
internal class Holders(private val onFirst: () -> Unit, private val onLast: () -> Unit) {
    private val held = HashSet<Any>()

    @Synchronized
    fun add(owner: Any) {
        if (held.add(owner) && held.size == 1) onFirst()
    }

    @Synchronized
    fun remove(owner: Any) {
        if (held.remove(owner) && held.isEmpty()) onLast()
    }
}

/**
 * A partial wake lock (CPU only) held from the start of a connection's setup until it is over, reconnecting included:
 * wireless setup, the link, encoder and input keep running with the phone screen off. Each part holds it for itself. Whether the car picture keeps drawing then is the display's business, not the wake lock's: the car
 * display is a private virtual display, which on the emulator kept drawing with the phone's screen off (not paused,
 * frames and taps continued; README lifetime table); a phone that pauses app virtual displays with its own screen
 * could not be overridden by an ordinary app (that needs `ADD_TRUSTED_DISPLAY`), and no phone has been observed yet.
 * Acquired with a timeout and renewed, so a missed release can never hold the phone awake for long.
 */
class WakeHold(context: Context) {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autobahn:car-projection")
        .apply { setReferenceCounted(false) }
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var held = false
    private val holders = Holders(::lockNow, ::unlock)

    private val renew = object : Runnable {
        override fun run() {
            if (!held) return
            lock.acquire(TIMEOUT_MILLIS)
            handler.postDelayed(this, RENEW_MILLIS)
        }
    }

    fun acquire(owner: Any) = holders.add(owner)

    fun release(owner: Any) = holders.remove(owner)

    private fun lockNow() {
        held = true
        lock.acquire(TIMEOUT_MILLIS)
        CarResources.wakeLocks.incrementAndGet()
        handler.postDelayed(renew, RENEW_MILLIS)
    }

    private fun unlock() {
        held = false
        handler.removeCallbacks(renew)
        if (lock.isHeld) lock.release()
        CarResources.wakeLocks.decrementAndGet()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10 * 60 * 1000L
        const val RENEW_MILLIS = 5 * 60 * 1000L
    }
}
