// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.places.PlacesService
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import java.io.IOException

/** The real automation engine and display preferences in memory, wired as the app container wires them, and a list of places. */
class FakePersonalSettings : PersonalSettings {
    private val clock = ManualClock(10_000)
    private val registry = SignalRegistry.standard()

    /** False: rules cannot be stored. */
    var storage = true
    val engine = AutomationEngine(
        registry, DrivingMonitor(SignalStore(registry, clock), clock), InMemoryRunLedger(),
        RecordingActionExecutor { ActionResult.Done() }, clock,
        onRulesChanged = { if (!storage) throw IOException("disk full") },
    )
    internal val display = DisplayPreferences(emptyMap<String, Any>()) { _, _ -> }
    val places = mutableListOf<ProfilePlace>()

    override fun automations(): List<AutomationRule> = engine.rules()
    override fun propose(rule: AutomationRule): RuleChange = engine.propose(rule)
    override suspend fun places(): List<ProfilePlace> = places.toList()
    override suspend fun keepPlaces(more: List<ProfilePlace>): List<ProfilePlace> {
        val new = more - places.toSet()
        val room = PlacesService.MAX_SAVED - places.size
        places += new.take(room)
        return new.drop(room)
    }

    override fun apps(): List<ProfileApp> = display.exported()
    override fun apply(app: ProfileApp) = display.import(app)
    override fun units(): UnitChoice = display.units.value
    override fun apply(units: UnitChoice) = display.setUnits(units)
}
