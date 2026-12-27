// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarCoordinatorTest {
    private val picture = SurfaceStatus(1, SurfacePhase.SHOWING, 2)
    private val released = SurfaceStatus(1, SurfacePhase.RELEASED, 4)
    private val car = DisplayProfiles.WIDE_CAR
    private val acme = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")

    @Test
    fun followsTheSourceRestoresThisCarsPreferencesAndRemembersChanges() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        // Saved earlier: a "Weekend" screen.
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val weekend = f.state.document!!.layout
        // Then a different screen, active on the phone when the car connects.
        f.send(
            EditIntent.ChooseContent(
                dev.quantumbagel.autobahn.core.screen.PaneId("p1"),
                dev.quantumbagel.autobahn.core.screen.PaneContent.Empty
            ),
            EditIntent.SaveAs("Work"),
        )
        runCurrent()
        assertEquals("Work", f.state.document!!.activeScreen)
        val phone = f.state.document!!

        val store = InMemoryCarPreferenceStore()
        // Remembered for this car by an earlier build under :car's carKey(): moved to the one key on connect.
        store.put(acme.carKey()!!, CarPreference("weekend", ThemeMode.NIGHT))
        store.put(CarProfiles.preferenceKey(car), CarPreference("work", ThemeMode.DAY))
        val projection = MutableStateFlow(ProjectionState())
        val sensors = MutableSharedFlow<TimedSensorBatch>(extraBufferCapacity = 8)
        val heard = MutableStateFlow<Long?>(null)
        val sources = MutableStateFlow(CarSource("test", projection, sensors, heard, simulated = false))
        val coordinator = CarCoordinator(
            scope = backgroundScope,
            sources = sources,
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(store),
            home = f.controller.carState,
            send = f.controller::onIntent,
            refreshMs = 60_000,
        )
        coordinator.start()
        runCurrent()
        assertEquals(CarLinkPhase.NONE, coordinator.state.value.phase)

        // The car connects and its picture appears: the car shows the remembered screen and theme, the phone its own.
        projection.value =
            ProjectionState(link = LinkState.Streaming(true), generation = 1, surface = picture, carIdentity = acme)
        coordinator.onCarProfile(car)
        runCurrent()
        assertTrue(coordinator.state.value.projecting)
        assertEquals("acme/roadster/2026", coordinator.state.value.carKey)
        assertEquals("acme/roadster/2026", f.localMonitor.car)
        assertEquals(weekend, f.onCar.document!!.layout)
        assertEquals("Weekend", f.onCar.document!!.activeScreen)
        assertEquals(ThemeMode.NIGHT, f.onCar.document!!.theme.mode)
        assertEquals("the phone is as it was", phone, f.state.document)

        // Sensors from the source reach the driving monitor. Speed 0 is a movement signal: without one in the session
        // `:vehicle` would not keep the Park reading past its freshness window.
        sensors.emit(TimedSensorBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK), speedE3 = listOf(0)), f.vehicleClock.nowMs()))
        runCurrent()
        assertTrue(f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)

        // Liveness from the source keeps that Park reading past its 2 s window (the car reports gear on change).
        repeat(8) {
            f.vehicleClock.advance(500)
            heard.value = f.vehicleClock.nowMs()
            runCurrent()
        }
        assertTrue(f.localMonitor.recheck().gear.held)
        assertTrue(f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)

        // A choice of theme is for both displays, and remembered for this car.
        f.send(EditIntent.SetTheme(f.state.document!!.theme.copy(mode = ThemeMode.HIGH_CONTRAST)))
        runCurrent()
        assertEquals(CarPreference("Weekend", ThemeMode.HIGH_CONTRAST), store.get("acme/roadster/2026"))
        assertNull("the old-form entry is gone", store.get(acme.carKey()!!))
        assertEquals(CarPreference("work", ThemeMode.DAY), store.get(CarProfiles.preferenceKey(car)))

        // Released: no longer projecting; the picture's host clears the profile.
        projection.value = ProjectionState(
            link = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)),
            generation = 1,
            surface = SurfaceStatus(1, SurfacePhase.RELEASING, 3),
        )
        runCurrent()
        // Ended, but :car has not said RELEASED: still restricted.
        assertEquals(CarLinkPhase.LOST, coordinator.state.value.phase)
        assertTrue(f.localMonitor.recheck().decision.restricted)
        projection.value = projection.value.copy(surface = released)
        coordinator.onCarProfile(null)
        runCurrent()
        assertEquals(CarLinkPhase.NONE, coordinator.state.value.phase)
        assertNull(coordinator.state.value.profile)
        assertNull(f.onCar.document)
        assertEquals(phone.layout, f.state.document!!.layout)
        assertEquals(DrivingDecision.OffTrip, f.localMonitor.recheck().decision)
    }

    /** What waits for the car's display goes ahead neither before it is there nor before the layout chosen for it. */
    @Test
    fun aCarIsOpeningUntilItShowsTheLayoutItOpensWithAndNotAgainAfterADrop() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.send(EditIntent.SaveAs("Weekend"), EditIntent.SaveAs("Work"))
        runCurrent()
        val store = InMemoryCarPreferenceStore()
        val projection = MutableStateFlow(ProjectionState())
        val coordinator = CarCoordinator(
            scope = backgroundScope,
            sources = MutableStateFlow(CarSource("test", projection, emptyFlow(), MutableStateFlow(null), simulated = false)),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(store),
            home = f.controller.carState,
            send = f.controller::onIntent,
            refreshMs = 60_000,
        )
        coordinator.start()
        runCurrent()
        assertFalse(coordinator.state.value.opening)
        val streaming = ProjectionState(link = LinkState.Streaming(true), generation = 1, surface = picture, carIdentity = acme)
        projection.value = streaming
        runCurrent()
        assertTrue("connected, and no picture yet", coordinator.state.value.opening)
        coordinator.onCarProfile(car)
        runCurrent()
        assertEquals("Work", f.onCar.document!!.activeScreen)
        assertFalse(coordinator.state.value.opening)

        projection.value = streaming.copy(link = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)))
        runCurrent()
        projection.value = streaming
        runCurrent()
        assertEquals(CarLinkPhase.CONNECTED, coordinator.state.value.phase)
        assertFalse("the layout never went away", coordinator.state.value.opening)

        projection.value = streaming.copy(link = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)), surface = released)
        coordinator.onCarProfile(null)
        runCurrent()
        store.put("acme/roadster/2026", CarPreference(defaultScreen = "Weekend"))
        val seen = mutableListOf<String?>()
        backgroundScope.launch { coordinator.state.filter { it.projecting && !it.opening }.collect { seen += f.onCar.document?.activeScreen } }
        projection.value = streaming.copy(generation = 2, surface = picture.copy(generation = 2))
        coordinator.onCarProfile(car)
        runCurrent()
        assertEquals("only once the chosen one is on screen", listOf<String?>("Weekend"), seen.distinct())
    }

    @Test
    fun aGearOnlyCarIsNotHeldInParkBecauseItsMovementCannotBeSeen() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val projection = MutableStateFlow(ProjectionState())
        val sensors = MutableSharedFlow<TimedSensorBatch>(extraBufferCapacity = 8)
        val heard = MutableStateFlow<Long?>(null)
        val coordinator = CarCoordinator(
            scope = backgroundScope,
            sources = MutableStateFlow(CarSource("test", projection, sensors, heard, simulated = false)),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(InMemoryCarPreferenceStore()),
            home = f.controller.carState,
            send = f.controller::onIntent,
            refreshMs = 60_000,
        )
        coordinator.start()
        projection.value =
            ProjectionState(link = LinkState.Streaming(true), generation = 1, surface = picture, carIdentity = acme)
        runCurrent()

        // Gear Park and nothing else: fresh, so Park is verified for its 2 s.
        sensors.emit(TimedSensorBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), f.vehicleClock.nowMs()))
        runCurrent()
        assertTrue(f.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)

        // The link stays alive, but the car never offered or sent speed or driving status: not held.
        repeat(8) {
            f.vehicleClock.advance(500)
            heard.value = f.vehicleClock.nowMs()
            runCurrent()
        }
        val view = f.localMonitor.recheck()
        assertTrue("${view.decision}", view.decision.restricted)
        assertEquals(GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL, view.gear.hold)
        assertFalse(view.gear.movementObservable)
    }

    @Test
    fun theChosenLayoutIsSkippedWhenItNoLongerExistsAndWhenItIsAlreadyThere() {
        val store = InMemoryCarPreferenceStore()
        val prefs = CarPreferences(store)
        val doc = dev.quantumbagel.autobahn.core.screen.DefaultScreens.builtIn()
        assertNull(prefs.opensWith("k", doc, listOf("Work")))
        store.put("k", CarPreference(defaultScreen = "Gone"))
        assertNull(prefs.opensWith("k", doc, listOf("Work")))
        store.put("k", CarPreference(defaultScreen = "work"))
        assertEquals(EditIntent.SwitchTo("Work"), prefs.opensWith("k", doc, listOf("Work")))
        assertNull(prefs.opensWith("k", doc.copy(activeScreen = "Work"), listOf("Work")))
    }
}

/** What earlier builds stored under the old key forms moves to the one car key, once, and never overwrites. */
class CarKeyMigrationTest {
    private val partial = HeadUnitIdentity(headUnitMake = "Fake", headUnitModel = "Bench")

    @Test
    fun preferencesMoveOnceAndANewerEntryUnderTheNewKeyWins() {
        val store = InMemoryCarPreferenceStore()
        val prefs = CarPreferences(store)
        store.put("car:make=acme;model=roadster;year=2026", CarPreference("Old", ThemeMode.DAY))
        assertTrue(prefs.migrate("car:make=acme;model=roadster;year=2026", "acme/roadster/2026"))
        assertEquals(CarPreference("Old", ThemeMode.DAY), store.get("acme/roadster/2026"))
        assertNull(store.get("car:make=acme;model=roadster;year=2026"))

        store.put("car:make=acme;model=roadster;year=2026", CarPreference("Stale", ThemeMode.NIGHT))
        store.put("acme/roadster/2026", CarPreference("New", ThemeMode.HIGH_CONTRAST))
        assertTrue(!prefs.migrate("car:make=acme;model=roadster;year=2026", "acme/roadster/2026"))
        assertEquals(CarPreference("New", ThemeMode.HIGH_CONTRAST), store.get("acme/roadster/2026"))
        assertNull("the stale old entry is dropped", store.get("car:make=acme;model=roadster;year=2026"))
    }

    @Test
    fun aPartialCarsGearSettingMovesToTheOneKeyBeforeTheMonitorReadsIt() = kotlinx.coroutines.test.runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val gear = dev.quantumbagel.autobahn.vehicle.policy.InMemoryGearDeliveryStore()
        val old = CarKeysFor.legacy(partial)!!
        gear.write(
            old, dev.quantumbagel.autobahn.vehicle.policy.CarGearRecord(
                dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting.ON_CHANGE
            )
        )
        val projection = MutableStateFlow(ProjectionState())
        val coordinator = CarCoordinator(
            scope = backgroundScope,
            sources = MutableStateFlow(CarSource("t", projection, MutableSharedFlow(), MutableStateFlow(null), false)),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(InMemoryCarPreferenceStore()),
            home = f.controller.carState,
            send = f.controller::onIntent,
            refreshMs = 60_000,
            gearStore = gear,
        )
        coordinator.start()
        projection.value = ProjectionState(
            link = LinkState.Streaming(true), generation = 1,
            surface = SurfaceStatus(1, SurfacePhase.SHOWING, 1), carIdentity = partial,
        )
        runCurrent()
        val key = CarKeysFor.of(partial)!!
        assertEquals(key, f.localMonitor.car)
        assertEquals(dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting.ON_CHANGE, gear.read(key).setting)
        assertTrue(gear.read(old).isDefault)
        assertEquals(setOf(key), gear.keys())
    }
}
