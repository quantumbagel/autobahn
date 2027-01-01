// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.CalendarAccess
import dev.quantumbagel.autobahn.assistant.port.CalendarEvent
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.GuestAnswer
import dev.quantumbagel.autobahn.assistant.port.NewEvent
import dev.quantumbagel.autobahn.assistant.port.OwnCalendar
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.undoable
import dev.quantumbagel.autobahn.assistant.web.HtmlPage
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What reading and changing the calendar have in common: whether it may be used, and an event in the person's own time. */
internal sealed class CalendarTool(protected val calendar: CalendarPort) : Tool {
    override val group = ToolGroup.CALENDAR
    override val capability = ToolCapability.CALENDAR
    override val outsideText = OutsideText.EVENT
    override val outsideFields = setOf("title", "place", NOTES, GUESTS)
    override val ownMessages = true

    override fun availability(): Availability =
        if (calendar.access() == CalendarAccess.CLOSED) Availability.Unavailable(NOT_ALLOWED, where = OwnPage.SETUP) else Availability.Available

    override fun told(result: ToolResult): String = result.message

    /** [event] where the person is now. */
    protected inner class On(val event: CalendarEvent, zone: ZoneId) {
        // The days of an all-day event are the same everywhere.
        val from: LocalDateTime = at(event.startMs, if (event.allDay) ZoneOffset.UTC else zone)
        val to: LocalDateTime = at(event.endMs, if (event.allDay) ZoneOffset.UTC else zone).coerceAtLeast(from)
        val firstDay: LocalDate get() = from.toLocalDate()

        /** One that ends at midnight isn't on the next day. */
        val lastDay: LocalDate get() = if (to > from) to.minusNanos(1).toLocalDate() else firstDay
        val name: String get() = event.title?.trim()?.take(LONGEST_NAME)?.ifEmpty { null } ?: "Something without a name"

        fun touches(days: CalendarWords.Days) = firstDay <= days.last && lastDay >= days.first

        /** "3:00 to 4:00 PM", "All day". */
        fun hours(words: CalendarWords): String = if (event.allDay) "All day" else if (from == to) words.time(from) else words.span(from, to)

        /** "today at 3:00 PM", "all day on Friday". */
        fun start(words: CalendarWords, day: Boolean = true): String = when {
            event.allDay -> "all day" + if (day) " ${words.say(firstDay)}" else ""
            day -> "${words.say(firstDay)} at ${words.time(from)}"
            else -> "at ${words.time(from)}"
        }

        /** For a sentence of its own: with the day and both ends. */
        fun whole(words: CalendarWords): String =
            if (event.allDay) "${words.say(firstDay)}, all day" else if (from == to) start(words) else "${words.say(firstDay)} from ${words.span(from, to)}"

        private fun at(ms: Long, zone: ZoneId) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
    }

    /** One look at the calendar: [now] and the words for it stay the same through a call. */
    protected inner class Look(ctx: ToolContext) {
        val zone: ZoneId = calendar.zone
        private val zoned = Instant.ofEpochMilli(ctx.nowMs).atZone(zone)
        val now: LocalDateTime = zoned.toLocalDateTime()
        val words = CalendarWords(zoned, calendar.hour24)

        fun ms(at: LocalDateTime): Long = at.atZone(zone).toInstant().toEpochMilli()

        /** In order, all-day ones first within a day. Null: it couldn't be read. */
        suspend fun between(from: LocalDateTime, to: LocalDateTime): List<On>? =
            // An all-day event lies up to 14 hours beside the person's own day.
            calendar.between(ms(from) - DAY_MS, ms(to) + DAY_MS)?.map { On(it, zone) }
                ?.filter { it.to > from && it.from < to || it.from in from..to && it.from == it.to && it.from < to }
                ?.sortedWith(compareBy<On> { it.firstDay }.thenBy { !it.event.allDay }.thenBy { it.from }.thenBy { it.event.id })

        suspend fun on(days: CalendarWords.Days): List<On>? =
            between(days.first.atStartOfDay(), days.last.plusDays(1).atStartOfDay())?.filter { it.touches(days) }

        /** What comes within a year and has all of [text]'s words in its title or place, or else one of them. One of each that repeats. */
        suspend fun called(text: String, days: CalendarWords.Days? = null): List<On>? {
            val all = (if (days != null) on(days) else between(now, now.plusDays(YEAR)))?.distinctBy { it.event.id } ?: return null
            val wanted = plain(text).split(' ').filter { it.isNotEmpty() }
            fun has(e: On) = " ${plain("${e.event.title.orEmpty()} ${e.event.place.orEmpty()}")} ".let { t -> wanted.count { t.contains(" $it") } }
            return all.filter { has(it) == wanted.size }.ifEmpty { all.filter { e -> wanted.any { it.length > 3 } && has(e) > 0 } }
        }

        fun item(e: On) = ResultItem(
            id = "$ITEM${e.event.id}:${e.event.startMs}", kind = KIND,
            fields = buildMap<String, JsonElement> {
                put("title", JsonPrimitive(e.name))
                e.event.place?.let { put("place", JsonPrimitive(it.take(LONGEST_PLACE))) }
                put("place_is", JsonPrimitive(
                    when (val p = EventPlace.of(e.event.place)) {
                        EventPlace.None -> "not_given"
                        EventPlace.Online -> "online"
                        is EventPlace.There -> if (p.address) "address" else "name"
                    },
                ))
                put("when", JsonPrimitive(e.whole(words)))
                put("starts", JsonPrimitive(e.from.toString()))
                put("ends", JsonPrimitive(e.to.toString()))
                if (e.event.allDay) put("all_day", JsonPrimitive(true))
                if (e.event.repeats) put("repeats", JsonPrimitive(true))
            },
        )

        fun card(title: String, events: List<On>, severalDays: Boolean, note: String? = null) = Card(
            title,
            Card.Rows(
                events.map { e ->
                    val time = if (severalDays) "${words.say(e.firstDay).removePrefix("on ").replaceFirstChar { it.uppercase() }}, ${e.hours(words).replaceFirstChar { it.lowercase() }}" else e.hours(words)
                    val place = when (val p = EventPlace.of(e.event.place)) {
                        EventPlace.None -> null
                        EventPlace.Online -> "Online"
                        is EventPlace.There -> p.text
                    }
                    Row(e.name, listOfNotNull(time, place).joinToString(" \u00b7 "), "$ITEM${e.event.id}:${e.event.startMs}", done = !e.event.allDay && e.to <= now && e.from < now)
                },
            ),
            note = note, about = "calendar",
        )

        /** ", at 12 Main Street", as far as it is worth hearing. */
        fun at(e: On): String = when (val p = EventPlace.of(e.event.place)) {
            EventPlace.None -> ""
            EventPlace.Online -> ", online"
            is EventPlace.There -> if (p.text.length > MOST_SAID) "" else ", at ${p.text}"
        }
    }

    /** Null once the calendar may be used. On the phone, where Android can ask, it does. */
    protected suspend fun closed(ctx: ToolContext): ToolResult? {
        val open = when (calendar.access()) {
            CalendarAccess.OPEN -> true
            CalendarAccess.CAN_ASK -> ctx.whileAsked { calendar.ask() }
            CalendarAccess.CLOSED -> false
        }
        return if (open) null else ctx.result(this, ResultStatus.UNAVAILABLE, NOT_ALLOWED)
    }

    protected fun ToolContext.unread() = result(this@CalendarTool, ResultStatus.ERROR, "Your calendar couldn't be read just now. Try again.")

    companion object {
        const val KIND: String = "event"
        const val NOT_ALLOWED: String =
            "Autobahn may not use your calendar yet. You can allow it later on your phone, in Settings, Setup."
        internal const val ITEM = "event:"
        internal const val NOTES = "notes"
        internal const val GUESTS = "guests"
        internal const val YEAR = 365L
        internal const val DAY_MS = 86_400_000L
        private const val LONGEST_NAME = 100
        private const val LONGEST_PLACE = 200
        private const val MOST_SAID = 60

        private val LINK = Regex("(?is)<a\\s[^>]*?href=[\"']([^\"']*)[\"'][^>]*>(.*?)</a>")
        private val LINE = Regex("(?i)<br\\s*/?>|</(?:p|div|li|tr|h[1-6])>")

        /** Only what is markup for certain: plain notes have addresses in such brackets, too. */
        private val TAG = Regex("(?i)</?(?:a|b|br|p|i|u|s|em|strong|span|div|ul|ol|li|h[1-6]|table|tbody|tr|td|th|font|pre|img|hr|html-blob)(?:\\s[^>]*)?/?>")

        /** Notes as somebody reads them. Google's calendar keeps them as HTML, others as plain text. */
        internal fun notes(raw: String?): String {
            val text = raw.orEmpty().replace("\r\n", "\n")
            if (!TAG.containsMatchIn(text)) return text.trim()
            val linked = LINK.replace(text) { m -> m.groupValues.let { (_, to, words) -> if (to in words) words else "$words $to" } }
            return HtmlPage.entities(linked.replace(LINE, "\n").replace(TAG, "")).lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
        }

        internal fun plain(text: String): String = ReferenceResolver.normalize(text).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

/** What comes next, a day, one event by its name, or whether a time is free. */
internal class CalendarReadTool(calendar: CalendarPort) : CalendarTool(calendar) {
    override val name = "calendar_read"
    override val sayings = Sayings(Topic.CALENDAR, "What’s next today?", "Am I free at three?", "Who’s coming to my next meeting?")
    override val plain = PlainWords("I looked in the calendar.", "looking in the calendar")
    override val description =
        "The person's calendar: what comes next, a day's events, one event by its name, or whether they are free at a time. Say only the next one or two events, the rest is on the screen."
    override val params = listOf(
        Param(
            "day", ParamType.STRING,
            "today, tomorrow, a weekday such as friday, weekend, week (the next 7 days), or a date such as 2027-01-04. Without it: what comes next.",
            required = false,
        ),
        Param("at", ParamType.STRING, "To ask if they are free: from when, as 15:00.", required = false),
        Param("until", ParamType.STRING, "With at: until when. Default: an hour.", required = false),
        Param("about", ParamType.STRING, "To find one event: words of its title or place, such as dentist.", required = false),
        Param("details", ParamType.BOOLEAN, "true if they ask who is invited, or for something its notes say, such as a link or a dial-in code.", required = false),
    )
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("place_is", "when", "starts", "ends", "all_day", "repeats", "free", "from", "to", "events", HIDDEN)

    override suspend fun suggestion(): Suggestion = Suggestion("What’s next today?")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        closed(ctx)?.let { return it }
        val look = Look(ctx)
        val days = args.string("day")?.let {
            look.words.days(it) ?: return ctx.result(this, ResultStatus.REJECTED, "Which day do you mean?")
        }
        val at = args.string("at")
        val found = when {
            at != null -> free(args, ctx, look, days, CalendarWords.clock(at) ?: return ctx.result(this, ResultStatus.REJECTED, "At what time?"))
            args.string("about") != null -> about(args.string("about")!!, ctx, look, days)
            days != null -> on(days, ctx, look)
            else -> next(ctx, look)
        }
        return when {
            found == null -> ctx.unread()
            found.items.isEmpty() && !calendar.any() -> ctx.result(this, ResultStatus.UNAVAILABLE, "There is no calendar on this phone to look in.")
            args.bool("details") != true || found.items.isEmpty() -> found
            // Of what comes next they mean the next one.
            else -> detailed(found, if (at == null && days == null && args.string("about") == null) 1 else found.items.size)
        }
    }

    /** [found] with the notes and guests of its first [count] events. */
    private suspend fun detailed(found: ToolResult, count: Int): ToolResult {
        val items = found.items.mapIndexed { i, item ->
            val details = if (i < count) calendar.details(item.id.removePrefix(ITEM).substringBefore(':').toLong()) else null
            if (details == null) item else item.copy(
                fields = item.fields + buildMap {
                    val notes = notes(details.notes)
                    val most = MOST_NOTES / count
                    put(NOTES, JsonPrimitive(if (notes.length <= most) notes else notes.take(most).substringBeforeLast(' ') + "\u2026"))
                    val guests = details.guests?.groupBy({ it.answer.name.lowercase() }, { JsonPrimitive(it.name) })
                    if (guests == null) put(HIDDEN, JsonPrimitive(true)) else put(GUESTS, JsonObject(guests.mapValues { JsonArray(it.value) }))
                },
            )
        }
        val read = items.filter { NOTES in it.fields }
        if (read.isEmpty()) return found.copy(message = "${found.message} Its notes and guests couldn't be read just now.")
        val one = read.singleOrNull() ?: return found.copy(items = items)
        val lines = listOf(one.text("when").replaceFirstChar { it.uppercase() }, one.text("place"), invited(one), one.text(NOTES))
        return found.copy(items = items, card = Card(one.text("title"), Card.Text(lines.filter { it.isNotEmpty() }.joinToString("\n")), about = "calendar"))
    }

    private fun ResultItem.text(field: String) = (fields[field] as? JsonPrimitive)?.content.orEmpty()

    /** "Invited: Anna and Ben (accepted), Mia (no answer)." */
    private fun invited(item: ResultItem): String {
        if (HIDDEN in item.fields) return "The calendar doesn't tell who is invited."
        val guests = (item.fields[GUESTS] as? JsonObject).orEmpty()
        if (guests.isEmpty()) return "Nobody else is invited."
        return "Invited: " + GuestAnswer.entries.map { it.name.lowercase() }.filter { it in guests }.joinToString(", ") { answer ->
            "${ReferenceResolver.said((guests.getValue(answer) as JsonArray).map { (it as JsonPrimitive).content })} (${answer.replace('_', ' ')})"
        } + "."
    }

    /** Notes and guests, where they were asked for, are only in the fields: the model reads them there. */
    override fun told(result: ToolResult): String = result.message + result.items.filter { NOTES in it.fields }.take(2).joinToString("") { item ->
        val notes = item.text(NOTES)
        " ${invited(item)} " + when {
            notes.isEmpty() -> "It has no notes."
            notes.length <= MOST_READ -> "The notes say: $notes"
            else -> "The notes say: ${notes.take(MOST_READ).substringBeforeLast(' ')}\u2026 The rest is on the screen."
        }
    }

    private suspend fun next(ctx: ToolContext, look: Look): ToolResult? {
        // Somebody who is late for a meeting still means that one.
        val coming = look.between(look.now, look.now.plusDays(7))?.filter { it.event.allDay || it.from >= look.now.minusMinutes(LATE) } ?: return null
        val events = coming.filter { !it.event.allDay }.ifEmpty { coming }
        if (events.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "Nothing is in your calendar for the next 7 days.")
        val first = events.first()
        val second = events.getOrNull(1)
        val said = (if (first.from < look.now && !first.event.allDay) "Now is " else "Next is ") + "${first.name}, ${first.start(look.words)}${look.at(first)}." +
                second?.let { " Then ${it.name}, ${it.start(look.words, day = it.firstDay != first.firstDay || it.event.allDay)}." }.orEmpty()
        return found(ctx, look, events.take(MOST), said, look.card("Coming up", events.take(MOST), severalDays = true))
    }

    private suspend fun on(days: CalendarWords.Days, ctx: ToolContext, look: Look): ToolResult? {
        val events = look.on(days) ?: return null
        val several = days.first != days.last
        if (events.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "Nothing is in your calendar ${days.name}.")
        // Of today only what is still to come is worth hearing.
        val left = events.filter { it.event.allDay || it.to > look.now || days.last < look.words.today }
        val today = left.size < events.size
        val told = left.sortedBy { it.event.allDay }.take(2).map { e -> "${e.name} ${e.start(look.words, day = several)}" }
        val count = if (left.size == 1) "1 event" else "${left.size} events"
        val said = when {
            left.isEmpty() -> "Nothing more is in your calendar ${days.name}."
            told.size == 1 -> "$count${if (today) " left" else ""} ${days.name}: ${told[0]}${look.at(left[0])}."
            else -> "$count${if (today) " left" else ""} ${days.name}. First ${told[0]}, then ${told[1]}."
        }
        val title = days.name.removePrefix("on ").removePrefix("in the ").replaceFirstChar { it.uppercase() }
        return found(ctx, look, events.take(MOST), said, look.card(title, events.take(MOST), several))
    }

    private suspend fun about(text: String, ctx: ToolContext, look: Look, days: CalendarWords.Days?): ToolResult? {
        val events = look.called(text, days) ?: return null
        if (events.isEmpty()) {
            val where = days?.name ?: "in the next 12 months"
            return ctx.result(this, ResultStatus.EMPTY, "I can't find \"$text\" in your calendar $where.", outsideWords = true)
        }
        val said = events.take(2).joinToString(" ") { e -> "${e.name} is ${e.whole(look.words)}${look.at(e)}." }
        return found(ctx, look, events.take(MOST), said, look.card("In your calendar", events.take(MOST), severalDays = true))
    }

    private suspend fun free(args: ToolArgs, ctx: ToolContext, look: Look, days: CalendarWords.Days?, at: LocalTime): ToolResult? {
        val from = (days?.first ?: look.words.today).atTime(at).let { if (days == null && it.isBefore(look.now)) it.plusDays(1) else it }
        val to = CalendarWords.clock(args.string("until"))?.let { from.toLocalDate().atTime(it) }?.let { if (it > from) it else it.plusDays(1) } ?: from.plusHours(1)
        val that = CalendarWords.Days(from.toLocalDate(), from.toLocalDate(), "")
        val events = look.on(that) ?: return null
        val taken = events.filter { !it.event.allDay && !it.event.free && it.from < to && it.to > from }
        val allDay = events.filter { it.event.allDay }
        val after = events.firstOrNull { !it.event.allDay && !it.event.free && it.from >= to }
        val said = buildString {
            if (taken.isEmpty()) append("Nothing is in your calendar ${look.words.say(from.toLocalDate())} from ${look.words.span(from, to)}.")
            else append("No. ${taken.first().name} is ${taken.first().whole(look.words)}.")
            taken.getOrNull(1)?.let { append(" ${it.name} is ${it.start(look.words, day = false)}.") }
            if (taken.isEmpty()) after?.let { append(" Next is ${it.name} ${it.start(look.words, day = false)}.") }
            allDay.firstOrNull()?.let { append(" ${it.name} is all day.") }
        }
        val facts = mapOf("free" to JsonPrimitive(taken.isEmpty()), "from" to JsonPrimitive(from.toString()), "to" to JsonPrimitive(to.toString()))
        val shown = events.take(MOST)
        // An empty day is an answer here, not a search that found nothing.
        return if (shown.isEmpty()) ctx.result(this, ResultStatus.OK, said, facts = facts)
        else found(ctx, look, shown, said, look.card(look.words.say(from.toLocalDate()).removePrefix("on ").replaceFirstChar { it.uppercase() }, shown, false), facts)
    }

    private fun found(
        ctx: ToolContext, look: Look, events: List<On>, said: String, card: Card, facts: Map<String, JsonElement> = emptyMap(),
    ) = ctx.result(
        this, ResultStatus.OK, said, items = events.map(look::item), facts = facts, selectable = true, outsideWords = true, card = card,
    )

    private companion object {
        const val MOST = 20

        /** Characters, as much as of a web page, shared by the events of one answer. */
        const val MOST_NOTES = 6_000

        /** About twenty seconds of speech. */
        const val MOST_READ = 300

        /** Somebody else set it up, and the calendar doesn't show whom they invited. */
        const val HIDDEN = "guests_hidden"

        /** Minutes. */
        const val LATE = 15L
    }
}

/**
 * Adds, moves or deletes one event. It looks the event up first, so the question names exactly what will happen, and asks by itself.
 * What it says was done is read back from the calendar.
 */
internal class CalendarChangeTool(calendar: CalendarPort) : CalendarTool(calendar), TakesBack {
    override val name = "calendar_change"
    override val sayings = Sayings(Topic.CALENDAR, "Add lunch with Sam on Friday at noon", "Remind me at five to call Sam")
    override val plain = PlainWords("The calendar was changed.", "changing the calendar") { r ->
        when ((r.facts["action"] as? JsonPrimitive)?.content.takeIf { r.status == ResultStatus.OK }) {
            ADD -> "The event is in the calendar."
            MOVE -> "The event was moved."
            CANCEL -> "The event was deleted."
            NOTE -> "The event has the note."
            else -> null
        }
    }
    override val description =
        "Add an event to the person's calendar, move or cancel one, or write a note into one, only when they ask for it. Autobahn asks them to confirm."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(ADD, MOVE, CANCEL, NOTE)),
        Param(
            "event", ParamType.STRING, "For move, cancel and note: an event that was found or just added, or words of its title.",
            required = false, ref = RefKind.ITEM, orName = true,
        ),
        Param("title", ParamType.STRING, "For add: what it is, in the person's words.", required = false),
        Param("day", ParamType.STRING, "The new day: today, tomorrow, a weekday such as friday, or a date such as 2027-01-04.", required = false),
        Param("start", ParamType.STRING, "The new start, as 12:00. Without it an added event is all day, and a moved one keeps its time.", required = false),
        Param("end", ParamType.STRING, "The new end, as 13:00. Default: an hour, or as long as it was.", required = false),
        Param("place", ParamType.STRING, "For add: where, if they said so.", required = false),
        Param("notes", ParamType.STRING, "For note, and for add if they gave some: the text, in their words.", required = false),
        Param("remind", ParamType.BOOLEAN, "For add: true if they ask to be reminded of something at a time. The calendar alerts them at start.", required = false),
        Param("calendar", ParamType.STRING, "Only after they were asked which calendar: what they answered, such as 'the second one'.", required = false),
    )
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("action", "event", "place_is", "when", "starts", "ends", "all_day", "repeats")

    /** The calendars of the open question which one to use. */
    private var offered: List<OwnCalendar> = emptyList()

    override fun assess(args: ToolArgs, ctx: ToolContext) =
        Assessment(noConsequenceBecause = "It asks by itself, once it has looked up what this is about.")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        closed(ctx)?.let { return it }
        val look = Look(ctx)
        return if (args.string("action") == ADD) add(args, ctx, look) else change(args, ctx, look)
    }

    /** The request in which something was last changed. */
    private var changedIn: Long? = null

    /**
     * While a stranger's text is in the conversation it may be what the model obeys. Then a change counts as the person's own only if they
     * [asked] for that kind of one, and for one event, not for a second in the same request.
     */
    private fun unsaid(ctx: ToolContext, asked: Boolean) = ctx.read.isNotEmpty() && (!asked || ctx.chosenIn != null && ctx.chosenIn == changedIn)

    // ------------------------------------------------------------------ adding

    private suspend fun add(args: ToolArgs, ctx: ToolContext, look: Look): ToolResult {
        val title = args.string("title")?.take(200) ?: return no(ctx, "What should it be called?")
        val day = args.string("day")?.let { look.words.day(it) ?: return no(ctx, "On which day?") }
        val start = args.string("start")?.let { CalendarWords.clock(it) ?: return no(ctx, "At what time?") }
        if (day == null && start == null) return no(ctx, "When should it be?")
        val remind = args.bool("remind") == true
        if (remind && start == null) return no(ctx, "At what time?")
        val from = when {
            start == null -> day!!.atStartOfDay()
            day != null -> day.atTime(start)
            // "At noon", said in the evening, is tomorrow's.
            else -> look.words.today.atTime(start).let { if (it.isBefore(look.now)) it.plusDays(1) else it }
        }
        val to = if (start == null) from.plusDays(1) else end(args, from) ?: if (remind) from else from.plusHours(1)
        val calendars = calendar.calendars()
        if (calendars.isEmpty()) return ctx.result(this, ResultStatus.UNAVAILABLE, "There is no calendar on this phone that can be written.")
        val into = into(args, calendars) ?: return which(ctx, calendars)
        val place = args.string("place")?.take(200)
        val notes = args.string("notes")
        val new = NewEvent(into.id, title, ms(look, from, start == null), ms(look, to, start == null), start == null, place, notes, remind)
        val event = On(CalendarEvent(0, title, place, new.startMs, new.endMs, new.allDay), look.zone)

        val beside = if (new.allDay || remind) null else look.between(from, to)?.firstOrNull { !it.event.allDay && !it.event.free }
        val words = "Add \"$title\" to your calendar${if (calendars.size > 1) " ${into.name}" else ""}, ${event.whole(look.words)}${place?.let { ", at $it" }.orEmpty()}${notes?.let { ", with the note \"$it\"" }.orEmpty()}${if (remind) ", with an alert" else ""}." +
                beside?.let { " ${it.name} is at that time too." }.orEmpty()
        val unsaid = unsaid(ctx, CalendarIntent.asksToAdd(ctx.userText) && ctx.said(title) && (notes == null || ctx.said(notes)))
        ask(ctx, Consequence(ConsequenceKind.ADD_EVENT, words, always = unsaid))?.let { return it }
        val id = calendar.add(new) ?: return ctx.result(this, ResultStatus.ERROR, "The calendar didn't take it. Nothing was added.")
        val seen = calendar.between(new.startMs - 1, new.endMs + 1)?.firstOrNull { it.id == id && it.startMs == new.startMs }
        offered = emptyList()
        if (args.string("calendar") != null) calendar.choose(into.id)
        return if (seen?.title == title && (notes == null || noted(id, notes))) when {
            remind && calendar.details(id)?.alerts != true -> unsure(ctx, ADD, "It's in your calendar, but I can't see an alert there. Look at it when you can.")
            else -> done(ctx, look, ADD, On(seen, look.zone), "Added", alert = remind)
        } else unsure(ctx, ADD, "I added it, but it doesn't show in your calendar as I wrote it. Look there when you can.")
    }

    /** The calendar has [text] in the notes of [event]. */
    private suspend fun noted(event: Long, text: String) = calendar.details(event)?.notes.orEmpty().contains(text)

    /** Where to add to. Null: several would do, and the person hasn't said. */
    private suspend fun into(args: ToolArgs, all: List<OwnCalendar>): OwnCalendar? {
        args.string("calendar")?.let { said ->
            val open = offered.filter { o -> all.any { it.id == o.id } }.ifEmpty { all }
            ReferenceResolver.nth(said, open)?.let { return it }
            return open.filter { plain(it.name) == plain(said) || plain(it.account) == plain(said) }.ifEmpty {
                open.filter { plain("${it.name} ${it.account}").contains(plain(said)) }
            }.singleOrNull()
        }
        val main = all.filter { it.main }
        return all.singleOrNull() ?: calendar.chosen()?.let { id -> all.firstOrNull { it.id == id } } ?: main.singleOrNull()
    }

    private fun which(ctx: ToolContext, all: List<OwnCalendar>): ToolResult {
        offered = all.filter { it.main }.ifEmpty { all }.take(MOST_OFFERED)
        return ctx.result(
            this, ResultStatus.NEEDS_CLARIFICATION, "Which calendar? I'll use it from now on.",
            clarification = offered.mapIndexed { i, c -> Candidate("the ${ORDINALS[i]} one", c.name, c.account.takeIf { it != c.name }) },
        )
    }

    // ------------------------------------------------------------------ moving and deleting

    private suspend fun change(args: ToolArgs, ctx: ToolContext, look: Look): ToolResult {
        val cancel = args.string("action") == CANCEL
        val found = args.item("event")?.item?.let { item ->
            if (item.kind != KIND) return no(ctx, "That isn't an event in your calendar.")
            fresh(look, item.id) ?: return no(ctx, "That event isn't in your calendar like that any more. Nothing was changed.")
        } ?: run {
            val text = args.string("event") ?: return no(ctx, "Which event do you mean?")
            val events = look.called(text) ?: return ctx.unread()
            val exact = events.filter { plain(it.name) == plain(text) }
            when {
                events.isEmpty() -> return ctx.result(this, ResultStatus.REJECTED, "I can't find \"$text\" in your calendar. Nothing was changed.", outsideWords = true)
                events.size == 1 -> events.single()
                exact.size == 1 -> exact.single()
                else -> return several(ctx, look, events.take(MOST_OFFERED))
            }
        }
        val event = found.event
        if (!event.own) return ctx.result(this, ResultStatus.UNSUPPORTED, "Somebody else set that event up, so I can't change it. You can answer it in your calendar app.")
        val others = (if (event.repeats) " Only this one time, the others stay." else "") + if (event.guests) " Others are invited and may be told." else ""
        val always = event.guests || unsaid(ctx, if (cancel) CalendarIntent.asksToCancel(ctx.userText) else CalendarIntent.asksToMove(ctx.userText))
        val was = "\"${found.name}\", ${found.whole(look.words)}"
        if (cancel) {
            ask(ctx, Consequence(ConsequenceKind.DELETE_EVENT, "Delete $was, from your calendar.$others", always = always))?.let { return it }
            if (changedMeanwhile(look, event)) return no(ctx, MEANWHILE)
            if (!calendar.remove(event)) return ctx.result(this, ResultStatus.ERROR, "The calendar didn't take that. Nothing was deleted.")
            if (fresh(look, event) != null) return unsure(ctx, CANCEL, "It's still in your calendar. Delete it there when you can.")
            return ctx.result(
                this, ResultStatus.OK, "Deleted ${found.name}, ${found.start(look.words)}.", facts = mapOf("action" to JsonPrimitive(CANCEL)), outsideWords = true,
            )
        }
        if (args.string("action") == NOTE) {
            val text = args.string("notes") ?: return no(ctx, "What should the note say?")
            // The button for a yes says "Add", as this does.
            ask(ctx, Consequence(ConsequenceKind.ADD_EVENT, "Add the note \"$text\" to $was.$others", always = event.guests || unsaid(ctx, ctx.said(text))))?.let { return it }
            if (changedMeanwhile(look, event)) return no(ctx, MEANWHILE)
            if (!calendar.note(event, text)) return ctx.result(this, ResultStatus.ERROR, "The calendar didn't take that. No note was added.")
            // One time of a repeating event gets an id of its own.
            val seen = calendar.between(event.startMs - 1, event.endMs + 1)?.firstOrNull { it.startMs == event.startMs && it.title == event.title && noted(it.id, text) }
            return if (seen != null) done(ctx, look, NOTE, On(seen, look.zone), "Added the note to") else unsure(ctx, NOTE, "Your calendar doesn't show the note. Look there when you can.")
        }
        val (from, to) = moved(args, look, found) ?: return no(ctx, "Move it to when?")
        val allDay = event.allDay && args.string("start") == null
        val target = On(event.copy(startMs = ms(look, from, allDay), endMs = ms(look, to, allDay), allDay = allDay), look.zone)
        if (target.event == event) return ctx.result(this, ResultStatus.EMPTY, "It's already at that time.")
        ask(ctx, Consequence(ConsequenceKind.MOVE_EVENT, "Move $was, to ${target.whole(look.words).removePrefix("on ")}.$others", always = always))?.let { return it }
        if (changedMeanwhile(look, event)) return no(ctx, MEANWHILE)
        if (!calendar.move(event, target.event.startMs, target.event.endMs, allDay)) {
            return ctx.result(this, ResultStatus.ERROR, "The calendar didn't take that. Nothing was moved.")
        }
        // One time of a repeating event gets an id of its own.
        val seen = calendar.between(target.event.startMs - 1, target.event.endMs + 1)?.firstOrNull {
            it.startMs == target.event.startMs && it.endMs == target.event.endMs && it.title == event.title && it.allDay == allDay
        }
        return if (seen != null) done(ctx, look, MOVE, On(seen, look.zone), "Moved")
        else unsure(ctx, MOVE, "Your calendar doesn't show it at the new time. Look there when you can.")
    }

    /** The new start and end: what isn't given stays. Null when nothing is given, or it can't be read. */
    private fun moved(args: ToolArgs, look: Look, e: On): Pair<LocalDateTime, LocalDateTime>? {
        val day = args.string("day")?.let { look.words.day(it) ?: return null }
        val start = args.string("start")?.let { CalendarWords.clock(it) ?: return null }
        if (day == null && start == null && args.string("end") == null) return null
        val from = (day ?: e.firstDay).atTime(start ?: e.from.toLocalTime())
        val long = if (e.event.allDay && start != null) 60 else ChronoUnit.MINUTES.between(e.from, e.to)
        return from to (end(args, from) ?: from.plusMinutes(long))
    }

    private fun end(args: ToolArgs, from: LocalDateTime): LocalDateTime? =
        CalendarWords.clock(args.string("end"))?.let { from.toLocalDate().atTime(it) }?.let { if (it > from) it else it.plusDays(1) }

    private fun several(ctx: ToolContext, look: Look, events: List<On>): ToolResult {
        val items = events.map(look::item)
        return ctx.result(
            this, ResultStatus.NEEDS_CLARIFICATION, "Which one?", items = items, selectable = true,
            clarification = events.mapIndexed { i, e -> Candidate(items[i].id, e.name, e.whole(look.words)) },
        )
    }

    private suspend fun fresh(look: Look, event: CalendarEvent): On? =
        calendar.between(event.startMs - 1, maxOf(event.endMs, event.startMs + 1) + 1)?.firstOrNull { it.id == event.id && it.startMs == event.startMs }?.let { On(it, look.zone) }

    /** The event an item stands for, as it is now. */
    private suspend fun fresh(look: Look, item: String): On? {
        val (id, start) = item.removePrefix(ITEM).split(':').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return null
        return fresh(look, CalendarEvent(id, null, null, start, start))
    }

    /** The person can have changed it in the calendar while the question waited. */
    private suspend fun changedMeanwhile(look: Look, event: CalendarEvent) = fresh(look, event)?.event != event

    // ------------------------------------------------------------------ saying so

    /** Null after a yes. */
    private suspend fun ask(ctx: ToolContext, consequence: Consequence): ToolResult? = when {
        !ctx.confirm(consequence) -> ctx.result(this, ResultStatus.DECLINED, "Not confirmed. Your calendar stays as it is.")
        !ctx.isCurrent() -> ctx.result(this, ResultStatus.CANCELLED, "Cancelled. Your calendar stays as it is.")
        else -> null.also { changedIn = ctx.chosenIn }
    }

    private fun done(ctx: ToolContext, look: Look, action: String, e: On, did: String, alert: Boolean = false): ToolResult {
        val item = look.item(e)
        return ctx.result(
            this, ResultStatus.OK, "$did ${e.name}${if (alert) " to your calendar" else ""}${if (action == MOVE) " to " + e.whole(look.words).removePrefix("on ") else ", ${e.whole(look.words)}"}${if (alert) ", with an alert" else ""}.",
            items = listOf(item), selectable = true, select = item.id,
            facts = mapOf("action" to JsonPrimitive(action), "event" to JsonPrimitive(item.id)),
            outsideWords = true, card = look.card("In your calendar", listOf(e), severalDays = true),
        ).copy(undo = item.id.takeIf { action == ADD }).undoable()
    }

    private fun unsure(ctx: ToolContext, action: String, words: String) = ctx.result(
        this, ResultStatus.PARTIAL, words, verified = false, unverifiedReason = "The calendar doesn't show the change.",
        facts = mapOf("action" to JsonPrimitive(action)),
    )

    private fun no(ctx: ToolContext, words: String) = ctx.result(this, ResultStatus.REJECTED, words)

    private fun ms(look: Look, at: LocalDateTime, allDay: Boolean): Long =
        if (allDay) at.toInstant(ZoneOffset.UTC).toEpochMilli() else look.ms(at)

    /** [token]: the item of an event that was added. */
    override suspend fun takeBack(token: String): TakenBack {
        val (id, start) = token.removePrefix(ITEM).split(':').map { it.toLong() }
        suspend fun there() = calendar.between(start - 1, start + DAY_MS)?.firstOrNull { it.id == id && it.startMs == start }
        // Moved, or shared with somebody since: that is no longer what was added.
        val event = there()?.takeIf { it.own && !it.guests } ?: return TakenBack(false, "Your calendar stays as it is now.")
        return if (calendar.remove(event) && there() == null) TakenBack(true, "The event is off your calendar again.")
        else TakenBack(false, "The event is still in your calendar.")
    }

    companion object {
        const val ADD: String = "add"
        const val MOVE: String = "move"
        const val CANCEL: String = "cancel"
        const val NOTE: String = "note"
        private const val MOST_OFFERED = 5
        private val ORDINALS = listOf("first", "second", "third", "fourth", "fifth")
        private const val MEANWHILE = "That event has changed in the meantime, so I left it alone. Ask again to change it."
    }
}
