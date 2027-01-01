// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.shizuku

import dev.quantumbagel.autobahn.windows.wire.Wire

/**
 * Where the on-device route to the helper stands: starting the companion through Shizuku, with no computer. Plain
 * Kotlin (no Android or Shizuku classes), so every state is tested with a fake [ShizukuGateway]. [ShizukuController]
 * holds the current one; the App windows page shows the way there as stops, with one action per state.
 */
sealed interface ShizukuState {
    /** Not looked at yet (the page just opened). */
    data object Checking : ShizukuState

    /** The Shizuku app is not installed (and no Shizuku service is reachable). */
    data object NotInstalled : ShizukuState

    /** Shizuku is installed but its service is not running. */
    data object NotRunning : ShizukuState

    /** Shizuku runs, but its service is older than [ShizukuRules.MIN_SERVER_VERSION]. */
    data object TooOld : ShizukuState

    /** Shizuku runs as the shell user and has not been asked yet. */
    data object NeedsPermission : ShizukuState

    /** The person said no in Shizuku's dialog; [canAskAgain] is false once Shizuku will not show it again. */
    data class Denied(val canAskAgain: Boolean) : ShizukuState

    /** Shizuku runs as root (uid 0). The companion runs only as the shell user, so nothing is started. */
    data object RunsAsRoot : ShizukuState

    /** Shizuku runs as some other identity than the shell user or root. Nothing is started. */
    data class OtherIdentity(val uid: Int) : ShizukuState

    /** Shizuku runs as the shell user and allows the app: Turn on can start the helper. */
    data object Ready : ShizukuState

    /** Turn on was tapped and the starter is running. */
    data object Starting : ShizukuState

    /** The launcher reported the helper started; waiting for it to connect (App windows then shows Starting, On). */
    data object Started : ShizukuState

    /** The last Turn on did not start the helper. */
    data class Failed(val failure: StartFailure) : ShizukuState
}

/** Why a Turn on did not start the helper. [detail] is technical and only for the page's Details. */
sealed interface StartFailure {
    val detail: String?

    /** The launcher ran and ended with [status] other than 0; [lines] is what it printed. */
    data class HelperExited(val status: Int, val lines: List<String>) : StartFailure {
        override val detail: String? get() = null
    }

    /** The launcher did not end in time. */
    data class TimedOut(val lines: List<String>) : StartFailure {
        override val detail: String? get() = null
    }

    /** Shizuku's service went away before the starter answered. */
    data object ShizukuStopped : StartFailure {
        override val detail: String? get() = null
    }

    /** The starter refused to run anything ([reason] is a `StarterRefusal` name). */
    data class Refused(val reason: String) : StartFailure {
        override val detail: String get() = reason
    }

    /** Shizuku runs, but asking it how it stands went wrong. */
    data class NoAnswer(override val detail: String) : StartFailure

    /** Shizuku could not run the starter at all (bind failed, no answer, a remote error). */
    data class CouldNotRun(override val detail: String) : StartFailure

    /** The launcher said the helper started, but it did not connect within the controller's wait. */
    data object NotConnected : StartFailure {
        override val detail: String? get() = null
    }
}

/** What one run of the starter came back with (from [ShizukuGateway.runStarter]). */
sealed interface StarterOutcome {
    /** The launcher ran and ended with [status] (0: the helper started). */
    data class Ran(val status: Int, val lines: List<String>) : StarterOutcome

    data class TimedOut(val lines: List<String>) : StarterOutcome

    data class Refused(val reason: String) : StarterOutcome

    /** Shizuku's binder died, or the service connection dropped before an answer. */
    data object ShizukuGone : StarterOutcome

    /** Shizuku said the app is not allowed (the grant was taken back). */
    data object NotAllowed : StarterOutcome

    data class Broken(val detail: String) : StarterOutcome
}

/**
 * Everything the controller asks of Shizuku. The real one is [ShizukuClient]; tests use fakes. Every call but
 * [listen], [openShizuku] and [openDownload] may do binder IPC and is made off the main thread. Calls other than [isInstalled] and
 * [binderAlive] may throw a [RuntimeException] when Shizuku's binder dies in between.
 */
interface ShizukuGateway {
    fun isInstalled(): Boolean
    fun binderAlive(): Boolean
    fun isPreV11(): Boolean
    fun serverVersion(): Int
    fun uid(): Int
    fun permissionGranted(): Boolean

    /** Shizuku's `shouldShowRequestPermissionRationale`: true once the person chose "deny and don't ask again". */
    fun permanentlyDenied(): Boolean

    /** Shows Shizuku's own dialog; the answer arrives at [Listener.onPermissionResult]. */
    fun requestPermission()

    /** Binds the starter, calls it once with [apkPath], unbinds and removes it. Blocks; never on the main thread. */
    fun runStarter(apkPath: String): StarterOutcome

    /** Opens the Shizuku app. False when it cannot be opened. Main thread. */
    fun openShizuku(): Boolean

    /** Opens the store's page for Shizuku, or its web site. False when neither can be opened. Main thread. */
    fun openDownload(): Boolean

    /** Starts listening; [AutoCloseable.close] removes every listener again. Callbacks arrive on the main thread. */
    fun listen(listener: Listener): AutoCloseable

    interface Listener {
        fun onBinderReceived()
        fun onBinderDead()
        fun onPermissionResult(granted: Boolean)
    }
}

/** How a look at Shizuku becomes a [ShizukuState]. */
object ShizukuRules {
    /** UserService with a `Context` constructor (the starter's) needs a Shizuku service of API 13 or later. */
    const val MIN_SERVER_VERSION = 13
    const val ROOT_UID = 0

    /**
     * The state Shizuku is in now. Root is decided before the permission, so a rooted Shizuku is never asked for
     * anything. [deniedBefore] is whether the person said no since the page opened.
     */
    fun look(gateway: ShizukuGateway, deniedBefore: Boolean): ShizukuState {
        if (!gateway.binderAlive()) return if (gateway.isInstalled()) ShizukuState.NotRunning else ShizukuState.NotInstalled
        if (gateway.isPreV11() || gateway.serverVersion() < MIN_SERVER_VERSION) return ShizukuState.TooOld
        when (val uid = gateway.uid()) {
            Wire.SHELL_UID -> Unit
            ROOT_UID -> return ShizukuState.RunsAsRoot
            else -> return ShizukuState.OtherIdentity(uid)
        }
        if (gateway.permissionGranted()) return ShizukuState.Ready
        if (gateway.permanentlyDenied()) return ShizukuState.Denied(canAskAgain = false)
        return if (deniedBefore) ShizukuState.Denied(canAskAgain = true) else ShizukuState.NeedsPermission
    }
}
