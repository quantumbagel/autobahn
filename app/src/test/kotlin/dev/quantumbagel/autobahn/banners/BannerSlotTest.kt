// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BannerSlotTest {
    @Test
    fun hiddenPreviewsAndRestrictionNeverReadText() = runTest {
        val slot = BannerSlot(this)
        val phone = slot.attach(restricted = false)
        assertNull(slot.visible.value)
        slot.post("second", "app", previews = false) { error("previews off") }
        assertNull(requireNotNull(slot.visible.value).preview)
        slot.post("third", "app", previews = true) { "hello" }
        assertEquals("hello", slot.visible.value?.preview)
        val car = slot.attach(restricted = true)
        assertNull(slot.visible.value)
        slot.post("fourth", "app", previews = true) { error("driving") }
        assertNull(requireNotNull(slot.visible.value).preview)
        car()
        assertNull(requireNotNull(slot.visible.value).preview)
        phone()
        assertNull(slot.visible.value)
        assertNull(slot.activeKey)
    }

    @Test
    fun latestWinsAndOldTimerRemovalOrDismissCannotClearIt() = runTest {
        val slot = BannerSlot(this)
        slot.attach(restricted = false)
        slot.post("a", "one", true) { "first" }
        val first = requireNotNull(slot.visible.value)
        advanceTimeBy(4_000)
        slot.post("b", "two", true) { "second" }
        val second = requireNotNull(slot.visible.value)
        slot.dismiss(first)
        slot.remove("a")
        advanceTimeBy(4_999)
        assertSame(second, slot.visible.value)
        advanceTimeBy(1)
        runCurrent()
        assertNull(slot.visible.value)
        assertNull(slot.activeKey)
    }

    @Test
    fun updatesReplaceTextWithoutExtendingLifetime() = runTest {
        val slot = BannerSlot(this)
        slot.attach(restricted = false)
        slot.post("key", "app", true) { "old" }
        advanceTimeBy(3_000)
        slot.post("key", "app", true) { "new" }
        assertEquals("new", slot.visible.value?.preview)
        advanceTimeBy(2_000)
        runCurrent()
        assertNull(slot.visible.value)
    }

    @Test
    fun onlyTheLatestContextCanOpenAndOnlyOnceAcrossDisplays() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        val opened = mutableListOf<Int>()
        slot.post("same", "app", true, open = { error("stale action") }) { "same text" }
        val old = requireNotNull(slot.visible.value)
        slot.post("same", "app", true, open = { opened.add(it) }) { "same text" }
        val latest = requireNotNull(slot.visible.value)
        assertNull(slot.consume(old))
        val claim = requireNotNull(slot.consume(latest))
        assertNull(slot.consume(latest))
        assertEquals(emptyList<Int>(), opened)
        assertEquals(true, claim.open?.invoke(8))
        assertEquals(false, claim.open?.invoke(0))
        assertEquals(listOf(8), opened)
        assertNull(slot.activeKey)
    }

    @Test
    fun noLaunchFromRestrictedDismissedRemovedOrExpiredBanners() = runTest {
        val slot = BannerSlot(this) { currentTime }
        slot.attach(false)
        fun post(): HomeBanner {
            advanceTimeBy(10_000) // Not one burst, which would be one banner.
            slot.post("k", "app", false, open = { error("unexpected open") }) { null }
            return requireNotNull(slot.visible.value)
        }

        val detach = slot.attach(true)
        assertNull(slot.consume(post()))
        detach()
        val dismissed = post()
        slot.dismiss(dismissed)
        assertNull(slot.consume(dismissed))
        val removed = post()
        slot.remove("k")
        assertNull(slot.consume(removed))
        val expired = post()
        advanceTimeBy(5_001)
        assertNull(slot.consume(expired))
    }

    @Test
    fun dismissalRemovalAndRevocationClearBothDisplays() = runTest {
        val slot = BannerSlot(this)
        val phone = slot.attach(restricted = false)
        val car = slot.attach(restricted = false)
        slot.post("a", "one", true) { "first" }
        slot.dismiss(requireNotNull(slot.visible.value))
        assertNull(slot.visible.value)
        slot.post("b", "two", true) { "second" }
        slot.remove("b")
        assertNull(slot.visible.value)
        slot.post("c", "three", true) { "third" }
        phone()
        assertEquals("third", slot.visible.value?.preview)
        slot.clear()
        assertNull(slot.visible.value)
        assertNull(slot.activeKey)
        car()
    }
}
