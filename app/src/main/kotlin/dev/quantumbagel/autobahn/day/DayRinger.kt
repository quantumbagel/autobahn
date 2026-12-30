// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayCall
import dev.quantumbagel.autobahn.assistant.day.DayRefusal
import dev.quantumbagel.autobahn.assistant.day.DayState
import dev.quantumbagel.autobahn.assistant.day.Deadline
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.banners.Spoken
import dev.quantumbagel.autobahn.banners.TalkActivity
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Something that is due and that nobody has dealt with yet, for the panel on each display and the phone's notification. */
internal data class DueNow(
    val call: DayCall,
    val words: String,
    /** It rings until somebody stops it, or for this long after it was first heard. Null: it is said once. */
    val ringsForMs: Long?,
    /** By the clock that never goes back: when it was last said, and when it ends by itself. */
    val saidMs: Long? = null,
    val endsMs: Long? = null,
    /** Talk was pressed over it. Whoever did heard it. */
    val hushed: Boolean = false,
) {
    val timer: Boolean get() = call is DayCall.TimerUp

    /** The same for a timer and for a reminder, whose numbers never meet. */
    val id: Int get() = when (call) {
        is DayCall.TimerUp -> call.timer.id
        is DayCall.Remind -> call.reminder.id
    }
}

/** The phone's own alarm tone, until it is stopped. Nothing plays it in the car, where the car's speakers have the sound. */
internal interface Bell {
    fun start()
    fun stop()
}

/** The phone's notifications about what is due. Only the phone's: in the car nothing depends on them. */
internal interface DueNotes {
    /** [due] is all there is now. [sounding]: it is heard on this phone, which Android allows an app that isn't on the screen only beside a notification. */
    fun show(due: List<DueNow>, sounding: Boolean)

    /** Nobody answered [missed]. */
    fun leave(missed: DueNow)
}

/**
 * Tells what is due where the person is: through the car while a car display runs, else on this phone with its alarm tone. A timer and an
 * alarm ring until somebody stops them, and after a sensible time by themselves. A reminder is said once.
 *
 * However it is answered (a button on either display, the notification, the assistant, the page), the answer goes into the [DayBook], and
 * what is no longer due there falls silent here. It never talks into Talk or a call: it waits. Main thread.
 */
internal class DayRinger(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val day: Day,
    /** Says a sentence after a sound, in the car or here. [rings] chooses the sound. */
    private val say: suspend (text: String, rings: Boolean) -> Spoken,
    private val inCar: () -> Boolean,
    private val talk: Flow<TalkActivity>,
    private val calls: Flow<Boolean>,
    private val bell: Bell,
    private val notes: DueNotes,
    /** Milliseconds that never go back. */
    private val now: () -> Long,
    private val journal: Journal = Journal(),
) {
    private val mutable = MutableStateFlow<List<DueNow>>(emptyList())
    val due: StateFlow<List<DueNow>> = mutable.asStateFlow()
    private var voice: Job? = null

    /** The one being heard now, and its sound. */
    private var heard: Int? = null
    private var sound: Job? = null

    fun start() {
        scope.launchKept { day.book.state.filterNotNull().collect(::follow) }
    }

    fun tell(calls: List<DayCall>) {
        if (calls.isEmpty()) return
        val new = calls.map { DueNow(it, day.words(it), ringsFor(it)) }
        new.forEach { note("due", it) }
        mutable.update { all -> all.filter { old -> new.none { it.id == old.id } } + new }
        shown()
        if (voice?.isActive != true) voice = scope.launch { speak() }
    }

    private fun note(state: String, d: DueNow) = journal.note(Noted.BY_ITSELF) {
        mapOf("kind" to if (d.timer) "timer" else "reminder", "state" to state, "id" to d.id, "text" to d.words, "late" to d.call.late, "rings_for_ms" to d.ringsForMs)
    }

    private fun ringsFor(call: DayCall): Long? = when {
        call.late -> null
        call is DayCall.TimerUp -> TIMER_MS
        call is DayCall.Remind && call.reminder.rings -> ALARM_MS
        else -> null
    }

    private fun shown() {
        val all = mutable.value
        notes.show(all, sounding = !inCar() && all.any { it.sounds })
        // Each goes by itself after a while, whether or not anybody looked.
        for (d in all) if (d.endsMs != null) scope.launch {
            delay(d.endsMs - now())
            if (mutable.value.any { it.id == d.id && it.endsMs == d.endsMs }) over(d)
        }
    }

    private val DueNow.sounds get() = !hushed && (saidMs == null || ringsForMs != null)

    private suspend fun speak() {
        while (true) {
            val next = mutable.value.filter { it.sounds }.minByOrNull { it.saidMs ?: 0 } ?: break
            heard = next.id
            val sounding = scope.async { sound(next) }
            sound = sounding
            val end = try {
                sounding.await()
            } catch (_: CancellationException) {
                // Dealt with meanwhile, unless it is this that ends.
                currentCoroutineContext().ensureActive()
                null
            } finally {
                sounding.cancel()
            }
            heard = null
            sound = null
            val at = now()
            mutable.update { all ->
                all.map { d ->
                    if (d.id != next.id) d
                    else d.copy(saidMs = at, endsMs = d.endsMs ?: (at + (d.ringsForMs ?: SHOWN_MS)), hushed = d.hushed || end == Spoken.STOPPED)
                }
            }
            shown()
            if (mutable.value.any { it.sounds }) delay(BETWEEN_MS)
        }
        shown()
    }

    private suspend fun sound(next: DueNow): Spoken {
        val here = !inCar()
        if (here) {
            free()
            if (tone(if (next.ringsForMs == null) TONE_ONCE_MS else TONE_MS)) return Spoken.STOPPED
        }
        val end = say(next.words, next.ringsForMs != null)
        // Nothing here can speak, or the car would not take it. The phone still has its tone.
        if (end != Spoken.DONE && end != Spoken.STOPPED && !(here && next.ringsForMs != null)) {
            free()
            tone(TONE_MS)
        }
        return end
    }

    /** Until no call goes on and Talk is done, but not for ever: whoever asked for it wants it late rather than not at all. */
    private suspend fun free() {
        withTimeoutOrNull(PATIENCE_MS) { combine(talk, calls) { t, call -> t == TalkActivity.NONE && !call }.first { it } }
    }

    /** The phone's tone for [ms]. True when Talk was pressed over it. */
    private suspend fun tone(ms: Long): Boolean {
        bell.start()
        try {
            val over = withTimeoutOrNull(ms) { combine(talk, calls) { t, call -> if (call) Over.CALL else if (t != TalkActivity.NONE) Over.TALK else null }.filterNotNull().first() }
            return over == Over.TALK
        } finally {
            bell.stop()
        }
    }

    private enum class Over { CALL, TALK }

    /** What was dealt with, wherever that was. */
    private fun follow(state: DayState) {
        val (stay, gone) = mutable.value.partition { d ->
            when (val c = d.call) {
                is DayCall.TimerUp -> c.late || state.timers.any { it.id == d.id && it.endedAtMs != null }
                is DayCall.Remind -> state.reminders.any { it.id == d.id && it.again == null && it.toldAtMs == c.reminder.toldAtMs }
            }
        }
        if (gone.isNotEmpty()) dismiss(stay, gone)
    }

    private fun dismiss(stay: List<DueNow>, gone: List<DueNow>) {
        mutable.value = stay
        if (gone.any { it.id == heard }) sound?.cancel()
        shown()
    }

    /** Its time is over and nobody answered. */
    private fun over(d: DueNow) {
        note("nobody_answered", d)
        notes.leave(d)
        dismiss(mutable.value.filter { it.id != d.id }, listOf(d))
        if (d.timer && !d.call.late) write { day.book.stopTimers(setOf(d.id)) }
    }

    // ---- the answers of the panel and the notification

    /** Stop for what rings, Done for a reminder, Close for what was only late. */
    fun done(id: Int) {
        val d = mutable.value.firstOrNull { it.id == id }
        if (d != null) {
            note("done", d)
            dismiss(mutable.value - d, listOf(d))
        }
        write {
            // An answer to a notification from before the app was started again.
            if (day.book.timer(id) != null) day.book.stopTimers(setOf(id)) else if (day.book.reminder(id) != null) day.book.done(id)
        }
    }

    fun later(id: Int) {
        val d = mutable.value.firstOrNull { it.id == id }
        if (d != null) {
            note("later", d)
            dismiss(mutable.value - d, listOf(d))
        }
        write {
            if (day.book.timer(id) != null) day.book.extend(id, MORE_MS)
            else if (day.book.reminder(id) != null) day.book.later(id, Deadline.after(LATER_MS, day.now()))
        }
    }

    private fun write(change: () -> Unit) {
        scope.launch {
            withContext(io) {
                try {
                    change()
                } catch (_: IOException) {
                    // Ending something counts all the same. A "later" that can't be kept leaves the reminder on its list, as told.
                } catch (_: DayRefusal) {
                    // It is over already.
                }
            }
        }
    }

    companion object {
        /** A timer rings this long after it was first heard. */
        const val TIMER_MS: Long = 2 * 60_000L

        /** An alarm has to wake somebody. */
        const val ALARM_MS: Long = 10 * 60_000L

        /** How long what was said once stays on the displays. */
        const val SHOWN_MS: Long = 60_000L
        const val MORE_MS: Long = 2 * 60_000L
        const val LATER_MS: Long = 10 * 60_000L
        private const val TONE_MS = 5_000L
        private const val TONE_ONCE_MS = 1_800L
        private const val BETWEEN_MS = 6_000L
        private const val PATIENCE_MS = 30 * 60_000L
    }
}
