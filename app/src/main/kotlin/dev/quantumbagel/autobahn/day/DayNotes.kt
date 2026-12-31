// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.day.DayCall

/** The phone's own alarm tone, at the volume of alarms. */
internal class AlarmTone(private val context: Context) : Bell {
    private var player: MediaPlayer? = null

    override fun start() {
        stop()
        val tone = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: return
        val playing = MediaPlayer()
        player = playing
        try {
            playing.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            playing.setDataSource(context, tone)
            playing.isLooping = true
            playing.setOnPreparedListener { if (player === playing) playing.start() }
            playing.prepareAsync()
        } catch (e: Exception) {
            // A tone on a card that is gone. The words are said all the same.
            Log.w("Autobahn", "no alarm tone: ${e.javaClass.simpleName}")
            stop()
        }
    }

    override fun stop() {
        player?.release()
        player = null
    }
}

/**
 * What is due, on the phone, with the buttons that answer it. What it is about is hidden on a lock screen that hides private things.
 * [inFront]: Autobahn is on the phone's screen and shows it there, so Android must not lay the same over it.
 */
internal class PhoneDueNotes(private val context: Context, private val inFront: () -> Boolean) : DueNotes {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var posted = emptySet<Int>()

    override fun show(due: List<DueNow>, sounding: Boolean) {
        val first = due.firstOrNull()
        val now = due.map { it.id }.toSet()
        for (gone in posted - now) manager?.cancel(TAG, gone)
        posted = now
        // It holds the first one up and keeps the phone awake. If Android doesn't let it start, the notification is there without it.
        val held = sounding && first != null && RingService.start(context, note(first, ongoing = true))
        if (!held) RingService.stop(context)
        for (d in due) if (!(held && d === first)) post(d.id, note(d, ongoing = d.ringsForMs != null))
        if (held) manager?.cancel(TAG, first.id)
    }

    override fun leave(missed: DueNow) = post(LEFT + missed.id, note(missed, ongoing = false, over = true))

    fun clearLeft(id: Int) {
        manager?.cancel(TAG, LEFT + id)
    }

    private fun post(id: Int, note: Notification) {
        try {
            manager?.notify(TAG, id, note)
        } catch (e: SecurityException) {
            Log.w("Autobahn", "could not leave a notification: ${e.javaClass.simpleName}")
        }
    }

    private fun note(d: DueNow, ongoing: Boolean, over: Boolean = false): Notification {
        manager?.createNotificationChannel(
            // The sound is Autobahn's own, so that it can stop.
            NotificationChannel(CHANNEL, context.getString(R.string.day_reminders_and_timers), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(true)
            },
        )
        val title = context.getString(if (d.timer) R.string.day_note_timer else R.string.day_note_reminder)
        // The title says already that it is a reminder.
        val words = (d.call as? DayCall.Remind)?.takeIf { !d.call.late }?.reminder?.text ?: d.words
        val quiet = inFront()
        fun build(text: String?) = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_clock).setContentTitle(title).setContentText(text)
            .setCategory(if (d.ringsForMs != null) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .setContentIntent(DayAlarms.openApp(context)).setOngoing(ongoing).setOnlyAlertOnce(true)
            // It is among the notifications, and doesn't come out by itself: only the head of a group may, and this one has none.
            .apply { if (quiet) setGroup(QUIET).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY) }
        return build(words).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(build(null).build()).setAutoCancel(!ongoing).apply {
            if (!(over && d.timer)) {
                addAction(action(d.id, DayReceiver.DONE, if (d.ringsForMs != null) R.string.day_stop else R.string.day_done))
                if (!d.call.late || !d.timer) addAction(action(d.id, DayReceiver.LATER, if (d.timer) R.string.day_more else R.string.day_later))
            }
        }.build()
    }

    private fun action(id: Int, what: String, label: Int): Notification.Action {
        val press = PendingIntent.getBroadcast(
            context, id, Intent(context, DayReceiver::class.java).setAction(what).putExtra(DayReceiver.ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, context.getString(label), press).build()
    }

    companion object {
        private const val CHANNEL = "due"
        private const val TAG = "due"
        private const val QUIET = "quiet"

        /** Apart from what is due now, which a new one with the same number would replace. */
        private const val LEFT = 1_000_000
    }
}

/**
 * Keeps the phone awake and lets it sound while something rings with Autobahn closed. Android allows an app that isn't on the screen to
 * start this only from an exact alarm, and has the kind `systemExempted` for apps that hold that permission.
 */
class RingService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shown = note
        if (shown == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            else startForeground(ID, shown)
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "cannot ring in the foreground: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (awake == null) awake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autobahn:ring")?.apply { acquire(LONGEST_MS) }
        // Stopped before it had started. It had to show its notification first all the same.
        if (over) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        awake?.takeIf { it.isHeld }?.release()
        awake = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 4301
        private const val LONGEST_MS = DayRinger.ALARM_MS + 60_000L
        private var note: Notification? = null
        private var over = true

        /** False where Android doesn't allow it now. */
        internal fun start(context: Context, shown: Notification): Boolean {
            note = shown
            over = false
            return try {
                context.startForegroundService(Intent(context, RingService::class.java)) != null
            } catch (e: RuntimeException) {
                Log.w("Autobahn", "cannot keep the phone awake: ${e.javaClass.simpleName}")
                over = true
                false
            }
        }

        internal fun stop(context: Context) {
            if (over) return
            over = true
            context.stopService(Intent(context, RingService::class.java))
        }
    }
}
