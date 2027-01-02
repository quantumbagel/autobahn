// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.content.ComponentName
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import dev.quantumbagel.autobahn.windows.lane.SerialLane
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.GestureRules
import dev.quantumbagel.autobahn.windows.wire.Capability
import dev.quantumbagel.autobahn.windows.wire.IWindowsCompanion
import dev.quantumbagel.autobahn.windows.wire.IWindowsHostEvents
import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import dev.quantumbagel.autobahn.windows.wire.Wire
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The companion's side of the wire. Serves only the Autobahn app's uid ([gate]); acts only on panes that app created.
 *
 * Threads: binder calls arrive on the binder pool; the monitor runs on its own thread; each pane's input runs on that
 * pane's lane ([PaneInput], threads of [lanes]), and so do the pane's two-way calls that input depends on (resize, new
 * surface, focus, move, close), so a touch never overtakes the resize before it and one pane never delays another.
 * A one-way `touch` only queues and returns. Pane records are guarded by [lock].
 */
internal class CompanionServer(
    private val platform: Platform,
    private val app: InstalledApp,
    private val apkPath: String,
    private val log: (String) -> Unit,
    private val onExit: (String) -> Unit,
    /** The diagnostic capture of `dumpsys input` shapes (tag `AutobahnWindowsDiag`; package names only). */
    private val diag: (String) -> Unit = log,
) : IWindowsCompanion.Stub() {
    val gate = SingleUidGate()

    /**
     * What may be opened, resolved once at start from this device's package manager plus a fallback list; enforced
     * here, so the app cannot widen it (see the README's "What the companion opens").
     */
    val policy: TargetPolicy = TargetPolicy.build(
        try {
            platform.resolveDeniedSurfaces()
        } catch (e: Exception) {
            log("could not resolve the denied surfaces ($e); using the fallback list")
            emptyMap()
        },
        app.packageName,
    ).also { p -> log("target policy: denied ${p.denied.keys.sorted().joinToString()}") }

    @Volatile
    private var refusals = 0

    private val lock = Any()
    private val panes = HashMap<Int, Pane>()

    /** The current pane's input by pane id: read without [lock] by the one-way `touch`. */
    private val inputs = ConcurrentHashMap<Int, PaneInput>()

    /** Gesture accounting per pane id (across its generations), for the last [LEDGERS] pane ids. */
    private val ledgers: MutableMap<Int, InputLedger> =
        Collections.synchronizedMap(object : LinkedHashMap<Int, InputLedger>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, InputLedger>?) = size > LEDGERS
        })

    private val lanes = Executors.newCachedThreadPool { r -> Thread(r, "windows-pane-input").apply { isDaemon = true } }
    private val dumps = DumpsysSource(platform::dumpsysInput, SystemClock::uptimeMillis)

    /** Every task id seen on one of our displays, to check later that none is left behind (trimmed to live tasks). */
    private val seenTasks = HashSet<Int>()

    /** Foreign tasks on our displays: removed, retried, given up (monitor thread). */
    private val evictions = Evictions()
    private var evictionFailures = 0

    /** Apps that may still open in front of Autobahn after their window was closed (under [lock]). */
    private val lateStarts = LateStarts(app.packageName)
    private var stale = 0
    private var polls = 0

    @Volatile
    private var relayouts = 0

    /** Events that had nowhere to go (no app connected): each one is logged, and counted here. */
    @Volatile
    private var dropped = 0

    @Volatile
    private var events: IWindowsHostEvents? = null

    @Volatile
    private var stopping = false

    /** A connected car as Autobahn told of it: its display's name, what it may do, and the number of that word. */
    private data class Car(val display: String, val may: CarMay, val call: Int)

    @Volatile
    private var car: Car? = null

    /** What [lockRule] last said (monitor thread; [carConnected] also ends it at once). */
    @Volatile
    private var whileLocked = WhileLocked.OFF
    private val lockRule = LockRule(supported = Capability.WHILE_LOCKED in platform.capabilities)

    /** It was taken back since the last look, also if it was asked for again by now: [lockRule] begins anew. */
    private val takenBack = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The lock screen is up, as of the last poll in which that mattered. */
    @Volatile
    private var phoneLocked = false
    private var nextLockLook = 0L

    private inner class Pane(val id: Int, val generation: Int) {
        var display: VirtualDisplay? = null

        @Volatile
        var displayId = -1

        /** Its surface is part of the car's picture. */
        @Volatile
        var onCar = false

        /** Its display is one that goes on behind the phone's lock ([Platform.createWhileLocked]). */
        @Volatile
        var unlocked = false

        /** Its app isn't there yet. Until it is, the pane keeps its display: an app that starts on one that is just being replaced ends with it. */
        @Volatile
        var starting = true

        /** That display was made while the phone slept, and it still sleeps (monitor thread). */
        var madeAsleep = false

        /** Until then it is looked at for Android's black layer. */
        var blackUntil = 0L

        /** How often its display was replaced because of that since the phone was awake. */
        var blackTries = 0

        /** Since when it shows and takes nothing, because it may not go on behind the lock any more. */
        var heldSince: Long? = null

        /** For the touches on it meanwhile. */
        @Volatile
        var touchscreen: PaneTouchscreen? = null

        @Volatile
        var surface: Surface? = null

        @Volatile
        var width = 0

        @Volatile
        var height = 0

        @Volatile
        var dpi = 0
        var packageName: String? = null
        var lastTop: String? = null

        /** The package on top of the display, as last seen (poll, or a fresh look at a touch-down). */
        @Volatile
        var topPackage: String? = null

        /** A look at the window list ([explainPicture]) is under way. */
        val explaining = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Whether the app's window may be shown was looked at before the pane first counted as running it (monitor thread). */
        var firstLookDone = false

        /** The first touch-down of this pane was reported ([Wire.EV_FIRST_TOUCH]); later ones are not. */
        var firstTouchReported = false

        val readiness = PaneReadiness(SystemClock::uptimeMillis)

        /** Wanted looks at `dumpsys input` at the last poll (the monitor then polls faster). */
        @Volatile
        var wantsLooks = false

        /** The phone put the app out of sight, and it has not been seen since (monitor thread). */
        var phoneHides = false
        var diagnosed = false
        var unknownDiagnosed = false

        /** After a task moved here from [relayoutFrom]: check whether input still lists it there (monitor thread). */
        var relayoutFrom = -1
        var relayoutPackage: String? = null
        var relayoutCheckAt = -1L
        var relayoutRestoreAt = -1L

        /** It can't go on behind the lock: its app didn't move, or its keyboard could open on the phone. Not tried again. */
        @Volatile
        var staysBehind = false

        /** Since when its display draws nowhere, because the phone's screen is going off (monitor thread). Null: it draws. */
        @Volatile
        var stillSince: Long? = null

        val input = PaneInput(
            paneId = id,
            generation = generation,
            lane = SerialLane(lanes, GestureRules.COMPANION_QUEUE) { e -> log("pane $id/$generation: input: $e") },
            port = MotionPort(this),
            now = SystemClock::uptimeMillis,
            displayId = { displayId },
            unavailable = {
                if (surface == null) "the pane is suspended (no surface)"
                else if (stillSince != null) "the phone's screen is going off" else heldByLock(this)
            },
            settling = { readiness.settlingReason },
            refusal = { inputRefusal(this, fresh = true) },
            declined = { reason, why -> inputDeclined(this, reason, why) },
            ledger = ledgerOf(id),
            firstDown = { delivered -> reportFirstTouch(this, delivered) },
            focus = { focusOnLane(this) },
            log = log,
        )
    }

    /** Builds the MotionEvent for one [TouchIn], clamped into the pane's display. */
    private inner class MotionPort(private val pane: Pane) : InputPort {
        /** This gesture goes through the pane's own touchscreen. */
        private var asleep = false

        override fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean {
            val w = pane.width
            val h = pane.height
            if (event.masked == TouchIn.DOWN) asleep = pane.touchscreen != null && !platform.isAwake()
            if (asleep) return pane.touchscreen?.send(event, w, h) == true
            val ids = event.ids
            val values = event.coords
            val props = Array(ids.size) { i ->
                MotionEvent.PointerProperties().apply {
                    id = ids[i]
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val pointerCoords = Array(ids.size) { i ->
                MotionEvent.PointerCoords().apply {
                    x = values[i * 4].coerceIn(0f, w - 1f)
                    y = values[i * 4 + 1].coerceIn(0f, h - 1f)
                    pressure = values[i * 4 + 2].coerceIn(0f, 1f)
                    size = values[i * 4 + 3].coerceIn(0f, 1f)
                }
            }
            val e = MotionEvent.obtain(
                event.downTime, event.eventTime, event.action, ids.size, props, pointerCoords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            return try {
                if (confirm) platform.injectAndConfirm(e, displayId) else platform.inject(
                    e,
                    displayId,
                    waitForFinish = false
                )
            } finally {
                e.recycle()
            }
        }
    }

    private fun ledgerOf(paneId: Int): InputLedger =
        synchronized(ledgers) { ledgers.getOrPut(paneId) { InputLedger() } }

    val isConnected: Boolean get() = events?.asBinder()?.isBinderAlive == true

    // ------------------------------------------------------------------------------------------------ connection

    /** The hello's fields. */
    fun hello(): Bundle = Bundle().apply {
        putInt(Wire.KEY_PROTOCOL, Wire.PROTOCOL)
        putString(Wire.KEY_VERSION, Wire.COMPANION_VERSION)
        putString(Wire.KEY_APK, apkPath)
        putInt(Wire.KEY_PID, Process.myPid())
        putInt(Wire.KEY_UID, Process.myUid())
        putInt(Wire.KEY_SDK, platform.sdk)
        putStringArray(Wire.KEY_CAPABILITIES, platform.capabilities.map { it.name }.toTypedArray())
        putStringArray(Wire.KEY_MISSING, platform.missing.keys.map { it.name }.toTypedArray())
        putStringArray(Wire.KEY_MISSING_REASONS, platform.missing.values.toTypedArray())
        putBinder(Wire.KEY_COMPANION, this@CompanionServer)
    }

    sealed interface ConnectResult {
        data object Connected : ConnectResult
        data class Refused(val reason: String, val exit: Boolean) : ConnectResult
        data class Failed(val reason: String) : ConnectResult
    }

    /**
     * Introduces itself to the app. Before calling, confirms that the installed package still has the signing
     * certificate of the APK this companion was started from; the provider's owner is checked by [Platform].
     */
    fun connect(expectedDigests: Set<String>): ConnectResult {
        val installed = platform.installedApp(app.packageName)
            ?: return ConnectResult.Refused("${app.packageName} is not installed any more", exit = true)
        if (installed.uid != app.uid) return ConnectResult.Refused(
            "${app.packageName} has a new uid; it was reinstalled",
            exit = true
        )
        if (installed.signerDigests != expectedDigests) {
            return ConnectResult.Refused("${app.packageName} is now signed with another certificate", exit = true)
        }
        val reply = try {
            platform.callProvider(installed, app.packageName + Wire.AUTHORITY_SUFFIX, Wire.METHOD_HELLO, hello())
        } catch (e: SecurityException) {
            return ConnectResult.Refused(e.message ?: "provider check failed", exit = true)
        } catch (e: Exception) {
            return ConnectResult.Failed("$e")
        } ?: return ConnectResult.Failed("no answer")
        val error = reply.getString(Wire.KEY_ERROR)
        val binder = reply.getBinder(Wire.KEY_EVENTS)
        if (!reply.getBoolean(Wire.KEY_ACCEPTED) || binder == null) {
            return ConnectResult.Refused(error ?: "refused", reply.getBoolean(Wire.KEY_EXIT))
        }
        val host = IWindowsHostEvents.Stub.asInterface(binder)
        // In this order: somewhere to send events, then calls admitted, then the app told it may call. A call admitted
        // before [events] was set could make a display whose "attached" event went nowhere.
        events = host
        try {
            binder.linkToDeath({ hostLost(binder) }, 0)
        } catch (_: RemoteException) {
            events = null
            return ConnectResult.Failed("the app ended during the handshake")
        }
        gate.allow(app.uid)
        try {
            host.onCompanionReady()
        } catch (_: RemoteException) {
            // Its death notification follows.
        }
        return ConnectResult.Connected
    }

    /**
     * The app's process whose event channel is [dead] ended: its surfaces went with it, so every pane is released. The
     * companion waits for it. A late death notice of an earlier process is ignored, so it cannot close the gate of a
     * connection made after it.
     */
    private fun hostLost(dead: android.os.IBinder) {
        if (!DeathNotices.isCurrent(events?.asBinder(), dead)) {
            log("a late death notice of an earlier ${app.packageName} process was ignored")
            return
        }
        log("${app.packageName} ended; releasing all panes and waiting for it to start again")
        // A new process of the app is admitted only once its own handshake is done.
        gate.clear()
        events = null
        endWhileLocked()
        releaseAll(notify = false)
    }

    // ------------------------------------------------------------------------------------------------ caller check

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
        val uid = Binder.getCallingUid()
        if (!gate.admit(uid)) {
            log("ignored call $code from uid $uid (serves only ${app.packageName}, uid ${app.uid}); refused so far: ${gate.refused}")
            reply?.writeException(SecurityException("this companion serves only ${app.packageName}"))
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }
// ------------------------------------------------------------------------------------------------ the interface

    override fun info(): Bundle = hello().apply { remove(Wire.KEY_COMPANION) }

    override fun openPane(
        paneId: Int,
        generation: Int,
        surface: Surface?,
        width: Int,
        height: Int,
        densityDpi: Int,
        packageName: String?,
        className: String?,
        onCar: Boolean,
    ): Int {
        val bad = RequestRules.checkPane(paneId, generation)
            ?: RequestRules.checkSize(width, height, densityDpi)
            ?: RequestRules.checkTarget(packageName, className)
            ?: if (surface == null || !surface.isValid) "surface" else null
        if (bad != null) {
            surface?.release()
            return error(paneId, generation, Wire.ERR_BAD_REQUEST, "bad request: $bad")
        }
        // What may be opened is decided before anything is made for it.
        val component = when (val d = decideTarget(packageName!!, className)) {
            is TargetDecision.Allowed -> ComponentName(d.packageName, d.className)
            is TargetDecision.Refused -> {
                surface!!.release()
                return refused(paneId, generation, d.refusal, "open refused: ${d.detail}")
            }
        }
        // Behind the lock no ordinary display is made ([hold] says why). One that goes on needs a moment without its surface when the phone
        // sleeps ([Platform.createWhileLocked]), which nothing else is to wait for.
        val locked = platform.surelyLocked()
        val goesOn = try {
            if (onCar && whileLocked == WhileLocked.ON) platform.createWhileLocked("autobahn-pane-$paneId", width, height, densityDpi, null) else null
        } catch (e: Exception) {
            log("pane $paneId/$generation: no display that goes on: $e")
            null
        }
        if (goesOn == null && locked) {
            surface!!.release()
            return error(paneId, generation, Wire.ERR_FAILED, "the phone is locked")
        }
        val pane: Pane
        var taken = false
        try { synchronized(lock) {
            val existing = panes[paneId]
            if (existing != null && existing.generation >= generation) {
                surface!!.release()
                return if (existing.generation == generation) {
                    error(
                        paneId,
                        generation,
                        Wire.ERR_BAD_REQUEST,
                        "pane $paneId generation $generation is already open"
                    )
                } else {
                    stale++
                    error(paneId, generation, Wire.ERR_STALE, "pane $paneId is at generation ${existing.generation}")
                }
            }
            if (existing != null) closeLocked(existing)
            if (panes.size >= Wire.MAX_PANES) {
                surface!!.release()
                return error(paneId, generation, Wire.ERR_LIMIT, "at most ${Wire.MAX_PANES} panes")
            }
            pane = Pane(paneId, generation)
            pane.onCar = onCar
            val display = try {
                goesOn?.also {
                    taken = true
                    nowUnlocked(pane, it)
                    // Taken back meanwhile: the next poll holds it.
                    if (goesOn(pane)) platform.change { it.surface = surface }
                } ?: platform.createDisplay(nameOf(pane), width, height, densityDpi, surface)
            } catch (e: Exception) {
                pane.input.close()
                surface!!.release()
                return error(paneId, generation, Wire.ERR_FAILED, "could not create the display: $e")
            }
            pane.display = display
            pane.displayId = display.display.displayId
            pane.surface = surface
            pane.width = width
            pane.height = height
            pane.dpi = densityDpi
            pane.packageName = packageName
            panes[paneId] = pane
            inputs[paneId] = pane.input
        } } finally {
            if (!taken) goesOn?.let(platform::release)
        }
        // Without any pane the monitor sleeps for longer.
        wake.release()
        log("pane $paneId/$generation: display ${pane.displayId} ${width}x$height @ $densityDpi dpi${if (pane.unlocked) ", goes on behind the lock" else ""}")
        send(pane, Wire.EV_ATTACHED) { putInt(Wire.KEY_DISPLAY_ID, pane.displayId) }
        val keyboardInPane = platform.keepKeyboardOnDisplay(pane.displayId, log)
        log("pane $paneId/$generation: keyboard on display ${pane.displayId}: $keyboardInPane")
        if (!keyboardInPane && pane.unlocked) {
            pane.staysBehind = true
            wake.release()
        }
        return try {
            launch(pane, component)
        } finally {
            pane.starting = false
            wake.release()
        }
    }

    private fun decideTarget(packageName: String, className: String?): TargetDecision = try {
        val named = className?.let {
            platform.activityFacts(ComponentName(packageName, RequestRules.fullClassName(packageName, it)))
        }
        policy.decide(packageName, className, platform.launcherActivities(packageName), named) { perm ->
            platform.holds(app.packageName, perm)
        }
    } catch (e: Exception) {
        TargetDecision.Refused(TargetRefusal.NOT_FOUND, "could not look up $packageName: $e")
    }

    /** Null when input may go to [pane]'s display now, else why not: a denied surface is on top of it. */
    private fun inputRefusal(pane: Pane, fresh: Boolean): String? {
        val top = if (fresh) topTask(pane.displayId)?.topActivity?.packageName.also { pane.topPackage = it }
        else pane.topPackage
        return if (policy.isDenied(top)) "$top (${policy.denied[top]}) is on top of the pane; left to the user" else null
    }

    private fun refused(
        paneId: Int,
        generation: Int,
        refusal: TargetRefusal,
        message: String,
        input: String? = null,
    ): Int {
        refusals++
        return error(paneId, generation, Wire.ERR_REFUSED, message, refusal.name, input)
    }

    /** A gesture [PaneInput] declined or abandoned: told to the app once (a denied surface as a refusal, as before). */
    private fun inputDeclined(pane: Pane, reason: DeclineReason, why: String) {
        if (reason == DeclineReason.DENIED_SURFACE) {
            refused(pane.id, pane.generation, TargetRefusal.DENIED_SURFACE, "touch refused: $why", "touch")
            return
        }
        log("pane ${pane.id}/${pane.generation}: touch declined ($reason): $why")
        send(pane, Wire.EV_INPUT_DECLINED) {
            putString(Wire.KEY_INPUT, "touch")
            putString(Wire.KEY_DECLINE, reason.name)
            putString(Wire.KEY_MESSAGE, why)
        }
    }

    private fun launch(pane: Pane, component: ComponentName): Int {
        // Package names only in the log and in error texts (which are logged), never activity names: the log is
        // readable by READ_LOGS holders and in bug reports.
        val result = try {
            platform.startOnDisplay(component, pane.displayId)
        } catch (e: UnsupportedOperationException) {
            return error(
                pane.id,
                pane.generation,
                Wire.ERR_UNSUPPORTED,
                "could not start ${component.packageName}: ${e.message}"
            )
        } catch (e: Exception) {
            return error(pane.id, pane.generation, Wire.ERR_FAILED, "could not start ${component.packageName}: $e")
        }
        if (result < 0) return error(
            pane.id,
            pane.generation,
            Wire.ERR_FAILED,
            "Android refused to start ${component.packageName} (result $result)"
        )
        log("pane ${pane.id}/${pane.generation}: started ${component.packageName} on display ${pane.displayId} (result $result)")
        send(pane, Wire.EV_LAUNCHED) { putString(Wire.KEY_COMPONENT, component.flattenToString()) }
        return Wire.OK
    }

    /**
     * Gives [pane]'s display a new size, on its input lane: the gesture in progress is cancelled, and the pane is
     * settling (touch-downs declined) until the monitor sees the app's window settled on the new size.
     *
     * The monitor looks at any moment, so the order matters: a look counts as later than the resize only once the display and the size
     * the window is judged by are the new ones, and [tell] has told the app of the resize before anything can be reported about it.
     */
    private fun applySize(pane: Pane, width: Int, height: Int, dpi: Int, why: String, tell: () -> Unit = {}): Boolean {
        val otherSize = width != pane.width || height != pane.height
        synchronized(lock) {
            val display = pane.display ?: return false
            platform.change { display.resize(width, height, dpi) }
            pane.width = width
            pane.height = height
            pane.dpi = dpi
            pane.lastTop = null
            pane.readiness.resized(why)
            tell()
        }
        pane.input.cancelGesture(why)
        // The window's frame tells an old size from a new one. A new density alone leaves it as it was, so then the
        // monitor comes in its own time.
        if (otherSize) wake.release()
        return true
    }

    override fun setSurface(
        paneId: Int,
        generation: Int,
        surface: Surface?,
        width: Int,
        height: Int,
        densityDpi: Int,
        onCar: Boolean,
    ): Int {
        if (surface != null) {
            RequestRules.checkSize(width, height, densityDpi)?.let {
                surface.release()
                return error(paneId, generation, Wire.ERR_BAD_REQUEST, "bad request: $it")
            }
        }
        val pane = synchronized(lock) {
            current(paneId, generation) ?: run {
                surface?.release()
                return status(paneId, generation)
            }
        }
        pane.input.onLane(GestureRules.LANE_CALL_MS) {
            val resize = surface != null && (width != pane.width || height != pane.height || densityDpi != pane.dpi)
            if (surface == null) pane.input.cancelGesture("the pane was suspended")
            // As one, so that the monitor reports nothing about the new size before the app was told of it.
            synchronized(lock) {
                val display = pane.display ?: return@onLane null
                if (resize) applySize(pane, width, height, densityDpi, "the pane got a surface of another size")
                val shown = surface.takeIf { heldByLock(pane) == null }
                if (shown == null) platform.blank(display) else platform.change { display.surface = shown }
                if (pane.surface !== surface) pane.surface?.release()
                pane.surface = surface
                // Without a surface nothing is seen of it, so it keeps the display it has for when it comes back.
                if (surface != null) pane.onCar = onCar
                send(pane, if (surface == null) Wire.EV_SUSPENDED else Wire.EV_RESUMED) {
                    putInt(Wire.KEY_WIDTH, pane.width)
                    putInt(Wire.KEY_HEIGHT, pane.height)
                    putInt(Wire.KEY_DPI, pane.dpi)
                    if (resize) putBoolean(Wire.KEY_SETTLING, true)
                }
            }
            if (goesOn(pane) != pane.unlocked) wake.release()
        } ?: run {
            if (synchronized(lock) { pane.display } == null) surface?.release()
            return error(paneId, generation, Wire.ERR_FAILED, "the pane's input did not take the new surface in time")
        }
        return Wire.OK
    }

    override fun resize(paneId: Int, generation: Int, width: Int, height: Int, densityDpi: Int): Int {
        RequestRules.checkSize(width, height, densityDpi)?.let {
            return error(paneId, generation, Wire.ERR_BAD_REQUEST, "bad request: $it")
        }
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        val done = pane.input.onLane(GestureRules.LANE_CALL_MS) {
            // Told from here, so also when this call stopped waiting and the resize came late.
            applySize(pane, width, height, densityDpi, "the display is being resized") {
                send(pane, Wire.EV_RESIZED) {
                    putInt(Wire.KEY_WIDTH, width)
                    putInt(Wire.KEY_HEIGHT, height)
                    putInt(Wire.KEY_DPI, densityDpi)
                    putBoolean(Wire.KEY_SETTLING, true)
                }
            }
        } ?: return error(paneId, generation, Wire.ERR_FAILED, "the pane's input did not take the resize in time")
        return if (done) Wire.OK else status(paneId, generation)
    }

    override fun touch(
        paneId: Int,
        generation: Int,
        action: Int,
        downTime: Long,
        eventTime: Long,
        pointerIds: IntArray?,
        coords: FloatArray?,
    ) {
        val ids = pointerIds ?: return
        val values = coords ?: return
        (RequestRules.checkTouch(action, ids.size, values.size) ?: RequestRules.checkCoords(values))?.let {
            error(paneId, generation, Wire.ERR_BAD_REQUEST, "bad touch: $it")
            return
        }
        // Never blocks: this is a one-way call, and every pane's one-way calls arrive here one after another.
        val input = inputs[paneId]
        if (input == null || input.generation != generation) {
            if ((action and 0xff) == MotionEvent.ACTION_DOWN) ledgerOf(paneId).apply {
                received()
                declined(DeclineReason.NOT_INTERACTIVE)
            }
            return
        }
        input.offer(TouchIn(action, downTime, eventTime, ids, values))
    }

    override fun focus(paneId: Int, generation: Int): Int {
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        return pane.input.onLane(GestureRules.LANE_CALL_MS) { focusOnLane(pane) }
            ?: error(paneId, generation, Wire.ERR_FAILED, "focus: the pane's input is busy")
    }

    private fun focusOnLane(pane: Pane): Int {
        val displayId = pane.displayId
        heldByLock(pane)?.let { return error(pane.id, pane.generation, Wire.ERR_FAILED, "focus refused: $it") }
        inputRefusal(pane, fresh = true)?.let {
            return refused(pane.id, pane.generation, TargetRefusal.DENIED_SURFACE, "focus refused: $it", "focus")
        }
        return try {
            // Focus already on this display's task: nothing to move (one focus request per gesture at most).
            if (platform.focusedDisplay() == displayId) return Wire.OK
            val top = topTask(displayId)
                ?: return error(pane.id, pane.generation, Wire.ERR_FAILED, "nothing to focus on display $displayId")
            platform.focusTask(top.taskId)
            Wire.OK
        } catch (e: UnsupportedOperationException) {
            error(pane.id, pane.generation, Wire.ERR_UNSUPPORTED, "focus: ${e.message}")
        } catch (e: Exception) {
            error(pane.id, pane.generation, Wire.ERR_FAILED, "focus: $e")
        }
    }

    override fun back(paneId: Int, generation: Int): Int {
        // Not refused over a denied surface: Back only leaves, and it is how the user gets out of one.
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        heldByLock(pane)?.let { return error(paneId, generation, Wire.ERR_FAILED, "back refused: $it") }
        val displayId = pane.displayId
        val now = SystemClock.uptimeMillis()
        return try {
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event = KeyEvent(
                    now, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD,
                )
                platform.inject(event, displayId, waitForFinish = true)
            }
            Wire.OK
        } catch (e: UnsupportedOperationException) {
            error(paneId, generation, Wire.ERR_UNSUPPORTED, "back: ${e.message}")
        } catch (e: Exception) {
            error(paneId, generation, Wire.ERR_FAILED, "back: $e")
        }
    }

    override fun key(
        paneId: Int, generation: Int, action: Int, downTime: Long, eventTime: Long, keyCode: Int, metaState: Int,
    ): Int {
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        PaneKeys.refusal(action, keyCode, metaState)?.let {
            return error(paneId, generation, Wire.ERR_BAD_REQUEST, "key refused: $it")
        }
        // A release is always let through: the press it ends got in before the surface changed.
        if (action == KeyEvent.ACTION_DOWN) {
            heldByLock(pane)?.let { return error(paneId, generation, Wire.ERR_FAILED, "key refused: $it") }
            inputRefusal(pane, fresh = true)?.let {
                return refused(paneId, generation, TargetRefusal.DENIED_SURFACE, "key refused: $it", "key")
            }
        }
        return try {
            val event = KeyEvent(
                downTime, eventTime, action, keyCode, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD,
            )
            platform.inject(event, pane.displayId, waitForFinish = false)
            Wire.OK
        } catch (e: UnsupportedOperationException) {
            error(paneId, generation, Wire.ERR_UNSUPPORTED, "key: ${e.message}")
        } catch (e: Exception) {
            error(paneId, generation, Wire.ERR_FAILED, "key: $e")
        }
    }

    override fun moveTask(fromPaneId: Int, fromGeneration: Int, toPaneId: Int, toGeneration: Int): Int {
        val (from, to) = synchronized(lock) {
            val from = current(fromPaneId, fromGeneration) ?: return status(fromPaneId, fromGeneration)
            val to = current(toPaneId, toGeneration) ?: return status(toPaneId, toGeneration)
            if (from === to) return error(
                fromPaneId,
                fromGeneration,
                Wire.ERR_BAD_REQUEST,
                "a task cannot move to its own pane"
            )
            from to to
        }
        return from.input.onLane(GestureRules.LANE_CALL_MS) { moveOnLane(from, to) }
            ?: error(fromPaneId, fromGeneration, Wire.ERR_FAILED, "move: the pane's input is busy")
    }

    private fun moveOnLane(from: Pane, to: Pane): Int {
        val task = topTask(from.displayId)
            ?: return error(from.id, from.generation, Wire.ERR_FAILED, "no task on pane ${from.id}")
        val movedPackage = (task.baseActivity ?: task.topActivity)?.packageName
        if (policy.isDenied(movedPackage) || policy.isDenied(task.topActivity?.packageName)) {
            return refused(
                from.id, from.generation, TargetRefusal.DENIED_SURFACE,
                "move refused: ${task.topActivity?.packageName} is a denied surface",
                "move",
            )
        }
        return try {
            from.input.cancelGesture("its task moved to another pane")
            to.input.cancelGesture("a task moved onto it")
            to.readiness.resized("a task moved onto the display")
            from.readiness.resized("its task moved away")
            platform.moveTask(task.taskId, to.displayId)
            val pkg = movedPackage
            synchronized(lock) {
                // Again: a look during the move saw both as they were, and may have found the old app ready.
                to.readiness.resized("a task moved onto the display")
                from.readiness.resized("its task moved away")
                to.packageName = pkg
                if (from.packageName == pkg) from.packageName = null
                to.lastTop = null
                from.lastTop = null
                // The 1 px relayout is decided by the monitor, from what the dispatcher lists (see poll).
                to.relayoutFrom = from.displayId
                to.relayoutPackage = pkg
                to.relayoutCheckAt = SystemClock.uptimeMillis() + RELAYOUT_CHECK_MS
                // Before the monitor can report either pane again.
                for (pane in listOf(from, to)) {
                    send(pane, Wire.EV_TASK_MOVED) {
                        putInt(Wire.KEY_TASK_ID, task.taskId)
                        putString(Wire.KEY_PACKAGE, pkg)
                        putInt(Wire.KEY_DISPLAY_ID, to.displayId)
                        putBoolean(Wire.KEY_SETTLING, true)
                    }
                }
            }
            wake.release()
            log("moved task ${task.taskId} ($pkg) from pane ${from.id} to pane ${to.id}")
            Wire.OK
        } catch (e: UnsupportedOperationException) {
            error(from.id, from.generation, Wire.ERR_UNSUPPORTED, "move: ${e.message}")
        } catch (e: Exception) {
            error(from.id, from.generation, Wire.ERR_FAILED, "move: $e")
        }
    }

    /**
     * Observed on one API 37 emulator: after moveRootTaskToDisplay the input dispatcher still listed the moved windows
     * on the old display ("Found window ... in display A, but it should belong to display B") and dropped touches on
     * the new one until the app laid out again. A display 1 px shorter for a moment makes it lay out, at the cost of
     * two size changes (an app that does not handle them is recreated twice). So it is applied only when the
     * dispatcher still lists the moved app on the old display, or its text cannot tell; [relayouts] counts it.
     * Monitor thread.
     */
    private fun relayoutIfNeeded(pane: Pane, now: Long) {
        val (restoreAt, checkAt) = synchronized(lock) { pane.relayoutRestoreAt to pane.relayoutCheckAt }
        if (restoreAt in 0..now) {
            synchronized(lock) { pane.relayoutRestoreAt = -1 }
            applySize(pane, pane.width, pane.height, pane.dpi, "the display is laid out again after a task move")
            return
        }
        if (checkAt < 0 || now < checkAt) return
        val (old, pkg) = synchronized(lock) {
            pane.relayoutCheckAt = -1
            pane.relayoutFrom to pane.relayoutPackage
        }
        if (pkg == null) return
        val listed = TouchDiagnostics.listedOn(dumps.read() ?: "", old, pkg)
        if (listed == false) {
            log("pane ${pane.id}/${pane.generation}: $pkg is no longer listed on display $old; no relayout needed")
            return
        }
        relayouts++
        pane.readiness.resized("the display is laid out again after a task move")
        synchronized(lock) {
            val d = pane.display ?: return
            platform.change { d.resize(pane.width, pane.height - 1, pane.dpi) }
            pane.relayoutRestoreAt = now + RELAYOUT_MS
            pane.lastTop = null
        }
        pane.input.cancelGesture("the display is laid out again after a task move")
        log("pane ${pane.id}/${pane.generation}: display ${pane.displayId} resized 1 px for a moment so the moved app lays out (${if (listed == null) "input text unreadable" else "$pkg still listed on display $old"}; $relayouts so far)")
    }

    override fun closePane(paneId: Int, generation: Int, unneeded: Boolean): Int {
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        // A finger still down in the app gets its cancel before the display goes.
        pane.input.cancelGesture("the pane closed")
        pane.input.onLane(CLOSE_CANCEL_MS) { }
        val front = if (unneeded) inFront()?.second else null
        synchronized(lock) {
            if (current(paneId, generation) === pane) {
                if (unneeded) pane.packageName?.let { lateStarts.closed(it, front, SystemClock.uptimeMillis()) }
                closeLocked(pane)
            }
        }
        wake.release()
        return Wire.OK
    }

    /** The task in front on the phone's own display, and whose it is. */
    private fun inFront(): Pair<Int, String?>? =
        safeTasks(Display.DEFAULT_DISPLAY).firstOrNull { it.visible }?.let { it.taskId to (it.baseActivity ?: it.topActivity)?.packageName }

    /** See [LateStarts]. The app itself is left alone: its task may be one the person has had open for long. */
    private fun keepInFront(now: Long) {
        if (!synchronized(lock) { lateStarts.watches }) return
        val front = inFront()?.second
        val back = synchronized(lock) { lateStarts.look(front, panes.values.mapNotNull { it.packageName }.toSet(), now) }
        if (!back) return
        val own = safeTasks(Display.DEFAULT_DISPLAY).firstOrNull { (it.baseActivity ?: it.topActivity)?.packageName == app.packageName } ?: return
        log("$front opened in front of Autobahn after its window was closed; back to Autobahn")
        platform.focusTask(own.taskId)
    }

    override fun liveCounts(): Bundle {
        val displayIds =
            synchronized(lock) { panes.values.mapNotNull { p -> p.displayId.takeIf { p.display != null } } }
        var onDisplays = 0
        for (id in displayIds) onDisplays += safeTasks(id).size
        val alive = try {
            platform.allRootTasks()?.map { it.taskId }?.toSet()
        } catch (e: Exception) {
            null
        }
        val launchedAlive = synchronized(lock) {
            if (alive != null) seenTasks.retainAll(alive)
            seenTasks.size
        }
        val input = Bundle()
        synchronized(ledgers) { ledgers.toMap() }.forEach { (id, ledger) ->
            val s = ledger.snapshot()
            input.putBundle(id.toString(), Bundle().apply {
                putInt(Wire.KEY_FORWARDED, s.forwarded)
                putInt(Wire.KEY_DELIVERED, s.delivered)
                putInt(Wire.KEY_ABANDONED, s.abandoned)
                putInt(Wire.KEY_IN_FLIGHT, s.inFlight)
                for ((reason, n) in s.declined) putInt(Wire.KEY_DECLINED_PREFIX + reason.name, n)
            })
        }
        return Bundle().apply {
            putInt(Wire.KEY_DISPLAYS, displayIds.size)
            putInt(Wire.KEY_PANES, synchronized(lock) { panes.size })
            putInt(Wire.KEY_TASKS_ON_DISPLAYS, onDisplays)
            putInt(Wire.KEY_LAUNCHED_TASKS_ALIVE, if (alive == null) -1 else launchedAlive)
            putInt(Wire.KEY_REFUSED_CALLS, gate.refused)
            putInt(Wire.KEY_STALE_REQUESTS, synchronized(lock) { stale })
            putInt(Wire.KEY_EVENTS_DROPPED, dropped)
            putInt(Wire.KEY_REFUSED_TARGETS, refusals)
            putInt(Wire.KEY_RELAYOUTS, relayouts)
            synchronized(dumps) {
                putInt(Wire.KEY_DUMPS, dumps.runs)
                putInt(Wire.KEY_DUMP_FAILURES, dumps.failures)
            }
            putInt(Wire.KEY_EVICTION_FAILURES, synchronized(lock) { evictionFailures })
            putBundle(Wire.KEY_INPUT_COUNTS, input)
        }
    }

    /** One look at a time per pane, on a thread of its own: the window list takes 100 to 300 ms to print. */
    override fun explainPicture(paneId: Int, generation: Int) {
        val pane = synchronized(lock) { current(paneId, generation) } ?: return
        if (!pane.explaining.compareAndSet(false, true)) return
        Thread({
            try {
                val top = topTask(pane.displayId)?.topActivity?.packageName
                tellPicture(pane, top, isSecure(pane, top) == true)
            } finally {
                pane.explaining.set(false)
            }
        }, "windows-picture").start()
    }

    /** A place or a route for the map app of this pane. The link names where someone goes, so it is never logged. */
    override fun openLink(paneId: Int, generation: Int, link: String?): Int =
        handOver(paneId, generation, "a link", RequestRules.checkLink(link), { platform.linkActivities(it, link!!) }) { target, display -> platform.openOnDisplay(target, link!!, display) }

    /** Words for the search of this pane's app. They say what someone looks for, so they are never logged. */
    override fun search(paneId: Int, generation: Int, words: String?): Int =
        handOver(paneId, generation, "a search", RequestRules.checkWords(words), platform::searchActivities) { target, display -> platform.searchOnDisplay(target, words!!, display) }

    /**
     * Hands [what] to the app of this pane, on the pane's display: [start] with the first of its [takers] that the target policy allows. [bad]: what is
     * wrong with the request itself.
     */
    private fun handOver(
        paneId: Int, generation: Int, what: String, bad: String?, takers: (packageName: String) -> List<ActivityFacts>, start: (ComponentName, displayId: Int) -> Int,
    ): Int {
        (RequestRules.checkPane(paneId, generation) ?: bad)?.let { return error(paneId, generation, Wire.ERR_BAD_REQUEST, "bad request: $it") }
        val pane = synchronized(lock) { current(paneId, generation) } ?: return status(paneId, generation)
        val packageName = pane.packageName ?: return Wire.ERR_NO_PANE
        heldByLock(pane)?.let { return error(paneId, generation, Wire.ERR_FAILED, "$what refused: $it") }
        val result = try {
            val all = takers(packageName)
            if (all.isEmpty()) return Wire.ERR_UNSUPPORTED
            val component = when (val d = policy.decide(packageName, null, all, null) { platform.holds(app.packageName, it) }) {
                is TargetDecision.Allowed -> ComponentName(d.packageName, d.className)
                is TargetDecision.Refused -> return refused(paneId, generation, d.refusal, "$what refused: ${d.refusal}")
            }
            start(component, pane.displayId)
        } catch (e: Exception) {
            return error(paneId, generation, Wire.ERR_FAILED, "could not open $what in $packageName: ${e.javaClass.simpleName}")
        }
        if (result < 0) {
            return error(paneId, generation, Wire.ERR_FAILED, "Android refused $what for $packageName (result $result)")
        }
        log("pane $paneId/$generation: opened $what in $packageName (result $result)")
        return Wire.OK
    }

    /** Whether the window of [packageName] on top of [pane] is marked secure; null when the window list cannot tell. */
    private fun isSecure(pane: Pane, packageName: String?): Boolean? {
        val secure = packageName?.let { SecureWindows.look(platform.dumpsysWindows() ?: "", pane.displayId, it) }
        val why = if (secure == null) "cannot tell" else if (secure) "yes" else "no"
        log("pane ${pane.id}/${pane.generation}: window of ${packageName ?: "nothing"} on top marked secure: $why")
        return secure
    }

    private fun tellPicture(pane: Pane, packageName: String?, secure: Boolean) = send(pane, Wire.EV_PICTURE) {
        putBoolean(Wire.KEY_PROTECTED, secure)
        putString(Wire.KEY_PACKAGE, packageName)
    }

    override fun carConnected(carDisplay: String?, may: String?, call: Int): Int {
        val what = CarMay.entries.firstOrNull { it.name == may }
        (if (carDisplay == null) null else if (what == null) "may" else RequestRules.checkDisplayName(carDisplay))?.let {
            log("bad request: $it")
            return Wire.ERR_BAD_REQUEST
        }
        synchronized(lock) {
            // Another car, or none: nothing of the one before holds for it.
            if (carDisplay == null || car == null) endWhileLocked()
            if (carDisplay != null) {
                car = Car(carDisplay, what!!, call)
                if (what == CarMay.STOP_WITH_THE_LOCK) whileLocked = WhileLocked.OFF
            }
        }
        wake.release()
        return Wire.OK
    }

    private val bluetooth = CarBluetooth(CarBluetooth.System(platform.context), log)
    private val sound = CarSound(platform.context, bluetooth, log)

    override fun carSound(sampleRate: Int, channels: Int, carBluetooth: String?): ParcelFileDescriptor? {
        if (sampleRate !in 8_000..48_000 || channels !in 1..2) {
            log("bad request: sound at $sampleRate Hz with $channels channels")
            return null
        }
        return sound.open(sampleRate, channels, carBluetooth?.takeIf(CarBluetooth.ADDRESS::matches))
    }

    private val repair by lazy { ServiceRepair(platform.accessibility) }

    override fun reconnectAccessibility(service: String?): Boolean {
        if (service == null || service.substringBefore('/') != app.packageName) return false
        val outcome = try {
            repair.run(service)
        } catch (e: Exception) {
            log("accessibility service: $e")
            return false
        }
        log("accessibility service after an update: $outcome")
        return outcome == ServiceRepair.Outcome.CONNECTED
    }

    override fun exit() {
        Thread({
            SystemClock.sleep(50)
            onExit("Autobahn asked the companion to stop")
        }, "windows-exit").start()
    }

    /**
     * The first injected touch-down of a pane generation: what the platform showed when it was injected (task resumed
     * and focused, the dispatcher's focused window on the display, the app window's input state, a starting window),
     * sent as [Wire.EV_FIRST_TOUCH] so a touch that does not land explains itself. The task is read on the pane's lane;
     * the dumps on a thread of their own, never on a binder thread or a lane.
     */
    private fun reportFirstTouch(pane: Pane, delivered: Boolean) {
        synchronized(lock) {
            if (panes[pane.id] !== pane || pane.firstTouchReported) return
            pane.firstTouchReported = true
        }
        val displayId = pane.displayId
        val task = topTask(displayId)
        Thread({
            val diag = platform.inputDiagnostics(displayId, pane.packageName, dumps.read())
            send(pane, Wire.EV_FIRST_TOUCH) {
                putBoolean(Wire.KEY_DELIVERED, delivered)
                putString(Wire.KEY_COMPONENT, task?.topActivity?.flattenToString())
                putBoolean(Wire.KEY_VISIBLE, task?.visible == true)
                task?.focused?.let { putBoolean(Wire.KEY_TASK_FOCUSED, it) }
                task?.running?.let { putBoolean(Wire.KEY_TASK_RUNNING, it) }
                diag?.first?.focusedWindow?.let { putString(Wire.KEY_INPUT_FOCUS, it) }
                diag?.first?.focusRequest?.let { putString(Wire.KEY_FOCUS_REQUEST, it) }
                diag?.first?.appWindow?.let { putString(Wire.KEY_APP_WINDOW, it) }
                diag?.second?.let { putString(Wire.KEY_STARTING_WINDOW, it) }
                putBoolean(Wire.KEY_DIAGNOSED, diag != null)
            }
        }, "windows-first-touch").start()
    }

// ------------------------------------------------------------------------------------------------ monitoring

    /** Given when a pane begins to settle or the phone's lock matters anew, so that the monitor does not sleep on. */
    private val wake = Semaphore(0)

    init {
        // A display that went off with the phone's screen comes back on before its app has been stopped for long, and a car's
        // apps go on as soon as its display is there.
        platform.watchDisplays {
            if (car != null) {
                // Also while the first look is under way.
                if (whileLocked != WhileLocked.ON) displaysChanged = true
                wake.release()
            }
        }
    }

    /**
     * Sleeps until the next [poll] is due: sooner while a pane waits for its window to be ready, soonest after a resize, and
     * seldom while there is neither a pane nor a car to look after.
     */
    fun awaitPoll() {
        val ms = synchronized(lock) {
            when {
                lateStarts.watches && panes.values.none { it.readiness.settlesSoon() } -> POLL_FAST_MS
                panes.isEmpty() && car == null -> POLL_IDLE_MS
                panes.values.any { it.readiness.settlesSoon() } -> POLL_SETTLING_MS
                panes.values.any { it.wantsLooks } -> POLL_FAST_MS
                else -> POLL_MS
            }
        }
        if (wake.tryAcquire(ms, TimeUnit.MILLISECONDS)) wake.drainPermits()
    }

    // ------------------------------------------------------------------------------------------------ the phone's lock

    private fun nameOf(pane: Pane) = "autobahn-pane-${pane.id}"

    /**
     * Whether [pane]'s app may go on behind the phone's lock. A screen of the system's on top of it, such as Settings or a
     * question for a permission, is for the person at the phone: locked, the pane waits behind the lock with it.
     */
    private fun goesOn(pane: Pane): Boolean =
        pane.onCar && whileLocked == WhileLocked.ON && !pane.staysBehind && !(phoneLocked && policy.isDenied(pane.topPackage))

    /** Why nothing gets into [pane]'s app although its display would let it: it was allowed to go on until just now. */
    private fun heldByLock(pane: Pane): String? =
        if (pane.unlocked && !goesOn(pane) && platform.isLocked()) "the phone is locked" else null

    private fun endWhileLocked() {
        synchronized(lock) {
            car = null
            whileLocked = WhileLocked.OFF
            takenBack.set(true)
        }
    }

    /** The car's display may have come since the last look. */
    @Volatile
    private var displaysChanged = false

    /** Asks [lockRule] again: once a second while it matters, and at once when the phone locks or opens (monitor thread). */
    private fun lookAtLock(now: Long) {
        val (car, anew) = synchronized(lock) { car to takenBack.getAndSet(false) }
        if (anew) lockRule.end(now)
        val locked = car != null && platform.isLocked()
        val changed = locked != phoneLocked
        phoneLocked = locked
        if (car == null) {
            told = null
            return
        }
        if (!changed && !anew && !displaysChanged && told?.first == car && now < nextLockLook) return
        displaysChanged = false
        nextLockLook = now + LOCK_LOOK_MS
        val here = LockRule.hasDisplay(platform.dumpsysDisplay(), app.packageName, app.uid, car.display)
        val next = lockRule.decide(here, LockRule.facts(platform.dumpsysTrust()), now, car.may)
        synchronized(lock) {
            // Taken back or told anew while this looked: that stands.
            if (takenBack.get() || this.car != car || told == car to next) return
            whileLocked = next.state
            told = car to next
        }
        log("car ${car.call}, ${car.may}: apps behind the lock ${next.state}, kept closed by ${next.bar}")
        try {
            events?.onWhileLocked(next.state.name, next.bar.name, car.call)
        } catch (_: RemoteException) {
            // The app is gone; its death handler ends this.
        }
    }

    /** What Autobahn heard last, and about which word of its own (monitor thread). */
    private var told: Pair<Car, LockDecision>? = null

    /**
     * [pane] goes on while the phone sleeps. Its display goes off with the phone's screen and is replaced then. What it draws
     * last is a black layer of Android's, so it is taken from its surface before that: the app's picture stands still meanwhile.
     */
    private fun keepOn(pane: Pane, now: Long) {
        val awake = platform.isAwake()
        val off = synchronized(lock) {
            val display = pane.display ?: return
            val off = display.display.state == Display.STATE_OFF
            if (awake || pane.madeAsleep) {
                if (awake) {
                    pane.madeAsleep = false
                    pane.blackTries = 0
                } else if (off) platform.keepOn(display)
                if (pane.stillSince != null) platform.change { display.surface = pane.surface }
                pane.stillSince = null
                if (awake || now > pane.blackUntil) return
            }
            if (!pane.madeAsleep && pane.stillSince == null) {
                pane.stillSince = now
                platform.blank(display)
            }
            off
        }
        if (pane.madeAsleep) {
            if (!TouchDiagnostics.isBlack(dumps.read() ?: return, pane.displayId)) return
            if (pane.blackTries >= BLACK_TRIES) return
            log("pane ${pane.id}/${pane.generation}: Android's black layer is on display ${pane.displayId}, ${++pane.blackTries}. time")
            return rehost(pane, unlocked = true)
        }
        if (off || now - (pane.stillSince ?: now) > STILL_MS) rehost(pane, unlocked = true)
    }

    /**
     * [pane] may not go on behind the lock any more. It shows nothing and takes nothing from now on, on the display it has: an ordinary one
     * made now would get Android's lock screen. It gets that once the phone is open.
     * Unless only a screen of the system's is on top, it ends when nobody closes it: the car is gone, or may not be used any more.
     */
    private fun hold(pane: Pane, now: Long) {
        synchronized(lock) {
            pane.display?.let(platform::blank)
            if (pane.stillSince == null) pane.stillSince = now
            val since = pane.heldSince ?: now.also { pane.heldSince = it }
            if (whileLocked != WhileLocked.ON && now - since > HELD_MS && panes[pane.id] === pane) closeLocked(pane)
        }
    }

    /** [display] is [pane]'s now and goes on behind the lock. Made while the phone sleeps it needs a touchscreen of its own. */
    private fun nowUnlocked(pane: Pane, display: VirtualDisplay) {
        pane.unlocked = true
        pane.madeAsleep = !platform.isAwake()
        pane.blackUntil = SystemClock.uptimeMillis() + BLACK_LOOK_MS
        endTouchscreen(pane)
        if (!pane.madeAsleep) return
        try {
            pane.touchscreen = PaneTouchscreen("${nameOf(pane)}-${++touchscreens}", platform).apply { start(platform.uniqueId(display)) }
        } catch (e: Exception) {
            log("pane ${pane.id}: no touches while the phone sleeps: $e")
        }
    }

    private fun endTouchscreen(pane: Pane) {
        try {
            pane.touchscreen?.close()
        } catch (e: Exception) {
            log("pane ${pane.id}: its touchscreen: $e")
        }
        pane.touchscreen = null
    }

    private var touchscreens = 0

    /**
     * Gives [pane] a display of the other kind, since a display stays what it was made as, and moves what runs on it there:
     * the app goes on in its task and is not started again. Where that fails, a pane that was to go on stays as it was, and
     * one that no longer may ends with what couldn't be moved. Monitor thread.
     */
    private fun rehost(pane: Pane, unlocked: Boolean) {
        // The next look, right after that, does it.
        if (pane.starting) return
        pane.input.cancelGesture("the pane changes its display")
        val next = try {
            if (unlocked) platform.createWhileLocked(nameOf(pane), pane.width, pane.height, pane.dpi, null)
            else platform.createDisplay(nameOf(pane), pane.width, pane.height, pane.dpi, null)
        } catch (e: Exception) {
            log("pane ${pane.id}/${pane.generation}: no other display: $e")
            null
        }
        val nextId = next?.display?.displayId ?: -1
        // An app that goes on without the keyboard policy could open the keyboard on the phone's own locked screen.
        if (next == null || !platform.keepKeyboardOnDisplay(nextId, log) && unlocked) {
            next?.let(platform::release)
            if (unlocked) pane.staysBehind = true else synchronized(lock) { if (panes[pane.id] === pane) closeLocked(pane) }
            return
        }
        pane.readiness.resized("the pane changed its display")
        // On the lane, so that no new surface, size or touch comes in between. One of both takes [next]: the swap when it
        // begins, or this when the lane never got to it.
        val taken = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = pane.input.onLane(GestureRules.LANE_CALL_MS) { !taken.getAndSet(true) && swap(pane, next, unlocked) }
        if (done == true || done == null && taken.getAndSet(true)) return
        log("pane ${pane.id}/${pane.generation}: ${if (done == null) "busy, so it" else "its app"} stays on display ${pane.displayId}")
        platform.release(next)
        // Nothing may go on that isn't allowed to: what can't be moved ends.
        if (!unlocked) synchronized(lock) { if (panes[pane.id] === pane) closeLocked(pane) }
    }

    /** Moves [pane] with its tasks to [next]. False when it wasn't, with everything as before. On its lane. */
    private fun swap(pane: Pane, next: VirtualDisplay, unlocked: Boolean): Boolean {
        val old = synchronized(lock) { pane.display.takeIf { panes[pane.id] === pane } } ?: return false
        val oldId = pane.displayId
        val nextId = next.display.displayId
        platform.blank(old)
        if (!platform.awaitUndrawn(old)) log("pane ${pane.id}/${pane.generation}: display $oldId may still draw")
        synchronized(lock) {
            if (panes[pane.id] !== pane) return false
            // From the bottom up, as each one moved lands on top.
            val moved = safeTasks(oldId).asReversed().map { it.taskId to moved(it.taskId, nextId) }
            if (unlocked && moved.any { !it.second }) {
                moved.filter { it.second }.forEach { moved(it.first, oldId) }
                pane.staysBehind = true
                if (!platform.isLocked()) platform.change { old.surface = pane.surface }
                return false
            }
            platform.change {
                next.resize(pane.width, pane.height, pane.dpi)
                next.surface = pane.surface
            }
            pane.display = next
            pane.displayId = nextId
            if (unlocked) nowUnlocked(pane, next) else {
                pane.unlocked = false
                endTouchscreen(pane)
            }
            pane.stillSince = null
            pane.lastTop = null
            pane.relayoutFrom = oldId
            pane.relayoutPackage = pane.packageName
            pane.relayoutCheckAt = SystemClock.uptimeMillis() + RELAYOUT_CHECK_MS
        }
        // With it goes what couldn't be moved.
        platform.release(old)
        log("pane ${pane.id}/${pane.generation}: now on display $nextId, which ${if (unlocked) "goes on" else "stops"} behind the phone's lock")
        send(pane, Wire.EV_ATTACHED) { putInt(Wire.KEY_DISPLAY_ID, nextId) }
        return true
    }

    private fun moved(taskId: Int, displayId: Int): Boolean = try {
        platform.moveTask(taskId, displayId)
        true
    } catch (e: Exception) {
        log("task $taskId could not move to display $displayId: $e")
        false
    }

    /** Reports the top activity of each pane's display when it changes. Called by the monitor thread. */
    fun poll() {
        val now = SystemClock.uptimeMillis()
        lookAtLock(now)
        keepInFront(now)
        val list = synchronized(lock) { panes.values.filter { it.display != null }.toList() }
        // What may not go on goes dark at once, all of it before anything else that takes its time.
        val behind = list.filter { it.unlocked && !goesOn(it) }
        val locked = behind.isNotEmpty() && platform.isLocked()
        if (locked) behind.forEach { hold(it, now) }
        for (pane in list) {
            val goesOn = goesOn(pane)
            if (goesOn || !locked) pane.heldSince = null
            when {
                goesOn && !pane.unlocked -> rehost(pane, unlocked = true)
                goesOn && pane.surface != null -> keepOn(pane, now)
                !goesOn && pane.unlocked && !locked -> rehost(pane, unlocked = false)
            }
        }
        val intended = synchronized(lock) { panes.values.mapNotNull { it.packageName }.toSet() }
        if (++polls % TRIM_EVERY_POLLS == 0) trimTasks()
        for (pane in list) {
            relayoutIfNeeded(pane, now)
            val epochAtStart = pane.readiness.epoch
            val tasks = safeTasks(pane.displayId)
            synchronized(lock) { tasks.forEach { seenTasks += it.taskId } }
            evictForeign(pane, tasks, intended)
            val top = tasks.firstOrNull()
            pane.topPackage = top?.topActivity?.packageName
            val component = top?.topActivity?.flattenToString()
            val visible = top?.visible == true
            // "On top and visible" is true while the app's starting window still covers it, while its window is not
            // visible to input, while it still moves, and right after a resize. Ready for input only once the
            // dispatcher's list says so (TouchDiagnostics.readiness); re-armed by every size change (settling).
            // Text that cannot tell never holds a pane back: the older rule applies.
            var inputReady = true
            var inputReason: String? = null
            var settling = false
            val pkg = top?.topActivity?.packageName
            val readyKey = "$component#${top?.taskId}"
            val look = visible && pkg != null && component != null && pane.readiness.needsLook(readyKey)
            pane.wantsLooks = look
            if (look) {
                val epoch = pane.readiness.epoch
                // After a resize only a text begun later counts. The panes that settle together share it.
                val since = if (pane.readiness.settlesSoon()) maxOf(now, pane.readiness.resizedAt + 1) else null
                val dump = dumps.read(since) ?: ""
                val r = TouchDiagnostics.readiness(
                    dump,
                    pane.displayId,
                    pkg,
                    pane.width,
                    pane.height,
                    pane.readiness.restingFrame()
                )
                val v = pane.readiness.record(readyKey, epoch, r) ?: continue // resized meanwhile: look again
                // Once per pane, and before it is said to be ready: a splash screen is a picture too, so without this a
                // secure app would count as running for a moment.
                if (v.ready && !pane.firstLookDone && pkg == synchronized(lock) { pane.packageName }) {
                    pane.firstLookDone = true
                    if (isSecure(pane, pkg) == true) tellPicture(pane, pkg, secure = true)
                }
                inputReady = v.ready
                settling = v.settling
                if (!v.ready) inputReason = v.reason
                diagnose(pane, dump, pkg, v)
            }
            // Whether the hosted app is still there under what is on top: covered (Back returns to it) or gone.
            val intendedPkg = synchronized(lock) { pane.packageName }
            val intendedTask = intendedPkg != null && tasks.any { t ->
                (t.baseActivity
                    ?: t.topActivity)?.packageName == intendedPkg || t.topActivity?.packageName == intendedPkg
            }
            val topDenied = policy.isDenied(pkg)
            // Said with the look itself: by the time the app hears of it the phone may be awake again.
            pane.phoneHides = !visible && (pane.phoneHides || platform.hidesApps())
            val phoneHides = pane.phoneHides
            val key = "$component|$visible|${top?.taskId}|$inputReady|$settling|$intendedTask|$topDenied|$phoneHides"
            val changed = synchronized(lock) {
                // A resize during this look: its own EV_RESIZED said settling; this older picture is not reported.
                if (panes[pane.id] !== pane || pane.lastTop == key || pane.readiness.epoch != epochAtStart) false else {
                    pane.lastTop = key
                    // Sent before the lock is given up: a resize that comes next is told after this, never before it.
                    send(pane, Wire.EV_TOP) {
                        putString(Wire.KEY_COMPONENT, component)
                        putBoolean(Wire.KEY_VISIBLE, visible)
                        putInt(Wire.KEY_TASK_ID, top?.taskId ?: -1)
                        putBoolean(Wire.KEY_INPUT_READY, inputReady)
                        inputReason?.let { putString(Wire.KEY_INPUT_REASON, it) }
                        putBoolean(Wire.KEY_SETTLING, settling)
                        putBoolean(Wire.KEY_INTENDED_TASK, intendedTask)
                        putBoolean(Wire.KEY_TOP_DENIED, topDenied)
                        putBoolean(Wire.KEY_PHONE_HIDES, phoneHides)
                    }
                    true
                }
            }
            if (changed) {
                log("pane ${pane.id}/${pane.generation}: top ${LogText.packageOf(component) ?: "nothing"} (visible $visible, input ${if (inputReady) "ready" else "not ready${if (settling) ", settling" else ""}: $inputReason"}, intended app's task ${if (intendedTask) "present" else "gone"}${if (topDenied) ", top is a denied surface" else ""})")
            }
        }
    }

    /**
     * The diagnostic capture: once per pane generation at its first look, and once when the text could not tell, what
     * the parser matched for the pane's display (field names, input states, frames; names reduced to packages).
     */
    private fun diagnose(pane: Pane, dump: String, pkg: String, v: PaneReadiness.Verdict) {
        val first = !pane.diagnosed
        val unknown = v.unknown && !pane.unknownDiagnosed
        if (!first && !unknown) return
        pane.diagnosed = true
        if (v.unknown) {
            pane.unknownDiagnosed = true
            log("pane ${pane.id}/${pane.generation}: input readiness not readable (${TouchDiagnostics.reduceText(v.reason.orEmpty())}); the older rule applies")
        }
        diag(
            "pane ${pane.id}/${pane.generation} ${if (unknown) "unknown" else "first look"}: ${
                TouchDiagnostics.capture(
                    dump,
                    pane.displayId,
                    pkg
                )
            }"
        )
    }

    private fun trimTasks() {
        val alive = try {
            platform.allRootTasks()?.map { it.taskId }?.toSet()
        } catch (e: Exception) {
            null
        } ?: return
        synchronized(lock) {
            seenTasks.retainAll(alive)
            evictions.retain(alive)
        }
    }

    /**
     * The pane displays are public (the keyboard needs it), so another app may launch onto one. A task whose app is not
     * one any pane intends (a pane's own app, or one moved there from another pane) is removed and reported; a failed
     * removal is tried again on the next polls ([Evictions]). The hosted app's own task is never touched, also when it
     * shows another app's activity on top, and neither is a denied surface the hosted app opened (Clock's
     * notification settings): that is reported as the app left, and input into it is refused until the user goes Back.
     */
    private fun evictForeign(pane: Pane, tasks: List<TaskSnapshot>, intended: Set<String>) {
        val candidates = synchronized(lock) {
            evictions.candidates(
                tasks.map { it.taskId to (it.baseActivity ?: it.topActivity)?.packageName },
                intended
            ) {
                policy.isDenied(it)
            }
        }
        for ((taskId, pkg) in candidates) {
            val removed = try {
                platform.removeTask(taskId)
            } catch (e: Exception) {
                log("pane ${pane.id}: task $taskId of $pkg not removed: $e")
                false
            }
            val outcome = synchronized(lock) {
                evictions.result(taskId, removed).also { if (it == Evictions.Outcome.GAVE_UP) evictionFailures++ }
            }
            val where = "task $taskId of $pkg appeared on the pane's display ${pane.displayId}"
            when (outcome) {
                Evictions.Outcome.EVICTED -> refused(
                    pane.id,
                    pane.generation,
                    TargetRefusal.FOREIGN_TASK,
                    "$where; evicted"
                )

                Evictions.Outcome.GAVE_UP -> refused(
                    pane.id,
                    pane.generation,
                    TargetRefusal.FOREIGN_TASK,
                    "$where; could not be removed"
                )

                Evictions.Outcome.RETRY -> log("pane ${pane.id}: $where; removal failed, tried again at the next poll")
            }
        }
    }

    /** Releases every pane, tells the app (if connected) that the companion ends. */
    fun shutdown(reason: String) {
        if (stopping) return
        stopping = true
        sound.close()
        releaseAll(notify = true)
        try {
            events?.onCompanionExiting(reason)
        } catch (_: RemoteException) {
            // The app is gone already.
        }
        if (!platform.awaitReleased()) log("not every display was released")
    }

// ------------------------------------------------------------------------------------------------ helpers

    private fun releaseAll(notify: Boolean) {
        synchronized(lock) {
            for (pane in panes.values.toList()) {
                try {
                    if (notify) closeLocked(pane) else releaseLocked(pane, removeTasks = true)
                } catch (e: Exception) {
                    log("pane ${pane.id}: could not release: $e")
                }
            }
            panes.clear()
        }
    }

    private fun closeLocked(pane: Pane) {
        releaseLocked(pane, removeTasks = true)
        send(pane, Wire.EV_CLOSED) {}
    }

    private fun releaseLocked(pane: Pane, removeTasks: Boolean) {
        if (panes[pane.id] === pane) panes.remove(pane.id)
        inputs.remove(pane.id, pane.input)
        pane.input.close()
        endTouchscreen(pane)
        val display = pane.display ?: return
        val tasks = if (removeTasks) safeTasks(pane.displayId).map { it.taskId } else emptyList()
        PaneRelease.release("pane ${pane.id}", tasks, platform::removeTask, { platform.release(display) }, log)
        pane.display = null
        pane.surface?.release()
        pane.surface = null
        log("pane ${pane.id}/${pane.generation}: display ${pane.displayId} released")
    }

    private fun current(paneId: Int, generation: Int): Pane? {
        val pane = panes[paneId] ?: return null
        return pane.takeIf { it.generation == generation && it.display != null }
    }

    /** The status for a call on a pane that is not current: stale (counted) or unknown. */
    private fun status(paneId: Int, generation: Int): Int = synchronized(lock) {
        val pane = panes[paneId]
        if (pane != null && pane.generation != generation) {
            stale++
            Wire.ERR_STALE
        } else {
            Wire.ERR_NO_PANE
        }
    }

    private fun topTask(displayId: Int) = safeTasks(displayId).firstOrNull()

    private fun safeTasks(displayId: Int) = try {
        platform.rootTasks(displayId)
    } catch (e: Exception) {
        log("could not read the tasks on display $displayId: $e")
        emptyList()
    }

    private fun error(
        paneId: Int,
        generation: Int,
        code: Int,
        message: String,
        refusal: String? = null,
        input: String? = null,
    ): Int {
        log("pane $paneId/$generation: ${Wire.statusName(code)}: $message")
        val host = events ?: run {
            dropped++
            log("pane $paneId/$generation: no app connected; the error event was dropped")
            return code
        }
        try {
            host.onPaneEvent(paneId, generation, Wire.EV_ERROR, Bundle().apply {
                putInt(Wire.KEY_CODE, code)
                putString(Wire.KEY_MESSAGE, message)
                refusal?.let { putString(Wire.KEY_REFUSAL, it) }
                input?.let { putString(Wire.KEY_INPUT, it) }
            })
        } catch (_: RemoteException) {
            // The app is gone; its death handler releases the panes.
        }
        return code
    }

    private companion object {
        const val RELAYOUT_MS = 250L
        const val RELAYOUT_CHECK_MS = 200L
        const val CLOSE_CANCEL_MS = 500L
        /** Just over the second between two looks at the app (CompanionMain), so that each of these is one. */
        const val POLL_IDLE_MS = 1_020L
        const val POLL_MS = 250L
        const val POLL_FAST_MS = 100L
        const val POLL_SETTLING_MS = 16L
        const val LOCK_LOOK_MS = 1_000L

        /** The phone's screen is off by then, whatever is said of the display. */
        const val STILL_MS = 1_500L

        /** Android lays its black layer over a new display within about half a second, if it does. */
        const val BLACK_LOOK_MS = 3_000L
        const val BLACK_TRIES = 3

        /** Autobahn closes the windows of a car that may not be used any more well before that. */
        const val HELD_MS = 3_000L
        const val TRIM_EVERY_POLLS = 20
        const val LEDGERS = 32
    }

    private inline fun send(pane: Pane, kind: Int, fill: Bundle.() -> Unit) {
        val host = events ?: run {
            dropped++
            log("pane ${pane.id}/${pane.generation}: no app connected; event $kind dropped")
            return
        }
        try {
            host.onPaneEvent(pane.id, pane.generation, kind, Bundle().apply(fill))
        } catch (_: RemoteException) {
            // As above.
        }
    }
}
