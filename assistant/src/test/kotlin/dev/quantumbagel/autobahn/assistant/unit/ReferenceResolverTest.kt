// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.FakeAppCatalog
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Resolution
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.SizeStep
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceResolverTest {
    private fun result(id: String, n: Int, verified: Boolean = true) = ToolResult(
        id, "places_search", ResultStatus.OK, "", 0, verified,
        items = (1..n).map {
            ResultItem(
                "item-$it",
                "place",
                mapOf("name" to JsonPrimitive("Place $it")),
                placeAs = PaneContent.Tile("places", mapOf("place_id" to "item-$it"))
            )
        },
        selectable = true,
    )

    private fun item(r: Resolution): String = ((r as Resolution.Ok).value as Resolved.Item).item.id
    private fun pane(r: Resolution): String = ((r as Resolution.Ok).value as Resolved.Pane).pane.value

    @Test
    fun ordinalsAndSelectionWordsResolveInTheActiveSet() = runTest {
        val sel = SelectionContext()
        val rr = rig()
        val res = ReferenceResolver(sel, rr.dashboard, rr.apps, rr.tiles)
        sel.record(result("r1", 3))
        assertEquals("item-2", item(res.resolve(RefKind.ITEM, "the second one")))
        assertEquals("item-2", item(res.resolve(RefKind.ITEM, "2nd")))
        assertEquals("item-2", item(res.resolve(RefKind.ITEM, "#2")))
        assertEquals("item-3", item(res.resolve(RefKind.ITEM, "the last one")))
        assertTrue(res.resolve(RefKind.ITEM, "the fifth one") is Resolution.NeedsClarification)
        assertTrue(
            "three results: no single other one",
            res.resolve(RefKind.ITEM, "the other one") is Resolution.NeedsClarification
        )
        assertTrue("nothing selected yet", res.resolve(RefKind.ITEM, "that one") is Resolution.NeedsClarification)

        sel.record(result("r2", 2))
        sel.select(Selection.Item("r2", "item-1"), SelectedBy.VOICE)
        assertEquals("item-1", item(res.resolve(RefKind.ITEM, "it")))
        assertEquals("item-2", item(res.resolve(RefKind.ITEM, "the other one")))
    }

    @Test
    fun unverifiedResultsNeverBecomeTheSelectionByVoiceButATapCanChoose() = runTest {
        val sel = SelectionContext()
        val rr = rig()
        val res = ReferenceResolver(sel, rr.dashboard, rr.apps, rr.tiles)
        sel.record(result("u1", 2, verified = false))
        assertEquals(null, sel.activeSet)
        assertTrue(res.resolve(RefKind.ITEM, "the first one") is Resolution.Invalid)
        assertTrue(sel.select(Selection.Item("u1", "item-1"), SelectedBy.VOICE) is SelectOutcome.Refused)
        assertTrue(sel.select(Selection.Item("u1", "item-1"), SelectedBy.TAP) is SelectOutcome.Selected)
    }

    @Test
    fun theOtherSideIsTheSiblingInATwoPaneSplit() = runTest {
        val r = rig(screen = listOf("tile:clock", "tile:trip"))
        val sel = SelectionContext()
        val res = ReferenceResolver(sel, r.dashboard, r.apps, r.tiles)
        assertEquals("p2", pane(res.resolve(RefKind.PANE, "the other side", anchor = PaneId("p1"))))
        sel.select(Selection.Pane(PaneId("p2")), SelectedBy.TAP)
        assertEquals("p1", pane(res.resolve(RefKind.PANE, "the other side")))
        assertEquals("p1", pane(res.resolve(RefKind.PANE, "left")))
        assertEquals("p2", pane(res.resolve(RefKind.PANE, "my trip")))
        assertEquals("p1", pane(res.resolve(RefKind.PANE, "tile:clock")))

        // Three panes: clock on the left, trip over media on the right. The other side of trip is ambiguous.
        val nested = LayoutNode.Split(
            Axis.ROW,
            listOf(
                LayoutNode.Leaf(PaneId("p1")),
                LayoutNode.Split(Axis.COLUMN, listOf(LayoutNode.Leaf(PaneId("p2")), LayoutNode.Leaf(PaneId("p3"))))
            )
        )
        val doc = Screens.row(listOf("tile:clock", "tile:trip", "tile:media"))
        r.park()
        r.editor.submit(
            EditRequest(
                "n",
                EditSource.TOUCH,
                r.editor.live.revision,
                EditOp.ReplaceScreen(doc.layout.copy(wide = nested))
            )
        )
        assertEquals("p3", pane(res.resolve(RefKind.PANE, "the other side", anchor = PaneId("p2"))))
        assertTrue(res.resolve(RefKind.PANE, "the other side", anchor = PaneId("p1")) is Resolution.NeedsClarification)
    }

    @Test
    fun aPaneThatIsGoneIsStaleAndAsks() = runTest {
        val r = rig(screen = listOf("tile:clock", "tile:trip"))
        val sel = SelectionContext()
        val res = ReferenceResolver(sel, r.dashboard, r.apps, r.tiles)
        val gone = res.resolve(RefKind.PANE, "p7") as Resolution.NeedsClarification
        assertTrue(gone.stale)
        assertEquals(listOf("p1", "p2"), gone.candidates.map { it.ref })
        sel.select(Selection.Pane(PaneId("p2")), SelectedBy.TAP)
        r.park()
        r.editor.submit(EditRequest("c", EditSource.TOUCH, r.editor.live.revision, EditOp.ClosePane(PaneId("p2"))))
        assertTrue((res.resolve(RefKind.PANE, "that one") as Resolution.NeedsClarification).stale)
    }

    @Test
    fun contentAppsAndSizeSteps() = runTest {
        val r = rig(screen = listOf("tile:clock", "app:com.example.tunes"))
        val res = ReferenceResolver(SelectionContext(), r.dashboard, r.apps, r.tiles)
        val clock = (res.resolve(RefKind.CONTENT, "clock") as Resolution.Ok).value as Resolved.Content
        assertEquals(PaneId("p1"), clock.existingPane)
        val trip = (res.resolve(RefKind.CONTENT, "tile:trip") as Resolution.Ok).value as Resolved.Content
        assertEquals(PaneContent.Tile("trip"), trip.content)
        assertTrue(res.resolve(RefKind.CONTENT, "app:com.example.nothere") is Resolution.Invalid)
        assertEquals(
            "com.example.waymark",
            ((res.resolve(RefKind.APP, "Waymark Maps") as Resolution.Ok).value as Resolved.App).packageName
        )
        assertEquals(
            "com.example.tunes",
            ((res.resolve(RefKind.APP, "right") as Resolution.Ok).value as Resolved.App).packageName
        )
        assertEquals(
            SizeStep.SMALLER,
            ((res.resolve(RefKind.SIZE_STEP, "a bit smaller") as Resolution.Ok).value as Resolved.Step).step
        )
        assertEquals(
            SizeStep.BIGGER,
            ((res.resolve(RefKind.SIZE_STEP, "bigger") as Resolution.Ok).value as Resolved.Step).step
        )
        assertTrue(res.resolve(RefKind.SIZE_STEP, "purple") is Resolution.Invalid)
    }

    @Test
    fun aSpokenAppWindowNameCanOmitAParenthesizedQualifierButNotPickBetweenTwo() = runTest {
        val names = listOf("Notes (Beta)", "Notes (Work)", "Notes")
        val apps = FakeAppCatalog(names.mapIndexed { i, name ->
            InstalledApp("com.example.n$i", name, setOf(HostingMode.EMBEDDED), false, null)
        })
        val r = rig()
        r.park()
        val resolver = ReferenceResolver(SelectionContext(), r.dashboard, apps, r.tiles)
        fun show(vararg indexes: Int) {
            val layout = Screens.row(indexes.map { "app:com.example.n$it" }, apps).layout
            r.editor.submit(EditRequest("show${indexes.joinToString()}", EditSource.TOUCH, r.editor.live.revision, EditOp.ReplaceScreen(layout)))
        }
        show(0)
        assertEquals("p1", pane(resolver.resolve(RefKind.PANE, "the notes")))
        assertTrue(resolver.resolve(RefKind.PANE, "note") is Resolution.NeedsClarification)
        show(0, 1)
        assertTrue(resolver.resolve(RefKind.PANE, "Notes") is Resolution.NeedsClarification)
        assertEquals("p2", pane(resolver.resolve(RefKind.PANE, "Notes (Work)")))
        show(0, 2)
        assertEquals("p2", pane(resolver.resolve(RefKind.PANE, "Notes")))
    }

    /** What is said loses its punctuation before it is compared, so the names it is compared with must too. */
    @Test
    fun aNameWithPunctuationAccentsOrOtherLettersIsFoundAsItIsWritten() = runTest {
        val names = listOf("Notes (Beta)", "AT&T Music+", "Música", "Яндекс Музыка", "The Weather Channel")
        val apps = FakeAppCatalog(
            names.mapIndexed { i, name -> InstalledApp("com.example.n$i", name, setOf(HostingMode.EMBEDDED), false, null) },
        )
        for ((i, name) in names.withIndex()) {
            val doc = Screens.row(listOf("tile:clock", "app:com.example.n$i"), apps)
            val r = rig()
            r.park()
            r.editor.submit(EditRequest("n$i", EditSource.TOUCH, r.editor.live.revision, EditOp.ReplaceScreen(doc.layout)))
            val res = ReferenceResolver(SelectionContext(), r.dashboard, apps, r.tiles)
            assertEquals(name, "p2", pane(res.resolve(RefKind.PANE, name)))
            val app = (res.resolve(RefKind.APP, name) as Resolution.Ok).value as Resolved.App
            assertEquals("com.example.n$i", app.packageName)
            val content = (res.resolve(RefKind.CONTENT, name) as Resolution.Ok).value as Resolved.Content
            assertEquals(PaneId("p2"), content.existingPane)
        }
        val res = ReferenceResolver(SelectionContext(), null, apps, null)
        assertEquals("com.example.n2", ((res.resolve(RefKind.APP, "musica") as Resolution.Ok).value as Resolved.App).packageName)
    }
}
