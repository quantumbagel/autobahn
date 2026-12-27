// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.SelectionContext
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.SizeClass
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * `DashboardHost.view()` describes the arrangement the display's **shape** shows, not the one its size class implies: a
 * portrait phone and the 800 dp compact car are both COMPACT, but only the phone shows the portrait arrangement.
 */
class ShapeAwareViewTest {
    private val a = PaneId("a")
    private val b = PaneId("b")
    private val c = PaneId("c")

    /** Wide: a | b | c in a row. Portrait: c over (b | a), with its own weights. No compact arrangement. */
    private fun document(): ScreenDocument {
        val panes = listOf(
            Pane(a, PaneContent.Tile("clock")),
            Pane(b, PaneContent.Tile("trip")),
            Pane(c, PaneContent.Tile("media")),
        )
        val wide = LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(a), LayoutNode.Leaf(b), LayoutNode.Leaf(c)))
        val portrait = LayoutNode.Split(
            Axis.COLUMN,
            listOf(
                LayoutNode.Leaf(c, 2.0),
                LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(b), LayoutNode.Leaf(a)), 1.0),
            ),
        )
        return ScreenDocument(revision = 1, layout = ScreenLayout(panes, wide, compact = null, portrait = portrait))
    }

    @Test
    fun aPortraitPhoneIsDescribedByItsPortraitArrangement() = runTest {
        val r = rig(initial = { document() })
        val doc = r.editor.live
        r.profile = DisplayProfiles.PORTRAIT_PHONE
        val v = r.dashboard.view()

        assertEquals(DisplayShape.PORTRAIT, v.shape)
        assertEquals(
            "compact by width, which is exactly why width cannot pick the arrangement",
            SizeClass.COMPACT,
            v.sizeClass
        )
        assertEquals(doc.layout.portrait, v.arrangement)
        assertNotEquals(doc.layout.wide, v.arrangement)
        assertEquals("c is the first child of the portrait column", listOf(0), v.pane(c)!!.path)
        assertEquals(listOf(1, 1), v.pane(a)!!.path)
        assertEquals(listOf(1, 0), v.pane(b)!!.path)
        assertEquals(2.0, v.pane(c)!!.weight, 0.0)
        assertEquals("c is above the other two", true, v.pane(c)!!.boundsDp.y < v.pane(a)!!.boundsDp.y)
        assertEquals("b is left of a in the lower row", true, v.pane(b)!!.boundsDp.x < v.pane(a)!!.boundsDp.x)
        assertEquals(b, v.oppositeOf(a))
        assertEquals(null, v.oppositeOf(c))
    }

    @Test
    fun theWideCarAndTheCompactCarKeepTheirOwnArrangements() = runTest {
        val r = rig(initial = { document() })
        val doc = r.editor.live

        r.profile = DisplayProfiles.WIDE_CAR
        val wide = r.dashboard.view()
        assertEquals(DisplayShape.WIDE, wide.shape)
        assertEquals(doc.layout.wide, wide.arrangement)
        assertEquals(listOf(0), wide.pane(a)!!.path)
        assertEquals(listOf(2), wide.pane(c)!!.path)

        // No compact arrangement: the compact landscape car shows the wide one, not the portrait one.
        r.profile = DisplayProfiles.COMPACT
        val compact = r.dashboard.view()
        assertEquals(DisplayShape.COMPACT_LANDSCAPE, compact.shape)
        assertEquals(SizeClass.COMPACT, compact.sizeClass)
        assertEquals(doc.layout.wide, compact.arrangement)
    }

    @Test
    fun aPortraitPhoneWithoutAPortraitArrangementFallsBackLikeTheRenderer() = runTest {
        val r = rig(initial = { document().let { it.copy(layout = it.layout.copy(portrait = null)) } })
        r.profile = DisplayProfiles.PORTRAIT_PHONE
        assertEquals(r.editor.live.layout.wide, r.dashboard.view().arrangement)
    }

    @Test
    fun theModelIsToldTheShapeAndTheLayoutToolsActOnTheArrangementItSees() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("layout_describe")),
                step(call("layout_resize", "pane" to "c", "direction" to "smaller")),
                say("Done.")
            ),
        )
        val r = rig(initial = { document() }, provider = provider)
        r.profile = DisplayProfiles.PORTRAIT_PHONE
        r.park()
        val wideBefore = r.editor.live.layout.wide

        val context = Disclosure.context(r.dashboard.view(), SelectionContext(), r.memory.view(), r.permissions)
        assertEquals(JsonPrimitive("portrait"), (context["screen"] as JsonObject)["shape"])
        assertEquals(JsonPrimitive("compact"), (context["screen"] as JsonObject)["size_class"])

        val turn = r.session.submit(UserInput.Speech("Make the media pane smaller."))
        assertEquals(TurnStatus.COMPLETED, turn.status)
        assertEquals(JsonPrimitive("portrait"), turn.exec("layout_describe").result.facts["shape"])
        val resize = turn.exec("layout_resize").result
        assertEquals(resize.message, ResultStatus.OK, resize.status)

        val portrait = r.editor.live.layout.portrait as LayoutNode.Split
        assertEquals("the portrait column's weights changed", listOf(1.6, 1.0), portrait.children.map { it.weight })
        assertEquals("the wide arrangement is untouched", wideBefore, r.editor.live.layout.wide)
    }
}
