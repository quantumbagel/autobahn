// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChangedLayoutTest {
    private val doc = rowDoc(tile("clock"), tile("trip")).copy(activeScreen = "Weekend")
    private val weekend = NamedScreen("Weekend", doc.layout)
    private val work = NamedScreen("Work", rowDoc(tile("media")).layout)

    @Test
    fun aLayoutIsChangedOnceAWindowOrASizeIsNotAsSaved() {
        assertNull(doc.changedFrom(listOf(work, weekend)))
        val content = doc.copy(layout = doc.layout.withContent(id("a"), tile("media")))
        assertEquals(weekend, content.changedFrom(listOf(work, weekend)))
        val size = doc.copy(layout = doc.layout.copy(wide = row(leaf("a", 2.0), leaf("b"))))
        assertEquals(weekend, size.changedFrom(listOf(work, weekend)))
        val portrait = doc.copy(layout = doc.layout.copy(portrait = doc.layout.wide))
        assertEquals("another display's arrangement counts", weekend, portrait.changedFrom(listOf(weekend)))
    }

    @Test
    fun namesCompareAsEverywhereElse() {
        val changed = doc.copy(layout = work.layout, activeScreen = "WEEKEND")
        assertEquals(weekend, changed.changedFrom(listOf(weekend)))
    }

    @Test
    fun minimizingAndTheRailAndTheLookAreNotChanges() {
        assertNull(doc.copy(layout = doc.layout.copy(minimized = id("a"))).changedFrom(listOf(weekend)))
        assertNull(doc.copy(fullscreen = id("a")).changedFrom(listOf(weekend)))
        assertNull(doc.copy(theme = ThemeRef(ThemeMode.NIGHT), rail = RailConfig(DockPosition.END)).changedFrom(listOf(weekend)))
    }

    @Test
    fun aLayoutThatWasNeverSavedOrWhoseCopyIsGoneHasNothingToDifferFrom() {
        val other = doc.copy(layout = work.layout)
        assertNull(other.copy(activeScreen = null).changedFrom(listOf(weekend)))
        assertNull(other.changedFrom(listOf(work)))
    }
}
