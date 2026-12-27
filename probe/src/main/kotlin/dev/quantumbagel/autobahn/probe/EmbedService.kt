// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.annotation.TargetApi
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.MotionEvent
import android.view.SurfaceControlViewHost

/**
 * The cooperating route: this service renders the probe panel into a [SurfaceControlViewHost] it owns and
 * hands the SurfacePackage to a host app that bound to it, which parents it under its own SurfaceView.
 *
 * Protocol (Messenger; keys and numbers also appear in the lab's `EmbedProtocol`):
 *  - [MSG_ATTACH] data: `hostToken` (IBinder, from SurfaceView.getHostToken), `displayId`, `width`, `height`.
 *    Reply [MSG_ATTACHED] data: `surfacePackage` (SurfacePackage), or `error`.
 *  - [MSG_RELAYOUT] data: `width`, `height`.
 *  - [MSG_TOUCH] data: `event` (MotionEvent in the embedded view's coordinates). This is the route for hosts
 *    whose surface is on a display that receives no system input (e.g. an encoder's virtual display).
 *  - [MSG_RELEASE].
 *
 * Binding is guarded by the probe's signature permission. A real partner app would additionally verify the
 * caller's signing certificate.
 */
@TargetApi(Build.VERSION_CODES.R)
class EmbedService : Service() {
    private var host: SurfaceControlViewHost? = null
    private var panel: ProbePanel? = null
    private var width = 0
    private var height = 0

    private val messenger = Messenger(
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    MSG_ATTACH -> attach(msg)
                    MSG_RELAYOUT -> relayout(msg.data.getInt("width"), msg.data.getInt("height"))
                    MSG_TOUCH -> touch(msg.data)
                    MSG_RELEASE -> release()
                    else -> super.handleMessage(msg)
                }
            }
        },
    )

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onUnbind(intent: Intent): Boolean {
        release()
        return false
    }

    private fun attach(msg: Message) {
        release()
        val data = msg.data
        val reply = Message.obtain(null, MSG_ATTACHED)
        val replyData = Bundle()
        try {
            width = data.getInt("width")
            height = data.getInt("height")
            val displayId = data.getInt("displayId")
            val displays = getSystemService(DisplayManager::class.java)
            // A private virtual display is invisible to other apps; fall back to the default display for the Context only.
            val requested = displays.getDisplay(displayId)
            val display = requested ?: displays.getDisplay(Display.DEFAULT_DISPLAY)
            // The host may pass the density of the surface it will show us on (a virtual display has its own).
            val hostDensityDpi = data.getInt("densityDpi", 0)
            val displayContext = createDisplayContext(display)
            val densityContext = if (hostDensityDpi > 0) {
                displayContext.createConfigurationContext(
                    Configuration(displayContext.resources.configuration).apply { densityDpi = hostDensityDpi },
                )
            } else {
                displayContext
            }
            val visualContext = ContextThemeWrapper(densityContext, android.R.style.Theme_Material_Light_NoActionBar)
            val newPanel = ProbePanel(
                visualContext,
                "scvh",
                displayId = { displayId },
                windowBounds = { Rect(0, 0, width, height) })
            newPanel.extras["lifecycle"] = "scvh-attached"
            newPanel.extras["hostDisplayVisibleToProbe"] = (requested != null).toString()
            newPanel.extras["hostDensityDpi"] = hostDensityDpi.toString()
            val newHost = SurfaceControlViewHost(visualContext, display, data.getBinder("hostToken"))
            newHost.setView(newPanel.root, width, height)
            newPanel.refresh()
            panel = newPanel
            host = newHost
            val surfacePackage = newHost.surfacePackage
            replyData.putParcelable("surfacePackage", surfacePackage)
            reply.data = replyData
            msg.replyTo?.send(reply)
            surfacePackage?.release()
            Log.i(
                PROBE_TAG,
                "scvh attached display=$displayId size=${width}x$height hostToken=${data.getBinder("hostToken") != null}"
            )
        } catch (t: Throwable) {
            Log.w(PROBE_TAG, "scvh attach failed", t)
            replyData.putString("error", "${t.javaClass.name}: ${t.message}")
            reply.data = replyData
            msg.replyTo?.send(reply)
        }
    }

    private fun relayout(w: Int, h: Int) {
        width = w
        height = h
        host?.relayout(w, h)
        panel?.refresh()
    }

    private fun touch(data: Bundle) {
        val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelable("event", MotionEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelable<MotionEvent>("event")
        } ?: return
        panel?.root?.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun release() {
        host?.release()
        host = null
        panel = null
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    companion object {
        const val MSG_ATTACH = 1
        const val MSG_ATTACHED = 2
        const val MSG_RELAYOUT = 3
        const val MSG_TOUCH = 4
        const val MSG_RELEASE = 5
    }
}
