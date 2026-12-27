// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import java.util.Locale

/** How far the track is, both as the playing app published them. */
data class MediaProgress(val positionMs: Long, val durationMs: Long) {
    val fraction: Float get() = (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)

    // Like the session's: a track's length says a lot about which track it is.
    override fun toString(): String = "MediaProgress"

    companion object {
        /**
         * What an app's playback state and metadata say at [nowMs], or null when they do not say enough: no position,
         * no length (a live stream), or a position past the end, which belongs to another track.
         *
         * @param positionMs the position when the app last reported it, at [updatedMs] on the clock of [nowMs].
         * @param advancing playing right now, so the position has moved on since by [speed].
         */
        fun of(
            positionMs: Long, durationMs: Long, updatedMs: Long, speed: Float, advancing: Boolean, nowMs: Long,
        ): MediaProgress? {
            if (positionMs < 0 || durationMs <= 0 || positionMs > durationMs) return null
            if (!advancing) return MediaProgress(positionMs, durationMs)
            // Without the time of the report there is no telling how old the position is.
            if (updatedMs <= 0 || updatedMs > nowMs || !speed.isFinite()) return null
            val now = positionMs + ((nowMs - updatedMs) * speed.toDouble()).toLong()
            return MediaProgress(now.coerceIn(0, durationMs), durationMs)
        }

        /** [ms] as 3:46, or 1:03:46 when [hours] (the track is that long, so both of its times read alike). */
        fun clock(ms: Long, hours: Boolean, locale: Locale): String {
            val s = ms.coerceAtLeast(0) / 1_000
            return if (hours) String.format(locale, "%d:%02d:%02d", s / 3_600, s / 60 % 60, s % 60)
            else String.format(locale, "%d:%02d", s / 60, s % 60)
        }
    }
}
