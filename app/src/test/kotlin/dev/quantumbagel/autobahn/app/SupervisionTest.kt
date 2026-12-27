// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.carlink.CarCoordinator
import dev.quantumbagel.autobahn.carlink.CarLinkBridge
import dev.quantumbagel.autobahn.carlink.CarLinkListener
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.OptionalService
import dev.quantumbagel.autobahn.home.SystemEdit
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One failure never stops what runs beside it, or the next step of what failed. */
class SupervisionTest {
    private val reported = mutableListOf<String>()

    private fun TestScope.supervised(): CoroutineScope =
        backgroundScope + CoroutineExceptionHandler { _, e -> reported += e.javaClass.simpleName }

    @Test
    fun aValueThatCannotBeHandledDoesNotStopTheNextOne() = runTest {
        val values = MutableSharedFlow<Int>(extraBufferCapacity = 8)
        val handled = mutableListOf<Int>()
        val job = supervised().launchKept {
            values.collectKept { if (it == 2) throw NoClassDefFoundError("x") else handled += it }
        }
        runCurrent()
        listOf(1, 2, 3).forEach(values::tryEmit)
        runCurrent()
        assertEquals(listOf(1, 3), handled)
        assertEquals(listOf("NoClassDefFoundError"), reported)
        assertTrue(job.isActive)
    }

    @Test
    fun workThatFailsIsStartedAgainAfterAPauseThatGrows() = runTest {
        var starts = 0
        supervised().launchKept {
            starts++
            if (starts < 4) error("not yet") else awaitCancellation()
        }
        runCurrent()
        assertEquals(1, starts)
        advanceTimeBy(1_001)
        assertEquals(2, starts)
        advanceTimeBy(1_001)
        assertEquals("the second pause is longer", 2, starts)
        advanceTimeBy(60_000)
        assertEquals(4, starts)
        assertEquals(3, reported.size)
    }

    @Test
    fun itsOwnEndIsNoFailureButALeakedCancellationIs() = runTest {
        val scope = supervised()
        val job = scope.launchKept { awaitCancellation() }
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(job.isCancelled)
        assertEquals(emptyList<String>(), reported)

        var after = false
        scope.launchKept {
            kept { throw CancellationException("someone else's") }
            after = true
        }
        runCurrent()
        assertTrue(after)
        assertEquals(1, reported.size)
    }

    @Test
    fun homeTakesInputAlthoughAServiceFailedToStartAndAnIntentHitAMissingClass() = runTest {
        var started = false
        val f = HomeFixture(
            this, optional = listOf(OptionalService { error("no clock") }, OptionalService { started = true }),
        )
        f.controller.start()
        runCurrent()
        assertTrue("the next service still starts", started)
        assertEquals(NoticeKind.INTERNAL_PROBLEM, f.state.notice!!.kind)
        assertEquals("IllegalStateException", f.state.notice!!.detail)

        val theme = f.state.document!!.theme
        f.send(SystemEdit(EditIntent.SetTheme(theme.copy(mode = ThemeMode.NIGHT))) { throw NoClassDefFoundError("x") })
        f.send(SystemEdit(EditIntent.SetTheme(theme.copy(mode = ThemeMode.DAY))) { throw CancellationException("x") })
        runCurrent()
        f.send(EditIntent.SetTheme(theme.copy(mode = ThemeMode.HIGH_CONTRAST)))
        runCurrent()
        assertEquals(ThemeMode.HIGH_CONTRAST, f.state.document!!.theme.mode)
    }

    @Test
    fun theCarIsShownAsItIsAlthoughWhoeverListensToItFails() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val projection = MutableStateFlow(ProjectionState())
        val sources = MutableStateFlow(CarSource("test", projection, emptyFlow(), MutableStateFlow(null), simulated = false))
        val coordinator = CarCoordinator(
            scope = supervised(),
            sources = sources,
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(InMemoryCarPreferenceStore()),
            home = f.controller.carState,
            send = f.controller::onIntent,
            listener = object : CarLinkListener {
                override fun onConnected(generation: Int) = error("listener")
            },
            refreshMs = 60_000,
        )
        coordinator.start()
        projection.value = ProjectionState(link = LinkState.Streaming(true), generation = 1)
        runCurrent()
        assertEquals(CarLinkPhase.CONNECTED, coordinator.state.value.phase)
        assertEquals(listOf("IllegalStateException"), reported)
        projection.value = ProjectionState(link = LinkState.Idle, generation = 1)
        runCurrent()
        assertTrue(coordinator.state.value.phase != CarLinkPhase.CONNECTED)
    }
}
