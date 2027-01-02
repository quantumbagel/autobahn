// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/**
 * What the pictures of a pane mean, one small copy at a time. Pure: the caller passes the time.
 *
 * A plain dark picture can be an app that is dark, or one that Android blacks out because its window is secure. The
 * picture cannot tell, so it only leads to the question ([Next.ASK]); the companion answers it from the window's own
 * flag. Without an answer the app counts as dark, never as protected.
 */
internal class PictureRules {
    enum class Next {
        /** Look again. */
        WAIT,

        /** The app's first picture. */
        FIRST_FRAME,

        /** There is something to see, also after the first picture. */
        SOMETHING,

        /** Plain and dark: ask why. */
        ASK,
    }

    /** The first picture was there; from now on only a pane that goes dark matters. */
    var started = false
        private set
    private var askedAt = NEVER

    private var returning = false
    private var previous: IntArray? = null
    private var firstAt = NEVER
    private var quietSince = NEVER
    val comparing: Boolean get() = previous != null

    fun restart(returning: Boolean = false) {
        started = false
        askedAt = NEVER
        this.returning = returning
        forgetFrame()
    }

    fun forgetFrame() {
        previous = null
        firstAt = NEVER
        quietSince = NEVER
    }

    /** The question was answered. The pane has its first picture then, whatever it shows. */
    fun answered() {
        forgetFrame()
        started = true
    }

    /**
     * A waking surface can already contain the app while Android or the app still scales it.
     * Compare only the small brightness samples. A game in motion must never wait for a still scene.
     */
    private fun settled(pixels: IntArray, now: Long): Boolean {
        if (firstAt == NEVER) firstAt = now
        if (now - firstAt >= MAX_RETURN_MS) return true
        val old = previous
        val sample = CoverRules.brightness(pixels)
        previous = sample
        if (old == null || sample.indices.count { kotlin.math.abs(sample[it] - old[it]) > 10 } >= sample.size / 64) {
            quietSince = now
        }
        return now - quietSince >= QUIET_MS
    }

    /** [variance] and [luma] (0..255) of a copy taken [waited] ms after the look began. */
    fun next(variance: Double, luma: Double, waited: Long, appOnTop: Boolean, now: Long, pixels: IntArray): Next {
        val plain = variance <= FrameWatcher.UNIFORM_LIMIT
        val dark = plain && luma <= DARK_LUMA
        if (!started) {
            if (plain) {
                forgetFrame()
                if (waited <= PLAIN_GRACE_MS || !appOnTop) return Next.WAIT
            }
            if (dark && askedAt == NEVER) return ask(now)
            if (dark && now - askedAt < ANSWER_MS) return Next.WAIT
            if (!plain && returning && !settled(pixels, now)) return Next.WAIT
            answered()
            return Next.FIRST_FRAME
        }
        if (!dark) {
            askedAt = NEVER
            return Next.SOMETHING
        }
        return if (askedAt == NEVER || now - askedAt >= ASK_AGAIN_MS) ask(now) else Next.WAIT
    }

    private fun ask(now: Long): Next {
        askedAt = now
        return Next.ASK
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE
        private const val QUIET_MS = 40L
        private const val MAX_RETURN_MS = 200L

        /** Some apps start with a plain screen; before this a plain picture is not taken for theirs. */
        const val PLAIN_GRACE_MS = 3_000L

        /** How long the first picture waits for the answer. */
        const val ANSWER_MS = 2_500L

        /** While a pane stays dark the question is asked again this often: the flag can be set later. */
        const val ASK_AGAIN_MS = 30_000L

        /** Blacked out is 0; a dark theme's own ground is usually above this. */
        const val DARK_LUMA = 4.0
    }
}
