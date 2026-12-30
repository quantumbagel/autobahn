// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.TalkSound
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How long something may be late, for what Autobahn says by itself. */
internal enum class Urgency(val patienceMs: Long) {
    /** Of use only about now, such as that a message came. */
    PASSING(20_000),

    /** Somebody asked to be told, as with a timer: late is better than never. */
    DUE(30 * 60_000),
}

/**
 * Says a sentence that nobody asked for at that moment. It never opens a microphone, and never talks into one: while Talk
 * listens, works on something or speaks, while a message is read or answered, and during a call, it waits, for as long as the [Urgency]
 * allows. Music goes quieter for it. It is heard where a message would be: in the car while a car display runs, on this device
 * otherwise, in a voice that works offline.
 *
 * What the person does meanwhile comes first. Pressing Talk or having a message read ends the sentence, and it isn't said again:
 * they heard that there was something. After a call it is. Main thread.
 */
internal class Announcer(
    private val turn: VoiceTurn,
    private val voice: MessageVoice,
    /** The phone rings, or a call goes on. */
    private val calls: Flow<Boolean>,
    private val journal: Journal = Journal(),
    /** Milliseconds that never go back. */
    private val now: () -> Long,
) {
    /**
     * Returns once [text] was said, or won't be: [Spoken.SOUND_BUSY] when it would have been too late, so that whoever wanted it said
     * can show it instead. Cancelling it silences it.
     */
    suspend fun say(text: String, urgency: Urgency, sound: TalkSound = TalkSound.NOTICE): Spoken {
        val from = now()
        var end: Spoken? = null
        try {
            return said(text, urgency, sound).also { end = it }
        } finally {
            journal.note(Noted.BY_ITSELF) { mapOf("kind" to "announcement", "text" to text, "status" to (end ?: "cancelled"), "urgency" to urgency, "took_ms" to now() - from) }
        }
    }

    private suspend fun said(text: String, urgency: Urgency, sound: TalkSound): Spoken {
        val until = now() + urgency.patienceMs
        var pause = FIRST_PAUSE_MS
        while (true) {
            when (val end = turn.whenFree(until - now(), calls, Spoken.SOUND_BUSY) { voice.speak(text, sound) }) {
                // A call takes the sound a moment before its notification says what it is.
                null, Spoken.STOPPED -> withTimeoutOrNull(CALL_SHOWS_MS) { calls.first { it } } ?: return Spoken.STOPPED
                // Another app keeps the sound to itself, or the car went away: this device has it next.
                Spoken.SOUND_BUSY, Spoken.CAR_REFUSED -> {
                    if (now() + pause >= until) return end
                    delay(pause)
                    pause = minOf(pause * 2, LONGEST_PAUSE_MS)
                }

                Spoken.DONE, Spoken.NO_VOICE, Spoken.FAILED -> return end
            }
        }
    }

    private companion object {
        const val CALL_SHOWS_MS = 2_000L
        const val FIRST_PAUSE_MS = 3_000L
        const val LONGEST_PAUSE_MS = 60_000L
    }
}
