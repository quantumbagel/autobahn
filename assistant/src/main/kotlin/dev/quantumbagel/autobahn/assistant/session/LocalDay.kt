// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.SpokenTime
import dev.quantumbagel.autobahn.assistant.day.SpokenWhen
import dev.quantumbagel.autobahn.assistant.json.obj
import java.time.DayOfWeek

/**
 * Timers, reminders, alarms, lists and notes in plain English, understood without a model: nobody waits for a service to start a timer, and
 * it works where there is none. Whole sentences only. As in [LocalCommands], what comes out is an ordinary call of a tool.
 *
 * A model that can be reached ([parse]'s `sure`) gets everything that could mean something else: a time that is missing, several things in
 * one breath, a list or a timer nobody knows.
 */
internal object LocalDay {
    private val POLITE = Regex("^(?:(?:ok|okay|hey|please|and|can you|could you|would you|will you|i want you to|now)[, ]+)+|(?:[, ]+(?:please|for me|thanks|thank you))+$", RegexOption.IGNORE_CASE)

    private fun step(tool: String, vararg args: Pair<String, Any?>) = LocalCommands.Step(tool, obj(*args.filter { it.second != null }.toTypedArray()))

    /** Null: not one of these, or with [sure] not certainly. */
    fun parse(text: String, day: Day, sure: Boolean): LocalCommands.Step? {
        if (text.length > MOST) return null
        val said = text.replace('\u2019', '\'').trim().replace(Regex("\\s+"), " ").replace(POLITE, "").trimEnd('.', '!', '?', ' ')
        // How it is compared: small letters, and numbers in digits.
        val t = SpokenTime.plain(said).replace(Regex("\\b(\\d+|an?) more ($UNITS)\\b"), "$1 $2")
        if (t.isEmpty()) return null
        return answer(t, day) ?: timer(t, day, sure) ?: reminder(said, t, day, sure) ?: alarm(said, day, sure) ?: list(said, t, day, sure)
    }

    private fun Regex.of(text: String): List<String>? = matchEntire(text)?.groupValues?.drop(1)

    // ---- what rings or was just told

    private val STOP = Regex("(?:ok |okay )?(?:stop|quiet|silence|enough|got it|shut up|be quiet|stop (?:it|that|ringing)|turn it off|dismiss(?: it)?|(?:stop|end|turn off|dismiss|silence) (?:the |my )?alarm)")
    private val DONE = Regex("(?:it's |that's |i'm |i am |all |mark it (?:as )?|mark that (?:as )?)?(?:done|finished)|i (?:did|have done|already did) (?:it|that)|did it")
    private val LATER = Regex("(?:later|not now|snooze(?: it| that)?|remind me (?:again|later)|(?:a bit|a little) later)(?: (?:for )?(.+))?")

    /** "Stop", while something rings. */
    fun stopRinging(text: String, day: Day): LocalCommands.Step? {
        if (!STOP.matches(SpokenTime.plain(text.replace(POLITE, "")))) return null
        if (day.book.view().timers.any { it.endedAtMs != null }) return step("timer", "action" to "stop")
        return day.book.toldJustNow()?.takeIf { it.rings }?.let { step("reminder", "action" to "done", "reminder" to "reminder-${it.id}") }
    }

    private fun answer(t: String, day: Day): LocalCommands.Step? {
        stopRinging(t, day)?.let { return it }
        val told = day.book.toldJustNow() ?: return null
        if (DONE.matches(t)) return step("reminder", "action" to "done", "reminder" to "reminder-${told.id}")
        val (rest) = LATER.of(t) ?: return null
        val at = if (rest.isEmpty()) emptyArray() else whenArgs(SpokenTime.length(rest)?.let(SpokenWhen::In) ?: SpokenTime.moment(rest, day.now().local)) ?: return null
        return step("reminder", "action" to "later", "reminder" to "reminder-${told.id}", *at)
    }

    // ---- timers

    private const val UNITS = "seconds?|minutes?|hours?"
    private const val L = "(${SpokenTime.LENGTH})"
    private const val SET = "(?:(?:set|start|make|create|give me|run|begin|add|i need) )?(?:me )?"
    private const val FOR = "(?: (?:for|called|named|on) (?:the |my )?(.+))?"
    private val START = listOf(
        // length, name
        Regex("$SET(?:(?:an?|another|new) )?(?:new )?$L timer$FOR"),
        Regex("$SET(?:(?:an?|another|the|my) )?(?:new )?timer (?:for |of )?$L$FOR"),
        Regex("$SET(?:another|a 2nd|a second)(?: 1)? (?:for |of )?$L$FOR"),
    )
    private val START_NAMED = listOf(
        // name, length
        Regex("$SET(?:(?:an?|another|the|my) )?(?:new )?(\\D+?) timer (?:for |of )?$L"),
        Regex("$SET(?:(?:an?|another|the) )?(?:new )?(?:timer|1) (?:for|called|named) (?:the |my )?(\\D+?) (?:for |of )?$L"),
    )
    private const val WHICH = "(?: (?:on|for|to|in|until) (?:the |my )?(.+))?"
    private val LEFT = Regex("(?:how (?:long|much|many minutes)|what's|what is|time)(?: more| time| is| it| there| does| do| have| has| i| got| we)* (?:left|remaining|to go)$WHICH")
    private val TIMERS = Regex("(?:show|read|list|check|what are|how are|how's|how is|what's on)(?: me)?(?: the| my| all)* timers?")
    private val ADD = Regex("(?:(?:add|give (?:it|me)|put) (?:another )?$L(?: more| extra)?|(?:another )?$L more)$WHICH")
    private val LESS = Regex("(?:take|knock) $L off$WHICH")
    private val END = Regex("(?:stop|cancel|end|turn off|dismiss|delete|remove|clear|silence|kill)(?: (?:the|my|that|all|both|of))*(?: (.+?))? (timers?|alarm)")

    /** "Set a timer": what is left of the words before "timer" once the name is out of them. */
    private val ARTICLES = Regex("^(?:(?:the|an?|another|my|new)(?: |$))+")

    /** What was said to stand before or after "timer": null for none, and false where it isn't about a timer at all. */
    private fun name(words: String): String? = words.trim().removeSuffix("timers").removeSuffix("timer").trim().replace(ARTICLES, "").trim().takeIf { it !in setOf("", "it", "that", "all", "each", "1") }

    private fun timer(t: String, day: Day, sure: Boolean): LocalCommands.Step? {
        fun start(length: String, name: String): LocalCommands.Step? {
            // "timer for ten minutes to call Sam" is a reminder, and long names are something else.
            if (name.split(' ').size > 4) return null
            return SpokenTime.length(length)?.let { step("timer", "action" to "start", "seconds" to it / 1000, "name" to name(name)) }
        }
        START_NAMED.firstNotNullOfOrNull { it.of(t) }?.let { (name, length) -> start(length, name)?.let { return it } }
        START.firstNotNullOfOrNull { it.of(t) }?.let { (length, name) -> start(length, name)?.let { return it } }

        val running = day.book.view().timers
        // Nothing runs, so with a model at hand it may be about the route, or the fuel.
        if (running.isEmpty() && sure) return null
        /** The timer that [words] name. */
        fun which(words: String): Pair<Boolean, String?> {
            val name = name(words) ?: return true to null
            val known = running.any { r -> r.name?.let { " ${ListBook.key(name)} " in " ${ListBook.key(it)} " } == true || SpokenTime.length(name) == r.lengthMs }
            return (known || !sure && words.endsWith("timer")) to name
        }
        LEFT.of(t)?.let { (words) -> which(words).let { (ok, name) -> if (ok) return step("timer", "action" to "left", "timer" to name) } }
        if (TIMERS.matches(t)) return step("timer", "action" to "left", "timer" to "all")
        (ADD.of(t)?.let { (a, b, words) -> Triple(a + b, 1, words) } ?: LESS.of(t)?.let { (a, words) -> Triple(a, -1, words) })?.let { (length, sign, words) ->
            val (ok, name) = which(words)
            if (ok) SpokenTime.length(length)?.let { return step("timer", "action" to "add", "seconds" to sign * it / 1000, "timer" to name) }
        }
        END.of(t)?.let { (words, what) ->
            if (what == "alarm") return if (running.any { it.endedAtMs != null }) step("timer", "action" to "stop") else null
            if (what == "timers") return step("timer", "action" to "stop", "timer" to "all")
            which(words).let { (ok, name) -> if (ok) return step("timer", "action" to "stop", "timer" to name) }
        }
        return null
    }

    // ---- reminders

    private val REMIND = Regex("remind (?:me|us) (.+)|(?:(?:set|add|create|make) )?(?:a |an |me a )?(?:new )?reminder (.+)", RegexOption.IGNORE_CASE)
    private val REMINDERS = Regex(
        "(?:(?:what are|what're|what's|show|read|read out|list|tell me|check|do i have)(?: me)?(?: any| all| of| my| the)* reminders?|what reminders (?:do i have|are there))" +
                "(?: do i have| are there)?",
    )
    private val UNREMIND = Regex("(?:cancel|delete|remove|forget|drop) (?:the |my |that )?reminder(?: (?:to|about|for|of) (.+))?", RegexOption.IGNORE_CASE)
    private val JOINS = setOf("to", "about", "that", "of")

    private fun reminder(said: String, t: String, day: Day, sure: Boolean): LocalCommands.Step? {
        if (REMINDERS.matches(t)) return step("reminder", "action" to "list")
        UNREMIND.of(said)?.let { (what) ->
            if (sure && day.book.view().reminders.isEmpty()) return null
            return step("reminder", "action" to "remove", "reminder" to what.ifEmpty { null })
        }
        val rest = REMIND.of(said)?.let { (a, b) -> a + b }?.split(' ') ?: return null
        val now = day.now().local
        fun moment(words: List<String>) = SpokenTime.moment(words.joinToString(" "), now)?.takeUnless { it == SpokenWhen.Past }
        // "at five to call Sam at the office": the time is what stands before the first "to" that leaves one.
        for (i in 1 until rest.lastIndex + 1) if (rest[i].lowercase() in JOINS && i < rest.lastIndex) {
            moment(rest.take(i))?.let { return remind(rest.drop(i + 1), it) }
        }
        val text = if (rest.first().lowercase() in JOINS) rest.drop(1) else return if (sure) null else remind(emptyList(), null)
        // "to call Sam tomorrow at five": the longest end that is a time.
        for (i in 1 until text.size) if (text[i].lowercase().trim(',') in SpokenTime.STARTS) {
            moment(text.drop(i))?.let { return remind(text.take(i), it) }
        }
        return if (sure) null else remind(text, null)
    }

    private fun remind(text: List<String>, at: SpokenWhen?) = step(
        "reminder", "action" to "add", "text" to text.joinToString(" ").trim(' ', ',', ':').replaceFirstChar { it.uppercase() }.ifEmpty { null },
        *(at?.let(::whenArgs) ?: emptyArray()),
    )

    /** For the tools' own arguments. */
    private fun whenArgs(at: SpokenWhen?): Array<Pair<String, Any?>>? = when (at) {
        null, SpokenWhen.Past -> null
        is SpokenWhen.In -> arrayOf("in_seconds" to at.ms / 1000)
        is SpokenWhen.At -> arrayOf("at" to at.at.toString())
        is SpokenWhen.Every -> arrayOf("at" to at.time.toString(), "days" to days(at.days))
        is SpokenWhen.On -> arrayOf("event" to at.event.wire, "every_time" to at.always)
    }

    private fun days(days: List<Int>) = if (days.isEmpty()) "every_day" else days.joinToString(",") { DayOfWeek.of(it).name.take(3).lowercase() }

    // ---- alarms

    private val WAKE = Regex("wake (?:me|us)(?: up)? (.+)|(?:(?:set|make|create) )?(?:an |the |my )?alarm (?:for |to )?(.+)", RegexOption.IGNORE_CASE)
    private val UNWAKE = Regex("(?:cancel|delete|remove|turn off) (?:the |my )?alarm", RegexOption.IGNORE_CASE)

    private fun alarm(said: String, day: Day, sure: Boolean): LocalCommands.Step? {
        if (UNWAKE.matches(said) && day.book.view().reminders.any { it.rings }) return step("reminder", "action" to "remove", "reminder" to "alarm")
        val words = WAKE.of(said)?.let { (a, b) -> a + b } ?: return null
        val now = day.now().local
        // An alarm can be for anything, and the next one that comes is right for it.
        val waking = said.startsWith("wake", ignoreCase = true)
        val at = whenArgs(SpokenTime.moment(words, now, waking) ?: SpokenTime.moment("at $words", now, waking)) ?: if (sure) return null else arrayOf("at" to words)
        return step("reminder", "action" to "add", "alarm" to true, "text" to "Time to get up".takeIf { waking }, *at)
    }

    // ---- lists and notes

    private const val LIST = "(?:the |my |our )?(?:([^,]+?) )?list"
    private const val NOTES = "(?:the |my |all my )?notes"
    private fun ignoring(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
    private val NOTE = ignoring("(?:(?:take|make|add|write|leave)(?: me)? a (?:new )?note|note(?: down)?|write down|jot down|new note)(?: that| to self|:|,)*:? (.+)")
    private val PUT = ignoring("(?:add|put|write) (.+) (?:to|on|onto) $LIST(?: too| as well)?")
    private val READ = ignoring("(?:what's|what is|read|show|tell me|check|open)(?: me)?(?: out)?(?: what's| what is)?(?: on| in)? $LIST")
    private val READ_IT = ignoring("(?:what's|what is|read)(?: me)?(?: on| in| out)? (?:it|there|that list)(?: now)?")
    private val READ_NOTES = ignoring("(?:read|tell me|list|what are|what do i have in)(?: me)?(?: out)? $NOTES|show(?: me)? my notes")
    private val LISTS = ignoring("(?:what|which) lists (?:do i have|are there)|(?:show|read|what are)(?: me)?(?: all)? my lists")
    private val CROSS = listOf(
        ignoring("(?:cross|check|tick|mark) off (.+?)(?: (?:on|from|off) $LIST)?"),
        ignoring("(?:cross|check|tick|mark) (.+?) off(?: (?:of |on )?$LIST)?"),
        ignoring("mark (.+?) (?:as )?done(?: on $LIST)?"),
    )
    private val REMOVE = listOf(ignoring("(?:remove|delete|take) (.+?) (?:from|off|off of) $LIST"), ignoring("take (.+?) off"))
    private val CLEAR = ignoring("(?:clear|empty|wipe|erase)(?: out)? (?:$NOTES|(?:everything (?:from|on|off) )?$LIST)")
    private val DELETE = ignoring("(?:delete|remove|erase|get rid of) (?:$NOTES|$LIST)")
    private val SHARE = ignoring("(?:share|send) (?:$NOTES|$LIST)")
    private val JOINED = Regex(",? and |, ?|;", RegexOption.IGNORE_CASE)

    private fun list(said: String, t: String, day: Day, sure: Boolean): LocalCommands.Step? {
        val book = day.lists
        fun of(action: String, list: String?, items: List<String> = emptyList()) =
            step("list", "action" to action, "list" to list, "items" to items.joinToString("\n").ifEmpty { null })

        // "Make a note for next time: ..." is something to remember, and "add a note to the site visit" is about an event.
        NOTE.of(said)?.takeUnless { (text) -> sure && (text.startsWith("for ", ignoreCase = true) || text.startsWith("to ", ignoreCase = true)) }?.let { (text) -> return of("add", ListBook.NOTES, listOf(text.trim().replaceFirstChar { it.uppercase() })) }
        if (READ_NOTES.matches(said)) return of("read", ListBook.NOTES)
        if (LISTS.matches(said)) return of("read", "all")
        PUT.of(said)?.let { (what, name) ->
            val items = what.split(JOINED).map { it.trim() }.filter { it.isNotEmpty() }
            // "Mac and cheese" is one thing, which a model can tell.
            if (sure && items.size > 1) return null
            return of("add", name.ifEmpty { null }, items)
        }

        /** The list that [name] means, if there is one. */
        fun known(name: String): DayList? = if (name.isEmpty()) book.recent() else book.find(name)
        fun about(action: String, match: List<String>, notes: Boolean): LocalCommands.Step? = when {
            notes -> of(action, ListBook.NOTES)
            sure && known(match.last()) == null -> null
            else -> of(action, match.last().ifEmpty { null })
        }
        READ.of(said)?.let { return about("read", it, notes = false) }
        if (READ_IT.matches(said)) return book.recent(IT_MS)?.let { of("read", it.name) }
        val notes = Regex("\\bnotes$").containsMatchIn(t)
        CLEAR.of(said)?.let { return about("clear", it, notes) }
        SHARE.of(said)?.let { return about("share", it, notes) }

        fun entries(action: String, match: List<String>): LocalCommands.Step? {
            val (what, name) = match + listOf("", "")
            val items = what.split(JOINED).map { it.trim().removePrefix("the ") }.filter { it.isNotEmpty() }
            val on = if (name.isEmpty()) book.view().filter { !it.isNotes } else listOfNotNull(book.find(name))
            // "Take PodCatch off" is about a window, and "check off" can be about anything.
            if ((sure || name.isEmpty()) && items.any { item -> on.none { book.matching(it, item).isNotEmpty() } }) return null
            return of(action, name.ifEmpty { null }, items)
        }
        CROSS.firstNotNullOfOrNull { it.of(said) }?.let { m -> entries("check", m)?.let { return it } }
        REMOVE.firstNotNullOfOrNull { it.of(said) }?.let { m -> entries("remove", m)?.let { return it } }
        DELETE.of(said)?.let { return about(if (notes) "clear" else "delete", it, notes) }
        return null
    }

    private const val MOST = 300

    /** "It" is the list somebody used just now. */
    private const val IT_MS = 5 * 60_000L
}
