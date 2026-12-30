// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.people.Names

/**
 * What the person's own words ask for about messages and calls, as [PlayIntent] does for music: narrow on purpose. A word it doesn't know
 * costs one question. English first, with the plain forms of German, French, Spanish, Italian, Portuguese and Dutch.
 */
internal object PeopleWords {
    val PRONOUNS = setOf("he", "she", "they", "him", "her", "them", "it", "that", "this", "me", "us", "you")

    private fun words(vararg alternatives: String) =
        Regex("(?<![\\p{L}\\p{N}])(${alternatives.joinToString("|")})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    // "Read my messages" asks for something else.
    private val READ = words(
        "as read", "mark ([\\p{L}']+ ){1,4}read", "als gelesen", "comme lue?s?", "como leíd[oa]s?", "come lett[oaie]", "como lid[oa]s?", "als gelezen",
    )
    private val MUTE = words(
        "mut(e|ed|ing)", "silen(ce|t)", "quiet", "stumm(schalten)?", "ruhe", "leise", "muet(te)?", "silencios?", "silenci(e|er|a|ar)", "muto", "silenzi(a|o)",
        "silêncio", "dempen", "stil",
    )

    /** They asked to mark something as read or to mute it. */
    fun handles(action: String?, text: String): Boolean = (if (action == "mute") MUTE else READ).containsMatchIn(text)

    private val STEPS = mapOf(
        "answer" to words(
            "answer", "pick (it )?up", "take (it|the call|this)", "accept", "geh ran", "rangehen", "annehmen", "nimm (den anruf )?an", "décroche[rz]?", "réponds?",
            "contesta(r)?", "coge(r)?", "rispondi", "atend[ea](r)?", "neem op", "opnemen",
        ),
        "decline" to words(
            "decline", "reject", "ignore", "don't answer", "not now", "ablehnen", "lehne? (den anruf |es )?ab", "weise? (den anruf |es )?ab", "refuse[rz]?", "rechaza(r)?",
            "rifiuta", "recusa(r)?", "rejeita(r)?", "weiger(en)?",
        ),
        "hang_up" to words(
            "hang (it )?up", "end (the |this )?call", "end it", "auflegen", "leg(e)? auf", "beende[n]?( den anruf)?", "raccroche[rz]?", "cuelga(r)?", "riaggancia",
            "riattacca", "deslig(a|ar|ue)", "ophangen", "hang op",
        ),
    )

    /** They asked for just this with a call. */
    fun asks(step: String?, text: String): Boolean = STEPS[step]?.containsMatchIn(text.replace('\u2019', '\'')) == true

    private val MISSED = words(
        "missed", "call(ed)? (me )?back", "who (just )?called", "verpasst(e|en)?", "zurückrufen", "ruf(e)? .{0,20}zurück", "manqué(e|s|es)?", "rappelle[rz]?", "perdid[oa]s?",
        "devuelve(r)?", "pers[ea]", "richiama", "gemist(e)?", "terugbellen",
    )

    /** They mean a call they missed. */
    fun missed(text: String): Boolean = MISSED.containsMatchIn(text)

    private val TO = words("(?:reply|respond|write|text|answer|send (?:it|that|this)) to ([\\p{L}'-]+)", "(?:tell|text|answer|message) ([\\p{L}'-]+)")

    /** They named somebody to write to who isn't [who]. */
    fun namesAnother(text: String, who: String): Boolean = TO.findAll(text.replace('\u2019', '\'')).any { m ->
        val name = m.groupValues.drop(2).firstOrNull { it.isNotEmpty() }?.lowercase() ?: return@any false
        name !in PRONOUNS && name !in NOBODY && Names.fit(name, who) == null
    }

    /** What stands after those verbs and is no name. */
    private val NOBODY = setOf("the", "my", "a", "an", "yes", "no", "back", "everyone", "with", "and", "please", "message", "messages")
}
