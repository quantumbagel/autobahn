// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

/** When Autobahn next wants to hear from Android about the charger. */
internal sealed interface Rearm {
    /** As soon as the device charges. */
    data object NextCharge : Rearm

    /** While it goes on charging, not before [delayMs]: by how late the answer comes one can tell that it was unplugged. */
    data class Later(val delayMs: Long) : Rearm
}

/**
 * Tells the start of charging from its going on. While Autobahn runs, Android says when the charger is connected
 * ([connected]). When it does not run, only a job that needs a charging device can wake it ([jobRan]), and such a job runs
 * at any time during a charge: one that comes much later than it was due had to wait for the next. Pure.
 */
internal class ChargeStart(private val now: () -> Long, private val store: Store) {
    interface Store {
        var on: Boolean

        /** When a job that waits out the present charge is due, on [now]'s clock; 0 when none does. */
        var dueAt: Long
    }

    /** Turned on or off by the person; also at every start of the app, since a restart of the device forgets jobs. */
    fun arm(charging: Boolean): Rearm = if (charging) later() else unplugged()

    /** Android says the charger was just connected: this is a start. */
    fun connected(): Rearm = later()

    fun unplugged(): Rearm {
        store.dueAt = 0
        return Rearm.NextCharge
    }

    /** A job ran, which it does only while the device charges. True when this charge has just begun. */
    fun jobRan(): Pair<Boolean, Rearm> {
        val due = store.dueAt
        val started = due == 0L || now() - due > SAME_CHARGE_MILLIS
        return started to later()
    }

    private fun later(): Rearm {
        store.dueAt = now() + LOOK_MILLIS
        return Rearm.Later(LOOK_MILLIS)
    }

    companion object {
        const val LOOK_MILLIS: Long = 15 * 60_000

        /** Android runs a job that is due on a charging device well within this. */
        const val SAME_CHARGE_MILLIS: Long = 5 * 60_000
    }
}

/** What can be done when charging starts, and what the setting says about it. */
internal enum class OpenWay {
    /** Android lets only the home app come to the front by itself. */
    BY_ITSELF,

    /** A notification to tap. */
    NOTIFICATION,

    /** Notifications are off as well: nothing at all would happen. */
    NONE;

    companion object {
        fun of(homeApp: Boolean, notifications: Boolean): OpenWay = when {
            homeApp -> BY_ITSELF
            notifications -> NOTIFICATION
            else -> NONE
        }
    }
}
