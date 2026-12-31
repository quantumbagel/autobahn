// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.content.edit
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.assistant.day.ClockAnswer
import dev.quantumbagel.autobahn.assistant.day.ClockApp
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayDevice
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.DayState
import dev.quantumbagel.autobahn.assistant.day.KeptFile
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.Moment
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.banners.Spoken
import dev.quantumbagel.autobahn.banners.TalkActivity
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer

/**
 * The timers, reminders and lists of this phone, whether or not the assistant is on: their files, Android's alarm for the next one, and what
 * rings. Building it reads nothing.
 */
class DayOnPhone internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    /** The driving monitor's. */
    private val monitorDispatcher: CoroutineDispatcher,
    private val monitor: DrivingMonitor,
    say: suspend (String, Boolean) -> Spoken,
    talk: Flow<TalkActivity>,
    calls: Flow<Boolean>,
    /** A car display runs. */
    private val inCar: () -> Boolean,
    /** Returns once the car's display can show something, or is gone. */
    private val carOpened: suspend () -> Unit,
    /** The assistant was last asked from the car display. */
    private val askedOnCar: () -> Boolean,
    /** Autobahn is in front on the phone, and the person can answer Android there. */
    private val inFront: () -> Boolean,
    /** The panel with Stop can be seen on the phone: only Home has it, not the settings or the first steps. */
    private val panelShown: () -> Boolean,
    private val locked: () -> Boolean,
    private val askNotifications: () -> Unit,
    live: () -> Boolean,
    journal: Journal = Journal(),
) {
    val permissions = DayPermissions(context)
    private val said by lazy { context.getSharedPreferences("day", Context.MODE_PRIVATE) }

    private val device = object : DayDevice {
        override val hour24 get() = DateFormat.is24HourFormat(context)
        override val inCar get() = this@DayOnPhone.inCar()
        override val onCar get() = inCar && askedOnCar()

        override fun waits() {
            if (!onCar && inFront() && !permissions.notifications) scope.launchKept { askNotifications() }
        }

        /** Each once, until it was allowed again: what can only be changed on the phone is no use to hear every time in the car. */
        override fun trouble(): String? {
            if (once("exact", permissions.exactAlarms)) return context.getString(R.string.day_trouble_exact)
            if (once("notifications", permissions.notifications)) return context.getString(R.string.day_trouble_notifications)
            return if (!onCar && permissions.alarmsMuted) context.getString(R.string.day_trouble_muted) else null
        }

        private fun once(what: String, fine: Boolean): Boolean {
            val before = said.getBoolean(what, false)
            if (before == !fine) return false
            said.edit { putBoolean(what, !fine) }
            return !fine
        }

        override suspend fun share(title: String, text: String): Boolean = withContext(Dispatchers.Main) { inFront() && shareText(context, title, text) }
    }

    private fun kept(name: String) = context.filesDir.toPath().resolve("$DIR/$name")

    val day: Day by lazy {
        Day(
            DayBook(KeptFile(kept("time.json"), DayState.serializer(), DayState()), ::moment, DayAlarms(context)),
            ListBook(KeptFile(kept("lists.json"), ListSerializer(DayList.serializer()), emptyList()), System::currentTimeMillis),
            ::moment, device, ClockApp(::alarm),
        )
    }

    private val notes = PhoneDueNotes(context) { inFront() && panelShown() }
    internal val ringer: DayRinger by lazy {
        DayRinger(scope, Dispatchers.IO, day, say, inCar, talk, calls, AlarmTone(context), notes, SystemClock::elapsedRealtime, journal)
    }

    private val boot: String? by lazy {
        // With the model: a phone set up from this one counts its own starts, and may be at the same number.
        runCatching { "boot-${Build.MODEL}-${Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)}" }.getOrNull()
    }

    private fun moment() = Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot, ZoneId.systemDefault())

    private val events by lazy {
        DayEvents(day.book, monitor, Dispatchers.IO, live) { calls ->
            // One that comes as the car connects waits for its display and its speakers.
            carOpened()
            withContext(Dispatchers.Main.immediate) { ringer.tell(calls) }
        }
    }

    /** Called once from `Application.onCreate`. Reads its files on a worker. */
    fun start() {
        scope.launchKept(Dispatchers.IO) {
            wake()
            withContext(Dispatchers.Main.immediate) { ringer.start() }
            day.lists.view()
            withContext(monitorDispatcher) { events.follow() }
        }
    }

    /** Tells what is due by now and sets the next alarm: at its moment, at a start, and after the clock or the time zone changed. */
    suspend fun wake() {
        val due = withContext(Dispatchers.IO) { day.book.due() }
        withContext(Dispatchers.Main.immediate) { ringer.tell(due) }
    }

    /** A button of a notification. */
    internal suspend fun answered(id: Int, later: Boolean) = withContext(Dispatchers.Main.immediate) {
        notes.clearLeft(id)
        if (later) ringer.later(id) else ringer.done(id)
    }

    /**
     * Android's intent for clock apps tells nothing back. But the phone knows when its next alarm is, whichever app set it, so what was asked
     * for can be seen there, unless something else rings before it.
     */
    private suspend fun alarm(hour: Int, minute: Int, days: List<Int>): ClockAnswer = withContext(Dispatchers.Main) {
        fun no(why: Int) = ClockAnswer.No(context.getString(why))
        if (device.onCar) return@withContext no(R.string.day_clock_in_car)
        if (locked()) return@withContext no(R.string.day_clock_locked)
        if (!inFront()) return@withContext no(R.string.day_clock_behind)
        val ask = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android counts the days from Sunday as 1.
        if (days.isNotEmpty()) ask.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days.map { it % 7 + 1 }))
        try {
            context.startActivity(ask)
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "no clock app took the alarm: ${e.javaClass.simpleName}")
            return@withContext no(R.string.day_clock_none)
        }
        val now = moment().local
        val next = generateSequence(now.toLocalDate()) { it.plusDays(1) }.filter { days.isEmpty() || it.dayOfWeek.value in days }
            .map { it.atTime(LocalTime.of(hour, minute)) }.first { it.isAfter(now) }.let(moment()::wall)
        val alarms = context.getSystemService(AlarmManager::class.java)
        val seen = withTimeoutOrNull(CLOCK_MS) {
            while (alarms?.nextAlarmClock?.triggerTime != next) delay(100)
            true
        }
        if (seen == true) ClockAnswer.Set else ClockAnswer.HandedOver
    }

    /** Where notifications are turned on once Android asks no more. */
    internal fun openNotificationSettings(from: Context) {
        try {
            from.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "no notification settings: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val CLOCK_MS = 3_000L

        /** Under the app's files. All of it goes to a new phone (`data_extraction_rules.xml`), so nothing that must stay here belongs in it. */
        const val DIR: String = "day"

        /** Android's share sheet, over the screen that is in front. */
        fun shareText(context: Context, title: String, text: String): Boolean = try {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "could not offer to share: ${e.javaClass.simpleName}")
            false
        }
    }
}
