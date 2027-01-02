// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapHost
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.car.service.CarMarks
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.carlink.CarMark
import dev.quantumbagel.autobahn.carlink.CarsWhileLocked
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.places.AppWindow
import dev.quantumbagel.autobahn.places.RouteWindows
import dev.quantumbagel.autobahn.places.ShownWindows
import dev.quantumbagel.autobahn.windows.WindowHost
import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.LockBar
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWhileLockedTest {
    private val dropped = Diagnosis(DiagnosisCode.TRANSPORT_FAILURE)
    private val mine = CarMarks("certificate A", "02:00:00:00:00:0A", null)

    private fun state(link: LinkState, session: Int, marks: CarMarks? = mine, up: SurfacePhase = SurfacePhase.SHOWING) = ProjectionState(
        link = link, generation = session, surface = SurfaceStatus(session, up), carMarks = marks,
        carIdentity = marks?.let { HeadUnitIdentity("Acme", "Roadster", "2026", "Unit", "One", softwareBuild = "$session") },
    )

    private fun mark(marks: CarMarks) = CarMark.of(state(LinkState.Streaming(true), 1, marks))!!

    private inner class Rig(scope: TestScope, val store: CarsWhileLocked.Store = InMemoryRules()) {
        val test = scope
        val cars = CarsWhileLocked(store, { test.testScheduler.currentTime }).also { it.load() }
        val car = MutableStateFlow(ProjectionState())

        /** The companion is a stand-in: it runs, and answers at once unless it is [mute]. */
        val helper = MutableStateFlow(HelperSays(on = true))
        var mute = false
        var bar = LockBar.NONE
        var wireless = false
        var open = false
        private val told = ArrayList<CarMay?>()
        private var may: CarMay? = null
        private var begun = false
        /** Not offered now, but most of what is tried here is about apps that go on. */
        val apps = MutableStateFlow(true)
        val follower = CarWhileLocked(cars, car, { wireless }, { open }, helper, apps) {
            told += it
            if (it == null || may == null) begun = false
            may = it
            helper.value = helper.value.copy(word = null)
            answer()
        }
        val now get() = follower.state.value

        init {
            scope.backgroundScope.launch { follower.follow() }
            scope.runCurrent()
        }

        /** As `LockRule` has it. */
        fun answer() {
            val may = may ?: return
            if (mute || !helper.value.on) return
            begun = bar == LockBar.NONE && (open || begun || may == CarMay.GO_ON)
            val state = if (may == CarMay.STOP_WITH_THE_LOCK) WhileLocked.OFF else if (begun) WhileLocked.ON else WhileLocked.UNLOCK_FIRST
            helper.value = helper.value.copy(word = WindowHost.LockWord(state, bar))
        }

        fun bars(what: LockBar) {
            bar = what
            answer()
            test.runCurrent()
        }

        fun told() = told.toList().also { told.clear() }
        fun now(state: ProjectionState): CarNow {
            car.value = state
            test.runCurrent()
            return now
        }

        fun plugIn(session: Int, marks: CarMarks = mine): CarNow {
            now(state(LinkState.Opening(), session, marks = null, SurfacePhase.NONE))
            return now(state(LinkState.Streaming(true), session, marks))
        }

        fun unplug() = now(state(LinkState.Ended(dropped), car.value.generation, up = SurfacePhase.RELEASED))

        fun unlock(then: () -> Unit = {}) {
            open = true
            bars(LockBar.NONE)
            test.testScheduler.advanceTimeBy(1_100)
            test.runCurrent()
            then()
            test.runCurrent()
            open = false
            answer()
        }
    }

    /** What people have: no window changes its display then, which can leave the phone stuck behind its lock screen. */
    @Test
    fun whereAppsDontGoOnAnAllowedCarWorksAndOnlyItsAppsStop() = runTest {
        val rig = Rig(this)
        rig.apps.value = false
        rig.cars.answer(mark(mine), true)
        assertEquals(Leave.YES to true, rig.plugIn(1).let { it.leave to it.open })
        assertEquals(listOf(CarMay.STOP_WITH_THE_LOCK), rig.told())
        assertTrue("its messages can be answered all the same", rig.now.trusted)
        // They may meanwhile, and no longer.
        rig.apps.value = true
        runCurrent()
        assertEquals(true, rig.now.open)
        rig.apps.value = false
        runCurrent()
        assertEquals(listOf(CarMay.GO_ON, CarMay.STOP_WITH_THE_LOCK), rig.told())
        // Lockdown closes the car all the same.
        rig.bars(LockBar.MORE_THAN_A_LOCK)
        assertEquals(false to false, rig.now.let { it.open to it.trusted })
        rig.unplug()
        assertEquals(false, rig.plugIn(2).open)
        // One that isn't allowed can be used after an unlock, but not trusted.
        rig.cars.answer(mark(mine), false)
        rig.unlock { assertEquals(true to false, rig.now.let { it.open to it.trusted }) }
    }

    @Test
    fun aCarIsAskedAboutOnceThePhoneIsUnlockedAndThenWorksAtOnce() = runTest {
        val rig = Rig(this)
        rig.plugIn(1).let {
            assertEquals(Leave.ASK, it.leave)
            assertEquals("nothing is shown on a receiver nobody knows", false, it.open)
        }
        rig.unlock { rig.cars.answer(rig.now.mark!!, true) }
        assertEquals(true, rig.now.open)
        assertEquals(listOf(CarMay.STOP_WITH_THE_LOCK, CarMay.GO_ON), rig.told())
        rig.unplug()
        assertEquals(listOf(null), rig.told())

        // The next day, after the process was gone, with the phone locked in a pocket and new software in the car.
        val later = Rig(this, rig.store)
        assertEquals(Leave.YES to true, later.plugIn(2).let { it.leave to it.open })
        assertEquals(listOf(CarMay.GO_ON), later.told())

        // The cable goes to something else before anybody saw the end of it: the same names, but not the car's key, or not its Bluetooth.
        for ((n, other) in listOf(mine.copy(certificate = "certificate B"), mine.copy(certificate = null), mine.copy(bluetooth = null)).withIndex()) {
            later.now(state(LinkState.Streaming(true), 3 + n, other))
            assertEquals("$n", Leave.ASK, later.now.leave)
            assertEquals("$n", false, later.now.open)
            assertEquals("$n", listOf(null, CarMay.STOP_WITH_THE_LOCK), later.told())
        }
        // Not allowed: it may be used once the phone was unlocked, but its apps stop with the lock.
        later.unlock { later.cars.answer(later.now.mark!!, false) }
        assertEquals(Leave.NO to true, later.now.leave to later.now.open)
        assertEquals(emptyList<CarMay?>(), later.told())
    }

    /** Lockdown, a restart, too many wrong tries: whatever the person allowed, and whatever becomes of the companion or the cable. */
    @Test
    fun whatIsMoreThanALockClosesEveryCarUntilThePhoneIsReallyUnlocked() = runTest {
        for (answer in listOf(true, false, null)) {
            val rig = Rig(this)
            if (answer != null) rig.cars.answer(mark(mine), answer)
            rig.plugIn(1)
            rig.unlock()
            assertEquals("$answer", true, rig.now.open)
            rig.bars(LockBar.MORE_THAN_A_LOCK)
            assertEquals("$answer", false to true, rig.now.open to rig.now.barred)

            rig.helper.value = HelperSays(on = false)
            runCurrent()
            assertEquals("$answer: the companion ended", false, rig.now.open)
            rig.unplug()
            assertEquals("$answer: plugged in again", false, rig.plugIn(2).open)
            rig.helper.value = HelperSays(on = true)
            rig.bars(LockBar.NONE)
            assertEquals("$answer: Android dropped the reason", false, rig.now.open)
            rig.unlock()
            assertEquals("$answer", true to false, rig.now.open to rig.now.barred)

            rig.bars(LockBar.OTHER_USER)
            assertEquals("$answer: somebody else's turn at the phone", false, rig.now.open)
        }
    }

    @Test
    fun aTrustedCarWaitsForTheCompanionsWordButNotForEver() = runTest {
        val rig = Rig(this)
        rig.cars.answer(mark(mine), true)
        rig.mute = true
        assertNull("nothing is shown yet", rig.plugIn(1).open)
        rig.mute = false
        rig.bars(LockBar.MORE_THAN_A_LOCK)
        assertEquals("it was in Lockdown all the time", false, rig.now.open)

        val silent = Rig(this, rig.store)
        silent.mute = true
        silent.plugIn(1)
        testScheduler.advanceTimeBy(CarWhileLocked.PATIENCE_MS + 1)
        runCurrent()
        assertEquals("then it says what to do", false, silent.now.open)
        silent.unlock()
        assertEquals("which helps", true, silent.now.open)

        // Without the companion no app runs in the car, but the rest of it works.
        val alone = Rig(this, rig.store)
        alone.helper.value = HelperSays(on = false)
        assertEquals(true, alone.plugIn(1).open)
        alone.mute = true
        alone.helper.value = HelperSays(on = true)
        runCurrent()
        assertEquals("it starts later: nothing blinks", true, alone.now.open)
    }

    @Test
    fun aCarWithoutACertificateNeedsThePhoneUnlockedEachTimeAndAWirelessDropIsNoNewTime() = runTest {
        val rig = Rig(this)
        rig.wireless = true
        val unproven = mine.copy(certificate = null)
        val paired = unproven.copy(paired = "02:00:00:00:00:0B")
        rig.plugIn(1, paired)
        rig.unlock { rig.cars.answer(rig.now.mark!!, true) }
        assertEquals(listOf(CarMay.STOP_WITH_THE_LOCK, CarMay.GO_ON_ONCE_UNLOCKED), rig.told())

        rig.now(state(LinkState.Reconnecting(1, 1_000, dropped), 1, paired, SurfacePhase.RELEASED))
        rig.now(state(LinkState.Opening(1, dropped), 1, null, SurfacePhase.RELEASED))
        rig.now(state(LinkState.Streaming(true, attempt = 1), 2, paired))
        assertEquals("the paired car came back", emptyList<CarMay?>() to true, rig.told() to rig.now.open)
        rig.now(state(LinkState.Reconnecting(1, 1_000, dropped), 2, paired, SurfacePhase.RELEASED))
        rig.now(state(LinkState.Opening(1, dropped), 2, null, SurfacePhase.RELEASED))
        rig.now(state(LinkState.Streaming(true, attempt = 1), 3, paired.copy(bluetooth = "02:00:00:00:00:0D")))
        assertEquals("another one came instead", listOf(null, CarMay.STOP_WITH_THE_LOCK) to false, rig.told() to rig.now.open)

        rig.unplug()
        rig.wireless = false
        assertEquals(Leave.EACH_TIME to false, rig.plugIn(4, unproven).let { it.leave to it.open })
        rig.unlock()
        assertEquals(true, rig.now.open)
        assertEquals("the cable was pulled for a moment", false, rig.plugIn(5, unproven).open)

        // Known by all there is of it: paired over Bluetooth with somebody else it is a new car, however alike the rest.
        rig.unplug()
        rig.wireless = true
        assertEquals(Leave.ASK, rig.plugIn(6, paired.copy(paired = "02:00:00:00:00:0C")).leave)
        // Names alone can be repeated by anybody.
        val bare = mark(CarMarks(null, null, null))
        rig.cars.answer(bare, true)
        assertEquals(Leave.EACH_TIME, rig.cars.leaveFor(bare))
    }

    @Test
    fun carsThatDifferOnlyInTheirPairingHaveAnAnswerEach() = runTest {
        val rig = Rig(this)
        val shared = CarMarks("one key for all of them", null, null)
        val his = mark(shared.copy(paired = "02:00:00:00:00:0B"))
        val hers = mark(shared.copy(paired = "02:00:00:00:00:0C"))
        rig.cars.answer(his, true)
        assertEquals(Leave.ASK, rig.cars.leaveFor(hers))
        rig.cars.answer(hers, true)
        assertEquals(Leave.YES to Leave.YES, rig.cars.leaveFor(his) to rig.cars.leaveFor(hers))
        rig.cars.answer(hers, false)
        assertEquals("over a cable nobody can tell which it is", Leave.NO, rig.cars.leaveFor(mark(shared)))
        val read = Rig(this, rig.store).cars
        assertEquals("after a restart", Leave.YES to Leave.NO, read.leaveFor(his) to read.leaveFor(hers))

        // Forgotten on the Car page, where both are one row.
        read.forget(his.key)
        for (cars in listOf(read, Rig(this, rig.store).cars)) assertEquals(Leave.ASK to Leave.ASK, cars.leaveFor(his) to cars.leaveFor(hers))
    }

    @Test
    fun aCarInDailyUseIsNeverTheOneThatIsForgotten() = runTest {
        val rig = Rig(this)
        rig.cars.answer(mark(mine), true)
        repeat(CarsWhileLocked.LIMIT) { n ->
            testScheduler.advanceTimeBy(1_000)
            rig.plugIn(2 * n + 1)
            assertEquals("always behind the lock", true, rig.now.open)
            rig.unplug()
            testScheduler.advanceTimeBy(1_000)
            rig.cars.answer(mark(mine.copy(certificate = "rental $n")), false)
        }
        assertEquals(Leave.YES, rig.cars.leaveFor(mark(mine)))
    }

    @Test
    fun whatCantBeReadOrKeptLeavesNoCarBehindAnEmptyPage() = runTest {
        val broken = object : CarsWhileLocked.Store {
            override fun read(): Map<String, String> = error("unreadable")
            override fun write(changes: Map<String, String?>) = error("full")
        }
        val rig = Rig(this, broken)
        assertEquals(Leave.ASK to false, rig.plugIn(1).let { it.leave to it.open })
        rig.unlock { rig.cars.answer(rig.now.mark!!, true) }
        assertEquals("until Autobahn ends", Leave.YES to true, rig.now.leave to rig.now.open)
    }

    @Test
    fun aQuestionThatWasPutOffComesWithTheNextConnectionAlsoAfterARestart() = runTest {
        val rig = Rig(this)
        rig.plugIn(1)
        rig.unlock()
        rig.follower.putOff()
        assertEquals(rig.now.stay, rig.follower.putOff.value)
        rig.unplug()
        rig.plugIn(2)
        assertTrue(rig.now.stay != rig.follower.putOff.value)
        // Connections are counted from one again by a new process, which knows of nothing that was put off.
        val later = Rig(this, rig.store)
        later.plugIn(1)
        assertTrue(later.now.stay != later.follower.putOff.value)
    }

    @Test
    fun aRouteForTheCarOpensTheMapThereWhenNoWindowHasOne() = runTest {
        val maps = MapApp("com.example.maps", "Maps", guides = true)
        val shown = MutableStateFlow(ShownWindows())
        val sent = ArrayList<Int>()
        var hidden = false
        var dashboard = false
        val other = MapApp("com.example.other", "Other", guides = true)
        var guiding: String? = null
        var cancelled = false
        val routes = RouteWindows(
            shown = { shown }, mapApps = { listOf(maps, other) }, guiding = { guiding },
            open = { number, _, _ -> sent += number; 0 },
            restore = { pkg, _ ->
                cancelled = true
                shown.value = ShownWindows(listOf(AppWindow(pkg, number = 7, generation = 1, ready = true)))
            },
            instead = { apps, car -> apps.first().takeIf { !hidden && (car || dashboard) } }, main = EmptyCoroutineContext,
        )
        val home = NavDestination(null, "Home", "1 Main Street", null, null)
        assertNull("not in the phone's window", routes.open(home, preview = false, onCar = false))
        assertEquals("Maps", routes.open(home, preview = false, onCar = true)!!.app)
        assertEquals(listOf(7), sent)
        // The route being replaced belongs to Maps, even if another map is open in front of it.
        guiding = maps.packageName
        shown.value = ShownWindows(listOf(AppWindow(other.packageName, 8, 1, ready = true)))
        assertEquals("Maps", routes.open(home, preview = false, onCar = true)!!.app)
        assertEquals(listOf(7, 7), sent)
        shown.value = ShownWindows()
        dashboard = true
        assertEquals("Maps", routes.open(home, preview = false, onCar = false)!!.app)
        assertEquals(listOf(7, 7, 7), sent)
        // The automation was paused while the map window was opening.
        shown.value = ShownWindows()
        cancelled = false
        assertNull(routes.open(home, preview = false, onCar = true) { !cancelled })
        assertEquals("no late route", listOf(7, 7, 7), sent)
        // Behind the lock no app may start in the car either.
        hidden = true
        shown.value = ShownWindows()
        assertNull(routes.open(home, preview = false, onCar = true))

        // Where no window takes it, nothing opens unseen on the phone's own locked screen.
        var away = true
        val launched = ArrayList<ViewIntent>()
        val phone = object : IntentLauncher {
            override fun handlerLabel(intent: ViewIntent) = "Maps"
            override fun launch(intent: ViewIntent) = launched.add(intent)
        }
        val navigation = IntentNavigation(phone, { MapHost(phoneAway = { away }) })
        assertTrue(navigation.navigate(home, preview = false) is NavigationResponse.Unavailable)
        assertTrue(launched.isEmpty())
        away = false
        assertTrue(navigation.navigate(home, preview = false) is NavigationResponse.Requested)
        assertEquals(1, launched.size)
    }
}

/** What a car may do lasts as long as this. */
private class InMemoryRules : CarsWhileLocked.Store {
    private val map = HashMap<String, String>()

    override fun read(): Map<String, String> = map.toMap()

    override fun write(changes: Map<String, String?>) {
        for ((k, v) in changes) if (v == null) map.remove(k) else map[k] = v
    }
}
