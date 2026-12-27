// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

/** What Autobahn gives up while the phone is too warm, one step after the other. Each step includes those before it. */
enum class LoadStep {
    FULL,

    /** Apps in windows are asked for 30 pictures a second. */
    APPS_SLOWER,

    /** The car picture is made at 30 pictures a second, at a lower bitrate. */
    PICTURE_SLOWER,

    /** Apps nobody sees are closed instead of kept. */
    FEWER_APPS,
}

/** What Autobahn is holding back now. [memoryLow] closes the apps nobody sees too, however cool the phone is. */
data class Load(val step: LoadStep = LoadStep.FULL, val memoryLow: Boolean = false) {
    val appsSlower: Boolean get() = step >= LoadStep.APPS_SLOWER
    val pictureSlower: Boolean get() = step >= LoadStep.PICTURE_SLOWER
    val fewerApps: Boolean get() = step >= LoadStep.FEWER_APPS || memoryLow
}

enum class LoadReason { HEAT, MEMORY }

/** One step down or up, with when it was taken (the session's clock). */
data class LoadChange(val atMs: Long, val reason: LoadReason, val load: Load)

/**
 * Decides [load] from Android's thermal status and its low-memory flag. Down one step at a time, so that each has a
 * moment to help before the next; up only after the phone has been cooler for a while, also one at a time, so the
 * picture does not swing between two settings. Pure; not thread-safe.
 */
class LoadGovernor(private val now: () -> Long) {
    var load: Load = Load()
        private set
    private var steppedAt: Long? = null
    private var coolerSince: Long? = null
    private var enoughSince: Long? = null
    private var lookedAt: Long? = null

    /**
     * What to start a new picture with: the present load, unless nobody has looked for as long as a step back up takes
     * (the car was gone meanwhile). Then it starts in full and steps down again if it must.
     */
    fun resume(): Load {
        if (lookedAt.let { it != null && now() - it >= UP_STEP_MILLIS }) {
            load = Load()
            steppedAt = null
        }
        coolerSince = null
        enoughSince = null
        return load
    }

    /** [thermal] is a `PowerManager.THERMAL_STATUS_*` value. The changes made, none most of the time. */
    fun update(thermal: Int, lowMemory: Boolean): List<LoadChange> {
        lookedAt = now()
        return listOfNotNull(heat(thermal), memory(lowMemory))
    }

    private fun heat(thermal: Int): LoadChange? {
        val t = now()
        val wanted = wantedAt(thermal)
        val at = load.step
        if (wanted >= at) coolerSince = null
        return when {
            wanted > at -> {
                val wait = if (thermal >= SEVERE) HOT_STEP_MILLIS else DOWN_STEP_MILLIS
                if (steppedAt.let { it != null && t - it < wait }) null else stepTo(LoadStep.entries[at.ordinal + 1], t)
            }

            wanted < at -> {
                val since = coolerSince ?: t.also { coolerSince = it }
                if (t - since < UP_STEP_MILLIS) null else {
                    coolerSince = t
                    stepTo(LoadStep.entries[at.ordinal - 1], t)
                }
            }

            else -> null
        }
    }

    private fun stepTo(step: LoadStep, t: Long): LoadChange {
        steppedAt = t
        load = load.copy(step = step)
        return LoadChange(t, LoadReason.HEAT, load)
    }

    private fun memory(low: Boolean): LoadChange? {
        val t = now()
        if (low) enoughSince = null
        val over = !low && load.memoryLow && t - (enoughSince ?: t.also { enoughSince = it }) >= UP_STEP_MILLIS
        if (load.memoryLow == low || (!low && !over)) return null
        load = load.copy(memoryLow = low)
        return LoadChange(t, LoadReason.MEMORY, load)
    }

    companion object {
        /** `PowerManager.THERMAL_STATUS_LIGHT`, `_MODERATE` and `_SEVERE`. */
        const val LIGHT: Int = 1
        const val MODERATE: Int = 2
        const val SEVERE: Int = 3

        /** The least time between two steps down, and the same once Android says the heat is severe. */
        const val DOWN_STEP_MILLIS: Long = 20_000
        const val HOT_STEP_MILLIS: Long = 5_000

        /** How long the phone must have been cooler, or have had memory to spare, for each step back up. */
        const val UP_STEP_MILLIS: Long = 180_000

        fun wantedAt(thermal: Int): LoadStep = when {
            thermal >= SEVERE -> LoadStep.FEWER_APPS
            thermal >= MODERATE -> LoadStep.PICTURE_SLOWER
            thermal >= LIGHT -> LoadStep.APPS_SLOWER
            else -> LoadStep.FULL
        }
    }
}

/**
 * How much of the bitrate the link and the car keep up with, from how long the car takes to confirm pictures: less at
 * once when it falls behind, more again in small steps after it has kept up for a while. Asked about once a second. Pure;
 * not thread-safe.
 */
internal class BitrateControl(private val now: () -> Long) {
    /** 1 is what the encoder was planned with. */
    var share: Double = 1.0
        private set
    private var slowLooks = 0
    private var keptUpSince: Long? = null

    /** [worstMs]: the longest delay since the last look, null when no picture was under way. True when [share] changed. */
    fun update(worstMs: Long?): Boolean {
        if (worstMs == null) return false
        val t = now()
        if (worstMs >= SLOW_MILLIS) {
            keptUpSince = null
            slowLooks++
            // One late picture is a keyframe or a passing disturbance; two looks in a row, or a long stall, are not.
            if (slowLooks < 2 && worstMs < STALLED_MILLIS) return false
            slowLooks = 0
            return set(share * DOWN)
        }
        slowLooks = 0
        if (worstMs > FINE_MILLIS) {
            keptUpSince = null
            return false
        }
        val since = keptUpSince ?: t.also { keptUpSince = it }
        if (t - since < UP_AFTER_MILLIS) return false
        keptUpSince = t
        return set(share + UP)
    }

    private fun set(wanted: Double): Boolean {
        val next = wanted.coerceIn(LEAST, 1.0)
        return (next != share).also { share = next }
    }

    companion object {
        /** A picture confirmed later than this is late for a finger on the screen. */
        const val SLOW_MILLIS: Long = 300
        const val STALLED_MILLIS: Long = 1_000
        const val FINE_MILLIS: Long = 150
        const val UP_AFTER_MILLIS: Long = 10_000
        const val DOWN: Double = 0.6
        const val UP: Double = 0.1

        /** Text is still readable; below this it would only get uglier. */
        const val LEAST: Double = 0.2
    }
}
