// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tools.SavedPlaces
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * The simple commands Autobahn understands by itself while the model cannot be reached. English only, whole sentences
 * only, and nothing is guessed: words that do not fit one of the forms are not a command. What comes out are ordinary tool
 * calls, which pass the same resolver, gate and tools as a model's. [exact] is the much smaller part of them that is not
 * worth asking a model that can be reached.
 */
internal object LocalCommands {
    /** One tool call. [names] are the references in it, to tell a name that contains "and" from two commands. */
    class Step(
        val tool: String,
        val args: JsonObject,
        val names: List<Pair<RefKind, String>> = emptyList(),
    )

    sealed interface Plan {
        /** [more]: something else was asked for after these, which only the model can do. */
        class Steps(val steps: List<Step>, val more: Boolean = false) : Plan

        /** Understood, but it cannot be done as it was said. */
        class Say(val text: String) : Plan
    }

    /** What the words can refer to. */
    interface Here {
        val screens: List<String>
        val places: List<SavedPlace>

        fun known(kind: RefKind, name: String): Boolean
    }

    private class Rule(pattern: String, val plan: (List<String>, Here) -> Plan?) {
        val regex = Regex(pattern)
    }

    private const val PUT = "(?:put|place|move|show|open)"
    private const val GO = "(?:go to|navigate to|drive to|drive me to|take me to|bring me to|get me to|head to|directions to|route to|start navigation to)"
    private const val FULL = "(?:in |into |to )?full ?screen(?: mode)?"
    private val SIDES = mapOf("left" to "left", "right" to "right", "top" to "top", "bottom" to "bottom", "above" to "top", "below" to "bottom")

    // Of the sets and the windows on screen, also for [LocalWindows].
    internal const val SETS_GO = "(?:(?:go|switch|take me|change) (?:back )?(?:to )?)?(?:the |my )?(last|next|previous) set"
    internal const val SETS_NEW = "(?:(?:make|open|start|create) )?(?:me )?(?:a )?new set(?: (?:with|for|of) (.+))?"
    internal const val SETS_CLOSE = "close (?:this|the|the current) set"
    internal const val EVEN = "(?:make|turn) (?:them|both|all|everything|(?:both |all |all the |the (?:two )?|these )windows|both windows)(?: of them)? " +
            "(?:even|equal|the same size)|even (?:them |(?:the |both )?windows )?out(?: (?:the |both )?windows)?"

    private fun one(tool: String, vararg args: Pair<String, Any?>, names: List<Pair<RefKind, String>> = emptyList()) =
        Plan.Steps(listOf(Step(tool, obj(*args), names)))

    private fun place(what: String, beside: String, side: String) = one(
        "window_place", "app" to what, "beside" to beside, "side" to side,
        names = listOf(RefKind.CONTENT to what, RefKind.NEIGHBOR to beside),
    )

    /** [action] of the window called [name], or of the one in use. */
    private fun change(action: String, name: String? = null) =
        if (name == null || name in POINTING) one("window_change", "action" to action)
        else one("window_change", "action" to action, "window" to name, names = listOf(RefKind.OPEN to name))

    /** Words for the window in use, or the one put away last. */
    private val POINTING = setOf("it", "this", "that", "this one", "that one", "this window", "that window", "the window", "what was there")

    /** The saved layout called [name], if there is one. */
    private fun switch(name: String, here: Here): Plan? =
        here.screens.firstOrNull { same(it, name) }?.let { one("layout_open", "name" to it) }

    private fun open(what: String, here: Here): Plan {
        val content = one("window_place", "app" to what, names = listOf(RefKind.CONTENT to what))
        return if (here.known(RefKind.CONTENT, what)) content else switch(what, here) ?: content
    }

    private fun media(action: String, app: String?, here: Here): Plan? {
        if (app == null) return one("media_control", "action" to action)
        // "play Stressed Out" is a search, which needs the model.
        if (!here.known(RefKind.APP, app)) return null
        return one("media_control", "app" to app, "action" to action, names = listOf(RefKind.APP to app))
    }

    private fun go(where: String, here: Here): Plan {
        val matches = SavedPlaces.match(where, here.places)
        // In the person's own words: the tool finds the place by them, and so knows who chose it.
        if (matches.size == 1) return one("navigate", "place" to where)
        if (matches.isEmpty()) switch(where, here)?.let { return it }
        return Plan.Say(
            when {
                here.places.isEmpty() -> "I can only go to a saved place now, and none is saved."
                matches.isEmpty() -> "I can only go to a saved place now: ${here.places.take(5).joinToString(", ") { it.name }}."
                else -> "Which one? ${matches.take(5).joinToString(", ") { it.name }}."
            },
        )
    }

    private val RULES = listOf(
        Rule("undo(?: that| it| the last change)?") { _, _ -> one("undo") },
        Rule("(?:exit|leave|end|stop|close|quit) full ?screen(?: mode)?") { _, _ -> change("exit_full_screen") },
        Rule("(?:go |switch |make it |show it )?$FULL") { _, _ -> change("full_screen") },
        Rule("full ?screen (.+)") { (x), _ -> change("full_screen", x) },
        Rule("(?:make |show |put |open |display )?(.+?) $FULL") { (x), _ -> change("full_screen", x) },
        Rule("swap(?: (?:the |both )?(?:two )?(?:windows|sides|apps|panes|them|places))?") { _, _ ->
            one("window_change", "action" to "swap", "window" to "first")
        },
        Rule("swap (.+?) (?:and|with|for) (.+)") { (x, y), _ ->
            one("window_change", "action" to "swap", "window" to x, "with" to y, names = listOf(RefKind.PANE to x, RefKind.PANE to y))
        },
        Rule(SETS_GO) { (which), _ -> one("sets", "action" to "go", "set" to which) },
        Rule(SETS_NEW) { (apps), _ ->
            if (apps.isEmpty()) one("sets", "action" to "new")
            else one("sets", "action" to "new", "apps" to apps, names = listOf(RefKind.CONTENTS to apps))
        },
        Rule(SETS_CLOSE) { _, _ -> one("sets", "action" to "close") },
        Rule(EVEN) { _, _ -> change("even") },
        Rule("put away (.+)|put (.+?) away") { (x, y), _ -> change("put_away", x.ifEmpty { y }) },
        Rule("bring back (.+)|bring (.+?) back") { (x, y), _ -> change("bring_back", x.ifEmpty { y }) },
        Rule("(?:switch to|change to|go to|open|load|show|use) (?:the |my )?(?:layout|screen) (.+)") { (x), here ->
            switch(x, here) ?: one("layout_open", "name" to x)
        },
        Rule("(?:switch to|change to|go to|open|load|show|use) (?:the |my )?(.+?) (?:layout|screen)") { (x), here ->
            switch(x, here) ?: one("layout_open", "name" to x)
        },
        Rule("(?:play|resume|unpause)(?: (?:the |my )?(?:music|song|playback|it))?") { _, here -> media("play", null, here) },
        Rule("(?:pause|(?:pause|stop) (?:the |my )?(?:music|song|playback|playing|it))") { _, here -> media("pause", null, here) },
        Rule("(?:next|skip)(?: (?:the |this )?(?:song|track|one|it))?") { _, here -> media("next", null, here) },
        Rule("previous(?: (?:the )?(?:song|track|one))?") { _, here -> media("previous", null, here) },
        Rule("(?:play|resume|unpause) (?:on |in )?(.+)") { (x), here -> media("play", x, here) },
        Rule("pause (?:on |in )?(.+)") { (x), here -> media("pause", x, here) },
        Rule("(?:next|skip)(?: song| track)? (?:on|in) (.+)") { (x), here -> media("next", x, here) },
        Rule("$PUT (.+?) (?:beside|besides|next to|alongside) (.+)") { (x, y), _ -> place(x, y, "end") },
        Rule("$PUT (.+?) (?:to the |on the )?(left|right) of (.+)") { (x, side, y), _ -> place(x, y, SIDES.getValue(side)) },
        Rule("$PUT (.+?) (above|below) (.+)") { (x, side, y), _ -> place(x, y, SIDES.getValue(side)) },
        Rule("$PUT (.+?) (?:on|at|to|in) (?:the )?(left|right|top|bottom)(?: side| half)?") { (x, side), _ ->
            one("window_place", "app" to x, "side" to SIDES.getValue(side), names = listOf(RefKind.CONTENT to x))
        },
        Rule("close (.+)") { (x), _ -> one("window_close", "window" to x, names = listOf(RefKind.OPEN to x)) },
        Rule("$GO (.+)") { (x), here -> go(x, here) },
        Rule("(?:switch|change) to (.+)") { (x), here -> open(x, here) },
        Rule("(?:open|show|launch|start|add|bring up) (?:me )?(.+)") { (x), here -> open(x, here) },
    )

    private val POLITE = Regex("^(?:(?:ok|okay|hey|please|can you|could you|would you|will you|i want to|i'd like to|now) )+|(?: (?:please|now|for me|thanks|thank you))+$")
    private val NOT_PLAYING = Regex("(?: but)? (?:don't|dont|do not|without) (?:play|playing|start|starting)(?: it| anything| music)?$")
    private val JOINED = Regex(" (?:and then|then|and) ")

    /** Lower case, one space, no punctuation. */
    private fun plain(text: String): String = text.lowercase(Locale.ROOT).replace('\u2019', '\'')
        .replace(Regex("[^\\p{L}\\p{N}':+&-]+"), " ").trim()

    private fun same(a: String, b: String) = plain(a) == plain(b)

    /** [text] as a tool compares it ([dev.quantumbagel.autobahn.assistant.tool.Tool.spoken]): plain, and without what is only polite. */
    internal fun command(text: String): String = plain(text).replace(POLITE, "").trim()

    fun parse(text: String, here: Here): Plan? {
        // "without playing" is kept by the session itself, whoever understood the rest.
        val t = plain(text).replace(NOT_PLAYING, "").replace(POLITE, "").trim()
        if (t.isEmpty() || t.length > 200) return null
        LocalPhrases.any(t)?.let { return Plan.Steps(it) }
        val whole = single(t, here)
        if (whole != null && known(whole, here)) return whole
        val parts = t.split(JOINED).take(MOST_PARTS)
        // One command with a name nobody knows: the resolver says so.
        if (parts.size == 1) return whole
        val steps = parts.map { single(it.replace(POLITE, "").trim(), here) }.takeWhile { it is Plan.Steps && known(it, here) }
        if (steps.isEmpty()) return null
        return Plan.Steps(steps.flatMap { (it as Plan.Steps).steps }, more = steps.size < parts.size)
    }

    private fun known(plan: Plan, here: Here) =
        plan !is Plan.Steps || plan.steps.all { step -> step.names.all { (kind, name) -> here.known(kind, name) } }

    private const val MOST_PARTS = 5

    private fun single(t: String, here: Here): Plan? = (DrivePhrases.of(t) ?: DrivePhrases.mapApp(t))?.let { Plan.Steps(listOf(it)) } ?: RULES.firstNotNullOfOrNull { rule ->
        rule.regex.matchEntire(t)?.let { rule.plan(it.groupValues.drop(1), here) }
    }

    /** What [exact] has to know of the conversation. */
    class Around(
        /** Something was found or chosen, which "play" or "next" could as well be about. */
        val chosen: Boolean,
        /** The request before this one did not run to its end, so what "undo" is about is not clear. */
        val cutShort: Boolean,
        /** Whether the person's own playback keys reach a player that can do this. */
        val player: suspend (action: String) -> Boolean,
        /** Whether exactly one app that plays media has this whole name. */
        val app: (String) -> Boolean,
    )

    private class Transport(val action: String, whole: String, inApp: String? = null) {
        val whole = Regex(whole)
        val inApp = inApp?.let(::Regex)
    }

    // "play NAME" is left out: a name after "play" is more often a song, a station or a podcast than an app.
    private val TRANSPORTS = listOf(
        Transport(
            "play", "play|(?:play|resume|unpause) (?:the )?(?:music|playback)|(?:resume|unpause)(?: (?:the )?song)?",
            "(?:play (?:on|in)|(?:resume|unpause)(?: on| in)?) (.+)",
        ),
        Transport(
            "pause", "pause|(?:pause|stop) (?:the |my )?(?:music|song|playback)|stop playing",
            "pause (?:on |in )?(.+)",
        ),
        Transport("next", "(?:next|skip)(?: (?:the |this )?(?:song|track))?", "(?:next|skip)(?: song| track)? (?:on|in) (.+)"),
        Transport("previous", "previous(?: (?:the )?(?:song|track))?"),
    )
    private val UNDO = Regex("undo(?: that| it| the last change)?")

    /** With a list or a window chosen, these can mean something in it. */
    private val VAGUE = Regex("play(?: .+)?|next|skip|previous")

    /** A question, a list, or a sentence that was going on. */
    private val SCREEN = Regex("(?:switch to|open|show|load|use) (?:my |the )?(?:(?:layout|screen) (.+)|(.+) (?:layout|screen))")

    /** Unlike outage parsing, don't act on a prefix or assume that an app name refers to a layout. */
    fun exactScreen(text: String, screens: List<String>): Step? {
        if (screens.isEmpty() || UNFINISHED.containsMatchIn(text)) return null
        val match = SCREEN.matchEntire(plain(text).replace(POLITE, "").trim()) ?: return null
        val name = match.groupValues[1].ifEmpty { match.groupValues[2] }
        if (JOINED.containsMatchIn(name)) return null
        val saved = screens.singleOrNull { same(it, name) } ?: return null
        return Step("layout_open", obj("name" to saved))
    }

    private val UNFINISHED = Regex("[?:;\u2026\"]|\\.\\.|[,\u2013\u2014-]\\s*$")

    /**
     * The one playback control or undo that [text] is, whole and alone; null for anything else, which is the model's. A
     * sentence with more in it is never partly taken: the model gets all of it, or none.
     */
    suspend fun exact(text: String, around: Around): Step? {
        // Before the question mark, which makes everything else the model's.
        DrivePhrases.of(plain(text).replace(POLITE, "").trim(), around.chosen)?.let { return it }
        if (PLAYS.matches(plain(text).replace(POLITE, "").trim(' ', '?'))) return Step("media_control", obj("action" to "now"))
        if (UNFINISHED.containsMatchIn(text)) return null
        val t = plain(text).replace(POLITE, "").trim()
        if (UNDO.matches(t)) return if (around.cutShort) null else Step("undo", obj())
        LocalPhrases.exact(t)?.let { return it }
        TRANSPORTS.firstOrNull { it.whole.matches(t) }?.let {
            if (around.chosen && VAGUE.matches(t) || !around.player(it.action)) return null
            return Step("media_control", obj("action" to it.action))
        }
        return TRANSPORTS.firstNotNullOfOrNull { form ->
            form.inApp?.matchEntire(t)?.groupValues?.get(1)?.takeIf(around.app)?.let { app ->
                Step("media_control", obj("app" to app, "action" to form.action), listOf(RefKind.APP to app))
            }
        }
    }

    /** Asked, so nothing may start: a model without a way to look once pressed play to find out. */
    private val PLAYS = Regex("what(?:'s| is|s)(?: this| the)? (?:(?:song|music|track) )?(?:that is |that's )?playing(?: right)?(?: now)?|what (?:song|track|music) (?:is this|is playing|is that)(?: right)?(?: now)?")

    const val UNREACHABLE: String = "The assistant can't be reached, so only simple commands work."

    /** After what was done, when more was asked for. */
    const val REST: String = "The rest needs the assistant, which can't be reached."
}
