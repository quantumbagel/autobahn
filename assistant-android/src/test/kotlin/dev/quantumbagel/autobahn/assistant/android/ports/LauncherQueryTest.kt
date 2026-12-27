// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import org.junit.Assert.assertEquals
import org.junit.Test

/** F-04: the assistant's app catalog sees the launcher apps Home's own picker shows. */
class LauncherQueryTest {
    /** `PackageManager` as it answers: with `MATCH_DEFAULT_ONLY` only filters that also declare `CATEGORY_DEFAULT`. */
    private class Pm : PackageQueries {
        private val apps = listOf(
            Triple("org.example.music", "Example Music", false), // the usual MAIN + LAUNCHER filter
            Triple("org.example.maps", "Example Maps", true), // MAIN + LAUNCHER + DEFAULT
        )

        override fun launcherActivities(flags: Int): List<ResolvedComponent> =
            apps.filter { flags and MATCH_DEFAULT_ONLY == 0 || it.third }.map { ResolvedComponent(it.first, it.second) }

        override fun mediaBrowserServices(): List<ResolvedComponent> = listOf(ResolvedComponent("org.example.podcasts", "Example Podcasts"))
    }

    @Test
    fun `apps whose launcher filter has no default category are listed, as in Home's picker`() {
        val entries = AndroidPackageSource(Pm()).entries()
        assertEquals(setOf("org.example.music", "org.example.maps", "org.example.podcasts"), entries.map { it.packageName }.toSet())
        assertEquals(true, entries.first { it.packageName == "org.example.music" }.launchable)
        assertEquals(false, entries.first { it.packageName == "org.example.podcasts" }.launchable)
        assertEquals(0, AndroidPackageSource.LAUNCHER_FLAGS)
    }

    private companion object {
        const val MATCH_DEFAULT_ONLY = 0x00010000 // PackageManager.MATCH_DEFAULT_ONLY
    }
}
