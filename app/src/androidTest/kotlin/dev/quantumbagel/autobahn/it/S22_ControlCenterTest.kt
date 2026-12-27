// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Control Center behind the rail's clock, the way from it to the car display page, and the settings pages that open rows in
 * place, by touch with no car connected.
 * Starts no session, posts no notification and changes no setting.
 */
@RunWith(AndroidJUnit4::class)
class S22_ControlCenterTest {
    private val title = Device.string(R.string.control_center_title)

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

    private fun openControlCenter() {
        val status = Device.awaitRailStatus()
        Device.tap(status.exactCenterX(), status.exactCenterY())
        Device.awaitNode(title)
    }

    private fun awaitClosed() {
        Device.await("Control Center closed") { Device.node(title) == null }
        Device.awaitDashboard()
    }

    @Test
    fun theRailStatusOpensItAndCloseAndBackReturnToTheDashboard() = onHome { activity ->
        val before = Device.home.document
        openControlCenter()
        listOf(
            R.string.car_companion_none, R.string.control_center_banners, R.string.control_center_microphone_off,
            R.string.home_banner_center,
        ).forEach { Device.scrollTo(activity, Device.string(it)) }
        Device.screenshot("s22-center", activity)
        Device.tapNode(Device.string(R.string.action_close))
        awaitClosed()
        openControlCenter()
        Device.tapNode(Device.string(R.string.action_back))
        awaitClosed()
        assertEquals("the layout is untouched", before, Device.home.document)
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
        Device.awaitNode(Device.string(R.string.display_open_mode))
        val density = Device.string(R.string.display_density)
        val options = Device.string(R.string.display_window_options)
        Device.scrollTo(activity, options)
        assertNull("Window options start closed", Device.node(density))
        Device.scrollToAndTap(activity, options)
        Device.scrollTo(activity, density)
    }

    @Test
    fun theConnectionOpensTheCarDisplayPageAndPhoneDashboardReturns() = onHome { activity ->
        openControlCenter()
        val label = Device.string(R.string.control_center_open_companion)
        Device.await("Companion available from Control Center") { Device.control(label) != null }
        val connection = checkNotNull(Device.control(label))
        Device.tap(connection.exactCenterX(), connection.exactCenterY())
        Device.await("Control Center closed") { Device.node(title) == null }
        Device.awaitNode(Device.string(R.string.car_companion_title))
        Device.screenshot("s22-companion", activity)
        Device.scrollToAndTap(activity, Device.string(R.string.car_companion_phone_dashboard))
        Device.awaitDashboard()
    }
}
