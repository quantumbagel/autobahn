// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.CounterState
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.drive.InteractionPolicy
import dev.quantumbagel.autobahn.prefs.InMemoryAppPrefs
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** Test doubles for the capability messages: the sentence says which case it is. */
object FakeMessages : CapabilityMessages {
    override fun notInstalled(label: String) = "$label is not installed"
    override fun appPanesLater(label: String) = "$label in a pane arrives later"
    override fun needsAppWindows(label: String) = "$label needs App windows"
    override fun widgetsLater() = "widgets arrive later"
}

/**
 * A [HomeController] wired like the app container, with in-memory or caller-supplied storage, a device-only vehicle
 * monitor on a manual clock, and the test's scheduler for every dispatcher.
 */
class HomeFixture(
    scope: TestScope,
    val openStore: () -> OpenedStore = {
        OpenedStore(
            InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 1_000L }),
            null
        )
    },
    val optional: List<OptionalService> = emptyList(),
    val profile: DisplayProfile = DisplayProfiles.TABLET,
    installed: Set<String> = setOf("com.example.music"),
    val prefs: InMemoryAppPrefs = InMemoryAppPrefs(),
    var apps: List<LaunchableApp> = listOf(LaunchableApp("com.example.music", "Music")),
    /** Whether App windows mode is on, as the capability check sees it. */
    var appWindowsOn: Boolean = false,
) {
    /** What Home asked of composed app panes, as "back 1" / "focus 1". */
    val appCalls = mutableListOf<String>()
    val appControl = object : dev.quantumbagel.autobahn.panes.AppPaneControl {
        override fun back(number: Int) {
            appCalls += "back $number"
        }

        override fun focus(number: Int) {
            appCalls += "focus $number"
        }
    }
    val counters = CounterState()
    val registry: TileRegistry = TileRegistry.builtIn(counters)
    val vehicleClock = ManualClock(0)
    val localMonitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vehicleClock), vehicleClock)
    val simulated = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** The connected car's picture. Home is told that it came or went by [AppPaneIntent.Host], as in the app. */
    var car: DisplayProfile? = null
    /** The phone's lock keeps apps in windows from running. */
    var phoneLocked = false

    /** The displays of cars that connected before. */
    var knownCars: List<DisplayProfile> = emptyList()
    val interactions = InteractionPolicy({ localMonitor })
    private var ids = 0

    val capability = AppCapabilityCheck(InstalledApps { it in installed }, FakeMessages) { appWindowsOn }
    val controller = HomeController(
        scope = scope.backgroundScope,
        worker = StandardTestDispatcher(scope.testScheduler),
        io = StandardTestDispatcher(scope.testScheduler),
        openStore = openStore,
        registry = registry,
        compat = CompatProfiles.builtIn(),
        monitor = localMonitor,
        prefs = prefs,
        clock = Clock { 1_000L },
        capability = capability,
        launchable = LaunchableApps { apps },
        initialProfile = profile,
        optionalServices = optional,
        newRequestId = { "r${++ids}" },
        carDisplay = { car },
        knownCarDisplays = { knownCars },
        simulated = simulated,
        interactions = interactions,
        appControl = appControl,
        appPanes = dev.quantumbagel.autobahn.panes.AppPaneTracker(Clock { 1_000L }) { phoneLocked },
    )

    val state: HomeUiState get() = controller.state.value

    /** What the car display shows. */
    val onCar: HomeUiState get() = controller.carState.value

    /** The car [key] shows our picture: its own layout opens and its apps move there, as in the app. */
    fun connectCar(
        display: DisplayProfile = DisplayProfiles.WIDE_CAR, key: String = "acme/roadster/2026", first: List<String> = emptyList(),
    ) {
        car = display
        send(CarScreenIntent.Connected(key, display, first), AppPaneIntent.Host(onCar = true))
    }

    fun disconnectCar() {
        car = null
        send(AppPaneIntent.Host(onCar = false), CarScreenIntent.Gone)
    }

    fun sendOnCar(vararg intents: HomeIntent) = intents.forEach { send(OnDisplay(checkNotNull(car), it)) }

    fun send(vararg intents: HomeIntent) = intents.forEach(controller::onIntent)
}
