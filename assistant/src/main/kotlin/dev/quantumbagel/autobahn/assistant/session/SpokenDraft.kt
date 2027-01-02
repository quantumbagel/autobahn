// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

/** What the person said to a question about a message. Matched here like [SpokenAnswer], never by a model. */
internal sealed interface SpokenDraft {
    data class Answer(val approved: Boolean) : SpokenDraft

    /** The message as it reads now. */
    data class Text(val text: String) : SpokenDraft

    /** "Change it", and nothing about how: the next thing they say is. */
    data object Reword : SpokenDraft

    /** They were asked for a new text, and would rather keep the one there is. */
    data object Keep : SpokenDraft

    companion object {
        /** Said before what matters: "no, say I'm late", "yes, but change ten to twelve". */
        private val LEAD = Regex("^(?:(?:no|nope|yes|yeah|okay|ok|but|and|wait|actually|please|um|uh)\\b[\\s,.]*)+", RegexOption.IGNORE_CASE)
        // Only an affirmative or polite lead-in may precede a send command. LEAD also strips "no" and "wait".
        private val SEND = Regex(
            "(?:(?:yes|yeah|okay|ok|please)\\b[\\s,.]+)*(?:send|sende|senden|abschicken|envoie|envoyer|envía|enviar|invia|verstuur)" +
                "(?: (?:it|that|this|es|das|le|la|lo|het))?(?: now)?",
        )
        private val REWORD = Regex("(?:change|edit|reword|rewrite)(?: (?:it|that|this|the (?:text|message)))?")
        private val KEEP = Regex("(?:never ?mind|cancel|stop|leave it|keep it)(?: (?:as it is|like that))?")
        private val WHOLE = Regex(
            "(?:(?:change|make) (?:it|that|this|the (?:text|message)) (?:to|say)|make it|it should say|say|write)(?: that)? (.+)",
            RegexOption.IGNORE_CASE,
        )
        private val PART = Regex("(?:change|replace|swap) (.+)", RegexOption.IGNORE_CASE)
        private val JOINT = Regex(" (?:to|with|for|into) ", RegexOption.IGNORE_CASE)
        private val INSTEAD = Regex("(?:say )?(.+) instead of (.+)", RegexOption.IGNORE_CASE)
        private val WITHOUT = Regex("(?:remove|delete|leave out|take out) (.+)", RegexOption.IGNORE_CASE)
        private val MORE = Regex("(?:add|also say)(?: that)? (.+)", RegexOption.IGNORE_CASE)

        /**
         * Null when it was none of these; the question then stays as it is. [rewording]: they were asked for the new text, so what
         * is no change to [now] is all of it, "no" included.
         */
        fun of(said: String, now: String, rewording: Boolean): SpokenDraft? {
            val words = said.trim()
            val plain = words.lowercase().trimEnd('.', '!', '?', ',')
            val wanted = words.replace(LEAD, "").ifEmpty { words }
            val short = wanted.lowercase().trimEnd('.', '!', '?', ',')
            return when {
                !rewording && SEND.matches(plain) -> Answer(true)
                rewording && KEEP.matches(plain) -> Keep
                REWORD.matches(short) -> Reword
                else -> change(wanted, now)?.let(::Text) ?: when {
                    !rewording -> SpokenAnswer.of(words)?.let(::Answer)
                    // A change of words that aren't there, not a message that says so.
                    words.isEmpty() || PART.matchEntire(wanted)?.let { JOINT.containsMatchIn(it.groupValues[1]) } == true -> null
                    else -> Text(sentence(words))
                }
            }
        }

        private fun change(wanted: String, now: String): String? {
            INSTEAD.matchEntire(wanted)?.destructured?.let { (new, old) -> put(new, old, now)?.let { return it } }
            WHOLE.matchEntire(wanted)?.let { return sentence(it.groupValues[1]) }
            PART.matchEntire(wanted)?.groupValues?.get(1)?.let { rest ->
                // "Change going to the shop to staying in": where the first part ends shows in the message.
                JOINT.findAll(rest).toList().asReversed().forEach { at ->
                    put(rest.substring(at.range.last + 1), rest.substring(0, at.range.first), now)?.let { return it }
                }
            }
            WITHOUT.matchEntire(wanted)?.let { m -> put("", m.groupValues[1], now)?.let { return it } }
            return MORE.matchEntire(wanted)?.let { m ->
                val end = now.trimEnd()
                (if (end.lastOrNull()?.isLetterOrDigit() == true) "$end." else end) + " " + sentence(m.groupValues[1])
            }
        }

        /** [now] with [new] in place of [old], or null if those words aren't in it. */
        private fun put(new: String, old: String, now: String): String? {
            val whole = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(old.trim().trimEnd('.', '!', '?', ',')) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            val at = whole.find(now) ?: return null
            val text = now.replaceRange(at.range, new.trim().trimEnd('.', ',')).replace(Regex(" {2,}"), " ").replace(Regex(" (?=[.,!?])"), "").trim()
            return if (at.range.first == 0) sentence(text) else text
        }

        private fun sentence(text: String): String = text.trim().replaceFirstChar { it.uppercase() }
    }
}
