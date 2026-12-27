// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Everything a screen reader can press has a name, and every panel says its own when it opens. Changes nothing. */
@RunWith(AndroidJUnit4::class)
class S24_SpokenNamesTest {
    private fun check(where: String, panel: Int? = null) {
        assertEquals("$where: controls without a name", emptyList<String>(), Device.unnamedControls())
        if (panel != null) {
            val name = Device.string(panel)
            assertTrue("$where says its name: ${Device.panels()}", name in Device.panels())
        }
    }

    @Test
    fun homeItsPanelsAndSettingsNameEveryControl() {
        Device.launch().use { scenario ->
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            assumeTrue(
                "needs no car and Talk closed",
                Device.container.car.state.value.phase == CarLinkPhase.NONE &&
                        Device.container.assistant.openOn.value == null,
            )
            val activity = Device.activity(scenario)
            Device.awaitDashboard()
            check("Home")

            Device.openApps()
            check("Apps", R.string.menu_apps)
            Device.tapNode(Device.string(R.string.action_close))
            Device.awaitDashboard()

            val status = Device.awaitRailStatus()
            Device.tap(status.exactCenterX(), status.exactCenterY())
            Device.awaitNode(Device.string(R.string.control_center_title))
            check("Control Center", R.string.control_center_title)
            Device.tapNode(Device.string(R.string.action_close))
            Device.awaitDashboard()

            Device.openOverview()
            check("Overview")
            Device.screenshot("s24-overview", activity)
            Device.tapNode(Device.string(R.string.action_close))
            Device.awaitDashboard()

            Device.openSettings()
            Device.awaitNode(Device.string(R.string.settings_title))
            check("Settings")
        }
    }
}
