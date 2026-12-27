// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What [lookup] said about a package, remembered for at most [capacity] packages (the least recently used one is
 * forgotten first). [cached] only looks in memory, so the main thread can call it; [get] runs [lookup] on the
 * dispatcher it is given. A null answer (the app is not installed) is not remembered: it is asked again next time, so
 * an app installed later shows up.
 */
class IdentityCache<V : Any>(private val capacity: Int, private val lookup: (String) -> V?) {
    private val entries = object : LinkedHashMap<String, V>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > capacity
    }

    val size: Int get() = synchronized(entries) { entries.size }

    fun cached(packageName: String): V? = synchronized(entries) { entries[packageName] }

    /** [packageName] is looked up again next time; null forgets everything. */
    fun forget(packageName: String?) {
        synchronized(entries) { if (packageName == null) entries.clear() else entries.remove(packageName) }
    }

    suspend fun get(packageName: String, io: CoroutineDispatcher): V? {
        cached(packageName)?.let { return it }
        val found = withContext(io) { lookup(packageName) } ?: return null
        synchronized(entries) { entries[packageName] = found }
        return found
    }
}
