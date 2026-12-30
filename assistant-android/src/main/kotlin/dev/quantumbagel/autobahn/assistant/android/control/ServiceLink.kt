// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.delay

/** How far Android is with Autobahn's accessibility service. */
enum class ServiceState {
    /** The person hasn't turned it on in Android's settings. */
    OFF,

    /** It is on, and Android has a moment to connect it. */
    CONNECTING,
    CONNECTED,

    /**
     * It is on, and Android didn't connect it: an update of Autobahn can leave it like that until the switch was off once. Autobahn can't
     * do that itself. If it disabled its own service for a moment, Android would take the person's permission away.
     */
    STUCK,
}

/**
 * Tells a service that is off from one that is on without being connected. Android's own query names connected ones only, so [listed] is
 * the setting behind the switch.
 */
class ServiceLink(
    private val listed: () -> Boolean,
    private val connected: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private var waitingSince: Long? = null

    @Synchronized
    fun state(): ServiceState = when {
        connected() -> ServiceState.CONNECTED.also { waitingSince = null }
        !listed() -> ServiceState.OFF.also { waitingSince = null }
        now() - (waitingSince ?: now().also { waitingSince = it }) < CONNECTS_MS -> ServiceState.CONNECTING
        else -> ServiceState.STUCK
    }

    /** Why nothing can be done in an app now, for [ServiceState.OFF] and the ones that aren't connected. */
    fun missing(): String = if (state() == ServiceState.OFF) ControlReasons.SERVICE_NOT_ENABLED else NOT_CONNECTED

    /** Looks until Android has connected the service or it is off. Has [repair] try once when it is stuck. True: it helped. */
    suspend fun mend(repair: suspend () -> Boolean): Boolean {
        while (true) when (state()) {
            ServiceState.CONNECTING -> delay(LOOK_MS)
            ServiceState.STUCK -> return repair()
            ServiceState.CONNECTED, ServiceState.OFF -> return false
        }
    }

    companion object {
        /** Android took well under a second on a tablet. */
        const val CONNECTS_MS = 5_000L
        private const val LOOK_MS = 1_000L

        const val NOT_CONNECTED: String =
            "Assisted control is on, but Android didn't connect it, which can happen after an update. " +
                    "In Android's accessibility settings, turn Autobahn off and on again."

        /** Autobahn's own service, for the process. */
        @Volatile
        private var instance: ServiceLink? = null

        fun component(context: Context) = ComponentName(context, AssistedControlService::class.java)

        fun of(context: Context): ServiceLink = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                ServiceLink({ isListed(Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), component(app)) }, { AssistedControlHub.host != null })
            }.also { instance = it }
        }

        /** [setting]: `package/class` for each service, with colons in between; Android shortens the class or doesn't. */
        internal fun isListed(setting: String?, service: ComponentName): Boolean =
            setting.orEmpty().split(':').any { it == service.flattenToString() || it == service.flattenToShortString() }
    }
}
