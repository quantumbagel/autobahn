// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.util.Log
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.port.ClockAnswer
import dev.quantumbagel.autobahn.assistant.port.ClockPort
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's clock app, by Android's intents for it. They tell nothing back. But the phone knows when its next alarm is, whichever app set
 * it, so an alarm can be seen there unless another one comes before it.
 *
 * @param obstacle why the clock app can't be opened now, as a string's id. Android refuses it without a word unless Autobahn is in sight on the phone,
 *   also to somebody who asks in the car.
 */
internal class PhoneClock(private val context: Context, private val obstacle: () -> Int?) : ClockPort {
    override val zone: ZoneId get() = ZoneId.systemDefault()

    override suspend fun timer(seconds: Int, name: String?): ClockAnswer =
        ask(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds), name) ?: ClockAnswer.HandedOver

    override suspend fun alarm(at: LocalTime, days: List<DayOfWeek>, name: String?): ClockAnswer {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, at.hour).putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
        // Android counts the days from Sunday as 1.
        if (days.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days.map { it.value % 7 + 1 }))
        val now = ZonedDateTime.now(zone)
        val next = (0L..7L).map { now.toLocalDate().plusDays(it).atTime(at).atZone(zone) }.first { it > now && (days.isEmpty() || it.dayOfWeek in days) }
        ask(intent, name)?.let { return it }
        val alarms = context.getSystemService(AlarmManager::class.java)
        return withTimeoutOrNull(SEEN_MS) {
            while (alarms.nextAlarmClock?.triggerTime != next.toInstant().toEpochMilli()) delay(100)
            ClockAnswer.Set
        } ?: ClockAnswer.HandedOver
    }

    /** Null: it was handed over. */
    private suspend fun ask(intent: Intent, name: String?): ClockAnswer.No? = withContext(Dispatchers.Main) {
        fun no(why: Int) = ClockAnswer.No(context.getString(why))
        obstacle()?.let { return@withContext no(it) }
        name?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        try {
            context.startActivity(intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "no clock app took it: ${e.javaClass.simpleName}")
            no(R.string.clock_none)
        }
    }

    private companion object {
        const val SEEN_MS = 3_000L
    }
}
