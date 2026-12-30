// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.json.obj

/**
 * What people ask most often on the road, whole and alone. The phone knows the answer by itself, so it doesn't wait for a model, nor for a
 * network. English, as [LocalCommands] is, whose words come here in lower case and without punctuation.
 */
internal object DrivePhrases {
    private const val ROUTE = "(?:navigation|navigating|the route|the navigation|my route|the directions|directions|guidance|route)"
    private val STILL = "(?: still| now| from here)?"

    /** "How far is it?" can be about something that was just found. */
    private val VAGUE = Regex("how (?:far|long) is it$STILL")

    private val ASKED: List<Pair<Regex, LocalCommands.Step>> = listOf(
        "(?:what's|what is|whats|when is|when's) (?:my |the |our )?next (?:turn|exit)|next turn|where (?:do|should) (?:i|we) turn(?: next)?" to
                LocalCommands.Step("route_status", obj("about" to "next_turn")),
        ("when (?:do|will|are|am|would) (?:i|we) (?:arrive|get there|be there|arriving|getting there)|(?:what's|what is|whats) (?:my|our|the) (?:eta|arrival time)|eta|" +
                "what time (?:do|will) (?:i|we) (?:arrive|get there|be there)") to LocalCommands.Step("route_status", obj("about" to "arrival")),
        ("how (?:far|long) is it$STILL|how (?:far|long) (?:do|have) (?:i|we) (?:still )?(?:have to go|have left|got left|to go)|how much (?:farther|further|longer)(?: is it)?|" +
                "how (?:far|long) (?:is it )?(?:until|till) (?:i|we) (?:arrive|get there|are there)") to LocalCommands.Step("route_status", obj("about" to "distance")),
        "(?:stop|end|cancel|exit|quit) $ROUTE" to LocalCommands.Step("route_change", obj("action" to "end")),
        "where (?:did|have) (?:i|we) park(?:ed)?(?: the car| my car| our car)?|where(?:'s| is) (?:my|the|our) car(?: parked)?" to
                LocalCommands.Step("parked_car", obj("action" to "where")),
        "(?:what|which) places (?:have i|did i|do i have) saved?|(?:show|list)(?: me)? my (?:saved )?places|(?:what are|what're) my saved places" to
                LocalCommands.Step("saved_places", obj()),
    ).map { (words, step) -> Regex(words) to step }

    private val MAP_APP = Regex("use (.+) for (?:my |the )?(?:routes|navigation|directions|navigating)")

    /** [plain] as [LocalCommands] reads it. [chosen]: something was found or chosen that a vague question could be about. */
    fun of(plain: String, chosen: Boolean = false): LocalCommands.Step? =
        if (chosen && VAGUE.matches(plain)) null else ASKED.firstOrNull { it.first.matches(plain) }?.second

    /** Only while the model is out of reach: a name nobody knows may have been misheard, which it can tell. */
    fun mapApp(plain: String): LocalCommands.Step? = MAP_APP.matchEntire(plain)?.let { LocalCommands.Step("map_app", obj("app" to it.groupValues[1])) }
}
