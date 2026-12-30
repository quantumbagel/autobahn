// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.LockBar
import dev.quantumbagel.autobahn.windows.wire.WhileLocked

/**
 * What Android's trust service says of the phone's main user: whether their credential is needed now ([locked]), and what else than a
 * lock keeps the phone closed ([bar]).
 */
internal data class LockFacts(val locked: Boolean, val bar: LockBar = LockBar.NONE)

/** [state] is about the apps in the car's windows, [bar] about the whole car. */
internal data class LockDecision(val state: WhileLocked, val bar: LockBar)

/**
 * Whether a connected car may be used behind the phone's lock, decided in the companion so that Autobahn can only ask.
 *
 * A cable starts a session behind the lock. So with any car its apps go on only once the phone was open: otherwise a locked phone and a
 * receiver of one's own would be enough to use every app on it. With a car that Autobahn knows and the person trusts they do at
 * once. Either way that holds through later locks until Autobahn takes it back, its car display stays away, or Android asks for the
 * credential for a reason of its own; after that the phone has to be opened, whatever the car. Not thread-safe: the monitor's.
 */
internal class LockRule(private val supported: Boolean) {
    private var begun = false

    /** Android asked for more than a lock does, and the phone wasn't opened since. It outlives the car. */
    private var barred = false
    private var carSeenAt = 0L
    private var last: LockFacts? = null
    private var lastAt = 0L

    /** No car is connected any more. */
    fun end(now: Long) {
        begun = false
        carSeenAt = now
    }

    /** [car]: Autobahn's car display is there. */
    fun decide(car: Boolean, read: LockFacts, now: Long, may: CarMay): LockDecision {
        // One answer that didn't come in time must not close a car on the road.
        val facts = last?.takeIf { read.bar == LockBar.UNREADABLE && now - lastAt < GLITCH_MS } ?: read.also {
            last = it
            lastAt = now
        }
        val readable = facts.bar == LockBar.NONE || facts.bar == LockBar.MORE_THAN_A_LOCK
        if (readable) barred = facts.locked && (barred || facts.bar == LockBar.MORE_THAN_A_LOCK)
        val bar = if (!readable) facts.bar else if (barred) LockBar.MORE_THAN_A_LOCK else LockBar.NONE
        if (car) carSeenAt = now else if (now - carSeenAt > RECONNECT_MS) begun = false
        begun = bar == LockBar.NONE && (!facts.locked || begun || may == CarMay.GO_ON && car)
        val state = when {
            may == CarMay.STOP_WITH_THE_LOCK -> WhileLocked.OFF
            !supported -> WhileLocked.UNSUPPORTED
            // Said before there is a car display, so that a trusted car doesn't show anything in the first moment either.
            bar != LockBar.NONE -> WhileLocked.UNLOCK_FIRST
            !car -> WhileLocked.NO_CAR
            else -> if (begun) WhileLocked.ON else WhileLocked.UNLOCK_FIRST
        }
        return LockDecision(state, bar)
    }

    companion object {
        /** Longer than `:link` takes to bring a dropped connection back. */
        const val RECONNECT_MS = 60_000L

        /** How long the last answer of Android's stands in for one that is missing. */
        const val GLITCH_MS = 3_000L

        /**
         * `LockPatternUtils.StrongAuthTracker`'s reasons that are no more than a lock: the person locked it, 72 hours without a PIN,
         * an update being prepared, trust that ran out. Every other one ends it, also one that a later Android adds: a
         * restart, Lockdown, a lock from afar or by a device policy, too many wrong tries, a suspected theft.
         */
        private const val ORDINARY = 0x04 or 0x10 or 0x40 or 0x80

        private val OWNER = Regex("""\(id=0,[^\n]*\) \(current\):[^\n]*\bdeviceLocked=([01])[^\n]*\bstrongAuthRequired=0x([0-9a-f]{1,7})\b""")
        private val OTHER = Regex("""\(id=[1-9][0-9]*,[^\n]*\) \(current\)""")

        /** From `dumpsys trust`. */
        fun facts(trust: String?): LockFacts {
            val owner = OWNER.find(trust.orEmpty())?.destructured
                ?: return LockFacts(locked = true, if (OTHER.containsMatchIn(trust.orEmpty())) LockBar.OTHER_USER else LockBar.UNREADABLE)
            val (locked, auth) = owner
            val more = locked == "1" && auth.toInt(16) and ORDINARY.inv() != 0
            return LockFacts(locked == "1", if (more) LockBar.MORE_THAN_A_LOCK else LockBar.NONE)
        }

        /** From `dumpsys display`: the virtual display [name] of the app [packageName] with [uid], as the display service names it. */
        fun hasDisplay(displays: String?, packageName: String, uid: Int, name: String): Boolean =
            displays != null && Regex("\"virtual:${Regex.escape(packageName)},$uid,${Regex.escape(name)},\\d+\"") in displays
    }
}
