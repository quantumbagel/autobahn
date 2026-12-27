// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.drive.EditGate
import dev.quantumbagel.autobahn.drive.InteractionPolicy
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor

/** Starts another app as its own app; the Android side maps the platform's refusals to a [Result]. */
fun interface AppLauncher {
    enum class Result {
        STARTED,

        /** No launcher activity (the app was uninstalled or disabled since the request). */
        MISSING,

        /** The platform refused to start it (a security exception). */
        REFUSED,
    }

    fun start(packageName: String): Result
}

/**
 * The last step of "Open on this phone" and of a pinned app's shortcut, on the main thread where the app is started.
 * Home checked arbitrary app interaction when the request was made, on its worker; this asks `:vehicle` again at the
 * moment of acting (the car may have started moving in between), starts the same app at most once per [REPEAT_MS]
 * (a double tap, or a repeated callback, is one launch), and returns what happened instead of throwing. Not
 * thread-safe: call from one thread.
 */
class AppLaunchGuard(
    private val interactions: InteractionPolicy,
    private val now: () -> Long,
    private val launcher: AppLauncher,
) {
    constructor(monitor: () -> DrivingMonitor, now: () -> Long, launcher: AppLauncher) :
            this(InteractionPolicy(monitor), now, launcher)

    sealed interface Outcome {
        data object Started : Outcome

        /** The same app was started less than [REPEAT_MS] ago: nothing is done. */
        data object Duplicate : Outcome

        /** `:vehicle` restricts it now; [message] is its own sentence. */
        data class Blocked(val message: String) : Outcome

        data class Missing(val label: String) : Outcome

        data class Refused(val label: String) : Outcome
    }

    private var lastPackage: String? = null
    private var lastAtMs = 0L

    fun launch(effect: HomeEffect.LaunchApp): Outcome {
        val at = now()
        if (effect.packageName == lastPackage && at - lastAtMs < REPEAT_MS) return Outcome.Duplicate
        val gate = interactions.check(Capability.ARBITRARY_APP_INTERACTION)
        if (gate is EditGate.Closed) return Outcome.Blocked(gate.message)
        return when (launcher.start(effect.packageName)) {
            AppLauncher.Result.STARTED -> {
                lastPackage = effect.packageName
                lastAtMs = at
                Outcome.Started
            }

            AppLauncher.Result.MISSING -> Outcome.Missing(effect.label)
            AppLauncher.Result.REFUSED -> Outcome.Refused(effect.label)
        }
    }

    companion object {
        /** Two requests for the same app closer than this are one launch. */
        const val REPEAT_MS: Long = 1_000
    }
}
