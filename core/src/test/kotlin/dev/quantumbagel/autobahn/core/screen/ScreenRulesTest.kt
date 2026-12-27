// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRulesTest {
    private fun codes(d: ScreenDocument) = ScreenRules.check(d).map { it.code }

    @Test
    fun aWellFormedDocumentHasNoProblems() {
        assertEquals(emptyList<ProblemCode>(), codes(rowDoc(tile("clock"), app("org.example.music"))))
        assertEquals(emptyList<ProblemCode>(), codes(DefaultScreens.standard()))
    }

    @Test
    fun ninePanesAreTooManyOnAnyDisplay() {
        fun of(count: Int) = rowDoc(*Array(count) { tile("clock") })
        assertFalse(codes(of(8)).contains(ProblemCode.TOO_MANY_PANES))
        assertTrue(codes(of(9)).contains(ProblemCode.TOO_MANY_PANES))
    }

    @Test
    fun fourSplitLevelsAreTooDeep() {
        val panes = listOf("a", "b", "c", "d").map { pane(it, tile("clock")) }
        val deep = row(leaf("a"), column(leaf("b"), row(leaf("c"), column(leaf("d"), leaf("d2")))))
        val d = doc(panes + pane("d2", tile("trip")), deep)
        assertTrue(codes(d).contains(ProblemCode.TOO_DEEP))
        val threeDeep = doc(panes, row(leaf("a"), column(leaf("b"), row(leaf("c"), leaf("d")))))
        assertEquals(emptyList<ProblemCode>(), codes(threeDeep))
    }

    @Test
    fun everyArrangementPlacesEveryPaneExactlyOnce() {
        val panes = listOf(pane("a", tile("clock")), pane("b", tile("trip")))
        assertTrue(codes(doc(panes, leaf("a"))).contains(ProblemCode.STRUCTURE))
        assertTrue(codes(doc(panes, row(leaf("a"), leaf("a"), leaf("b")))).contains(ProblemCode.STRUCTURE))
        assertTrue(
            codes(doc(panes, row(leaf("a"), leaf("b")), compact = row(leaf("a"), leaf("zz")))).contains(
                ProblemCode.STRUCTURE
            )
        )
    }

    @Test
    fun aMinimizedWindowIsInTheLayoutAndLeavesAnotherToShow() {
        fun minimizing(d: ScreenDocument, pane: String) = d.copy(layout = d.layout.copy(minimized = id(pane)))
        val two = rowDoc(tile("clock"), tile("trip"))
        assertEquals(emptyList<ProblemCode>(), codes(minimizing(two, "b")))
        assertEquals(listOf(ProblemCode.STRUCTURE), codes(minimizing(two, "zz")))
        assertEquals(listOf(ProblemCode.STRUCTURE), codes(minimizing(rowDoc(tile("clock")), "a")))
        assertEquals(listOf(ProblemCode.STRUCTURE), codes(minimizing(two, "b").copy(fullscreen = id("b"))))
        assertEquals(emptyList<ProblemCode>(), codes(minimizing(two, "b").copy(fullscreen = id("a"))))
    }

    @Test
    fun anAppMayBeInOnlyOnePaneButAnyTileMayRepeat() {
        val apps = rowDoc(app("org.example.music"), app("org.example.music", HostingMode.SHORTCUT))
        val problems = ScreenRules.check(apps)
        assertEquals(listOf(ProblemCode.DUPLICATE_APP), problems.map { it.code })
        assertEquals(id("b"), problems.single().pane)
        assertEquals(emptyList<ProblemCode>(), codes(rowDoc(tile("counter"), tile("counter"))))
    }

    @Test
    fun weightsMustBePositiveAndSplitsNeedTwoParts() {
        val panes = listOf(pane("a", tile("clock")), pane("b", tile("trip")))
        assertTrue(codes(doc(panes, row(leaf("a", 0.0), leaf("b")))).contains(ProblemCode.STRUCTURE))
        assertTrue(codes(doc(panes.take(1), row(leaf("a")))).contains(ProblemCode.STRUCTURE))
    }

    @Test
    fun themeAndRailValuesAreChecked() {
        val base = rowDoc(tile("clock"))
        assertTrue(codes(base.copy(theme = ThemeRef(accent = "blue"))).contains(ProblemCode.VALUE))
        assertTrue(codes(base.copy(theme = ThemeRef(textScale = 3.0))).contains(ProblemCode.VALUE))
        assertTrue(codes(base.copy(theme = ThemeRef(wallpaper = "../etc/passwd"))).contains(ProblemCode.VALUE))
        val nine = (1..9).map { Shortcut("org.example.app$it") }
        assertTrue(codes(base.copy(rail = RailConfig(shortcuts = nine))).contains(ProblemCode.RAIL_CROWDED))
    }
}
