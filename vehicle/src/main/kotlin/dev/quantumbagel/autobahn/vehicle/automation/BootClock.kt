// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

/**
 * What a run is stamped with besides the monotonic `VehicleClock` (which, on Android, is `elapsedRealtime` and starts
 * again at every boot): which boot it happened in, and the wall clock. Injected, because `:vehicle` sees no Android:
 * the app passes `Settings.Global.BOOT_COUNT` and `System.currentTimeMillis`.
 *
 * @param bootId this boot's identity, or null if it is not known.
 * @param bootStartMs the monotonic clock's reading at boot (0 for `elapsedRealtime`), or null if it is not known.
 * @param wall the wall clock in epoch milliseconds, or null where there is none.
 */
class BootClock(
    val bootId: String?,
    val bootStartMs: Long? = 0,
    private val wall: () -> Long? = { null },
) {
    fun wallMs(): Long? = wall()

    companion object {
        /** No boot or wall information: a record from another timeline is then judged by its monotonic stamp only. */
        val UNKNOWN: BootClock = BootClock(bootId = null, bootStartMs = null)

        /** Persisted proof of an earlier timeline when an id was unavailable; never a real boot id. */
        const val EARLIER_BOOT: String = "earlier"
    }
}

/**
 * How long a rule must still wait after a run, across reboots (question 13 in DECISIONS.md).
 *
 * - **Same boot** (both boot ids known and equal): the monotonic clock, exactly.
 * - **Another boot** (both known, different): the run is at least as old as this boot's uptime, and the wall clock's
 *   difference is used when both stamps have it: elapsed = max(uptime, wall now - wall then), clamped to
 *   [0, cooldown]. A clock set back can therefore never hold a rule longer than one cooldown after boot, and a clock
 *   set forward lets it run early (the wall clock is believed).
 * - **Unknown** (a boot id is missing): if the monotonic stamp is not in the future, it may be this boot, and the
 *   monotonic difference is used (the shorter elapsed time of the two possibilities, so the rule waits at most one
 *   cooldown from the stamp). A future stamp or [BootClock.EARLIER_BOOT] gets uptime credit only; never trust
 *   a wall jump without two known identities. With neither origin nor reliable elapsed time, give no credit.
 *   A future stamp with matching ids is a clock anomaly, not permission to switch to wall time.
 */
object Cooldown {
    /** The remaining wait, 0 to [cooldownMs], for a run stamped ([atMs], [bootId], [wallMs]) at monotonic [nowMs]. */
    fun remaining(atMs: Long, bootId: String?, wallMs: Long?, cooldownMs: Long, nowMs: Long, boot: BootClock): Long {
        if (cooldownMs <= 0) return 0
        fun elapsed(now: Long, then: Long): Long {
            if (now <= then) return 0
            val delta = now - then
            return if (delta < 0) cooldownMs else minOf(delta, cooldownMs) // positive difference overflowed
        }

        val uptime = boot.bootStartMs?.let { elapsed(nowMs, it) } ?: 0L
        val credit = when {
            bootId == BootClock.EARLIER_BOOT -> uptime
            bootId == null || boot.bootId == null -> if (atMs > nowMs) uptime else elapsed(nowMs, atMs)
            bootId == boot.bootId -> elapsed(nowMs, atMs)
            else -> {
                val wall = wallMs?.let { then -> boot.wallMs()?.let { elapsed(it, then) } } ?: 0L
                maxOf(uptime, wall)
            }
        }
        return cooldownMs - credit
    }
}
