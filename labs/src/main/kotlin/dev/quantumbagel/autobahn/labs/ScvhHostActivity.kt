// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.annotation.TargetApi
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/** The cooperating-route protocol spoken with the probe's `EmbedService` (same numbers and keys as there). */
object EmbedProtocol {
    const val MSG_ATTACH = 1
    const val MSG_ATTACHED = 2
    const val MSG_RELAYOUT = 3
    const val MSG_TOUCH = 4
    const val MSG_RELEASE = 5
}

/**
 * A SurfaceView of ours into which the probe's independent process renders through a SurfaceControlViewHost. We bind to
 * the probe's `EmbedService`, send it our host token, display id and size, and parent the SurfacePackage it returns.
 * When our SurfaceView changes size we tell the probe to relayout. Touches are either delivered by the framework straight
 * to the embedded surface (our window on a display with input) or sent by us with [forwardTap] (a display without input).
 *
 * Works inside any window of ours: an Activity ([ScvhHostActivity]) or a Presentation on our own virtual display.
 */
@TargetApi(Build.VERSION_CODES.R)
class ScvhPane(context: Context, private val displayId: () -> Int) {
    private val appContext = context.applicationContext
    val surfaceView = SurfaceView(context).apply { setZOrderOnTop(true) }
    private var service: Messenger? = null
    private var attachSent = false
    private var lastSize = 0 to 0

    @Volatile
    var status: String = "created"
        private set

    @Volatile
    var error: String? = null
        private set

    private val replies = Messenger(
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what == EmbedProtocol.MSG_ATTACHED) onAttached(msg.data)
            }
        },
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = Messenger(binder)
            status = "bound"
            tryAttach()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            status = "service-disconnected"
        }
    }

    init {
        surfaceView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            tryAttach()
            relayoutIfResized()
        }
    }

    /** Binds to the probe's EmbedService. Must be called on the main thread. */
    fun bind() {
        val bound = appContext.bindService(
            Intent().setComponent(Targets.PROBE_EMBED_SERVICE),
            connection,
            Context.BIND_AUTO_CREATE
        )
        if (!bound) {
            status = "bind-failed"
            error = "bindService returned false"
        }
    }

    private fun tryAttach() {
        val target = service ?: return
        if (attachSent || !surfaceView.isAttachedToWindow || surfaceView.width == 0) return
        attachSent = true
        lastSize = surfaceView.width to surfaceView.height
        val message = Message.obtain(null, EmbedProtocol.MSG_ATTACH).apply {
            replyTo = replies
            data = Bundle().apply {
                @Suppress("DEPRECATION")
                putBinder("hostToken", surfaceView.hostToken)
                putInt("displayId", displayId())
                putInt("densityDpi", surfaceView.resources.displayMetrics.densityDpi)
                putInt("width", surfaceView.width)
                putInt("height", surfaceView.height)
            }
        }
        status = "attach-sent"
        target.send(message)
    }

    private fun relayoutIfResized() {
        val target = service ?: return
        val size = surfaceView.width to surfaceView.height
        if (status != "attached" || size == lastSize || size.first == 0) return
        lastSize = size
        target.send(
            Message.obtain(null, EmbedProtocol.MSG_RELAYOUT).apply {
                data = Bundle().apply {
                    putInt("width", size.first)
                    putInt("height", size.second)
                }
            },
        )
    }

    private fun onAttached(data: Bundle) {
        val problem = data.getString("error")
        if (problem != null) {
            status = "attach-failed"
            error = problem
            return
        }
        val pkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelable("surfacePackage", SurfaceControlViewHost.SurfacePackage::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelable<SurfaceControlViewHost.SurfacePackage>("surfacePackage")
        }
        if (pkg == null) {
            status = "attach-failed"
            error = "reply carried no SurfacePackage"
            return
        }
        surfaceView.setChildSurfacePackage(pkg)
        status = "attached"
    }

    /** Sends a tap to the probe over its own interface (the cooperating input route). Coordinates are in the embedded view. */
    fun forwardTap(x: Float, y: Float) {
        val target = service ?: return
        val down = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 50)) {
            val event =
                MotionEvent.obtain(down, time, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            target.send(
                Message.obtain(null, EmbedProtocol.MSG_TOUCH).apply {
                    data = Bundle().apply { putParcelable("event", event) }
                },
            )
            event.recycle()
        }
    }

    /** Centre of the embedded surface in screen pixels, for a real finger (only meaningful on a display with input). */
    fun surfaceCentreOnScreen(): IntArray {
        val xy = IntArray(2)
        surfaceView.getLocationOnScreen(xy)
        return intArrayOf(xy[0] + surfaceView.width / 2, xy[1] + surfaceView.height / 2)
    }

    fun surfaceSize(): IntArray = intArrayOf(surfaceView.width, surfaceView.height)

    fun release() {
        try {
            service?.send(Message.obtain(null, EmbedProtocol.MSG_RELEASE))
        } catch (_: Exception) {
            // The probe may already be gone.
        }
        try {
            appContext.unbindService(connection)
        } catch (_: IllegalArgumentException) {
            // Never bound.
        }
    }
}

/** Our own activity with a [ScvhPane] filling it, on the default display. */
@TargetApi(Build.VERSION_CODES.R)
class ScvhHostActivity : Activity() {
    lateinit var pane: ScvhPane
        private set

    /** ACTION_DOWNs seen by *our* window. Stays 0 if the framework delivered touches straight to the embedded surface. */
    @Volatile
    var hostTouchDowns: Int = 0
        private set

    @Volatile
    var displayId: Int = -1
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        displayId = display.displayId
        pane = ScvhPane(this) { displayId }
        setContentView(FrameLayout(this).apply {
            addView(
                pane.surfaceView,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        current = WeakReference(this)
        pane.bind()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) hostTouchDowns++
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        pane.release()
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var current: WeakReference<ScvhHostActivity>? = null
    }
}
