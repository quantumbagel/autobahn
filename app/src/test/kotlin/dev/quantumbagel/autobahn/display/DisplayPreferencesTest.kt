// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import dev.quantumbagel.autobahn.prefs.StartChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayPreferencesTest {
    private val records = mutableMapOf<String, Any>()

    private fun load() = DisplayPreferences(records.toMap()) { key, value ->
        if (value == null) records.remove(key) else records[key] = value
    }

    @Test
    fun defaultsDoNotCreateOverrides() {
        val prefs = load()
        assertEquals(ChromeSettings(true, true, true, true), prefs.chrome.value)
        assertEquals(
            AppProfile(AppOpenMode.DASHBOARD, AppAlerts.BANNER, null, AppOrientation.AUTO, false),
            prefs.profile("one"),
        )
        prefs.resetProfile("one")
        prefs.mute(" ")
        assertTrue(prefs.profiles.value.isEmpty())
        assertTrue(records.isEmpty())
    }

    @Test
    fun chromeTogglesAreIndependentAndSurviveReload() {
        val prefs = load()
        val chrome = prefs.chrome
        prefs.updateChrome { it.copy(hideStatus = false) }
        assertEquals(ChromeSettings(false, true, true, true), chrome.value)
        prefs.updateChrome { it.copy(hideHeaders = false) }
        assertEquals(ChromeSettings(false, true, true, false), load().chrome.value)
        prefs.updateChrome { it.copy(hideNavigation = false) }
        prefs.updateChrome { it.copy(autoHideRail = false) }
        assertEquals(ChromeSettings(false, false, false, false), load().chrome.value)
        prefs.updateChrome { ChromeSettings() }
        assertEquals(ChromeSettings(), load().chrome.value)
    }

    @Test
    fun muteAndLaterEditsPreserveOtherFieldsAndPackages() {
        val prefs = load()
        val profiles = prefs.profiles
        val custom = AppProfile(AppOpenMode.TEMPORARY, AppAlerts.SILENT, 280, AppOrientation.LANDSCAPE, true)
        prefs.updateProfile("one") { custom }
        assertEquals(custom, load().profile("one"))
        prefs.mute("two")
        val before = profiles.value
        prefs.mute("one")
        assertEquals(custom, before["one"])
        assertEquals(custom.copy(alerts = AppAlerts.MUTED), profiles.value["one"])
        prefs.updateProfile("one") { it.copy(orientation = AppOrientation.PORTRAIT) }
        val restored = load()
        assertEquals(
            custom.copy(alerts = AppAlerts.MUTED, orientation = AppOrientation.PORTRAIT),
            restored.profile("one")
        )
        assertEquals(AppProfile(alerts = AppAlerts.MUTED), restored.profile("two"))
    }

    @Test
    fun resetAndReturningToDefaultsRemoveOnlyThatOverride() {
        val prefs = load()
        prefs.updateChrome { it.copy(hideNavigation = false) }
        prefs.updateProfile("one") { it.copy(mode = AppOpenMode.EXPANDED) }
        prefs.updateProfile("two") { it.copy(mode = AppOpenMode.IMMERSIVE) }
        prefs.resetProfile("one")
        assertEquals(mapOf("two" to AppProfile(mode = AppOpenMode.IMMERSIVE)), load().profiles.value)
        prefs.updateProfile("two") { it.copy(mode = AppOpenMode.DASHBOARD) }
        assertTrue(prefs.profiles.value.isEmpty())
        assertEquals(1, records.size)
        assertEquals(ChromeSettings(hideNavigation = false), load().chrome.value)
    }

    @Test
    fun invalidOrFutureRecordsDoNotPoisonOtherProfiles() {
        records["chrome"] = false
        records["profile:broken"] = "{"
        records["profile:future"] = """{"mode":"OTHER","alerts":"SILENT","densityDpi":961,"new":true}"""
        records["profile:valid"] = """{"keepAlive":true}"""
        val prefs = load()
        assertEquals(ChromeSettings(), prefs.chrome.value)
        assertEquals(AppProfile(), prefs.profile("broken"))
        assertEquals(AppProfile(alerts = AppAlerts.SILENT), prefs.profile("future"))
        assertEquals(AppProfile(keepAlive = true), prefs.profile("valid"))
    }

    @Test
    fun rateIsOnlyAValidatedPerWindowHint() {
        val prefs = load()
        prefs.updateProfile("one") { it.copy(preferredFps = 60) }
        assertEquals(60, load().profile("one").preferredFps)
        assertNull(load().profile("two").preferredFps)
        prefs.updateProfile("one") { it.copy(preferredFps = -1) }
        assertNull(load().profile("one").preferredFps)
    }

    @Test
    fun windowDensityBoundsApplyToWritesToo() {
        val prefs = load()
        for (dpi in listOf(72, 960)) {
            prefs.updateProfile("one") { it.copy(densityDpi = dpi) }
            assertEquals(dpi, load().profile("one").densityDpi)
        }
        prefs.updateProfile("one") { it.copy(densityDpi = 71) }
        assertNull(load().profile("one").densityDpi)
    }

    @Test
    fun theScreenStaysOnAsChosenOrAsSuitsWhereTheDashboardIsUsed() {
        assertNull(load().chrome.value.keepScreenOn)
        assertEquals(KeepScreenOn.WHILE_CHARGING, KeepScreenOn.of(null, StartChoice.THIS_DEVICE))
        assertEquals(KeepScreenOn.OFF, KeepScreenOn.of(null, StartChoice.CAR_SCREEN))
        assertEquals("before the first question is answered", KeepScreenOn.OFF, KeepScreenOn.of(null, null))
        for (choice in KeepScreenOn.entries) {
            load().updateChrome { it.copy(keepScreenOn = choice) }
            assertEquals(choice, load().chrome.value.keepScreenOn)
            for (place in StartChoice.entries) assertEquals(choice, KeepScreenOn.of(choice, place))
        }
        assertEquals(listOf(false, false, true), KeepScreenOn.entries.map { it.holds(charging = false) })
        assertEquals(listOf(false, true, true), KeepScreenOn.entries.map { it.holds(charging = true) })
    }

    @Test
    fun anEarlierOrUnknownRecordKeepsTheOtherBarsAndNoChoice() {
        records["chrome"] = """{"hideStatus":false}"""
        assertEquals(ChromeSettings(hideStatus = false), load().chrome.value)
        records["chrome"] = """{"hideStatus":false,"keepScreenOn":"SOMETIMES"}"""
        assertEquals(ChromeSettings(hideStatus = false), load().chrome.value)
    }

    @Test
    fun theChoiceOfUnitsSurvivesAReloadAndAutomaticIsNothingStored() {
        val prefs = load()
        assertEquals(UnitChoice.AUTOMATIC, prefs.units.value)
        prefs.setUnits(UnitChoice.UK)
        assertEquals(UnitChoice.UK, load().units.value)
        prefs.setUnits(UnitChoice.AUTOMATIC)
        assertTrue(records.isEmpty())
        records["units"] = "FURLONGS"
        assertEquals(UnitChoice.AUTOMATIC, load().units.value)
    }
}
