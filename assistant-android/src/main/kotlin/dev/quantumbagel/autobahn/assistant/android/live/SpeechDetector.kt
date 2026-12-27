// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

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
internal class SpeechWindows {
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

    /** Bytes until the current window is complete. */
    val left get() = (WINDOW - count) * 2

    /** Calls [window] for each window completed by these bytes, with whether it is loud. */
    inline fun accept(bytes: ByteArray, from: Int, to: Int, window: (Boolean) -> Unit) {
        require(to - from in 2..32_000 && (to - from) % 2 == 0)
        for (i in from until to step 2) {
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

        /** 900 ms of quiet end what was said. */
        const val QUIET = 45

        /**
         * 60 ms of sound are speech that goes on. Less is a click or a bump: it does not count as quiet, but does not
         * start the 900 ms again either.
         */
        const val RESUMED = 3
    }
}

/** Speech in an open microphone, measured in samples like [EndPointer]. */
internal class VoiceDetector {
    /** Someone speaks: from [ONSET] of it until 900 ms of quiet. */
    var speaking = false
        private set
    private val windows = SpeechWindows()
    private var run = 0
    private var quiet = 0

    /** Bytes until [speaking] can change next. */
    val left get() = windows.left

    /** Whether there was sustained speech in [bytes], also when it had begun before. */
    fun accept(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Boolean {
        var sustained = false
        windows.accept(bytes, from, to) { loud ->
            if (loud) {
                if (run < ONSET) run++
                if (run >= SpeechWindows.RESUMED) quiet = 0
                if (run == ONSET) {
                    sustained = true
                    speaking = true
                }
            } else {
                if (run > 0) run--
                if (++quiet >= SpeechWindows.QUIET) speaking = false
            }
        }
        return sustained
    }

    /** What was said until now does not interrupt a reply that starts now. */
    fun rest() {
        run = 0
    }

    private companion object {
        /** 100 ms: a click or a short rest of echo is not an interruption. */
        const val ONSET = 5
    }
}

/** The end of one request. Measure time in samples, not callbacks (car packets need not be 20 ms). */
internal class EndPointer {
    private val windows = SpeechWindows()
    private var samples = 0
    private var run = 0
    private var quiet = 0

    /** What was heard was more than noise that was there from the start. */
    private var distinct = false
    var heard = false
        private set

    /** At the deadline a steady noise floor isn't a command, even if it triggered the initial indicator. */
    val hasSpeech get() = heard && (distinct || !windows.noisy)

    /** Noise alone is given as long as silence: the person may not have begun to speak. */
    val done
        get() = samples >= 480_000 ||
                if (hasSpeech) quiet >= SpeechWindows.QUIET else samples >= 112_000

    fun accept(bytes: ByteArray) {
        windows.accept(bytes, 0, bytes.size) { loud ->
            if (loud) {
                if (run < SpeechWindows.RESUMED) run++
                if (run == SpeechWindows.RESUMED) {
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
}
