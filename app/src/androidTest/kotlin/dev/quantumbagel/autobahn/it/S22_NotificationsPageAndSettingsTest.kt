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
                Device.container.car.state.value.phase == CarLinkPhase.NONE && !Device.home.drive.homeRestricted &&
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
            DockPosition.TOP -> windows.exactCenterX() to windows.bottom - in24
            DockPosition.BOTTOM -> windows.exactCenterX() to windows.top + in24
        }
    }

    @Test
    fun dashboardSettingsUseOnePositionRowAndOpenTheRailPicker() = onHome { activity ->
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_dashboard)
        val position = Device.string(R.string.settings_rail_position)
        Device.awaitNode(position)
        android.os.SystemClock.sleep(300)
        Device.screenshot("native-settings", activity)
        Device.tapNode(position)
        // The page has the row's own name, and the row may say Automatic too: only the picker lists every edge.
        Device.awaitNode(Device.string(R.string.dock_top))
        android.os.SystemClock.sleep(300)
        Device.screenshot("native-rail", activity)
        Device.scrollTo(activity, Device.string(R.string.settings_rail_auto_detail))
    }

    @Test
    fun everyClosedDashboardRowOpensInPlaceAndClosesAgain() = onHome { activity ->
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_dashboard)
        Device.awaitNode(Device.string(R.string.settings_rail_position))
        // The row, and something only its open content says. Nothing inside is tapped.
        for ((row, inside) in listOf(
            R.string.units_title to R.string.units_metric_detail,
            R.string.dashboard_use_on to R.string.start_device_note,
            R.string.keep_screen_title to R.string.keep_screen_off_detail,
            R.string.mounted_title to R.string.mounted_home,
            R.string.display_home_bars to R.string.display_hide_status,
        )) {
            val title = Device.string(row)
            val content = Device.string(inside)
            Device.scrollTo(activity, title)
            assertNull("$title starts closed", Device.node(content))
            Device.scrollToAndTap(activity, title)
            Device.scrollTo(activity, content)
            Device.scrollToAndTap(activity, title)
            Device.await("$title closed") { Device.node(content) == null }
        }
    }

    @Test
    fun anAppsWindowOptionsAreReachedFromAppDefaults() = onHome { activity ->
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_apps)
        Device.tapNode(Device.string(R.string.display_app_profiles))
        Device.awaitNode(Device.string(R.string.app_profile_search))
        Device.scrollToAndTap(activity, Device.CLOCK_LABEL)
        Device.awaitNode(Device.string(R.string.display_window_options))
        val density = Device.string(R.string.display_density)
        val options = Device.string(R.string.display_window_options)
        Device.scrollTo(activity, options)
        assertNull("Window options start closed", Device.node(density))
        Device.scrollToAndTap(activity, options)
        Device.scrollTo(activity, density)
    }
}
