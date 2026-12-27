// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/**
 * Failure injection for the automations file: a write, fsync or rename that fails during approve, pause, resume, edit
 * or delete, checked in memory (the engine), on disk (the file read back) and in what the Automations page shows, and
 * again after a simulated process death (everything rebuilt from the disk).
 *
 * The rule: approve and resume (more permissive) never take effect unless saved; pause and delete (stricter) take
 * effect at once and, if not saved, the page says they come back at the next start unless Retry saves them.
 */
class AutomationsPersistenceTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val files = FaultyStoreFiles()
    private val path: Path by lazy { temp.root.toPath().resolve("automations/rules.json") }

    private val rule = AutomationRule(
        "on-park", "Music when I park", Trigger.BecameParked(),
        actions = listOf(ActionSpec("open_app", mapOf("package" to "com.example.music"))),
    )

    /** One app process: the rule file, the engine built from it, and the page's model. */
    private inner class Process(fileSystem: StoreFiles = files) {
        val file = RuleFile(path, fileSystem)
        val loaded = file.load()
        val engine = AutomationEngine(
            SignalRegistry.standard(), monitor, InMemoryRunLedger(), RecordingActionExecutor { ActionResult.Done() },
            clock, loaded.rules, onRulesChanged = file::save,
        )
        val model = AutomationsModel(engine, SignalRegistry.standard(), SyntheticDrives.ALL)
        var ui = model.snapshot(AutomationsUi(rulesFile = loaded.problem))

        suspend fun send(intent: AutomationIntent) {
            ui = model.onIntent(intent, ui)
        }

        fun state(id: String = rule.id) = ui.rules.firstOrNull { it.id == id }?.state
    }

    /** A process death: rebuilt from what is on disk, with a healthy file system. */
    private fun restart() = Process(StoreFiles.SYSTEM)

    private fun onDisk(): List<AutomationRule> = RuleFile(path).load().rules

    private suspend fun approvedProcess(): Process {
        val p = Process()
        p.engine.propose(rule)
        p.send(AutomationIntent.Approve(rule.id, rule.fingerprint))
        assertEquals(ApprovalState.APPROVED, p.state())
        return p
    }

    private fun assertNoTemporaryFile() =
        assertFalse(Files.exists(path.resolveSibling("rules.json.tmp")))

    @Test
    fun aFailedApproveIsNotMadeAndRetryMakesIt() = runTest {
        for (step in FaultyStoreFiles.Step.entries - FaultyStoreFiles.Step.READ) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val p = Process()
            p.engine.propose(rule)
            files.broken = step
            p.send(AutomationIntent.Approve(rule.id, rule.fingerprint))

            assertEquals("$step: the page still offers Approve", ApprovalState.UNAPPROVED, p.state())
            val problem = checkNotNull(p.ui.saveProblem) { "$step: the page says nothing" }
            assertFalse(problem.inEffect)
            assertEquals(StoreFailure.Kind.NO_SPACE, problem.failure.kind)
            assertEquals(AutomationIntent.Approve(rule.id, rule.fingerprint), problem.retry)
            assertFalse("$step: not approved in memory", p.engine.rule(rule.id)!!.isApproved)
            assertFalse("$step: not approved on disk", onDisk().single().isApproved)
            assertNoTemporaryFile()
            assertEquals(ApprovalState.UNAPPROVED, restart().state())

            files.broken = null
            p.send(problem.retry)
            assertEquals(ApprovalState.APPROVED, p.state())
            assertNull(p.ui.saveProblem)
            assertEquals(ApprovalState.APPROVED, restart().state())
        }
    }

    @Test
    fun aFailedResumeLeavesItPausedEverywhere() = runTest {
        val p = approvedProcess()
        p.send(AutomationIntent.Pause(rule.id))
        files.broken = FaultyStoreFiles.Step.RENAME
        p.send(AutomationIntent.Resume(rule.id))
        assertEquals(ApprovalState.PAUSED, p.state())
        assertFalse(p.ui.saveProblem!!.inEffect)
        assertTrue(onDisk().single().paused)
        assertEquals(ApprovalState.PAUSED, restart().state())
    }

    @Test
    fun aFailedPauseHoldsNowSaysItComesBackAndRetrySavesIt() = runTest {
        for (step in FaultyStoreFiles.Step.entries - FaultyStoreFiles.Step.READ) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            files.broken = null
            val p = approvedProcess()
            files.broken = step
            p.send(AutomationIntent.Pause(rule.id))

            assertEquals("$step: paused for this process", ApprovalState.PAUSED, p.state())
            assertFalse(p.engine.rule(rule.id)!!.isActive)
            val problem = checkNotNull(p.ui.saveProblem)
            assertTrue(problem.inEffect)
            assertEquals(AutomationIntent.SaveAgain, problem.retry)
            assertTrue(p.ui.unsaved)
            assertFalse("$step: the file still has it running", onDisk().single().paused)
            assertNoTemporaryFile()
            assertEquals("after a restart it is back, as the page said", ApprovalState.APPROVED, restart().state())

            files.broken = null
            p.send(problem.retry)
            assertNull(p.ui.saveProblem)
            assertFalse(p.ui.unsaved)
            assertEquals(ApprovalState.PAUSED, restart().state())
        }
    }

    @Test
    fun aFailedDeleteRemovesItNowAndARetryThatFailsAgainKeepsSayingSo() = runTest {
        val p = approvedProcess()
        files.broken = FaultyStoreFiles.Step.FSYNC
        p.send(AutomationIntent.Delete(rule.id))
        assertNull(p.state())
        assertNull(p.engine.rule(rule.id))
        assertEquals(rule.name, p.ui.saveProblem!!.ruleName)
        assertTrue(p.ui.saveProblem!!.inEffect)

        p.send(AutomationIntent.SaveAgain)
        assertTrue("still not saved", p.ui.saveProblem!!.inEffect)
        assertTrue(p.ui.unsaved)
        assertEquals(listOf(rule.id), onDisk().map { it.id })
        assertEquals(ApprovalState.APPROVED, restart().state())

        files.broken = null
        p.send(AutomationIntent.SaveAgain)
        assertFalse(p.ui.unsaved)
        assertEquals(emptyList<AutomationRule>(), onDisk())
        assertNull(restart().state())
    }

    @Test
    fun aFailedEditThatUnapprovesIsInEffectAndAFailedRenameIsNot() = runTest {
        val p = approvedProcess()
        files.broken = FaultyStoreFiles.Step.WRITE
        val renamed = p.engine.edit(rule.id, RuleEdit(name = "Better name"))
        assertFalse((renamed as RuleChange.NotSaved).inEffect)
        assertEquals(rule.name, p.engine.rule(rule.id)!!.name)

        val stricter = p.engine.edit(rule.id, RuleEdit(limits = Limits(cooldownMs = 5_000)))
        assertTrue((stricter as RuleChange.NotSaved).inEffect)
        p.ui = p.model.snapshot(p.ui)
        assertEquals("the edited rule waits for approval", ApprovalState.UNAPPROVED, p.state())
        assertTrue(p.ui.unsaved)
        assertTrue(onDisk().single().isApproved)
        assertEquals(ApprovalState.APPROVED, restart().state())
        assertNoTemporaryFile()
    }

    @Test
    fun anUnreadableFileIsKeptAsideUnderANewNameEachTimeNeverReplaced() {
        Files.createDirectories(path.parent)
        Files.write(path, "{ first".toByteArray())
        val first = RuleFile(path).load()
        assertTrue(first.rules.isEmpty())
        assertTrue(first.problem!!.keptAside)
        Files.write(path, "{ second".toByteArray())
        RuleFile(path).load()
        assertEquals("{ first", String(Files.readAllBytes(path.resolveSibling("rules.json.unreadable"))))
        assertEquals("{ second", String(Files.readAllBytes(path.resolveSibling("rules.json.unreadable-2"))))
        assertFalse(Files.exists(path))
    }

    @Test
    fun aFileThatCannotBeReadIsNeverWrittenOver() = runTest {
        Files.createDirectories(path.parent)
        val original = "{\"schemaVersion\":1,\"rules\":[]} but this process cannot read it"
        Files.write(path, original.toByteArray())
        files.broken = FaultyStoreFiles.Step.READ
        files.message = "open failed: EACCES (Permission denied)"
        val blocked = object : StoreFiles by files {
            override fun rename(from: Path, to: Path) = throw java.nio.file.AccessDeniedException(from.toString())
        }
        val p = Process(blocked)
        assertNotNull(p.ui.rulesFile)
        assertFalse(p.ui.rulesFile!!.keptAside)

        p.engine.propose(rule)
        p.ui = p.model.snapshot(p.ui)
        assertNull("the proposal was not saved, so it is not made", p.state())
        assertEquals(original, String(Files.readAllBytes(path)))
        val change = p.engine.propose(rule) as RuleChange.NotSaved
        assertEquals(StoreFailure.Kind.UNREADABLE, change.failure.kind)
    }

    @Test
    fun anExistingFileLoadsAndALeftoverTemporaryFileIsIgnored() {
        Files.createDirectories(path.parent)
        val fixture = checkNotNull(javaClass.getResourceAsStream("/automation/rules-v1.json")).use { it.readBytes() }
        Files.write(path, fixture)
        // A process killed after writing the temporary file and before the rename.
        Files.write(path.resolveSibling("rules.json.tmp"), "{\"schemaVersion\":1,\"rules\":[] half".toByteArray())

        val loaded = RuleFile(path).load()
        assertNull(loaded.problem)
        assertEquals(listOf("on-park", "fuel-low", "draft"), loaded.rules.map { it.id })
        assertTrue("approvals survive", loaded.rules[0].isApproved && loaded.rules[1].isApproved)
        assertTrue(loaded.rules[1].paused)
        assertFalse(loaded.rules[2].isApproved)

        RuleFile(path).save(loaded.rules)
        assertNoTemporaryFile()
        assertEquals(loaded.rules, RuleFile(path).load().rules)
    }
}
