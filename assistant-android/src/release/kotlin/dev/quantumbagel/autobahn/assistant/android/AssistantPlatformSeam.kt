// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

/** Release builds: the platform is used as it is (the debug variant lets an instrumented test replace its audio). */
internal object AssistantPlatformSeam {
    fun wrap(real: AssistantPlatform): AssistantPlatform = real
}
