// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.car.history.CarName
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.Reached
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.toBlob
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.shizuku.StartFailure
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What Autobahn keeps and tells of a crash, when it starts safely, and which tile it stops. */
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

    /** In a release R8 puts some of our code into a library's class, and a way through Compose can be long. */
    @Test
    fun theLibrariesFramesAreKeptTooAndPushNoneOfOursOut() {
        fun at(c: String, line: Int) = StackTraceElement(c, "run", null, line)
        val e = IllegalStateException().apply {
            stackTrace = (List(40) { at("androidx.compose.Layout", it) } + at("dev.quantumbagel.autobahn.ui.Home", 7) + at("android.os.Looper", 8)).toTypedArray()
        }
        val frames = CrashRecord.of(e, now, "1", ended = true).frames
        assertEquals("androidx.compose.Layout.run:0", frames.first())
        assertEquals("ui.Home.run:7", frames.last())
        assertEquals(13, frames.size)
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
    }

    /** It is read before it is shared, but nobody should have to find these in it. */
    @Test
    fun theReportHasWhatHelpsAndNothingOfThePersonOrOfThisOneCar() {
        val recovery = start()
        recovery.crashed(failure("Sam wrote: meet me at 12 Elm Street, key sk-ant-123"))
        val file = dir.resolve("crashes")
        Files.write(file, Files.readAllBytes(file) + "1\tended\t1\tcalled Sam|a.B\tElm Street 12|a.B.c:1\n".toByteArray())
        // A car can say anything about itself, and its list has its Bluetooth address and a name.
        val bluetooth = ProtoWriter.encode { message(6) { string(1, "A1:B2:C3:D4:E5:F6") }; string(15, "Sam's car") }
        val services = ServiceDiscoveryResponse(listOf(ServiceDescriptor(8, otherFields = bluetooth.toBlob())))
        val identity = HeadUnitIdentity("Acme", "Roadster 1ACME23B4C5678901", "2026", "Unit", "SH-0 A1:B2:C3:D4:E5:F6", "555-010-9999", displayName = "Sam's car")
        fun attempt(transport: Transport, code: DiagnosisCode, vararg marks: Mark) = ConnectionRecord(
            startedAt = now, transport = transport, reached = Reached.SERVICES, durationMs = 900, code = code, services = services,
            car = CarName("Acme", "Roadster 1ACME23B4C5678901 A1:B2:C3:D4:E5:F6", "2026", "Unit SH-0 a1b2c3d4e5f6 555-010-9999 sam@example.org"),
            marks = marks.map { it to 900L },
        )
        val text = ProblemReport.text(
            ReportFacts(
                phone = "Maker Phone 9", android = "17 (API 37)", appVersion = "0.1.0", safeStart = false, overWireless = false,
                projection = ProjectionState(Phase.PROJECTING, LinkState.Streaming(videoFocused = true), carIdentity = identity, timeline = listOf(Mark.FIRST_FRAME_ACKNOWLEDGED to 900L)),
                windows = ModeState.Lost(LostReason.HandshakeFailed("said by Sam")), helper = StartFailure.HelperExited(3, listOf("said by Sam")), failures = recovery.log.read(),
                exits = listOf(ProcessExit(now, 7, ExitKind.LOW_MEMORY)),
                connections = listOf(attempt(Transport.WIRELESS, DiagnosisCode.NEGOTIATION_STALLED, Mark.CODEC_CONFIG_ACKNOWLEDGED), attempt(Transport.USB, DiagnosisCode.STOPPED_BY_USER, Mark.FIRST_FRAME_ACKNOWLEDGED)),
            ),
            ZoneOffset.UTC,
        )
        for (line in listOf(
            "Phone: Maker Phone 9, Android 17 (API 37)", "Autobahn: 0.1.0", "Last start of the helper: exit status 3",
            "Car now: Acme Roadster 2026, head unit Unit SH-0, cable: picture, PROJECTING",
            "  Acme Roadster 2026, head unit Unit SH-0, wireless: no picture, last error L08 NEGOTIATION_STALLED",
            "  Acme Roadster 2026, head unit Unit SH-0, cable: picture", "  8: other fields 6 15", "  1970-01-01 00:16:40 LOW_MEMORY",
            "    java.lang.IllegalStateException from java.lang.IllegalArgumentException",
        )) assertTrue("$line in\n$text", line in text.lines())
        for (never in listOf("Sam", "sam@", "Elm", "sk-ant", "1ACME", "A1:B2", "a1b2", "555", "meet")) assertFalse("$never in\n$text", text.contains(never, ignoreCase = true))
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
        assertFalse(start().safeStart)
    }

    @Test
    fun theSafeLayoutFitsEveryDisplayAndHasNoAppOrSavedThing() {
        val layout = SafeStart.layout()
        assertTrue(layout.layout.panes.all { it.content is PaneContent.Tile })
        val registry = TileRegistry.of(listOf(SafeStart.tile({}, {}).definition))
        val fit = FitValidator(registry, LayoutSolver(CompatProfiles.builtIn()))
        assertEquals(emptyList<Any>(), fit.validate(layout, DisplayProfiles.ALL))
        assertTrue(SafeStart.leavesOut(SettingsPage.ASSISTANT) && SafeStart.leavesOut(SettingsPage.APP_WINDOWS))
        assertTrue(SafeStart.leavesOut(SettingsPage.SETUP))
        assertFalse(SafeStart.leavesOut(SettingsPage.REPORT))
        assertFalse(SafeStart.leavesOut(SettingsPage.CAR_SCREEN) || SafeStart.leavesOut(SettingsPage.PRIVACY))
    }
}
