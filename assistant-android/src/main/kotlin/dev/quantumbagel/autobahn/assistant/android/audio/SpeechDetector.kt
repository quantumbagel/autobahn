// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlin.math.abs

/**
 * Which 20 ms windows of 16 kHz mono PCM16 are loud enough for speech. Windows are counted from the first sample and go
 * on across packets, so how the sound was split does not matter.
 *
 * Loud is a mean amplitude of [LOUD], or twice the steady noise if that is more. The noise is the quietest 100 ms of the
 * last 3 s. Speech has a gap in nearly every such span, which brings the limit down again; an engine or a road has none.
 * Below twice the noise, its own swings count as speech; well above that, speech over noise is missed or falls apart.
 * Until 3 s were heard the limit is [LOUD]: the first words after opening cannot be told from noise yet.
 */
private class SpeechWindows {
    private var sum = 0
    private var count = 0
    private var limit = LOUD * WINDOW

    private val blocks = IntArray(30)
    private var filled = 0
    private var next = 0
    private var block = 0
    private var inBlock = 0

    /** Steady noise raised the limit. */
    val noisy get() = limit > LOUD * WINDOW

    /** Something in the last 3 s stood out from the noise. */
    var varied = false
        private set

    /** Calls [window] for each window completed by [bytes], with whether it is loud. */
    inline fun accept(bytes: ByteArray, window: (Boolean) -> Unit) {
        require(bytes.size in 2..32_000 && bytes.size % 2 == 0)
        for (i in bytes.indices step 2) {
            if (add((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 255))) window(complete())
        }
    }

    fun add(sample: Int): Boolean {
        sum += abs(sample)
        return ++count == WINDOW
    }

    fun complete(): Boolean {
        val loud = sum >= limit
        block += sum
        sum = 0
        count = 0
        if (++inBlock == BLOCK) {
            blocks[next] = block
            next = (next + 1) % blocks.size
            if (filled < blocks.size) filled++
            block = 0
            inBlock = 0
            if (filled == blocks.size) {
                val floor = blocks.min()
                limit = maxOf(LOUD * WINDOW, 2 * floor / BLOCK)
                varied = blocks.max() >= maxOf(LOUD * WINDOW * BLOCK, 2 * floor)
            }
        }
        return loud
    }

    companion object {
        const val WINDOW = 320

        /** Windows in 100 ms: a single quiet window between two syllables is not the noise. */
        const val BLOCK = 5
        const val LOUD = 450
    }
}

/**
 * The end of one request, from the sound of it. Measures time in samples, not callbacks (car packets need not be 20 ms). So it never ends where the
 * sound stops coming, which is for whoever has a clock.
 */
internal class EndPointer {
    private val windows = SpeechWindows()
    private var samples = 0
    private var run = 0
    private var quiet = 0
    private var heard = false

    /** What was heard was more than noise that was there from the start. */
    private var distinct = false

    /** A steady noise floor isn't speech, even if it seemed so before the first 3 s were heard. */
    val hasSpeech get() = heard && (distinct || !windows.noisy)

    /** The longest request, 30 s: more may have been coming. */
    val full get() = samples >= 480_000

    /** Noise alone is given as long as silence: the person may not have begun to speak. */
    val done get() = full || if (hasSpeech) quiet >= PAUSE else samples >= 112_000

    /** Somebody speaks at this moment. */
    val speaking get() = hasSpeech && quiet == 0

    /** Any sound came at all, and be it silence. */
    val started get() = samples > 0

    /** Something was said, and then nothing for a moment. That is a pause as often as the end. */
    val resting get() = hasSpeech && quiet >= REST

    fun accept(bytes: ByteArray) {
        windows.accept(bytes) { loud ->
            if (loud) {
                if (run < RESUMED) run++
                if (run == RESUMED) {
                    heard = true
                    quiet = 0
                }
            } else {
                quiet++
                run = if (heard) maxOf(run - 1, 0) else 0
            }
            if (heard && windows.varied) distinct = true
        }
        samples += bytes.size / 2
    }

    private companion object {
        /** Windows, 1.5 s: someone looking for the rest of a name is not done. Pressing Talk ends it at once. */
        const val PAUSE = 75

        /** Windows, 400 ms: longer than the gaps between words. */
        const val REST = 20

        /**
         * Windows, 60 ms: this much sound is speech that goes on. Less is a click or a bump: it does not count as quiet, but
         * does not start the pause again either.
         */
        const val RESUMED = 3
    }
}
