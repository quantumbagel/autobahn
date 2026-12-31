// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Lets device tests read "what the probe believes" without screenshots, and drive a few probe-side actions.
 *
 * Exported, but guarded by the probe's own signature-level permission, so only apps signed with the
 * same key can use it. Methods for [call]:
 *
 *  - `state` (arg = variant): the published state Bundle, or `present=false`
 *  - `refresh` (arg = variant): the probe publishes its state again now (it otherwise publishes when something
 *    changes for it; a move to another display of the same size and density changes nothing it is told about)
 *  - `play_tone` (arg = variant): the live probe activity plays its tone
 *  - `open_app_info` (arg = variant): the probe opens its own system app-info page from its activity, as a hosted app
 *    that opens another screen by itself would (a deterministic denied surface over the probe)
 *  - `crash_now` (arg = any): the probe's main thread throws, an ordinary uncaught-exception crash of this process
 */
class ProbeStateProvider : ContentProvider() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        when (method) {
            "state" -> {
                val state = arg?.let { ProbeStateStore.read(it) }
                if (state == null) out.putBoolean("present", false) else out.putAll(state)
                    .also { out.putBoolean("present", true) }
            }

            "refresh" -> out.putBoolean("done", onPanel(arg) { it.refresh() })
            "play_tone" -> out.putBoolean("done", onPanel(arg) { it.playTone() })
            "open_app_info" -> out.putBoolean("done", onPanel(arg) { it.openOwnAppInfo() })
            "crash_now" -> {
                // After the reply: the crash must not take the binder call with it.
                main.postDelayed({ throw IllegalStateException("probe: crash requested by a test (crash_now)") }, 150)
                out.putBoolean("done", true)
            }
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

    private fun onMain(block: () -> Boolean): Boolean {
        val task = FutureTask(block)
        main.post(task)
        return try {
            task.get(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        }
    }

    // Only [call] is served.
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0
}
