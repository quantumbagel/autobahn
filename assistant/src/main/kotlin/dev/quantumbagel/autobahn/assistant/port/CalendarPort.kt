// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

import java.time.ZoneId

/** Whether the calendar may be used. */
enum class CalendarAccess {
    OPEN,

    /** Not yet, and Android can ask the person right now, where they are. */
    CAN_ASK,
    CLOSED,
}

/**
 * One time an event takes place: a repeating one is one of these for each. [startMs] and [endMs] are as Android keeps them. For an
 * [allDay] event that is midnight UTC of its first day and of the day after its last, wherever the person is.
 */
data class CalendarEvent(
    val id: Long,
    val title: String?,
    val place: String?,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean = false,
    val repeats: Boolean = false,
    /** The person marked the time as free: it takes none of theirs. */
    val free: Boolean = false,
    /** Others are invited, and may hear of a change. */
    val guests: Boolean = false,
    /** Set up by the person, in a calendar that can be written. Otherwise a change here would be undone or refused. */
    val own: Boolean = true,
) {
    // Neither belongs in a log.
    override fun toString(): String = "CalendarEvent($id)"
}

enum class GuestAnswer { ACCEPTED, DECLINED, MAYBE, NO_ANSWER }

data class Guest(val name: String, val answer: GuestAnswer) {
    override fun toString(): String = "Guest"
}

/**
 * What an event says beyond when and where. [notes] are as the calendar has them, which can be HTML. [guests] are the others who are invited, or null
 * where the calendar doesn't tell. [alerts]: the calendar alerts the person when it starts.
 */
data class EventDetails(val notes: String?, val guests: List<Guest>?, val alerts: Boolean = false) {
    override fun toString(): String = "EventDetails"
}

/** A calendar that events can be added to. [main]: it is the one an account began with. */
data class OwnCalendar(val id: Long, val name: String, val account: String, val main: Boolean) {
    override fun toString(): String = "OwnCalendar($id)"
}

data class NewEvent(
    val calendar: Long, val title: String, val startMs: Long, val endMs: Long, val allDay: Boolean, val place: String? = null,
    val notes: String? = null,
    /** The calendar alerts the person when it starts. */
    val alert: Boolean = false,
) {
    override fun toString(): String = "NewEvent"
}

/** The calendars of this phone, of all its accounts, as far as the person shows them in their calendar app. */
interface CalendarPort {
    /** Must be quick: it is read before every request. */
    fun access(): CalendarAccess

    /** With [CalendarAccess.CAN_ASK]: Android's own question. True once the calendar may be used. */
    suspend fun ask(): Boolean

    /**
     * What touches the time between, repeating events expanded, without declined and cancelled ones. Null: it couldn't be read, which
     * must never look like an empty day.
     */
    suspend fun between(fromMs: Long, toMs: Long): List<CalendarEvent>?

    /** Of the event with this id, read only when somebody asks for it. Null: it couldn't be read, or is gone. */
    suspend fun details(event: Long): EventDetails?

    /** Whether any calendar is shown at all. */
    suspend fun any(): Boolean

    suspend fun calendars(): List<OwnCalendar>

    /** The calendar the person chose when there were several to add to. */
    suspend fun chosen(): Long?

    suspend fun choose(calendar: Long)

    /** The new event's id. Null: it wasn't added. */
    suspend fun add(event: NewEvent): Long?

    /** This one time of [event]. The others of a repeating one stay. False: nothing was changed. */
    suspend fun move(event: CalendarEvent, startMs: Long, endMs: Long, allDay: Boolean): Boolean

    /** As [move], for writing [text] below the notes it has. */
    suspend fun note(event: CalendarEvent, text: String): Boolean

    /** As [move], for deleting it. */
    suspend fun remove(event: CalendarEvent): Boolean

    /** Where the person is now, which can change on the way. */
    val zone: ZoneId

    /** They read 15:00, not 3 PM. */
    val hour24: Boolean
}
