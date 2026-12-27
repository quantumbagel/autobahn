// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.app.Instrumentation
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Lets the lab read "what the probe believes" without screenshots, and drive a few probe-side actions.
 *
 * Exported, but guarded by the probe's own signature-level permission, so only apps signed with the
 * same key can use it. Methods for [call]:
 *
 *  - `state` (arg = variant): the published state Bundle, or `present=false`
 *  - `variants`: the variants that have published
 *  - `reset`: forget all published state
 *  - `refresh` (arg = variant): the probe publishes its state again now (it otherwise publishes when something
 *    changes for it; a move to another display of the same size and density changes nothing it is told about)
 *  - `tap`, `recreate`, `finish`, `play_tone`, `focus_edit` (arg = variant): act on the live probe activity
 *  - `open_app_info` (arg = variant): the probe opens its own system app-info page from its activity, as a hosted app
 *    that opens another screen by itself would (a deterministic denied surface over the probe)
 *  - `crash_now` (arg = any): the probe's main thread throws, an ordinary uncaught-exception crash of this process
 *  - `injection_trial`: try to inject a pointer event from this ordinary, non-instrumented process
 */
class ProbeStateProvider : ContentProvider() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(arrayOf("variant", "key", "value"))
        for (variant in ProbeStateStore.variants()) {
            val state = ProbeStateStore.read(variant) ?: continue
            for (key in state.keySet().sorted()) cursor.addRow(arrayOf(variant, key, state.get(key)?.toString()))
        }
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        when (method) {
            "state" -> {
                val state = arg?.let { ProbeStateStore.read(it) }
                if (state == null) out.putBoolean("present", false) else out.putAll(state)
                    .also { out.putBoolean("present", true) }
            }

            "variants" -> out.putStringArray("variants", ProbeStateStore.variants().toTypedArray())
            "reset" -> ProbeStateStore.clear()
            "refresh" -> out.putBoolean("done", onPanel(arg) { it.refresh() })
            "tap" -> out.putBoolean("done", onPanel(arg) { it.tapInternally() })
            "recreate" -> out.putBoolean("done", onActivity(arg) { it.recreate() })
            "finish" -> out.putBoolean("done", onActivity(arg) { it.finishAndRemoveTask() })
            "play_tone" -> out.putBoolean("done", onPanel(arg) { it.playTone() })
            "focus_edit" -> out.putBoolean("done", onPanel(arg) { it.requestEditFocus() })
            "open_app_info" -> out.putBoolean("done", onPanel(arg) { it.openOwnAppInfo() })
            "crash_now" -> {
                // After the reply: the crash must not take the binder call with it.
                main.postDelayed({ throw IllegalStateException("probe: crash requested by a test (crash_now)") }, 150)
                out.putBoolean("done", true)
            }

            "injection_trial" -> injectionTrial(out)
            else -> out.putString("error", "unknown method $method")
        }
        return out
    }

    private fun onPanel(variant: String?, block: (ProbePanel) -> Unit): Boolean = onMain {
        val panel = variant?.let { ProbeStateStore.panel(it) }
        if (panel == null) {
            false
        } else {
            block(panel)
            true
        }
    }

    private fun onActivity(variant: String?, block: (ProbeActivityBase) -> Unit): Boolean = onMain {
        val activity = variant?.let { ProbeStateStore.activity(it) } as? ProbeActivityBase
        if (activity == null) {
            false
        } else {
            block(activity)
            true
        }
    }

    private fun onMain(block: () -> Boolean): Boolean {
        val task = FutureTask(block)
        main.post(task)
        return try {
            task.get(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        }
    }


    /**
     * What an ordinary installed app gets when it tries `Instrumentation.sendPointerSync`. This process
     * is not under instrumentation, so no shell identity is involved. The event is a hover move, which
     * does nothing visible if it were ever delivered.
     */
    private fun injectionTrial(out: Bundle) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, 1f, 1f, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            Instrumentation().sendPointerSync(event)
            out.putString("outcome", "returned_normally")
        } catch (t: Throwable) {
            out.putString("outcome", "threw")
            out.putString("exceptionClass", t.javaClass.name)
            out.putString("exceptionMessage", t.message)
        } finally {
            event.recycle()
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0
}
