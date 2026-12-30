// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.json.obj

/**
 * Whole English sentences about the phone, Autobahn itself and the calendar, for [LocalCommands]. [exact] are those that mean one thing
 * and aren't worth asking a model about. [answers] read something, which a model says better while it can be reached.
 */
internal object LocalPhrases {
    private class Phrase(pattern: String, val steps: (List<String>) -> List<LocalCommands.Step>?) {
        val regex = Regex(pattern)
    }

    private fun phrase(pattern: String, tool: String, args: (List<String>) -> Array<Pair<String, Any?>>?) =
        Phrase(pattern) { said -> args(said.filter { it.isNotEmpty() })?.let { listOf(LocalCommands.Step(tool, obj(*it))) } }

    private fun phone(pattern: String, what: String, to: (List<String>) -> String?) =
        phrase(pattern, "phone_control") { said -> to(said)?.let { arrayOf("what" to what, "to" to it) } }

    private const val SOUND = "(?:it|that|the (?:volume|music|sound))"
    private const val A_BIT = "(?:make it |a bit |a little |a lot |much )*"
    private const val LIGHT = "(?:the |my )?(?:flashlight|flash light|torch)"
    private const val DND = "do not disturb(?: mode)?"
    private const val DAY = "(today|tonight|tomorrow|(?:on )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|this week|this weekend)"
    private const val MEETING = "(?:meeting|appointment|event)"

    private val EXACT = listOf(
        phone("${A_BIT}louder|turn $SOUND up|turn up(?: the (?:volume|music|sound))?|volume up", "volume") { "up" },
        phone("${A_BIT}(?:quieter|softer)|turn $SOUND down|turn down(?: the (?:volume|music|sound))?|volume down", "volume") { "down" },
        phone("mute(?: (?:it|the (?:sound|music|volume|phone)))?", "volume") { "mute" },
        phone("unmute(?: (?:it|the (?:sound|music|volume|phone)))?", "volume") { "unmute" },
        phone("(?:(?:set|turn|put) )?(?:the )?volume (?:to |at )?(\\d{1,3}|half)(?: percent)?", "volume") { it.first() },
        phone("turn (on|off) $LIGHT|turn $LIGHT (on|off)|$LIGHT (on|off)", "flashlight") { it.first() },
        phone("turn (on|off) $DND|turn $DND (on|off)|$DND(?: (on|off))?", "do_not_disturb") { it.firstOrNull() ?: "on" },
        phrase("(?:(?:turn on|switch to|use|change to|go to) )?(?:the )?(dark|night|light|day) (?:mode|theme)", "autobahn") {
            arrayOf("action" to "set", "setting" to "theme", "value" to it.first())
        },
        // Closing a window or leaving full screen says what of.
        phrase("exit|(?:exit|close|quit|leave) autobahn|(?:exit|close|turn off) the car (?:display|screen)", "autobahn") { arrayOf("action" to "exit") },
    )

    private val ANSWERS = listOf(
        Phrase("(?:$NAVIGATE) (?:my |the )?next $MEETING") {
            listOf(LocalCommands.Step("calendar_read", obj()), LocalCommands.Step("navigate", obj("destination" to "the first one")))
        },
        phrase("(?:what's|what is|when's|when is) (?:(?:my |the )?next(?: $MEETING)?|next (?:on|in) my calendar|coming up)", "calendar_read") { arrayOf() },
        phrase(
            "(?:what's|what is) (?:on|in) my calendar(?: (?:for )?$DAY)?|what do i have(?: (?:planned|going on))?(?: (?:for )?$DAY)|" +
                    "do i have (?:anything|something|any (?:meetings|appointments|events))(?: (?:planned|on))? $DAY",
            "calendar_read",
        ) { arrayOf("day" to day(it.firstOrNull())) },
        Phrase("am i free(?: $DAY)?(?: at)? (\\S+(?: (?:am|pm|a m|p m|o'clock))?)(?: $DAY)?") { said ->
            val at = clock(said[1])
            val day = said[0].ifEmpty { said[2] }
            at?.let { listOf(LocalCommands.Step("calendar_read", if (day.isEmpty()) obj("at" to it) else obj("at" to it, "day" to day(day)))) }
        },
        phrase(
            "am i connected(?: to (?:the|my) car)?|is (?:the|my) car connected|why did (?:the|my) car (?:display )?disconnect|why did it disconnect|" +
                    "is (?:the|my) phone (?:too )?(?:warm|hot)|is it too (?:warm|hot)",
            "autobahn",
        ) { arrayOf("action" to "status") },
    )

    /** [text] is in lower case and without punctuation. */
    fun exact(text: String): LocalCommands.Step? = find(EXACT, text)?.singleOrNull()

    fun any(text: String): List<LocalCommands.Step>? = find(EXACT, text) ?: find(ANSWERS, text)

    private fun find(phrases: List<Phrase>, text: String) = phrases.firstNotNullOfOrNull { p -> p.regex.matchEntire(text)?.let { p.steps(it.groupValues.drop(1)) } }

    private fun day(said: String?): String = when (val d = said?.removePrefix("on ").orEmpty()) {
        "" -> "today"
        "this week" -> "week"
        "this weekend" -> "weekend"
        else -> d
    }

    private val NUMBERS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")

    /** "three", "3 pm", "15:30". An hour alone is the one people are awake for: from eight to noon, then the afternoon. */
    private fun clock(said: String): String? {
        val t = said.replace(" o'clock", "").replace(" m", "m").trim()
        if (t == "noon") return "12:00"
        val (number, half) = Regex("(.+?) ?(am|pm)?").matchEntire(t)?.destructured ?: return null
        val spelled = NUMBERS.indexOf(number) + 1
        val hour = if (spelled > 0) spelled else number.substringBefore(':').toIntOrNull() ?: return null
        val minute = if (':' in number) number.substringAfter(':').toIntOrNull() ?: return null else 0
        val day = when {
            half == "am" -> hour % 12
            half == "pm" -> hour % 12 + 12
            hour in 1..7 -> hour + 12
            else -> hour
        }
        return if (day in 0..23 && minute in 0..59) "%02d:%02d".format(java.util.Locale.ROOT, day, minute) else null
    }
}

private const val NAVIGATE = "take me to|drive me to|drive to|navigate to|go to|bring me to|get me to|directions to|route to"
