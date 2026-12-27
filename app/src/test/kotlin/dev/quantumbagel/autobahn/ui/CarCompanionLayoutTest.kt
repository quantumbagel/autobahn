// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.theme.AccentChoice
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The companion's two columns in a wide, short window. Sizes are dp without the system bars. */
class CarCompanionLayoutTest {
    private val gap = Dash.space3.value
    private val target = Dash.TARGET.value

    /** The line, the padding and the button. */
    private val dock = 1f + Dash.space2.value + target + Dash.space3.value

    /** 1744 x 720 at 240 dpi under a 24 dp status bar: the simulated-connection run. */
    private val emulator = 1163f to 456f
    private val phone = 870f to 363f
    private val smallPhone = 640f to 312f

    private fun ratio(car: DisplayProfile) =
        LayoutSolver().solve(StarterLayouts.document(StarterLayout.MEDIA_VEHICLE), car).geometry()!!.ratio

    private fun plan(window: Pair<Float, Float>, car: DisplayProfile = DisplayProfiles.WIDE_CAR, text: Float = 1f) =
        widePlan(window.first - 2 * Dash.space6.value, window.second - dock, ratio(car), text)

    /** What is left under the header and its gaps, above Stop. */
    private fun room(window: Pair<Float, Float>, text: Float = 1f) = wideRoom(window.second - dock, text)

    @Test
    fun onlyAWideShortWindowGetsTwoColumns() {
        for ((w, h) in listOf(emulator, phone, smallPhone, 1280f to 750f)) {
            assertTrue("$w x $h", companionWide(w, h, 1f))
        }
        // Portrait phones and tablets, a nearly square fold, and a narrow split.
        for ((w, h) in listOf(411f to 866f, 360f to 592f, 800f to 1230f, 840f to 800f, 520f to 340f)) {
            assertFalse("$w x $h", companionWide(w, h, 1f))
        }
        // The largest text keeps the preview beside the actions on a phone, but not on a small one.
        assertTrue(companionWide(phone.first, phone.second, 2f))
        assertFalse(companionWide(smallPhone.first, smallPhone.second, 2f))
    }

    @Test
    fun theWholePreviewIsAboveStopInItsOwnProportions() {
        val portraitCar = DisplayProfile("Car", 768, 1024, 160)
        for (window in listOf(emulator, phone, smallPhone)) {
            for (car in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT, portraitCar)) {
                val p = plan(window, car)
                assertTrue("$window $car $p", p.previewHeight <= room(window) + 0.01f)
                assertEquals(ratio(car), (p.previewWidth - 8f) / (p.previewHeight - 8f), 0.001f)
                val used = p.previewWidth + p.sideWidth + Dash.space6.value
                assertEquals("no width is wasted", window.first - 2 * Dash.space6.value, used, 0.01f)
            }
        }
    }

    @Test
    fun aWideCarFillsTheHeightAndLeavesTheActionsTheirRoom() {
        for (window in listOf(emulator, phone)) {
            val p = plan(window)
            assertTrue("$window $p", p.previewHeight >= room(window) * 0.95f)
            // Two layouts side by side need 360.
            assertTrue("$window $p", p.sideWidth >= 360f)
            // The name with Edit, a line of layouts, and Phone dashboard.
            assertTrue("$window", 3 * target + 2 * gap <= room(window))
        }
        assertTrue(plan(emulator).previewWidth > 600f)
    }

    @Test
    fun aVeryShortWindowKeepsAReadablePreviewAndScrolls() {
        val p = plan(640f to 200f)
        assertTrue("$p", p.previewHeight >= 100f)
        assertTrue("$p", p.sideWidth >= 300f)
    }

    @Test
    fun largerTextTakesRoomFromThePreview() {
        val normal = plan(phone)
        for (text in listOf(1.5f, 2f)) {
            val large = plan(phone, text = text)
            assertTrue("$text $large", large.previewWidth < normal.previewWidth)
            assertTrue("$text $large", large.sideWidth >= 419.9f)
            assertTrue("$text $large", large.previewHeight <= room(phone, text) + 0.01f)
        }
        // The name and Edit below it.
        assertTrue(28f * 1.5f + gap + target <= room(phone, 1.5f))
    }

    @Test
    fun layoutsAreCardsOnlyWhereThatHidesNothing() {
        val side = plan(emulator).sideWidth
        val r = ratio(DisplayProfiles.WIDE_CAR)
        assertTrue(cardsFit(room(emulator), side, r, count = 2, text = 1f))
        assertFalse(cardsFit(room(emulator), side, r, count = 3, text = 1f))
        assertFalse(cardsFit(room(emulator), side, r, count = 2, text = 1.5f))
        assertFalse(cardsFit(room(phone), plan(phone).sideWidth, r, count = 1, text = 1f))
        // One line each, four are in sight with Edit and Phone dashboard.
        assertTrue(4 * target + 3 * gap <= room(emulator))
    }

    @Test
    fun windowsStandOutInEveryTheme() {
        for (appearance in Appearance.entries) {
            val palette = ThemeResolver.palette(appearance, AccentChoice.SIGNAL.hex)
            val t = previewTones(palette)
            for (around in listOf(t.window, t.empty, t.field, palette.surface, palette.surfaceRaised)) {
                assertTrue("$appearance edge", ThemeResolver.contrast(t.edge, around) >= 3.0)
            }
            assertTrue("$appearance name", ThemeResolver.contrast(palette.onSurface, t.window) >= 4.5)
            assertTrue("$appearance empty", ThemeResolver.contrast(palette.onSurfaceMuted, t.empty) >= 4.5)
        }
    }
}
