// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.core.view.isVisible
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.PaneOwner
import dev.quantumbagel.autobahn.windows.PaneSession
import dev.quantumbagel.autobahn.windows.PaneSurface
import dev.quantumbagel.autobahn.windows.PaneTarget
import dev.quantumbagel.autobahn.windows.R
import dev.quantumbagel.autobahn.windows.WindowHost
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Shows one app in this view's rectangle (the caller lays the view out; a new size resizes the app's display).
 *
 * With App windows on, a [SurfaceView] fills the rectangle minus the insets of [displayParams]; the companion renders
 * the app's display into it. Touch is forwarded only once the pane is [PaneState.Interactive] (a real frame and the
 * intended app on top) and while the interaction gate allows it. The gate **denies until the caller sets it**
 * ([interactionAllowed] or, better, [interactionPolicy]) and is asked again at every forwarded event, Back and
 * key-focus request; when it turns false mid-gesture the app gets ACTION_CANCEL and nothing more of that gesture.
 *
 * Whenever the app is not on screen the view says why ([PaneSays]) with the app's icon and name, in the host's [look]:
 * the host's own [cover] first, else that the app starts or failed, or that App windows is off with Turn on for
 * [onOpenGuide]. An app that only comes back (a new surface) has its icon and name there without a word, unless it takes
 * long. It starts nothing by itself.
 *
 * Works in an Activity window and in a `Presentation` on an app-owned virtual display: the SurfaceView is part of
 * that window, so the app's pixels become part of that display's output. Main thread only.
 *
 * **Several views, one pane id** (the phone's window and the car's presentation): binding never throws.
 * - A **newer generation** replaces the older one wherever it is shown; the older generation's view shows
 *   "Showing on another display" ([PaneNotice.Replaced]).
 * - The **same generation** bound in a second view is a **handover**: the app's display moves to the new view's
 *   surface, the app is not started again and keeps its state, and the earlier view shows "Showing on another display"
 *   ([PaneNotice.HandedOver]). When the newer view lets go ([release], or a bind to something else), the pane goes back
 *   to the earlier view ([PaneNotice.HandedBack]); [claim] takes it back explicitly. Binding the same values again does
 *   nothing, so two hosts that recompose do not pull the pane back and forth.
 * - An **older generation** bound late is ignored and counted ([PaneNotice.OlderGenerationIgnored]).
 *
 * Every stage of the start has a deadline ([WindowHost.paneDeadlines]) and one automatic retry at most; then the
 * pane fails with a typed [PaneFailure].
 */
class AppPaneView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {
    /** The process's host unless a test supplies another. */
    var host: WindowHost = WindowHost.get(context)

    /** Every [PaneEvent] of the current generation. */
    var onEvent: ((PaneEvent) -> Unit)? = null

    /** The placeholder's button: open the App windows page. */
    var onOpenGuide: (() -> Unit)? = null

    /** The buttons of [cover]. */
    var onCoverAction: (() -> Unit)? = null
    var onCoverSecondAction: (() -> Unit)? = null
    var onCoverThirdAction: (() -> Unit)? = null

    /**
     * Asked when the view is released: true while the host still has a place for this pane and only stopped drawing it.
     * The app then keeps running out of sight for `PaneDeadlines.keepMillis` and the next view that binds the same pane
     * id and generation shows it as it was. Without an answer a released pane is closed.
     */
    var keepWhenReleased: (() -> Boolean)? = null

    /** Handovers, ignored misuse and automatic retries that concern this view ([PaneNotice]). */
    var onNotice: ((PaneNotice) -> Unit)? = null

    /** This view is part of the car's picture, so [WindowHost.carConnected] is about its app too. Set before [bind]. */
    var onCar: Boolean = false

    private val gate = InteractionGate()

    /**
     * A fixed touch, Back and key-focus permission. **False until set** (fail closed). Reading it evaluates the gate now
     * ([interactionPolicy] when one is set). Setting false cancels a gesture in progress.
     */
    var interactionAllowed: Boolean
        get() = gate.allowed()
        set(value) {
            gate.fixed = value
            reevaluateInteraction()
        }

    /**
     * A live permission, asked at the moment of every forwarded touch event, Back and key-focus request, and once a
     * frame while a gesture is being forwarded; when set, it alone decides ([interactionAllowed]'s fixed value is then
     * ignored). Must be cheap and main-thread safe (a read of a `StateFlow` value is the intended use); throwing counts
     * as "deny". Null (the default) uses [interactionAllowed].
     */
    var interactionPolicy: (() -> Boolean)?
        get() = gate.provider
        set(value) {
            gate.provider = value
            reevaluateInteraction()
        }

    /** An off-screen view can stay attached. Give its keyboard back as well as cancelling a gesture. */
    fun reevaluateInteraction() {
        if (gate.allowed()) return
        OneFocus.gone(this)
        if (forwarding) {
            cancelGesture()
            declinedTouch(DeclineReason.INTERACTION_GATE)
        }
    }

    /** Inputs this view declined: touches, Back and key-focus requests ([PaneNotice.InputDeclined], before rate-limiting). */
    var inputsDeclined = 0
        private set

    private val gateWatch = object : Runnable {
        override fun run() {
            if (!forwarding) return
            if (!gate.allowed()) {
                cancelGesture()
                declinedTouch(DeclineReason.INTERACTION_GATE)
            } else {
                postOnAnimation(this)
            }
        }
    }

    var displayParams: PaneDisplayParams = PaneDisplayParams()
        set(value) {
            if (field == value) return
            val old = field
            field = value
            if (old.preferredFps != value.preferredFps) surface?.let { voteFrameRate(it, value.preferredFps) }
            (surfaceView.layoutParams as LayoutParams).setMargins(
                value.insetLeft,
                value.insetTop,
                value.insetRight,
                value.insetBottom
            )
            surfaceView.requestLayout()
            // A new density mostly comes with a new size, which is laid out later in this frame: they go out as one.
            if (value.densityDpi != old.densityDpi) {
                removeCallbacks(sendSize)
                postOnAnimation(sendSize)
            }
        }

    val paneId: Int get() = binding?.paneId ?: -1
    val generation: Int get() = binding?.generation ?: -1
    val target: PaneTarget? get() = binding?.target

    /** The current generation's state, or null when no pane is open (mode off, or not bound). */
    val paneState: PaneState?
        get() {
            val state = settledState
            // The app is ready before it can be seen: a touch on what still covers it is not for it, so it isn't interactive yet.
            return if (state is PaneState.Interactive && resizeCover.holdsTouches) PaneState.Settling(state.displayId, state.component) else state
        }

    /** [paneState] as the companion and the frames have it, whatever covers the app here. */
    internal val settledState: PaneState? get() = session?.state

    /** The pane's virtual display, or -1. */
    val displayId: Int get() = session?.displayId ?: -1

    /** What the companion last reported on top of the pane's display (`package/class`). */
    val topComponent: String? get() = session?.topComponent

    /** True while another view shows this view's pane (a handover, or a newer generation elsewhere). */
    val isShownElsewhere: Boolean get() = shownElsewhere

    /** The platform's state at this generation's first forwarded touch-down ([PaneNotice.FirstTouch]), or null. */
    val firstTouch: TouchReport? get() = session?.firstTouch

    /** Automatic retries of the current generation, and why the last one was made. */
    val retries: Int get() = session?.retries ?: 0
    val lastRetryReason: String? get() = session?.lastRetryReason

    /** Pane coordinates to display pixels, for the current size. */
    val geometry: PaneGeometry
        get() = PaneGeometry(
            width,
            height,
            displayParams,
            surfaceWidth.coerceAtLeast(1),
            surfaceHeight.coerceAtLeast(1)
        )

    /** Luma variance of the frame that made the pane "frame seen" (diagnostics). */
    val firstFrameVariance: Double get() = watcher.lastVariance

    private data class Binding(val paneId: Int, val generation: Int, val target: PaneTarget)

    private var binding: Binding? = null
    private var session: PaneSession? = null
    private var mode: ModeState = ModeState.Off
    private var scope: CoroutineScope? = null
    private var surface: Surface? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var openedDpi = 0

    /** The session has no surface of this view's: it gets the next one (after suspend, or a handover without one). */
    private var needsSurface = false
    private var shownElsewhere = false

    /** Shown elsewhere by a handover (it comes back), not by a newer generation. */
    private var elsewhereComesBack = false
    private var forwarding = false
    private var lastIds = IntArray(0)
    private var lastCoords = FloatArray(0)

    private val surfaceView = SurfaceView(context).apply {
        holder.setFormat(PixelFormat.RGBA_8888)
        visibility = GONE
    }
    internal val resizeCover = ResizeCover(this, surfaceView, { session?.isProtected != false }, ::refreshWords)

    /** Shows only [part] of the app, in this view's pixels; null shows all of it. See [AppPaneController.crop]. */
    fun crop(part: android.graphics.Rect?) {
        // The app's surface may be smaller than this view (insets), and is cropped in its own pixels.
        val own = part?.let { android.graphics.Rect(it).apply { offset(-surfaceView.left, -surfaceView.top) } }
        if (own != surfaceView.clipBounds) surfaceView.clipBounds = own
    }

    private val watcher = FrameWatcher(
        surfaceView,
        waits = { session?.waitsForUnlock == true },
        acceptUniform = { session?.topComponent?.substringBefore('/') == session?.intendedPackage },
        onFrame = { session?.frameSeen() },
        onDark = { session?.pictureDark() },
        onSomething = { session?.pictureThere() },
    )

    private val placeholder = PanePlaceholder(context, PaneLook.plain(resources.displayMetrics.density)).apply {
        onAction = { if (cover != null) onCoverAction?.invoke() else onOpenGuide?.invoke() }
        onSecondAction = { onCoverSecondAction?.invoke() }
        onThirdAction = { onCoverThirdAction?.invoke() }
    }

    /** The host's colours and sizes for what the view says itself. */
    var look: PaneLook
        get() = placeholder.look
        set(value) {
            if (placeholder.look == value) return
            placeholder.look = value
            setBackgroundColor(value.background)
        }

    /** The host's own words over the pane, or null to show the app (or what the view says by itself). */
    var cover: PaneCover? = null
        set(value) {
            if (field == value) return
            field = value
            if (value != null) {
                OneFocus.gone(this)
                resizeCover.clear()
            }
            refreshWords()
        }

    /** This attempt failed, also when another view was showing it. */
    private var failed = false

    /** See [AppPaneController.isWaking]. */
    internal var isWaking by mutableStateOf(false)
        private set

    /** The app has a surface to draw on and hasn't yet; [late] once that takes long. Without one, or behind the lock, it can't. */
    private var awaited = false
    private var late = false
    private val lateNow = object : Runnable {
        override fun run() {
            if (session?.waitsForUnlock == true) {
                postDelayed(this, LATE_MS)
                return
            }
            late = true
            refreshWords()
        }
    }

    init {
        setBackgroundColor(look.background)
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(resizeCover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(placeholder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                displayParams.preferredFps?.let { voteFrameRate(holder.surface, it) }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                val changed = width != surfaceWidth || height != surfaceHeight
                surface = holder.surface
                surfaceWidth = width
                surfaceHeight = height
                val s = session ?: return
                when {
                    !s.isOpened || needsSurface -> giveSurface(s)
                    changed -> resizeIfOpen()
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                resizeCover.clear()
                surface = null
                watcher.stop()
                cancelGesture()
                val s = session ?: return
                if (s.isOpened && !s.isFinished) {
                    needsSurface = true
                    s.suspend(wait = true)
                }
                s.refresh()
            }
        })
        // Inside a Compose AndroidView the SurfaceView can be given its size by a layout pass that runs during the
        // window's draw, after the pre-draw in which a SurfaceView creates its surface. Without another frame it then
        // never gets one: no surfaceChanged, so the pane was never requested (observed on API 37, 10 of 10 when the
        // mode turned on under a still screen). One more frame lets it create the surface.
        surfaceView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.visibility == VISIBLE && v.width > 0 && v.height > 0 && !surfaceView.holder.surface.isValid) {
                postInvalidateOnAnimation()
            }
            session?.refresh()
        }
        refreshWords()
    }

    private val keyguard by lazy { context.getSystemService(KeyguardManager::class.java) }
    private val power by lazy { context.getSystemService(PowerManager::class.java) }
    private var lockedAt = Long.MIN_VALUE / 2

    /** The phone is locked, or was so lately that the lock screen's own clock may still be on the pane's display. */
    private fun underLock(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (keyguard?.isKeyguardLocked == true) lockedAt = now
        return now - lockedAt < LOCK_LEAVES_MS
    }

    /** What the session and the host see of this view. */
    private val owner = object : PaneOwner {
        override fun onPaneEvent(event: PaneEvent) = this@AppPaneView.onPaneEvent(event)

        override fun onNotice(notice: PaneNotice) {
            onNotice?.invoke(notice)
        }

        override fun needsFrame() {
            if (surface != null) watcher.start(returning = session?.wasEverConfirmed == true)
        }

        override fun pictureExplained() = watcher.answered()

        override val surfaceExpected: Boolean
            get() = isAttachedToWindow && windowVisibility == VISIBLE && isShown &&
                    surfaceView.visibility == VISIBLE && surfaceView.width > 0 && surfaceView.height > 0

        override fun currentSurface(): PaneSurface? {
            val sf = surface ?: return null
            if (!sf.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return null
            openedDpi = dpi()
            return PaneSurface(sf, surfaceWidth, surfaceHeight, openedDpi, onCar)
        }

        override val isLocked: Boolean get() = (underLock() || power?.isInteractive == false) && !(onCar && host.whileLocked.value == WhileLocked.ON)

        override fun renewSurface() {
            if (session == null) return
            surfaceView.visibility = GONE
            post {
                if (session == null) return@post
                surfaceView.visibility = VISIBLE
                surfaceView.requestLayout()
                postInvalidateOnAnimation()
            }
        }

        override fun shownElsewhere(notice: PaneNotice) {
            watcher.stop()
            cancelGesture()
            session = null
            needsSurface = false
            shownElsewhere = true
            elsewhereComesBack = notice is PaneNotice.HandedOver
            onNotice?.invoke(notice)
            hideSurface()
        }

        override fun takenBack(session: PaneSession, notice: PaneNotice) {
            shownElsewhere = false
            this@AppPaneView.session = session
            onNotice?.invoke(notice)
            showSurfaceView()
            takeSurface(session)
        }

        override fun waitEnded(state: PaneState) {
            shownElsewhere = false
            failed = state is PaneState.Failed
            hideSurface()
        }
    }

    /**
     * Shows [target] as generation [generation] of pane [paneId]. A new generation of the same pane replaces the
     * current one (its late events are ignored from now on); a new pane id closes the current pane first.
     */
    fun bind(paneId: Int, generation: Int, target: PaneTarget) {
        val next = Binding(paneId, generation, target)
        if (next == binding) return
        val b = binding
        // The same app under another name: only the words change.
        if (b != null && b.copy(target = target) == next && b.target.copy(label = target.label) == target) {
            binding = next
            return refreshWords()
        }
        // The same pane and generation with another target: the old one is closed, not handed to anyone.
        if (b != null && b.paneId == paneId && b.generation == generation) session?.let {
            host.discard(owner, it)
            session = null
        }
        letGo()
        binding = next
        forwarding = false
        if (mode is ModeState.On) startSession() else hideSurface()
    }

    /**
     * Shows this view's pane here again while another view shows it (after a handover): the same handover, the other
     * way. Does nothing when this view already shows it, or binds nothing.
     */
    fun claim() {
        if (!shownElsewhere || binding == null || mode !is ModeState.On) return
        shownElsewhere = false
        startSession()
    }

    /** Sends Back to the app in the pane, if the interaction gate allows it now. */
    fun back() {
        val s = session ?: return
        if (!gate.allowed()) return declined(s, "back")
        s.back()
    }

    /**
     * Sends one edge of a key to the app in the pane, if the interaction gate allows it now. Only keys that move or press
     * focus get through (Tab, the directions, their centre, Enter). True when the pane took it, sent or declined.
     */
    fun key(event: android.view.KeyEvent): Boolean {
        val s = session ?: return false
        // Declining the release as well would leave the app with a key that never comes up.
        if (gate.allowed() || event.action == android.view.KeyEvent.ACTION_UP) s.key(event) else declined(s, "key")
        return true
    }

    /**
     * Gives the app in the pane key focus (the keyboard opens inside the pane), if the interaction gate allows it now.
     * The companion does it by itself after every touch-down that reached the app.
     */
    fun focusApp() {
        val s = session ?: return
        if (!gate.allowed()) return declined(s, "focus")
        s.focus()
    }

    private fun declined(s: PaneSession, input: String, reason: DeclineReason = DeclineReason.INTERACTION_GATE) {
        inputsDeclined++
        host.declined(owner, PaneNotice.InputDeclined(s.paneId, s.generation, input, reason))
    }

    private fun declinedTouch(reason: DeclineReason) {
        val s = session ?: return
        declined(s, "touch", reason)
    }

    /** Moves the app shown here into [other] (both must be open). */
    fun moveTaskTo(other: AppPaneView) {
        val from = session ?: return
        val to = other.session ?: return
        host.moveTask(from.paneId, to.paneId)
    }

    /**
     * Closes the pane and its app's task. The view can be bound again afterwards.
     *
     * Except when the host keeps it ([keepWhenReleased]; never for an activity that is finishing), and while the view's activity is being recreated (rotation, a window resize, dark mode: Android destroys it
     * with `isChangingConfigurations`): then the pane is only suspended, the app keeps its task and its state, and the
     * new activity's view that binds the same pane id and generation takes it back ([PaneNotice.Reattached]); if none
     * does within `WindowHost.paneDeadlines.reattachMillis`, it is closed then.
     */
    fun release() {
        watcher.stop()
        cancelGesture()
        val activity = hostActivity()
        val recreated = activity?.isChangingConfigurations == true
        val wanted = activity?.isFinishing != true && keepWhenReleased?.invoke() == true
        letGo(if (wanted) Keep.FOR_THE_HOST else if (recreated) Keep.FOR_THE_ACTIVITY else Keep.NO)
        binding = null
        hideSurface()
    }

    private enum class Keep { NO, FOR_THE_ACTIVITY, FOR_THE_HOST }

    private fun hostActivity(): android.app.Activity? {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) return c
            c = c.baseContext
        }
        return null
    }

    /** Lets go of the current session (it goes back to a view that waits for it, or closes) or stops waiting. */
    private fun letGo(keep: Keep = Keep.NO) {
        resizeCover.clear()
        val s = session
        val b = binding
        if (s != null) {
            if (keep == Keep.NO) host.detach(owner, s) else host.park(owner, s, keep == Keep.FOR_THE_HOST, onEvent)
        } else if (shownElsewhere && b != null) {
            host.stopWaiting(owner, b.paneId, b.generation)
        }
        session = null
        shownElsewhere = false
        needsSurface = false
        failed = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val s = MainScope()
        scope = s
        said = null // The app's name and icon could not be looked up while detached.
        // At once, not in the next message: a frame drawn in between would say that App windows is off.
        s.launch(Dispatchers.Main.immediate) { host.mode.collect { onMode(it) } }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // The window and its surface come back while the lock is still going.
        underLock()
        session?.refresh()
    }

    override fun onDetachedFromWindow() {
        resizeCover.clear()
        OneFocus.gone(this)
        scope?.cancel()
        scope = null
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------------------------------------ touch

    /** Gestures that started in this view, were forwarded, and were declined (not interactive, not allowed, inset). */
    var gesturesSeen = 0
        private set
    var gesturesForwarded = 0
        private set
    var gesturesDeclined = 0
        private set

    @SuppressLint("ClickableViewAccessibility") // Touches go to the hosted app; this view has no click of its own.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = session
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gesturesSeen++
            // The first reason that stops it; a touch outside the app's area (an inset) is not the app's, so not reported.
            val inApp = geometry.contains(event.x, event.y)
            val reason = when {
                s == null || !inApp -> null
                !gate.allowed() -> DeclineReason.INTERACTION_GATE
                !s.forwardsTouch -> s.notForwardedBecause
                else -> null
            }
            forwarding = s != null && inApp && reason == null
            if (forwarding) {
                gesturesForwarded++
                postOnAnimation(gateWatch)
            } else {
                gesturesDeclined++
                if (s != null && reason != null) declined(s, "touch", reason)
            }
        }
        if (!forwarding || s == null) return super.onTouchEvent(event)
        if (!s.forwardsTouch || !gate.allowed()) {
            val reason = if (!gate.allowed()) DeclineReason.INTERACTION_GATE else s.notForwardedBecause
            cancelGesture()
            declined(s, "touch", reason)
            return true
        }
        val n = event.pointerCount
        val ids = IntArray(n) { event.getPointerId(it) }
        val coords = TouchMapping.map(
            geometry,
            FloatArray(n) { event.getX(it) },
            FloatArray(n) { event.getY(it) },
            FloatArray(n) { event.getPressure(it) },
            FloatArray(n) { event.getSize(it) },
        )
        s.touch(event.action, event.downTime, event.eventTime, ids, coords)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) OneFocus.give(this)
        lastIds = ids
        lastCoords = coords
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) forwarding =
            false
        return true
    }

    private var gestureDownTime = 0L

    private fun cancelGesture() {
        if (!forwarding) return
        forwarding = false
        val s = session ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (lastIds.isNotEmpty()) s.touch(
            MotionEvent.ACTION_CANCEL,
            gestureDownTime.takeIf { it > 0 } ?: now,
            now,
            lastIds,
            lastCoords)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (resizeCover.holdsTouches && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Kept from the app like any touch while it is resized, so it is counted and said like one.
            gesturesSeen++
            gesturesDeclined++
            if (geometry.contains(ev.x, ev.y)) declinedTouch(DeclineReason.SETTLING)
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) gestureDownTime = ev.downTime
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------------------------------------ internals

    private fun onMode(next: ModeState) {
        mode = next
        if (next is ModeState.On) {
            val s = session
            if (binding != null && !shownElsewhere && (s == null || s.isFinished)) startSession()
        } else {
            watcher.stop()
            hideSurface()
        }
    }

    private fun startSession() {
        val b = binding ?: return
        needsSurface = false
        failed = false
        when (val a = host.attach(owner, b.paneId, b.generation, b.target)) {
            is WindowHost.Attached.Opened -> {
                session = a.session
                showSurfaceView()
                owner.currentSurface()?.let { a.session.useSurface(it) }
            }

            is WindowHost.Attached.Same -> session = a.session

            is WindowHost.Attached.HandedOver -> {
                session = a.session
                showSurfaceView()
                takeSurface(a.session)
            }

            WindowHost.Attached.Ignored -> session = null
        }
    }

    /** The session came to this view: its display moves to this view's surface, or waits suspended for one. */
    private fun takeSurface(s: PaneSession) {
        val sf = owner.currentSurface()
        if (sf != null) {
            needsSurface = false
            s.useSurface(sf)
            if (s.state is PaneState.Attached) watcher.start(returning = s.wasEverConfirmed)
        } else {
            if (s.isOpened) s.suspend(wait = false)
            needsSurface = true
        }
    }

    private fun giveSurface(s: PaneSession) {
        val sf = owner.currentSurface() ?: return
        underLock()
        needsSurface = false
        s.useSurface(sf)
    }

    private fun showSurfaceView() {
        surfaceView.visibility = VISIBLE
        refreshWords()
    }

    private fun hideSurface() {
        OneFocus.gone(this)
        resizeCover.clear()
        surfaceView.visibility = GONE
        refreshWords()
    }

    private val sendSize = Runnable { resizeIfOpen() }

    private fun resizeIfOpen() {
        removeCallbacks(sendSize)
        val s = session ?: return
        if (!s.isOpened || surface == null || surfaceWidth <= 0) return
        openedDpi = dpi()
        s.resize(surfaceWidth, surfaceHeight, openedDpi)
    }

    private fun onPaneEvent(event: PaneEvent) {
        if (event is PaneEvent.Resized) resizeCover.resized(event)
        if (event is PaneEvent.Protected && event.on) resizeCover.redact()
        if (event is PaneEvent.StateChanged) {
            if (event.state is PaneState.Failed) {
                failed = true
                hideSurface()
            } else {
                refreshWords()
            }
        }
        onEvent?.invoke(event)
    }

    private fun voteFrameRate(target: Surface, fps: Int?) {
        if (!target.isValid) return
        // Advisory only; never fail a handover if the surface disappears or the platform refuses.
        try {
            target.setFrameRate(fps?.toFloat() ?: 0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        } catch (_: IllegalStateException) {
            // Released during handover.
        } catch (_: IllegalArgumentException) {
            // Unsupported surface or rate.
        }
    }

    private fun dpi(): Int = displayParams.densityDpi ?: resources.displayMetrics.densityDpi

    /** The host can name the destination without rebinding the running app. */
    internal var elsewhereLabel: String? = null
        set(value) {
            if (field == value) return
            field = value
            refreshWords()
        }

    /** What the placeholder says now and about which app, so an unchanged one is left alone. */
    private var said: Pair<PaneCover, PaneTarget?>? = null

    private fun await(on: Boolean) {
        if (on == awaited) return
        awaited = on
        late = false
        removeCallbacks(lateNow)
        if (on) postDelayed(lateNow, LATE_MS)
    }

    /** Shows the words that fit the pane now, or none while its app is on screen. */
    private fun refreshWords() {
        val s = session
        val says = PaneSays.of(shownElsewhere, cover != null, mode is ModeState.On, failed, s?.state, s?.wasEverConfirmed == true)
        val waits = says == PaneSays.STARTING || says == PaneSays.RETURNING
        await(waits && s?.state !is PaneState.Suspended)
        isWaking = waits && !late
        val words = when (says) {
            // Covered for a new size, with no picture of the app that may be shown: its icon and name, as when it comes back.
            PaneSays.NOTHING -> if (resizeCover.faceless) PaneCover("") else null
            PaneSays.COVER -> cover
            PaneSays.ELSEWHERE -> PaneCover(
                elsewhereLabel ?: context.getString(
                    if (elsewhereComesBack) R.string.windows_pane_shown_elsewhere_returns else R.string.windows_pane_shown_elsewhere
                )
            )

            PaneSays.MODE -> modeWords(mode)
            // The typed failure and its reason go to the caller in the pane's events; it offers Try again in [cover].
            PaneSays.FAILED -> PaneCover(context.getString(R.string.windows_pane_failed))
            PaneSays.STARTING -> PaneCover(context.getString(R.string.windows_pane_starting))
            PaneSays.RETURNING -> PaneCover(if (late) context.getString(R.string.windows_pane_starting) else "")
        }
        placeholder.isVisible = words != null
        if (words == null) {
            said = null
            return
        }
        val now = words to binding?.target
        if (said == now) return
        said = now
        placeholder.say(words)
        fillAppIdentity(says)
    }

    /** One action, named for what the page it opens does in this state. */
    private fun modeWords(m: ModeState): PaneCover = when (m) {
        ModeState.Off -> words(R.string.windows_pane_off, R.string.windows_pane_open_guide)
        is ModeState.Lost -> words(R.string.windows_pane_needs_restart, R.string.windows_pane_restart_guide)
        is ModeState.Unsupported -> words(R.string.windows_pane_unsupported, R.string.windows_pane_details_guide)
        ModeState.Connecting, is ModeState.On -> words(R.string.windows_pane_connecting, null)
    }

    private fun words(message: Int, action: Int?) =
        PaneCover(context.getString(message), action = action?.let(context::getString))

    /** Counts [fillAppIdentity] calls, so a late package-manager answer never overwrites a newer placeholder. */
    private var identityAsk = 0

    /**
     * The app's real icon and name from the package manager; never anything that imitates the app. The package manager
     * is asked off the main thread (it reads the disk) and its answer is cached per package ([identities]); until it
     * answers, the placeholder shows no icon and the document's label or the package name. An app the package manager
     * does not know is said to be not installed, except where the pane runs elsewhere or is starting.
     */
    private fun fillAppIdentity(says: PaneSays) {
        val ask = ++identityAsk
        val t = binding?.target ?: return placeholder.identify("", null)
        val cache = identities(context)
        cache.cached(t.packageName)?.let { return showIdentity(t, it) }
        placeholder.identify(t.label ?: t.packageName, null)
        val s = scope ?: return // Not attached: the placeholder is filled again when the mode is collected.
        s.launch {
            val found = cache.get(t.packageName, Dispatchers.IO)
            val shown = said
            if (ask != identityAsk || binding?.target != t || shown == null) return@launch
            when {
                found != null -> showIdentity(t, found)
                says == PaneSays.MODE -> placeholder.say(
                    shown.first.copy(message = context.getString(R.string.windows_pane_not_installed))
                )

                says == PaneSays.COVER || says == PaneSays.FAILED -> placeholder.say(
                    shown.first.copy(detail = context.getString(R.string.windows_pane_not_installed))
                )
            }
        }
    }

    private fun showIdentity(t: PaneTarget, identity: AppIdentity) =
        placeholder.identify(t.label ?: identity.label, identity.icon?.newDrawable(resources))

    /** The placeholder's message, for tests and accessibility checks. */
    val placeholderMessage: CharSequence? get() = if (placeholder.isVisible) placeholder.text else null

    /**
     * An installed app's label and icon. The icon is kept as its [Drawable.ConstantState] so the process-wide cache
     * never holds a drawable whose callback points at a view.
     */
    private class AppIdentity(val label: String, val icon: Drawable.ConstantState?)

    internal companion object {
        /** Packages whose identity is remembered; enough for every pane and every placeholder on two screens. */
        private const val IDENTITY_CACHE_PACKAGES = 32

        /** An app that takes longer than this to draw itself again says that it is starting. */
        private const val LATE_MS = 5_000L

        /** Longer than the lock screen's clock stays on a pane's display once the lock goes (up to 550 ms on a slow emulator). */
        private const val LOCK_LEAVES_MS = 700L

        @Volatile
        private var cache: IdentityCache<AppIdentity>? = null

        fun forgetIdentity(packageName: String?) {
            cache?.forget(packageName)
        }

        private fun identities(context: Context): IdentityCache<AppIdentity> = cache ?: synchronized(this) {
            cache ?: run {
                val pm = context.applicationContext.packageManager
                IdentityCache<AppIdentity>(IDENTITY_CACHE_PACKAGES) { pkg ->
                    try {
                        val info = pm.getApplicationInfo(pkg, 0)
                        AppIdentity(info.loadLabel(pm).toString(), info.loadIcon(pm).constantState)
                    } catch (_: PackageManager.NameNotFoundException) {
                        null
                    }
                }.also { cache = it }
            }
        }
    }
}
