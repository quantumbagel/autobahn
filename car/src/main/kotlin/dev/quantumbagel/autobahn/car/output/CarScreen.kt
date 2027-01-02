// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import android.app.Presentation
import android.content.Context
import android.graphics.Color

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.input.CarInputMode
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.session.VideoFormat
import kotlinx.coroutines.CoroutineExceptionHandler

/** The negotiated format, for content that wants to know the car's picture size and density. */
val LocalCarVideoFormat = staticCompositionLocalOf<VideoFormat?> { null }

/** Changes how the running connection reads this car's touches (`CarSession.useTouch`). Does nothing without a car. */
val LocalCarTouch = staticCompositionLocalOf<(TouchConvention) -> Unit> { {} }

/**
 * The owners Compose needs, for a window that is not an activity: lifecycle (RESUMED while the car shows our picture,
 * STARTED while it shows its own screen, DESTROYED at the end), saved state (fresh per session: nothing is restored from
 * a previous session), a view-model store cleared at the end, and the back dispatcher a car Back goes to.
 */
class CarScreenOwner(onBackUnhandled: () -> Unit) :
    LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore: ViewModelStore = ViewModelStore()
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val onBackPressedDispatcher: OnBackPressedDispatcher = OnBackPressedDispatcher { onBackUnhandled() }

    @MainThread
    fun create() {
        saved.performAttach()
        saved.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    @MainThread
    fun moveTo(state: Lifecycle.State) {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.currentState = state
    }

    @MainThread
    fun destroy() {
        if (registry.currentState == Lifecycle.State.INITIALIZED) return
        if (registry.currentState != Lifecycle.State.DESTROYED) registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

/**
 * A `Presentation` on our own private display. Android gives it a window context and the private-presentation window
 * type by itself, so it works from a service.
 */
internal class CarPresentation(outer: Context, display: Display, private val build: (Context) -> View) :
    Presentation(outer, display) {
    init {
        setCancelable(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setBackgroundDrawable(Color.BLACK.toDrawable())
        setContentView(build(context))
    }
}

/** The app's screen on the car display threw while running, and drawing it afresh did not help. */
class ScreenFailed(cause: Throwable) : OutputFailure("the car screen failed: ${cause.javaClass.simpleName}") {
    init {
        initCause(cause)
    }
}

/**
 * Our UI on an app-owned virtual display: the display is the negotiated video frame (e.g. 1920×1080), the UI is placed
 * at the picture rectangle (e.g. 1744×720 at +88+180) and the margins stay black. Only `OWN_CONTENT_ONLY` is used: the
 * display is private, so no other app's presentation can appear on the car screen and nothing is mirrored.
 *
 * Redraw policy: frames reach the encoder only when the UI draws. After the last draw of a burst a tail redraw follows
 * [tailRedrawMillis] later (the encoder may have skipped the final frame), and while nothing changes a redraw every
 * [idleRedrawMillis] keeps periodic keyframes flowing for a reader that joins late. The UI itself recomposes and animates
 * at most [framesPerSecond] times a second, whatever the phone's own display does, and once a second while the car shows
 * its own screen. All methods: main thread.
 *
 * An exception inside the running UI (a gesture handler, an effect, a recomposition) stops Compose's recomposer for good:
 * unhandled it would end the process, swallowed it would leave a dead picture. So the UI is composed afresh once; if it
 * fails again within [CONTENT_SETTLED_MILLIS], [onFailed] gets a [ScreenFailed].
 */
class CarScreen(
    private val context: Context,
    val format: VideoFormat,
    private val content: @Composable () -> Unit,
    onBackUnhandled: () -> Unit,
    private val tailRedrawMillis: Long,
    private val idleRedrawMillis: Long,
    /** What the encoder takes now. Read on every frame. */
    private val framesPerSecond: () -> Int = { 60 },
) {
    val owner = CarScreenOwner(onBackUnhandled)

    /** What the content's `LocalInputModeManager` is. */
    val inputMode = CarInputMode()
    private val handler = Handler(Looper.getMainLooper())
    private var display: VirtualDisplay? = null
    private var presentation: CarPresentation? = null
    private var root: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var pulsePending = false
    private var lastDrawAt = 0L
    private var contentRestartedAt: Long? = null

    /** The car shows our picture. */
    private var focused = true

    /** Set before [show]. */
    @Volatile
    var onFailed: ((Throwable) -> Unit)? = null

    @Volatile
    var draws: Long = 0
        private set

    @Volatile
    var pulses: Long = 0
        private set

    /** Android paused the display (for example the phone screen went off); frames stop until it resumes. */
    @Volatile
    var paused: Boolean = false
        private set

    @Volatile
    var pauseCount: Int = 0
        private set

    val isShowing: Boolean get() = presentation?.isShowing == true

    private val drawListener = ViewTreeObserver.OnDrawListener {
        draws++
        lastDrawAt = SystemClock.uptimeMillis()
        if (pulsePending) {
            pulsePending = false
        } else if (tailRedrawMillis > 0) {
            handler.removeCallbacks(tail)
            handler.postDelayed(tail, tailRedrawMillis)
        }
    }

    private val tail = Runnable { pulse() }
    private var touchedAt = 0L

    // An app in a window draws without us, and an encoder that gets too many pictures leaves some out. If that is the last
    // one, the car shows an old picture until something else moves.
    private val settle = object : Runnable {
        override fun run() {
            pulse()
            if (SystemClock.uptimeMillis() - touchedAt < SETTLES_MILLIS) handler.postDelayed(this, SETTLE_EVERY_MILLIS)
        }
    }

    /** The person touched the picture, which an app in a window may answer. */
    @MainThread
    fun touched() {
        if (tailRedrawMillis <= 0 || !focused) return
        touchedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, tailRedrawMillis)
    }

    // Checked four times per period, so the gap between frames on a still screen stays within 1.25 periods.
    private val idle = object : Runnable {
        override fun run() {
            if (SystemClock.uptimeMillis() - lastDrawAt >= idleRedrawMillis) pulse()
            handler.postDelayed(this, (idleRedrawMillis / 4).coerceAtLeast(16))
        }
    }

    @MainThread
    fun createDisplay(surface: Surface?) {
        check(display == null) { "display exists" }
        val dm = context.getSystemService(DisplayManager::class.java)
        val dpi = format.densityDpi.takeIf { it > 0 } ?: 160
        display = dm.createVirtualDisplay(
            DISPLAY_NAME, format.frame.width, format.frame.height, dpi, surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            object : VirtualDisplay.Callback() {
                override fun onPaused() {
                    paused = true
                    pauseCount++
                }

                override fun onResumed() {
                    paused = false
                }

                override fun onStopped() {
                    paused = true
                }
            },
            handler,
        ) ?: throw IllegalStateException("createVirtualDisplay returned null")
        CarResources.virtualDisplays.incrementAndGet()
    }

    @MainThread
    fun attachSurface(surface: Surface) {
        display?.surface = surface
        pulse()
    }

    @MainThread
    fun show() {
        val d = checkNotNull(display) { "no display" }
        owner.create()
        val p = CarPresentation(context, d.display) { ctx -> buildRoot(ctx) }
        p.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(owner)
            decor.setViewTreeViewModelStoreOwner(owner)
            decor.setViewTreeSavedStateRegistryOwner(owner)
            decor.setViewTreeOnBackPressedDispatcherOwner(owner)
        }
        presentation = p
        p.show()
        CarResources.presentations.incrementAndGet()
        owner.moveTo(Lifecycle.State.RESUMED)
        if (idleRedrawMillis > 0) handler.postDelayed(idle, idleRedrawMillis)
    }

    private fun buildContent(ctx: Context): ComposeView {
        val cv = ComposeView(ctx)
        val failures = CoroutineExceptionHandler { _, e -> handler.post { contentFailed(cv, e) } }
        // Ends with the owner's lifecycle or when the view leaves the window, whichever comes first.
        val main = AndroidUiDispatcher.Main
        val clock = LimitedFrameClock(checkNotNull(main[MonotonicFrameClock])) { if (focused) framesPerSecond() else 1 }
        cv.setParentCompositionContext(
            cv.createLifecycleAwareWindowRecomposer(main + clock + failures, owner.lifecycle),
        )
        cv.setContent {
            CompositionLocalProvider(
                LocalOnBackPressedDispatcherOwner provides owner,
                LocalCarVideoFormat provides format,
                LocalInputModeManager provides inputMode,
            ) { content() }
        }
        return cv
    }

    private fun contentPlace(): FrameLayout.LayoutParams {
        val pic = format.picture
        return FrameLayout.LayoutParams(pic.width, pic.height).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = pic.x
            topMargin = pic.y
        }
    }

    private fun contentFailed(failed: ComposeView, e: Throwable) {
        val r = root
        if (failed !== composeView || r == null) return // reported twice, or already dismissed
        android.util.Log.w("autobahn-car", "the car screen failed: ${e.javaClass.simpleName}")
        runCatching { CarProjection.config?.onPictureFailure?.invoke(e) }
        val now = SystemClock.uptimeMillis()
        val last = contentRestartedAt
        if (last != null && now - last < CONTENT_SETTLED_MILLIS) {
            onFailed?.invoke(ScreenFailed(e))
            return
        }
        contentRestartedAt = now
        try {
            // Disposing a composition that broke half-way may throw as well; it is dropped either way.
            runCatching { failed.disposeComposition() }
            r.removeView(failed)
            val fresh = buildContent(r.context)
            composeView = fresh
            r.addView(fresh, contentPlace())
        } catch (again: Exception) {
            onFailed?.invoke(ScreenFailed(again))
        }
    }

    private fun buildRoot(ctx: Context): View {
        val cv = buildContent(ctx)
        composeView = cv
        val r = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            addView(cv, contentPlace())
            layoutParams =
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        r.viewTreeObserver.addOnDrawListener(drawListener)
        root = r
        return r
    }

    /** Window position of UI pixel (0, 0), or null before the UI is laid out. */
    @MainThread
    fun contentOrigin(): Pair<Int, Int>? {
        val cv = composeView ?: return null
        if (!cv.isLaidOut) return null
        val loc = IntArray(2)
        cv.getLocationInWindow(loc)
        return loc[0] to loc[1]
    }

    /** Dispatches [event] (window coordinates) into our own view hierarchy. True when a view consumed it. */
    @MainThread
    fun dispatch(event: MotionEvent): Boolean {
        val decor = presentation?.takeIf { it.isShowing }?.window?.decorView ?: return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) inputMode.requestInputMode(InputMode.Touch)
        return decor.dispatchTouchEvent(event)
    }

    /**
     * Dispatches a key from the knob, the pad or Enter to whatever has focus. While nothing has, a key only asks the
     * content to give it to something (`LocalInputModeManager` goes to `Keyboard`), so nobody presses what they cannot see.
     */
    @MainThread
    fun dispatch(event: KeyEvent): Boolean {
        val decor = presentation?.takeIf { it.isShowing }?.window?.decorView ?: return false
        val lit = inputMode.inputMode == InputMode.Keyboard && inputMode.hasFocus
        inputMode.requestInputMode(InputMode.Keyboard)
        if (!lit) inputMode.asked++
        return lit && decor.dispatchKeyEvent(event)
    }

    @MainThread
    fun back() {
        if (isShowing) owner.onBackPressedDispatcher.onBackPressed()
    }

    /** Redraw without a change, so the encoder gets a frame (keyframe requests, tail, idle). */
    @MainThread
    fun pulse() {
        val r = root ?: return
        pulsePending = true
        pulses++
        r.invalidate()
    }

    /**
     * The car shows our picture ([focused]) or its own screen. Unfocused, the lifecycle is STARTED and the tail and idle
     * redraws stop (nothing would be shown); focused again, they resume.
     */
    @MainThread
    fun setFocused(focused: Boolean) {
        this.focused = focused
        owner.moveTo(if (focused) Lifecycle.State.RESUMED else Lifecycle.State.STARTED)
        handler.removeCallbacks(settle)
        handler.removeCallbacks(tail)
        handler.removeCallbacks(idle)
        if (focused && presentation != null && idleRedrawMillis > 0) handler.postDelayed(idle, idleRedrawMillis)
    }

    /** Stops the display drawing into the encoder (the car shows its own screen); [attachSurface] resumes it. */
    @MainThread
    fun detachSurface() {
        display?.surface = null
    }

    @MainThread
    fun dismiss() {
        handler.removeCallbacks(settle)
        handler.removeCallbacks(tail)
        handler.removeCallbacks(idle)
        root?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnDrawListener(drawListener)
        composeView?.disposeComposition()
        presentation?.let { p ->
            runCatching { p.dismiss() }
            CarResources.presentations.decrementAndGet()
        }
        presentation = null
        composeView = null
        root = null
        owner.destroy()
    }

    @MainThread
    fun releaseDisplay() {
        display?.let { d ->
            d.surface = null
            d.release()
            CarResources.virtualDisplays.decrementAndGet()
        }
        display = null
    }

    companion object {
        /** As long as most flings last. */
        private const val SETTLES_MILLIS = 1_200L
        private const val SETTLE_EVERY_MILLIS = 240L

        const val DISPLAY_NAME: String = "autobahn-car"

        /** How long the UI must run after it was composed afresh before a failure counts as a new one. */
        private const val CONTENT_SETTLED_MILLIS = 30_000L
    }
}
