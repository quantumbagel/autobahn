// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.FakeMessages
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An `open_app` automation opens the app running in its pane, also when the stored rule says `mode=shortcut` (proposed
 * while App windows was off, or by an earlier build). While the app can't run in a pane the action fails with the edit
 * pipeline's reason; it is never placed as a shortcut instead.
 */
class LiveHostingExecutorTest {
    private val music = "com.example.music"
    private val key = RunKey("open-music", "s1", 1)
    private val context = ActionContext(key, "s1", DrivingDecision.OffTrip, 0)
    private val position = ActionPosition(key, 0, 1)

    /** What `:assistant`'s automation tool stores when App windows is off (ReferenceResolver.bestMode → shortcut). */
    private val proposedWhileOff = ActionSpec(
        ScreenEditorActionExecutor.OPEN_APP,
        mapOf("package" to music, "label" to "Music", "mode" to "shortcut"),
    )

    private fun capability(on: () -> Boolean) = AppCapabilityCheck(InstalledApps { it == music }, FakeMessages, on)

    @Test
    fun everyStoredModeOfAnAppInAPaneIsCarriedOutAsTheAppRunning() {
        val executor = LiveHostingExecutor(RecordingActionExecutor(), capability { false })

        val noMode = proposedWhileOff.copy(parameters = proposedWhileOff.parameters - "mode")
        val stored = listOf(noMode) + listOf("shortcut", "SHORTCUT", "embedded", "hologram").map {
            proposedWhileOff + ("mode" to it)
        }
        stored.forEach { assertEquals("$it", proposedWhileOff + ("mode" to "embedded"), executor.resolve(it)) }

        // Other commands and the other hosting modes this build knows pass unchanged.
        val split = proposedWhileOff + ("mode" to "system_split")
        assertEquals(split, executor.resolve(split))
        val switch = ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Trip"))
        assertEquals(switch, executor.resolve(switch))
    }

    @Test
    fun whetherTheAppCanRunInAPaneIsAskedWhenTheRuleRuns() = runTest {
        var on = false
        val inner = RecordingActionExecutor()
        val executor = LiveHostingExecutor(inner, capability { on })

        for (mode in listOf("shortcut", "embedded", "hologram")) {
            val action = proposedWhileOff + ("mode" to mode)
            val refused = ActionResult.Failed("Music needs App windows")
            assertEquals(mode, refused, executor.execute(action, context, position))
            assertEquals(mode, refused, executor.execute(action, context))
        }
        assertEquals(
            ActionResult.Failed("Gone is not installed"),
            executor.execute(proposedWhileOff + ("package" to "com.gone") + ("label" to "Gone"), context, position),
        )
        assertTrue("nothing reached the editor", inner.calls.isEmpty())

        on = true
        assertEquals(ActionResult.Done(), executor.execute(proposedWhileOff, context, position))
        val call = inner.calls.single()
        assertEquals("embedded", call.action.parameters["mode"])
        assertEquals("the edit keeps the firing's own id", position, call.position)
    }

    @Test
    fun aRefusalWithoutAReasonStillSaysWhatToDo() = runTest {
        val silent = CapabilityCheck { CapabilityVerdict.Unsupported("") }
        val executor = LiveHostingExecutor(RecordingActionExecutor(), silent, unavailableWords = { "Enable it for $it." })
        assertEquals(
            ActionResult.Failed("Enable it for Music."),
            executor.execute(proposedWhileOff, context, position),
        )
    }

    @Test
    fun anUnavailableWindowCannotBeRestoredByALegacyRule() = runTest {
        val f = HomeFixture(this, appWindowsOn = true)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        f.send(
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(music, HostingMode.SHORTCUT, "Music")),
            EditIntent.MinimizePane(PaneId("p1")),
        )
        runCurrent()
        val before = editor.live
        assertEquals(PaneId("p1"), before.layout.minimized)
        f.appWindowsOn = false
        val executor = LiveHostingExecutor(
            ScreenEditorActionExecutor { DashboardHost(editor, f.registry, { f.state.profile }) }, f.capability,
        )
        assertEquals(ActionResult.Failed("Music needs App windows"), executor.execute(proposedWhileOff, context, position))
        assertEquals(before, editor.live)
    }

    @Test
    fun appWindowsGoingOffJustAfterItWasAskedChangesNothingEither() = runTest {
        val f = HomeFixture(this, appWindowsOn = false)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        val before = editor.live
        // The executor was told yes; the pipeline, asked for the edit itself, says no.
        val executor = LiveHostingExecutor(
            ScreenEditorActionExecutor { DashboardHost(editor, f.registry, { f.state.profile }) },
            capability { true },
        )
        val result = executor.execute(proposedWhileOff, context, position)
        runCurrent()
        assertTrue("$result", result is ActionResult.Failed)
        assertTrue("$result", (result as ActionResult.Failed).reason.contains("needs App windows"))
        assertEquals(before, editor.live)
    }

    @Test
    fun anApprovedRuleFromWhenTheModeWasOffOpensTheAppInItsPaneOnceItIsOn() = runTest {
        val f = HomeFixture(this, appWindowsOn = true)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        val executor = LiveHostingExecutor(
            ScreenEditorActionExecutor { DashboardHost(editor, f.registry, { f.state.profile }) },
            capability { true },
        )
        val result = executor.execute(proposedWhileOff, context, position)
        runCurrent()
        // Nobody shows the app in this test, so its appearance is not observed: the action is reported honestly as
        // carried out in a reduced form (requested, not yet seen), not as done.
        assertTrue("$result", result is ActionResult.Partial)
        assertTrue("$result", (result as ActionResult.Partial).detail.contains("hasn't appeared yet"))
        val pane = editor.live.layout.panes.single { it.content is PaneContent.App }
        val added = pane.content as PaneContent.App
        assertEquals(HostingMode.EMBEDDED, added.mode)
        assertEquals(music, added.packageName)
        // The editor still awaits the pane's real outcome; once the host reports it, the edit's outcome is complete.
        val requestId = position.requestId
        assertTrue(editor.outcome(requestId) is dev.quantumbagel.autobahn.core.edit.EditOutcome.Pending)
        editor.report(requestId, pane.id, dev.quantumbagel.autobahn.core.pane.PaneObservation.Appeared)
        assertEquals(
            dev.quantumbagel.autobahn.core.edit.EditOutcome.AllAppeared(requestId, setOf(pane.id)),
            editor.outcome(requestId),
        )
    }

    @Test
    fun theApprovalPreviewSaysTheRuleNeedsAppWindowsAndItCanBeApprovedBeforeThatIsOn() {
        val executor = LiveHostingExecutor(ScreenEditorActionExecutor { error("not run") }, capability { false })
        val clock = dev.quantumbagel.autobahn.vehicle.time.ManualClock(0)
        val registry = dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry.standard()
        val monitor = dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor(
            dev.quantumbagel.autobahn.vehicle.signals.SignalStore(registry, clock), clock,
        )
        val engine = dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine(
            registry, monitor, dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger(), executor, clock,
        )
        val rule = dev.quantumbagel.autobahn.vehicle.automation.AutomationRule(
            "open-music", "Music when I park", dev.quantumbagel.autobahn.vehicle.automation.Trigger.BecameParked(),
            actions = listOf(proposedWhileOff),
        )
        engine.propose(rule)
        val preview = engine.preview(rule.id)!!
        val words = preview.actions.single()
        assertTrue(words, words.contains("Music"))
        assertTrue(words, words.contains("if App windows is on"))
        assertFalse(words, words.contains("shortcut"))
        assertTrue("${preview.notes}", "Music needs App windows" in preview.notes)
        assertEquals(emptyList<String>(), preview.problems)
        engine.approve(rule.id, preview.fingerprint)
        assertTrue(engine.rule(rule.id)!!.isApproved)
        assertEquals("the stored rule is as it was", listOf(proposedWhileOff), engine.rule(rule.id)!!.actions)

        // An app that is gone can't be approved, and a mode the executor passes on keeps the inner words.
        val gone = proposedWhileOff + ("package" to "com.gone") + ("label" to "Gone")
        assertEquals(ActionCheck.Refused("Gone is not installed"), executor.check(gone))
        val split = proposedWhileOff + ("mode" to "system_split")
        assertEquals(ScreenEditorActionExecutor { error("not run") }.describe(split), executor.describe(split))
    }

    private operator fun ActionSpec.plus(p: Pair<String, String>) = copy(parameters = parameters + p)
}
