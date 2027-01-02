// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.people.Names
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind

/**
 * What a press in an app would send or whom it would call, read from the app's screen on the phone. The model chose the chat, and may
 * have chosen another one than the person meant, so the question says whose it is and what goes there.
 */
internal class Outgoing private constructor(
    /** What to read back, including the full text of a visibly truncated draft. */
    private val text: String?,
    /** What the app actually showed. A shortened field cannot prove the entire draft. */
    val shown: String?,
    /** Whose page it is, or the entry of a list of calls. */
    private val who: String?,
) {
    /** The person named [who] for this. False also where nobody can tell whose it is. */
    fun knownBy(userText: String): Boolean {
        val said = Names.words(userText).toSet()
        return who != null && Names.words(who).any { it.length > 1 && it !in EVERYWHERE && it in said }
    }

    /** The question. [step] is how the press itself is called. */
    fun words(does: ConsequenceKind, step: String, app: String): String = when {
        does == ConsequenceKind.PLACE_CALL -> if (who == null) "$step I can't see who is called." else "Call $who in $app."
        does == ConsequenceKind.SEND_MESSAGE && text != null && who != null -> "Send \"$text\" to $who in $app."
        does == ConsequenceKind.SEND_MESSAGE && text != null -> "Send \"$text\" in $app. I can't see who gets it."
        who != null -> "$step This is the page of $who." + (text?.let { " It may send \"$it\"." }.orEmpty())
        else -> "$step I can't see who gets it." + (text?.let { " It may send \"$it\"." }.orEmpty())
    }

    companion object {
        /** Null where the press has nothing to send: no text stands in a field, and it is none that says it sends or calls. */
        fun of(screen: AppScreen, node: UiNode?, does: ConsequenceKind, empty: Set<String>, typed: String?): Outgoing? {
            val fields = screen.nodes.filter { UiActionKind.TYPE in it.actions && it.role !in InAppActions.LOOKS_UP && it.id !in empty }
            val field = node?.takeIf { it in fields } ?: fields.singleOrNull()
            val shown = field?.label?.trim()?.takeIf { it.isNotEmpty() }
            // A long text is cut where a screen is read. What was typed is known whole.
            val text = if (shown != null && typed != null && '…' in shown && typed.trim().startsWith(shown.substringBefore('…')) &&
                typed.trim().endsWith(shown.substringAfter('…'))) typed.trim() else shown
            // "Reply" and "Share" without a text only open a place to write.
            if (text == null && does != ConsequenceKind.PLACE_CALL && !InAppActions.sends(node)) return null
            val entry = node?.label?.substringBefore(InAppActions.ROW_PARTS)
                ?.takeIf { does == ConsequenceKind.PLACE_CALL && InAppWords.danger(it) == null }
            return Outgoing(text, shown, entry ?: screen.title)
        }

        /** In the names of many chats, and in what people say anyway. */
        private val EVERYWHERE = setOf(
            "the", "and", "group", "chat", "chats", "message", "messages", "send", "text", "new", "to", "in", "on", "at", "of", "my", "me", "a", "i", "it", "is",
            "der", "die", "das", "und", "gruppe", "le", "la", "les", "et", "groupe", "el", "los", "y", "grupo", "il", "e", "gruppo", "o", "de", "het", "en", "groep",
        )
    }
}
