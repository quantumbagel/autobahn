// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock

/** Reads "what the probe believes" through its signature-protected provider; no screenshots involved. */
object ProbeClient {
    private val uri: Uri = Uri.parse("content://dev.quantumbagel.autobahn.probe.state")

    /** One provider call. [error] is set when the call itself failed (provider missing, permission not granted). */
    class CallResult(val bundle: Bundle?, val error: Throwable?) {
        fun string(key: String): String? = bundle?.get(key)?.toString()
    }

    fun call(context: Context, method: String, arg: String? = null): CallResult = try {
        CallResult(context.contentResolver.call(uri, method, arg, null), null)
    } catch (t: Throwable) {
        CallResult(null, t)
    }

    /** The published state of one probe surface as strings, or null if it has not published or the call failed. */
    fun state(context: Context, variant: String): Map<String, String>? {
        val bundle = call(context, "state", variant).bundle ?: return null
        if (bundle.getBoolean("present", false).not()) return null
        return bundle.keySet().associateWith { bundle.get(it).toString() }
    }

    /** Polls [variant]'s state until [predicate] holds or [timeoutMs] passes; returns the last state seen. */
    fun await(
        context: Context,
        variant: String,
        timeoutMs: Long = 6000,
        predicate: (Map<String, String>) -> Boolean
    ): Map<String, String>? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var last: Map<String, String>? = null
        while (SystemClock.uptimeMillis() < deadline) {
            last = state(context, variant)
            if (last != null && predicate(last)) return last
            Thread.sleep(100)
        }
        return last
    }

    fun reset(context: Context) {
        call(context, "reset")
    }
}
