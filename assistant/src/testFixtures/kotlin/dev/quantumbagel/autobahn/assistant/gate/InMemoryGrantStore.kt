// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

/** What is allowed lasts as long as this. */
class InMemoryGrantStore : GrantStore {
    private val data = HashMap<String, Set<Grant>>()
    private val withdrawn = HashMap<String, Set<Grant>>()

    @Synchronized
    override fun load(): Map<String, Set<Grant>> = data.toMap()

    @Synchronized
    override fun save(packageName: String, grants: Set<Grant>) {
        withdrawn[packageName] = withdrawn[packageName].orEmpty().withdrawnAfter(data[packageName].orEmpty(), grants)
        if (grants.isEmpty()) data.remove(packageName) else data[packageName] = grants.toSet()
    }

    @Synchronized
    override fun withdrawn(packageName: String, grant: Grant): Boolean = grant in withdrawn[packageName].orEmpty()
}
