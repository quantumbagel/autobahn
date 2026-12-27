// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.FakeClock

import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Rules every [ScreenStore] keeps; run against each implementation. */
abstract class ScreenStoreContractTest {
    protected val clock = FakeClock()
    protected val start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))

    protected abstract fun newStore(): ScreenStore

    protected fun entry(revision: Long, accent: String = "#000001", requestId: String? = "req-$revision") =
        HistoryEntry(
            start.copy(revision = revision, theme = ThemeRef(accent = accent)),
            Origin.EDIT,
            "TOUCH",
            requestId,
            revision - 1,
            1,
            clock.nowMillis(),
        )

    private val weekend = NamedScreen("Weekend", ScreenLayout.single(pane("a", tile("trip"))))

    @Test
    fun aNewStoreHoldsTheInitialScreenWithNothingToUndo() {
        val state = newStore().read()
        assertEquals(start, state.head.document)
        assertEquals(Origin.DEFAULT, state.head.origin)
        assertFalse(state.undoAvailable)
        assertTrue(state.named.isEmpty())
    }

    @Test
    fun aCommitAppliesOnlyOnTopOfTheExpectedHead() {
        val store = newStore()
        assertTrue(store.commit(StoreTransaction(1, entry(2))) is CommitResult.Committed)
        assertEquals(CommitResult.Conflict(2), store.commit(StoreTransaction(1, entry(3))))
        assertEquals(2L, store.read().head.revision)
        assertTrue(store.read().undoAvailable)
    }

    @Test
    fun revisionsOnlyGrow() {
        val store = newStore()
        assertTrue(store.commit(StoreTransaction(1, entry(1))) is CommitResult.Failed)
        assertEquals(1L, store.read().head.revision)
    }

    @Test
    fun namedScreensAreSavedWithTheirRevisionAndReplacedByName() {
        val store = newStore()
        store.commit(StoreTransaction(1, entry(2), weekend))
        store.commit(
            StoreTransaction(
                2,
                entry(3),
                weekend.copy(name = "WEEKEND", layout = ScreenLayout.single(pane("a", tile("clock"))))
            )
        )
        val named = store.read().named.single()
        assertEquals("WEEKEND", named.name)
        assertEquals(ScreenLayout.single(pane("a", tile("clock"))), store.read().named("weekend")!!.layout)
    }

    @Test
    fun aNamedScreenIsRenamedInPlaceAndDeletedInOneTransaction() {
        val store = newStore()
        store.commit(StoreTransaction(1, entry(2), weekend))
        store.commit(StoreTransaction(2, entry(3), weekend.copy(name = "Work")))

        assertTrue(
            store.commit(
                StoreTransaction(
                    3,
                    entry(4),
                    renamed = NamedRename("weekend", "Trip")
                )
            ) is CommitResult.Committed
        )
        assertEquals(listOf("Trip", "Work"), store.read().named.map { it.name })
        assertEquals(weekend.layout, store.read().named("TRIP")!!.layout)

        assertTrue(store.commit(StoreTransaction(4, entry(5), deleted = "work")) is CommitResult.Committed)
        assertEquals(listOf("Trip"), store.read().named.map { it.name })
        assertEquals(5L, store.read().head.revision)
    }

    @Test
    fun aBadRenameOrDeleteWritesNothing() {
        val store = newStore()
        store.commit(StoreTransaction(1, entry(2), weekend))
        store.commit(StoreTransaction(2, entry(3), weekend.copy(name = "Work")))
        val failing = listOf(
            StoreTransaction(3, entry(4), renamed = NamedRename("Nope", "X")),
            StoreTransaction(3, entry(4), renamed = NamedRename("Weekend", "WORK")),
            StoreTransaction(3, entry(4), renamed = NamedRename("Weekend", " ")),
            StoreTransaction(3, entry(4), deleted = "Nope"),
        )
        failing.forEach { assertTrue("$it", store.commit(it) is CommitResult.Failed) }
        assertEquals(3L, store.read().head.revision)
        assertEquals(listOf("Weekend", "Work"), store.read().named.map { it.name })
    }

    @Test
    fun aNamedScreenBeyondTheLimitWritesNothing() {
        val store = newStore()
        for (i in 1..ScreenLimits.MAX_NAMED_SCREENS) store.commit(
            StoreTransaction(
                i.toLong(),
                entry(i + 1L),
                weekend.copy(name = "Screen $i")
            )
        )
        val head = store.read().head.revision
        assertTrue(
            store.commit(
                StoreTransaction(
                    head,
                    entry(head + 1),
                    weekend.copy(name = "One more")
                )
            ) is CommitResult.Failed
        )
        assertEquals(head, store.read().head.revision)
    }

    @Test
    fun historyKeepsTheLastFiftyRevisions() {
        val store = newStore()
        for (r in 2L..60L) store.commit(StoreTransaction(r - 1, entry(r)))
        val history = store.read().history
        assertEquals(StoreRules.HISTORY_LIMIT, history.size)
        assertEquals(11L, history.first().revision)
        assertNull(store.read().entry(10))
    }
}

class InMemoryScreenStoreTest : ScreenStoreContractTest() {
    override fun newStore(): ScreenStore = InMemoryScreenStore(start, clock)
}

class FileScreenStoreContractTest : ScreenStoreContractTest() {
    @get:Rule
    val folder = TemporaryFolder()

    override fun newStore(): ScreenStore =
        FileScreenStore.open(folder.root.toPath().resolve("screens"), clock) { start }
}
