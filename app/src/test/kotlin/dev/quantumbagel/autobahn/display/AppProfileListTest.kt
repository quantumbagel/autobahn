// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.LaunchableApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProfileListTest {
    private val apps = profileApps(
        listOf(
            LaunchableApp("org.example.radio", "City Radio"),
            LaunchableApp("org.personal.mail", "Mail"),
            LaunchableApp("org.work.mail", "MAIL "),
        ),
    )

    @Test
    fun nameSearchKeepsLauncherOrderAndOnlyAmbiguousRowsNeedPackageNames() {
        assertEquals(listOf("City Radio", "Mail", "MAIL"), apps.map { it.label })
        assertFalse(apps.single { it.matches("TY ra") }.duplicate)
        assertEquals(listOf("org.personal.mail", "org.work.mail"), apps.filter { it.matches("mail") }.map { it.packageName })
        assertTrue(apps.none { it.matches("maps") })
    }

    @Test
    fun narrowingToOnePackageStillDisambiguatesItAndUsesItsOwnKey() {
        val work = apps.single { it.matches("WORK.") }
        assertEquals("org.work.mail", work.packageName)
        assertTrue(work.duplicate)
        assertTrue(apps.single { it.matches("personal") }.duplicate)
    }

    @Test
    fun aMissingLauncherLabelDoesNotExposeTheWholePackageAsTheTitle() {
        val app = profileApps(listOf(LaunchableApp("org.example.reader", "org.example.reader"))).single()
        assertEquals("reader", app.label)
        assertFalse(app.duplicate)
        assertTrue(app.matches("org.example"))
    }

    @Test
    fun aDefaultProfileHasNothingToSay() {
        assertEquals(emptyList<ProfileChange>(), profileChanges(AppProfile()))
    }

    private val everything = AppProfile(
        mode = AppOpenMode.IMMERSIVE, alerts = AppAlerts.MUTED, densityDpi = 320,
        orientation = AppOrientation.LANDSCAPE, keepAlive = true, preferredFps = 30,
    )

    @Test
    fun aChangedProfileNamesOnlyItsChanges() {
        assertEquals(
            listOf(ProfileChange(R.string.display_changed_density, 240)),
            profileChanges(AppProfile(densityDpi = 240)),
        )
        assertEquals(
            listOf(
                ProfileChange(R.string.display_immersive),
                ProfileChange(R.string.display_changed_keep_alive),
                ProfileChange(R.string.app_profile_muted),
                ProfileChange(R.string.display_landscape),
                ProfileChange(R.string.display_changed_rate, 30),
                ProfileChange(R.string.display_changed_density, 320),
            ),
            profileChanges(everything),
        )
    }

    @Test
    fun theClosedWindowOptionsNameWhatIsChangedInsideAndNothingElse() {
        assertEquals(
            listOf(
                ProfileChange(R.string.display_landscape),
                ProfileChange(R.string.display_changed_rate, 30),
                ProfileChange(R.string.display_changed_density, 320),
            ),
            profileChanges(windowOptionsOf(everything)),
        )
        assertEquals(
            emptyList<ProfileChange>(),
            profileChanges(windowOptionsOf(AppProfile(mode = AppOpenMode.EXPANDED, alerts = AppAlerts.SILENT, keepAlive = true))),
        )
    }
}
