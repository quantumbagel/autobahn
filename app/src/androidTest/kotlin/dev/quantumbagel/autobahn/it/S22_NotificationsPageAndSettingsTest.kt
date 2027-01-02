// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.DockPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The notifications page behind the time on the edge, and the settings pages that open rows in place, by touch with no car
 * connected.
 * Starts no session, posts no notification and changes no setting.
 */
@RunWith(AndroidJUnit4::class)
class S22_NotificationsPageAndSettingsTest {
    private fun onHome(test: (MainActivity) -> Unit) {
        Device.launch().use { scenario ->
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            assumeTrue(
                "needs no car, no driving restriction and Talk closed",
                Device.container.car.state.value.phase == CarLinkPhase.NONE &&
                        Device.container.assistant.openOn.value == null,
            )
            test(Device.activity(scenario))
        }
    }

    private fun awaitClosed() {
        Device.awaitDashboard()
        assertFalse(Device.container.phoneWorkspace.center)
    }

    @Test
    fun theTimeOpensItAndTheTimeBackAndAPressOutsideReturnToTheDashboard() = onHome { activity ->
        val before = Device.home.document
        Device.openNotifications()
        assertTrue(Device.container.phoneWorkspace.center)
        if (Device.onMain { !homeBanners.hasData }) {
            // Without access it offers to set that up; with it there is nothing yet.
            val empty = listOf(R.string.home_banner_set_up, R.string.home_banner_empty).map { Device.string(it) }
            Device.await("it says why the list is empty") { Device.texts().any { it in empty } }
        }
        assertNull("Exit is there only with a car", Device.node(Device.string(R.string.page_exit)))
        Device.screenshot("s22-notifications", activity)
        Device.closeNotifications()
        awaitClosed()
        Device.openNotifications()
        Device.onMain { activity.onBackPressedDispatcher.onBackPressed() }
        awaitClosed()
        Device.openNotifications()
        val (x, y) = besideThePage(activity)
        Device.tap(x, y)
        awaitClosed()
        assertEquals("the layout is untouched", before, Device.home.document)
    }

    /** Whatever came out last: the apps can come out under Talk, and Talk is still left first. Escape on a keyboard is Back. */
    @Test
    fun backAndEscapeLeaveTalkBeforeTheAppsUnderIt() = onHome { activity ->
        val assistant = Device.container.assistant
        fun talkSeen() = Device.string(R.string.edge_talk) in Device.panels()
        for (escape in listOf(false, true)) {
            fun back() = if (escape) Device.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            else Device.onMain { activity.onBackPressedDispatcher.onBackPressed() }
            Device.openApps()
            // It opens Talk without listening.
            Device.onMain { assistant.writeTalk("") }
            Device.await("Talk seen over the apps") { talkSeen() }
            back()
            Device.await("Talk closed, escape = $escape") { assistant.openOn.value == null && !talkSeen() }
            assertTrue("the apps stay, escape = $escape", Device.container.phoneWorkspace.far)
            back()
            awaitClosed()
        }
    }

    /** The page comes out of the edge and never reaches the far side of the windows. */
    private fun besideThePage(activity: MainActivity): Pair<Float, Float> {
        val solved = Device.solved()
        val windows = Device.screenRect(activity, solved.contentDp.toPx(solved.profile.density))
        val in24 = Device.dp(24f)
        return when (solved.rail.dock) {
            DockPosition.START -> windows.right - in24 to windows.exactCenterY()
            DockPosition.END -> windows.left + in24 to windows.exactCenterY()
            DockPosition.BOTTOM -> windows.exactCenterX() to windows.top + in24
        }
    }

    @Test
    fun theDisplayPageHasEverythingOnItself() = onHome { activity ->
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_display)
        for (row in listOf(
            R.string.theme_high_contrast, R.string.size_largest, R.string.dock_end, R.string.units_title,
            R.string.keep_screen_title, R.string.start_in_dashboard, R.string.home_app,
        ))
            Device.scrollTo(activity, Device.string(row))
        Device.screenshot("native-display", activity)
        // Units open in place. Nothing inside is tapped.
        val units = Device.string(R.string.units_title)
        val metric = Device.string(R.string.units_metric_detail)
        assertNull("closed at first", Device.node(metric))
        Device.scrollToAndTap(activity, units)
        Device.scrollTo(activity, metric)
        Device.scrollToAndTap(activity, units)
        Device.await("closed again") { Device.node(metric) == null }
    }

    @Test
    fun anAppsPageIsReachedFromApps() = onHome { activity ->
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_apps)
        Device.scrollTo(activity, Device.string(R.string.apps_find))
        Device.scrollToAndTap(activity, Device.CLOCK_LABEL)
        Device.awaitNode(Device.string(R.string.app_alerts))
        Device.scrollTo(activity, Device.string(R.string.app_size))
        Device.scrollTo(activity, Device.string(R.string.app_size_larger))
        // Choosing what to share is available even before turning the assistant on.
        Device.scrollTo(activity, Device.string(R.string.app_assistant_use))
        Device.scrollTo(activity, Device.string(R.string.app_assistant_share))
    }
}
