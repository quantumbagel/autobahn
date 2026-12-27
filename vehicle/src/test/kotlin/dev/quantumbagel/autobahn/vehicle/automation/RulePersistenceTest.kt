// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.parkRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Rule changes are written before they take effect. When the write fails:
 * - approve, resume, propose and an edit that keeps or grants approval are **not made** (memory stays as on disk);
 * - pause, delete and an edit that un-approves are **made in memory anyway** (fail closed: the rule stops now), and the
 *   engine reports that they are not saved, so they come back after a restart unless [AutomationEngine.saveRules]
 *   succeeds first.
 * Each case is checked in memory, on "disk", and after a simulated process death (a new engine from the disk).
 */
class RulePersistenceTest {
    /** The rule file as the host keeps it; [failing] makes every save throw, as a full disk would. */
    private class Disk {
        var saved: List<AutomationRule> = emptyList()
        var failing = false
        var saves = 0

        fun save(rules: List<AutomationRule>) {
            if (failing) throw IOException("write failed: ENOSPC (No space left on device)")
            saved = rules
            saves++
        }
    }

    private val rig = Rig()
    private val disk = Disk()

    private fun engine(rules: List<AutomationRule> = disk.saved) = AutomationEngine(
        rig.registry, rig.monitor, InMemoryRunLedger(), RecordingActionExecutor(), rig.clock, rules, onRulesChanged = disk::save,
    )

    private fun approvedEngine(): AutomationEngine {
        val e = engine()
        e.propose(parkRule())
        e.approve("on-park", e.rule("on-park")!!.fingerprint)
        assertTrue(e.rule("on-park")!!.isActive)
        return e
    }

    private fun AutomationEngine.restart() = engine(disk.saved)

    @Test
    fun aFailedApproveChangesNothingAnywhere() {
        val e = engine()
        e.propose(parkRule())
        disk.failing = true
        val change = e.approve("on-park", e.rule("on-park")!!.fingerprint)
        val notSaved = change as RuleChange.NotSaved
        assertFalse("an approval that is not on disk is not in effect", notSaved.inEffect)
        assertEquals(StoreFailure.Kind.NO_SPACE, notSaved.failure.kind)
        assertFalse(e.rule("on-park")!!.isApproved)
        assertFalse(e.hasUnsavedRules)
        assertFalse(disk.saved.single().isApproved)
        assertFalse(e.restart().rule("on-park")!!.isApproved)
    }

    @Test
    fun aFailedResumeLeavesTheRulePaused() {
        val e = approvedEngine()
        e.pause("on-park")
        disk.failing = true
        val change = e.resume("on-park") as RuleChange.NotSaved
        assertFalse(change.inEffect)
        assertTrue(e.rule("on-park")!!.paused)
        assertTrue(disk.saved.single().paused)
        assertTrue(e.restart().rule("on-park")!!.paused)
    }

    @Test
    fun aFailedProposeAndAFailedRenameAreNotMade() {
        val e = approvedEngine()
        disk.failing = true
        assertFalse((e.propose(parkRule(id = "second")) as RuleChange.NotSaved).inEffect)
        assertNull(e.rule("second"))
        assertFalse((e.edit("on-park", RuleEdit(name = "Renamed")) as RuleChange.NotSaved).inEffect)
        assertEquals("Rule on-park", e.rule("on-park")!!.name)
        assertEquals(listOf("on-park"), e.restart().rules().map { it.id })
    }

    @Test
    fun aFailedPauseStopsTheRuleNowAndSaysItIsNotSaved() {
        val e = approvedEngine()
        disk.failing = true
        val change = e.pause("on-park") as RuleChange.NotSaved
        assertTrue("fail closed: the pause holds for this process", change.inEffect)
        assertFalse(e.rule("on-park")!!.isActive)
        assertTrue(e.hasUnsavedRules)
        assertFalse("not on disk", disk.saved.single().paused)
        // Process death before a retry: the rule is active again, which is what the page said would happen.
        assertTrue(e.restart().rule("on-park")!!.isActive)

        // A retry once there is space makes it durable.
        disk.failing = false
        assertNull(e.saveRules())
        assertFalse(e.hasUnsavedRules)
        assertTrue(disk.saved.single().paused)
        assertFalse(e.restart().rule("on-park")!!.isActive)
    }

    @Test
    fun aFailedDeleteRemovesTheRuleNowAndAFailedRetryKeepsSayingSo() {
        val e = approvedEngine()
        disk.failing = true
        assertTrue((e.delete("on-park") as RuleChange.NotSaved).inEffect)
        assertNull(e.rule("on-park"))
        assertTrue(e.hasUnsavedRules)
        assertEquals(StoreFailure.Kind.NO_SPACE, e.saveRules()!!.kind)
        assertTrue(e.hasUnsavedRules)
        assertEquals(listOf("on-park"), e.restart().rules().map { it.id })

        disk.failing = false
        assertNull(e.saveRules())
        assertEquals(emptyList<AutomationRule>(), disk.saved)
        assertEquals(emptyList<AutomationRule>(), e.restart().rules())
    }

    @Test
    fun aFailedEditThatUnapprovesIsInEffectAndALaterSuccessfulWriteSavesItToo() {
        val e = approvedEngine()
        disk.failing = true
        val change = e.edit("on-park", RuleEdit(limits = Limits(cooldownMs = 1_000))) as RuleChange.NotSaved
        assertTrue("the old approved definition does not keep running", change.inEffect)
        assertFalse(e.rule("on-park")!!.isApproved)
        assertTrue(disk.saved.single().isApproved)

        // Any later write carries the whole set, the unsaved edit included.
        disk.failing = false
        assertTrue(e.propose(parkRule(id = "second")) is RuleChange.Changed)
        assertFalse(e.hasUnsavedRules)
        assertEquals(e.rules(), disk.saved)
        assertEquals(1_000L, e.restart().rule("on-park")!!.limits.cooldownMs)
    }

    @Test
    fun anExistingRulesFileStillDecodesWithItsApprovals() {
        val text = checkNotNull(javaClass.getResourceAsStream("/automation/rules-v1.json")).use { it.readBytes() }
            .toString(Charsets.UTF_8)
        val rules = (RuleBookJson.decode(text) as Decoded.Ok).value
        assertEquals(listOf("on-park", "fuel-low", "draft"), rules.map { it.id })
        assertEquals(listOf(true, false, false), rules.map { it.isActive })
        assertTrue(rules[1].isApproved && rules[1].paused)
        assertEquals(text, RuleBookJson.encode(rules))
    }

    @Test
    fun aSuccessfulChangeIsReportedOnlyAfterTheWrite() {
        val e = engine()
        val seen = ArrayList<Int>()
        val watching = AutomationEngine(
            rig.registry, rig.monitor, InMemoryRunLedger(), RecordingActionExecutor(), rig.clock,
            onRulesChanged = { seen += it.size; disk.save(it) },
        )
        assertTrue(watching.propose(parkRule()) is RuleChange.Changed)
        assertEquals(listOf(1), seen)
        assertEquals(watching.rules(), disk.saved)
        assertEquals(emptyList<AutomationRule>(), e.rules())
    }
}
