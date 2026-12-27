// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.prefs.SettingsPage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A page the car display asked for reaches the phone whatever Autobahn is doing there. */
class PhonePagesTest {
    private val did = mutableListOf<String>()
    private val phone = object : PhonePages.Phone {
        override fun bringToFront() {
            did += "front"
        }

        override fun remind() {
            did += "remind"
        }

        override fun forgetReminder() {
            did += "forget"
        }
    }

    @Test
    fun inFrontThePageIsJustShown() = runTest {
        val pages = PhonePages(backgroundScope, phone)
        pages.open(SettingsPage.APP_WINDOWS)
        assertEquals(SettingsPage.APP_WINDOWS, pages.request.value)
        pages.shown(SettingsPage.APP_WINDOWS)
        advanceTimeBy(10_000)
        assertNull(pages.request.value)
        assertEquals(listOf("forget"), did)
    }

    @Test
    fun notInFrontItComesForwardAndShowsIt() = runTest {
        val pages = PhonePages(backgroundScope, phone)
        pages.open(SettingsPage.APP_WINDOWS)
        advanceTimeBy(PhonePages.IN_FRONT_MS + 1)
        assertEquals(listOf("front"), did)
        pages.shown(SettingsPage.APP_WINDOWS)
        advanceTimeBy(10_000)
        assertEquals(listOf("front", "forget"), did)
    }

    @Test
    fun whenAndroidRefusesTheRequestWaitsBehindANotification() = runTest {
        val pages = PhonePages(backgroundScope, phone)
        pages.open(SettingsPage.APP_WINDOWS)
        pages.open(SettingsPage.APP_WINDOWS) // pressed again: still one reminder
        advanceTimeBy(60 * 60_000L)
        assertEquals(listOf("front", "remind"), did)
        assertEquals("still wanted an hour later", SettingsPage.APP_WINDOWS, pages.request.value)
        pages.shown(SettingsPage.APP_WINDOWS)
        assertEquals(listOf("front", "remind", "forget"), did)
        pages.shown(SettingsPage.APP_WINDOWS)
        assertEquals("shown once", 3, did.size)
    }
}
