// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.StoreRules
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A layout with an app that is not installed, or with App windows off, still opens, and its window offers a way on. */
class MissingAppHomeTest {
    private val p1 = PaneId("p1")
    private val gone = PaneContent.App("org.example.gone", HostingMode.EMBEDDED, "Gone")
    private val clock = Clock { 0L }

    /** "Weekend" is saved with [gone] in its first window, and another layout is on screen. */
    private fun TestScope.home(setUp: HomeFixture.() -> Unit = {}): HomeFixture {
        val doc = StarterLayouts.document(StarterLayout.CLOCK_MEDIA)
        val state = StoreRules.initial(doc, clock)
            .copy(named = listOf(NamedScreen("Weekend", doc.layout.withContent(p1, gone))))
        val f = HomeFixture(this, openStore = { OpenedStore(InMemoryScreenStore(state), null) })
        f.setUp()
        f.controller.start()
        runCurrent()
        return f
    }

    @Test
    fun switchingToItWorksAndNothingIsReportedAsFailedLater() = runTest {
        for (windowsOn in listOf(true, false)) {
            val f = home { appWindowsOn = windowsOn }
            f.send(EditIntent.SwitchTo("Weekend"))
            runCurrent()
            assertEquals(gone, f.state.document!!.layout.content(p1))
            assertEquals(NoticeKind.SWITCHED, f.state.notice!!.kind)
            assertNotNull("the window can be asked about", f.state.appPanes[p1])
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(NoticeKind.SWITCHED, f.state.notice!!.kind)
        }
    }

    @Test
    fun itsWindowOpensTheStoreOrThePickerOnTheDisplayItIsOn() = runTest {
        val f = home()
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.send(EditIntent.SwitchTo("Weekend"), SurfaceIntent.AppPaneButton(p1, AppPaneAction.INSTALL))
        runCurrent()
        assertEquals(listOf<HomeEffect>(HomeEffect.InstallApp("org.example.gone", "Gone")), effects)
        f.connectCar()
        f.send(OnDisplay(DisplayProfiles.WIDE_CAR, SurfaceIntent.AppPaneButton(p1, AppPaneAction.CHOOSE)))
        runCurrent()
        assertEquals(Sheet.ContentPicker(p1), f.onCar.sheetFor(onCar = true))
    }

    @Test
    fun aCarsOwnLayoutOpensTheSameWay() = runTest {
        val f = home()
        f.connectCar()
        f.sendOnCar(SystemEdit(EditIntent.SwitchTo("Weekend")))
        runCurrent()
        assertEquals("Weekend", f.onCar.document!!.activeScreen)
        assertEquals(gone, f.onCar.document!!.layout.content(p1))
    }

    @Test
    fun aCarsOwnLayoutThatDoesNotFitItSaysSo() = runTest {
        val f = home()
        f.connectCar(DisplayProfile("Car display", 800, 195, 160))
        runCurrent()
        val before = f.onCar.document!!.layout
        f.sendOnCar(SystemEdit(EditIntent.SwitchTo("Weekend")))
        runCurrent()
        assertEquals(before, f.onCar.document!!.layout)
        val notice = f.onCar.notice!!
        assertEquals(NoticeKind.SWITCH_REFUSED, notice.kind)
        assertEquals("Weekend", notice.subject)
        assertTrue(notice.detail, notice.detail!!.contains("Car display"))
    }

    @Test
    fun androidIsAskedOncePerAppUntilItSaysThatTheAppChanged() {
        val asked = mutableListOf<String>()
        val here = mutableSetOf("a.b")
        val installed = InstalledPackages { asked += it; it in here }
        repeat(3) { assertTrue(installed.isInstalled("a.b")) }
        assertEquals(listOf("a.b"), asked)
        here.clear()
        installed.changed("a.b")
        assertEquals(1, installed.changes.value)
        assertEquals(false, installed.isInstalled("a.b"))
        here += "a.b"
        installed.changed(null)
        assertTrue(installed.isInstalled("a.b"))
    }
}
