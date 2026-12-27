// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** The probe in one composed pane, 480 x 480 dp. Needs the companion and :probe installed. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class C_ProbePaneTest {
    private val name = "C_ProbePane"
    private lateinit var scenario: androidx.test.core.app.ActivityScenario<PaneTestActivity>
    private lateinit var activity: PaneTestActivity
    private val view: () -> AppPaneView? = { activity.paneView(PANE) }

    @Before
    fun open() {
        Harness.awaitOn()
        scenario = Harness.launch()
        activity = Harness.activity(scenario)
        val side = Harness.dpToPx(480f)
        Harness.onMain {
            activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), Harness.rect(LEFT, 0, side, side))
        }
        Harness.awaitInteractive(view, "probe pane", 20_000)
        Harness.await("probe published its state on the pane's display") {
            Harness.probeState().getInt("displayId", -1) == Harness.onMain { view()!!.displayId }
        }
    }

    @After
    fun close() {
        Harness.onMain { activity.specs.clear() }
        Harness.await("pane closed", 5000) { Harness.counts().displays == 0 }
        scenario.close()
    }

    private fun count() = Harness.probeState().getInt("count")

    /** Taps display point (x, y) and checks the counter went up by exactly one and the probe saw that point. */
    private fun tapAndCheck(label: String, x: Float, y: Float) {
        val before = count()
        val v = view()!!
        val seen = Harness.onMain { v.gesturesSeen }
        Harness.tapDisplayPoint(v, x, y)
        try {
            Harness.await("$label: counter +1") { count() >= before + 1 }
        } catch (e: AssertionError) {
            val diag =
                Harness.onMain { "gestures seen ${v.gesturesSeen - seen}, forwarded ${v.gesturesForwarded}, declined ${v.gesturesDeclined}, pane ${v.paneState}" }
            throw AssertionError(
                "${e.message} ($diag; probe lastAction ${
                    Harness.probeState().getString("lastAction")
                })"
            )
        }
        SystemClock.sleep(400)
        val s = Harness.probeState()
        observe(
            name,
            "tap $label",
            "asked=(${x}, $y) probeRaw=(${s.getFloat("lastRawX")}, ${s.getFloat("lastRawY")}) count $before->${
                s.getInt("count")
            }"
        )
        assertEquals("$label: exactly one increment", before + 1, s.getInt("count"))
        Harness.assertNear("$label x", x, s.getFloat("lastRawX"), 1.5f)
        Harness.assertNear("$label y", y, s.getFloat("lastRawY"), 1.5f)
    }

    @Test
    fun t1_tapCountsOnceAtTheRightPointAndCornersMap() {
        val s = Harness.probeState()
        val cx = s.getInt("tapCenterX").toFloat()
        val cy = s.getInt("tapCenterY").toFloat()
        tapAndCheck("center", cx, cy)
        val after = Harness.probeState()
        // The tap region's origin on the display, from where the probe saw the tap in its own and in display coordinates.
        val left = after.getFloat("lastRawX") - after.getFloat("lastX")
        val top = after.getFloat("lastRawY") - after.getFloat("lastY")
        val right = left + 2 * (cx - left)
        val bottom = top + 2 * (cy - top)
        observe(name, "tapRegionOnDisplay", "left=$left top=$top right=$right bottom=$bottom")
        val m = 6f
        tapAndCheck("top-left", left + m, top + m)
        tapAndCheck("top-right", right - m, top + m)
        tapAndCheck("bottom-left", left + m, bottom - m)
        tapAndCheck("bottom-right", right - m, bottom - m)
    }

    @Test
    fun t2_resizeReportsNewBoundsIncluding480To478dp() {
        val before = Harness.probeState()
        observe(
            name,
            "boundsBefore",
            "${before.getInt("boundsWidthPx")}x${before.getInt("boundsHeightPx")} px = ${before.getFloat("boundsWidthDp")}x${
                before.getFloat("boundsHeightDp")
            } dp, densityDpi ${before.getInt("densityDpi")}"
        )
        Harness.assertNear("height before", 480f, before.getFloat("boundsHeightDp"), 0.5f)
        Harness.assertNear("width before", 480f, before.getFloat("boundsWidthDp"), 0.5f)
        val countBefore = before.getInt("count")
        val side = Harness.dpToPx(480f)
        val shorter = Harness.dpToPx(478f)
        Harness.onMain {
            activity.specs[0] = activity.specs[0].copy(rect = Harness.rect(LEFT, 0, side, shorter))
        }
        Harness.await("probe reports $shorter px") { Harness.probeState().getInt("boundsHeightPx") == shorter }
        val after = Harness.probeState()
        observe(
            name,
            "boundsAfter",
            "${after.getInt("boundsWidthPx")}x${after.getInt("boundsHeightPx")} px = ${after.getFloat("boundsWidthDp")}x${
                after.getFloat("boundsHeightDp")
            } dp, configChanges ${after.getString("x.configChanges")}"
        )
        Harness.assertNear("height after", 478f, after.getFloat("boundsHeightDp"), 0.5f)
        Harness.assertNear("width after", 480f, after.getFloat("boundsWidthDp"), 0.5f)
        assertEquals("counter kept", countBefore, after.getInt("count"))
        // A resize passes through Settling (touches are declined meanwhile) and returns by itself.
        Harness.awaitInteractive({ view() }, "the probe after the 478 dp resize")
        // Back to 480 dp, and a tap still lands where it should.
        Harness.onMain { activity.specs[0] = activity.specs[0].copy(rect = Harness.rect(LEFT, 0, side, side)) }
        Harness.await("probe reports $side px again") { Harness.probeState().getInt("boundsHeightPx") == side }
        // A touch while the pane settles on its new size is declined, by design: wait for it to be interactive again.
        Harness.awaitInteractive({ view() }, "the probe back at 480 dp")
        val s = Harness.probeState()
        tapAndCheck("center after resize", s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
    }

    @Test
    fun t3_textFieldGetsTheKeyboardAndTypedTextArrives_thenBack() {
        val displayId = Harness.onMain { view()!!.displayId }
        var edit: Pair<android.graphics.Rect, CharSequence?>? = null
        Harness.await("the probe's text field is visible to accessibility on display $displayId") {
            edit = A11y.find(displayId, "android.widget.EditText")
            edit != null
        }
        val bounds = edit!!.first
        observe(name, "editTextBoundsOnDisplay", bounds.toShortString())
        Harness.tapDisplayPoint(view()!!, bounds.exactCenterX(), bounds.exactCenterY())
        Harness.await("probe's text field focused") { Harness.probeState().getBoolean("imeFocus") }
        var shown = false
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline && !shown) {
            SystemClock.sleep(200)
            val st = Harness.probeState()
            shown = st.getBoolean("imeVisible") && st.getBoolean("imeActive")
        }
        val st = Harness.probeState()
        observe(
            name,
            "afterTapOnTextField",
            "imeFocus=${st.getBoolean("imeFocus")} imeActive=${st.getBoolean("imeActive")} imeVisible=${st.getBoolean("imeVisible")}"
        )
        observe(
            name,
            "inputMethodWindowListedByAccessibility",
            "onPaneDisplay=${A11y.hasInputMethodWindow(displayId)} onPhoneScreen=${A11y.hasInputMethodWindow(0)}"
        )
        val imeWindow = imeWindowDisplay()
        observe(name, "inputMethodWindowDisplay (dumpsys window, observation only)", imeWindow)
        // imeVisible comes from the probe's own window insets: the keyboard is reported to windows on its own display.
        assertTrue("the on-screen keyboard must show for the probe's text field, on the pane's display", shown)

        // Typed text: key events into the pane's display stand in for keyboard taps (the soft keyboard's key positions
        // are not readable). They reach the text field only if it has key focus on that display.
        Harness.shell("input -d $displayId text Autobahn")
        var text: CharSequence? = null
        Harness.await("typed text in the probe's field") {
            text = A11y.find(displayId, "android.widget.EditText")?.second
            text?.toString() == "Autobahn"
        }
        observe(name, "typedText", text)

        // Back: first it closes the keyboard (the key went to the pane's display), then it reaches the activity.
        view()!!.back()
        Harness.await("keyboard closed by Back") { !Harness.probeState().getBoolean("imeVisible") }
        observe(name, "afterFirstBack", "imeVisible=${Harness.probeState().getBoolean("imeVisible")}")
        view()!!.back()
        SystemClock.sleep(1500)
        val afterBack = Harness.probeState()
        val paneState = Harness.onMain { view()!!.paneState }
        observe(
            name,
            "afterSecondBack",
            "probe lifecycle=${afterBack.getString("x.lifecycle")} topResumed=${afterBack.getString("x.topResumed")} pane=$paneState top=${Harness.onMain { view()!!.topComponent }}"
        )
        assertTrue(
            "the second Back must reach the probe activity (lifecycle ${afterBack.getString("x.lifecycle")}, topResumed ${
                afterBack.getString(
                    "x.topResumed"
                )
            })",
            afterBack.getString("x.lifecycle") != "resumed" || afterBack.getString("x.topResumed") == "false",
        )
        assertNotNull(paneState)
    }

    /** The display of the input method window, from `dumpsys window windows` (read-only). */
    private fun imeWindowDisplay(): String {
        val out = Harness.shell("dumpsys window windows")
        var inIme = false
        for (line in out.lines()) {
            val t = line.trim()
            if (t.startsWith("Window #")) inIme = t.contains("InputMethod")
            if (inIme && t.contains("mDisplayId=")) return t.substringAfter("mDisplayId=").takeWhile { it.isDigit() }
        }
        return "not found"
    }


    private companion object {
        const val PANE = 2
        const val LEFT = 40
    }
}
