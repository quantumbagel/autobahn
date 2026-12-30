// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

/**
 * What an event says about where it is. Anybody can send an invitation, so its place is a stranger's text: it is only ever looked for
 * on a map, and only where the person asks to go there.
 */
internal sealed interface EventPlace {
    /** Nothing is said. */
    data object None : EventPlace

    /** A link, a video call or a telephone: nowhere to go. */
    data object Online : EventPlace

    /** [address]: it is plainly one. Everything else ("Room 4", "Luigi's") may be a place that no map knows, or another of that name. */
    data class There(val text: String, val address: Boolean) : EventPlace

    companion object {
        private const val LONGEST = 200
        private const val MOST_WORDS = 16

        private val LINK = Regex("(?i)\\b(?:[a-z][a-z0-9+.-]*://|www\\.)\\S+|\\b[\\w-]+(?:\\.[\\w-]+)*\\.(?:us|com|net|org|io|me|live|app)/\\S*")
        private val CALL = Regex(
            "(?i)\\b(zoom|google meet|meet\\.google|microsoft teams|ms teams|teams meeting|webex|skype|facetime|whereby|jitsi|gotomeeting|" +
                    "video ?(call|chat|conference|anruf|konferenz)|videollamada|videochiamata|visio(conférence)?|online|virtual|virtuell|en ligne|en línea|" +
                    "remote|dial[- ]?in|(phone|conference|conf) call|telefonisch|by phone)\\b",
        )
        private val PHONE = Regex("[+\\d][\\d ()./-]{6,}(?:(?:,+|x|ext\\.?|#)\\s*\\d+#?)?")

        /** With a number, one of these makes an address: streets in the languages the rest of the assistant's words are in. */
        private val STREET = Regex(
            "(?iu)(?<!\\p{L})(street|st|avenue|ave|road|rd|boulevard|blvd|drive|dr|lane|ln|way|parkway|pkwy|highway|hwy|court|ct|place|pl|square|" +
                    "sq|circle|cir|terrace|trail|plaza|pike|loop|" +
                    "\\p{L}*(stra(ß|ss)e|str|weg|platz|allee|gasse|damm|ufer|straat|laan|plein|gracht|kade)|rue|chemin|quai|impasse|allée|cours|" +
                    "calle|avenida|avda|paseo|carrera|via|viale|piazza|corso|vicolo|rua|travessa|praça|estrada)\\.?(?!\\p{L})",
        )
        private val NUMBER = Regex("(?<![\\p{L}\\d])\\d{1,5}\\p{L}?(?![\\p{L}\\d])")
        private val POSTCODE = Regex("(?<!\\d)\\d{5}(-\\d{4})?(?!\\d)")

        /** Text that says more than where: a sentence, or something in brackets. */
        private val MORE = Regex("[()\\[\\]{}<>\"!?;:=*]")

        fun of(raw: String?): EventPlace {
            val said = raw?.filter { !it.isISOControl() || it.isWhitespace() }?.replace(BIDI, "")?.replace(SPACES, " ")?.trim().orEmpty()
            if (said.isEmpty()) return None
            // "12 Main Street, https://..." is a place with a link beside it.
            val text = said.replace(LINK, " ").replace(SPACES, " ").trim(' ', ',', ';', '|', '-', '/').take(LONGEST).trim()
            if (text.isEmpty() || PHONE.matches(text)) return Online
            val address = NUMBER.containsMatchIn(text) && (STREET.containsMatchIn(text) || ',' in text && POSTCODE.containsMatchIn(text)) &&
                    !MORE.containsMatchIn(text) && text.count { it == ' ' } < MOST_WORDS
            return if (!address && CALL.containsMatchIn(text)) Online else There(text, address)
        }

        private val SPACES = Regex("\\s+")
        private val BIDI = Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]")
    }
}
