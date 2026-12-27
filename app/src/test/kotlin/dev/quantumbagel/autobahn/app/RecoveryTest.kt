// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.prefs.SettingsPage
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What Autobahn keeps of a crash, when it starts safely, and which tile it stops. */
class RecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir: Path get() = folder.root.toPath()
    private var now = 1_000_000L

    /** The next process: everything is read from the files again. */
    private fun start(version: String = "1", endedBadly: (RunningStart) -> Boolean = { false }): Recovery {
        val starts = StartGuard(dir.resolve("starts"), version)
        starts.begin(endedBadly)
        return Recovery(starts, CrashLog(dir.resolve("crashes")), version) { now }
    }

    private fun failure(message: String = "x") = IllegalStateException("outer", IllegalArgumentException(message))

    @Test
    fun aRecordHasTheKindsAndOurOwnFramesAndNothingThatWasSaid() {
        val recovery = start()
        recovery.crashed(failure("going to 12 Elm Street"))
        val record = recovery.log.read().single()
        assertEquals(listOf("java.lang.IllegalStateException", "java.lang.IllegalArgumentException"), record.kinds)
        assertTrue(record.ended)
        assertEquals("1", record.version)
        assertEquals(now, record.atMillis)
        assertTrue(record.frames.first(), record.frames.first().startsWith("app.RecoveryTest.failure:"))
        assertFalse(record.frames.any { it.contains("junit") })
        val text = Files.readAllBytes(dir.resolve("crashes")).decodeToString()
        assertFalse(text.contains("Elm") || text.contains("outer"))
    }

    @Test
    fun onlyTheLastFailuresAreKeptAndABrokenLineLosesOnlyItself() {
        val log = CrashLog(dir.resolve("crashes"))
        repeat(CrashLog.KEPT + 5) { log.add(CrashRecord.of(failure(), it.toLong(), "1", ended = false)) }
        assertEquals(CrashLog.KEPT, log.read().size)
        assertEquals((CrashLog.KEPT + 4).toLong(), log.read().first().atMillis)
        val file = dir.resolve("crashes")
        Files.write(file, ("nonsense\n12\tother\t1\t\ta\tb\n" + Files.readAllBytes(file).decodeToString()).toByteArray())
        assertEquals(CrashLog.KEPT, log.read().size)
        assertTrue(log.clear())
        assertEquals(emptyList<CrashRecord>(), log.read())
    }

    @Test
    fun whatRepeatsWhileAutobahnCarriesOnIsKeptOncePerMinute() {
        val recovery = start()
        repeat(3) { recovery.carriedOn(failure()) }
        assertEquals(1, recovery.log.read().size)
        now += Recovery.REPEAT_MS
        recovery.carriedOn(failure())
        assertEquals(2, recovery.log.read().size)
        assertFalse(recovery.log.read().any { it.ended })
    }

    @Test
    fun twoFailedStartsInARowAreFollowedByASafeOne() {
        assertFalse(start().also { it.crashed(failure()) }.safeStart)
        assertFalse(start().also { it.crashed(failure()) }.safeStart)
        assertTrue(start().safeStart)
        // Until the person says so, even when the safe start itself lasted.
        assertTrue(start().also { it.starts.settled() }.safeStart)
        assertTrue(start().starts.startNormally())
        // One more failure is enough to come back here.
        assertFalse(start().also { it.crashed(failure()) }.safeStart)
        assertTrue(start().safeStart)
    }

    @Test
    fun aStartThatLastedMakesTheCountBeginAgain() = runTest {
        start().crashed(failure())
        val good = start()
        val watching = launch { good.settle() }
        good.homeDrawn()
        advanceTimeBy(Recovery.DRAWN_MS + 1)
        runCurrent()
        assertTrue(watching.isCompleted)
        // A crash an hour later is a crash, not a failed start.
        good.crashed(failure())
        assertEquals(2, good.log.read().size)
        assertFalse(start().also { it.crashed(failure()) }.safeStart)
        assertFalse(start().safeStart)
    }

    @Test
    fun withoutAScreenAStartSettlesByItself() = runTest {
        start().crashed(failure())
        val background = start()
        launch { background.settle() }
        advanceTimeBy(Recovery.NO_SCREEN_MS + Recovery.DRAWN_MS + 1)
        runCurrent()
        background.crashed(failure())
        assertFalse(start().also { it.crashed(failure()) }.safeStart)
    }

    @Test
    fun aStartThatHungCountsWhenAndroidSaysSoAndOneThatWasClosedDoesNot() {
        val asked = mutableListOf<RunningStart>()
        start().starts.running(RunningStart(41, 7))
        start(endedBadly = { asked += it; true }).starts.running(RunningStart(42, 8))
        assertEquals(listOf(RunningStart(41, 7)), asked)
        assertTrue(start(endedBadly = { true }).safeStart)

        Files.delete(dir.resolve("starts"))
        repeat(3) { start(endedBadly = { false }).starts.running(RunningStart(50 + it, 9)) }
        assertFalse(start(endedBadly = { throw SecurityException() }).safeStart)
    }

    @Test
    fun anUpdateGetsItsOwnTries() {
        repeat(2) { start().crashed(failure()) }
        assertTrue(start().safeStart)
        assertFalse(start(version = "2").safeStart)
    }

    @Test
    fun anUnreadableFileStartsAsUsual() {
        Files.write(dir.resolve("starts"), byteArrayOf(-1, 0, 13, 10, 3))
        assertFalse(start().safeStart)
        Files.write(dir.resolve("starts"), "version 1\nfailed lots\nrunning me\nstopped\n".toByteArray())
        val r = start()
        assertFalse(r.safeStart)
        assertEquals(emptySet<String>(), r.tiles.stopped.value)
    }

    @Test
    fun theTileBeingDrawnIsStoppedUntilItIsTriedAgain() {
        val first = start()
        first.tiles.enter("clock")
        first.tiles.leave("clock")
        first.tiles.enter("trip")
        first.crashed(failure())
        assertEquals("trip", first.log.read().single().tile)

        val next = start()
        assertEquals(setOf("trip"), next.tiles.stopped.value)
        next.tiles.retry("trip")
        assertEquals(emptySet<String>(), next.tiles.stopped.value)
        assertEquals(emptySet<String>(), start().tiles.stopped.value)
    }

    @Test
    fun aTileIsKnownByItsRendererInTheTraceAndAnotherThreadBlamesNone() {
        val r = start()
        r.tiles.owners = mapOf("other" to "com.example.Other", "mine" to FailingRenderer::class.java.name)
        val e = runCatching { FailingRenderer().paint() }.exceptionOrNull()!!
        r.pictureFailed(RuntimeException(e))
        assertEquals(setOf("mine"), r.tiles.stopped.value)
        assertEquals("mine", r.log.read().single().tile)
        assertFalse("Autobahn carried on", r.log.read().single().ended)

        r.tiles.enter("clock")
        r.crashed(failure(), Thread())
        assertNull(r.log.read().first().tile)
        assertEquals(setOf("mine"), r.tiles.stopped.value)
    }

    private class FailingRenderer {
        fun paint() {
            listOf(1).forEach { check(it == 2) }
        }
    }

    @Test
    fun theSafeLayoutFitsEveryDisplayAndHasNoAppOrSavedThing() {
        val layout = SafeStart.layout()
        assertNull(layout.theme.wallpaper)
        assertTrue(layout.rail.shortcuts.isEmpty())
        assertTrue(layout.layout.panes.all { it.content is PaneContent.Tile })
        val registry = TileRegistry.builtIn().with(SafeStart.tile)
        val fit = FitValidator(registry, LayoutSolver(CompatProfiles.builtIn()))
        assertEquals(emptyList<Any>(), fit.validate(layout, DisplayProfiles.ALL))
        assertTrue(SafeStart.leavesOut(SettingsPage.ASSISTANT) && SafeStart.leavesOut(SettingsPage.APP_WINDOWS))
        assertFalse(SafeStart.leavesOut(SettingsPage.CAR_SCREEN) || SafeStart.leavesOut(SettingsPage.PRIVACY))
    }
}
