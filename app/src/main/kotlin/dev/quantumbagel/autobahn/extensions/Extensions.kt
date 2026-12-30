// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.extensions

import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

/** What an extension's tools may read: the device's driving monitor. */
class ExtensionContext(val monitor: () -> DrivingMonitor)

/**
 * A self-contained feature: vehicle signals (`:vehicle`'s registry) and assistant tools (`AssistantDeps.extraTools`).
 * Both go through the registries the built-ins use, so the assistant's prompt, the tool gate and the automation editor
 * need no change. It cannot add a window: windows are apps.
 */
interface AutobahnExtension {
    val signals: List<SignalDescriptor> get() = emptyList()

    fun tools(context: ExtensionContext): List<Tool> = emptyList()
}

/** The one place extensions are listed. Adding one is one line here; the app container folds them in. */
object Extensions {
    val ALL: List<AutobahnExtension> = emptyList()

    fun signals(base: SignalRegistry, all: List<AutobahnExtension> = ALL): SignalRegistry =
        all.flatMap { it.signals }.fold(base) { r, d -> r.with(d) }

    fun tools(context: ExtensionContext, all: List<AutobahnExtension> = ALL): List<Tool> =
        all.flatMap { it.tools(context) }
}
