// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.theme.AccentChoice
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.BuiltInWallpaper
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.ui.HomeScreen
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.pow

/**
 * Scenario 11: the three backgrounds drawn in code and high contrast, with primary text contrast measured on the
 * rendered pixels of Autobahn's own Home (WCAG 2 relative luminance; AA is 4.5:1); and large text on the edge.
 * Screenshots stay on the device and are not kept.
 */
@RunWith(AndroidJUnit4::class)
class S11_AppearanceTest {
    private val name = "S11"
    private val c get() = Device.container.controller

    private fun channel(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(p: Int): Double =
        0.2126 * channel(Color.red(p)) + 0.7152 * channel(Color.green(p)) + 0.0722 * channel(Color.blue(p))

    /**
     * Text against its background inside [r]: the background is the median luminance (most pixels), the text the 1st or
     * 99th percentile on the far side of it (so anti-aliased edges do not count against the text).
     */
    private fun contrast(shot: Bitmap, r: Rect): Double {
        val l = ArrayList<Double>()
        for (y in r.top.coerceAtLeast(0) until r.bottom.coerceAtMost(shot.height)) {
            for (x in r.left.coerceAtLeast(0) until r.right.coerceAtMost(shot.width)) l += luminance(
                shot.getPixel(
                    x,
                    y
                )
            )
        }
        l.sort()
        val median = l[l.size / 2]
        val low = l[(l.size * 0.01).toInt()]
        val high = l[(l.size * 0.99).toInt().coerceAtMost(l.size - 1)]
        val text = if (median - low > high - median) low else high
        val (a, b) = maxOf(median, text) to minOf(median, text)
        return (a + 0.05) / (b + 0.05)
    }

    private fun screenshot(): Bitmap {
        val raw = Device.ui.takeScreenshot()!!
        return raw.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** The App windows guide uses plain Material text over a painted background, not a Material Surface. */
    @Test
    fun t3_defaultMaterialTextMeetsAAOnEveryPagePalette() {
        Device.launch().use { scenario ->
            scenario.onActivity { activity ->
                val samples = ComposeView(activity).apply {
                    setContent {
                        Column(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Appearance.entries.forEach { mode ->
                                AutobahnTheme(ThemeResolver.palette(mode, AccentChoice.SIGNAL.hex)) {
                                    Text(
                                        "App windows: $mode",
                                        modifier = Modifier.background(MaterialTheme.colorScheme.surface),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                        }
                    }
                }
                activity.addContentView(samples, ViewGroup.LayoutParams(-1, -1))
            }
            val bounds = Appearance.entries.associateWith { Device.awaitNode("App windows: $it") }
            Device.instrumentation.waitForIdleSync()
            val shot = screenshot()
            for ((mode, rect) in bounds) {
                val ratio = contrast(shot, rect)
                observe(name, "default text on $mode", ratio)
                assertTrue("default text on $mode: $ratio", ratio >= 4.5)
            }
        }
    }

    @Test
    fun t1_eachCodeDrawnBackgroundAndHighContrastRenderAndPrimaryTextMeetsAA() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        Device.await("default") { Device.home.document!!.activeScreen == null }
        val counter = Device.paneOf(PaneContent.Tile(BuiltInTiles.COUNTER))
        val cases = BuiltInWallpaper.entries.flatMap { w -> listOf(w.id to ThemeMode.DAY, w.id to ThemeMode.NIGHT) } +
                listOf(null to ThemeMode.HIGH_CONTRAST)
        val results = mutableListOf<String>()
        for ((wallpaper, mode) in cases) {
            val theme = Device.home.document!!.theme.copy(wallpaper = wallpaper, mode = mode)
            c.onIntent(EditIntent.SetTheme(theme))
            Device.await("theme $wallpaper $mode") { Device.home.document!!.theme == theme }
            SystemClock.sleep(800)
            val count = Device.container.counters.count(counter).toString()
            val number = Device.awaitNode(count, within = Device.paneRect(activity, counter))
            val apps = Device.awaitNode(Device.string(R.string.edge_apps))
            val shot = screenshot()
            val digits = contrast(shot, number)
            val edge = contrast(shot, apps)
            results += "$wallpaper/$mode: counter %.2f, Apps on the edge %.2f".format(digits, edge)
            assertTrue("counter digits on $wallpaper $mode: $digits", digits >= 4.5)
            assertTrue("Apps mark on $wallpaper $mode: $edge", edge >= 4.5)
        }
        observe(name, "contrast (WCAG AA needs 4.5)", results)
        c.onIntent(EditIntent.SetTheme(Device.home.document!!.theme.copy(wallpaper = null, mode = ThemeMode.AUTO)))
        scenario.close()
    }

    @Test
    fun t2_placesOnTheEdgeDoNotOverlapAtTheLargestTextScale() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.reset()
        // With a second set the last one has its place on the edge as well.
        c.onIntent(EditIntent.NewSet(PaneContent.Tile(BuiltInTiles.TRIP)))
        // The document's own text size at its maximum; the system font scale, given below, is honoured up to 1.3.
        c.onIntent(EditIntent.SetTheme(Device.home.document!!.theme.copy(textScale = 1.5)))
        try {
            // Undo of the new set is on the edge for a few seconds, and is not what this is about.
            Device.await("two sets, large text and no Undo") {
                Device.home.document!!.let { it.allSets.size == 2 && it.theme.textScale == 1.5 } && Device.home.offer == null
            }
        } catch (failure: AssertionError) {
            val current = Device.home.document!!
            throw AssertionError(
                "sets=${current.allSets.size}, text=${current.theme.textScale}, undo=${Device.home.offer}, " +
                        "notice=${Device.home.notice?.kind}",
                failure,
            )
        }
        val ui = Device.home
        val doc = ui.document!!
        val profile = ui.profile
        val palette = ThemeResolver.resolve(doc.theme, hostDark = false)
        // The same renderer, in this window, with a font scale of 2.0 (the largest Android offers) as the system would
        // give it through the configuration. The system setting itself is not changed.
        val overlay = Device.onMain {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            root.getChildAt(0)?.visibility = View.INVISIBLE
            ComposeView(activity).also { v ->
                v.setContent {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2.0f)) {
                        // A DeskSurface alone would have an edge with nothing to say.
                        HomeScreen(ui, Device.container, palette, profile, onOpenSettings = {})
                    }
                }
                root.addView(
                    v,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
        }
        // The places there are now, in their order along the edge.
        val rail = Device.container.solver.solve(doc, profile).rail
        val vertical = rail.dock == DockPosition.START || rail.dock == DockPosition.END
        val talkEnabled = Device.container.assistant.runtime.settings.value.settings.enabled
        val bounds = Device.screenRect(activity, rail.boundsPx)
        val named = listOfNotNull(R.string.edge_last, R.string.edge_talk.takeIf { talkEnabled }, R.string.edge_apps)
            .map { Device.string(it) }
        val labels = listOf(Device.string(R.string.edge_now)) + named
        val items = listOf(Device.awaitNotificationsPlace()) + named.map { Device.awaitNode(it, within = bounds) }
        SystemClock.sleep(800)
        observe(name, "places on the edge at the largest text", labels.zip(items).map { (l, r) -> "$l=$r" })
        for (i in items.indices) for (j in i + 1 until items.size) {
            assertTrue(
                "${labels[i]} ${items[i]} overlaps ${labels[j]} ${items[j]}",
                !Rect.intersects(items[i], items[j])
            )
        }
        // Sample a corner, away from the Apps glyph.
        val shot = screenshot()
        val edgeColor = shot.getPixel(items.last().left + 2, items.last().top + 2)
        val gaps = items.zipWithNext { a, b ->
            if (vertical) Rect(a.left, a.bottom, a.right, b.top) else Rect(a.right, a.top, b.left, a.bottom)
        }
        observe(name, "gaps between places, px", gaps)
        var spilled = 0
        for (gap in gaps) {
            assertTrue("places out of order: $gap", gap.width() >= 0 && gap.height() >= 0)
            for (y in gap.top until gap.bottom) for (x in gap.left until gap.right) {
                if (shot.getPixel(x, y) != edgeColor) spilled++
            }
        }
        observe(name, "pixels drawn between places", spilled)
        assertTrue("words spill between places: $spilled px", spilled == 0)
        Device.onMain {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            root.removeView(overlay)
            root.getChildAt(0)?.visibility = View.VISIBLE
        }
        c.onIntent(EditIntent.Reset)
        scenario.close()
    }
}
