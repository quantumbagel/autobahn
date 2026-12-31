// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore

/** Settings that last as long as this. */
internal class InMemoryKeyValueStore : KeyValueStore {
    private val map = LinkedHashMap<String, String>()

    override fun get(key: String): String? = map[key]

    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }

    override fun keys(): Set<String> = map.keys.toSet()
}
