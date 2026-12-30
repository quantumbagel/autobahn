// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import java.time.LocalDateTime

/** What the phone's own clock app came to when it was asked for an alarm. */
sealed interface ClockAnswer {
    /** The phone's next alarm is now the one that was asked for. */
    data object Set : ClockAnswer

    /** It was handed over, and nothing says whether it was set. */
    data object HandedOver : ClockAnswer

    /** Nothing was set. [reason] is a sentence. */
    data class No(val reason: String) : ClockAnswer
}

/** The phone's own clock app, which people trust to wake them. It takes a time of day, for the next one that comes or for days of the week. */
fun interface ClockApp {
    suspend fun alarm(hour: Int, minute: Int, days: List<Int>): ClockAnswer
}

/** What a phone adds to the timers, reminders and lists. */
interface DayDevice {
    val hour24: Boolean get() = false

    /** A car is connected, whose doings a reminder can wait for. */
    val inCar: Boolean get() = false

    /** The person asks from the car display. Their phone is away then, and nothing may need it. */
    val onCar: Boolean get() = false

    /** Something waits from now on. Asks for what is still missing for that, if the person has the phone before them. */
    fun waits() = Unit

    /** What keeps it from being heard or seen in time, in a sentence that says where to change it. Null: nothing, or it was said before. */
    fun trouble(): String? = null

    /** Offers [text] to other apps on the phone's screen. False: nobody would see that now. */
    suspend fun share(title: String, text: String): Boolean = false

    companion object {
        val NONE: DayDevice = object : DayDevice {}
    }
}

/** The timers, reminders and lists there are, for whoever sets, tells or shows them. */
class Day(
    val book: DayBook,
    val lists: ListBook,
    val now: () -> Moment,
    val device: DayDevice = DayDevice.NONE,
    val clockApp: ClockApp? = null,
) {
    fun clock(at: LocalDateTime): String = DayWords.clock(at, device.hour24)

    /** "at 5:00 PM", "tomorrow at 7:30 AM". */
    fun at(atMs: Long): String = now().let { DayWords.at(it.local(atMs), it.local, device.hour24) }

    /** "at 5:00 PM", "every weekday at 8:00 AM", "when you park". */
    fun whenOf(r: Reminder): String = when (val due = r.due) {
        is Due.Every -> "${DayWords.days(due.days)} at ${clock(now().local.toLocalDate().atTime(due.minuteOfDay / 60, due.minuteOfDay % 60))}"
        is Due.On -> if (due.always) "every time ${due.event.words.removePrefix("when ")}" else due.event.words
        is Due.At, is Due.In -> at(r.nextAt(now()) ?: r.toldAtMs ?: now().wallMs)
    }

    /** What there is to tell now, as it is said and as a notification has it. */
    fun words(call: DayCall): String = when (call) {
        is DayCall.TimerUp ->
            if (call.late) "Your ${call.timer.label} ended ${at(call.atMs)}, while your phone was off." else "Your ${call.timer.label} is done."
        is DayCall.Remind -> when {
            call.late -> "You had a reminder ${at(call.atMs)}, while your phone was off: ${call.reminder.text}."
            call.reminder.rings -> "It's ${clock(now().local)}. ${call.reminder.text}."
            else -> "Reminder: ${call.reminder.text}."
        }
    }.replace(Regex("([.!?])\\.$"), "$1")
}
