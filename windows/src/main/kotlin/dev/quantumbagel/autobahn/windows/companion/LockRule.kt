// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.wire.WhileLocked

/** What Android's trust service says of the phone's main user: whether their credential is needed now, and why if for more than a lock. */
internal data class LockFacts(val locked: Boolean, val strongAuth: Int)

/**
 * Whether apps in the car's windows go on behind the phone's lock, decided in the companion so that Autobahn can only ask.
 *
 * It begins only while the phone is open. The head unit isn't authenticated, and a cable starts a session behind the lock:
 * without this, a locked phone and a receiver of one's own would be enough to use every app on it. Once begun it holds
 * through later locks until Autobahn takes it back, its car display stays away, or Android asks for the credential for
 * a reason of its own. Not thread-safe: the monitor's.
 */
internal class LockRule(private val supported: Boolean) {
    private var begun = false
    private var carSeenAt = 0L

    /** Nobody asks for it, or not any more. */
    fun end(now: Long): WhileLocked {
        begun = false
        carSeenAt = now
        return WhileLocked.OFF
    }

    /** While it is asked for. [car]: Autobahn's car display is there. [facts] null: they can't be read, or another user is in front. */
    fun decide(car: Boolean, facts: LockFacts?, now: Long): WhileLocked {
        if (!supported) return WhileLocked.UNSUPPORTED
        if (car) carSeenAt = now else if (now - carSeenAt > RECONNECT_MS) begun = false
        begun = when {
            facts == null -> false
            !facts.locked -> true
            facts.strongAuth and ORDINARY.inv() != 0 -> false
            else -> begun
        }
        return if (!car) WhileLocked.NO_CAR else if (begun) WhileLocked.ON else WhileLocked.UNLOCK_FIRST
    }

    companion object {
        /** Longer than `:link` takes to bring a dropped connection back. */
        const val RECONNECT_MS = 60_000L

        /**
         * `LockPatternUtils.StrongAuthTracker`'s reasons that are no more than a lock: the person locked it, 72 hours without a PIN,
         * an update being prepared, trust that ran out. Every other one ends it, also one that a later Android adds: a
         * restart, Lockdown, a lock from afar or by a device policy, too many wrong tries, a suspected theft.
         */
        private const val ORDINARY = 0x04 or 0x10 or 0x40 or 0x80

        private val OWNER = Regex("""\(id=0,[^\n]*\) \(current\):[^\n]*\bdeviceLocked=([01])[^\n]*\bstrongAuthRequired=0x([0-9a-f]{1,7})\b""")

        /** From `dumpsys trust`. Null for text that doesn't say it, and while the main user is not the one in front. */
        fun facts(trust: String?): LockFacts? =
            OWNER.find(trust ?: return null)?.destructured?.let { (locked, auth) -> LockFacts(locked == "1", auth.toInt(16)) }

        /** From `dumpsys display`: the virtual display [name] of the app [packageName] with [uid], as the display service names it. */
        fun hasDisplay(displays: String?, packageName: String, uid: Int, name: String): Boolean =
            displays != null && Regex("\"virtual:${Regex.escape(packageName)},$uid,${Regex.escape(name)},\\d+\"") in displays
    }
}
