// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import android.text.format.DateFormat
import androidx.core.content.edit
import dev.quantumbagel.autobahn.assistant.port.CalendarAccess
import dev.quantumbagel.autobahn.assistant.port.CalendarEvent
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.EventDetails
import dev.quantumbagel.autobahn.assistant.port.Guest
import dev.quantumbagel.autobahn.assistant.port.GuestAnswer
import dev.quantumbagel.autobahn.assistant.port.NewEvent
import dev.quantumbagel.autobahn.assistant.port.OwnCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.ZoneId
import kotlin.coroutines.resume

/** Shows Android's own question for [permissions] on the phone's screen. */
fun interface PermissionRequester {
    fun request(permissions: List<String>, onResult: (granted: Boolean) -> Unit)
}

/**
 * The phone's calendars through Android's calendar provider: every account that syncs to the phone, as far as its calendar is shown there.
 * Nothing is copied or kept but which calendar new events go to.
 *
 * @param requester null where nobody can answer Android's question: in the car, or while Autobahn isn't in front.
 */
class AndroidCalendar(private val context: Context, private val requester: () -> PermissionRequester?) : CalendarPort {
    private val resolver: ContentResolver get() = context.contentResolver
    private val preferences get() = context.getSharedPreferences("assistant_calendar", Context.MODE_PRIVATE)

    override val zone: ZoneId get() = ZoneId.systemDefault()
    override val hour24: Boolean get() = DateFormat.is24HourFormat(context)

    override fun access(): CalendarAccess = when {
        PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } -> CalendarAccess.OPEN
        requester() != null -> CalendarAccess.CAN_ASK
        else -> CalendarAccess.CLOSED
    }

    override suspend fun ask(): Boolean = withContext(Dispatchers.Main.immediate) {
        val here = requester() ?: return@withContext false
        suspendCancellableCoroutine { answer -> here.request(PERMISSIONS) { if (answer.isActive) answer.resume(it) } }
    }

    /** Null where the provider is missing or refuses. */
    private suspend fun <T> provider(work: () -> T?): T? = withContext(Dispatchers.IO) {
        try {
            work()
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun <T> rows(uri: Uri, columns: Array<String>, where: String? = null, args: Array<String>? = null, order: String? = null, read: (Cursor) -> T): List<T>? =
        resolver.query(uri, columns, where, args, order)?.use { c -> buildList { while (c.moveToNext()) add(read(c)) } }

    override suspend fun between(fromMs: Long, toMs: Long): List<CalendarEvent>? = provider {
        val range = Instances.CONTENT_URI.buildUpon().let { ContentUris.appendId(ContentUris.appendId(it, fromMs), toMs) }.build()
        val found = rows(range, COLUMNS, SHOWN, order = Instances.BEGIN) { c ->
            val owner = c.getString(8)
            val organizer = c.getString(9)
            val written = c.getInt(7) >= Calendars.CAL_ACCESS_CONTRIBUTOR
            owner to CalendarEvent(
                id = c.getLong(0), title = c.getString(1), place = c.getString(2), startMs = c.getLong(3), endMs = c.getLong(4),
                allDay = c.getInt(5) == 1, repeats = c.getString(6) != null || c.getString(11) != null,
                free = c.getInt(10) == Events.AVAILABILITY_FREE,
                own = written && (organizer.isNullOrBlank() || organizer.equals(owner, ignoreCase = true)),
            )
        } ?: return@provider null
        val owners = found.associate { (owner, event) -> event.id to owner }
        val invited = owners.keys.chunked(MOST_IDS).flatMapTo(HashSet()) { ids ->
            rows(
                Attendees.CONTENT_URI, arrayOf(Attendees.EVENT_ID, Attendees.ATTENDEE_EMAIL),
                "${Attendees.EVENT_ID} IN (${ids.joinToString(",")}) AND ${Attendees.ATTENDEE_TYPE} != ${Attendees.TYPE_RESOURCE}",
            ) { c -> c.getLong(0) to c.getString(1) }.orEmpty().filter { (id, mail) -> !mail.equals(owners[id], ignoreCase = true) }.map { it.first }
        }
        found.map { (_, event) -> event.copy(guests = event.id in invited) }
    }

    override suspend fun details(event: Long): EventDetails? = provider {
        val (owner, organizer, notes) = rows(
            ContentUris.withAppendedId(Events.CONTENT_URI, event), arrayOf(Events.OWNER_ACCOUNT, Events.ORGANIZER, Events.DESCRIPTION),
        ) { c -> List(3, c::getString) }?.firstOrNull() ?: return@provider null
        val guests = rows(
            Attendees.CONTENT_URI, arrayOf(Attendees.ATTENDEE_NAME, Attendees.ATTENDEE_EMAIL, Attendees.ATTENDEE_STATUS),
            "${Attendees.EVENT_ID} = $event AND ${Attendees.ATTENDEE_TYPE} != ${Attendees.TYPE_RESOURCE}",
        ) { c -> Triple(c.getString(0), c.getString(1), c.getInt(2)) }.orEmpty().filter { (_, mail) -> !mail.equals(owner, ignoreCase = true) }.map { (name, mail, answer) ->
            Guest(
                name?.ifBlank { null } ?: mail.orEmpty(),
                when (answer) {
                    Attendees.ATTENDEE_STATUS_ACCEPTED -> GuestAnswer.ACCEPTED
                    Attendees.ATTENDEE_STATUS_DECLINED -> GuestAnswer.DECLINED
                    Attendees.ATTENDEE_STATUS_TENTATIVE -> GuestAnswer.MAYBE
                    else -> GuestAnswer.NO_ANSWER
                },
            )
        }
        // Whoever invites can keep the list to themselves. Then not even they are on it.
        val hidden = guests.isEmpty() && !organizer.isNullOrBlank() && !organizer.equals(owner, ignoreCase = true)
        val alerts = rows(Reminders.CONTENT_URI, arrayOf(Reminders._ID), "${Reminders.EVENT_ID} = $event AND ${Reminders.MINUTES} = 0") { }
        EventDetails(notes, guests.takeUnless { hidden }, !alerts.isNullOrEmpty())
    }

    override suspend fun any(): Boolean = provider { rows(Calendars.CONTENT_URI, arrayOf(Calendars._ID), "${Calendars.VISIBLE} = 1") { }?.isNotEmpty() } == true

    override suspend fun calendars(): List<OwnCalendar> = provider {
        rows(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.OWNER_ACCOUNT),
            // One that doesn't sync would swallow what is put into it, unless it only exists on the phone.
            "${Calendars.VISIBLE} = 1 AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR} AND " +
                    "(${Calendars.SYNC_EVENTS} = 1 OR ${Calendars.ACCOUNT_TYPE} = '${CalendarContract.ACCOUNT_TYPE_LOCAL}')",
            order = Calendars._ID,
        ) { c ->
            val account = c.getString(2).orEmpty()
            OwnCalendar(c.getLong(0), c.getString(1) ?: account, account, main = account.equals(c.getString(3), ignoreCase = true))
        }
    }.orEmpty()

    override suspend fun chosen(): Long? = provider { preferences.getLong(CHOSEN, -1).takeIf { it >= 0 } }

    override suspend fun choose(calendar: Long) {
        provider { preferences.edit { putLong(CHOSEN, calendar) } }
    }

    override suspend fun add(event: NewEvent): Long? = provider {
        val values = times(event.startMs, event.endMs, event.allDay).apply {
            put(Events.CALENDAR_ID, event.calendar)
            put(Events.TITLE, event.title)
            event.place?.let { put(Events.EVENT_LOCATION, it) }
            event.notes?.let { put(Events.DESCRIPTION, it) }
        }
        resolver.insert(Events.CONTENT_URI, values)?.let(ContentUris::parseId)?.also { id ->
            if (event.alert) resolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                put(Reminders.EVENT_ID, id)
                put(Reminders.MINUTES, 0)
                put(Reminders.METHOD, Reminders.METHOD_ALERT)
            })
        }
    }

    private fun times(startMs: Long, endMs: Long, allDay: Boolean) = ContentValues().apply {
        put(Events.DTSTART, startMs)
        put(Events.DTEND, endMs)
        put(Events.ALL_DAY, if (allDay) 1 else 0)
        // Android wants whole days in UTC.
        put(Events.EVENT_TIMEZONE, if (allDay) "UTC" else zone.id)
    }

    override suspend fun move(event: CalendarEvent, startMs: Long, endMs: Long, allDay: Boolean): Boolean =
        if (!event.repeats) provider { resolver.update(uri(event), times(startMs, endMs, allDay), null, null) == 1 } == true
        else exception(event) {
            putAll(times(startMs, endMs, allDay))
            // An exception has a length instead of an end, which the provider works out.
            remove(Events.DTEND)
            // Written as the provider itself writes and reads it, without the T of the standard.
            put(Events.DURATION, if (allDay) "P${(endMs - startMs) / DAY_MS}D" else "P${(endMs - startMs) / 1_000}S")
        }

    override suspend fun note(event: CalendarEvent, text: String): Boolean {
        val before = details(event.id) ?: return false
        val notes = listOfNotNull(before.notes?.ifBlank { null }, text).joinToString("\n")
        return if (!event.repeats) provider { resolver.update(uri(event), ContentValues().apply { put(Events.DESCRIPTION, notes) }, null, null) == 1 } == true
        else exception(event) { put(Events.DESCRIPTION, notes) }
    }

    override suspend fun remove(event: CalendarEvent): Boolean =
        if (!event.repeats) provider { resolver.delete(uri(event), null, null) == 1 } == true
        else exception(event) { put(Events.STATUS, Events.STATUS_CANCELED) }

    /** One time of a repeating event is changed by an exception to it. The event itself stays as it is. */
    private suspend fun exception(event: CalendarEvent, change: ContentValues.() -> Unit): Boolean = provider {
        val values = ContentValues().apply {
            put(Events.ORIGINAL_INSTANCE_TIME, event.startMs)
            change()
        }
        resolver.insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, event.id), values) != null
    } == true

    private fun uri(event: CalendarEvent) = ContentUris.withAppendedId(Events.CONTENT_URI, event.id)

    companion object {
        val PERMISSIONS: List<String> = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        private const val CHOSEN = "calendar"
        private const val MOST_IDS = 200
        private const val DAY_MS = 86_400_000L
        private val COLUMNS = arrayOf(
            Instances.EVENT_ID, Instances.TITLE, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.RRULE,
            Instances.CALENDAR_ACCESS_LEVEL, Instances.OWNER_ACCOUNT, Instances.ORGANIZER, Instances.AVAILABILITY, Instances.RDATE,
        )

        /** In a calendar the person shows, not declined and not cancelled. Most events have no word on either. */
        private const val SHOWN = "${Instances.VISIBLE} = 1 AND " +
                "(${Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${Instances.SELF_ATTENDEE_STATUS} != ${Attendees.ATTENDEE_STATUS_DECLINED}) AND " +
                "(${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Events.STATUS_CANCELED})"
    }
}
