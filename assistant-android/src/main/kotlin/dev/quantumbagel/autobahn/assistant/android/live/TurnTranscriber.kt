// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import java.util.Locale

/** A final result for exactly one supplied 16 kHz mono PCM16 clip, or null. Never opens a microphone. */
fun interface TurnTranscriber {
    suspend fun transcribe(pcm16: ByteArray): String?
}

/** Keep all the words, in order. Never match a prefix, remove a negation or discard punctuation inside a number. */
internal fun sameUtterance(local: String, remote: String): Boolean {
    fun words(text: String) = text.lowercase(Locale.ROOT).trim().split(WHITESPACE)
        .map { it.trimEnd('.', ',', '?', '!', ';', ':', '。', '，', '？', '！') }
        .filter { it.isNotBlank() }
    val expected = words(local)
    return expected.isNotEmpty() && expected == words(remote)
}

private val WHITESPACE = Regex("\\s+")

/**
 * Bounded copy of the existing microphone, not a second recorder. A pause ends only the clip, not authorization.
 * Include a short lead so the start of a word is not lost during speech detection. Discard an overlong utterance
 * through its next silence; its tail alone might mean the opposite of what was said.
 */
internal class TurnAudio(
    private val started: () -> Unit,
    private val complete: (ByteArray) -> Unit,
) {
    private var detector = VoiceDetector()
    private val lead = ByteArray(400 * 32)
    private var next = 0

    /** Seconds of the utterance, held only while it lasts. */
    private val clip = ArrayList<ByteArray>()

    /** Also counts what an overlong utterance no longer keeps. */
    private var size = 0

    fun accept(bytes: ByteArray) {
        // Speech begins and ends at the same sample however the source batches or splits its packets.
        var from = 0
        while (from < bytes.size) {
            val to = minOf(from + detector.left, bytes.size)
            accept(bytes, from, to)
            from = to
        }
    }

    private fun accept(bytes: ByteArray, from: Int, to: Int) {
        val was = detector.speaking
        detector.accept(bytes, from, to)
        if (was) keep(bytes, from, to) else remember(bytes, from, to)
        if (was == detector.speaking) return
        if (!was) {
            started()
            keep(lead, next, lead.size)
            keep(lead, 0, next)
            lead.fill(0)
            next = 0
        } else {
            val pcm = ByteArray(if (size <= MAX_CLIP) size else 0)
            for (at in pcm.indices step SECOND) clip[at / SECOND].copyInto(pcm, at, 0, minOf(SECOND, pcm.size - at))
            wipe()
            size = 0
            complete(pcm)
        }
    }

    private fun remember(bytes: ByteArray, from: Int, to: Int) {
        val n = minOf(to - from, lead.size - next)
        bytes.copyInto(lead, next, from, from + n)
        bytes.copyInto(lead, 0, from + n, to)
        next = (next + to - from) % lead.size
    }

    private fun keep(bytes: ByteArray, from: Int, to: Int) {
        var at = size
        size += to - from
        if (size > MAX_CLIP) return wipe()
        var read = from
        while (read < to) {
            if (at / SECOND == clip.size) clip += ByteArray(SECOND)
            val n = minOf(to - read, SECOND - at % SECOND)
            bytes.copyInto(clip[at / SECOND], at % SECOND, read, read + n)
            read += n
            at += n
        }
    }

    private fun wipe() {
        clip.forEach { it.fill(0) }
        clip.clear()
    }

    fun clear() {
        detector = VoiceDetector()
        wipe()
        lead.fill(0)
        size = 0
        next = 0
    }

    private companion object {
        const val SECOND = 32_000
        const val MAX_CLIP = 30 * SECOND
    }
}
