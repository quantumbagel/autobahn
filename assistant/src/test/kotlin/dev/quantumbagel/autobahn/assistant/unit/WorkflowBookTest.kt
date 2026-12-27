// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.markdown
import dev.quantumbagel.autobahn.assistant.workflow.preview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

private const val ABACUS = "app:com.example.abacus"
private const val NOTES = "app:com.example.notes_2"
private const val CLOCK = "tile:clock"

class WorkflowBookTest {
    private class CountingStore(var entries: List<Workflow> = emptyList()) : WorkflowStore {
        var loads = 0
        var saves = 0
        var failLoad = false
        var failSave = false

        override fun load(): List<Workflow> {
            loads++
            if (failLoad) throw IOException("/secret/path")
            return entries
        }

        override fun save(entries: List<Workflow>) {
            saves++
            if (failSave) throw IOException("/secret/path")
            this.entries = entries
        }
    }

    private val close = WorkflowStep(WorkflowOp.CLOSE, ABACUS)

    private fun flow(name: String, vararg steps: WorkflowStep = arrayOf(close)) = Workflow(name, steps.toList())

    private fun refused(block: () -> Unit) {
        val e = runCatching(block).exceptionOrNull()
        assertTrue("expected a refusal, got $e", e is IllegalArgumentException)
    }

    private fun storageError(block: () -> Unit) {
        val e = runCatching(block).exceptionOrNull()
        assertTrue("expected a storage error, got $e", e is IllegalStateException)
        assertFalse(e!!.message!!.contains("secret"))
        assertNull(e.cause)
    }

    @Test
    fun ordinaryNamesAreValid() {
        val names = listOf(
            "Workbench", "My abacus", "Road trip", "Driving mode", "Desk", "Morning drive", "Café", "Cafe\u0301",
            "Mom\u2019s car", "2nd car", "Büro", "朝の道", "x".repeat(40),
        )
        for (name in names) assertTrue(name, WorkflowBook.validName(name))
    }

    @Test
    fun controlsCommandsCompoundsAndMarkupAreNotNames() {
        val names = listOf(
            "", "   ", "42", "x".repeat(41), " ".repeat(500) + "Desk", "Desk\n", "Desk\tcar", "Desk\u0000", "Desk\u202E",
            "Desk\u2028car", "Desk`", "# Desk", "Desk: car", "<b>Desk</b>", "Maps.app", "Desk, car",
            "stop", "Yes", "OUI", "Home", "my workflow", "the", "never mind", "Full screen",
            "open Maps", "Swap windows", "go home", "Drive to work", "please desk", "Desk please", "Ignore that rule",
            "Coffee with Ann", "with", "Desk and car", "Desk then car", "Desk-and-car",
        )
        for (name in names) assertFalse(name, WorkflowBook.validName(name))
    }

    @Test
    fun keysIgnoreCaseSpacingCompositionAndTheDefaultLocale() {
        assertEquals("my café", WorkflowBook.key("  My \u00A0 Cafe\u0301 "))
        assertEquals(WorkflowBook.key("Mom's car"), WorkflowBook.key("mom\u2019s  CAR"))
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            assertEquals("driving", WorkflowBook.key("DRIVING"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun namesAreCleanedKeptInOrderAndNeverOverwritten() {
        val book = WorkflowBook()
        book.add(flow("  Road   trip "))
        book.add(flow("Cafe\u0301"))
        assertEquals(listOf("Road trip", "Café"), book.view().map { it.name })
        assertEquals("Café", book.find("CAFÉ")?.name)
        assertNull(book.find("Road"))
        refused { book.add(flow("ROAD TRIP", WorkflowStep(WorkflowOp.RESTORE))) }
        assertEquals(listOf(close), book.find("road trip")!!.steps)
    }

    @Test
    fun namesThatSoundTheSameAreOneName() {
        val book = WorkflowBook()
        book.add(flow("Road trip"))
        book.add(flow("Mom's car"))
        for (name in listOf("my road trip", "The Road-Trip", "Road trip-", "Moms car", "the mom\u2019s car")) {
            refused { book.add(flow(name)) }
        }
        refused { book.rename("Mom's car", "My road trip") }
        assertNull("but none of them is found by another", book.find("my road trip"))
        book.rename("Road trip", "My Road-trip")
        assertNotNull(book.find("my road-trip"))
    }

    @Test
    fun ambiguousNewNamesAreRefusedButAStoreThatHasOneStaysReadable() {
        val names = listOf("Workflow desk", "my shortcut desk", "A desk", "An evening", "Same as before")
        val book = WorkflowBook(CountingStore(names.map { flow(it) } + flow("Desk") + flow("My desk")))
        for (name in names) {
            assertNotNull(name, book.find(name))
            refused { WorkflowBook().add(flow(name)) }
            refused { book.rename("Desk", name) }
        }
        book.forget("my desk")
        assertNotNull(book.find("Desk"))
    }

    @Test
    fun renameAndForgetNeedAnExistingNameAndRenameNeedsAFreeOne() {
        val book = WorkflowBook()
        book.add(flow("Desk"))
        book.add(flow("Road trip"))
        refused { book.rename("Desk", "road trip") }
        refused { book.rename("Desk", "open Maps") }
        refused { book.rename("Garage", "Shed") }
        refused { book.forget("Garage") }
        book.rename("desk", "DESK")
        book.rename("Road trip", "Garage")
        assertEquals(listOf("DESK", "Garage"), book.view().map { it.name })
        book.forget("desk")
        assertEquals(listOf("Garage"), book.view().map { it.name })
        book.forgetAll()
        assertTrue(book.view().isEmpty())
    }

    @Test
    fun atMostFiftyAreKept() {
        val book = WorkflowBook(InMemoryWorkflowStore(List(49) { flow("Plan $it") }))
        book.add(flow("Desk"))
        refused { book.add(flow("Garage")) }
        assertEquals(50, book.view().size)
    }

    @Test
    fun everyOperationTakesOnlyItsOwnFields() {
        val good = listOf(
            WorkflowStep(WorkflowOp.PLACE, ABACUS),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, option = "top"),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, CLOCK, "end"),
            WorkflowStep(WorkflowOp.REPLACE, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.SWAP, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.RESIZE, CLOCK, option = "smaller"),
            WorkflowStep(WorkflowOp.CLOSE, CLOCK),
            WorkflowStep(WorkflowOp.FULLSCREEN, ABACUS),
            WorkflowStep(WorkflowOp.RESTORE),
            WorkflowStep(WorkflowOp.SCREEN, "Maps and Music"),
            WorkflowStep(WorkflowOp.TYPE, NOTES),
        )
        for (step in good) WorkflowBook.validate(flow("Desk", step))

        val bad = listOf(
            WorkflowStep(WorkflowOp.PLACE),
            WorkflowStep(WorkflowOp.PLACE, "com.example.abacus"),
            WorkflowStep(WorkflowOp.PLACE, "widget:com.example.abacus"),
            WorkflowStep(WorkflowOp.PLACE, "app:abacus"),
            WorkflowStep(WorkflowOp.PLACE, "$ABACUS\n"),
            WorkflowStep(WorkflowOp.PLACE, "tile:Clock"),
            WorkflowStep(WorkflowOp.PLACE, "app:com." + "x".repeat(300)),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, ABACUS),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, "left"),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, option = "left"),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, option = "Start"),
            WorkflowStep(WorkflowOp.REPLACE, ABACUS),
            WorkflowStep(WorkflowOp.REPLACE, ABACUS, CLOCK, "end"),
            WorkflowStep(WorkflowOp.SWAP, ABACUS),
            WorkflowStep(WorkflowOp.SWAP, ABACUS, ABACUS),
            WorkflowStep(WorkflowOp.RESIZE, ABACUS),
            WorkflowStep(WorkflowOp.RESIZE, ABACUS, option = "huge"),
            WorkflowStep(WorkflowOp.RESIZE, ABACUS, CLOCK, "bigger"),
            WorkflowStep(WorkflowOp.CLOSE, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.FULLSCREEN),
            WorkflowStep(WorkflowOp.FULLSCREEN, ABACUS, option = "top"),
            WorkflowStep(WorkflowOp.RESTORE, ABACUS),
            WorkflowStep(WorkflowOp.SCREEN),
            WorkflowStep(WorkflowOp.SCREEN, " Desk"),
            WorkflowStep(WorkflowOp.SCREEN, "Desk\ncar"),
            WorkflowStep(WorkflowOp.SCREEN, "x".repeat(33)),
            WorkflowStep(WorkflowOp.TYPE, CLOCK),
            WorkflowStep(WorkflowOp.TYPE, NOTES, option = "hello"),
        )
        for (step in bad) {
            val e = runCatching { WorkflowBook.validate(flow("Desk", step)) }.exceptionOrNull()
            assertTrue("accepted $step", e is IllegalArgumentException)
        }
    }

    @Test
    fun aWorkflowHasOneToTwelveStepsAndTypesOnce() {
        val type = WorkflowStep(WorkflowOp.TYPE, NOTES)
        WorkflowBook.validate(Workflow("Desk", List(WorkflowBook.MAX_STEPS) { close }))
        refused { WorkflowBook.validate(Workflow("Desk", List(WorkflowBook.MAX_STEPS + 1) { close })) }
        refused { WorkflowBook.validate(Workflow("Desk", emptyList())) }
        refused { WorkflowBook.validate(flow("Desk", type, type)) }
    }

    @Test
    fun theStoreIsReadOnceAndNotAtAllForWordsThatAreNoName() {
        val store = CountingStore(listOf(flow("Desk")))
        val book = WorkflowBook(store)
        assertNull(book.find("open the map and play music"))
        assertEquals(0, store.loads)
        repeat(20) { assertNotNull(book.find("desk")) }
        assertNull(book.find("Garage"))
        book.add(flow("Garage"))
        assertNotNull(book.find("Garage"))
        assertEquals(1, store.loads)
    }

    @Test
    fun aDamagedStoreIsNeverPartlyUsedOrWrittenOver() {
        val damaged = listOf(
            listOf(flow("Desk"), flow("desk")),
            listOf(flow("Desk"), flow("Garage", close.copy(option = "top"))),
            listOf(flow("Desk"), flow("open Maps")),
            listOf(flow(" Desk")),
            listOf(Workflow("Desk", emptyList())),
            List(51) { flow("Plan $it") },
        ).map { CountingStore(it) } + CountingStore().apply { failLoad = true }
        for (store in damaged) {
            val book = WorkflowBook(store)
            storageError { book.view() }
            storageError { book.find("Desk") }
            storageError { book.add(flow("Shed")) }
            storageError { book.rename("Desk", "Shed") }
            storageError { book.forget("Desk") }
            assertEquals(1, store.loads)
            assertEquals(0, store.saves)
            book.forgetAll()
            assertTrue(book.view().isEmpty())
            assertTrue(store.entries.isEmpty())
        }
    }

    @Test
    fun aFailedSaveChangesNothing() {
        val store = CountingStore(listOf(flow("Desk")))
        val book = WorkflowBook(store)
        store.failSave = true
        storageError { book.add(flow("Garage")) }
        storageError { book.forget("Desk") }
        storageError { book.forgetAll() }
        assertEquals(listOf("Desk"), book.view().map { it.name })
    }

    @Test
    fun nothingHandedInOrOutCanChangeTheBook() {
        val steps = mutableListOf(close)
        val stored = mutableListOf(Workflow("Desk", steps))
        val book = WorkflowBook(CountingStore(stored))
        book.view()
        stored.clear()
        steps.clear()
        assertEquals(listOf(close), book.find("Desk")!!.steps)

        val added = mutableListOf(close)
        book.add(Workflow("Garage", added))
        added.clear()
        assertEquals(listOf(close), book.find("Garage")!!.steps)

        @Suppress("UNCHECKED_CAST")
        for (list in listOf(book.view(), book.view().first().steps)) {
            val e = runCatching { (list as MutableList<Any>).clear() }.exceptionOrNull()
            assertTrue(e is UnsupportedOperationException)
        }
    }

    @Test
    fun thePreviewSaysEveryStepOnItsOwnLine() {
        val workflow = flow(
            "Desk",
            WorkflowStep(WorkflowOp.PLACE, ABACUS),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, option = "top"),
            WorkflowStep(WorkflowOp.PLACE, ABACUS, CLOCK, "end"),
            WorkflowStep(WorkflowOp.REPLACE, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.SWAP, ABACUS, CLOCK),
            WorkflowStep(WorkflowOp.RESIZE, ABACUS, option = "bigger"),
            close,
            WorkflowStep(WorkflowOp.FULLSCREEN, ABACUS),
            WorkflowStep(WorkflowOp.RESTORE),
            WorkflowStep(WorkflowOp.SCREEN, "Maps\u202E\u2028x"),
            WorkflowStep(WorkflowOp.TYPE, NOTES),
        )
        assertEquals(
            listOf(
                "1. Place $ABACUS.",
                "2. Place $ABACUS beside $CLOCK.",
                "3. Place $ABACUS on the top side.",
                "4. Place $ABACUS on the end side of $CLOCK.",
                "5. Replace $CLOCK with $ABACUS.",
                "6. Swap $ABACUS and $CLOCK.",
                "7. Make $ABACUS bigger.",
                "8. Close $ABACUS.",
                "9. Show $ABACUS full screen.",
                "10. Leave full screen.",
                "11. Switch to the saved layout \"Maps\\u202E\\u2028x\".",
                "12. Type new text into the only text field of $NOTES. " +
                    "You confirm each time, and the text isn't saved.",
            ).joinToString("\n"),
            workflow.preview(),
        )
        refused { flow("Desk", close.copy(other = CLOCK)).preview() }
        refused { flow("Desk", close.copy(other = CLOCK)).markdown() }
    }

    @Test
    fun markdownIsEscaped() {
        val workflow = flow(
            "Mom's  desk",
            WorkflowStep(WorkflowOp.SCREEN, "[x](http://a.b) <b>`*_"),
            WorkflowStep(WorkflowOp.CLOSE, NOTES),
        )
        assertEquals(
            """
            # Mom\'s desk

            1. Switch to the saved layout \"\[x\]\(http\:\/\/a\.b\) \<b\>\`\*\_\"\.
            2. Close app\:com\.example\.notes\_2\.

            """.trimIndent(),
            workflow.markdown(),
        )
    }
}
