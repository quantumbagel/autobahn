// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor

/**
 * Watches [Trigger]s for something that is no automation, such as a reminder, with the detectors the engine has. It needs no approval, keeps
 * no record and does nothing but say what came. What the car already did when a trigger is first watched is not one it saw, as for a rule
 * that was just turned on. [before]: what was wanted before this process began, which a car that was there first did not come before.
 * Not thread-safe.
 */
class TriggerWatch<K : Any>(private val monitor: DrivingMonitor, private val before: Set<K> = emptySet()) {
    private class Watched(val trigger: Trigger, val sinceMs: Long) {
        val detector = EdgeDetector.of(trigger)
    }

    private val watched = LinkedHashMap<K, Watched>()

    /** Looks at the car once for [wanted], and says which of them came just now. One that isn't wanted any more is forgotten. */
    fun look(wanted: Map<K, Trigger>): Set<K> {
        val view = monitor.recheck()
        watched.keys.retainAll { watched.getValue(it).trigger == wanted[it] }
        for ((key, trigger) in wanted) watched.getOrPut(key) { Watched(trigger, if (key in before) 0 else view.atMs) }
        return watched.filterValues { w ->
            w.detector.observe(
                Observation(
                    view.atMs, view.link.sessionId, view.decision, view.signals,
                    movedBeforeRule = view.movedSinceMs?.let { it < w.sinceMs } == true, connectedBeforeRule = view.sessionSinceMs?.let { it < w.sinceMs } == true,
                ),
            ) is Edge.Fired
        }.keys.toSet()
    }
}
