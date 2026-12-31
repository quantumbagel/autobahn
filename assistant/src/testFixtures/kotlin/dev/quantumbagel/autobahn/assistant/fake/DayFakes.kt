// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.CalendarAccess
import dev.quantumbagel.autobahn.assistant.port.CalendarEvent
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.ClockAnswer
import dev.quantumbagel.autobahn.assistant.port.ClockPort
import dev.quantumbagel.autobahn.assistant.port.EventDetails
import dev.quantumbagel.autobahn.assistant.port.NewEvent
import dev.quantumbagel.autobahn.assistant.port.OwnCalendar
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.OwnSetting
import dev.quantumbagel.autobahn.assistant.port.OwnStatus
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** A calendar in memory. [events] is what it holds, whoever put it there. */
class FakeCalendar(override var zone: ZoneId = ZoneId.of("America/New_York")) : CalendarPort {
    var access = CalendarAccess.OPEN
    var saysYes = true
    val events = ArrayList<CalendarEvent>()

    /** By the event's id. One that isn't here has no notes, and nobody else is invited. */
    val details = HashMap<Long, EventDetails>()
    val calendars = arrayListOf(OwnCalendar(1, "Sam", "sam@example.test", main = true))
    var chosen: Long? = null
    var unreadable = false

    /** Takes a change and doesn't carry it out, as a provider that throws it away later. */
    var forgets = false
    val added = ArrayList<NewEvent>()
    val moved = ArrayList<CalendarEvent>()
    val removed = ArrayList<CalendarEvent>()
    val noted = ArrayList<CalendarEvent>()
    override var hour24 = false
    private var ids = 100L

    /** Puts an event there as somebody would who writes local times. Without [from] it is all day. */
    fun put(
        title: String, from: LocalDateTime, minutes: Long = 60, place: String? = null, allDay: Boolean = false, change: (CalendarEvent) -> CalendarEvent = { it },
    ): CalendarEvent {
        val at = if (allDay) ZoneOffset.UTC else zone
        fun ms(t: LocalDateTime) = t.atZone(at).toInstant().toEpochMilli()
        return change(CalendarEvent(++ids, title, place, ms(from), ms(from.plusMinutes(if (allDay) 1440 else minutes)), allDay)).also { events += it }
    }

    override fun access() = access

    override suspend fun ask(): Boolean {
        if (saysYes) access = CalendarAccess.OPEN
        return saysYes
    }

    override suspend fun between(fromMs: Long, toMs: Long): List<CalendarEvent>? =
        if (unreadable) null else events.filter { it.startMs <= toMs && it.endMs >= fromMs }

    override suspend fun details(event: Long): EventDetails? =
        if (unreadable || events.none { it.id == event }) null else details[event] ?: EventDetails(null, emptyList())

    override suspend fun any() = calendars.isNotEmpty()
    override suspend fun calendars() = calendars.toList()
    override suspend fun chosen() = chosen
    override suspend fun choose(calendar: Long) {
        chosen = calendar
    }

    override suspend fun add(event: NewEvent): Long {
        added += event
        if (!forgets) events += CalendarEvent(++ids, event.title, event.place, event.startMs, event.endMs, event.allDay)
        if (event.notes != null || event.alert) details[ids] = EventDetails(event.notes, emptyList(), event.alert)
        return ids
    }

    override suspend fun move(event: CalendarEvent, startMs: Long, endMs: Long, allDay: Boolean): Boolean {
        moved += event
        if (!forgets) {
            events -= event
            events += event.copy(startMs = startMs, endMs = endMs, allDay = allDay)
        }
        return true
    }

    override suspend fun note(event: CalendarEvent, text: String): Boolean {
        noted += event
        val before = details[event.id]
        if (!forgets) details[event.id] = EventDetails(listOfNotNull(before?.notes, text).joinToString("\n"), before?.guests.orEmpty())
        return true
    }

    override suspend fun remove(event: CalendarEvent): Boolean {
        removed += event
        if (!forgets) events -= event
        return true
    }
}

/** The phone's volume. With [ignores] it takes no change and says nothing, as Android does. */
class FakePhoneControls : PhoneControlsPort {
    var around = PhoneSurroundings()
    var volume = 40
    var ignores = false
    val sets = ArrayList<Int>()

    override fun surroundings() = around
    override fun obstacle(): String? = null
    override fun volume() = volume
    override suspend fun setVolume(percent: Int) {
        sets += percent
        if (!ignores) volume = percent
    }
}

/** Autobahn's own settings, connection and pages. The theme is [editor]'s, as on the phone. */
class FakeAutobahn(private val editor: () -> ScreenEditor) : AutobahnPort {
    override var onCar = false
    val settings = sortedMapOf(
        OwnSetting.TEXT_SIZE to "standard", OwnSetting.UNITS to "kilometers", OwnSetting.KEEP_SCREEN_ON to "on",
    )
    val muted = HashSet<String>()
    override var onlyCalls = false
    var messagesOff: String? = null
    var status = OwnStatus(connected = false, connection = "No car is connected.")
    var opens = true
    val opened = ArrayList<OwnPage>()

    /** What it takes to get the car display back. Null: no car. */
    var comesBack: String? = null
    var closed = 0

    override suspend fun settings() = settings + (OwnSetting.THEME to editor().live.theme.mode.name.lowercase())
    override suspend fun set(setting: OwnSetting, value: String) {
        if (setting != OwnSetting.THEME) settings[setting] = value
        else editor().let { e ->
            val theme = e.live.theme.copy(mode = ThemeMode.valueOf(value.uppercase()))
            e.submit(EditRequest("theme-${e.live.revision}", EditSource.TOUCH, e.live.revision, EditOp.SetTheme(theme)))
        }
    }

    override suspend fun muted(packageName: String) = packageName in muted
    override suspend fun mute(packageName: String, on: Boolean) {
        if (on) muted += packageName else muted -= packageName
    }

    override suspend fun showOnlyCalls(on: Boolean) {
        onlyCalls = on
    }

    override suspend fun messagesOff() = messagesOff
    override suspend fun callsOff(): String? = null
    override suspend fun status() = status
    override suspend fun open(page: OwnPage): Boolean = opens.also { if (it) opened += page }
    override fun carComesBack() = comesBack
    override fun closeCar() {
        closed++
        comesBack = null
    }
}

/** A clock app that was [asked] for these: "timer 600 pasta", "alarm 07:00 [1, 2]". */
class FakeClock(override var zone: ZoneId) : ClockPort {
    val asked = ArrayList<String>()
    var answer: ClockAnswer = ClockAnswer.HandedOver

    override suspend fun timer(seconds: Int, name: String?) = answer.also { asked += "timer $seconds ${name.orEmpty()}".trim() }

    override suspend fun alarm(at: LocalTime, days: List<DayOfWeek>, name: String?) =
        answer.also { asked += "alarm $at${if (days.isEmpty()) "" else " ${days.map { it.value }}"}" }
}
