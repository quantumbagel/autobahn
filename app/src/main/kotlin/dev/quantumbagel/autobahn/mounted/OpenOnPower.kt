// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.ui.PhonePages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Open Autobahn when charging starts", for a tablet that gets power with the car. Off until the person turns it on; then
 * a receiver while Autobahn runs and a charging job while it does not. Android delivers neither the charger's broadcast nor
 * a start of the device to an app that is not running, and lets no app but the home app open itself, so the rest is a
 * notification. Main thread.
 */
class OpenOnPower(
    private val app: Application,
    private val scope: CoroutineScope,
    private val homeApp: HomeApp,
    private val phone: PhonePages.Phone,
    private val offer: () -> Unit,
) {
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences(FILE, Context.MODE_PRIVATE) }
    private val store = object : ChargeStart.Store {
        override var on: Boolean
            get() = prefs.getBoolean(KEY_ON, false)
            set(value) = prefs.edit { putBoolean(KEY_ON, value) }
        override var dueAt: Long
            get() = prefs.getLong(KEY_DUE, 0)
            set(value) = prefs.edit { putLong(KEY_DUE, value) }
    }
    private val charge = ChargeStart(SystemClock::elapsedRealtime, store)
    private val state = MutableStateFlow(false)
    private var listening = false
    private var inFront = false

    /** This process has heard about the charger. */
    private var heard = false

    /** Whether it is turned on. False until it has been read. */
    val on: StateFlow<Boolean> = state.asStateFlow()

    internal val way: OpenWay
        get() = OpenWay.of(
            homeApp.held, app.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true,
        )

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!state.value) return
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    heard = true
                    schedule(charge.connected())
                    open()
                }

                Intent.ACTION_POWER_DISCONNECTED -> schedule(charge.unplugged())
            }
        }
    }

    /** At every start of the app. */
    fun install() {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) inFront = true
            }

            override fun onActivityPaused(activity: Activity) {
                if (activity is MainActivity) inFront = false
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        scope.launch {
            if (!withContext(Dispatchers.IO) { store.on }) return@launch
            state.value = true
            listen()
            // A restart of the device forgets jobs. One that woke this process must first find when it was due.
            delay(JOB_FIRST_MILLIS)
            val waiting = JOBS.any { scheduler()?.getPendingJob(it) != null }
            if (state.value && !heard && !waiting) schedule(charge.arm(charging()))
        }
    }

    fun set(on: Boolean) {
        store.on = on
        state.value = on
        if (on) {
            listen()
            schedule(charge.arm(charging()))
        } else {
            JOBS.forEach { scheduler()?.cancel(it) }
            if (listening) app.unregisterReceiver(power)
            listening = false
        }
    }

    private fun listen() {
        if (listening) return
        val changes = IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_POWER_DISCONNECTED) }
        ContextCompat.registerReceiver(app, power, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        listening = true
    }

    /** Charging job [id] runs. Returns the opening to wait for, or null when there is nothing to do. */
    internal fun jobRan(id: Int): Job? {
        if (!store.on) return null
        heard = true
        val (started, next) = charge.jobRan()
        schedule(next, running = id)
        return if (started) open() else null
    }

    private fun open(): Job? {
        if (inFront) return null
        return scope.launch {
            if (way == OpenWay.BY_ITSELF) {
                phone.bringToFront()
                delay(PhonePages.REFUSED_MS)
            }
            // Android does not say that it refused, so Autobahn looks whether it is there.
            if (!inFront) offer()
        }
    }

    /** One job waits at a time. Scheduling the number of the one that is [running] would stop it, so it takes the other. */
    private fun schedule(next: Rearm, running: Int? = null) {
        val id = JOBS.first { it != running }
        JOBS.filter { it != id && it != running }.forEach { scheduler()?.cancel(it) }
        val job = JobInfo.Builder(id, ComponentName(app, ChargeStartJob::class.java)).setRequiresCharging(true)
        if (next is Rearm.Later) job.setMinimumLatency(next.delayMs)
        val accepted = try {
            scheduler()?.schedule(job.build()) == JobScheduler.RESULT_SUCCESS
        } catch (_: RuntimeException) {
            // Asked for from a broadcast too, where it would end Autobahn: a missed opening is the lesser harm.
            false
        }
        if (!accepted) Log.w("Autobahn", "Android took no charging job")
    }

    private fun scheduler(): JobScheduler? = app.getSystemService(JobScheduler::class.java)

    private fun charging(): Boolean {
        // The system keeps the last battery report; asking for it registers nothing.
        val now = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (now?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    companion object {
        const val FILE: String = "autobahn-mounted"
        private const val KEY_ON = "open_on_power"
        private const val KEY_DUE = "charge_due"
        private val JOBS = listOf(4301, 4302)
        private const val JOB_FIRST_MILLIS = 10_000L
    }
}

/** Wakes Autobahn while the device charges (see [ChargeStart]). Scheduled only while the setting is on. */
class ChargeStartJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val opening = (application as AutobahnApplication).container.openOnPower.jobRan(params.jobId) ?: return false
        opening.invokeOnCompletion { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
