// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.carlink.CarPreference
import dev.quantumbagel.autobahn.carlink.CarPreferenceStore

/**
 * A [CarPreferenceStore] built by [open] on its first use, by whichever thread uses it first (the car link's and the
 * editor's worker; profile export), so building the app's object graph on the main thread opens no preferences file.
 */
class LazyCarPreferenceStore(open: () -> CarPreferenceStore) : CarPreferenceStore {
    private val store by lazy(open)

    override fun get(key: String): CarPreference? = store.get(key)

    override fun put(key: String, preference: CarPreference) = store.put(key, preference)

    override fun remove(key: String) = store.remove(key)

    override fun keys(): Set<String> = store.keys()
}
