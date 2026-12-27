// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One list of apps, read on demand and again when an app comes, goes or changes. */
class AppListTest {
    private val music = LaunchableApp("com.example.music", "Music")
    private val maps = LaunchableApp("com.example.maps", "maps")
    private var installed = listOf(music, maps)
    private var reads = 0

    private fun TestScope.list() = AppList(backgroundScope, StandardTestDispatcher(testScheduler)) { reads++; installed }

    @Test
    fun itIsReadOnceOnDemandByName() = runTest {
        val list = list()
        assertNull(list.apps.value)
        assertEquals(listOf(maps, music), list.list())
        list.list()
        assertEquals(1, reads)
        assertEquals(listOf(maps, music), list.apps.value)
    }

    @Test
    fun anInstallIsReadOnceItsReportsStop() = runTest {
        val list = list()
        list.list()
        val clock = LaunchableApp("com.example.clock", "Clock")
        installed = installed + clock
        var told = 0
        repeat(3) { list.changed { told++ } } // added, replaced, changed
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(AppList.TOGETHER_MS + 1)
        assertEquals("read once for all of them", 2, reads)
        assertEquals(1, told)
        assertEquals(listOf(clock, maps, music), list.apps.value)
    }

    @Test
    fun whoAsksRightAfterAChangeGetsTheNewList() = runTest {
        val list = list()
        list.list()
        installed = listOf(maps)
        list.changed()
        assertEquals(listOf(maps), list.list())
    }

    @Test
    fun nothingIsReadForAChangeNobodyAskedAbout() = runTest {
        val list = list()
        var told = 0
        list.changed { told++ }
        advanceTimeBy(10_000)
        assertEquals(0, reads)
        assertEquals("but the assistant forgets its own copy", 1, told)
    }

    @Test
    fun aChangeWhileTheAppsAreReadIsNotMissed() = runTest {
        lateinit var list: AppList
        list = AppList(backgroundScope, StandardTestDispatcher(testScheduler)) {
            reads++
            val now = installed
            if (reads == 1) {
                installed = listOf(maps)
                list.changed()
            }
            now
        }
        assertEquals(listOf(maps), list.list())
    }

    @Test
    fun anUpdateDoesNotTakeTheAppAwayForAMoment() {
        assertFalse(AppList.counts(Intent.ACTION_PACKAGE_REMOVED, replacing = true))
        assertTrue(AppList.counts(Intent.ACTION_PACKAGE_REMOVED, replacing = false))
        assertTrue(AppList.counts(Intent.ACTION_PACKAGE_ADDED, replacing = true))
        assertTrue(AppList.counts(Intent.ACTION_LOCALE_CHANGED, replacing = false))
        assertEquals("an app without a name", "a.b", AppList.nameOf(" ", "a.b"))
    }

    @Test
    fun homeFollowsTheListOnceItHasAskedForIt() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.send(ShellIntent.AppsChanged(listOf(maps)))
        runCurrent()
        assertNull("nothing is known before it is needed", f.state.pinCandidates)
        f.send(ShellIntent.OpenSheet(Sheet.HomeMenu))
        runCurrent()
        assertEquals(listOf(music), f.state.pinCandidates)
        f.send(EditIntent.Pin(music.packageName, music.label))
        f.send(ShellIntent.AppsChanged(listOf(maps)))
        runCurrent()
        assertEquals(listOf(maps), f.state.pinCandidates)
        assertEquals(
            "a pin whose app is gone is dimmed",
            setOf(music.packageName), f.state.railStatus(talkOpen = false).unavailable,
        )
    }
}
