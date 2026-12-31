// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.day.ClockAnswer
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayEvent
import dev.quantumbagel.autobahn.assistant.day.DayRefusal
import dev.quantumbagel.autobahn.assistant.day.DayTimer
import dev.quantumbagel.autobahn.assistant.day.DayWords
import dev.quantumbagel.autobahn.assistant.day.Deadline
import dev.quantumbagel.autobahn.assistant.day.Due
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.Reminder
import dev.quantumbagel.autobahn.assistant.day.SpokenTime
import dev.quantumbagel.autobahn.assistant.day.SpokenWhen
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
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
import java.io.IOException
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What the tools for timers, reminders, alarms and lists have in common: they change only what is Autobahn's own, and can take it back. */
abstract class DayTool(protected val day: Day) : Tool, TakesBack {
    override val sensitivity = Sensitivity.CHANGE
    override val ownMessages = true
    override val outsideText = OutsideText.OWN_WORDS
    override val repeatable = true

    /** Each result says what was done, in a word: [DID]. A look at things changes nothing. */
    override fun changed(result: ToolResult): Boolean = (result.facts[DID] as? JsonPrimitive)?.content.let { it != null && it != LOOKED }

    /** Nothing changed and why, where the owner refuses or the disk does. */
    protected inline fun trying(ctx: ToolContext, block: () -> ToolResult): ToolResult = try {
        block()
    } catch (e: DayRefusal) {
        ctx.result(this, ResultStatus.REJECTED, e.message)
    } catch (e: IOException) {
        ctx.result(this, ResultStatus.UNAVAILABLE, "That couldn't be saved, so nothing changed. Your phone's storage may be full.")
    }

    protected fun did(what: String, vararg more: Pair<String, JsonElement>): Map<String, JsonElement> = mapOf(DID to JsonPrimitive(what)) + more

    /**
     * After a stranger's text was read, what the model asks to remove must be what the person asked to remove. It can be undone, but
     * they may not be looking.
     */
    protected fun unasked(ctx: ToolContext): Boolean = ctx.chosenIn != null && ctx.read.isNotEmpty() && !RemovalIntent.asked(ctx.userText)

    protected fun notAsked(ctx: ToolContext) = ctx.result(this, ResultStatus.REJECTED, "Nothing was removed. I only do that when you ask for it.")

    /** [text] is the person's own: they said it, or nothing by anybody else was there that it could be from. */
    protected fun ToolContext.own(text: String): Boolean = chosenIn == null || read.isEmpty() || said(text)

    /** What [words] point at in what was listed or asked about last: "the second one", "that one". */
    protected fun ToolContext.pointed(words: String, kind: String): ResultItem? =
        ((ReferenceResolver(selection, null, null, null).resolve(RefKind.ITEM, words) as? Resolution.Ok)?.value as? Resolved.Item)?.item?.takeIf { it.kind == kind }

    protected fun from(said: Boolean): OutsideText? = if (said) null else OutsideText.OTHER

    /** A moment the model or a command names: a date and time, a time of day for the next one that comes, or plain words. */
    protected fun moment(text: String, waking: Boolean = false): LocalDateTime? {
        val now = day.now()
        val t = text.trim()
        runCatching { LocalDateTime.parse(t.replace(' ', 'T')) }.getOrNull()?.let { return it }
        runCatching { OffsetDateTime.parse(t) }.getOrNull()?.let { return now.local(it.toInstant().toEpochMilli()) }
        time(t)?.let { time -> return now.local.with(time).withNano(0).let { if (it.isAfter(now.local)) it else it.plusDays(1) } }
        return (SpokenTime.moment(t, now.local, waking) as? SpokenWhen.At)?.at
    }

    protected fun time(text: String): LocalTime? = runCatching { LocalTime.parse(text.trim().padStart(5, '0')) }.getOrNull()

    /** Null: not the name of any days. */
    protected fun weekdays(text: String): List<Int>? = when (val t = text.trim().lowercase().replace('_', ' ')) {
        "every day", "daily", "" -> emptyList()
        "weekdays" -> (1..5).toList()
        "weekends" -> listOf(6, 7)
        else -> t.split(',', ' ').filter { it.isNotBlank() && it != "and" }.map { d ->
            java.time.DayOfWeek.entries.firstOrNull { d.length >= 3 && it.name.lowercase().startsWith(d) }?.value ?: return null
        }.distinct().sorted()
    }

    protected fun withTrouble(message: String): String = listOfNotNull(message, day.device.trouble()).joinToString(" ")

    companion object {
        const val DID: String = "did"
        const val LOOKED: String = "looked"
    }
}

private const val TIMER = "timer"
private const val TIMER_ID = "timer-"

/** What the timers' card is about ([Card.about]). */
const val TIMERS: String = "timers"

/** The timers as they are now. Always all of them, so that no older card goes on counting down what was stopped. */
fun Day.timersCard(): Card {
    val now = now()
    val all = book.view().timers.sortedBy { it.ends.wall(now) }
    fun stop(which: String, label: String) = CardAction(label, TIMER, obj("action" to "stop", "timer" to which))
    return Card(
        if (all.size > 1) "Timers" else "Timer",
        Card.Facts(
            all.map { t -> Fact("Time's up", t.label.replaceFirstChar { it.uppercase() }, endsAtMs = t.ends.wall(now)) }
                .ifEmpty { listOf(Fact("Stopped")) },
        ),
        action = when (all.size) {
            0 -> null
            1 -> stop(TIMER_ID + all.single().id, "Stop")
            else -> stop("all", "Stop all")
        },
        about = TIMERS,
    )
}

private const val REMINDER = "reminder"
private const val REMINDER_ID = "reminder-"

/** What the reminders' card is about ([Card.about]). */
const val REMINDERS: String = "reminders"

private fun Day.remindersInOrder(): List<Reminder> =
    now().let { n -> book.view().reminders.sortedBy { it.nextAt(n) ?: if (it.toldAtMs != null) 0 else Long.MAX_VALUE } }

/** When it comes, or that it was told and waits for a "done". */
private fun Day.stateOf(r: Reminder): String = when {
    r.again != null -> "again ${at(r.again.wall(now()))}"
    r.once && r.toldAtMs != null -> "told ${at(r.toldAtMs)}"
    else -> whenOf(r)
}

/** All reminders as they are now, for the same reason as [timersCard]. [first]: the id of the one it is about, which stands before the others. */
fun Day.remindersCard(first: String? = null): Card = Card(
    "Reminders",
    Card.Rows(
        remindersInOrder().sortedBy { REMINDER_ID + it.id != first }.map { r ->
            val id = REMINDER_ID + r.id
            Row(r.text, stateOf(r).replaceFirstChar { it.uppercase() }, id, action = CardAction("Done", REMINDER, obj("action" to if (r.once) "remove" else "done", "reminder" to id)))
        }.ifEmpty { listOf(Row("No reminders")) },
    ),
    about = REMINDERS,
)

/** Timers of Autobahn's own: they ring with the app closed, count down on their card and can be asked about. */
class TimerTool(day: Day) : DayTool(day) {
    private val book: DayBook = day.book
    override val name = TIMER
    override val group = ToolGroup.TIME
    override val sayings = Sayings(Topic.TIME, "Set a timer for ten minutes")
    override val plain = PlainWords("The timer is taken care of.", "the timer") { r ->
        when ((r.facts[DID] as? JsonPrimitive)?.content.takeIf { r.status == ResultStatus.OK }) {
            "started" -> "A timer was started."
            "extended" -> "The timer's time was changed."
            "stopped" -> "The timer was stopped."
            LOOKED -> "What is left was said."
            else -> null
        }
    }
    override val description = "Timers for a length of time. Several can run at once, each with a name if the person gives one. " +
            "\"left\" tells how long each still has."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf("start", "add", "stop", "left")),
        Param("seconds", ParamType.INTEGER, "For start: how long. For add: how much more, or less if negative.", required = false),
        Param("name", ParamType.STRING, "For start: what it is for, such as pasta.", required = false),
        Param("timer", ParamType.STRING, "For add, stop and left: its id or name, all, or the person's words such as 'the second one'. Leave it out if there is only one.", required = false),
    )
    override val capability = ToolCapability("timers")
    override val ownFields = setOf(DID, "id", "seconds_left", "ends_at", "ringing")
    override val outsideFields = setOf("name")

    override suspend fun suggestion(): Suggestion =
        if (book.view().timers.any { it.endedAtMs == null }) Suggestion("How long is left on the timer?", now = true) else Suggestion("Set a timer for ten minutes")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = trying(ctx) {
        val seconds = args.long("seconds")
        when (args.string("action")) {
            "start" -> {
                if (seconds == null) return ctx.result(this, ResultStatus.REJECTED, "Say how long the timer should run.")
                val name = args.string("name")
                val (t, undo) = book.startTimer(Math.multiplyExact(seconds.coerceIn(0, DAY_S), 1000L), name, name == null || ctx.own(name))
                day.device.waits()
                val label = if (t.name == null) "Timer" else t.label.replaceFirstChar { it.uppercase() }
                shown(ctx, withTrouble("$label set for ${DayWords.length(t.lengthMs)}."), listOf(t), "started", undo)
            }

            "add" -> {
                if (seconds == null || seconds == 0L) return ctx.result(this, ResultStatus.REJECTED, "Say how much time to add.")
                val t = one(args, ctx).let { (t, other) -> t ?: return other!! }
                val (now, undo) = book.extend(t.id, seconds.coerceIn(-DAY_S, DAY_S) * 1000)
                shown(ctx, "${left(now)} left now${on(now)}.".replaceFirstChar { it.uppercase() }, listOf(now), "extended", undo)
            }

            "stop" -> {
                val all = book.view().timers
                val which = if (args.string("timer")?.let(ListBook::key) in ALL) all else one(args, ctx).let { (t, other) -> listOf(t ?: return other!!) }
                if (unasked(ctx)) return notAsked(ctx)
                val undo = book.stopTimers(which.map { it.id }.toSet()) ?: return ctx.result(this, ResultStatus.EMPTY, "No timer is running.")
                val words = if (which.size == 1) "The ${which.single().label} is stopped." else "All ${which.size} timers are stopped."
                shown(ctx, words, which, "stopped", undo.takeIf { which.any { it.endedAtMs == null } })
            }

            else -> {
                val all = book.view().timers
                if (all.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "No timer is running.", facts = did(LOOKED))
                val which = if (args.string("timer").let { it == null || ListBook.key(it) in ALL }) all else one(args, ctx).let { (t, other) -> listOf(t ?: return other!!) }
                val words = which.sortedBy { it.ends.wall(day.now()) }.joinToString(" ") { t ->
                    if (t.endedAtMs != null) "The ${t.label} is up."
                    else if (all.size == 1 && t.name == null) "${left(t)} left." else "The ${t.label} has ${left(t)} left."
                }
                shown(ctx, words, which, LOOKED)
            }
        }
    }

    private fun leftMs(t: DayTimer): Long = day.now().let { (t.ends.wall(it) - it.wallMs).coerceAtLeast(0) }

    private fun left(t: DayTimer): String = DayWords.left(leftMs(t))

    private fun on(t: DayTimer): String = if (book.view().timers.size == 1 && t.name == null) "" else " on the ${t.label}"

    private fun shown(ctx: ToolContext, message: String, about: List<DayTimer>, what: String, undo: String? = null): ToolResult = ctx.result(
        this, ResultStatus.OK, message,
        items = if (what == "stopped") emptyList() else about.map(::item), selectable = what == LOOKED && about.size > 1,
        facts = did(what), outsideWords = about.any { it.name != null }, card = day.timersCard(), textFrom = from(about.all { it.said }),
    ).copy(undo = undo)

    private fun item(t: DayTimer) = ResultItem(
        TIMER_ID + t.id, TIMER,
        listOfNotNull(
            t.name?.let { "name" to JsonPrimitive(it) }, "seconds_left" to JsonPrimitive((leftMs(t) + 999) / 1000),
            "ends_at" to JsonPrimitive(day.now().local(t.ends.wall(day.now())).withNano(0).toString()), "ringing" to JsonPrimitive(t.endedAtMs != null),
        ).toMap(),
    )

    /** The timer that is meant, or what to answer instead. Without a name it is the one that rings, or the only one. */
    private fun one(args: ToolArgs, ctx: ToolContext): Pair<DayTimer?, ToolResult?> {
        val all = book.view().timers
        val said = args.string("timer")?.let { ctx.pointed(it, "timer")?.id ?: it }
        val fits = when {
            said == null || ListBook.key(said) in ONLY -> all.filter { it.endedAtMs != null }.ifEmpty { all }
            else -> all.filter { TIMER_ID + it.id == said }.ifEmpty {
                val k = ListBook.key(said.lowercase().removeSuffix("timer"))
                all.filter { t -> k == ListBook.key(t.name ?: "") || k == ListBook.key(DayWords.lengthBefore(t.lengthMs)) || k == ListBook.key(DayWords.length(t.lengthMs)) }
                    .ifEmpty { all.filter { t -> t.name?.let { " $k " in " ${ListBook.key(it)} " } == true } }
            }
        }
        fits.singleOrNull()?.let { return it to null }
        if (all.isEmpty()) return null to ctx.result(this, ResultStatus.EMPTY, "No timer is running.")
        val from = fits.ifEmpty { all }
        return null to ctx.result(
            this, ResultStatus.NEEDS_CLARIFICATION, if (fits.isEmpty()) "I don't have that timer. Which one do you mean?" else "Which timer?",
            clarification = from.map { Candidate(TIMER_ID + it.id, it.label.replaceFirstChar { c -> c.uppercase() }, detail = "${left(it)} left") },
            items = from.map(::item), selectable = true, textFrom = from(from.all { it.said }),
        )
    }

    override suspend fun takeBack(token: String): TakenBack =
        if (saved { book.takeBackTimers(token) }) TakenBack(true, "The timers are as they were.") else TakenBack(false, "The timer stays as it is.")

    private companion object {
        val ALL = setOf("all", "everything", "all timers", "both", "both timers")
        val ONLY = setOf("", "timer", "it", "that", "this")
        const val DAY_S = 400 * 86_400L
    }
}

internal inline fun saved(change: () -> Boolean): Boolean = try {
    change()
} catch (_: IOException) {
    false
} catch (_: DayRefusal) {
    false
}

/** Reminders by time or by what the car does. One is no automation: it needs no approval and does nothing except remind. */
class ReminderTool(day: Day) : DayTool(day) {
    private val book: DayBook = day.book
    override val name = REMINDER
    override val group = ToolGroup.TIME
    override val sayings = Sayings(Topic.TIME, "Remind me at five to call Sam", "Remind me to buy milk when I park")
    override val plain = PlainWords("The reminder is taken care of.", "the reminder") { r ->
        when ((r.facts[DID] as? JsonPrimitive)?.content.takeIf { r.status == ResultStatus.OK }) {
            "added" -> "A reminder was set."
            "removed", "done" -> "The reminder was dealt with."
            "later" -> "The reminder comes again later."
            LOOKED -> "The reminders were read out."
            else -> null
        }
    }
    override val description = "Remind the person of something once at a time, after a while, or when their car does something; or again and again. " +
            "Use it, not an automation, whenever they ask to be reminded. \"done\" and \"later\" answer the reminder that was told last."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf("add", "list", "done", "later", "remove")),
        Param("text", ParamType.STRING, "For add: what of, in a few words, such as Call Sam.", required = false),
        Param("at", ParamType.STRING, "For add and later: the local date and time, such as 2026-05-09T17:00, or just 17:00 for the next one that comes.", required = false),
        Param("in_seconds", ParamType.INTEGER, "For add and later, instead of at: after how long.", required = false),
        Param("days", ParamType.STRING, "For add with at: repeats at that time. every_day, weekdays, weekends, or days such as mon,wed.", required = false),
        Param("event", ParamType.STRING, "For add, instead of at.", required = false, allowed = DayEvent.entries.map { it.wire }),
        Param("every_time", ParamType.BOOLEAN, "With event: each time it happens. Default: only the next time.", required = false),
        Param("reminder", ParamType.STRING, "For done, later and remove: its id or words, or the person's such as 'the second one'. Leave it out for the one told last.", required = false),
    )
    override val capability = ToolCapability("reminders")
    override val ownFields = setOf(DID, "when", "state", "id")
    override val outsideFields = setOf("text")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = trying(ctx) {
        when (args.string("action")) {
            "add" -> {
                val text = args.string("text") ?: return ctx.result(this, ResultStatus.REJECTED, "Say what to remind you of.")
                val due = due(args) ?: return ctx.result(this, ResultStatus.REJECTED, WHEN)
                val (r, undo) = book.remind(text, due, ctx.own(text))
                day.device.waits()
                val car = if (r.due is Due.On && !day.device.inCar) " Your car has to be connected for that." else ""
                ctx.result(
                    this, ResultStatus.OK, withTrouble("I'll remind you ${day.whenOf(r)}: ${ended(r.text)}$car"), items = listOf(item(r)),
                    facts = did("added"), outsideWords = true, card = day.remindersCard(REMINDER_ID + r.id), textFrom = from(r.said),
                ).copy(undo = undo)
            }

            "list" -> {
                val all = sorted()
                if (all.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "You have no reminders.", facts = did(LOOKED))
                val said = all.take(MOST_SAID).joinToString(" ") { "${it.text}, ${state(it)}.".replaceFirstChar { c -> c.uppercase() } }
                val more = all.size - MOST_SAID
                ctx.result(
                    this, ResultStatus.OK,
                    "${if (all.size == 1) "One reminder." else "${all.size} reminders."} $said" + if (more > 0) " And $more more, on the screen." else "",
                    items = all.map(::item), selectable = true, facts = did(LOOKED), outsideWords = true, card = day.remindersCard(), textFrom = from(all.all { it.said }),
                )
            }

            "later" -> {
                val r = one(args, ctx).let { (r, other) -> r ?: return other!! }
                val end = end(args) ?: Deadline.after(LATER_MS, day.now())
                val undo = book.later(r.id, end)
                day.device.waits()
                val now = day.now()
                answered(ctx, "I'll remind you again ${day.at(end.wall(now))}: ${ended(r.text)}", r, "later", undo)
            }

            else -> {
                val r = one(args, ctx).let { (r, other) -> r ?: return other!! }
                if (unasked(ctx)) return notAsked(ctx)
                val removed = args.string("action") == "remove"
                val undo = if (removed) book.remove(r.id) else book.done(r.id)
                val next = book.reminder(r.id)?.let { " It comes again ${day.at(it.nextAt(day.now()) ?: return@let "")}." }.orEmpty()
                answered(ctx, if (removed) "Removed: ${ended(r.text)}" else "Done: ${ended(r.text)}$next", r, if (removed) "removed" else "done", undo)
            }
        }
    }

    private fun ended(text: String) = if (text.last() in ".!?") text else "$text."

    private fun answered(ctx: ToolContext, words: String, r: Reminder, what: String, undo: String) =
        ctx.result(this, ResultStatus.OK, words, facts = did(what), outsideWords = true, card = day.remindersCard(REMINDER_ID + r.id), textFrom = from(r.said)).copy(undo = undo)

    private fun sorted(): List<Reminder> = day.remindersInOrder()

    private fun state(r: Reminder): String = day.stateOf(r)

    private fun item(r: Reminder) = ResultItem(
        ID + r.id, REMINDER,
        mapOf("text" to JsonPrimitive(r.text), "when" to JsonPrimitive(state(r)), "state" to JsonPrimitive(if (r.toldAtMs != null && r.once && r.again == null) "told" else "waiting")),
    )

    private fun due(args: ToolArgs): Due? {
        val now = day.now()
        val event = args.string("event")
        val at = args.string("at")
        val days = args.string("days")
        return when {
            event != null -> Due.On(DayEvent.entries.first { it.wire == event }, args.bool("every_time") == true)
            args.long("in_seconds") != null -> end(args)?.let(Due::In)
            at == null -> null
            days != null -> {
                val time = (time(at) ?: moment(at)?.toLocalTime()) ?: return null
                Due.Every(time.hour * 60 + time.minute, weekdays(days) ?: return null, now.local.toString())
            }
            else -> moment(at)?.let { Due.At(it.toString()) }
        }
    }

    private fun end(args: ToolArgs): Deadline? {
        val now = day.now()
        args.long("in_seconds")?.let { s -> return if (s in 1..YEARS_S) Deadline.after(s * 1000, now) else throw DayRefusal("I can remind you up to a year from now.") }
        val at = args.string("at") ?: return null
        return Deadline.after(now.wall(moment(at) ?: throw DayRefusal(WHEN)) - now.wallMs, now)
    }

    private fun one(args: ToolArgs, ctx: ToolContext): Pair<Reminder?, ToolResult?> {
        val all = book.view().reminders
        val said = args.string("reminder")?.let { ctx.pointed(it, "reminder")?.id ?: it }
        if (said == null) {
            book.toldJustNow()?.let { return it to null }
            all.singleOrNull()?.let { return it to null }
        }
        val k = said?.let(ListBook::key)
        val fits = if (k == null) emptyList() else all.filter { ID + it.id == said }.ifEmpty { all.filter { ListBook.key(it.text) == k } }
            .ifEmpty { all.filter { " $k " in " ${ListBook.key(it.text)} " } }
        fits.singleOrNull()?.let { return it to null }
        if (all.isEmpty()) return null to ctx.result(this, ResultStatus.EMPTY, "You have no reminders.")
        return null to ctx.result(
            this, ResultStatus.NEEDS_CLARIFICATION, "Which reminder?",
            clarification = fits.ifEmpty { all }.map { Candidate(ID + it.id, it.text, detail = state(it)) },
            items = fits.ifEmpty { all }.map(::item), selectable = true, textFrom = from(all.all { it.said }),
        )
    }

    override suspend fun takeBack(token: String): TakenBack =
        if (saved { book.takeBackReminders(token) }) TakenBack(true, "Your reminders are as they were.") else TakenBack(false, "The reminder stays as it is.")

    private companion object {
        const val WHEN = "Say when, such as \"at five\", \"in ten minutes\" or \"when I park\"."
        const val LATER_MS = 10 * 60_000L
        const val MOST_SAID = 5
        const val ID = REMINDER_ID
        const val YEARS_S = 400 * 86_400L
    }
}

/** An alarm to wake somebody belongs into the phone's own clock app. Where that can't be reached, Autobahn says so and offers to ring itself. */
class WakeTool(day: Day) : DayTool(day) {
    override val name = "wake_alarm"
    override val group = ToolGroup.TIME
    override val sayings = Sayings(Topic.TIME, "Wake me at seven")
    override val plain = PlainWords("The alarm was asked for.", "the alarm")
    override val description = "An alarm to wake the person up, set in the phone's own clock app. \"Wake me at seven\" is seven in the morning, whatever time it is now."
    override val params = listOf(
        Param("at", ParamType.STRING, "The time, such as 07:00."),
        Param("days", ParamType.STRING, "To repeat it: every_day, weekdays, weekends, or days such as mon,wed.", required = false),
        Param("here", ParamType.BOOLEAN, "Only if the person agreed to it: Autobahn rings by itself instead of the clock app.", required = false),
    )
    override val capability = ToolCapability("alarms")
    override val ownFields = setOf(DID, "when")

    /** A time and a day, and nothing that anybody wrote. */
    override val holds = emptySet<PrivateData>()
    override val repeatable = false

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = trying(ctx) {
        val at = moment(args.string("at")!!, waking = true) ?: return ctx.result(this, ResultStatus.REJECTED, "Say a time, such as seven in the morning.")
        val days = args.string("days")?.let { weekdays(it) ?: return ctx.result(this, ResultStatus.REJECTED, "Say the days, such as weekdays or Monday.") }
        val now = day.now()
        if (!at.isAfter(now.local)) throw DayRefusal("That time has already passed.")
        val words = if (days == null) day.at(now.wall(at)) else "${DayWords.days(days)} at ${day.clock(at)}"
        val said = did("asked", "when" to JsonPrimitive(words))
        if (args.bool("here") == true) {
            val due = if (days == null) Due.At(at.toString()) else Due.Every(at.hour * 60 + at.minute, days, now.local.toString())
            val (_, undo) = day.book.remind(WAKE_UP, due, rings = true)
            day.device.waits()
            return ctx.result(this, ResultStatus.OK, withTrouble("I'll ring on this phone $words, for up to 10 minutes."), facts = did("added", "when" to JsonPrimitive(words))).copy(undo = undo)
        }
        if (days == null && at.isAfter(now.local.plusDays(1))) {
            return instead(ctx, args, "Your clock app only takes a time within a day, or days of the week.", ResultStatus.UNSUPPORTED)
        }
        when (val answer = day.clockApp?.alarm(at.hour, at.minute, days.orEmpty().ifEmpty { if (days == null) emptyList() else (1..7).toList() })) {
            ClockAnswer.Set -> ctx.result(this, ResultStatus.OK, "Your phone's clock will wake you $words.", facts = said)
            ClockAnswer.HandedOver -> ctx.result(
                this, ResultStatus.OK, "I asked your phone's clock to wake you $words. I can't see whether it did, so please check there.", verified = false,
                unverifiedReason = "The clock app doesn't say what it set.", facts = said,
            )
            is ClockAnswer.No -> instead(ctx, args, answer.reason, ResultStatus.UNAVAILABLE)
            null -> instead(ctx, args, "I can't reach a clock app on this phone.", ResultStatus.UNAVAILABLE)
        }
    }

    private fun instead(ctx: ToolContext, args: ToolArgs, why: String, status: ResultStatus) = ctx.result(
        this, status, "No alarm was set. $why I can ring on this phone myself instead, for up to 10 minutes.",
        card = Card(
            "Alarm", Card.Facts(listOf(Fact("Not set"))),
            action = CardAction("Ring here", name, obj("at" to args.string("at"), "days" to args.string("days"), "here" to true).let { o -> kotlinx.serialization.json.JsonObject(o.filterValues { it !is kotlinx.serialization.json.JsonNull }) }),
            about = "wake",
        ),
    )

    override suspend fun takeBack(token: String): TakenBack =
        if (saved { day.book.takeBackReminders(token) }) TakenBack(true, "I won't ring.") else TakenBack(false, "The alarm stays as it is.")

    companion object {
        const val WAKE_UP: String = "Time to get up"
    }
}
