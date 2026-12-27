// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.settings.ActionChoice
import dev.quantumbagel.autobahn.settings.AutomationChoices
import dev.quantumbagel.autobahn.settings.TriggerChoice
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.DraftCondition
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

/** Writing, changing and copying a rule by hand, and the assistant's proposal in the same editor. */
class AutomationEditorTest {
    /** Opens apps by name; one called Gone is not installed. */
    private object Apps : ActionExecutor {
        override suspend fun execute(action: ActionSpec, context: ActionContext) = ActionResult.Done()

        override fun check(action: ActionSpec): ActionCheck = when (action.parameters["label"]) {
            null -> ActionCheck.Refused("Choose an app to open.")
            "Gone" -> ActionCheck.Refused("Gone isn't installed.")
            else -> ActionCheck.Fine
        }

        override fun describe(action: ActionSpec) = "open ${action.parameters["label"] ?: "an app"} in a new window"
    }

    private val registry = SignalRegistry.standard()
    private val clock = ManualClock(10_000)
    private var failing = false

    /** How many more changes are stored before the disk is full. */
    private var room = Int.MAX_VALUE
    private val engine = AutomationEngine(
        registry, DrivingMonitor(SignalStore(registry, clock), clock), InMemoryRunLedger(), Apps, clock,
        onRulesChanged = { if (failing || room-- <= 0) throw IOException("full") },
    )
    private val us = Units(UnitSystem.US, Locale.US)
    private val model = AutomationsModel(engine, registry, emptyMap(), { us }, Apps, copyName = { "$it, copy" })

    private fun open(label: String) = ActionSpec("open_app", mapOf("package" to "x", "label" to label), Allowance.ANY_STATE)

    private suspend fun AutomationsUi.then(intent: AutomationIntent) = model.onIntent(intent, this)

    private suspend fun AutomationsUi.change(f: (RuleDraft) -> RuleDraft) = then(AutomationIntent.ChangeDraft(f(editor!!.draft)))

    private suspend fun AutomationsUi.save(turnOn: Boolean = true) =
        then(AutomationIntent.SaveDraft(editor!!.preview!!.fingerprint, turnOn))

    @Test
    fun aRuleIsWrittenByHandPreviewedInPlainWordsAndTurnedOn() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New())
        assertEquals(RuleDraft.Missing.TRIGGER, ui.editor!!.draft.missing)
        assertNull(ui.editor!!.preview)
        ui = ui.change { it.copy(trigger = TriggerChoice.READING.start()) }
        assertEquals(RuleDraft.Missing.LEVEL, ui.editor!!.draft.missing)
        val fast = us.toSignal(50.0, SignalUnit.KM_PER_H)
        ui = ui.change { it.copy(trigger = Trigger.SignalCrossed("speed", Trigger.Direction.ABOVE, fast)) }
        ui = ui.change { it.copy(actions = listOf(ActionChoice.OPEN_APP.start())) }
        assertEquals(listOf("Choose an app to open."), ui.editor!!.preview!!.problems)
        assertFalse(ui.editor!!.ready)
        ui = ui.change {
            it.copy(
                actions = listOf(open("Maps")),
                conditions = listOf(DraftCondition.Level("fuel_level", false, 20.0, ExprUnit.PERCENT), AutomationChoices.parked),
            )
        }
        val preview = ui.editor!!.preview!!
        assertEquals("When speed rises above 50 mph", preview.trigger)
        assertEquals(listOf("Only if the fuel level is below 20 %", "Only if you're parked"), preview.conditions)
        assertTrue(preview.text(), "_" !in preview.text())
        assertEquals("Open Maps when speed rises above 50 mph", ui.editor!!.suggestedName)
        assertTrue("nothing is stored while it is written", engine.rules().isEmpty())

        ui = ui.save()
        assertNull(ui.editor)
        assertEquals(1, ui.editorDone)
        val rule = engine.rules().single()
        assertTrue(rule.isActive)
        assertEquals("Open Maps when speed rises above 50 mph", rule.name)
        assertEquals(80.4672, (rule.trigger as Trigger.SignalCrossed).threshold, 1e-9)
    }

    @Test
    fun savingWithoutTurningOnKeepsItOffAndAnEditTakesTheApprovalAway() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Music", actions = listOf(open("Music"))) }.save(turnOn = false)
        assertFalse(engine.rule("music")!!.isApproved)
        ui = ui.then(AutomationIntent.Edit("music")).save()
        assertTrue(engine.rule("music")!!.isActive)

        // Only the name: still the rule that was approved.
        ui = ui.then(AutomationIntent.Edit("music"))
        assertFalse(ui.editor!!.changed)
        ui = ui.change { it.copy(name = "Radio") }.save(turnOn = false)
        assertTrue(engine.rule("music")!!.isActive)
        assertEquals("Radio", engine.rule("music")!!.name)

        ui = ui.then(AutomationIntent.Edit("music")).change { it.copy(limits = it.limits.copy(oncePerTrip = true)) }
        assertTrue("until it is saved the old one runs", engine.rule("music")!!.isActive)
        ui.save(turnOn = false)
        assertFalse(engine.rule("music")!!.isApproved)
        assertEquals(2, engine.rule("music")!!.revision)
    }

    @Test
    fun aCopyIsANewRuleAndTheOriginalStays() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Music", actions = listOf(open("Music"))) }.save()
        ui = ui.then(AutomationIntent.Duplicate("music"))
        assertEquals("Music, copy", ui.editor!!.draft.name)
        assertTrue("there is something to lose", ui.editor!!.changed)
        ui.save()
        assertEquals(listOf("music", "music-copy"), engine.rules().map { it.id })
        assertTrue(engine.rules().all { it.isActive })
    }

    @Test
    fun aRuleThatCannotRunHereCanBeKeptButNotTurnedOn() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Old", actions = listOf(open("Gone"))) }
        val tried = ui.save()
        assertEquals("Gone isn't installed.", tried.message)
        assertNotNull(tried.editor)
        assertTrue(engine.rules().isEmpty())
        ui.save(turnOn = false)
        assertFalse(engine.rule("old")!!.isApproved)
        val change = model.approve("old", engine.rule("old")!!.fingerprint)
        assertEquals("the engine refuses it too", PageChange.Refused("Gone isn't installed."), change)
    }

    @Test
    fun onlyThePreviewOnScreenIsApproved() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Music", actions = listOf(open("Music"))) }
        val seen = ui.editor!!.preview!!.fingerprint
        ui = ui.change { it.copy(trigger = Trigger.StartedDriving()) }
        ui = ui.then(AutomationIntent.SaveDraft(seen, turnOn = true))
        assertNotNull(ui.message)
        assertTrue(engine.rules().isEmpty())
    }

    @Test
    fun aRuleThatCouldNotBeStoredStaysInTheEditor() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Music", actions = listOf(open("Music"))) }
        failing = true
        ui = ui.save()
        assertNotNull(ui.editor)
        assertFalse(ui.saveProblem!!.inEffect)
        failing = false
        ui = ui.then(ui.saveProblem!!.retry)
        assertNull(ui.editor)
        assertNull(ui.saveProblem)
        assertTrue(engine.rule("music")!!.isActive)
    }

    @Test
    fun theAssistantsProposalOpensInTheEditorAndThePersonsOwnDraftComesBackAfter() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New()).change { it.copy(name = "Mine") }
        val proposed = AutomationRule("fuel", "Fuel", Trigger.BecameParked(), actions = listOf(open("Maps")))
        ui = model.review(proposed, ui)
        assertEquals(DraftOrigin.ASSISTANT, ui.editor!!.origin)
        assertTrue("shown, not stored", engine.rules().isEmpty())
        assertTrue(ui.editor!!.ready)
        ui = ui.save()
        assertTrue(engine.rule("fuel")!!.isActive)
        assertEquals("Mine", ui.editor!!.draft.name)
        assertEquals("the page still leaves", 1, ui.editorDone)
        ui = ui.then(AutomationIntent.DiscardDraft)
        assertNull(ui.editor)
    }

    /** One rule called Music that is stored and on. */
    private suspend fun musicOn(): AutomationsUi = AutomationsUi()
        .then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        .change { it.copy(name = "Music", actions = listOf(open("Music"))) }.save()

    private fun AutomationsUi.row() = rules.single()

    private val everyTime: (RuleDraft) -> RuleDraft = { it.copy(limits = it.limits.copy(cooldownMs = 0)) }

    @Test
    fun theButtonsAreForTheStateTheRuleIsIn() = runTest {
        val new = AutomationsUi().then(AutomationIntent.New())
        assertEquals(listOf(EditorAction.APPROVE, EditorAction.SAVE_OFF), new.editor!!.actions)
        assertTrue("nothing can be pressed yet", new.editor!!.actions.none(new.editor!!::can))

        var ui = musicOn().then(AutomationIntent.Edit("music"))
        assertEquals(ApprovalState.APPROVED, ui.editor!!.stored)
        assertTrue("it is on already", ui.editor!!.actions.isEmpty())
        assertTrue("${ui.editor!!.preview!!.notes}", ui.editor!!.preview!!.notes.none { "approve" in it })
        assertEquals(listOf(EditorAction.SAVE), ui.change { it.copy(name = "Radio") }.editor!!.actions)
        val changed = ui.change(everyTime).editor!!
        assertEquals(listOf(EditorAction.APPROVE_CHANGES, EditorAction.SAVE_AND_TURN_OFF), changed.actions)
        assertTrue(changed.preview!!.notes.any { "approve" in it })

        ui = ui.then(AutomationIntent.Pause("music")).then(AutomationIntent.Edit("music"))
        assertEquals(listOf(EditorAction.RESUME), ui.editor!!.actions)
        assertEquals(listOf(EditorAction.RESUME, EditorAction.SAVE), ui.change { it.copy(name = "Radio") }.editor!!.actions)
        assertEquals(listOf(EditorAction.APPROVE, EditorAction.SAVE_OFF), ui.change(everyTime).editor!!.actions)

        ui = ui.change(everyTime).save(turnOn = false).then(AutomationIntent.Edit("music"))
        assertEquals(ApprovalState.UNAPPROVED, ui.editor!!.stored)
        assertEquals(listOf(EditorAction.APPROVE), ui.editor!!.actions)
    }

    @Test
    fun everyButtonLeavesTheRuleAsItsNameSays() = runTest {
        for (before in ApprovalState.entries) for (change in listOf<(RuleDraft) -> RuleDraft>({ it }, { it.copy(name = "Radio") }, everyTime)) {
            engine.rules().forEach { engine.delete(it.id) }
            var ui = musicOn()
            if (before == ApprovalState.PAUSED) ui = ui.then(AutomationIntent.Pause("music"))
            if (before == ApprovalState.UNAPPROVED) {
                ui = ui.then(AutomationIntent.Edit("music")).change { it.copy(limits = it.limits.copy(oncePerTrip = true)) }.save(turnOn = false)
            }
            assertEquals(before, ui.row().state)
            val opened = ui.then(AutomationIntent.Edit("music")).change(change)
            for (action in opened.editor!!.actions) {
                val stored = engine.rule("music")!!
                val saved = opened.save(action.turnsOn)
                val expected = when (action) {
                    EditorAction.APPROVE, EditorAction.APPROVE_CHANGES, EditorAction.RESUME -> ApprovalState.APPROVED
                    EditorAction.SAVE -> before
                    EditorAction.SAVE_OFF, EditorAction.SAVE_AND_TURN_OFF -> ApprovalState.UNAPPROVED
                }
                assertEquals("$before, $action", expected, saved.row().state)
                assertEquals("$before, $action", expected == ApprovalState.APPROVED, engine.rule("music")!!.isActive)
                assertNull(saved.editor)
                engine.delete("music")
                engine.propose(stored)
                if (stored.isApproved) engine.approve("music", stored.fingerprint)
                if (stored.paused) engine.pause("music")
            }
        }
    }

    @Test
    fun approvingAPausedRuleThatWasChangedTurnsItOnFromTheListToo() = runTest {
        var ui = musicOn().then(AutomationIntent.Pause("music"))
        ui = ui.then(AutomationIntent.Edit("music")).change(everyTime).save(turnOn = false)
        assertEquals(ApprovalState.UNAPPROVED, ui.row().state)
        ui = ui.then(AutomationIntent.Approve("music", ui.row().preview.fingerprint))
        assertEquals(ApprovalState.APPROVED, ui.row().state)
        assertTrue(engine.rule("music")!!.isActive)
    }

    @Test
    fun ifOnlyTheApprovalIsStoredItStaysPausedAndRetryDoesTheRest() = runTest {
        var ui = musicOn().then(AutomationIntent.Pause("music")).then(AutomationIntent.Edit("music")).change(everyTime)
        room = 2
        ui = ui.save()
        assertEquals("the edit and the approval", ApprovalState.PAUSED, ui.row().state)
        assertEquals(listOf(EditorAction.RESUME), ui.editor!!.actions)
        assertEquals("said beside the buttons", ui.editor!!.draft.ruleId, ui.about)
        room = Int.MAX_VALUE
        ui = ui.then(ui.saveProblem!!.retry)
        assertEquals(ApprovalState.APPROVED, ui.row().state)
        assertNull(ui.editor)
    }

    @Test
    fun aDraftFollowsWhatHappensToItsRuleInTheList() = runTest {
        var ui = musicOn().then(AutomationIntent.Edit("music")).change { it.copy(name = "Radio") }
        ui = ui.then(AutomationIntent.Pause("music"))
        assertEquals(listOf(EditorAction.RESUME, EditorAction.SAVE), ui.editor!!.actions)
        ui = ui.then(AutomationIntent.Delete("music"))
        assertNull(ui.editor!!.draft.ruleId)
        assertEquals("it would be a new one", listOf(EditorAction.APPROVE, EditorAction.SAVE_OFF), ui.editor!!.actions)
        assertTrue(ui.editor!!.changed)
        ui = ui.save()
        assertEquals("Radio", engine.rules().single().name)

        val untouched = ui.then(AutomationIntent.Edit(engine.rules().single().id))
        assertNull(untouched.then(AutomationIntent.Delete(engine.rules().single().id)).editor)
    }

    @Test
    fun theRetryOfADraftGoesWithTheDraft() = runTest {
        var ui = AutomationsUi().then(AutomationIntent.New(AutomationChoices.templates.first().draft))
        ui = ui.change { it.copy(name = "Music", actions = listOf(open("Music"))) }
        failing = true
        ui = ui.save()
        assertNotNull(ui.saveProblem)
        assertNull(ui.then(AutomationIntent.DiscardDraft).saveProblem)
        assertNull(ui.then(AutomationIntent.New()).saveProblem)
    }

    @Test
    fun anActionAddedToARuleThatWaitsForParkWaitsToo() {
        val inPark = open("Music").copy(allowance = Allowance.VERIFIED_PARK_ONLY)
        val both = AutomationChoices.adding(ActionChoice.PLAY, listOf(inPark), listOf(inPark))
        assertTrue(AutomationChoices.parkOnly(both))
        assertTrue("the last one was replaced", AutomationChoices.parkOnly(AutomationChoices.adding(ActionChoice.PLAY, emptyList(), listOf(inPark))))
        val anywhere = open("Music")
        assertFalse(AutomationChoices.anyParkOnly(AutomationChoices.adding(ActionChoice.PLAY, listOf(anywhere), listOf(inPark))))
        val mixed = listOf(inPark, anywhere)
        assertFalse("not all of it waits", AutomationChoices.parkOnly(mixed))
        assertTrue(AutomationChoices.anyParkOnly(mixed))
    }

    @Test
    fun rareFieldsAreOfferedOnlyWhereTheyMeanSomething() {
        val clock = RuleDraft(trigger = Trigger.TimeOfDay(450))
        assertFalse("without a car a trip has no end", AutomationChoices.asksTrip(clock))
        assertTrue("it can be taken out", AutomationChoices.asksTrip(clock.copy(limits = clock.limits.copy(oncePerTrip = true))))
        assertTrue(AutomationChoices.asksTrip(RuleDraft(trigger = Trigger.BecameParked())))
        val names = AutomationChoices.formulaNames(registry)
        assertTrue("$names", "speed" in names && "is_parked" in names)
        assertTrue("$names", names.none { it in setOf("ignition", "fuel_range", "battery_level") })
    }

    @Test
    fun aTypedLevelTakesACommaAndOtherDigitsAndNothingElse() {
        assertEquals(12.5, AutomationChoices.number(" 12,5 ")!!, 0.0)
        assertEquals(-3.0, AutomationChoices.number("−3")!!, 0.0)
        assertEquals(42.0, AutomationChoices.number("٤٢")!!, 0.0)
        for (bad in listOf("", "-", "1e9", "NaN", "12 km", "1.2.3")) assertNull(bad, AutomationChoices.number(bad))
        assertEquals("50", AutomationChoices.shown(80.4672, ExprUnit.KMH, ExprUnit.MPH))
        assertEquals("", AutomationChoices.shown(Double.NaN, null, null))
    }
}
