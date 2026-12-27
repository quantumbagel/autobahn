// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

/**
 * Names the turns and replies of a Gemini session whose turns Google detects. Google numbers neither, and promises no order
 * of the transcript against replies and calls. With supplied audio, the independent recognizer must give a complete
 * result that agrees with Google's words. Without it, only Google's explicit finished mark is final. A pause, reply
 * or turnComplete is never sufficient. Google also does not say which words a call is about. A call
 * gets a user turn only if words of that turn came before the reply it is part of, and nothing seen here speaks for another
 * cause. Any other call gets none, also when a fitting transcript follows, and is then not acted on. If a reply without words
 * before it never gets any, later words cannot be told from the missing ones, and calls stay without a turn.
 *
 * Confined to the socket's lock.
 */
internal class GeminiTurns(private val supplied: Boolean = false) {
    private var user = 0
    private var local: String? = null
    private var overReply = false

    /** In supplied mode only microphone audio starts a turn, never a server reply or transcript delta. */
    fun speechStarted(): TalkEvent.InputStarted {
        check(supplied)
        // Only an explicit interruption of an already attributed reply can disambiguate this overlap.
        overReply = replying && !open && !waiting && !prompted && answers == user
        local = null
        return begin()
    }

    fun abandon() {
        local = null
        words.clear()
        open = false
        certain = false
        overReply = false
        // Retain waiting: a late call for the abandoned turn must not acquire the next turn's words.
        answers = null
    }

    fun recognized(id: String, text: String?): TalkEvent.FinalInput? {
        if (!supplied || !open || id != user.toString()) return null
        local = text?.trim()?.takeIf { it.length <= MAX_WORDS }.orEmpty()
        return agreed()
    }

    private fun agreed(): TalkEvent.FinalInput? {
        val final = local ?: return null
        // Two partials can match by accident. Keep accumulating through the start of the provider's reply;
        // neither that reply nor the end of the local audio alone can supply the words.
        if (final.isNotBlank() && (waiting || !sameUtterance(final, words.toString()))) return null
        open = false
        local = null
        return TalkEvent.FinalInput(user.toString(), final)
    }

    /** Google did not yet end the transcription of the newest user turn. */
    private var open = false

    /** No reply began since the newest user turn did. */
    private var waiting = false

    /** The words of the newest turn are its own, and no other turn waits for a reply. */
    private var certain = false

    /** A reply began while the words of an earlier turn were still coming: the next transcript can be what it answered. */
    private var owed = false
    private val words = StringBuilder()

    /** Too much was said to be one request. Such a turn ends without words: cut to size it could look like a whole one. */
    private var endless = false
    private var reply = 0
    private var replying = false

    /** The user turn the current reply answers; null when that is not certain. */
    private var answers: Int? = null

    /** The app sent something that no reply followed yet. */
    private var prompted = false

    /** What the app sent accounts for replies without words before them, until the next user turn. */
    private var excused = false

    /** Google interrupted its turn but did not complete it yet. What still comes is part of the old one. */
    private var cut = false

    /** The app sent something that Gemini may speak about without the person having said anything. */
    fun prompted() {
        prompted = true
    }

    /** A piece of the input transcription, possibly empty. [finished] only if Google itself marked its end. */
    fun heard(text: String, finished: Boolean): List<TalkEvent> = buildList {
        if (supplied && !open) return@buildList
        if (text.isNotEmpty()) {
            if (!open) add(begin())
            if (words.length + text.length > MAX_WORDS) endless = true
            if (endless) words.clear() else words.append(text)
        }
        if (supplied) {
            agreed()?.let { add(it) }
        } else if (finished && open) {
            open = false
            add(TalkEvent.FinalInput(user.toString(), words.toString().trim()))
        }
    }

    fun accept(event: TalkEvent): List<TalkEvent> = buildList {
        when (event) {
            is TalkEvent.Input -> Unit // Does not tell whether it is the end; see heard.

            is TalkEvent.Output -> {
                answer()
                add(event.copy(response = reply.toString()))
            }

            is TalkEvent.Pcm -> {
                answer()
                add(event.copy(response = reply.toString()))
            }

            is TalkEvent.Call -> {
                answer()
                add(event.copy(turn = answers?.toString()))
            }

            TalkEvent.Interrupted -> {
                add(event)
                cut = true
                if (replying) {
                    replying = false
                    if (overReply && waiting && !prompted) certain = true
                    overReply = false
                    // The person spoke over the reply. If the transcription it answered had not ended, nobody can tell those
                    // words from the new ones: they are shown together as a new turn, and no call is made from it. If words
                    // already began a turn during the reply, that is the new one.
                    if (!supplied && !waiting) add(begin(keep = open))
                }
            }

            TalkEvent.TurnComplete -> {
                overReply = false
                replying = false
                cut = false
                add(event)
            }

            else -> add(event)
        }
    }

    private fun begin(keep: Boolean = false): TalkEvent.InputStarted {
        if (!keep) {
            words.clear()
            endless = false
        }
        certain = !keep && !replying && !waiting && !owed
        waiting = !owed
        owed = false
        excused = false
        user++
        open = true
        return TalkEvent.InputStarted(user.toString())
    }

    private fun MutableList<TalkEvent>.answer() {
        if (replying) return
        replying = true
        reply++
        answers = null
        if (cut) return
        if (waiting && certain && !prompted && words.isNotBlank()) answers = user
        if (prompted) excused = true
        // It answers something whose transcript is still to come. That turn is announced, and its words are shown, but they
        // are not taken for what this reply or its calls were about.
        if (!supplied && !waiting && !excused) if (open) owed = true else add(begin())
        waiting = false
        prompted = false
        if (supplied) agreed()?.let { add(it) }
    }

    private companion object {
        const val MAX_WORDS = 16 * 1024
    }
}
