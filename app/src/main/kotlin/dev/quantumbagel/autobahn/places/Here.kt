// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.NotHere
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** What the person lets Autobahn know of where the phone is. Android is asked, and says nothing when it changes. */
internal class LocationAccess(private val context: Context) {
    val rough: Boolean get() = granted(Manifest.permission.ACCESS_COARSE_LOCATION)

    /** To within a street. Giving it is the yes to remembering the parking spot, so whoever asks for it says that. */
    val precise: Boolean get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    private val mutable = MutableStateFlow(false)

    /** [rough], as it was at the last [refresh]. */
    val allowed: StateFlow<Boolean> = mutable.asStateFlow()

    fun refresh() {
        mutable.value = rough
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** For the weather and what is near. */
        val ROUGH = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)

        /** Android asks for a precise position only together with the rough one, and lets the person choose. */
        val PRECISE = listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

/**
 * The one owner of "here". It looks when it is asked and never otherwise: at the last position the phone knew, if that is fresh enough, else
 * once anew, for a few seconds. Only while Autobahn is on the phone's screen or a car session may look
 * ([dev.quantumbagel.autobahn.car.CarProjection.locating]). Nothing is kept here.
 */
internal class AndroidHere(
    private val context: Context,
    private val access: LocationAccess,
    private val onScreen: () -> Boolean,
    private val inSession: () -> Boolean,
    /** Android's question, while there is a screen in the person's hands to show it on. True once it is allowed. */
    private val ask: () -> (suspend () -> Boolean)?,
) : HerePort {
    /** Asked once in the life of the process. After that the page Setup is the way. */
    private var asked = false

    override suspend fun now(precise: Boolean): Here = look(precise, if (precise) PRECISE_AGE_MS else ROUGH_AGE_MS, LOOK_MS)

    @SuppressLint("MissingPermission") // Looked at first, and one that goes away in between is a SecurityException.
    suspend fun look(precise: Boolean, maxAgeMs: Long, limitMs: Long): Here {
        if (!access.rough && !mayAsk()) return Here.Unknown(NotHere.NOT_ALLOWED)
        if (precise && !access.precise) return Here.Unknown(NotHere.ROUGH_ONLY)
        val manager = context.getSystemService(LocationManager::class.java) ?: return Here.Unknown(NotHere.NO_FIX)
        if (!LocationManagerCompat.isLocationEnabled(manager)) return Here.Unknown(NotHere.OFF)
        if (!onScreen() && !inSession()) return Here.Unknown(NotHere.NOT_NOW)
        return try {
            val last = manager.allProviders.mapNotNull(manager::getLastKnownLocation).filter { it.ageMs() <= maxAgeMs && it.fits(precise) }.minByOrNull { it.ageMs() }
            val found = last ?: provider(manager, precise)?.let { p -> withTimeoutOrNull(limitMs) { manager.current(p) } }?.takeIf { it.fits(precise) }
            found?.let { Here.At(it.latitude, it.longitude, it.accuracy.toDouble(), System.currentTimeMillis() - it.ageMs()) } ?: Here.Unknown(NotHere.NO_FIX)
        } catch (_: SecurityException) {
            Here.Unknown(NotHere.NOT_ALLOWED)
        }
    }

    private suspend fun mayAsk(): Boolean {
        if (asked) return false
        val question = ask() ?: return false
        asked = true
        // The request that needs it doesn't wait for ever. Allowed later, it counts for the next one.
        return withTimeoutOrNull(ASK_MS) { question() } == true
    }

    private fun Location.ageMs() = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000

    /** A spot that is only good to a district is none to walk to. */
    private fun Location.fits(precise: Boolean) = hasAccuracy() && accuracy <= if (precise) PRECISE_M else ROUGH_M

    private fun provider(manager: LocationManager, precise: Boolean): String? = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        if (precise) add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        // Below Android 12 satellites are for those who may be precise.
        if (access.precise) add(LocationManager.GPS_PROVIDER)
    }.firstOrNull { it in manager.allProviders && manager.isProviderEnabled(it) }

    @SuppressLint("MissingPermission")
    private suspend fun LocationManager.current(provider: String): Location? = suspendCancellableCoroutine { waiting ->
        val stop = CancellationSignal()
        waiting.invokeOnCancellation { stop.cancel() }
        LocationManagerCompat.getCurrentLocation(this, provider, stop, Executor { it.run() }) { if (waiting.isActive) waiting.resume(it) }
    }

    private companion object {
        const val ROUGH_AGE_MS = 10 * 60_000L
        const val PRECISE_AGE_MS = 20_000L
        const val LOOK_MS = 8_000L
        const val ASK_MS = 30_000L
        const val PRECISE_M = 60f
        const val ROUGH_M = 10_000f
    }
}
