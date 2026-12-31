// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.SizeClass
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Personalization: "make the trip smaller"; the same by touch-style edit requests; reopen from a file store; wide and compact;
 * Undo; and recovery when a set has an app that is not installed.
 */
class PersonalizationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val start = listOf("tile:trip", "tile:clock", "tile:media")

    private fun weights(r: AssistantRig): List<Double> =
        (r.editor.live.layout.wide as LayoutNode.Split).children.map { it.weight }

    private fun widths(r: AssistantRig): List<Double> = r.dashboard.view().panes.map { it.boundsDp.width }

    /** Where a hand lets go of the line at the window [index] to make it one place smaller. */
    private fun AssistantRig.pullTheLineIn(index: Int): EditOp = dashboard.rearrange { rules, now ->
        val line = rules.lines(now)[index]
        rules.rests(now, line).filter { it.brink == null && it.at < line.at - 1 }.maxBy { it.at }.next
    }!!

    private fun voiceScript(paneRef: String) =
        ScriptedProvider(listOf(step(call("window_change", "action" to "smaller", "window" to paneRef)), say("Smaller.")))

    @Test
    fun voiceAndTouchMakeEqualScreensThatSurviveARestartAndBothSizesAndUndo() = runTest {
        val dir = folder.root.toPath().resolve("voice")
        val r = rig(screen = start, provider = voiceScript("my trip"), storeDir = dir)
        r.park()

        val smaller = r.session.submit(UserInput.Speech("Make the trip smaller."))
        assertEquals(TurnStatus.COMPLETED, smaller.status)
        val (trip, clock, media) = widths(r)
        assertTrue("$trip, $clock, $media", trip < media - 1 && clock > media + 1)
        assertEquals("Trip is smaller.", smaller.exec("window_change").result.message)

        // The same edit as a touch-style request on a second, independent store.
        val touch = rig(screen = start, storeDir = folder.root.toPath().resolve("touch"))
        touch.park()
        val e = touch.editor
        assertTrue(
            e.submit(
                EditRequest(
                    "t1",
                    EditSource.TOUCH,
                    e.live.revision,
                    touch.pullTheLineIn(0)
                )
            ) is EditResult.Committed
        )
        assertEquals(e.live.layout, r.editor.live.layout)
        assertTrue(e.live.sameContentAs(r.editor.live))

        // Process death: a new rig over the same directory, no in-memory state.
        val reopened = rig(screen = listOf("tile:clock"), storeDir = dir)
        reopened.park()
        assertEquals(r.editor.live, reopened.editor.live)

        // Wide and compact: the same document, solved for each display; compact names what no longer fits.
        reopened.profile = DisplayProfiles.COMPACT
        assertEquals(SizeClass.COMPACT, reopened.dashboard.view().sizeClass)
        val compactTooSmall = reopened.editor.liveProblems().mapNotNull { it.pane }.toSet()
        reopened.profile = DisplayProfiles.WIDE_CAR
        assertEquals(SizeClass.WIDE, reopened.dashboard.view().sizeClass)
        assertTrue(reopened.editor.liveProblems().isEmpty())
        assertTrue(
            "the trip pane is the narrowest on compact",
            compactTooSmall.isEmpty() || reopened.editor.live.layout.ids.first() in compactTooSmall
        )

        // Undo by voice after the restart, through the same tool and the same editor rules.
        val undo = ScriptedProvider(listOf(step(call("undo")), say("Undone.")))
        val u = rig(screen = listOf("tile:clock"), storeDir = dir, provider = undo)
        u.park()
        u.session.submit(UserInput.Speech("undo"))
        assertEquals(listOf(1.0, 1.0, 1.0), weights(u))
    }

    @Test
    fun variantThePaneFoundByPosition() = runTest {
        val r = rig(screen = listOf("tile:clock", "tile:trip"), provider = voiceScript("right"))
        r.park()
        r.session.submit(UserInput.Typed("make the right one smaller"))
        widths(r).let { (clock, trip) -> assertTrue("$clock, $trip", trip < clock - 1) }
    }

    @Test
    fun aResetSaysWhatItClosesWhereThatIsAskedAndUndoBringsEverySetBack() = runTest {
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)
        val reset = listOf(step(call("sets", "action" to "close_everything")), say("All right."))
        val provider = ScriptedProvider(reset + reset + step(call("undo")) + say("All right."))
        val r = rig(screen = start, provider = provider, confirmations = confirmations)
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        val e = r.editor
        assertTrue(e.submit(EditRequest("s", EditSource.TOUCH, e.live.revision, EditOp.NewSet(PaneContent.Tile("places")))) is EditResult.Committed)
        val before = e.live
        assertEquals(1, before.sets.others.size)

        val no = r.session.submit(UserInput.Speech("Even out the windows"))
        assertEquals(ResultStatus.DECLINED, no.exec("sets").result.status)
        assertEquals(before, e.live)
        val asked = confirmations.asked.single()
        assertEquals(ConsequenceKind.RESET_LAYOUT, asked.kind)
        for (word in listOf("Every app and set", "undo")) assertTrue(word, word in asked.whatWillHappen)

        r.session.submit(UserInput.Speech("Start over with an empty layout"))
        assertTrue(e.live.sets.others.isEmpty())
        r.session.submit(UserInput.Speech("Undo what you did there, please"))
        assertTrue(e.live.sameContentAs(before))
    }

    @Test
    fun whileDrivingTheResizeIsAppliedAsUsual() = runTest {
        val r = rig(screen = start, provider = voiceScript("trip"))
        r.drive()
        val out = r.session.submit(UserInput.Speech("make the trip smaller"))
        assertEquals(ResultStatus.OK, out.exec("window_change").result.status)
        widths(r).let { (trip, _, media) -> assertTrue("$trip, $media", trip < media - 1) }
        assertTrue(r.monitor.recheck().decision.restricted)
    }

    @Test
    fun aSetWithAMissingAppNamesTheFailedPaneAndOffersRetryAndRestore() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("sets", "action" to "go", "set" to "last")), say("Switched, but Moonfin did not open."),
                step(call("undo")), say("Put back."),
            ),
        )
        val r = rig(screen = listOf("tile:clock", "tile:media"), provider = provider)
        r.park()
        val e = r.editor
        // A set with Moonfin in it; then Moonfin is uninstalled.
        e.submit(
            EditRequest(
                "s1",
                EditSource.TOUCH,
                e.live.revision,
                EditOp.NewSet(PaneContent.App("com.example.moonfin", "Moonfin"))
            )
        )
        e.submit(EditRequest("s2", EditSource.TOUCH, e.live.revision, EditOp.VisitSet(e.live.lastSet!!.id)))
        r.apps.uninstall("com.example.moonfin")
        val before = e.live

        val out = r.session.submit(UserInput.Speech("Take me to the other windows"))

        assertEquals(TurnStatus.PARTIAL, out.status)
        val switched = out.exec("sets").result
        assertEquals(ResultStatus.PARTIAL, switched.status)
        val failures = switched.facts["failures"] as JsonArray
        val failedPane = (failures.single() as JsonObject)["window"]
        val moonfins = e.live.layout.panes.single { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" }
        assertEquals(JsonPrimitive(moonfins.id.value), failedPane)
        assertTrue((failures.single() as JsonObject)["reason"].toString().contains("not installed"))
        val recovery = (switched.facts["recovery"] as JsonArray).map { (it as JsonObject)["action"] }
        assertEquals(listOf(JsonPrimitive("retry"), JsonPrimitive("undo")), recovery)
        assertNotEquals(before.layout, e.live.layout)

        val restored = r.session.submit(UserInput.Speech("Put it back the way it was"))
        assertEquals(ResultStatus.OK, restored.exec("undo").result.status)
        assertEquals(before.layout, e.live.layout)
        assertTrue(e.live.layout.panes.none { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
    }

    @Test
    fun retryAfterReinstallingShowsThePane() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("sets", "action" to "go", "set" to "last")), say("Moonfin failed."),
                step(call("window_app", "action" to "retry")), say("It is there now."),
            ),
        )
        val r = rig(screen = listOf("tile:clock"), provider = provider)
        r.park()
        val e = r.editor
        e.submit(
            EditRequest(
                "s1",
                EditSource.TOUCH,
                e.live.revision,
                EditOp.NewSet(PaneContent.App("com.example.moonfin", "Moonfin"))
            )
        )
        e.submit(EditRequest("s2", EditSource.TOUCH, e.live.revision, EditOp.VisitSet(e.live.lastSet!!.id)))
        val moonfin = r.apps.installed().single { it.packageName == "com.example.moonfin" }
        r.apps.uninstall("com.example.moonfin")
        r.session.submit(UserInput.Speech("take me to the other windows"))
        r.apps.install(moonfin)

        val out = r.session.submit(UserInput.Speech("try again"))
        assertEquals(ResultStatus.OK, out.exec("window_app").result.status)
        assertTrue(e.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
    }
}
