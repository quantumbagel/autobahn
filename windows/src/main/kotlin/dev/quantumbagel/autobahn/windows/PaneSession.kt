// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import dev.quantumbagel.autobahn.windows.pane.MissedAction
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneSizes
import dev.quantumbagel.autobahn.windows.pane.PaneStage
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.StageRules
import dev.quantumbagel.autobahn.windows.pane.TouchReport
import dev.quantumbagel.autobahn.windows.pane.WireGeneration
import dev.quantumbagel.autobahn.windows.wire.Wire

/** A surface a pane view offers, with its size and the density for the app's display. [onCar]: it is part of the car's picture. */
internal class PaneSurface(val surface: Surface, val width: Int, val height: Int, val dpi: Int, val onCar: Boolean)

/**
 * The view that shows a [PaneSession] (or waits to show it again). [WindowHost] and the session call it on the main
 * thread; `AppPaneView` implements it.
 */
internal interface PaneOwner {
    fun onPaneEvent(event: PaneEvent)
    fun onNotice(notice: PaneNotice)

    /** The state became [PaneState.Attached]: look for a real frame on the surface. */
    fun needsFrame()

    /** The companion said why the picture is dark. */
    fun pictureExplained()

    /** Laid out and shown, so a drawing surface should exist (or appear soon). */
    val surfaceExpected: Boolean

    /** The owner's valid surface, or null. */
    fun currentSurface(): PaneSurface?

    /**
     * The phone is locked, or was a moment ago: an app that ran before keeps its window, but what is seen in it isn't the
     * app. False for a window in the car whose app goes on meanwhile ([WindowHost.whileLocked]).
     */
    val isLocked: Boolean

    /** The surface did not appear: make the view create it again. */
    fun renewSurface()

    /** This view no longer shows the pane: it moved to another view, or a newer generation replaced it. */
    fun shownElsewhere(notice: PaneNotice)

    /** The pane came back to this view, which showed it before. */
    fun takenBack(session: PaneSession, notice: PaneNotice)

    /** The pane this view was waiting for ended by itself while another view showed it. */
    fun waitEnded(state: PaneState)
}

/**
 * Holds a parked [PaneSession] in place of the view that went away, so neither the view nor its window is kept for it.
 * What happens to the pane meanwhile (it is closed in the end, the companion goes) still reaches the host's [events].
 */
internal class ParkedOwner(private val events: ((PaneEvent) -> Unit)?) : PaneOwner {
    override fun onPaneEvent(event: PaneEvent) {
        events?.invoke(event)
    }

    override fun onNotice(notice: PaneNotice) = Unit
    override fun needsFrame() = Unit
    override fun pictureExplained() = Unit
    override val surfaceExpected: Boolean get() = false
    override fun currentSurface(): PaneSurface? = null
    override val isLocked: Boolean get() = false
    override fun renewSurface() = Unit
    override fun shownElsewhere(notice: PaneNotice) = Unit
    override fun takenBack(session: PaneSession, notice: PaneNotice) = Unit
    override fun waitEnded(state: PaneState) = Unit
}

/**
 * One generation of one pane, on the app side: the [PaneMachine] fed with the companion's events and the pane view's
 * frame checks, the stage deadlines and the one automatic retry. Its [owner] is the view showing it; a handover changes
 * the owner and keeps everything else (the companion's display, the app's task). Main thread only.
 */
internal class PaneSession(
    private val host: WindowHost,
    val paneId: Int,
    val generation: Int,
    val target: PaneTarget,
    owner: PaneOwner,
) {
    var owner: PaneOwner = owner
        private set

    private var attempt = 0
    private var machine = PaneMachine(paneId, generation, target.packageName)
    private var opened = false
    private var lastTop: String? = null
    private var retriesLeft = host.paneDeadlines.automaticRetries
    private var armedStage: PaneStage? = null
    private var armedToken = 0
    private var sizes = PaneSizes()

    /** The generation the companion sees for the current attempt ([WireGeneration]). */
    val wireGeneration: Int get() = WireGeneration.of(generation, attempt)

    val state: PaneState get() = machine.state
    val forwardsTouch: Boolean get() = machine.forwardsTouch && host.isOn()

    /** Why a touch is not forwarded now, when it is not ([forwardsTouch] false). */
    val notForwardedBecause: DeclineReason
        get() = when {
            machine.isSettling -> DeclineReason.SETTLING
            machine.appHasLeft -> DeclineReason.APP_LEFT
            else -> DeclineReason.NOT_INTERACTIVE
        }

    /** The touch-down time of a gesture the host's lane dropped (its later events are dropped too). Main thread. */
    var droppingGesture: Long = Long.MIN_VALUE
    val displayId: Int get() = machine.currentDisplayId
    val isOpened: Boolean get() = opened
    val isFinished: Boolean get() = machine.state.isTerminal

    /** The app was confirmed on screen in this attempt. */
    val wasEverConfirmed: Boolean get() = machine.wasEverConfirmed
    val intendedPackage: String get() = machine.intendedPackage
    val topComponent: String? get() = lastTop

    /** Automatic retries made, and why the last one was needed. */
    var retries: Int = 0
        private set
    var lastRetryReason: String? = null
        private set

    /** What the platform showed when the first touch-down of this generation was injected (null until then). */
    var firstTouch: TouchReport? = null
        private set
    private var firstDownAt = -1L

    /** When the request was sent and when the pane first became interactive (uptime ms, -1 if not yet). */
    var requestedAt: Long = -1
        private set
    var interactiveAt: Long = -1
        private set

    init {
        emit(machine.start())
    }

    /** The owner's surface: the first request, or the display moves to it (a handover, a new surface after suspend). */
    fun useSurface(s: PaneSurface) {
        if (isFinished) return
        sizes.give(PaneSizes.Size(s.width, s.height, s.dpi))
        if (!opened) {
            opened = true
            if (requestedAt < 0) requestedAt = SystemClock.uptimeMillis()
            host.open(this, s)
            refresh()
        } else {
            host.setSurface(this, s, wait = false)
        }
    }

    fun suspend(wait: Boolean) {
        if (!opened || isFinished) return
        host.setSurface(this, null, wait)
        // The companion says so too, but later, and a view that takes the pane over meanwhile would take its app for drawn.
        emit(machine.suspended())
    }

    fun resize(width: Int, height: Int, dpi: Int) {
        if (!opened || isFinished) return
        when (sizes.ask(PaneSizes.Size(width, height, dpi))) {
            is PaneSizes.Answer.Give -> host.resize(this, width, height, dpi)
            // Nothing will be said about it by the companion, and the view may wait to hear it.
            PaneSizes.Answer.HasIt -> owner.onPaneEvent(PaneEvent.Resized(paneId, generation, width, height, dpi))
            PaneSizes.Answer.Later -> Unit
        }
    }

    fun focus() {
        if (opened && !isFinished) host.focus(this)
    }

    fun back() {
        if (opened && !isFinished) host.back(this)
    }

    fun key(event: android.view.KeyEvent) {
        if (opened && !isFinished) host.key(this, event)
    }

    fun touch(action: Int, downTime: Long, eventTime: Long, ids: IntArray, coords: FloatArray) {
        if (!opened || isFinished) return
        if (firstDownAt < 0 && (action and 0xff) == android.view.MotionEvent.ACTION_DOWN) firstDownAt =
            SystemClock.uptimeMillis()
        host.touch(this, action, downTime, eventTime, ids, coords)
    }

    /** Another view shows this session now (a handover or a hand-back). The stage clocks start again for it. */
    fun moveTo(next: PaneOwner) {
        owner = next
        disarm()
        refresh()
    }

    /** The pane view saw a real frame on its surface. */
    fun frameSeen() = emit(machine.frameSeen())

    /** The app is on a screen that forbids being shown here. */
    var isProtected = false
        private set

    /** The pane view sees one plain dark colour: the companion is asked why ([Wire.EV_PICTURE]). */
    fun pictureDark() {
        if (opened && !isFinished) host.explainPicture(this)
    }

    /** The pane view sees something: whatever was forbidden is not on screen any more. */
    fun pictureThere() = setProtected(false)

    private fun setProtected(on: Boolean) {
        if (isProtected == on || isFinished) return
        isProtected = on
        owner.onPaneEvent(PaneEvent.Protected(paneId, generation, on))
    }

    private fun pictureExplained(protected: Boolean) {
        if (isFinished) return
        owner.pictureExplained()
        if (protected && !machine.wasEverConfirmed) {
            // Nothing of it can be seen or used here, and it was not in use yet: it need not run on.
            if (opened && host.isOn()) host.close(this)
            return fail("${target.packageName} does not allow being shown in a window", PaneFailure.PROTECTED)
        }
        frameSeen()
        setProtected(protected)
    }

    /** The caller closed the pane. */
    fun close() {
        if (opened && !isFinished && host.isOn()) host.close(this, unneeded = true)
        emit(machine.closed())
        host.forget(this)
    }

    /** A newer generation took this pane id: the companion is told to close this one; its late events are ignored. */
    fun replaced() {
        if (opened && !isFinished && host.isOn()) host.close(this)
        emit(machine.closed())
    }

    fun companionGone(reason: String) = fail(reason, PaneFailure.COMPANION_GONE)

    /** A two-way call of attempt [wire] failed with [status]. Calls of an attempt that was replaced are ignored. */
    fun callFailed(op: String, status: Int, wire: Int) {
        if (wire != wireGeneration || status == Wire.ERR_STALE) return
        if (op == "resize" || op == "resume") sizes.failed()
        if (op == "open" || op == "resume") fail("$op: ${Wire.statusName(status)}", PaneFailure.REQUEST_FAILED)
    }

    fun onCompanionEvent(kind: Int, data: Bundle) {
        when (kind) {
            Wire.EV_ATTACHED -> emit(machine.attached(data.getInt(Wire.KEY_DISPLAY_ID, -1)))
            Wire.EV_LAUNCHED -> Unit
            Wire.EV_TOP -> {
                lastTop = data.getString(Wire.KEY_COMPONENT)
                emit(
                    machine.topReported(
                        lastTop, data.getBoolean(Wire.KEY_VISIBLE),
                        inputReady = data.getBoolean(Wire.KEY_INPUT_READY, true),
                        notReadyReason = data.getString(Wire.KEY_INPUT_REASON),
                        intendedTaskPresent = data.getBoolean(Wire.KEY_INTENDED_TASK, true),
                        topDenied = data.getBoolean(Wire.KEY_TOP_DENIED, false),
                        settling = data.getBoolean(Wire.KEY_SETTLING, false),
                        phoneHides = data.getBoolean(Wire.KEY_PHONE_HIDES, false),
                    )
                )
                asks(machine.asksFirst)
                if (!data.getBoolean(Wire.KEY_SETTLING, false)) sizes.settled()?.let { resize(it.width, it.height, it.dpi) }
            }

            Wire.EV_RESIZED -> {
                sizes.begun()
                owner.onPaneEvent(
                    PaneEvent.Resized(
                        paneId,
                        generation,
                        data.getInt(Wire.KEY_WIDTH),
                        data.getInt(Wire.KEY_HEIGHT),
                        data.getInt(Wire.KEY_DPI)
                    ),
                )
                if (data.getBoolean(Wire.KEY_SETTLING, false)) emit(machine.resizing())
            }

            Wire.EV_PICTURE -> pictureExplained(data.getBoolean(Wire.KEY_PROTECTED, false))

            Wire.EV_SUSPENDED -> emit(machine.suspended())
            Wire.EV_RESUMED -> {
                sizes.begun()
                emit(machine.resumed())
                if (data.getBoolean(Wire.KEY_SETTLING, false)) emit(machine.resizing())
            }

            Wire.EV_TASK_MOVED -> {
                val pkg = data.getString(Wire.KEY_PACKAGE)
                val toHere = data.getInt(Wire.KEY_DISPLAY_ID, -1) == machine.currentDisplayId
                if (toHere && pkg != null) emit(machine.retarget(pkg))
                if (data.getBoolean(Wire.KEY_SETTLING, false)) emit(machine.resizing())
            }

            Wire.EV_INPUT_DECLINED -> {
                val name = data.getString(Wire.KEY_DECLINE)
                val reason = DeclineReason.entries.firstOrNull { it.name == name } ?: DeclineReason.NOT_INTERACTIVE
                host.declined(
                    owner,
                    PaneNotice.InputDeclined(paneId, generation, data.getString(Wire.KEY_INPUT) ?: "touch", reason)
                )
            }

            Wire.EV_ERROR -> {
                val code = data.getInt(Wire.KEY_CODE)
                val message = data.getString(Wire.KEY_MESSAGE) ?: Wire.statusName(code)
                val refusal = data.getString(Wire.KEY_REFUSAL)
                owner.onPaneEvent(PaneEvent.Error(paneId, generation, code, message, refusal))
                val input = data.getString(Wire.KEY_INPUT)
                if (code == Wire.ERR_REFUSED && input != null) {
                    host.declined(
                        owner,
                        PaneNotice.InputDeclined(paneId, generation, input, DeclineReason.DENIED_SURFACE)
                    )
                }
                // Before the app was ever confirmed, a failed open ends the pane; later errors (Back, focus) do not.
                if (!machine.wasEverConfirmed && code != Wire.ERR_STALE) fail(message, PaneFailure.REQUEST_FAILED)
            }

            // The companion closed it. After a failure that is our own clean-up of the failed attempt: the pane stays
            // Failed with its reason (only the caller's close() turns a failed pane into Closed).
            Wire.EV_CLOSED -> if (!isFinished) emit(machine.closed())

            Wire.EV_FIRST_TOUCH -> {
                val report = TouchReport(
                    delivered = data.getBoolean(Wire.KEY_DELIVERED),
                    msAfterInteractive = if (interactiveAt >= 0 && firstDownAt >= 0) firstDownAt - interactiveAt else -1,
                    topComponent = data.getString(Wire.KEY_COMPONENT),
                    topVisible = data.getBoolean(Wire.KEY_VISIBLE),
                    taskFocused = if (data.containsKey(Wire.KEY_TASK_FOCUSED)) data.getBoolean(Wire.KEY_TASK_FOCUSED) else null,
                    taskRunning = if (data.containsKey(Wire.KEY_TASK_RUNNING)) data.getBoolean(Wire.KEY_TASK_RUNNING) else null,
                    inputFocus = data.getString(Wire.KEY_INPUT_FOCUS),
                    focusRequest = data.getString(Wire.KEY_FOCUS_REQUEST),
                    appWindow = data.getString(Wire.KEY_APP_WINDOW),
                    startingWindow = data.getString(Wire.KEY_STARTING_WINDOW),
                    diagnosed = data.getBoolean(Wire.KEY_DIAGNOSED),
                )
                firstTouch = report
                report.problem(machine.intendedPackage)?.let {
                    android.util.Log.w(WindowHost.TAG, "pane $paneId/$generation: first touch may not have landed: $it")
                }
                host.notice(owner, PaneNotice.FirstTouch(paneId, generation, report))
            }
        }
    }

    /**
     * Re-evaluates which stage the pane waits on (after a state change, a new owner, the owner's view being laid out or
     * hidden). A stage's clock starts when the pane enters it and is not reset by unrelated events.
     */
    fun refresh() {
        val stage = if (isFinished) null else pendingStage()
        if (stage == armedStage) return
        disarm()
        if (stage == null) return
        armedStage = stage
        val token = armedToken
        host.post(host.paneDeadlines.millis(stage)) { if (token == armedToken && armedStage == stage) missed(stage) }
    }

    /** An app that ran before is waited for only while it comes back into sight with a new surface. */
    private fun pendingStage(): PaneStage? = StageRules.pending(
        machine.state, opened, owner.surfaceExpected, machine.wasEverConfirmed && !machine.isReturning
    )

    /** Its app ran before and can't draw until the phone is unlocked: no frame seen meanwhile is its own, and it isn't late. */
    val waitsForUnlock: Boolean
        get() = machine.wasEverConfirmed && (state is PaneState.Attached || state is PaneState.Settling) && owner.isLocked

    private fun disarm() {
        armedStage = null
        armedToken++
    }

    private fun missed(stage: PaneStage) {
        disarm()
        if (isFinished) return
        // Still waiting on the same stage? (The view may have left the screen without a callback that says so.)
        if (pendingStage() != stage || waitsForUnlock) {
            refresh()
            return
        }
        val millis = host.paneDeadlines.millis(stage)
        // Package names only: the sentence is shown and logged.
        val onTop = lastTop?.let { ComponentName.unflattenFromString(it)?.packageName }
        val reason = StageRules.sentence(stage, millis, target.packageName, onTop) +
                (machine.inputNotReadyReason?.takeIf { stage == PaneStage.CONFIRM }?.let { "; $it" } ?: "")
        when (StageRules.onMissed(stage, retriesLeft, machine.wasEverConfirmed)) {
            MissedAction.FAIL -> {
                // Whatever this attempt made on the companion's side goes; nothing waits for it any more.
                if (opened && host.isOn()) host.close(this)
                fail(reason, stage.failure)
            }

            MissedAction.NEW_ATTEMPT -> {
                noteRetry(stage, reason)
                if (opened && host.isOn()) host.close(this)
                // A newer generation to the companion, so this attempt's late events and call results are dropped.
                attempt++
                host.retargetGate(this)
                opened = false
                lastTop = null
                machine = PaneMachine(paneId, generation, target.packageName)
                sizes = PaneSizes()
                emit(machine.start())
                owner.currentSurface()?.let { useSurface(it) }
            }

            MissedAction.RESEND_SURFACE -> {
                noteRetry(stage, reason)
                owner.currentSurface()?.let { useSurface(it) }
            }

            MissedAction.RENEW_SURFACE -> {
                noteRetry(stage, reason)
                owner.renewSurface()
            }
        }
        refresh()
    }

    /** Since which report such a screen is on top ([PaneMachine.asksFirst]); 0: none is. */
    private var asking = 0

    /** An app that never showed anything of its own waits behind such a screen for good. One that passes by is given time to. */
    private fun asks(now: Boolean) {
        if (!now) {
            asking = 0
            return
        }
        if (asking != 0) return
        val mine = ++askings
        asking = mine
        host.post(ASKS_MS) {
            if (asking != mine || isFinished || machine.wasEverConfirmed) return@post
            if (opened && host.isOn()) host.close(this)
            fail("${target.packageName} asks for something first", PaneFailure.ASKS_FIRST)
        }
    }

    private var askings = 0

    private fun noteRetry(stage: PaneStage, reason: String) {
        retriesLeft--
        retries++
        lastRetryReason = reason
        host.notice(owner, PaneNotice.Retrying(paneId, generation, stage.failure, reason))
    }

    private fun fail(reason: String, failure: PaneFailure) {
        if (isFinished) return
        emit(machine.failed(reason, failure))
    }

    private fun emit(events: List<PaneEvent>) {
        for (e in events) {
            host.displays.follow(e)
            if (e is PaneEvent.StateChanged && e.state is PaneState.Attached) owner.needsFrame()
            if (e is PaneEvent.StateChanged && e.state is PaneState.Interactive) {
                if (interactiveAt < 0) interactiveAt = SystemClock.uptimeMillis()
                // It runs, so whatever goes wrong next is another matter and may be tried again too.
                retriesLeft = host.paneDeadlines.automaticRetries
            }
            owner.onPaneEvent(e)
        }
        if (events.isEmpty()) return
        if (isFinished) {
            disarm()
            host.finished(this)
        } else {
            refresh()
        }
    }

    private companion object {
        /** Longer than a screen of Android's that only passes by. */
        const val ASKS_MS = 1_500L
    }
}
