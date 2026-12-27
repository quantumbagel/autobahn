// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Every destination has a title and an icon; a sub-page has a title only. */
class SettingsLabelsTest {
    @Test
    fun destinationsHaveAnIconSubPagesDoNot() {
        for (page in SettingsPage.entries) {
            if (page.parent == null) assertNotNull("$page icon", SettingsLabels.icon(page))
            else assertNull("$page icon", SettingsLabels.icon(page))
        }
    }

    @Test
    fun withoutASummaryLineEveryTitleAndSectionTellsItselfApart() {
        val titles = SettingsPage.entries.map { SettingsLabels.title(it) }
        assertEquals(titles.size, titles.toSet().size)
        assertNull(SettingsLabels.section(SettingsSection.SETUP))
        val sections = SettingsSection.entries.filterNot { it == SettingsSection.SETUP }.map {
            requireNotNull(SettingsLabels.section(it))
        }
        assertEquals(sections.size, sections.toSet().size)
    }

    @Test
    fun theRenamedPagesUseTheirNewNames() {
        assertEquals(R.string.settings_appearance, SettingsLabels.title(SettingsPage.APPEARANCE))
        assertEquals(R.string.dashboard_layouts, SettingsLabels.title(SettingsPage.LAYOUTS))
        assertEquals(R.string.settings_page_dashboard, SettingsLabels.title(SettingsPage.DASHBOARD))
        assertEquals(R.string.display_dock, SettingsLabels.title(SettingsPage.RAIL_POSITION))
        assertEquals(R.string.settings_page_apps, SettingsLabels.title(SettingsPage.APPS))
        assertEquals(R.string.settings_page_car, SettingsLabels.title(SettingsPage.CAR_SCREEN))
        assertEquals(R.string.settings_page_backup, SettingsLabels.title(SettingsPage.BACKUP))
        // The App windows page keeps the name its deep links and the picker use.
        assertEquals(R.string.settings_app_windows, SettingsLabels.title(SettingsPage.APP_WINDOWS))
        assertEquals(R.string.settings_health, SettingsLabels.title(SettingsPage.HEALTH))
    }
}
