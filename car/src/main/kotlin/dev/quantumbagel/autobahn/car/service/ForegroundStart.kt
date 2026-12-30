// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.content.pm.ServiceInfo

/** Why Android would not let the projection service start or run in the foreground. */
enum class ForegroundRefusal {
    /**
     * Started while Autobahn was not allowed to start a foreground service (Android 12+:
     * `ForegroundServiceStartNotAllowedException`; before: the background-start `IllegalStateException`).
     */
    NOT_ALLOWED_FROM_BACKGROUND,

    /** Android 14+: the `connectedDevice` type's runtime prerequisite was missing (`SecurityException`). */
    MISSING_PREREQUISITE,

    /** Anything else Android threw. */
    FAILED,
}

/** What starting the service, or putting it in the foreground, came to. */
sealed interface ForegroundOutcome {
    data object Started : ForegroundOutcome

    /** [detail] is the platform's exception class and message, for diagnostics only. */
    data class Refused(val reason: ForegroundRefusal, val detail: String) : ForegroundOutcome
}

/**
 * The two places Android can refuse the projection service, as pure decisions over a platform call (unit-tested with
 * fakes; what a phone really throws, and when, is only observable on a device):
 *
 * - [launch]: `startForegroundService` from the attach activity or the app. Refused when the app may not start a
 *   foreground service at that moment.
 * - [enter]: `startForeground` inside the service, which must run promptly on every start (also the ones that end at
 *   once) or Android ends the app. The type is `connectedDevice` on every supported level (it is the manifest's only
 *   type; on Android 10 to 13 it has no runtime prerequisite). From Android 14 the type needs
 *   `FOREGROUND_SERVICE_CONNECTED_DEVICE` plus one listed prerequisite: the manifest's `CHANGE_NETWORK_STATE` (a normal
 *   permission, so always granted) or USB access to the accessory; a missing one is a `SecurityException`.
 *
 * - [locate]: the same service again, once it is in the foreground, with the type `location` added. Android 10 and later let an app
 *   that isn't on screen see where the phone is only through such a service. From Android 14 it is refused with a `SecurityException` without
 *   the location permission, with location turned off, and when the service was started while Autobahn wasn't in use. It is a
 *   step of its own so that none of this can keep the car from starting: refused, the service stays as it was.
 *   ([Android's rules](https://developer.android.com/develop/background-work/services/fgs/service-types#location), read 2026-12-30.)
 *
 * In AOSP (knowledge, not observed here) a `startForeground` that throws has already cleared the service's
 * "must call startForeground" obligation, so the service may then stop itself without the "did not call
 * startForeground" crash; nothing an app can do avoids that crash if a platform behaves otherwise.
 */
object ForegroundStart {
    /** The service type asked for on every level (minSdk 29: the three-argument `startForeground` exists on all). */
    const val TYPE: Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

    fun launch(start: () -> Unit): ForegroundOutcome = attempt(sdkInt = 0, start)

    fun enter(sdkInt: Int, startForeground: (type: Int) -> Unit): ForegroundOutcome =
        attempt(sdkInt) { startForeground(TYPE) }

    fun locate(sdkInt: Int, startForeground: (type: Int) -> Unit): ForegroundOutcome =
        attempt(sdkInt) { startForeground(TYPE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) }

    private fun attempt(sdkInt: Int, call: () -> Unit): ForegroundOutcome = try {
        call()
        ForegroundOutcome.Started
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException (API 31) extends IllegalStateException, as does the older
        // background-start refusal; the API 31 class is not referenced so this runs on Android 10 and 11 alike.
        ForegroundOutcome.Refused(ForegroundRefusal.NOT_ALLOWED_FROM_BACKGROUND, describe(e))
    } catch (e: SecurityException) {
        val reason = if (sdkInt >= 34) ForegroundRefusal.MISSING_PREREQUISITE else ForegroundRefusal.FAILED
        ForegroundOutcome.Refused(reason, describe(e))
    } catch (e: RuntimeException) {
        ForegroundOutcome.Refused(ForegroundRefusal.FAILED, describe(e))
    }

    private fun describe(e: Throwable): String = "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
}
