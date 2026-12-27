// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.shizuku

import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.ModeLabel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The on-device route to the helper: what Shizuku allows now ([state]) and the one action for it. The App windows page
 * and a host's windows can share one, so a start asked for in a window shows on the page too.
 *
 * **The helper never starts by itself.** Only [turnOn], called when the person taps Turn on (or Try again), runs the
 * starter, and only when Shizuku runs as the shell user and allows the app. Nothing here is persisted, scheduled or
 * run in the background: listening ([attach]) and looking ([refresh]) never start anything, allowing in Shizuku's
 * dialog ([allow]) does not either, and after a restart the person taps Turn on again.
 *
 * Confined to [scope] (on the main thread in the app); every gateway call but `listen` and `openShizuku`
 * runs on [io]. A look that was asked for before a start ended never replaces that start's result.
 */
class ShizukuController(
    private val gateway: ShizukuGateway,
    private val apkPath: String,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** How long [ShizukuState.Started] waits for the App windows mode to change before it is [StartFailure.NotConnected]. */
    private val connectWaitMs: Long = CONNECT_WAIT_MS,
) {
    private val _state = MutableStateFlow<ShizukuState>(ShizukuState.Checking)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    /** How many times the starter was run (tests and diagnostics). */
    var startsRequested: Int = 0
        private set

    private var listening: AutoCloseable? = null
    private val attached = LinkedHashSet<Any>()

    @Volatile
    private var deniedBefore = false
    private var look: Job? = null
    private var start: Job? = null
    private var connectWait: Job? = null
    private var mode: ModeLabel = ModeLabel.OFF
    private var modeAtStart: ModeLabel = ModeLabel.OFF

    /** Bumped when a start begins and when it ends; a look asked for in another epoch is dropped. */
    private var epoch = 0

    private val listener = object : ShizukuGateway.Listener {
        override fun onBinderReceived() = refresh()
        override fun onBinderDead() = refresh()
        override fun onPermissionResult(granted: Boolean) {
            deniedBefore = !granted
            refresh()
        }
    }

    /**
     * [who] (the page, a window) shows [state]: listen to Shizuku and look at it. Starts nothing. The reason of a failed
     * start stays until the person comes back from somewhere ([refresh]) or tries again.
     */
    fun attach(who: Any = this) {
        if (!attached.add(who)) return
        if (listening == null) listening = gateway.listen(listener)
        if (_state.value !is ShizukuState.Failed) refresh()
    }

    /**
     * [who] shows it no more; after the last one every listener is removed. A start in progress finishes, waiting for
     * the helper to connect included; nothing new is begun.
     */
    fun detach(who: Any = this) {
        if (!attached.remove(who) || attached.isNotEmpty()) return
        listening?.close()
        listening = null
        look?.cancel()
    }

    /** Look at Shizuku again (the page came back, Shizuku started or stopped). Starts nothing. */
    fun refresh() = lookAgain(replaceStarted = false)

    /** The App windows mode changed (the page passes every change). A start that the helper answered is done. */
    fun onMode(label: ModeLabel) {
        mode = label
        if (_state.value == ShizukuState.Started && label != modeAtStart) {
            connectWait?.cancel()
            lookAgain(replaceStarted = true)
        }
    }

    /** Allow: shows Shizuku's own dialog. Only from [ShizukuState.NeedsPermission] or a denial it may ask again after. */
    fun allow() {
        val s = _state.value
        if (s != ShizukuState.NeedsPermission && !(s is ShizukuState.Denied && s.canAskAgain)) return
        scope.launch {
            val asked = withContext(io) { runCatching { gateway.requestPermission() }.isSuccess }
            if (!asked) refresh()
        }
    }

    /** Opens the Shizuku app (to start it, or to allow the app there). False when it could not be opened. */
    fun openShizuku(): Boolean = runCatching { gateway.openShizuku() }.getOrDefault(false)

    /** Opens where Shizuku can be installed or updated. False when nothing on the phone can open it. */
    fun getShizuku(): Boolean = runCatching { gateway.openDownload() }.getOrDefault(false)

    /** [turnOn], and the state it ends in: started and connected ([ShizukuState.Ready]), or what is in the way. */
    suspend fun turnOnAndSettle(): ShizukuState {
        turnOn()
        start?.join()
        return state.first { it != ShizukuState.Starting && it != ShizukuState.Started }
    }

    /**
     * Turn on (and Try again): looks at Shizuku once more and, only if it is [ShizukuState.Ready], runs the starter.
     * Root, another identity, no permission or no Shizuku show their state instead, and nothing is started.
     */
    fun turnOn() {
        if (start?.isActive == true) return
        look?.cancel()
        connectWait?.cancel()
        epoch++
        start = scope.launch {
            try {
                val now = withContext(io) { safeLook() }
                if (now != ShizukuState.Ready) {
                    _state.value = now
                    return@launch
                }
                if (!EnableGuide.isInstalledApkPath(apkPath)) {
                    _state.value = ShizukuState.Failed(StartFailure.CouldNotRun("not an installed APK path: $apkPath"))
                    return@launch
                }
                modeAtStart = mode
                _state.value = ShizukuState.Starting
                startsRequested++
                val outcome = withContext(io) {
                    try {
                        gateway.runStarter(apkPath)
                    } catch (e: RuntimeException) {
                        if (runCatching { gateway.binderAlive() }.getOrDefault(false)) StarterOutcome.Broken(e.toString())
                        else StarterOutcome.ShizukuGone
                    }
                }
                _state.value = when (outcome) {
                    is StarterOutcome.Ran ->
                        if (outcome.status == 0) ShizukuState.Started
                        else ShizukuState.Failed(StartFailure.HelperExited(outcome.status, outcome.lines))

                    is StarterOutcome.TimedOut -> ShizukuState.Failed(StartFailure.TimedOut(outcome.lines))
                    is StarterOutcome.Refused -> ShizukuState.Failed(StartFailure.Refused(outcome.reason))
                    StarterOutcome.ShizukuGone -> ShizukuState.Failed(StartFailure.ShizukuStopped)
                    // The grant was taken back: show what Shizuku says now (Allow again, or open Shizuku).
                    StarterOutcome.NotAllowed -> withContext(io) { safeLook() }
                    is StarterOutcome.Broken -> ShizukuState.Failed(StartFailure.CouldNotRun(outcome.detail))
                }
                if (_state.value == ShizukuState.Started) {
                    if (mode != modeAtStart) {
                        // The helper usually connects before the launcher returns: the mode has already moved on.
                        _state.value = withContext(io) { safeLook() }
                    } else {
                        connectWait = scope.launch {
                            delay(connectWaitMs)
                            if (_state.value == ShizukuState.Started) {
                                _state.value = ShizukuState.Failed(StartFailure.NotConnected)
                            }
                        }
                    }
                }
            } finally {
                epoch++
            }
        }
    }

    private fun lookAgain(replaceStarted: Boolean) {
        val asked = epoch
        if (start?.isActive == true) return
        look?.cancel()
        look = scope.launch {
            val now = withContext(io) { safeLook() }
            if (asked != epoch || start?.isActive == true) return@launch
            if (_state.value == ShizukuState.Started && !replaceStarted) return@launch
            _state.value = now
        }
    }

    private fun safeLook(): ShizukuState = try {
        ShizukuRules.look(gateway, deniedBefore)
    } catch (e: RuntimeException) {
        // Shizuku's calls throw when its binder died between two of them.
        if (runCatching { gateway.binderAlive() }.getOrDefault(false)) {
            ShizukuState.Failed(StartFailure.CouldNotRun(e.toString()))
        } else {
            ShizukuState.NotRunning
        }
    }

    companion object {
        const val CONNECT_WAIT_MS = 20_000L
    }
}
