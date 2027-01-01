// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Which apps are installed on this device. Tests answer from a set. */
fun interface InstalledApps {
    fun isInstalled(packageName: String): Boolean
}

/**
 * Which apps are installed, asked of Android once and then remembered until it says that one changed ([changed]), so a
 * window can ask while it is drawn. [changes] goes up with every change. Safe on any thread.
 */
class InstalledPackages(private val ask: (String) -> Boolean) : InstalledApps {
    private val known = ConcurrentHashMap<String, Boolean>()
    private val count = MutableStateFlow(0)
    val changes: StateFlow<Int> = count.asStateFlow()

    override fun isInstalled(packageName: String): Boolean = known.getOrPut(packageName) { ask(packageName) }

    /** [packageName] came, went or changed. Null: any of them may have. */
    fun changed(packageName: String?) {
        if (packageName == null) known.clear() else known.remove(packageName)
        count.update { it + 1 }
    }
}
