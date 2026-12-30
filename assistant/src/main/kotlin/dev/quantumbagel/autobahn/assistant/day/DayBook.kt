// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.IOException
import java.time.LocalDateTime
import java.time.LocalTime

/** What the car can do that somebody wants to be reminded at. */
enum class DayEvent(val wire: String, val words: String) {
    PARKED("parked", "when you park"),
    STARTED_DRIVING("started_driving", "when you start driving"),
    GOT_IN("got_in", "when your car connects"),
    TRIP_ENDED("trip_ended", "when your car disconnects"),
}

/** [endedAtMs]: it is up and rings, or rang until the app was gone. */
@Serializable
data class DayTimer(val id: Int, val name: String? = null, val lengthMs: Long, val ends: Deadline, val endedAtMs: Long? = null, val said: Boolean = true) {
    /** "pasta timer", "10-minute timer". */
    val label: String get() = if (name == null) "${DayWords.lengthBefore(lengthMs)} timer" else if (name.endsWith("timer", true)) name else "$name timer"
}

@Serializable
sealed interface Due {
    /** Once, at a time of the calendar: five o'clock is five o'clock wherever the person is by then. */
    @Serializable
    @SerialName("at")
    data class At(val local: String) : Due

    /** Once, after a length of time. */
    @Serializable
    @SerialName("in")
    data class In(val end: Deadline) : Due

    /**
     * Again and again at [minuteOfDay] on [days] (1 Monday to 7 Sunday, empty for all). [last] is the last one that came, or when it was
     * asked for. It is a time of the calendar, so an hour that comes twice in autumn doesn't bring the reminder twice.
     */
    @Serializable
    @SerialName("every")
    data class Every(val minuteOfDay: Int, val days: List<Int>, val last: String) : Due {
        fun next(after: LocalDateTime): LocalDateTime {
            val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
            return generateSequence(after.toLocalDate()) { it.plusDays(1) }.filter { days.isEmpty() || it.dayOfWeek.value in days }
                .map { it.atTime(time) }.first { it.isAfter(after) }
        }
    }

    @Serializable
    @SerialName("event")
    data class On(val event: DayEvent, val always: Boolean = false) : Due
}

/**
 * @param said the text is the person's own. If not, somebody else may have written it, and a model that reads it back is told so.
 * @param rings it is an alarm: it rings until it is stopped, not once.
 * @param again "later" was the answer the last time.
 * @param toldAtMs when it was told last. One that comes only once stays for a day after that, for "done" and "later".
 */
@Serializable
data class Reminder(
    val id: Int, val text: String, val due: Due, val said: Boolean = true, val rings: Boolean = false, val again: Deadline? = null,
    val toldAtMs: Long? = null,
) {
    val once: Boolean get() = due is Due.At || due is Due.In || due is Due.On && !due.always

    /** When it comes next by the wall clock. Null: with an event, or not any more. */
    fun nextAt(now: Moment): Long? {
        again?.let { return it.wall(now) }
        return when (due) {
            is Due.At -> if (toldAtMs == null) now.wall(LocalDateTime.parse(due.local)) else null
            is Due.In -> if (toldAtMs == null) due.end.wall(now) else null
            is Due.Every -> now.wall(due.next(LocalDateTime.parse(due.last)))
            is Due.On -> null
        }
    }
}

@Serializable
data class DayState(val timers: List<DayTimer> = emptyList(), val reminders: List<Reminder> = emptyList(), val nextId: Int = 1)

/** Something that is due now. [late]: its moment, [atMs], passed while the phone was off, so it is only told. */
sealed interface DayCall {
    val atMs: Long
    val late: Boolean

    data class TimerUp(val timer: DayTimer, override val atMs: Long, override val late: Boolean) : DayCall

    data class Remind(val reminder: Reminder, override val atMs: Long, override val late: Boolean) : DayCall
}

/** Wakes the app at a moment by the wall clock, also with the screen off and the app closed; null: not at all. */
fun interface Wakeups {
    fun set(atMs: Long?)
}

/**
 * The timers and reminders. Each change is on the disk before it counts, and the phone is told anew when to wake. Safe to call from any
 * thread; calls read and write a small file.
 *
 * Changes throw [DayRefusal] for what isn't possible and [IOException] when nothing could be saved; then nothing has changed. What ends
 * something (it rang, it was stopped) counts for this process also when it couldn't be saved.
 */
class DayBook(private val file: KeptFile<DayState>, private val now: () -> Moment, private val wakeups: Wakeups) {
    private val mutable = MutableStateFlow<DayState?>(null)

    /** Null until it was read for the first time. */
    val state: StateFlow<DayState?> = mutable.asStateFlow()

    /** What was kept could not be read. Its file is still there, under another name. */
    val lost: Boolean get() = file.lost

    /** The timers that ring in this process. Any other one that is up was cut off, with the app. */
    private val ringing = HashSet<Int>()
    private val timerSteps = TakeBacks<Int, DayTimer>()
    private val reminderSteps = TakeBacks<Int, Reminder>()

    @Synchronized
    fun view(): DayState = mutable.value ?: file.load().also { mutable.value = it }

    fun timer(id: Int): DayTimer? = view().timers.firstOrNull { it.id == id }

    fun reminder(id: Int): Reminder? = view().reminders.firstOrNull { it.id == id }

    /** The reminder told last, while an answer to it is still likely. */
    fun toldJustNow(): Reminder? = now().let { n ->
        view().reminders.filter { r -> r.again == null && r.toldAtMs?.let { n.wallMs - it in 0..ANSWER_MS } == true }.maxByOrNull { it.toldAtMs!! }
    }

    /** Saves [next]. [ends]: it only ends things, which holds even if it can't be saved. */
    private fun commit(next: DayState, ends: Boolean = false) {
        try {
            file.save(next)
        } catch (e: IOException) {
            if (!ends) throw e
        }
        mutable.value = next
        wakeups.set(nextAt(next))
    }

    private fun nextAt(s: DayState): Long? = now().let { n ->
        (s.timers.filter { it.endedAtMs == null }.map { it.ends.wall(n) } + s.reminders.mapNotNull { it.nextAt(n) }).minOrNull()
    }

    // ---- timers

    @Synchronized
    fun startTimer(lengthMs: Long, name: String?, said: Boolean = true): Pair<DayTimer, String> {
        val s = view()
        if (lengthMs < 1_000 || lengthMs > LONGEST_TIMER_MS) throw DayRefusal("A timer can run for up to 24 hours. For longer, ask me to remind you.")
        if (s.timers.size >= MOST_TIMERS) throw DayRefusal("$MOST_TIMERS timers are running, which is the most there can be. Stop one first.")
        val t = DayTimer(s.nextId, name?.trim()?.take(MOST_NAME)?.ifEmpty { null }, lengthMs, Deadline.after(lengthMs, now()), said = said)
        commit(s.copy(timers = s.timers + t, nextId = s.nextId + 1))
        return t to timerSteps.note(listOf(TakeBacks.Step(t.id, null, t)))
    }

    /** More time, or less. One that rings goes on from now. */
    @Synchronized
    fun extend(id: Int, ms: Long): Pair<DayTimer, String> {
        val n = now()
        val old = timer(id) ?: throw DayRefusal(TIMER_OVER)
        val left = (if (old.endedAtMs == null) old.ends.wall(n) - n.wallMs else 0) + ms
        if (left < 1_000) throw DayRefusal("That is more than it has left. It has ${DayWords.left(left - ms)}.")
        if (left > LONGEST_TIMER_MS) throw DayRefusal("A timer can run for up to 24 hours.")
        // The clock it was set by may have been changed since.
        val t = old.copy(ends = Deadline.after(left, n), endedAtMs = null)
        commit(view().let { s -> s.copy(timers = s.timers.map { if (it.id == id) t else it }) })
        ringing -= id
        return t to timerSteps.note(listOf(TakeBacks.Step(id, old.copy(endedAtMs = null).takeIf { old.endedAtMs == null }, t)))
    }

    /** Null when none of them was there any more. */
    @Synchronized
    fun stopTimers(ids: Set<Int>): String? {
        val s = view()
        val gone = s.timers.filter { it.id in ids }
        if (gone.isEmpty()) return null
        commit(s.copy(timers = s.timers - gone.toSet()), ends = true)
        ringing -= ids
        return timerSteps.note(gone.map { TakeBacks.Step(it.id, it.takeIf { t -> t.endedAtMs == null }, null) })
    }

    // ---- reminders

    @Synchronized
    fun remind(text: String, due: Due, said: Boolean = true, rings: Boolean = false): Pair<Reminder, String> {
        val s = tidied(view())
        val words = text.trim()
        if (words.isEmpty()) throw DayRefusal("Say what to remind you of.")
        if (words.length > MOST_TEXT) throw DayRefusal("That is too long for a reminder. Up to $MOST_TEXT characters fit.")
        if (s.reminders.size >= MOST_REMINDERS) throw DayRefusal("You have $MOST_REMINDERS reminders, which is the most there can be. Remove one first.")
        val r = Reminder(s.nextId, words, due, said, rings)
        val n = now()
        val at = r.nextAt(n)
        if (at != null && at <= n.wallMs) throw DayRefusal("That time has already passed.")
        if (at != null && at - n.wallMs > FURTHEST_MS) throw DayRefusal("I can remind you up to a year from now.")
        commit(s.copy(reminders = s.reminders + r, nextId = s.nextId + 1))
        return r to reminderSteps.note(listOf(TakeBacks.Step(r.id, null, r)))
    }

    /** Dealt with. One that repeats comes again at its next time. */
    @Synchronized
    fun done(id: Int): String {
        val r = reminder(id) ?: throw DayRefusal(REMINDER_GONE)
        return if (r.once) remove(id) else change(r, r.copy(again = null, toldAtMs = null))
    }

    @Synchronized
    fun later(id: Int, end: Deadline): String {
        val r = reminder(id) ?: throw DayRefusal(REMINDER_GONE)
        val left = now().let { end.wall(it) - it.wallMs }
        if (left <= 0) throw DayRefusal("That time has already passed.")
        if (left > FURTHEST_MS) throw DayRefusal("I can remind you up to a year from now.")
        return change(r, r.copy(again = end))
    }

    @Synchronized
    fun remove(id: Int): String {
        val r = reminder(id) ?: throw DayRefusal(REMINDER_GONE)
        val s = view()
        commit(s.copy(reminders = s.reminders - r), ends = true)
        return reminderSteps.note(listOf(TakeBacks.Step(id, r, null)))
    }

    private fun change(old: Reminder, new: Reminder): String {
        val s = view()
        commit(s.copy(reminders = s.reminders.map { if (it.id == old.id) new else it }))
        return reminderSteps.note(listOf(TakeBacks.Step(old.id, old, new)))
    }

    // ---- taking back

    /** False when it can't be any more: what it changed was changed again, or its time is over. */
    @Synchronized
    fun takeBackTimers(token: String): Boolean {
        val steps = timerSteps.take(token) ?: return false
        val s = view()
        val n = now()
        if (steps.any { timer(it.key) != it.after || it.before != null && it.before.ends.wall(n) <= n.wallMs || it.before == null && it.after == null }) return false
        commit(s.copy(timers = s.timers.filter { t -> steps.none { it.key == t.id } } + steps.mapNotNull { it.before }))
        return true
    }

    @Synchronized
    fun takeBackReminders(token: String): Boolean {
        val steps = reminderSteps.take(token) ?: return false
        val s = view()
        if (steps.any { reminder(it.key) != it.after }) return false
        // One whose moment passed meanwhile is due at once, as late.
        commit(s.copy(reminders = s.reminders.filter { r -> steps.none { it.key == r.id } } + steps.mapNotNull { it.before }))
        return true
    }

    // ---- what comes

    /**
     * What is due by now, each only once: it counts as told from here on, whatever becomes of the telling. Also after a start, and after
     * the clock or the time zone changed, and it sets the next wake-up in any case.
     */
    @Synchronized
    fun due(): List<DayCall> {
        val n = now()
        val s = tidied(view())
        val calls = ArrayList<DayCall>()
        val timers = s.timers.mapNotNull { t ->
            val at = t.endedAtMs ?: t.ends.wall(n)
            when {
                t.id in ringing || at > n.wallMs -> t
                // Cut off with the app, or while the phone was off.
                t.endedAtMs != null || n.wallMs - at > LATE_MS -> null.also { calls += DayCall.TimerUp(t, at, late = true) }
                else -> t.copy(endedAtMs = n.wallMs).also {
                    ringing += t.id
                    calls += DayCall.TimerUp(it, at, late = false)
                }
            }
        }
        val reminders = s.reminders.map { r ->
            val first = r.nextAt(n)?.takeIf { it <= n.wallMs } ?: return@map r
            // Of a repeating one that was missed for days, only the last is told.
            val last = (r.due as? Due.Every)?.takeIf { r.again == null }?.let { lastBy(it, n.local) }
            val at = last?.let(n::wall) ?: first
            r.copy(due = if (last == null) r.due else r.due.copy(last = last.toString()), again = null, toldAtMs = n.wallMs)
                .also { calls += DayCall.Remind(it, at, late = n.wallMs - at > LATE_MS) }
        }
        val next = s.copy(timers = timers, reminders = reminders)
        if (next != view()) commit(next, ends = true) else wakeups.set(nextAt(next))
        return calls.sortedBy { it.atMs }
    }

    private fun lastBy(due: Due.Every, now: LocalDateTime): LocalDateTime {
        val first = due.next(LocalDateTime.parse(due.last))
        val from = maxOf(first, now.minusDays(8))
        return generateSequence(first.takeIf { it >= from } ?: due.next(from)) { due.next(it) }.takeWhile { !it.isAfter(now) }.lastOrNull() ?: first
    }

    /** The reminders that wait for the car, and what for. */
    fun waiting(): Map<Int, DayEvent> = view().reminders.mapNotNull { r -> (r.due as? Due.On)?.takeIf { it.always || r.toldAtMs == null }?.let { r.id to it.event } }.toMap()

    /** What the reminders [ids] wait for came just now. */
    @Synchronized
    fun came(ids: Set<Int>): List<DayCall> {
        val n = now()
        val s = tidied(view())
        val calls = s.reminders.filter { it.id in ids && it.id in waiting() }.map { DayCall.Remind(it.copy(again = null, toldAtMs = n.wallMs), n.wallMs, late = false) }
        if (calls.isNotEmpty()) {
            commit(s.copy(reminders = s.reminders.map { r -> calls.firstOrNull { it.reminder.id == r.id }?.reminder ?: r }), ends = true)
        }
        return calls
    }

    /** Without what was told long enough ago. And where the clock was set back, a repeating reminder doesn't wait until it is that late again. */
    private fun tidied(s: DayState): DayState {
        val n = now()
        return s.copy(
            reminders = s.reminders.filterNot { it.once && it.again == null && it.toldAtMs != null && n.wallMs - it.toldAtMs > KEPT_AFTER_MS }.map { r ->
                if (r.due is Due.Every && LocalDateTime.parse(r.due.last).isAfter(n.local.plusHours(CLOCK_HOURS))) r.copy(due = r.due.copy(last = n.local.toString())) else r
            },
        )
    }

    companion object {
        const val MOST_TIMERS: Int = 20
        const val MOST_REMINDERS: Int = 100
        const val MOST_TEXT: Int = 300
        const val MOST_NAME: Int = 40
        const val LONGEST_TIMER_MS: Long = 24 * 3_600_000L

        /** A little over a year, for "on my birthday" on the day after. */
        private const val FURTHEST_MS = 367 * 86_400_000L

        /** Android wakes within seconds. Anything later than this was slept through. */
        const val LATE_MS: Long = 120_000

        /** "Done" is an answer to a reminder for this long. */
        private const val ANSWER_MS = 30 * 60_000L

        /** One that came once is kept this long after it was told. */
        private const val KEPT_AFTER_MS = 86_400_000L

        /** Going west sets the clock back by a day at most, and that is no mistake. */
        private const val CLOCK_HOURS = 26L
        private const val TIMER_OVER = "That timer is over."
        private const val REMINDER_GONE = "That reminder isn't there any more."
    }
}
