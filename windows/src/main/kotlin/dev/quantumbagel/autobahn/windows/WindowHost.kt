// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import dev.quantumbagel.autobahn.windows.companion.RequestRules
import dev.quantumbagel.autobahn.windows.lane.SerialLane
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.GenerationGate
import dev.quantumbagel.autobahn.windows.pane.GestureRules
import dev.quantumbagel.autobahn.windows.pane.PaneDeadlines
import dev.quantumbagel.autobahn.windows.pane.PaneDisplays
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.DeclineLimiter
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.WireGeneration
import dev.quantumbagel.autobahn.windows.wire.Capability
import dev.quantumbagel.autobahn.windows.wire.IWindowsCompanion
import dev.quantumbagel.autobahn.windows.wire.IWindowsHostEvents
import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.LockBar
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import dev.quantumbagel.autobahn.windows.wire.Wire
import java.io.InputStream
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The app to show in a pane: a package's launcher activity, or [className] of it. [label] is for the placeholder. */
data class PaneTarget(val packageName: String, val className: String? = null, val label: CharSequence? = null)

/** What the companion reports about itself (for diagnostics and the leak test). */
data class LiveCounts(
    val displays: Int,
    val panes: Int,
    val tasksOnDisplays: Int,
    /** Tasks that were ever on one of the companion's displays and still exist anywhere; -1 if unknown. */
    val launchedTasksAlive: Int,
    val refusedCalls: Int,
    val staleRequests: Int,
    /** Events the companion had to drop because no app was connected (0 from a companion before protocol 2). */
    val eventsDropped: Int = 0,
    /** Opens, touches, Back, focus and moves the companion's target policy refused (0 before companion 1.3.0). */
    val refusedTargets: Int = 0,
    /** Touch gestures per pane id, as the companion counted them (protocol 3). */
    val input: Map<Int, InputCounts> = emptyMap(),
    /** 1 px relayouts the companion applied after a task move because input still listed the app on the old display. */
    val relayouts: Int = 0,
    /** `dumpsys input` runs of the companion, and those that failed or were killed at their timeout. */
    val dumps: Int = 0,
    val dumpFailures: Int = 0,
    /** Foreign tasks the companion could not remove after its retries. */
    val evictionFailures: Int = 0,
)

/**
 * What became of one pane's touch gestures (a touch-down to its up or cancel) in the companion. Every gesture it
 * received is in one bucket: [delivered] (down and up confirmed by the input dispatcher), [declined] by reason (not
 * delivered at all: settling, no target, backlog, denied surface, not interactive), [abandoned] (the down reached the
 * app but the gesture was ended with a cancel: a resize, the gate closing, the pane closing, a lost up), or still
 * [inFlight]. So `delivered + declined + abandoned + inFlight == forwarded` always ([isConsistent]). Gestures the app
 * itself declined before sending them are reported as `PaneNotice.InputDeclined`, not here.
 */
data class InputCounts(
    val forwarded: Int,
    val delivered: Int,
    val declined: Map<dev.quantumbagel.autobahn.windows.pane.DeclineReason, Int>,
    val abandoned: Int,
    val inFlight: Int,
) {
    val declinedTotal: Int get() = declined.values.sum()
    val isConsistent: Boolean get() = delivered + declinedTotal + abandoned + inFlight == forwarded

    /** The counts since [before] (a test's window). */
    operator fun minus(before: InputCounts): InputCounts = InputCounts(
        forwarded - before.forwarded,
        delivered - before.delivered,
        (declined.keys + before.declined.keys).associateWith { (declined[it] ?: 0) - (before.declined[it] ?: 0) },
        abandoned - before.abandoned,
        inFlight - before.inFlight,
    )

    companion object {
        val NONE = InputCounts(0, 0, emptyMap(), 0, 0)
    }
}

/**
 * The app's side of App windows: whether the mode is on ([mode]), the connection to the companion, and the panes.
 * One per process ([get]). Thread-safe; pane bookkeeping happens on the main thread. Each pane's companion calls and
 * its touches go out on that pane's own lane, in the order made (a resize before the touches that follow it), so one
 * pane's slow call never delays another pane; touches are one-way calls, and a full lane drops whole gestures.
 */
class WindowHost private constructor(private val appContext: Context) {
    private val state = MutableStateFlow<ModeState>(ModeState.Off)

    /** Off, Connecting, On, Lost or Unsupported. Off is the default: nothing is started by the app. */
    val mode: StateFlow<ModeState> = state.asStateFlow()

    /** How to turn the mode on for this install, with the real APK path. */
    val guide: EnableGuide get() = EnableGuide.from(appContext)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "windows-host").apply { isDaemon = true } }
    private val laneThreads =
        Executors.newCachedThreadPool { r -> Thread(r, "windows-host-pane").apply { isDaemon = true } }
    private val lanes = java.util.concurrent.ConcurrentHashMap<Int, SerialLane>()

    private fun laneOf(paneId: Int): SerialLane = lanes.getOrPut(paneId) {
        SerialLane(laneThreads, GestureRules.HOST_QUEUE) { e -> Log.w(TAG, "pane $paneId: $e") }
    }

    internal val displays = PaneDisplays()
    private val gate = GenerationGate()
    private val sessions = HashMap<Int, PaneSession>()
    private val ownership = PaneOwnership<PaneOwner>()
    private val launches = AtomicInteger()
    private val _notices = MutableSharedFlow<PaneNotice>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * How long each stage of a pane may take before its one automatic retry, then [PaneState.Failed] with a typed
     * [PaneState.Failed.failure]. Read when a stage starts; main thread.
     */
    var paneDeadlines: PaneDeadlines = PaneDeadlines()

    /** Every [PaneNotice] (handovers, ignored misuse, retries), hot and without replay. Main thread. */
    val notices: SharedFlow<PaneNotice> = _notices.asSharedFlow()

    /** Views that bound an older generation than the one shown, ignored instead of thrown. Main thread. */
    val olderGenerationsIgnored: Int get() = ownership.olderIgnored

    /** Panes moved to another view without starting their app again, and moved back. Main thread. */
    val handovers: Int get() = ownership.handovers
    val handbacks: Int get() = ownership.handbacks

    /** Automatic retries made by panes (at most one per generation). Main thread. */
    var automaticRetries: Int = 0
        private set

    @Volatile
    private var companion: IWindowsCompanion? = null

    @Volatile
    private var stopRequested = false

    @Volatile
    private var companionPid = -1

    /** Gestures dropped on this side because the pane's lane was full (never sent to the companion). Main thread. */
    var gesturesDroppedHere: Int = 0
        private set

    /** Panes taken back by a new activity's view after a recreation, and those closed when none came in time. */
    val reattached: Int get() = ownership.reattached
    var reattachExpired: Int = 0
        private set

    /** Panes the host keeps while no view shows them (`AppPane(keepWhenReleased = …)`). */
    val keptOutOfSight: StateFlow<Int> get() = kept.asStateFlow()
    private val kept = MutableStateFlow(0)

    /** How many pane opens were sent to a companion (0 while the mode is off). */
    val launchRequests: Int get() = launches.get()

    /** Late events from a replaced or closed pane generation that were dropped. Main thread. */
    val staleEventsIgnored: Int get() = gate.staleDropped

    /** The connected companion's process id, or -1. */
    val companionProcessId: Int get() = companionPid

    /** Asks the companion to release everything and end. The mode becomes [ModeState.Off]. */
    fun stopCompanion() {
        val c = companion ?: run {
            if (state.value !is ModeState.On) state.value = ModeState.Off
            return
        }
        stopRequested = true
        worker.execute {
            try {
                c.exit()
            } catch (_: RemoteException) {
                // Already gone.
            }
        }
        disconnect(ModeState.Off, "App windows were turned off")
    }

    /**
     * Has the companion connect this app's own accessibility service [service] again, when Android left it half connected after an update.
     * It turns on nothing that the person didn't. False: no companion, or it didn't help. Takes seconds: never on the main thread.
     */
    fun reconnectAccessibility(service: ComponentName): Boolean = try {
        companion?.reconnectAccessibility(service.flattenToString()) == true
    } catch (e: RemoteException) {
        Log.w(TAG, "accessibility service: $e")
        false
    } catch (e: RuntimeException) {
        Log.w(TAG, "accessibility service: $e")
        false
    }

    /**
     * What the phone's apps play, as 16-bit PCM for the car. Until it is closed the phone's own speaker is silent. Blocks;
     * not on the main thread. Music stays off the Bluetooth of the car at [carBluetooth] meanwhile. Null: no companion, or this Android doesn't let it.
     */
    fun carSound(sampleRate: Int, channels: Int, carBluetooth: String? = null): InputStream? = try {
        companion?.carSound(sampleRate, channels, carBluetooth)?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
    } catch (e: RemoteException) {
        Log.w(TAG, "car sound: $e")
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "car sound: $e")
        null
    }

    /** The companion's word about the connected car: whether its windows' apps go on, and what keeps the phone closed beyond its lock. */
    data class LockWord(val state: WhileLocked, val bar: LockBar)

    private val word = MutableStateFlow<LockWord?>(null)

    /** The latest one about the car of the last [carConnected]. Null: no companion, no car, or it hasn't answered yet. */
    val lockWord: StateFlow<LockWord?> = word.asStateFlow()

    private val lockState = MutableStateFlow(WhileLocked.OFF)

    /** Whether the apps in the car's windows go on while the phone is locked: [LockWord.state] while there is one. */
    val whileLocked: StateFlow<WhileLocked> = lockState.asStateFlow()

    /** A connected car: its display by name, what the person lets it do, and the number of this word to the companion. */
    private data class Car(val display: String, val may: CarMay, val call: Int)

    @Volatile
    private var car: Car? = null
    private val calls = java.util.concurrent.atomic.AtomicInteger()

    /**
     * A car is connected whose picture is this app's own display named [display], and [may] is what the person lets it do while the
     * phone is locked. Null: no car is, any more. It holds for panes shown with `onCar`. The companion decides, and [lockWord] says so. Any thread.
     */
    fun carConnected(display: String?, may: CarMay = CarMay.STOP_WITH_THE_LOCK) {
        val next = display?.let { Car(it, may, calls.incrementAndGet()) }
        synchronized(word) {
            // The same car, of which the person changed their mind, stays as it is until the companion answers.
            if (next == null || car == null) say(null)
            car = next
        }
        tell(next)
    }

    private fun say(next: LockWord?) {
        word.value = next
        lockState.value = next?.state ?: WhileLocked.OFF
    }

    /** Each call is told by itself: null in between two cars is what makes the second one start from nothing. */
    private fun tell(car: Car?) = worker.execute {
        try {
            companion?.carConnected(car?.display, car?.may?.name, car?.call ?: 0)
        } catch (e: RemoteException) {
            Log.w(TAG, "car connected: $e")
        } catch (e: RuntimeException) {
            // Its gate isn't open yet: told again once it is.
            Log.w(TAG, "car connected: $e")
        }
    }

    /** Asks the companion for its live counts. Blocks; not on the main thread. Null when not connected. */
    fun liveCounts(): LiveCounts? {
        val c = companion ?: return null
        return try {
            val b = c.liveCounts()
            LiveCounts(
                b.getInt(Wire.KEY_DISPLAYS),
                b.getInt(Wire.KEY_PANES),
                b.getInt(Wire.KEY_TASKS_ON_DISPLAYS),
                b.getInt(Wire.KEY_LAUNCHED_TASKS_ALIVE),
                b.getInt(Wire.KEY_REFUSED_CALLS),
                b.getInt(Wire.KEY_STALE_REQUESTS),
                b.getInt(Wire.KEY_EVENTS_DROPPED),
                b.getInt(Wire.KEY_REFUSED_TARGETS),
                inputCounts(b.getBundle(Wire.KEY_INPUT_COUNTS)),
                b.getInt(Wire.KEY_RELAYOUTS),
                b.getInt(Wire.KEY_DUMPS),
                b.getInt(Wire.KEY_DUMP_FAILURES),
                b.getInt(Wire.KEY_EVICTION_FAILURES),
            )
        } catch (_: RemoteException) {
            null
        }
    }

    private fun inputCounts(b: Bundle?): Map<Int, InputCounts> {
        b ?: return emptyMap()
        return b.keySet().mapNotNull { k ->
            val id = k.toIntOrNull() ?: return@mapNotNull null
            val p = b.getBundle(k) ?: return@mapNotNull null
            val declined = p.keySet().filter { it.startsWith(Wire.KEY_DECLINED_PREFIX) }.mapNotNull { key ->
                val reason = DeclineReason.entries.firstOrNull { it.name == key.removePrefix(Wire.KEY_DECLINED_PREFIX) }
                reason?.let { it to p.getInt(key) }
            }.toMap()
            id to InputCounts(
                p.getInt(Wire.KEY_FORWARDED), p.getInt(Wire.KEY_DELIVERED), declined,
                p.getInt(Wire.KEY_ABANDONED), p.getInt(Wire.KEY_IN_FLIGHT),
            )
        }.toMap()
    }

    /** The companion's gesture counts of pane [paneId] ([InputCounts]); blocks, not on the main thread. */
    fun inputCounts(paneId: Int): InputCounts? = liveCounts()?.let { it.input[paneId] ?: InputCounts.NONE }

    /** The companion's binder while connected (for the caller-check test, which hands it to another uid). */
    internal fun companionBinder(): IBinder? = companion?.asBinder()

    /** An app was installed, updated or removed: its name and icon in panes are looked up again. Null: all of them. */
    fun appChanged(packageName: String?) = AppPaneView.forgetIdentity(packageName)

    /**
     * The display the app of pane [paneId] runs on, while [generation] is the one shown and its app was seen there. Null
     * otherwise. Any thread.
     */
    fun displayOf(paneId: Int, generation: Int): Int? = if (isOn()) displays.of(paneId, generation) else null

    /** Moves the task shown in one pane to another pane. Main thread. */
    fun moveTask(fromPaneId: Int, toPaneId: Int) {
        val from = sessions[fromPaneId] ?: return
        val to = sessions[toPaneId] ?: return
        val toWire = to.wireGeneration
        call(from, "move") { s, wire -> s.moveTask(from.paneId, wire, to.paneId, toWire) }
    }

    // ------------------------------------------------------------------------------------------------ handshake

    /** Called by [CompanionProvider] on a binder thread with the caller's uid. */
    internal fun onHello(callingUid: Int, method: String, extras: Bundle?): Bundle {
        if (method != Wire.METHOD_HELLO || extras == null) return refusal("unknown method", exit = false)
        val binder = extras.getBinder(Wire.KEY_COMPANION)
        val missingNames = extras.getStringArray(Wire.KEY_MISSING).orEmpty()
        val missingReasons = extras.getStringArray(Wire.KEY_MISSING_REASONS).orEmpty()
        val hello = CompanionHello(
            callerUid = callingUid,
            protocol = extras.getInt(Wire.KEY_PROTOCOL, -1),
            version = extras.getString(Wire.KEY_VERSION),
            apkPath = extras.getString(Wire.KEY_APK),
            sdk = extras.getInt(Wire.KEY_SDK, -1),
            capabilities = Capability.parse(extras.getStringArray(Wire.KEY_CAPABILITIES).orEmpty().asList()),
            missing = missingNames.indices.associate { missingNames[it] to missingReasons.getOrElse(it) { "" } },
            hasBinder = binder != null,
        )
        // A refused caller that is not the shell never changes what the owner sees.
        if (callingUid != Wire.SHELL_UID) return refusal("not the shell user", exit = false)
        state.value = ModeState.Connecting
        return when (val verdict = VersionCheck.evaluate(hello, appContext.applicationInfo.sourceDir)) {
            is HelloVerdict.Refuse -> {
                Log.w(TAG, "companion refused: ${verdict.reason}")
                disconnect(verdict.state, verdict.reason)
                refusal(verdict.reason, verdict.exit)
            }

            is HelloVerdict.Accept -> {
                val c = IWindowsCompanion.Stub.asInterface(binder)
                try {
                    binder!!.linkToDeath({ onCompanionDied(binder) }, 0)
                } catch (_: RemoteException) {
                    state.value =
                        ModeState.Lost(LostReason.CompanionStopped("the helper ended during the handshake"))
                    return refusal("ended", exit = false)
                }
                stopRequested = false
                companion = c
                companionPid = extras.getInt(Wire.KEY_PID, -1)
                // Not On yet: this reply has not reached the companion, which only takes calls and has somewhere to
                // send events once it has. On comes with its onCompanionReady (or the first call it answers).
                pendingOn = ModeState.On(verdict.version, verdict.capabilities)
                awaitReady(c, pendingOn!!)
                Log.i(TAG, "companion ${verdict.version} accepted (pid $companionPid): ${verdict.capabilities}")
                Bundle().apply {
                    putBoolean(Wire.KEY_ACCEPTED, true)
                    putBinder(Wire.KEY_EVENTS, events)
                }
            }
        }
    }

    @Volatile
    private var pendingOn: ModeState.On? = null

    /** The companion finished its side of the handshake: the mode is on, and pane requests can go out. */
    private fun companionReady(c: IWindowsCompanion, how: String) {
        val on = synchronized(this) {
            if (companion !== c) return
            pendingOn?.also { pendingOn = null }
        } ?: return
        state.value = on
        car?.let(::tell)
        Log.i(TAG, "companion ${on.companionVersion} connected (pid $companionPid, $how): ${on.capabilities}")
    }

    /**
     * A ready that was lost must not leave the mode in Connecting: [info] is retried until the companion answers it (it answers only once its side is done).
     */
    private fun awaitReady(c: IWindowsCompanion, on: ModeState.On) {
        val deadline = android.os.SystemClock.uptimeMillis() + READY_TIMEOUT_MS
        fun attempt() {
            if (companion !== c || pendingOn !== on) return
            val answered = try {
                c.info()
                true
            } catch (_: SecurityException) {
                false // its gate is not open yet
            } catch (_: RemoteException) {
                return
            }
            when {
                answered -> companionReady(c, "answered")
                android.os.SystemClock.uptimeMillis() > deadline -> disconnect(
                    ModeState.Lost(LostReason.HandshakeFailed("the helper did not finish connecting")),
                    "the companion did not finish connecting",
                )

                else -> main.postDelayed({ worker.execute { attempt() } }, READY_POLL_MS)
            }
        }
        main.postDelayed({ worker.execute { attempt() } }, READY_GRACE_MS)
    }

    private fun refusal(reason: String, exit: Boolean) = Bundle().apply {
        putBoolean(Wire.KEY_ACCEPTED, false)
        putString(Wire.KEY_ERROR, reason)
        putBoolean(Wire.KEY_EXIT, exit)
    }

    private fun onCompanionDied(binder: IBinder) {
        if (companion?.asBinder() !== binder) return
        val next =
            if (stopRequested) ModeState.Off else ModeState.Lost(LostReason.CompanionStopped("the helper process ended"))
        disconnect(next, "the companion stopped")
    }

    private fun disconnect(next: ModeState, paneReason: String) {
        companion = null
        pendingOn = null
        companionPid = -1
        synchronized(word) { say(null) }
        state.value = next
        main.post { for (s in sessions.values.toList()) s.companionGone(paneReason) }
    }

    /** Events from the companion. Only the shell uid is listened to. */
    private val events = object : IWindowsHostEvents.Stub() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != INTERFACE_TRANSACTION && Binder.getCallingUid() != Wire.SHELL_UID) return true
            return super.onTransact(code, data, reply, flags)
        }

        override fun onPaneEvent(paneId: Int, generation: Int, kind: Int, data: Bundle?) {
            val copy = data ?: Bundle()
            main.post {
                if (!gate.admit(paneId, generation)) {
                    Log.d(TAG, "ignored late event $kind for pane $paneId attempt $generation")
                    return@post
                }
                sessions[paneId]?.onCompanionEvent(kind, copy)
            }
        }

        override fun onCompanionReady() {
            val c = companion ?: return
            companionReady(c, "ready")
        }

        override fun onWhileLocked(state: String?, bar: String?, call: Int) {
            val said = LockWord(
                WhileLocked.entries.firstOrNull { it.name == state } ?: WhileLocked.OFF,
                LockBar.entries.firstOrNull { it.name == bar } ?: LockBar.UNREADABLE,
            )
            // A late one is about a car that is gone, or about what it may do no more.
            synchronized(word) { if (car?.call == call) say(said) }
        }

        override fun onCompanionExiting(reason: String?) {
            Log.i(TAG, "companion exiting: $reason")
            if (!stopRequested) {
                disconnect(
                    ModeState.Lost(LostReason.CompanionStopped(reason ?: "the helper stopped")),
                    "the companion stopped"
                )
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ panes

    /** What [attach] did. */
    internal sealed interface Attached {
        val session: PaneSession?

        /** A new session (the first request goes out with the owner's surface). */
        data class Opened(override val session: PaneSession) : Attached

        /** The owner already shows this session. */
        data class Same(override val session: PaneSession) : Attached

        /** The session moved here from another view; the app was not started again. */
        data class HandedOver(override val session: PaneSession) : Attached

        /** Misuse, ignored and reported to [owner] as a [PaneNotice]: nothing to show here. */
        data object Ignored : Attached {
            override val session: PaneSession? get() = null
        }
    }

    /**
     * [owner] wants to show generation [generation] of pane [paneId] (main thread). Never throws: a newer generation
     * replaces the older one, the same generation from another view is handed over, an older one is ignored (see
     * [PaneOwnership]). Misuse is reported as a [PaneNotice] and counted.
     */
    internal fun attach(owner: PaneOwner, paneId: Int, generation: Int, target: PaneTarget): Attached {
        checkMain()
        if (paneId < 0 || generation !in 0..WireGeneration.MAX_GENERATION) {
            notice(owner, PaneNotice.InvalidBinding(paneId, generation, "pane id $paneId, generation $generation"))
            return Attached.Ignored
        }
        val existing = sessions[paneId]?.takeIf { !it.isFinished && it.generation == generation }
        return when (val a = ownership.attach(paneId, generation, owner)) {
            is PaneOwnership.Attach.Open -> {
                val old = sessions[paneId]
                if (old != null && !old.isFinished) {
                    old.replaced()
                    val notice = PaneNotice.Replaced(paneId, old.generation, generation)
                    for (v in a.displaced) v.shownElsewhere(notice)
                    emitNotice(notice)
                }
                val session = PaneSession(this, paneId, generation, target, owner)
                gate.open(paneId, session.wireGeneration)
                sessions[paneId] = session
                countKept()
                Attached.Opened(session)
            }

            PaneOwnership.Attach.AlreadyHeld -> existing?.let { Attached.Same(it) } ?: Attached.Ignored

            is PaneOwnership.Attach.HandOver -> {
                val session = existing ?: return Attached.Ignored
                session.moveTo(owner)
                val notice = PaneNotice.HandedOver(paneId, generation)
                a.from.shownElsewhere(notice)
                owner.onNotice(notice)
                emitNotice(notice)
                Log.i(TAG, "pane $paneId/$generation handed over to another view")
                Attached.HandedOver(session)
            }

            is PaneOwnership.Attach.Resume -> {
                val session = existing ?: return Attached.Ignored
                session.moveTo(owner)
                val notice = PaneNotice.Reattached(paneId, generation)
                owner.onNotice(notice)
                emitNotice(notice)
                Log.i(TAG, "pane $paneId/$generation taken back by a new view")
                countKept()
                Attached.HandedOver(session)
            }

            is PaneOwnership.Attach.IgnoreOlder -> {
                val notice = PaneNotice.OlderGenerationIgnored(paneId, generation, a.current)
                Log.w(TAG, "pane $paneId: generation $generation ignored, generation ${a.current} is shown")
                owner.shownElsewhere(notice)
                emitNotice(notice)
                Attached.Ignored
            }
        }
    }

    /**
     * [owner] lets go of [session] (released, or bound to something else). The pane goes back to the view that showed it
     * before, if one still waits for it; otherwise it is closed.
     */
    internal fun detach(owner: PaneOwner, session: PaneSession) {
        checkMain()
        when (val r = ownership.release(session.paneId, session.generation, owner)) {
            is PaneOwnership.Release.HandBack -> if (!session.isFinished) {
                session.moveTo(r.to)
                val notice = PaneNotice.HandedBack(session.paneId, session.generation)
                r.to.takenBack(session, notice)
                emitNotice(notice)
                Log.i(TAG, "pane ${session.paneId}/${session.generation} handed back")
            } else {
                session.close()
            }

            PaneOwnership.Release.Close -> session.close()
            PaneOwnership.Release.StopWaiting -> Unit
            PaneOwnership.Release.Unknown -> if (session.owner === owner && sessions[session.paneId] === session) session.close()
        }
    }

    /**
     * [owner] goes away but the pane is still wanted: its activity is being recreated (rotation, a window resize, dark
     * mode), or, with [keep], the host has a place for it although no view shows it. If [owner] holds [session] alone,
     * the pane is suspended, not closed, and the app keeps its task; the next view that binds the same pane id and
     * generation within `paneDeadlines.reattachMillis` (`keepMillis` with [keep]) takes it back
     * ([PaneNotice.Reattached]); until then a [ParkedOwner] with the view's [events] stands in for it. After that it is closed as [detach] would have. Otherwise (shown elsewhere too, ended, the mode not on) this is
     * [detach]. Each park has its own timer ([PaneOwnership.park]): it closes this park only, and is cancelled when
     * the park ends another way, so the timer of an earlier park never closes a later one early. Parking again
     * while parked keeps the first deadline.
     */
    internal fun park(owner: PaneOwner, session: PaneSession, keep: Boolean, events: ((PaneEvent) -> Unit)?) {
        checkMain()
        if (session.isFinished || !isOn()) return detach(owner, session)
        val stand = ParkedOwner(events)
        val parked = ownership.parkWith(session.paneId, session.generation, owner, stand, keep) { token ->
            val expiry = Runnable { expire(session, token) }
            main.postDelayed(expiry, if (keep) paneDeadlines.keepMillis else paneDeadlines.reattachMillis)
            PaneOwnership.Cancel { main.removeCallbacks(expiry) }
        }
        when (parked) {
            is PaneOwnership.Park.Kept -> {
                session.moveTo(stand)
                session.suspend(wait = false)
                countKept()
                Log.i(TAG, "pane ${session.paneId}/${session.generation} kept for ${if (keep) "the host" else "the recreated activity"}")
            }

            PaneOwnership.Park.AlreadyKept -> Unit
            PaneOwnership.Park.NotKept -> detach(owner, session)
        }
    }

    /**
     * The panes the host has now, id to generation: one it kept out of sight that is not among them is closed. Call it
     * whenever they change, so a window closed while nothing showed it closes its app too. Main thread.
     */
    fun keepOnly(wanted: Map<Int, Int>) {
        checkMain()
        endKept("the host has no place for it any more") { id, generation -> wanted[id] != generation }
    }

    /** Closes every pane kept out of sight, to give its app's memory back. Returns how many. Main thread. */
    fun releaseKept(): Int {
        checkMain()
        return endKept("the phone is short of memory") { _, _ -> true }
    }

    private fun endKept(why: String, which: (id: Int, generation: Int) -> Boolean): Int {
        val ending = ownership.keptParks().filter { (id, generation) -> which(id, generation) }
        for ((id, generation) in ending) {
            ownership.discard(id, generation)
            Log.i(TAG, "pane $id/$generation closed out of sight: $why")
            sessions[id]?.takeIf { it.generation == generation }?.close()
        }
        countKept()
        return ending.size
    }

    private fun countKept() {
        kept.value = ownership.keptParks().size
    }

    /** The grace timer of park [token] of [session] fired: closed (display, task) if that park is still the pane's. */
    private fun expire(session: PaneSession, token: Int) {
        if (!ownership.expireParked(session.paneId, session.generation, token)) return
        reattachExpired++
        Log.i(TAG, "pane ${session.paneId}/${session.generation}: no view took it back; closed")
        countKept()
        session.close()
    }

    /** [owner] closes [session] for good (its target changed): no view gets it back. */
    internal fun discard(owner: PaneOwner, session: PaneSession) {
        checkMain()
        for (v in ownership.discard(session.paneId, session.generation)) if (v !== owner) v.waitEnded(PaneState.Closed)
        session.close()
    }

    /** [owner] waits for [paneId]/[generation] (shown elsewhere) and stops waiting. */
    internal fun stopWaiting(owner: PaneOwner, paneId: Int, generation: Int) {
        ownership.release(paneId, generation, owner)
    }

    /**
     * A session reached Failed or Closed by itself: views waiting for it are told. A parked one (lost with the
     * companion, failed) is forgotten at once, its timer cancelled: its view went away and nothing will release it.
     */
    internal fun finished(session: PaneSession) {
        val parked = ownership.isParked(session.paneId, session.generation)
        // An earlier session of the same pane id and generation ending late is not the parked one.
        if (parked && sessions[session.paneId] !== session) return
        for (v in ownership.finished(session.paneId, session.generation)) v.waitEnded(session.state)
        if (parked) {
            Log.i(
                TAG,
                "pane ${session.paneId}/${session.generation} ended while no view showed it: ${session.state}"
            )
            countKept()
            forget(session)
        }
    }

    internal fun forget(session: PaneSession) {
        if (sessions[session.paneId] === session) {
            sessions.remove(session.paneId)
            gate.close(session.paneId, session.wireGeneration)
        }
    }

    /** The session started a new attempt: only that attempt's events are admitted from now on. */
    internal fun retargetGate(session: PaneSession) {
        automaticRetries++
        if (sessions[session.paneId] === session) gate.open(session.paneId, session.wireGeneration)
    }

    internal fun notice(owner: PaneOwner, notice: PaneNotice) {
        owner.onNotice(notice)
        emitNotice(notice)
    }

    private fun emitNotice(notice: PaneNotice) {
        _notices.tryEmit(notice)
    }

    private val declines = DeclineLimiter()
    private val declineOwners = HashMap<Int, PaneOwner>()
    private val declineFlushes = HashSet<Int>()

    /** Declined inputs handed to [declined], including those folded into a notice's `suppressed` count. */
    var inputsDeclined: Int = 0
        private set

    /**
     * Input to a pane was not delivered: reported to the pane's view and on [notices], at most once a second per pane id
     * ([DeclineLimiter]); declines in between are counted in the next notice's `suppressed`. Any thread.
     */
    internal fun declined(owner: PaneOwner, notice: PaneNotice.InputDeclined) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { declined(owner, notice) }
            return
        }
        inputsDeclined++
        declineOwners[notice.paneId] = owner
        declines.offer(notice, SystemClock.uptimeMillis())?.let { notice(owner, it) } ?: scheduleDeclineFlush(notice.paneId)
    }

    private fun scheduleDeclineFlush(paneId: Int) {
        val due = declines.flushDueAt(paneId) ?: return
        if (!declineFlushes.add(paneId)) return
        main.postAtTime({
            declineFlushes.remove(paneId)
            declines.flush(paneId, SystemClock.uptimeMillis())?.let { n ->
                declineOwners[paneId]?.let { notice(it, n) } ?: emitNotice(n)
            }
        }, due)
    }

    internal fun isOn(): Boolean = state.value is ModeState.On && companion != null

    internal fun open(session: PaneSession, s: PaneSurface) {
        launches.incrementAndGet()
        call(session, "open") { c, wire ->
            c.openPane(
                session.paneId, wire, s.surface, s.width, s.height, s.dpi,
                session.target.packageName, session.target.className, s.onCar,
            )
        }
    }

    internal fun setSurface(session: PaneSession, s: PaneSurface?, wait: Boolean) {
        val done = call(session, if (s == null) "suspend" else "resume") { c, wire ->
            c.setSurface(session.paneId, wire, s?.surface, s?.width ?: 0, s?.height ?: 0, s?.dpi ?: 0, s?.onCar == true)
        }
        if (wait) {
            try {
                done?.get(1, TimeUnit.SECONDS)
            } catch (_: Exception) {
                // The display keeps drawing into a dead surface for a moment; harmless.
            }
        }
    }

    internal fun resize(session: PaneSession, width: Int, height: Int, dpi: Int) {
        call(session, "resize") { c, wire -> c.resize(session.paneId, wire, width, height, dpi) }
    }

    /**
     * Hands a place to the map app in pane [paneId]: the first of [links] that app takes, opened in the pane itself.
     * Returns its index once Android started it there, or null: nothing was opened. Main thread.
     */
    suspend fun openLink(paneId: Int, generation: Int, links: List<String>): Int? {
        checkMain()
        val session = sessions[paneId]?.takeIf { it.generation == generation && !it.isFinished } ?: return null
        for ((index, link) in links.withIndex()) {
            when (val status = answerOf(session) { c, wire -> c.openLink(paneId, wire, link) }) {
                Wire.OK -> return index
                Wire.ERR_UNSUPPORTED -> Unit
                // Silence may still end in the link being opened, so nothing else is tried either.
                else -> return null.also { Log.w(TAG, "link for pane $paneId: ${status?.let(Wire::statusName) ?: "no answer"}") }
            }
        }
        return null
    }

    /**
     * Has the app in pane [paneId] show what it finds for [words], in the pane itself. False when it offers no search to other apps, or nothing
     * was opened. Main thread.
     */
    suspend fun search(paneId: Int, generation: Int, words: String): Boolean {
        checkMain()
        val session = pressable(paneId, generation) ?: return false
        if (RequestRules.checkWords(words) != null) return false
        val status = answerOf(session) { c, wire -> c.search(paneId, wire, words) }
        if (status != Wire.OK && status != Wire.ERR_UNSUPPORTED) Log.w(TAG, "search for pane $paneId: ${status?.let(Wire::statusName) ?: "no answer"}")
        return status == Wire.OK
    }

    /** What the companion says to [ask], asked in its turn after everything else for this pane. Null when it says nothing for too long. */
    private suspend fun answerOf(session: PaneSession, ask: (IWindowsCompanion, wireGeneration: Int) -> Int): Int? {
        val wire = session.wireGeneration
        return withTimeoutOrNull(LINK_TIMEOUT_MS) {
            suspendCancellableCoroutine { waiting ->
                val sent = laneOf(session.paneId).force {
                    val answer = try {
                        companion?.let { ask(it, wire) } ?: Wire.ERR_DENIED
                    } catch (e: RemoteException) {
                        Wire.ERR_FAILED
                    } catch (e: RuntimeException) {
                        Wire.ERR_FAILED
                    }
                    main.post { if (waiting.isActive) waiting.resume(answer) }
                }
                if (!sent) waiting.resume(Wire.ERR_FAILED)
            }
        }
    }

    internal fun explainPicture(session: PaneSession) {
        call(session, "explain") { c, wire ->
            c.explainPicture(session.paneId, wire)
            Wire.OK
        }
    }

    internal fun focus(session: PaneSession) {
        call(session, "focus") { c, wire -> c.focus(session.paneId, wire) }
    }

    /**
     * One press at [x], [y] of the app's own screen, by Autobahn and not by a finger. It takes the way a finger's touch takes, from the
     * lane on, so the companion checks it like one. False, and nothing is sent, when that attempt takes no touches now. Main thread.
     */
    suspend fun tap(paneId: Int, generation: Int, x: Float, y: Float): Boolean = finger(paneId, generation, x to y, null, TAP_MS)

    /** A long press at [at], let go at [to] where that is given. As [tap]. */
    suspend fun hold(paneId: Int, generation: Int, at: Pair<Float, Float>, to: Pair<Float, Float>? = null): Boolean = finger(paneId, generation, at, to, HOLD_MS)

    private suspend fun finger(paneId: Int, generation: Int, from: Pair<Float, Float>, to: Pair<Float, Float>?, staysMs: Long): Boolean {
        checkMain()
        val session = pressable(paneId, generation) ?: return false
        val began = SystemClock.uptimeMillis()
        val finger = intArrayOf(0)
        val at = floatArrayOf(from.first, from.second, 1f, 0.1f)
        session.touch(android.view.MotionEvent.ACTION_DOWN, began, began, finger, at.copyOf())
        var end = android.view.MotionEvent.ACTION_CANCEL
        try {
            delay(staysMs)
            if (to != null) {
                for (i in 1..DRAG_MOVES) {
                    at[0] = from.first + (to.first - from.first) * i / DRAG_MOVES
                    at[1] = from.second + (to.second - from.second) * i / DRAG_MOVES
                    session.touch(android.view.MotionEvent.ACTION_MOVE, began, SystemClock.uptimeMillis(), finger, at.copyOf())
                    delay(DRAG_MOVE_MS)
                }
                // Let go in motion it would be thrown, and what makes room for it needs a moment.
                delay(DRAG_RESTS_MS)
            }
            end = android.view.MotionEvent.ACTION_UP
        } finally {
            session.touch(end, began, SystemClock.uptimeMillis(), finger, at)
        }
        return true
    }

    /** The Enter key in what has the focus in that app. As [tap]. */
    fun enter(paneId: Int, generation: Int): Boolean = press(paneId, generation, android.view.KeyEvent.KEYCODE_ENTER)

    /** Ctrl and L in that app: a browser opens its address bar with it, also one that a page has scrolled away. As [tap]. */
    fun addressBar(paneId: Int, generation: Int): Boolean =
        press(paneId, generation, android.view.KeyEvent.KEYCODE_L, android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_CTRL_LEFT_ON)

    private fun press(paneId: Int, generation: Int, key: Int, held: Int = 0): Boolean {
        checkMain()
        val session = pressable(paneId, generation) ?: return false
        val began = SystemClock.uptimeMillis()
        if (held != 0) session.focus()
        for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
            session.key(android.view.KeyEvent(began, SystemClock.uptimeMillis(), action, key, 0, held))
        }
        return true
    }

    private fun pressable(paneId: Int, generation: Int): PaneSession? =
        sessions[paneId]?.takeIf { it.generation == generation && !it.isFinished && it.forwardsTouch && !it.isProtected }

    internal fun back(session: PaneSession) {
        call(session, "back") { c, wire -> c.back(session.paneId, wire) }
    }

    internal fun key(session: PaneSession, event: android.view.KeyEvent) {
        val (action, code, meta) = Triple(event.action, event.keyCode, event.metaState)
        val (began, at) = event.downTime to event.eventTime
        call(session, "key") { c, wire -> c.key(session.paneId, wire, action, began, at, code, meta) }
    }

    /** [unneeded]: nobody waits for the app any more, as opposed to one that failed or is tried again. */
    internal fun close(session: PaneSession, unneeded: Boolean = false) {
        call(session, "close") { c, wire -> c.closePane(session.paneId, wire, unneeded) }
    }

    /**
     * Queues one touch event on the pane's lane, behind the pane's earlier calls (a resize), and returns at once. A
     * full lane drops the whole gesture: reported once as [DeclineReason.BACKLOG], and a cancel follows a touch-down
     * that was already queued. Main thread.
     */
    internal fun touch(
        session: PaneSession,
        action: Int,
        downTime: Long,
        eventTime: Long,
        ids: IntArray,
        coords: FloatArray
    ) {
        val masked = action and 0xff
        if (masked == android.view.MotionEvent.ACTION_DOWN) session.droppingGesture = Long.MIN_VALUE
        else if (session.droppingGesture == downTime) return
        val wire = session.wireGeneration
        val lane = laneOf(session.paneId)
        val send = { a: Int, t: Long ->
            val c = companion
            try {
                c?.touch(session.paneId, wire, a, downTime, t, ids, coords)
            } catch (_: RemoteException) {
                // The death notification follows.
            }
            Unit
        }
        if (lane.offer { send(action, eventTime) }) return
        session.droppingGesture = downTime
        gesturesDroppedHere++
        if (masked != android.view.MotionEvent.ACTION_DOWN) lane.force {
            send(
                android.view.MotionEvent.ACTION_CANCEL,
                SystemClock.uptimeMillis()
            )
        }
        declined(
            session.owner,
            PaneNotice.InputDeclined(session.paneId, session.generation, "touch", DeclineReason.BACKLOG)
        )
    }

    /**
     * Runs [block] on the worker with the attempt's wire generation, read now (on the main thread), so a call and its
     * result belong to the attempt that made it. A call made while no companion is connected is reported to the
     * session (it fails instead of waiting forever); the pane's deadlines cover any other silence.
     */
    private fun call(
        session: PaneSession,
        op: String,
        block: (IWindowsCompanion, Int) -> Int
    ): java.util.concurrent.Future<*>? {
        val wire = session.wireGeneration
        val task = java.util.concurrent.FutureTask<Unit> {
            val c = companion ?: run {
                Log.w(TAG, "$op on pane ${session.paneId}: no companion connected")
                main.post { session.callFailed(op, Wire.ERR_DENIED, wire) }
                return@FutureTask
            }
            val status = try {
                block(c, wire)
            } catch (e: RemoteException) {
                Log.w(TAG, "$op on pane ${session.paneId}: $e")
                return@FutureTask
            } catch (e: SecurityException) {
                Wire.ERR_DENIED.also { Log.w(TAG, "$op on pane ${session.paneId}: $e") }
            } catch (e: RuntimeException) {
                // Anything else the companion threw back (it answers its own failures with a status).
                Wire.ERR_FAILED.also { Log.w(TAG, "$op on pane ${session.paneId}: $e") }
            }
            if (status != Wire.OK) main.post { session.callFailed(op, status, wire) }
        }
        return if (laneOf(session.paneId).force { task.run() }) task else null
    }

    internal fun post(delayMs: Long, block: () -> Unit) {
        main.postDelayed(block, delayMs)
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "main thread only" }

    companion object {
        internal const val TAG = "AutobahnWindows"
        private const val LINK_TIMEOUT_MS = 5_000L

        /** How long [tap] stays down: long enough for a press to be seen, short of a long one. */
        private const val TAP_MS = 70L

        /** More than the 400 to 500 ms after which Android calls a press long. */
        private const val HOLD_MS = 700L
        private const val DRAG_MOVES = 20
        private const val DRAG_MOVE_MS = 20L
        private const val DRAG_RESTS_MS = 250L
        private const val READY_GRACE_MS = 300L
        private const val READY_POLL_MS = 100L
        private const val READY_TIMEOUT_MS = 10_000L

        @SuppressLint("StaticFieldLeak") // Holds the application context only.
        @Volatile
        private var instance: WindowHost? = null

        /** The process's host. */
        fun get(context: Context): WindowHost = instance ?: synchronized(this) {
            instance ?: WindowHost(context.applicationContext).also { instance = it }
        }
    }
}
