// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/** What is learned about a car lasts as long as this. */
class InMemoryGearDeliveryStore : GearDeliveryStore {
    private val records = LinkedHashMap<String, CarGearRecord>()

    @Synchronized
    override fun read(carKey: String): CarGearRecord = records[carKey] ?: CarGearRecord()

    @Synchronized
    override fun write(carKey: String, record: CarGearRecord): Boolean {
        if (record.isDefault) records.remove(carKey) else records[carKey] = record
        return true
    }

    @Synchronized
    override fun keys(): Set<String> = records.keys.toSet()
}

/** A resolver that remembers nothing between runs, with the standard built-in table. */
fun inMemoryGearDelivery(): GearDeliveryResolver = GearDeliveryResolver(InMemoryGearDeliveryStore())
