// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

// What the person's own words ask for, decided in code, never by the model. Every check here is narrow on purpose: words
// it does not know mean "not asked", which costs one question, never an action nobody wanted. English first, with the
// plain forms of German, French, Spanish, Italian, Portuguese and Dutch.

private fun plain(text: String): String = text.replace('\u2019', '\'')

private fun words(vararg alternatives: String): Regex =
    Regex("(?<![\\p{L}\\p{N}])(${alternatives.joinToString("|")})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

/** Whether the person's own words ask to start playback, or ask that nothing plays. */
object PlayIntent {
    private val VERB = words(
        "play", "resume", "unpause", "listen to",
        "spiele?", "abspielen", "joue[rz]?", "écoute[rz]?", "reproduce", "reproducir", "pon(me)?", "toca(r)?",
        "riproduci", "metti", "speel", "afspelen",
    )

    /** "put on some jazz", "put the album on": a play request only when nothing in the sentence is about the layout. */
    private val PUT_ON = Regex("\\bput\\s+(\\w+\\s+){0,3}?on\\b", RegexOption.IGNORE_CASE)
    private val LAYOUT = Regex(
        "\\b(left|right|top|bottom|beside|next to|side|tile|pane|panel|screen|half|corner|layout|dashboard|rail|trip|clock)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATED = Regex(
        "\\b(without|don't|dont|do not|not|never|no)\\b\\W+(\\w+\\W+){0,3}?(play|playing|playback|resume)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NEGATED_ELSEWHERE = words(
        "ohne ([\\p{L}]+ ){0,3}?(ab)?(zu)?spielen", "ohne ([\\p{L}]+ ){0,3}?abzuspielen", "nicht (ab)?spielen",
        "spiele? ([\\p{L}]+ ){0,3}?nicht( ab)?",
        "sans ([\\p{L}']+ ){0,3}?(jouer|lire|lancer|écouter)", "ne ([\\p{L}]+ ){0,2}?(joue|lance|lis)[rz]? pas",
        "sin ([\\p{L}]+ ){0,2}?reproducir(l[oa]s?)?", "no ([\\p{L}]+ ){0,2}?(reproduzcas|pongas|toques)",
        "senza ([\\p{L}]+ ){0,2}?riprodur(re|l[oaie])", "non ([\\p{L}]+ ){0,2}?riprodur(re|l[oaie])",
        "sem ([\\p{L}]+ ){0,2}?(tocar|reproduzir)", "não ([\\p{L}]+ ){0,2}?(toque|reproduza)",
        "zonder ([\\p{L}]+ ){0,3}?(af te spelen|afspelen)", "niet afspelen", "speel ([\\p{L}]+ ){0,3}?niet( af)?",
    )

    fun asked(text: String): Boolean {
        val t = plain(text)
        if (forbidden(t)) return false
        return VERB.containsMatchIn(t) || (PUT_ON.containsMatchIn(t) && !LAYOUT.containsMatchIn(t))
    }

    /** "but don't play it", "without playing anything": nothing may start to play in this turn. */
    fun forbidden(text: String): Boolean =
        plain(text).let { NEGATED.containsMatchIn(it) || NEGATED_ELSEWHERE.containsMatchIn(it) }
}

/** Whether the person's own words ask to be taken somewhere, or for a route. */
object NavigationIntent {
    private val ASKED = words(
        "navigate", "(take|drive|bring|guide|get) (me|us)", "directions?", "route", "start (the )?navigation",
        "(go|drive|head) to", "how do (i|we) get to",
        "navigiere?", "(bring|fahr)e? (mich|uns)", "fahre? (zu|nach|zum|zur)", "wegbeschreibung",
        "emmène(-| )(moi|nous)", "itinéraire", "navigue", "conduis(-| )(moi|nous)",
        "ll[eé]v[ae](me|nos)", "navega(r)?", "ruta", "cómo llego",
        "portami", "portaci", "naviga", "percorso", "indicazioni",
        "me lev[ea]", "lev[ea](-| )me", "rota", "como chego",
        "breng (me|mij|ons)", "navigeer", "rij naar",
    )
    private val NEGATED = words(
        "(don't|dont|do not|without|not|never|stop|cancel) ([\\p{L}']+ ){0,3}?(navigat(e|ing|ion)|driving|directions|route|take|go)",
        "nicht navigieren", "ohne (navigation|route)", "sans (itinéraire|navigation)", "sin (navegar|ruta)",
        "senza (navigare|percorso)", "sem (navegar|rota)", "zonder (navigatie|route)",
    )

    fun asked(text: String): Boolean =
        plain(text).let { ASKED.containsMatchIn(it) && !NEGATED.containsMatchIn(it) }
}
