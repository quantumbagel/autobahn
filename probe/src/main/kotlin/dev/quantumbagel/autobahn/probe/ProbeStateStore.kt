// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.app.Activity
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/** Fixed logcat tag: every state change of every probe surface is logged under it. */
const val PROBE_TAG = "AutobahnProbe"

/**
 * What the probe believes about itself, per surface ("embeddable", "plain", "scvh", "media").
 *
 * The lab reads this through [ProbeStateProvider] so that no experiment needs a screenshot to find out
 * what a probe surface is showing. Values are copies; callers never see a live Bundle.
 */
object ProbeStateStore {
    private val states = ConcurrentHashMap<String, Bundle>()
    private val activities = ConcurrentHashMap<String, WeakReference<Activity>>()
    private val panels = ConcurrentHashMap<String, WeakReference<ProbePanel>>()

    fun publish(variant: String, state: Bundle) {
        states[variant] = Bundle(state)
        val summary = state.keySet().sorted().joinToString(" ") { key -> "$key=${state.get(key)}" }
        Log.i(PROBE_TAG, "state $summary")
    }

    fun read(variant: String): Bundle? = states[variant]?.let { Bundle(it) }

    fun variants(): List<String> = states.keys.sorted()

    fun clear() {
        states.clear()
    }

    fun register(variant: String, activity: Activity) {
        activities[variant] = WeakReference(activity)
    }

    fun activity(variant: String): Activity? = activities[variant]?.get()

    fun registerPanel(variant: String, panel: ProbePanel) {
        panels[variant] = WeakReference(panel)
    }

    fun panel(variant: String): ProbePanel? = panels[variant]?.get()
}
