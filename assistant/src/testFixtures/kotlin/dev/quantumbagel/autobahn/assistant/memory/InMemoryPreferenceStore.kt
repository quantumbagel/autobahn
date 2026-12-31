// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.memory

/** What is remembered lasts as long as this. */
class InMemoryPreferenceStore : PreferenceStore {
    private var all = emptyList<Preference>()

    override fun load(): List<Preference> = all

    override fun save(preferences: List<Preference>) {
        all = preferences
    }
}
