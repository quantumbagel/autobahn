// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.web

import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.places.AppWindow
import dev.quantumbagel.autobahn.places.ShownWindows
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which browser window gets a page, and that a page goes nowhere else. */
class PageWindowsTest {
    private val shown = MutableStateFlow(ShownWindows())
    private val started = ArrayList<String>()
    private var comesUp = true
    private val pages = PageWindows(
        shown, { listOf(Browser("com.example.surfer", "Surfer"), Browser("com.example.reader", "Reader")) }, { number, generation -> 100 * number + generation },
        // As Home does it: one that is there already keeps its window.
        restore = { b -> if (comesUp && shown.value.windows.none { it.packageName == b.packageName && !it.minimized }) shown.value = ShownWindows(shown.value.windows.filter { it.packageName != b.packageName } + AppWindow(b.packageName, 3, 1, ready = true)) },
        start = { app, url, display -> started.add("$app $url $display") }, main = EmptyCoroutineContext, io = EmptyCoroutineContext,
    )

    @Test
    fun aPageGoesToTheBrowserThatIsThereElseToTheUsualOneAndOnlyIntoItsWindow() = runTest {
        shown.value = ShownWindows(listOf(AppWindow("com.example.reader", 1, 2, ready = true)))
        assertEquals(PageOpening.HandedOver("Reader"), pages.open("https://paper.example.test/a"))
        shown.value = ShownWindows(listOf(AppWindow("com.example.surfer", 2, 1, ready = false, minimized = true)))
        assertEquals(PageOpening.HandedOver("Surfer"), pages.open("https://paper.example.test/b"))
        assertEquals(listOf("com.example.reader https://paper.example.test/a 102", "com.example.surfer https://paper.example.test/b 301"), started)

        assertEquals("the one they named", PageOpening.HandedOver("Reader"), pages.open("https://paper.example.test/b", "com.example.reader"))
        assertEquals("com.example.reader https://paper.example.test/b 301", started.removeAt(2))
        assertEquals(PageOpening.NotOpened("that app doesn't open web pages"), pages.open("https://paper.example.test/b", "com.example.tunes"))

        shown.value = ShownWindows()
        comesUp = false
        assertEquals(PageOpening.NotOpened("no browser window came up"), pages.open("https://paper.example.test/c"))
        assertEquals(PageOpening.NotOpened("that isn't a web address"), pages.open("file:///sdcard/x"))
        assertEquals("nothing opens anywhere else", 2, started.size)
    }

    @Test
    fun inTheCarThereIsNothingToOpenAndNobodyIsSentToThePhone() = runTest {
        var car = true
        var front = false
        val opener = PhonePageOpener({ car }, { front }, pages::open)
        assertNotNull(opener.off())
        assertEquals("not a word about the phone", false, "phone" in opener.off()!!)
        car = false
        assertNull(opener.off())
        assertEquals(PageOpening.NotOpened("Autobahn has to be in front on the phone for that"), opener.open("https://paper.example.test/a"))
        front = true
        assertEquals(PageOpening.HandedOver("Surfer"), opener.open("https://paper.example.test/a"))
    }
}
