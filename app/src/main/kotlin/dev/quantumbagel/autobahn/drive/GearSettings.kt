// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.CarGearRecord
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.FileGearDeliveryStore
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryStore
import dev.quantumbagel.autobahn.vehicle.policy.GearExplanation
import dev.quantumbagel.autobahn.vehicle.policy.LearnedDelivery

/**
 * `:vehicle`'s [FileGearDeliveryStore], opened on first use rather than at construction, so building the app's object
 * graph reads no file. The monitor reads the store only once a car has been identified.
 */
class LazyGearDeliveryStore(private val open: () -> FileGearDeliveryStore) : GearDeliveryStore {
    private val store by lazy(open)

    /** Why the file could not be read when it was opened (it was kept aside), or null; null too before it is opened. */
    val loadProblem: String? get() = if (opened) store.loadProblem else null

    @Volatile
    private var opened = false

    private fun s(): FileGearDeliveryStore = store.also { opened = true }

    override fun read(carKey: String): CarGearRecord = s().read(carKey)

    override fun write(carKey: String, record: CarGearRecord): Boolean = s().write(carKey, record)

    override fun keys(): Set<String> = s().keys()
}

/** What the Car screen page shows about one car's gear delivery, and what it may change. */
data class GearDeliveryView(
    /** The car's key; null when the head unit did not identify itself (then nothing can be remembered for it). */
    val carKey: String?,
    val setting: GearDeliverySetting,
    val learned: LearnedDelivery?,
    /** `:vehicle`'s explanation of how gear is being treated right now. */
    val explanation: GearExplanation,
    /**
     * How long an old Park report is kept without the car's speed or driving status arriving, for this car (always in
     * force; `:vehicle`'s default unless the person chose another).
     */
    val movementWithinMs: Long = GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS,
) {
    val canChange: Boolean get() = carKey != null
}

/**
 * The per-car gear-delivery setting (Automatic, Reports continuously, Reports only on change) and "Forget what was
 * learned", on the monitor's own [DrivingMonitor.gearDelivery] resolver. Every change re-evaluates the monitor, so a
 * new setting takes effect at once. The store writes a file: call [set] and [forget] off the main thread.
 */
class GearSettings(private val monitor: DrivingMonitor) {
    fun view(carKey: String?): GearDeliveryView {
        val r = monitor.gearDelivery
        return GearDeliveryView(
            carKey, r.setting(carKey), r.learned(carKey), monitor.recheck().gear, r.movementRequirement(carKey),
        )
    }

    /**
     * Sets how long an old Park report is kept without speed or driving status for this car, or back to the default
     * (null). There is no "off". False when there is no car key, the limit is outside `:vehicle`'s range, or it could not
     * be saved.
     */
    fun setMovementWithin(carKey: String?, withinMs: Long?): Boolean {
        val key = carKey ?: return false
        val saved = monitor.gearDelivery.setMovementRequirement(key, withinMs)
        monitor.refresh()
        return saved
    }

    /** False when there is no car key or the setting could not be saved. */
    fun set(carKey: String?, setting: GearDeliverySetting): Boolean {
        val key = carKey ?: return false
        val saved = monitor.gearDelivery.setSetting(key, setting)
        monitor.refresh()
        return saved
    }

    fun forget(carKey: String?): Boolean {
        val key = carKey ?: return false
        val done = monitor.gearDelivery.forgetLearned(key)
        monitor.refresh()
        return done
    }

    /** Everything about the car goes: what was learned and what was chosen. */
    fun forgetCar(carKey: String): Boolean = monitor.gearDelivery.forgetCar(carKey)
}
